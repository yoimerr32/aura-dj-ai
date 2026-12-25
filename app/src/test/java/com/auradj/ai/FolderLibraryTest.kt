package com.auradj.ai

import com.auradj.ai.ai.AutoDjUserPreferences
import com.auradj.ai.ai.MixPlanner
import com.auradj.ai.ai.PlaybackContext
import com.auradj.ai.audio.FolderMusicScanner
import com.auradj.ai.audio.MediaLibraryFilter
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.data.FolderLibraryDeduplicator
import com.auradj.ai.data.InMemoryLibraryPersistence
import com.auradj.ai.model.ANALYSIS_ALGO_VERSION
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.FolderStatus
import com.auradj.ai.model.MixPacing
import com.auradj.ai.model.MusicFolderEntry
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SessionStylePreferences
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Module 9A — Folder Library JVM Unit Tests.
 *
 * NOTE: These are deterministic JVM unit tests validating persistence contracts,
 * deduplication, active-source isolation, revoked-permission filtering, WhatsApp
 * filtering, and large-library (>300 tracks) scaling without requiring a physical
 * Android ContentResolver/SAF picker UI (which belongs to Android instrumented tests).
 */
class FolderLibraryTest {

    private fun makeTrack(
        id: String,
        title: String,
        folderId: String?,
        sizeBytes: Long = 4_500_000L,
        lastModMs: Long = 1_700_000_000_000L,
        durationMs: Long = 195_000L,
        isIndividual: Boolean = false,
        ready: Boolean = true,
        bpm: Float = 100f
    ): TrackInfo {
        val stableKey = FolderLibraryDeduplicator.computeStableFileKey(
            displayName = "$title.mp3",
            fileSizeBytes = sizeBytes,
            lastModifiedMs = lastModMs,
            fallbackUri = "content://com.android.externalstorage.documents/document/$id"
        )
        val analysis = if (ready) {
            MusicalAnalysis(
                revision = TrackAnalyzer.nextRevision(),
                analysisVersion = ANALYSIS_ALGO_VERSION,
                bpm = bpm,
                bpmConfidence = 0.9f,
                camelotKey = "8A",
                musicalKey = "Am",
                keyConfidence = 0.85f,
                firstBeatMs = 0L,
                beatPhaseConfidence = 0.9f,
                mixInMs = 8_000L,
                dropMs = 32_000L,
                breakdownMs = 95_000L,
                grooveLoopMs = 60_000L,
                mixOutMs = (durationMs * 0.78).toLong(),
                energy = 0.78f,
                vocalScore = 0.4f,
                sections = listOf(SongSection(SectionType.GROOVE, 0L, durationMs, 0.78f, 0.4f, 0.75f)),
                waveform = emptyList(),
                hotCues = emptyList()
            )
        } else null
        return TrackInfo(
            id = id,
            title = title,
            artist = "Artista Local",
            genre = "Música Local",
            durationMs = durationMs,
            source = TrackSource.LocalUri("content://com.android.externalstorage.documents/document/$id"),
            isDemo = false,
            analysisState = if (ready) AnalysisState.READY else AnalysisState.PENDING,
            analysis = analysis,
            folderId = folderId,
            fileSizeBytes = sizeBytes,
            lastModifiedMs = lastModMs,
            stableKey = stableKey,
            isIndividualImport = isIndividual
        )
    }

    private fun makeFolder(
        uri: String,
        name: String,
        selected: Boolean = true,
        includeSubfolders: Boolean = true,
        status: FolderStatus = FolderStatus.READY,
        trackCount: Int = 0
    ): MusicFolderEntry {
        return MusicFolderEntry(
            id = FolderLibraryDeduplicator.stableFolderId(uri),
            treeUri = uri,
            displayName = name,
            includeSubfolders = includeSubfolders,
            isSelected = selected,
            trackCount = trackCount,
            status = status
        )
    }

    @Test
    fun testFolder01_registerRootFolderPersistAndRestoreAfterRestart() {
        val store = InMemoryLibraryPersistence()
        val folder = makeFolder("content://tree/primary%3AMusic", "Music", selected = true, trackCount = 3)
        val tracks = listOf(
            makeTrack("t1", "Reggaeton 1", folder.id),
            makeTrack("t2", "Salsa 1", folder.id),
            makeTrack("t3", "Guaracha 1", folder.id)
        )

        store.upsertFolder(folder)
        store.replaceFolderTracks(folder.id, tracks)
        tracks.forEach { t ->
            store.saveCachedAnalysis(t.stableKey, t.fileSizeBytes, t.lastModifiedMs, t.analysis!!)
        }
        store.saveSessionStyle(
            SessionStylePreferences(
                pacing = MixPacing.PARTY,
                creativity = 72,
                fxIntensity = 40,
                protectHighlights = true
            )
        )

        // Simulate app restart reading back from persistence
        val restoredFolders = store.loadFolders()
        assertEquals(1, restoredFolders.size)
        assertEquals("Music", restoredFolders.first().displayName)
        assertTrue(restoredFolders.first().isSelected)

        val restoredTracks = store.loadTracksForFolder(folder.id)
        assertEquals(3, restoredTracks.size)

        val cached = store.loadCachedAnalysis(tracks[0].stableKey, tracks[0].fileSizeBytes, tracks[0].lastModifiedMs)
        assertNotNull("Analysis cache must restore for unchanged file", cached)
        assertEquals(ANALYSIS_ALGO_VERSION, cached!!.analysisVersion)

        // Modified file size invalidates cached analysis
        val invalidated = store.loadCachedAnalysis(tracks[0].stableKey, tracks[0].fileSizeBytes + 1024L, tracks[0].lastModifiedMs)
        assertNull("Changed file size must invalidate cached analysis", invalidated)

        val restoredStyle = store.loadSessionStyle()
        assertEquals(MixPacing.PARTY, restoredStyle.pacing)
        assertEquals(72, restoredStyle.creativity)
    }

    @Test
    fun testFolder02_includeAndExcludeSubfoldersRefreshDiff() {
        val store = InMemoryLibraryPersistence()
        val root = makeFolder("content://tree/primary%3AMusic", "Music", includeSubfolders = true)
        val rootTracks = listOf(makeTrack("r1", "Root Song", root.id))
        val subTracks = listOf(
            makeTrack("s1", "Sub Salsa", root.id),
            makeTrack("s2", "Sub Vallenato", root.id)
        )

        store.upsertFolder(root.copy(trackCount = 3))
        store.replaceFolderTracks(root.id, rootTracks + subTracks)
        assertEquals(3, store.loadTracksForFolder(root.id).size)

        // Toggle includeSubfolders = false -> refresh replaces with top-level only
        store.upsertFolder(root.copy(includeSubfolders = false, trackCount = 1))
        store.replaceFolderTracks(root.id, rootTracks)
        assertEquals(1, store.loadTracksForFolder(root.id).size)
        assertFalse(store.loadFolders().first().includeSubfolders)
    }

    @Test
    fun testFolder03_multiFolderAndSoloSelectionIsolation() {
        val fReggaeton = makeFolder("content://tree/Reggaeton", "Reggaeton", selected = true)
        val fSalsa = makeFolder("content://tree/Salsa", "Salsa", selected = true)
        val fVallenato = makeFolder("content://tree/Vallenato", "Vallenato", selected = false)

        val map = mapOf(
            fReggaeton.id to listOf(makeTrack("rg1", "Perreo 1", fReggaeton.id, bpm = 94f)),
            fSalsa.id to listOf(makeTrack("sa1", "Cali Pachanguero", fSalsa.id, bpm = 184f)),
            fVallenato.id to listOf(makeTrack("va1", "Acordeon 1", fVallenato.id, bpm = 108f))
        )
        val mediaStoreExternal = listOf(makeTrack("ms1", "MediaStore Leak", folderId = null))

        // Multi-folder: Reggaeton + Salsa active; Vallenato deselected; MediaStore MUST NOT leak
        val activeMulti = FolderLibraryDeduplicator.buildActiveUserLibrary(
            folders = listOf(fReggaeton, fSalsa, fVallenato),
            folderTracksByFolderId = map,
            individualImports = emptyList(),
            mediaStoreScanned = mediaStoreExternal
        )
        assertEquals(setOf("rg1", "sa1"), activeMulti.map { it.id }.toSet())
        assertTrue("Deselected folder must never appear", activeMulti.none { it.id == "va1" })
        assertTrue("MediaStore must never leak when folders are selected", activeMulti.none { it.id == "ms1" })

        // Solo folder: only Salsa selected
        val activeSolo = FolderLibraryDeduplicator.buildActiveUserLibrary(
            folders = listOf(
                fReggaeton.copy(isSelected = false),
                fSalsa.copy(isSelected = true),
                fVallenato.copy(isSelected = false)
            ),
            folderTracksByFolderId = map,
            individualImports = emptyList(),
            mediaStoreScanned = mediaStoreExternal
        )
        assertEquals(listOf("sa1"), activeSolo.map { it.id })
    }

    @Test
    fun testFolder04_deduplicateNestedFoldersAndIndividualImportsPreferringReadyAnalysis() {
        val fParent = makeFolder("content://tree/Music", "Music", selected = true)
        val fChild = makeFolder("content://tree/Music%2FGuaracha", "Guaracha", selected = true)

        // Same physical file discovered in parent folder (PENDING), child folder (READY), and individual import (PENDING)
        val dupParent = makeTrack("id_parent", "Aleteo Hit", fParent.id, sizeBytes = 5_123_456L, lastModMs = 1_700_000_000L, ready = false)
        val dupChild = makeTrack("id_child", "Aleteo Hit", fChild.id, sizeBytes = 5_123_456L, lastModMs = 1_700_000_000L, ready = true)
        val dupIndiv = makeTrack("id_indiv", "Aleteo Hit", null, sizeBytes = 5_123_456L, lastModMs = 1_700_000_000L, isIndividual = true, ready = false)
        val unique = makeTrack("id_unique", "Otro Tema", fParent.id, sizeBytes = 3_900_000L, lastModMs = 1_700_000_111L, ready = true)

        val result = FolderLibraryDeduplicator.buildActiveUserLibrary(
            folders = listOf(fParent, fChild),
            folderTracksByFolderId = mapOf(
                fParent.id to listOf(dupParent, unique),
                fChild.id to listOf(dupChild)
            ),
            individualImports = listOf(dupIndiv),
            mediaStoreScanned = emptyList()
        )

        assertEquals("Duplicate across nested folders + individual import must collapse to 1", 2, result.size)
        val kept = result.first { it.title == "Aleteo Hit" }
        assertTrue("Deduplicator should prefer the READY analyzed entry", kept.isAnalysisReady)
    }

    @Test
    fun testFolder05_revokedPermissionFolderExcludedGracefully() {
        val fOk = makeFolder("content://tree/Ok", "Fiesta", selected = true, status = FolderStatus.READY)
        val fRevoked = makeFolder("content://tree/Revoked", "SDCard", selected = true, status = FolderStatus.PERMISSION_REVOKED)

        val active = FolderLibraryDeduplicator.buildActiveUserLibrary(
            folders = listOf(fOk, fRevoked),
            folderTracksByFolderId = mapOf(
                fOk.id to listOf(makeTrack("ok1", "Tema Ok", fOk.id)),
                fRevoked.id to listOf(makeTrack("rv1", "Tema Revocado", fRevoked.id))
            ),
            individualImports = emptyList(),
            mediaStoreScanned = emptyList()
        )

        assertEquals(listOf("ok1"), active.map { it.id })
    }

    @Test
    fun testFolder06_removeFolderDoesNotAffectOtherFoldersOrIndividualImports() {
        val store = InMemoryLibraryPersistence()
        val f1 = makeFolder("content://tree/F1", "F1", selected = true)
        val f2 = makeFolder("content://tree/F2", "F2", selected = true)
        val indiv = makeTrack("ind1", "Suelto", null, isIndividual = true)

        store.upsertFolder(f1)
        store.upsertFolder(f2)
        store.replaceFolderTracks(f1.id, listOf(makeTrack("f1_a", "A", f1.id)))
        store.replaceFolderTracks(f2.id, listOf(makeTrack("f2_b", "B", f2.id)))
        store.upsertIndividualTrack(indiv)

        // Remove f1 from library metadata only (never touches OS files)
        store.deleteFolder(f1.id)

        assertEquals(listOf(f2.id), store.loadFolders().map { it.id })
        assertTrue(store.loadTracksForFolder(f1.id).isEmpty())
        assertEquals(1, store.loadTracksForFolder(f2.id).size)
        assertTrue(store.loadAllStoredTracks().any { it.id == "ind1" })
    }

    @Test
    fun testFolder07_deviceScanRejectsWhatsAppWhileSafFoldersAllowShortDjEdits() {
        // Automatic MediaStore device scan still blocks WhatsApp voice notes & short notifications
        assertFalse(
            "WhatsApp audio must be excluded from automatic device scan",
            MediaLibraryFilter.isMusicCandidate(
                relativePath = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/",
                dataPath = null,
                bucketName = "WhatsApp Voice Notes",
                displayName = "PTT-20260501-WA0042.opus",
                title = "PTT-20260501-WA0042",
                artist = "<unknown>",
                mimeType = "audio/ogg",
                durationMs = 15_000L
            )
        )

        // Intentional SAF folder MUST allow short DJ edits, intros, and acapellas (<60s)!
        assertTrue("MP3 short DJ intro must be accepted in SAF folder", FolderMusicScanner.isAudioDocument("Intro_15s_Edit.mp3", "audio/mpeg"))
        assertTrue("FLAC edit must be accepted in SAF folder", FolderMusicScanner.isAudioDocument("Guaracha_Drop_35s.flac", "audio/flac"))
        assertTrue("WAV tool with fallback extension accepted", FolderMusicScanner.isAudioDocument("DJ_Tool_20s.wav", "application/octet-stream"))
        assertFalse("Subdirectory mime must not be treated as audio file", FolderMusicScanner.isAudioDocument("Subfolder", "vnd.android.document/directory"))
        assertFalse("Video file must not be treated as audio", FolderMusicScanner.isAudioDocument("clip.mp4", "video/mp4"))
    }

    @Test
    fun testFolder08_deselectedFolderTracksNeverPickedForQueueOrAuxDeckC() {
        val fActive = makeFolder("content://tree/Active", "Activa", selected = true)
        val fOff = makeFolder("content://tree/Off", "Desactivada", selected = false)

        val t1 = makeTrack("a1", "Active 1", fActive.id, bpm = 126f)
        val t2 = makeTrack("a2", "Active 2", fActive.id, bpm = 128f)
        val t3 = makeTrack("a3", "Active 3", fActive.id, bpm = 127f)
        val tOff = makeTrack("off1", "Off Track", fOff.id, bpm = 126f)

        val activePool = FolderLibraryDeduplicator.buildActiveUserLibrary(
            folders = listOf(fActive, fOff),
            folderTracksByFolderId = mapOf(
                fActive.id to listOf(t1, t2, t3),
                fOff.id to listOf(tOff)
            ),
            individualImports = emptyList(),
            mediaStoreScanned = emptyList()
        )

        val next = MixPlanner.selectNextTrack(t1, queue = listOf(tOff, t2), pool = activePool, harmonicFlowEnabled = true)
        assertNotNull(next)
        assertEquals("Queue leak from deselected folder must be rejected", "a2", next!!.id)

        val plan = MixPlanner.buildMixPlan(
            outgoingTrack = t1,
            incomingTrack = t2,
            playbackContext = PlaybackContext(DeckId.A, DeckId.B, 30_000L, t1.durationMs, 126f),
            userPreferences = AutoDjUserPreferences(),
            auxCandidates = activePool
        )
        assertTrue("Aux Deck C must never select a track from a deselected folder", plan.auxTrackId != "off1")
    }

    @Test
    fun testFolder09_largeLibraryOver300TracksNotSilentlyTruncated() {
        val fBig = makeFolder("content://tree/BigCollection", "Coleccion DJ", selected = true, trackCount = 450)
        val tracks = (1..450).map { i ->
            makeTrack(
                id = "big_$i",
                title = "Track $i",
                folderId = fBig.id,
                sizeBytes = 3_000_000L + i * 1000L,
                lastModMs = 1_700_000_000_000L + i,
                ready = (i <= 20)
            )
        }
        val store = InMemoryLibraryPersistence()
        store.upsertFolder(fBig)
        store.replaceFolderTracks(fBig.id, tracks)

        val active = FolderLibraryDeduplicator.buildActiveUserLibrary(
            folders = store.loadFolders(),
            folderTracksByFolderId = mapOf(fBig.id to store.loadTracksForFolder(fBig.id)),
            individualImports = emptyList(),
            mediaStoreScanned = emptyList()
        )

        assertEquals("All 450 songs must be preserved without any 300-song cap", 450, active.size)
    }
}
