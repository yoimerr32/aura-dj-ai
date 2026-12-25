package com.auradj.ai.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.auradj.ai.model.ANALYSIS_ALGO_VERSION
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.FolderStatus
import com.auradj.ai.model.HighlightType
import com.auradj.ai.model.HotCue
import com.auradj.ai.model.MixPacing
import com.auradj.ai.model.MusicFolderEntry
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.MusicalHighlight
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SessionStylePreferences
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import com.auradj.ai.model.WaveformColumn
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

data class CachedAnalysisRecord(
    val stableKey: String,
    val fileSizeBytes: Long,
    val lastModifiedMs: Long,
    val algoVersion: Int,
    val analysis: MusicalAnalysis
)

/**
 * Persistence contract for folders, folder/imported tracks, cached musical analyses,
 * and session style preferences. Implemented by [SqliteLibraryPersistence] on Android
 * and [InMemoryLibraryPersistence] in JVM unit tests.
 */
interface LibraryPersistence {
    fun loadFolders(): List<MusicFolderEntry>
    fun upsertFolder(folder: MusicFolderEntry)
    fun deleteFolder(folderId: String)

    fun loadTracksForFolder(folderId: String): List<TrackInfo>
    fun loadAllStoredTracks(): List<TrackInfo>
    fun replaceFolderTracks(folderId: String, tracks: List<TrackInfo>)
    fun upsertIndividualTrack(track: TrackInfo)
    fun deleteTracksForFolder(folderId: String)

    fun loadCachedAnalysis(stableKey: String, fileSizeBytes: Long, lastModifiedMs: Long): MusicalAnalysis?
    fun saveCachedAnalysis(stableKey: String, fileSizeBytes: Long, lastModifiedMs: Long, analysis: MusicalAnalysis)

    fun loadSessionStyle(): SessionStylePreferences
    fun saveSessionStyle(prefs: SessionStylePreferences)
}

/**
 * Pure folder/library coordinator handling deduplication across nested folders & individual imports,
 * strict active-source isolation, and removal without touching device files.
 */
object FolderLibraryDeduplicator {

    fun stableFolderId(treeUri: String): String =
        "folder_${UUID.nameUUIDFromBytes(treeUri.toByteArray())}"

    fun computeStableFileKey(
        displayName: String,
        fileSizeBytes: Long,
        lastModifiedMs: Long,
        fallbackUri: String
    ): String {
        val cleanName = displayName.trim().lowercase(Locale.ROOT)
        return if (cleanName.isNotEmpty() && fileSizeBytes > 0L) {
            // Stable across nested folder overlap & SAF individual-vs-tree URI differences!
            "$cleanName|$fileSizeBytes|$lastModifiedMs"
        } else {
            "uri:${fallbackUri.trim()}"
        }
    }

    /**
     * Resolves active eligible user library strictly from currently active sources:
     * - When >= 1 folder is selected: returns deduplicated tracks ONLY from selected folders
     *   (+ explicit individual imports if no duplicate). NEVER includes deselected folders,
     *   MediaStore auto-scan tracks, WhatsApp audios, or demos!
     * - When no folders are selected: returns explicit individual imports + MediaStore scan tracks.
     */
    fun buildActiveUserLibrary(
        folders: List<MusicFolderEntry>,
        folderTracksByFolderId: Map<String, List<TrackInfo>>,
        individualImports: List<TrackInfo>,
        mediaStoreScanned: List<TrackInfo>
    ): List<TrackInfo> {
        val selectedFolderIds = folders.filter { it.isSelected && it.status != FolderStatus.PERMISSION_REVOKED }
            .map { it.id }
            .toSet()

        val rawCandidates = if (selectedFolderIds.isNotEmpty()) {
            // Strictly active folders + explicit individual imports (zero MediaStore contamination!)
            val fromFolders = selectedFolderIds.flatMap { id -> folderTracksByFolderId[id].orEmpty() }
            fromFolders + individualImports
        } else if (folders.isNotEmpty()) {
            // Folders exist, none selected -> only explicit individual imports (never leak deselected folders!)
            individualImports
        } else {
            individualImports + mediaStoreScanned
        }

        // Deduplicate by stableKey (preferring READY analyzed entry over PENDING)
        val byKey = LinkedHashMap<String, TrackInfo>(rawCandidates.size)
        for (t in rawCandidates) {
            val key = t.stableKey.ifBlank { t.id }
            val existing = byKey[key]
            if (existing == null || (!existing.isAnalysisReady && t.isAnalysisReady) ||
                (t.analysisRevision > existing.analysisRevision)
            ) {
                byKey[key] = t
            }
        }
        return byKey.values.toList()
    }
}

/**
 * In-memory implementation for fast, deterministic JVM unit tests (Module 9A).
 */
class InMemoryLibraryPersistence : LibraryPersistence {
    private val folders = LinkedHashMap<String, MusicFolderEntry>()
    private val tracksByFolder = LinkedHashMap<String, List<TrackInfo>>()
    private val individualTracks = LinkedHashMap<String, TrackInfo>()
    private val analyses = HashMap<String, CachedAnalysisRecord>()
    private var style = SessionStylePreferences()

    override fun loadFolders(): List<MusicFolderEntry> = folders.values.toList()
    override fun upsertFolder(folder: MusicFolderEntry) { folders[folder.id] = folder }
    override fun deleteFolder(folderId: String) {
        folders.remove(folderId)
        tracksByFolder.remove(folderId)
    }

    override fun loadTracksForFolder(folderId: String): List<TrackInfo> = tracksByFolder[folderId].orEmpty()
    override fun loadAllStoredTracks(): List<TrackInfo> =
        tracksByFolder.values.flatten() + individualTracks.values

    override fun replaceFolderTracks(folderId: String, tracks: List<TrackInfo>) {
        tracksByFolder[folderId] = tracks
    }

    override fun upsertIndividualTrack(track: TrackInfo) {
        individualTracks[track.id] = track
    }

    override fun deleteTracksForFolder(folderId: String) {
        tracksByFolder.remove(folderId)
    }

    override fun loadCachedAnalysis(stableKey: String, fileSizeBytes: Long, lastModifiedMs: Long): MusicalAnalysis? {
        val rec = analyses[stableKey] ?: return null
        if (rec.algoVersion != ANALYSIS_ALGO_VERSION) return null
        if (fileSizeBytes > 0L && rec.fileSizeBytes > 0L && rec.fileSizeBytes != fileSizeBytes) return null
        if (lastModifiedMs > 0L && rec.lastModifiedMs > 0L && rec.lastModifiedMs != lastModifiedMs) return null
        return rec.analysis
    }

    override fun saveCachedAnalysis(stableKey: String, fileSizeBytes: Long, lastModifiedMs: Long, analysis: MusicalAnalysis) {
        analyses[stableKey] = CachedAnalysisRecord(stableKey, fileSizeBytes, lastModifiedMs, analysis.analysisVersion, analysis)
    }

    override fun loadSessionStyle(): SessionStylePreferences = style
    override fun saveSessionStyle(prefs: SessionStylePreferences) { style = prefs }
}

/**
 * Native SQLite persistence (WAL mode) storing registered SAF folders, discovered files,
 * versioned musical analysis + highlights cache, and user session style preferences.
 */
class SqliteLibraryPersistence(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION),
    LibraryPersistence {

    companion object {
        private const val DB_NAME = "aura_dj_library.db"
        private const val DB_VERSION = 1
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS music_folders (
                id TEXT PRIMARY KEY,
                tree_uri TEXT NOT NULL UNIQUE,
                display_name TEXT NOT NULL,
                include_subfolders INTEGER NOT NULL DEFAULT 1,
                is_selected INTEGER NOT NULL DEFAULT 1,
                track_count INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'READY',
                last_scanned_ms INTEGER NOT NULL DEFAULT 0,
                error_message TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS library_tracks (
                id TEXT PRIMARY KEY,
                stable_key TEXT NOT NULL,
                uri_string TEXT NOT NULL,
                folder_id TEXT,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                genre TEXT NOT NULL,
                duration_ms INTEGER NOT NULL,
                file_size INTEGER NOT NULL,
                last_modified INTEGER NOT NULL,
                is_individual INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_folder ON library_tracks(folder_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_stable ON library_tracks(stable_key)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS analysis_cache (
                stable_key TEXT PRIMARY KEY,
                file_size INTEGER NOT NULL,
                last_modified INTEGER NOT NULL,
                algo_version INTEGER NOT NULL,
                json_payload TEXT NOT NULL,
                updated_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_prefs (
                pref_key TEXT PRIMARY KEY,
                pref_value TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Future schema migrations go here cleanly without losing user folders
    }

    override fun loadFolders(): List<MusicFolderEntry> {
        val out = mutableListOf<MusicFolderEntry>()
        readableDatabase.query("music_folders", null, null, null, null, null, "display_name ASC").use { c ->
            while (c.moveToNext()) {
                val statusStr = c.getString(c.getColumnIndexOrThrow("status"))
                val status = runCatching { FolderStatus.valueOf(statusStr) }.getOrDefault(FolderStatus.READY)
                out.add(
                    MusicFolderEntry(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        treeUri = c.getString(c.getColumnIndexOrThrow("tree_uri")),
                        displayName = c.getString(c.getColumnIndexOrThrow("display_name")),
                        includeSubfolders = c.getInt(c.getColumnIndexOrThrow("include_subfolders")) != 0,
                        isSelected = c.getInt(c.getColumnIndexOrThrow("is_selected")) != 0,
                        trackCount = c.getInt(c.getColumnIndexOrThrow("track_count")),
                        status = status,
                        lastScannedMs = c.getLong(c.getColumnIndexOrThrow("last_scanned_ms")),
                        errorMessage = c.getString(c.getColumnIndexOrThrow("error_message"))
                    )
                )
            }
        }
        return out
    }

    override fun upsertFolder(folder: MusicFolderEntry) {
        val cv = ContentValues().apply {
            put("id", folder.id)
            put("tree_uri", folder.treeUri)
            put("display_name", folder.displayName)
            put("include_subfolders", if (folder.includeSubfolders) 1 else 0)
            put("is_selected", if (folder.isSelected) 1 else 0)
            put("track_count", folder.trackCount)
            put("status", folder.status.name)
            put("last_scanned_ms", folder.lastScannedMs)
            put("error_message", folder.errorMessage)
        }
        writableDatabase.insertWithOnConflict("music_folders", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun deleteFolder(folderId: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("library_tracks", "folder_id = ?", arrayOf(folderId))
            db.delete("music_folders", "id = ?", arrayOf(folderId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun loadTracksForFolder(folderId: String): List<TrackInfo> {
        return queryTracks("folder_id = ?", arrayOf(folderId))
    }

    override fun loadAllStoredTracks(): List<TrackInfo> {
        return queryTracks(null, null)
    }

    private fun queryTracks(selection: String?, args: Array<String>?): List<TrackInfo> {
        val out = mutableListOf<TrackInfo>()
        readableDatabase.query("library_tracks", null, selection, args, null, null, "title ASC").use { c ->
            while (c.moveToNext()) {
                val id = c.getString(c.getColumnIndexOrThrow("id"))
                val stableKey = c.getString(c.getColumnIndexOrThrow("stable_key"))
                val uriString = c.getString(c.getColumnIndexOrThrow("uri_string"))
                val folderId = c.getString(c.getColumnIndexOrThrow("folder_id"))
                val title = c.getString(c.getColumnIndexOrThrow("title"))
                val artist = c.getString(c.getColumnIndexOrThrow("artist"))
                val genre = c.getString(c.getColumnIndexOrThrow("genre"))
                val durationMs = c.getLong(c.getColumnIndexOrThrow("duration_ms"))
                val fileSize = c.getLong(c.getColumnIndexOrThrow("file_size"))
                val lastMod = c.getLong(c.getColumnIndexOrThrow("last_modified"))
                val isIndiv = c.getInt(c.getColumnIndexOrThrow("is_individual")) != 0

                val cachedAnalysis = loadCachedAnalysis(stableKey, fileSize, lastMod)
                out.add(
                    TrackInfo(
                        id = id,
                        title = title,
                        artist = artist,
                        genre = genre,
                        durationMs = durationMs,
                        source = TrackSource.LocalUri(uriString),
                        isDemo = false,
                        analysisState = if (cachedAnalysis != null) AnalysisState.READY else AnalysisState.PENDING,
                        analysis = cachedAnalysis,
                        folderId = folderId,
                        fileSizeBytes = fileSize,
                        lastModifiedMs = lastMod,
                        stableKey = stableKey,
                        isIndividualImport = isIndiv
                    )
                )
            }
        }
        return out
    }

    override fun replaceFolderTracks(folderId: String, tracks: List<TrackInfo>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("library_tracks", "folder_id = ?", arrayOf(folderId))
            for (t in tracks) {
                val uri = (t.source as? TrackSource.LocalUri)?.uriString ?: continue
                val cv = ContentValues().apply {
                    put("id", t.id)
                    put("stable_key", t.stableKey.ifBlank { t.id })
                    put("uri_string", uri)
                    put("folder_id", folderId)
                    put("title", t.title)
                    put("artist", t.artist)
                    put("genre", t.genre)
                    put("duration_ms", t.durationMs)
                    put("file_size", t.fileSizeBytes)
                    put("last_modified", t.lastModifiedMs)
                    put("is_individual", 0)
                }
                db.insertWithOnConflict("library_tracks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun upsertIndividualTrack(track: TrackInfo) {
        val uri = (track.source as? TrackSource.LocalUri)?.uriString ?: return
        val cv = ContentValues().apply {
            put("id", track.id)
            put("stable_key", track.stableKey.ifBlank { track.id })
            put("uri_string", uri)
            putNull("folder_id")
            put("title", track.title)
            put("artist", track.artist)
            put("genre", track.genre)
            put("duration_ms", track.durationMs)
            put("file_size", track.fileSizeBytes)
            put("last_modified", track.lastModifiedMs)
            put("is_individual", 1)
        }
        writableDatabase.insertWithOnConflict("library_tracks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun deleteTracksForFolder(folderId: String) {
        writableDatabase.delete("library_tracks", "folder_id = ?", arrayOf(folderId))
    }

    override fun loadCachedAnalysis(stableKey: String, fileSizeBytes: Long, lastModifiedMs: Long): MusicalAnalysis? {
        if (stableKey.isBlank()) return null
        return try {
            readableDatabase.query(
                "analysis_cache",
                null,
                "stable_key = ?",
                arrayOf(stableKey),
                null,
                null,
                null
            ).use { c ->
                if (!c.moveToFirst()) return null
                val algoVer = c.getInt(c.getColumnIndexOrThrow("algo_version"))
                if (algoVer != ANALYSIS_ALGO_VERSION) return null
                val cachedSize = c.getLong(c.getColumnIndexOrThrow("file_size"))
                val cachedMod = c.getLong(c.getColumnIndexOrThrow("last_modified"))
                if (fileSizeBytes > 0L && cachedSize > 0L && cachedSize != fileSizeBytes) return null
                if (lastModifiedMs > 0L && cachedMod > 0L && cachedMod != lastModifiedMs) return null
                val payload = c.getString(c.getColumnIndexOrThrow("json_payload"))
                deserializeAnalysis(payload)
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun saveCachedAnalysis(stableKey: String, fileSizeBytes: Long, lastModifiedMs: Long, analysis: MusicalAnalysis) {
        if (stableKey.isBlank()) return
        try {
            val cv = ContentValues().apply {
                put("stable_key", stableKey)
                put("file_size", fileSizeBytes)
                put("last_modified", lastModifiedMs)
                put("algo_version", analysis.analysisVersion)
                put("json_payload", serializeAnalysis(analysis))
                put("updated_ms", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("analysis_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (_: Throwable) {
        }
    }

    override fun loadSessionStyle(): SessionStylePreferences {
        return try {
            readableDatabase.query("user_prefs", arrayOf("pref_value"), "pref_key = ?", arrayOf("session_style"), null, null, null).use { c ->
                if (!c.moveToFirst()) return SessionStylePreferences()
                val j = JSONObject(c.getString(0))
                val pacing = runCatching { MixPacing.valueOf(j.optString("pacing", MixPacing.ADAPTIVE.name)) }
                    .getOrDefault(MixPacing.ADAPTIVE)
                SessionStylePreferences(
                    pacing = pacing,
                    creativity = j.optInt("creativity", 65).coerceIn(0, 100),
                    fxIntensity = j.optInt("fxIntensity", 45).coerceIn(0, 100),
                    protectHighlights = j.optBoolean("protectHighlights", true),
                    avoidVocalOverlap = j.optBoolean("avoidVocalOverlap", true),
                    preferSmoothMixes = j.optBoolean("preferSmoothMixes", true),
                    customMinSec = j.optInt("customMinSec", 60),
                    customMaxSec = j.optInt("customMaxSec", 140),
                    harmonicFlowEnabled = j.optBoolean("harmonicFlowEnabled", true)
                )
            }
        } catch (_: Throwable) {
            SessionStylePreferences()
        }
    }

    override fun saveSessionStyle(prefs: SessionStylePreferences) {
        try {
            val j = JSONObject().apply {
                put("pacing", prefs.pacing.name)
                put("creativity", prefs.safeCreativity)
                put("fxIntensity", prefs.safeFxIntensity)
                put("protectHighlights", prefs.protectHighlights)
                put("avoidVocalOverlap", prefs.avoidVocalOverlap)
                put("preferSmoothMixes", prefs.preferSmoothMixes)
                put("customMinSec", prefs.safeCustomMinSec)
                put("customMaxSec", prefs.safeCustomMaxSec)
                put("harmonicFlowEnabled", prefs.harmonicFlowEnabled)
            }
            val cv = ContentValues().apply {
                put("pref_key", "session_style")
                put("pref_value", j.toString())
            }
            writableDatabase.insertWithOnConflict("user_prefs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (_: Throwable) {
        }
    }

    private fun serializeAnalysis(a: MusicalAnalysis): String {
        val j = JSONObject()
        j.put("rev", a.revision)
        j.put("ver", a.analysisVersion)
        j.put("bpm", a.bpm.toDouble())
        j.put("bpmC", a.bpmConfidence.toDouble())
        j.put("cam", a.camelotKey)
        j.put("key", a.musicalKey)
        j.put("keyC", a.keyConfidence.toDouble())
        j.put("fb", a.firstBeatMs)
        j.put("phC", a.beatPhaseConfidence.toDouble())
        j.put("inMs", a.mixInMs)
        j.put("dropMs", a.dropMs)
        j.put("brkMs", a.breakdownMs)
        j.put("grvMs", a.grooveLoopMs)
        j.put("outMs", a.mixOutMs)
        j.put("en", a.energy.toDouble())
        j.put("voc", a.vocalScore.toDouble())
        j.put("repG", a.repetitionScoreGlobal.toDouble())

        val secArr = JSONArray()
        a.sections.forEach { s ->
            secArr.put(JSONObject().apply {
                put("t", s.type.name)
                put("s", s.startMs)
                put("e", s.endMs)
                put("en", s.energy.toDouble())
                put("v", s.vocalDensity.toDouble())
                put("b", s.bassDensity.toDouble())
            })
        }
        j.put("secs", secArr)

        val hlArr = JSONArray()
        a.highlights.forEach { h ->
            hlArr.put(JSONObject().apply {
                put("s", h.startMs)
                put("e", h.endMs)
                put("hs", h.highlightScore.toDouble())
                put("rs", h.repetitionScore.toDouble())
                put("es", h.energyScore.toDouble())
                put("vs", h.vocalScore.toDouble())
                put("ns", h.noveltyScore.toDouble())
                put("c", h.confidence.toDouble())
                put("t", h.type.name)
            })
        }
        j.put("hls", hlArr)

        val novArr = JSONArray()
        a.noveltyCurve.forEach { novArr.put(it.toDouble()) }
        j.put("nov", novArr)

        // Compact waveform (store up to 140 columns to keep SQLite rows small)
        val wfArr = JSONArray()
        val step = (a.waveform.size / 140).coerceAtLeast(1)
        var i = 0
        while (i < a.waveform.size) {
            val w = a.waveform[i]
            wfArr.put(JSONArray().apply {
                put((w.low * 100).toInt())
                put((w.mid * 100).toInt())
                put((w.high * 100).toInt())
                put((w.peak * 100).toInt())
            })
            i += step
        }
        j.put("wf", wfArr)

        val cueArr = JSONArray()
        a.hotCues.forEach { c ->
            cueArr.put(JSONObject().apply {
                put("i", c.index)
                put("p", c.positionMs)
                put("l", c.label)
                put("c", c.colorHex)
            })
        }
        j.put("cues", cueArr)
        return j.toString()
    }

    private fun deserializeAnalysis(payload: String): MusicalAnalysis? {
        val j = JSONObject(payload)
        val secs = mutableListOf<SongSection>()
        val secArr = j.optJSONArray("secs")
        if (secArr != null) {
            for (i in 0 until secArr.length()) {
                val o = secArr.getJSONObject(i)
                val type = runCatching { SectionType.valueOf(o.getString("t")) }.getOrDefault(SectionType.GROOVE)
                secs.add(SongSection(type, o.getLong("s"), o.getLong("e"), o.getDouble("en").toFloat(), o.getDouble("v").toFloat(), o.getDouble("b").toFloat()))
            }
        }

        val hls = mutableListOf<MusicalHighlight>()
        val hlArr = j.optJSONArray("hls")
        if (hlArr != null) {
            for (i in 0 until hlArr.length()) {
                val o = hlArr.getJSONObject(i)
                val type = runCatching { HighlightType.valueOf(o.getString("t")) }.getOrDefault(HighlightType.UNKNOWN)
                hls.add(
                    MusicalHighlight(
                        startMs = o.getLong("s"),
                        endMs = o.getLong("e"),
                        highlightScore = o.getDouble("hs").toFloat(),
                        repetitionScore = o.getDouble("rs").toFloat(),
                        energyScore = o.getDouble("es").toFloat(),
                        vocalScore = o.getDouble("vs").toFloat(),
                        noveltyScore = o.getDouble("ns").toFloat(),
                        confidence = o.getDouble("c").toFloat(),
                        type = type
                    )
                )
            }
        }

        val nov = mutableListOf<Float>()
        val novArr = j.optJSONArray("nov")
        if (novArr != null) {
            for (i in 0 until novArr.length()) nov.add(novArr.getDouble(i).toFloat())
        }

        val wf = mutableListOf<WaveformColumn>()
        val wfArr = j.optJSONArray("wf")
        if (wfArr != null) {
            for (i in 0 until wfArr.length()) {
                val a = wfArr.getJSONArray(i)
                wf.add(WaveformColumn(a.getInt(0) / 100f, a.getInt(1) / 100f, a.getInt(2) / 100f, a.getInt(3) / 100f))
            }
        }

        val cues = mutableListOf<HotCue>()
        val cueArr = j.optJSONArray("cues")
        if (cueArr != null) {
            for (i in 0 until cueArr.length()) {
                val o = cueArr.getJSONObject(i)
                cues.add(HotCue(o.getInt("i"), o.getLong("p"), o.getString("l"), o.getLong("c")))
            }
        }

        return MusicalAnalysis(
            revision = j.optLong("rev", 1L),
            bpm = j.getDouble("bpm").toFloat(),
            bpmConfidence = j.getDouble("bpmC").toFloat(),
            camelotKey = j.getString("cam"),
            musicalKey = j.getString("key"),
            keyConfidence = j.getDouble("keyC").toFloat(),
            firstBeatMs = j.getLong("fb"),
            beatPhaseConfidence = j.getDouble("phC").toFloat(),
            mixInMs = j.getLong("inMs"),
            dropMs = j.getLong("dropMs"),
            breakdownMs = j.getLong("brkMs"),
            grooveLoopMs = j.getLong("grvMs"),
            mixOutMs = j.getLong("outMs"),
            energy = j.getDouble("en").toFloat(),
            vocalScore = j.getDouble("voc").toFloat(),
            sections = secs,
            waveform = wf,
            hotCues = cues,
            analysisVersion = j.optInt("ver", ANALYSIS_ALGO_VERSION),
            highlights = hls,
            noveltyCurve = nov,
            repetitionScoreGlobal = j.optDouble("repG", 0.0).toFloat()
        )
    }
}
