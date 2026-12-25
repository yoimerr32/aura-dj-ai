package com.auradj.ai.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import com.auradj.ai.data.FolderLibraryDeduplicator
import com.auradj.ai.data.LibraryPersistence
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.FolderStatus
import com.auradj.ai.model.MusicFolderEntry
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

data class FolderScanResult(
    val folder: MusicFolderEntry,
    val tracks: List<TrackInfo>,
    val addedCount: Int,
    val removedCount: Int
)

/**
 * Fast, incremental Android Storage Access Framework (SAF) directory scanner using
 * [DocumentsContract] directly (1 binder IPC per subfolder instead of N per file).
 *
 * - Never relies on absolute filesystem paths (`content://` URIs only).
 * - Never requires `MANAGE_EXTERNAL_STORAGE`.
 * - No silent 300-song cap and no forced 60-second minimum on intentional folders.
 * - Handles revoked permissions, missing folders, disconnected storage, and corrupt files.
 */
object FolderMusicScanner {

    private val audioExtensions = setOf(
        "mp3", "wav", "m4a", "aac", "flac", "ogg", "opus", "aiff", "aif", "wma", "mp4"
    )

    private val childProjection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )

    fun isAudioDocument(displayName: String?, mimeType: String?): Boolean {
        val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()
        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) return false
        if (mime.startsWith("audio/")) return true
        val ext = displayName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()
        return ext in audioExtensions && !mime.startsWith("video/")
    }

    fun resolveFolderDisplayName(context: Context, treeUri: Uri): String {
        try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
            // Fallback: extract trailing segment from documentId (e.g. "primary:Music/Reggaeton" -> "Reggaeton")
            val seg = docId.substringAfterLast(':').substringAfterLast('/')
            if (seg.isNotBlank()) return seg
        } catch (_: Throwable) {
        }
        return treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/') ?: "Carpeta musical"
    }

    fun hasPersistedReadPermission(context: Context, treeUriString: String): Boolean {
        return try {
            val target = Uri.parse(treeUriString)
            context.contentResolver.persistedUriPermissions.any { perm ->
                perm.isReadPermission && perm.uri == target
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Scans a SAF folder incrementally on [Dispatchers.IO], preserving cached analyses from
     * [persistence] for unchanged files and reporting incremental discovery progress.
     */
    suspend fun scanFolder(
        context: Context,
        folder: MusicFolderEntry,
        persistence: LibraryPersistence,
        previousTracks: List<TrackInfo>,
        onProgress: (discovered: Int, processed: Int) -> Unit = { _, _ -> },
        onIncrementalBatch: (List<TrackInfo>) -> Unit = {}
    ): FolderScanResult = withContext(Dispatchers.IO) {
        val treeUri = Uri.parse(folder.treeUri)

        // Verify persisted permission first (handles revoked permissions cleanly)
        val hasPerm = hasPersistedReadPermission(context, folder.treeUri)
        if (!hasPerm) {
            val revoked = folder.copy(
                status = FolderStatus.PERMISSION_REVOKED,
                errorMessage = "Permiso revocado. Vuelve a seleccionar la carpeta."
            )
            return@withContext FolderScanResult(revoked, emptyList(), 0, previousTracks.size)
        }

        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: Throwable) {
            val err = folder.copy(
                status = FolderStatus.MISSING,
                errorMessage = "Carpeta no disponible o almacenamiento desconectado."
            )
            return@withContext FolderScanResult(err, emptyList(), 0, previousTracks.size)
        }

        val prevByStableKey = previousTracks.associateBy { it.stableKey.ifBlank { it.id } }
        val discoveredTracks = ArrayList<TrackInfo>(128)
        val visitedDirs = HashSet<String>()
        val dirQueue = ArrayDeque<String>()
        dirQueue.add(rootDocId)
        visitedDirs.add(rootDocId)

        var discoveredCount = 0
        var processedCount = 0
        var rootAccessible = false

        try {
            while (dirQueue.isNotEmpty()) {
                coroutineContext.ensureActive()
                val currentDirId = dirQueue.removeFirst()
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, currentDirId)

                val cursor = try {
                    context.contentResolver.query(childrenUri, childProjection, null, null, null)
                } catch (se: SecurityException) {
                    val revoked = folder.copy(
                        status = FolderStatus.PERMISSION_REVOKED,
                        errorMessage = "Permiso revocado por Android."
                    )
                    return@withContext FolderScanResult(revoked, emptyList(), 0, previousTracks.size)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }

                if (cursor == null) {
                    if (!rootAccessible && currentDirId == rootDocId) {
                        val missing = folder.copy(
                            status = FolderStatus.MISSING,
                            errorMessage = "Carpeta eliminada o tarjeta SD desconectada."
                        )
                        return@withContext FolderScanResult(missing, emptyList(), 0, previousTracks.size)
                    }
                    continue
                }
                rootAccessible = true

                cursor.use { c ->
                    val idCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val modCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                    while (c.moveToNext()) {
                        coroutineContext.ensureActive()
                        if (idCol < 0) continue
                        val docId = c.getString(idCol) ?: continue
                        val name = if (nameCol >= 0) c.getString(nameCol) else null
                        val mime = if (mimeCol >= 0) c.getString(mimeCol) else null

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (folder.includeSubfolders && docId !in visitedDirs) {
                                visitedDirs.add(docId)
                                dirQueue.addLast(docId)
                            }
                            continue
                        }

                        if (!isAudioDocument(name, mime)) continue

                        val sizeBytes = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol) else 0L
                        val lastMod = if (modCol >= 0 && !c.isNull(modCol)) c.getLong(modCol) else 0L
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val uriStr = docUri.toString()
                        val displayName = name?.takeIf { it.isNotBlank() } ?: "Audio"
                        val stableKey = FolderLibraryDeduplicator.computeStableFileKey(displayName, sizeBytes, lastMod, uriStr)

                        discoveredCount++

                        // Reuse prior track metadata if file is unchanged (fast incremental refresh!)
                        val prev = prevByStableKey[stableKey]
                        val track = if (prev != null && prev.fileSizeBytes == sizeBytes && prev.lastModifiedMs == lastMod) {
                            val cachedAnalysis = prev.analysis
                                ?: persistence.loadCachedAnalysis(stableKey, sizeBytes, lastMod)
                            prev.copy(
                                source = TrackSource.LocalUri(uriStr),
                                folderId = folder.id,
                                analysisState = if (cachedAnalysis != null) AnalysisState.READY else prev.analysisState,
                                analysis = cachedAnalysis
                            )
                        } else {
                            // Fast lightweight metadata (duration/artist/title); falls back cleanly on corrupt files
                            val (title, artist, genre, durationMs) = readFastAudioTags(context, docUri, displayName)
                            val cachedAnalysis = persistence.loadCachedAnalysis(stableKey, sizeBytes, lastMod)
                            TrackInfo(
                                id = "fld_${UUID.nameUUIDFromBytes(uriStr.toByteArray())}",
                                title = title,
                                artist = artist,
                                genre = genre,
                                durationMs = durationMs,
                                source = TrackSource.LocalUri(uriStr),
                                isDemo = false,
                                analysisState = if (cachedAnalysis != null) AnalysisState.READY else AnalysisState.PENDING,
                                analysis = cachedAnalysis,
                                folderId = folder.id,
                                fileSizeBytes = sizeBytes,
                                lastModifiedMs = lastMod,
                                stableKey = stableKey,
                                isIndividualImport = false
                            )
                        }

                        discoveredTracks.add(track)
                        processedCount++

                        if (processedCount % 25 == 0) {
                            onProgress(discoveredCount, processedCount)
                            onIncrementalBatch(discoveredTracks.toList())
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val errored = folder.copy(
                status = FolderStatus.ERROR,
                errorMessage = "Error explorando carpeta: ${e.message}"
            )
            return@withContext FolderScanResult(errored, discoveredTracks, 0, 0)
        }

        onProgress(discoveredCount, processedCount)

        val newKeys = discoveredTracks.map { it.stableKey }.toSet()
        val oldKeys = prevByStableKey.keys
        val addedCount = (newKeys - oldKeys).size
        val removedCount = (oldKeys - newKeys).size

        val updatedFolder = folder.copy(
            displayName = resolveFolderDisplayName(context, treeUri),
            trackCount = discoveredTracks.size,
            status = FolderStatus.READY,
            lastScannedMs = System.currentTimeMillis(),
            errorMessage = null
        )

        FolderScanResult(
            folder = updatedFolder,
            tracks = discoveredTracks,
            addedCount = addedCount,
            removedCount = removedCount
        )
    }

    private data class FastTags(val title: String, val artist: String, val genre: String, val durationMs: Long)

    private fun readFastAudioTags(context: Context, uri: Uri, displayName: String): FastTags {
        var title = displayName.substringBeforeLast('.')
        var artist = "Carpeta Local"
        var genre = ""
        var durationMs = 0L
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }?.let { title = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }?.let { artist = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
                ?.takeIf { it.isNotBlank() }?.let { genre = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it > 0L }?.let { durationMs = it }
        } catch (_: Throwable) {
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }
        return FastTags(title, artist, genre, durationMs)
    }
}
