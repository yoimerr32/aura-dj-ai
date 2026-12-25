package com.auradj.ai.viewmodel

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.auradj.ai.ai.AutoDjController
import com.auradj.ai.audio.AnalysisPriority
import com.auradj.ai.audio.AudioDecoder
import com.auradj.ai.audio.BackgroundAnalysisManager
import com.auradj.ai.audio.DemoTrackGenerator
import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.FolderMusicScanner
import com.auradj.ai.audio.MediaLibraryFilter
import com.auradj.ai.audio.PcmMemoryCache
import com.auradj.ai.audio.SyncMode
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.data.FolderLibraryDeduplicator
import com.auradj.ai.data.LibraryPersistence
import com.auradj.ai.data.SqliteLibraryPersistence
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.AppMode
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DjConsoleState
import com.auradj.ai.model.DjEnergyBias
import com.auradj.ai.model.FolderScanProgress
import com.auradj.ai.model.FolderStatus
import com.auradj.ai.model.MusicFolderEntry
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.QuickActionType
import com.auradj.ai.model.SessionStylePreferences
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DjViewModel(application: Application) : AndroidViewModel(application) {

    private val persistence: LibraryPersistence = SqliteLibraryPersistence(application)
    private val engine = DjAudioEngine(44100)
    private val pcmCache = PcmMemoryCache(PcmMemoryCache.DEFAULT_MAX_BYTES)
    private val inFlightDecodes = HashMap<String, CompletableDeferred<PcmAudioTrack>>()

    // Source-segregated track stores so active folders NEVER leak MediaStore or deselected folders
    private val folderTracksByFolderId = LinkedHashMap<String, List<TrackInfo>>()
    private val individualImports = mutableListOf<TrackInfo>()
    private val mediaStoreScanned = mutableListOf<TrackInfo>()

    private val _uiState = MutableStateFlow(DjConsoleState())
    val uiState: StateFlow<DjConsoleState> = _uiState.asStateFlow()

    private val analysisManager = BackgroundAnalysisManager(
        scope = viewModelScope,
        analyzerFn = { track -> performBackgroundAnalysis(track) },
        onStateUpdate = { trackId, state, analysis, durationMs, error ->
            applyTrackAnalysisUpdate(trackId, state, analysis, durationMs, error)
        },
        maxConcurrency = 1
    )

    private fun getEligiblePool(): List<TrackInfo> {
        val s = _uiState.value
        return when {
            s.folders.any { it.isSelected } -> s.userLibrary // Strictly active folders (+ individual imports), NEVER demos or MediaStore!
            s.userLibrary.isNotEmpty() && !s.includeDemosInAutoDj -> s.userLibrary
            s.userLibrary.isNotEmpty() && s.includeDemosInAutoDj -> s.userLibrary + s.demoLibrary
            else -> s.demoLibrary
        }
    }

    private fun findTrackById(id: String): TrackInfo? {
        val s = _uiState.value
        return s.userLibrary.firstOrNull { it.id == id }
            ?: s.demoLibrary.firstOrNull { it.id == id }
            ?: s.queue.firstOrNull { it.id == id }
    }

    private fun updatePinnedCacheIds(extraIds: Set<String> = emptySet()) {
        val pinned = HashSet<String>(extraIds)
        engine.deckA.loadedTrack?.info?.id?.let { pinned.add(it) }
        engine.deckB.loadedTrack?.info?.id?.let { pinned.add(it) }
        engine.deckC.loadedTrack?.info?.id?.let { pinned.add(it) }
        _uiState.value.autoDj.currentPlan?.let { plan ->
            if (plan.incomingTrackId.isNotBlank()) pinned.add(plan.incomingTrackId)
            plan.auxTrackId?.let { pinned.add(it) }
        }
        pcmCache.setPinnedIds(pinned)
    }

    private val autoDj = AutoDjController(
        engine = engine,
        scope = viewModelScope,
        onGetActiveQueue = { _uiState.value.queue },
        onGetEligiblePool = { getEligiblePool() },
        onGetTrackById = { id -> findTrackById(id) },
        onResolveTrack = { info ->
            try {
                resolvePcm(info)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        },
        onRequestPreload = { info, isAux -> requestSilentPreload(info, isAux) },
        onIsPcmCached = { id -> pcmCache.contains(id) },
        onRequestAnalysisPriority = { tracks, userReqId ->
            val gen = analysisManager.currentGeneration()
            val prioritized = tracks.mapIndexed { idx, t ->
                val prio = when {
                    t.id == userReqId -> AnalysisPriority.USER_REQUESTED_NEXT
                    idx < 4 -> AnalysisPriority.QUEUE_TOP_FOUR
                    else -> AnalysisPriority.LIBRARY_BACKGROUND
                }
                t to prio
            }
            analysisManager.schedule(prioritized, gen)
        },
        onConsumeFromQueue = { consumedId ->
            _uiState.update { cur ->
                val item = cur.queue.firstOrNull { it.id == consumedId }
                val remaining = cur.queue.filterNot { it.id == consumedId }
                cur.copy(queue = if (item != null) remaining + item else remaining)
            }
            scheduleLibraryAnalysisPriorities()
        },
        onStateChanged = { autoState ->
            _uiState.update { it.copy(autoDj = autoState) }
        }
    )

    init {
        engine.start()
        autoDj.startMonitor()
        startUiRefreshLoop()
        observeAnalysisProgress()
        initializeLibrary()
    }

    private fun observeAnalysisProgress() {
        viewModelScope.launch {
            analysisManager.progress.collect { progress ->
                _uiState.update { it.copy(analysisProgress = progress) }
            }
        }
    }

    private fun startUiRefreshLoop() {
        viewModelScope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(33)
                val aState = engine.deckA.toUiState()
                val bState = engine.deckB.toUiState()
                val cState = engine.deckC.toUiState()
                val masterDeck = if (_uiState.value.autoDj.masterDeck == DeckId.A) aState else bState
                _uiState.update { cur ->
                    cur.copy(
                        deckA = aState,
                        deckB = bState,
                        deckC = cState,
                        crossfader = engine.crossfader,
                        deckCVolume = engine.deckCMixLevel,
                        masterVolume = engine.masterVolume,
                        masterVuLeft = engine.masterVuLeft.coerceIn(0f, 1f),
                        masterVuRight = engine.masterVuRight.coerceIn(0f, 1f),
                        masterBpm = masterDeck.effectiveBpm
                    )
                }
            }
        }
    }

    private fun initializeLibrary() {
        viewModelScope.launch {
            try {
                // 1. Restore saved Session Style preferences from SQLite
                val savedStyle = withContext(Dispatchers.IO) { persistence.loadSessionStyle() }
                autoDj.setSessionStyle(savedStyle)

                // 2. Load lightweight demo catalog (zero PCM synthesis at startup)
                val demoCatalog = DemoTrackGenerator.getDemoCatalog()
                _uiState.update {
                    it.copy(
                        demoLibrary = demoCatalog,
                        isLoading = false,
                        loadingMessage = ""
                    )
                }

                // 3. Restore registered SAF folders & stored tracks + cached analyses from SQLite!
                val restoredFolders = withContext(Dispatchers.IO) { persistence.loadFolders() }
                val restoredTracks = withContext(Dispatchers.IO) { persistence.loadAllStoredTracks() }

                val ctx = getApplication<Application>()
                val validatedFolders = restoredFolders.map { f ->
                    val hasPerm = FolderMusicScanner.hasPersistedReadPermission(ctx, f.treeUri)
                    if (!hasPerm) {
                        val revoked = f.copy(
                            status = FolderStatus.PERMISSION_REVOKED,
                            errorMessage = "Permiso revocado. Vuelve a añadir la carpeta."
                        )
                        withContext(Dispatchers.IO) { persistence.upsertFolder(revoked) }
                        revoked
                    } else f
                }

                synchronized(folderTracksByFolderId) {
                    folderTracksByFolderId.clear()
                    individualImports.clear()
                    for (t in restoredTracks) {
                        if (t.isIndividualImport || t.folderId == null) {
                            individualImports.add(t)
                        } else {
                            val list = folderTracksByFolderId.getOrPut(t.folderId) { mutableListOf() }.toMutableList()
                            list.add(t)
                            folderTracksByFolderId[t.folderId] = list
                        }
                    }
                }

                if (validatedFolders.isNotEmpty() || individualImports.isNotEmpty()) {
                    _uiState.update { it.copy(folders = validatedFolders) }
                    rebuildActiveUserLibrary(preloadIdleDecks = true)
                    // Background incremental refresh of selected valid folders to detect added/removed files
                    validatedFolders.filter { it.isSelected && it.status == FolderStatus.READY }.forEach { folder ->
                        refreshFolder(folder.id, silent = true)
                    }
                } else {
                    // Only run MediaStore device scan automatically if user has NO folders configured
                    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Manifest.permission.READ_MEDIA_AUDIO
                    } else {
                        Manifest.permission.READ_EXTERNAL_STORAGE
                    }
                    if (ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED) {
                        scanDeviceMusicLibrary(silentIfEmpty = true)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(isLoading = false, statusBanner = "Error de inicio: ${e.message}")
                }
            }
        }
    }

    // ==================== MODULE 1: SAF FOLDER LIBRARY ====================

    fun addMusicFolder(treeUri: Uri) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            try {
                ctx.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Throwable) {
                // Provider may grant temporary access or already hold persisted grant
            }

            val uriStr = treeUri.toString()
            val folderId = FolderLibraryDeduplicator.stableFolderId(uriStr)
            val existing = _uiState.value.folders.firstOrNull { it.id == folderId }
            val displayName = withContext(Dispatchers.IO) {
                FolderMusicScanner.resolveFolderDisplayName(ctx, treeUri)
            }

            val folder = existing?.copy(
                displayName = displayName,
                isSelected = true,
                status = FolderStatus.SCANNING,
                errorMessage = null
            ) ?: MusicFolderEntry(
                id = folderId,
                treeUri = uriStr,
                displayName = displayName,
                includeSubfolders = true,
                isSelected = true,
                trackCount = 0,
                status = FolderStatus.SCANNING
            )

            withContext(Dispatchers.IO) { persistence.upsertFolder(folder) }
            _uiState.update { cur ->
                val others = cur.folders.filterNot { it.id == folderId }
                cur.copy(folders = (others + folder).sortedBy { it.displayName.lowercase() })
            }

            refreshFolder(folderId, silent = false)
        }
    }

    fun toggleFolderSelected(folderId: String) {
        viewModelScope.launch {
            val updated = _uiState.value.folders.map { f ->
                if (f.id == folderId) f.copy(isSelected = !f.isSelected) else f
            }
            updated.firstOrNull { it.id == folderId }?.let { f ->
                withContext(Dispatchers.IO) { persistence.upsertFolder(f) }
            }
            _uiState.update { it.copy(folders = updated) }
            rebuildActiveUserLibrary(preloadIdleDecks = true)
        }
    }

    fun selectOnlyFolder(folderId: String) {
        viewModelScope.launch {
            val updated = _uiState.value.folders.map { f ->
                f.copy(isSelected = f.id == folderId)
            }
            withContext(Dispatchers.IO) {
                updated.forEach { persistence.upsertFolder(it) }
            }
            _uiState.update { it.copy(folders = updated) }
            rebuildActiveUserLibrary(preloadIdleDecks = true)
            val targetName = updated.firstOrNull { it.id == folderId }?.displayName ?: "carpeta"
            _uiState.update { it.copy(statusBanner = "Mezclando solo '$targetName'") }
        }
    }

    fun toggleFolderIncludeSubfolders(folderId: String) {
        viewModelScope.launch {
            val target = _uiState.value.folders.firstOrNull { it.id == folderId } ?: return@launch
            val toggled = target.copy(includeSubfolders = !target.includeSubfolders, status = FolderStatus.SCANNING)
            withContext(Dispatchers.IO) { persistence.upsertFolder(toggled) }
            _uiState.update { cur ->
                cur.copy(folders = cur.folders.map { if (it.id == folderId) toggled else it })
            }
            refreshFolder(folderId, silent = false)
        }
    }

    fun refreshFolder(folderId: String, silent: Boolean = false) {
        viewModelScope.launch {
            val folder = _uiState.value.folders.firstOrNull { it.id == folderId } ?: return@launch
            val prevTracks = synchronized(folderTracksByFolderId) { folderTracksByFolderId[folderId].orEmpty() }

            _uiState.update { cur ->
                cur.copy(
                    folders = cur.folders.map { if (it.id == folderId) it.copy(status = FolderStatus.SCANNING) else it },
                    folderScanProgress = FolderScanProgress(true, folder.displayName, 0, 0)
                )
            }

            val result = try {
                FolderMusicScanner.scanFolder(
                    context = getApplication(),
                    folder = folder,
                    persistence = persistence,
                    previousTracks = prevTracks,
                    onProgress = { discovered, processed ->
                        _uiState.update {
                            it.copy(folderScanProgress = FolderScanProgress(true, folder.displayName, discovered, processed))
                        }
                    },
                    onIncrementalBatch = { batch ->
                        synchronized(folderTracksByFolderId) {
                            folderTracksByFolderId[folderId] = batch
                        }
                        if (folder.isSelected) {
                            rebuildActiveUserLibrary(preloadIdleDecks = false)
                        }
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        folderScanProgress = FolderScanProgress(),
                        statusBanner = "Error actualizando '${folder.displayName}': ${e.message}"
                    )
                }
                return@launch
            }

            synchronized(folderTracksByFolderId) {
                folderTracksByFolderId[folderId] = result.tracks
            }
            withContext(Dispatchers.IO) {
                persistence.upsertFolder(result.folder)
                persistence.replaceFolderTracks(folderId, result.tracks)
            }

            _uiState.update { cur ->
                val banner = when {
                    result.folder.status != FolderStatus.READY -> result.folder.errorMessage
                    silent -> cur.statusBanner
                    else -> "'${result.folder.displayName}': ${result.tracks.size} canciones" +
                        (if (result.addedCount > 0 || result.removedCount > 0) " (+${result.addedCount}/-${result.removedCount})" else "")
                }
                cur.copy(
                    folders = cur.folders.map { if (it.id == folderId) result.folder else it },
                    folderScanProgress = FolderScanProgress(),
                    statusBanner = banner
                )
            }

            rebuildActiveUserLibrary(preloadIdleDecks = !silent)
        }
    }

    /**
     * Removes a folder from AURA's library WITHOUT deleting any original files on the device.
     */
    fun removeFolderFromLibrary(folderId: String) {
        viewModelScope.launch {
            val removedName = _uiState.value.folders.firstOrNull { it.id == folderId }?.displayName ?: "carpeta"
            synchronized(folderTracksByFolderId) {
                folderTracksByFolderId.remove(folderId)
            }
            withContext(Dispatchers.IO) {
                persistence.deleteFolder(folderId)
            }
            _uiState.update { cur ->
                cur.copy(
                    folders = cur.folders.filterNot { it.id == folderId },
                    statusBanner = "'$removedName' quitada de la biblioteca (archivos originales intactos)"
                )
            }
            rebuildActiveUserLibrary(preloadIdleDecks = false)
        }
    }

    private fun rebuildActiveUserLibrary(preloadIdleDecks: Boolean) {
        val currentFolders = _uiState.value.folders
        val activeTracks = synchronized(folderTracksByFolderId) {
            FolderLibraryDeduplicator.buildActiveUserLibrary(
                folders = currentFolders,
                folderTracksByFolderId = folderTracksByFolderId,
                individualImports = individualImports.toList(),
                mediaStoreScanned = mediaStoreScanned.toList()
            )
        }

        val activeIds = activeTracks.map { it.id }.toSet()
        val selectedFolders = currentFolders.filter { it.isSelected && it.status != FolderStatus.PERMISSION_REVOKED }
        val sourceSummary = when {
            selectedFolders.size == 1 -> "Carpeta: ${selectedFolders.first().displayName} (${activeTracks.size})"
            selectedFolders.size > 1 -> "${selectedFolders.size} carpetas activas (${activeTracks.size})"
            activeTracks.isNotEmpty() -> "Biblioteca local (${activeTracks.size})"
            else -> "Sin música cargada"
        }

        _uiState.update { cur ->
            // Strictly purge any track from deselected folders or demos out of queue!
            val preservedQueue = cur.queue.filter { it.id in activeIds }
            val preservedIds = preservedQueue.map { it.id }.toSet()
            val newlyAdded = activeTracks.filter { it.id !in preservedIds }
            cur.copy(
                userLibrary = activeTracks,
                queue = preservedQueue + newlyAdded,
                activeSourceSummary = sourceSummary,
                includeDemosInAutoDj = false
            )
        }

        // Evict idle decks holding deselected-folder tracks or demos so they can never sneak into mixes
        if (engine.deckC.loadedTrack != null && !engine.deckC.isPlaying) {
            val idC = engine.deckC.loadedTrack?.info?.id
            if (idC != null && idC !in activeIds) engine.deckC.unloadTrack()
        }
        if (engine.deckB.loadedTrack != null && !engine.deckB.isPlaying) {
            val idB = engine.deckB.loadedTrack?.info?.id
            if (idB != null && idB !in activeIds) engine.deckB.unloadTrack()
        }
        if (engine.deckA.loadedTrack != null && !engine.deckA.isPlaying) {
            val idA = engine.deckA.loadedTrack?.info?.id
            if (idA != null && idA !in activeIds) engine.deckA.unloadTrack()
        }

        updatePinnedCacheIds()
        pcmCache.clearUnpinned()
        analysisManager.bumpGeneration()
        autoDj.invalidatePlan("Fuentes activas actualizadas")

        if (preloadIdleDecks && activeTracks.isNotEmpty()) {
            viewModelScope.launch {
                if (!engine.deckA.isPlaying && engine.deckA.loadedTrack == null) {
                    try {
                        val firstPcm = resolvePcm(activeTracks[0])
                        engine.deckA.loadTrack(firstPcm, autoSeekMs = firstPcm.info.mixInMsOrZero)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {}
                }
                if (activeTracks.size >= 2 && !engine.deckB.isPlaying && engine.deckB.loadedTrack == null) {
                    try {
                        val secondPcm = resolvePcm(activeTracks[1])
                        engine.deckB.loadTrack(secondPcm, autoSeekMs = secondPcm.info.mixInMsOrZero)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {}
                }
                updatePinnedCacheIds()
            }
        }
        scheduleLibraryAnalysisPriorities()
    }

    // ==================== BACKGROUND ANALYSIS & PCM CACHE ====================

    private suspend fun performBackgroundAnalysis(track: TrackInfo): Pair<MusicalAnalysis, Long> {
        return when (val src = track.source) {
            is TrackSource.Demo -> {
                val existing = track.analysis
                if (existing != null) existing to track.durationMs
                else {
                    val generated = DemoTrackGenerator.getOrGenerate(src.demoId)
                    generated.info.analysis!! to generated.durationMs
                }
            }
            is TrackSource.LocalUri -> {
                // Check persistent SQLite analysis cache first!
                val stableKey = track.stableKey.ifBlank { track.id }
                val fromDb = withContext(Dispatchers.IO) {
                    persistence.loadCachedAnalysis(stableKey, track.fileSizeBytes, track.lastModifiedMs)
                }
                if (fromDb != null) {
                    return fromDb to track.durationMs
                }
                val (analysis, durMs) = AudioDecoder.analyzeOnly(getApplication(), track)
                withContext(Dispatchers.IO) {
                    persistence.saveCachedAnalysis(stableKey, track.fileSizeBytes, track.lastModifiedMs, analysis)
                }
                analysis to durMs
            }
        }
    }

    private fun applyTrackAnalysisUpdate(
        trackId: String,
        newState: AnalysisState,
        analysis: MusicalAnalysis?,
        durationMs: Long?,
        error: String?
    ) {
        var updatedTrack: TrackInfo? = null
        fun updateList(list: List<TrackInfo>): List<TrackInfo> = list.map { t ->
            if (t.id == trackId) {
                val merged = t.copy(
                    durationMs = durationMs?.takeIf { it > 0L } ?: t.durationMs,
                    analysisState = newState,
                    analysis = if (newState == AnalysisState.READY) analysis else t.analysis,
                    analysisError = error
                )
                updatedTrack = merged
                merged
            } else t
        }

        synchronized(folderTracksByFolderId) {
            for (key in folderTracksByFolderId.keys.toList()) {
                val cur = folderTracksByFolderId[key] ?: continue
                if (cur.any { it.id == trackId }) {
                    folderTracksByFolderId[key] = updateList(cur)
                }
            }
            for (i in individualImports.indices) {
                if (individualImports[i].id == trackId) {
                    val t = individualImports[i]
                    individualImports[i] = t.copy(
                        durationMs = durationMs?.takeIf { it > 0L } ?: t.durationMs,
                        analysisState = newState,
                        analysis = if (newState == AnalysisState.READY) analysis else t.analysis,
                        analysisError = error
                    )
                }
            }
            for (i in mediaStoreScanned.indices) {
                if (mediaStoreScanned[i].id == trackId) {
                    val t = mediaStoreScanned[i]
                    mediaStoreScanned[i] = t.copy(
                        durationMs = durationMs?.takeIf { it > 0L } ?: t.durationMs,
                        analysisState = newState,
                        analysis = if (newState == AnalysisState.READY) analysis else t.analysis,
                        analysisError = error
                    )
                }
            }
        }

        _uiState.update { cur ->
            cur.copy(
                userLibrary = updateList(cur.userLibrary),
                queue = updateList(cur.queue)
            )
        }
        updatedTrack?.let { updated ->
            pcmCache.updateInfo(updated)
            engine.deckA.updateTrackInfoIfMatching(updated)
            engine.deckB.updateTrackInfoIfMatching(updated)
            engine.deckC.updateTrackInfoIfMatching(updated)
            if (newState == AnalysisState.READY || newState == AnalysisState.FAILED) {
                autoDj.onTrackAnalysisUpdated(updated)
            }
        }
    }

    private fun scheduleLibraryAnalysisPriorities(userRequestedId: String? = null) {
        val state = _uiState.value
        val gen = analysisManager.currentGeneration()
        val items = ArrayList<Pair<TrackInfo, AnalysisPriority>>()

        listOfNotNull(
            engine.deckA.loadedTrack?.info,
            engine.deckB.loadedTrack?.info,
            engine.deckC.loadedTrack?.info
        ).forEach { items.add(it to AnalysisPriority.CURRENT_ACTIVE) }

        if (userRequestedId != null) {
            findTrackById(userRequestedId)?.let { items.add(it to AnalysisPriority.USER_REQUESTED_NEXT) }
        }

        state.queue.take(4).forEach { items.add(it to AnalysisPriority.QUEUE_TOP_FOUR) }
        state.queue.drop(4).take(4).forEach { items.add(it to AnalysisPriority.AUX_CANDIDATE) }
        getEligiblePool().take(60).forEach { items.add(it to AnalysisPriority.LIBRARY_BACKGROUND) }

        analysisManager.schedule(items, gen)
    }

    private fun requestSilentPreload(info: TrackInfo, isAux: Boolean) {
        if (pcmCache.contains(info.id)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                updatePinnedCacheIds(setOf(info.id))
                resolvePcm(info)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun resolvePcm(info: TrackInfo): PcmAudioTrack {
        pcmCache.get(info.id)?.let { cached ->
            val latestInfo = findTrackById(info.id)
            if (latestInfo != null && latestInfo.analysisRevision > cached.info.analysisRevision) {
                val refreshed = PcmAudioTrack(latestInfo, cached.pcmStereo, cached.sampleRate)
                pcmCache.updateInfo(latestInfo)
                return refreshed
            }
            return cached
        }

        val deferred: CompletableDeferred<PcmAudioTrack>
        var isOwner = false
        synchronized(inFlightDecodes) {
            val existing = inFlightDecodes[info.id]
            if (existing != null) {
                deferred = existing
            } else {
                deferred = CompletableDeferred()
                inFlightDecodes[info.id] = deferred
                isOwner = true
            }
        }

        if (!isOwner) return deferred.await()

        return try {
            val latestInfo = findTrackById(info.id) ?: info
            val result = when (val src = latestInfo.source) {
                is TrackSource.Demo -> DemoTrackGenerator.getOrGenerate(src.demoId)
                is TrackSource.LocalUri -> {
                    val stableKey = latestInfo.stableKey.ifBlank { latestInfo.id }
                    val existingAnalysis = latestInfo.analysis
                        ?: analysisManager.getCachedAnalysis(latestInfo.id)
                        ?: withContext(Dispatchers.IO) {
                            persistence.loadCachedAnalysis(stableKey, latestInfo.fileSizeBytes, latestInfo.lastModifiedMs)
                        }
                    if (existingAnalysis == null) {
                        applyTrackAnalysisUpdate(latestInfo.id, AnalysisState.ANALYZING, null, null, null)
                    }
                    val decoded = AudioDecoder.decodeAndAnalyze(
                        context = getApplication(),
                        baseInfo = latestInfo,
                        existingAnalysis = existingAnalysis
                    )
                    decoded.info.analysis?.let { analysis ->
                        analysisManager.putCachedAnalysis(latestInfo.id, analysis)
                        withContext(Dispatchers.IO) {
                            persistence.saveCachedAnalysis(stableKey, latestInfo.fileSizeBytes, latestInfo.lastModifiedMs, analysis)
                        }
                        applyTrackAnalysisUpdate(latestInfo.id, AnalysisState.READY, analysis, decoded.durationMs, null)
                    }
                    decoded
                }
            }
            updatePinnedCacheIds(setOf(result.info.id))
            pcmCache.put(result, protectedIds = setOf(result.info.id))
            deferred.complete(result)
            result
        } catch (e: CancellationException) {
            deferred.cancel(e)
            throw e
        } catch (e: Throwable) {
            if (info.source is TrackSource.LocalUri) {
                applyTrackAnalysisUpdate(info.id, AnalysisState.FAILED, null, null, e.message ?: "No se pudo decodificar")
            }
            deferred.completeExceptionally(e)
            throw e
        } finally {
            synchronized(inFlightDecodes) {
                if (inFlightDecodes[info.id] === deferred) {
                    inFlightDecodes.remove(info.id)
                }
            }
        }
    }

    fun loadDemoSession() {
        viewModelScope.launch {
            val demos = _uiState.value.demoLibrary
            if (demos.size < 2) return@launch
            try {
                val a = resolvePcm(demos[0])
                val b = resolvePcm(demos[1])
                engine.deckA.loadTrack(a, autoSeekMs = a.info.mixInMsOrZero)
                engine.deckB.loadTrack(b, autoSeekMs = b.info.mixInMsOrZero)
                engine.crossfader = -1.0f
                updatePinnedCacheIds()
                _uiState.update {
                    it.copy(
                        queue = demos.drop(1) + demos.first(),
                        statusBanner = "Sesión demo cargada • Agrega tus carpetas musicales cuando quieras"
                    )
                }
                autoDj.invalidatePlan("Sesión demo cargada")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _uiState.update { it.copy(statusBanner = "Error al cargar demos: ${e.message}") }
            }
        }
    }

    // ==================== MODE, SESSION STYLE & QUICK ACTIONS ====================

    fun setAppMode(mode: AppMode) {
        _uiState.update { it.copy(mode = mode) }
    }

    fun updateSessionStyle(transform: (SessionStylePreferences) -> SessionStylePreferences) {
        val next = transform(_uiState.value.autoDj.sessionStyle)
        autoDj.setSessionStyle(next)
        viewModelScope.launch(Dispatchers.IO) {
            persistence.saveSessionStyle(next)
        }
    }

    fun triggerQuickAction(type: QuickActionType) {
        autoDj.applyQuickAction(type)
    }

    fun cancelQuickAction() {
        autoDj.cancelQuickAction()
    }

    fun toggleAutoDj() {
        val next = !_uiState.value.autoDj.enabled
        autoDj.setAutoDjEnabled(next)
        if (next && !engine.deckA.isPlaying && !engine.deckB.isPlaying) {
            startAutonomousSet()
        }
    }

    fun startAutonomousSet() {
        autoDj.setAutoDjEnabled(true)
        if (!engine.deckA.isPlaying && !engine.deckB.isPlaying) {
            viewModelScope.launch {
                try {
                    if (engine.deckA.loadedTrack == null) {
                        val pool = getEligiblePool()
                        if (pool.isEmpty()) return@launch
                        val firstPcm = resolvePcm(pool.first())
                        engine.deckA.loadTrack(firstPcm, autoSeekMs = firstPcm.info.mixInMsOrZero)
                        if (pool.size >= 2 && engine.deckB.loadedTrack == null) {
                            val secondPcm = resolvePcm(pool[1])
                            engine.deckB.loadTrack(secondPcm, autoSeekMs = secondPcm.info.mixInMsOrZero)
                        }
                        updatePinnedCacheIds()
                    }
                    if (engine.deckA.loadedTrack != null) {
                        engine.crossfader = -1.0f
                        engine.deckA.resetMixerNeutral()
                        engine.deckA.isPlaying = true
                        autoDj.setMasterDeck(DeckId.A)
                        scheduleLibraryAnalysisPriorities()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    _uiState.update { it.copy(statusBanner = "No se pudo iniciar la pista: ${e.message}") }
                }
            }
        }
    }

    fun pauseAllDecks() {
        engine.deckA.isPlaying = false
        engine.deckB.isPlaying = false
        engine.deckC.isPlaying = false
    }

    fun triggerMixNow() = autoDj.applyQuickAction(QuickActionType.MIX_NOW)

    fun setEnergyBias(bias: DjEnergyBias) {
        autoDj.setEnergyBias(bias)
        viewModelScope.launch(Dispatchers.IO) {
            persistence.saveSessionStyle(autoDj.state.sessionStyle)
        }
    }

    fun setHarmonicFlowEnabled(enabled: Boolean) {
        autoDj.setHarmonicFlowEnabled(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            persistence.saveSessionStyle(autoDj.state.sessionStyle)
        }
        if (enabled) sortQueueHarmonically()
    }

    fun setIncludeDemosInAutoDj(include: Boolean) {
        _uiState.update { cur ->
            val updatedQueue = if (!include) cur.queue.filterNot { it.isDemo } else cur.queue
            cur.copy(includeDemosInAutoDj = include, queue = updatedQueue)
        }
        autoDj.invalidatePlan("Cambio en filtro de demos")
    }

    fun sortQueueHarmonically() {
        val curMaster = engine.deck(_uiState.value.autoDj.masterDeck).loadedTrack?.info ?: return
        if (!curMaster.isAnalysisReady) {
            _uiState.update { it.copy(statusBanner = "Esperando análisis de la pista actual para ordenar armónicamente") }
            return
        }
        _uiState.update { state ->
            val (ready, notReady) = state.queue.partition { it.isAnalysisReady }
            val sortedReady = ready.sortedByDescending { cand ->
                TrackAnalyzer.computeMixCompatibility(curMaster, cand)?.score ?: -1
            }
            state.copy(
                queue = sortedReady + notReady,
                statusBanner = "Cola ordenada por afinidad real (${sortedReady.size} pistas analizadas)"
            )
        }
        analysisManager.bumpGeneration()
        autoDj.invalidatePlan("Cola ordenada armónicamente")
        scheduleLibraryAnalysisPriorities()
    }

    fun loadRecommendedToInactiveDeck() {
        val recId = _uiState.value.autoDj.recommendedNextTrackId ?: return
        val track = getEligiblePool().firstOrNull { it.id == recId } ?: return
        val inactiveId = if (_uiState.value.autoDj.masterDeck == DeckId.A) DeckId.B else DeckId.A
        loadTrackToDeck(track, inactiveId)
    }

    // ==================== DECK, STEM & MIXER CONTROLS ====================

    fun loadTrackToDeck(info: TrackInfo, deckId: DeckId) {
        viewModelScope.launch {
            try {
                val pcm = resolvePcm(info)
                val target = engine.deck(deckId)
                val startPos = if (deckId == DeckId.C) (pcm.info.analysis?.grooveLoopMs ?: 0L) else pcm.info.mixInMsOrZero
                target.loadTrack(pcm, autoSeekMs = startPos, resetMixer = true)
                if (deckId == DeckId.C && pcm.info.isAnalysisReady) {
                    target.stemVocal = 0.0f
                    target.engageQuantizedLoopAt(startPos, beats = 16)
                }
                updatePinnedCacheIds()
                autoDj.invalidatePlan("Carga manual en Deck ${deckId.name}")
                _uiState.update {
                    it.copy(statusBanner = "Deck ${deckId.name}: '${pcm.info.title}' (${pcm.info.displayBpm} BPM • ${pcm.info.displayKey})")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(statusBanner = "No se pudo cargar '${info.title}': ${e.message}")
                }
            }
        }
    }

    fun togglePlay(deckId: DeckId) {
        val deck = engine.deck(deckId)
        if (deck.loadedTrack == null) return
        deck.isPlaying = !deck.isPlaying
        if (deckId == DeckId.C) {
            if (deck.isPlaying && engine.deckCMixLevel < 0.2f) {
                engine.deckCMixLevel = 0.75f
                engine.syncDeckTo(DeckId.C, _uiState.value.autoDj.masterDeck, snapPhase = true, mode = SyncMode.MANUAL_PRO)
            }
            return
        }
        if (deck.isPlaying && !engine.oppositeMainDeck(deckId).isPlaying) {
            autoDj.setMasterDeck(deckId)
        }
    }

    fun triggerCue(deckId: DeckId) {
        val deck = engine.deck(deckId)
        val track = deck.loadedTrack?.info ?: return
        deck.isPlaying = false
        deck.seekMs(track.mixInMsOrZero)
        autoDj.onManualSeekOrCue(deckId)
    }

    fun seekDeckFraction(deckId: DeckId, fraction: Float) {
        val deck = engine.deck(deckId)
        val dur = deck.loadedTrack?.durationMs ?: return
        deck.seekMs((fraction.coerceIn(0f, 1f) * dur).toLong())
        autoDj.onManualSeekOrCue(deckId)
    }

    fun jumpToHotCue(deckId: DeckId, positionMs: Long) {
        val deck = engine.deck(deckId)
        deck.seekMs(positionMs)
        if (!deck.isPlaying) deck.isPlaying = true
        autoDj.onManualSeekOrCue(deckId)
    }

    fun toggleSync(deckId: DeckId) {
        val deck = engine.deck(deckId)
        val refId = when (deckId) {
            DeckId.A -> DeckId.B
            DeckId.B -> DeckId.A
            DeckId.C -> _uiState.value.autoDj.masterDeck
        }
        if (deck.syncEnabled) {
            deck.syncEnabled = false
            deck.playbackRate = 1.0f
        } else {
            val result = engine.syncDeckToDetailed(deckId, refId, snapPhase = true, mode = SyncMode.MANUAL_PRO)
            if (!result.canSync) {
                _uiState.update { it.copy(statusBanner = "Sync no disponible: ${result.reason}") }
            }
        }
    }

    fun toggleStemVocal(deckId: DeckId) { val d = engine.deck(deckId); d.stemVocal = if (d.stemVocal > 0.5f) 0f else 1f }
    fun toggleStemMelody(deckId: DeckId) { val d = engine.deck(deckId); d.stemMelody = if (d.stemMelody > 0.5f) 0f else 1f }
    fun toggleStemBeat(deckId: DeckId) { val d = engine.deck(deckId); d.stemBeat = if (d.stemBeat > 0.5f) 0f else 1f }

    fun setPlaybackRate(deckId: DeckId, rate: Float) {
        val deck = engine.deck(deckId)
        deck.syncEnabled = false
        deck.playbackRate = rate.coerceIn(0.80f, 1.25f)
        if (deckId == _uiState.value.autoDj.masterDeck) {
            autoDj.invalidatePlan("Cambio manual de tempo")
        }
    }

    fun setJogNudge(deckId: DeckId, delta: Float) { engine.deck(deckId).jogNudgeRate = delta.coerceIn(-0.35f, 0.35f) }
    fun setEqLow(deckId: DeckId, v: Float) { engine.deck(deckId).eqLow = v.coerceIn(0f, 1f) }
    fun setEqMid(deckId: DeckId, v: Float) { engine.deck(deckId).eqMid = v.coerceIn(0f, 1f) }
    fun setEqHigh(deckId: DeckId, v: Float) { engine.deck(deckId).eqHigh = v.coerceIn(0f, 1f) }
    fun toggleKillLow(deckId: DeckId) { val d = engine.deck(deckId); d.killLow = !d.killLow }
    fun toggleKillMid(deckId: DeckId) { val d = engine.deck(deckId); d.killMid = !d.killMid }
    fun toggleKillHigh(deckId: DeckId) { val d = engine.deck(deckId); d.killHigh = !d.killHigh }
    fun setFilter(deckId: DeckId, v: Float) { engine.deck(deckId).filterValue = v.coerceIn(-1f, 1f) }
    fun setChannelVolume(deckId: DeckId, v: Float) { engine.deck(deckId).channelVolume = v.coerceIn(0f, 1f) }
    fun setDeckCMixLevel(v: Float) { engine.deckCMixLevel = v.coerceIn(0f, 1f) }
    fun toggleLoop(deckId: DeckId, beats: Int) { engine.deck(deckId).toggleLoop(beats) }

    fun setBeatFx(deckId: DeckId, fx: BeatFxType) {
        val d = engine.deck(deckId)
        when (fx) {
            BeatFxType.VINYL_BRAKE -> d.triggerVinylBrake(!d.isVinylBraking)
            BeatFxType.BACKSPIN -> d.triggerBackspin(540)
            else -> {
                d.triggerVinylBrake(false)
                d.activeFx = if (d.activeFx == fx) BeatFxType.NONE else fx
            }
        }
    }

    fun setFxWet(deckId: DeckId, wet: Float) { engine.deck(deckId).fxWet = wet.coerceIn(0f, 1f) }
    fun setCrossfader(value: Float) { engine.crossfader = value.coerceIn(-1f, 1f) }
    fun setMasterVolume(value: Float) { engine.masterVolume = value.coerceIn(0f, 1.15f) }
    fun clearBanner() { _uiState.update { it.copy(statusBanner = null) } }

    // ==================== QUEUE, INDIVIDUAL IMPORT & EXPLICIT DEVICE SCAN ====================

    fun addToQueue(info: TrackInfo) {
        _uiState.update { cur ->
            val filtered = cur.queue.filterNot { it.id == info.id }
            cur.copy(
                queue = listOf(info) + filtered,
                statusBanner = "'${info.title}' solicitada como siguiente en la cola"
            )
        }
        val gen = analysisManager.bumpGeneration()
        analysisManager.pruneOlderThan(gen)
        autoDj.setUserRequestedNextTrack(info.id)
        scheduleLibraryAnalysisPriorities(userRequestedId = info.id)
    }

    fun removeFromQueue(trackId: String) {
        _uiState.update { cur -> cur.copy(queue = cur.queue.filterNot { it.id == trackId }) }
        analysisManager.bumpGeneration()
        autoDj.invalidatePlan("Pista removida de la cola")
        scheduleLibraryAnalysisPriorities()
    }

    fun importLocalUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val imported = mutableListOf<TrackInfo>()
            for (uri in uris) {
                try {
                    try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) {}
                    val meta = AudioDecoder.readTrackMetadata(ctx, uri)
                    val cached = withContext(Dispatchers.IO) {
                        persistence.loadCachedAnalysis(meta.stableKey, meta.fileSizeBytes, meta.lastModifiedMs)
                    }
                    val hydrated = if (cached != null) {
                        meta.copy(analysisState = AnalysisState.READY, analysis = cached)
                    } else meta
                    withContext(Dispatchers.IO) { persistence.upsertIndividualTrack(hydrated) }
                    imported.add(hydrated)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                }
            }
            if (imported.isNotEmpty()) {
                synchronized(folderTracksByFolderId) {
                    val existingKeys = individualImports.map { it.stableKey.ifBlank { it.id } }.toSet()
                    individualImports.addAll(0, imported.filterNot { (it.stableKey.ifBlank { it.id }) in existingKeys })
                }
                rebuildActiveUserLibrary(preloadIdleDecks = true)
                _uiState.update { it.copy(statusBanner = "${imported.size} pista(s) importada(s)") }
            } else {
                _uiState.update { it.copy(statusBanner = "No se pudieron leer los archivos seleccionados") }
            }
        }
    }

    /**
     * Explicit general device scan (preserving v3.1.1 WhatsApp/voice-note filters).
     * Never contaminates active SAF folder mode while folders are selected.
     */
    fun scanDeviceMusicLibrary(silentIfEmpty: Boolean = false) {
        viewModelScope.launch {
            val scanned = withContext(Dispatchers.IO) {
                data class RankedTrack(val track: TrackInfo, val rank: Int, val dateAdded: Long)
                val rankedList = mutableListOf<RankedTrack>()
                val ctx = getApplication<Application>()

                val projection = buildList {
                    add(MediaStore.Audio.Media._ID)
                    add(MediaStore.Audio.Media.TITLE)
                    add(MediaStore.Audio.Media.ARTIST)
                    add(MediaStore.Audio.Media.ALBUM)
                    add(MediaStore.Audio.Media.DISPLAY_NAME)
                    add(MediaStore.Audio.Media.MIME_TYPE)
                    add(MediaStore.Audio.Media.DURATION)
                    add(MediaStore.Audio.Media.DATE_ADDED)
                    add(MediaStore.Audio.Media.IS_RINGTONE)
                    add(MediaStore.Audio.Media.IS_NOTIFICATION)
                    add(MediaStore.Audio.Media.IS_ALARM)
                    add(MediaStore.Audio.Media.IS_PODCAST)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        add(MediaStore.Audio.Media.RELATIVE_PATH)
                        add(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                    } else {
                        @Suppress("DEPRECATION")
                        add(MediaStore.Audio.Media.DATA)
                    }
                }.toTypedArray()

                val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND " +
                    "${MediaStore.Audio.Media.DURATION} >= ${MediaLibraryFilter.MIN_AUTO_SCAN_DURATION_MS} AND " +
                    "${MediaStore.Audio.Media.IS_RINGTONE} == 0 AND " +
                    "${MediaStore.Audio.Media.IS_NOTIFICATION} == 0 AND " +
                    "${MediaStore.Audio.Media.IS_ALARM} == 0"

                try {
                    ctx.contentResolver.query(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        projection,
                        selection,
                        null,
                        "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                    )?.use { cursor ->
                        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                        val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                        val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                        val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                        val displayCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                        val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                        val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                        val dateCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                        val ringCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_RINGTONE)
                        val notifCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_NOTIFICATION)
                        val alarmCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_ALARM)
                        val podCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_PODCAST)
                        val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                        } else -1
                        val bucketCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            cursor.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                        } else -1
                        @Suppress("DEPRECATION")
                        val dataCol = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                            cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                        } else -1

                        while (cursor.moveToNext() && rankedList.size < MediaLibraryFilter.MAX_AUTO_SCAN_TRACKS * 2) {
                            val id = cursor.getLong(idCol)
                            val rawTitle = cursor.getString(titleCol)
                            val rawArtist = cursor.getString(artistCol)
                            val rawAlbum = if (albumCol >= 0) cursor.getString(albumCol) else null
                            val displayName = if (displayCol >= 0) cursor.getString(displayCol) else null
                            val mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                            val durationMs = cursor.getLong(durCol)
                            val dateAdded = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                            val relPath = if (relPathCol >= 0) cursor.getString(relPathCol) else null
                            val bucket = if (bucketCol >= 0) cursor.getString(bucketCol) else null
                            val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null

                            val isRingtone = ringCol >= 0 && cursor.getInt(ringCol) != 0
                            val isNotif = notifCol >= 0 && cursor.getInt(notifCol) != 0
                            val isAlarm = alarmCol >= 0 && cursor.getInt(alarmCol) != 0
                            val isPodcast = podCol >= 0 && cursor.getInt(podCol) != 0

                            if (!MediaLibraryFilter.isMusicCandidate(
                                    relativePath = relPath,
                                    dataPath = dataPath,
                                    bucketName = bucket,
                                    displayName = displayName,
                                    title = rawTitle,
                                    artist = rawArtist,
                                    mimeType = mimeType,
                                    durationMs = durationMs,
                                    isRingtone = isRingtone,
                                    isNotification = isNotif,
                                    isAlarm = isAlarm,
                                    isPodcast = isPodcast
                                )
                            ) continue

                            val title = rawTitle?.takeIf { it.isNotBlank() }
                                ?: displayName?.substringBeforeLast('.')
                                ?: "Sin título"
                            val artist = rawArtist?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Artista Local"
                            val contentUri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                            val stableKey = FolderLibraryDeduplicator.computeStableFileKey(displayName ?: title, 0L, 0L, contentUri.toString())
                            val cached = persistence.loadCachedAnalysis(stableKey, 0L, 0L)
                            val rank = MediaLibraryFilter.musicRelevanceRank(relPath, dataPath, rawArtist, rawAlbum)

                            rankedList.add(
                                RankedTrack(
                                    track = TrackInfo(
                                        id = "ms_$id",
                                        title = title,
                                        artist = artist,
                                        genre = "",
                                        durationMs = durationMs,
                                        source = TrackSource.LocalUri(contentUri.toString()),
                                        isDemo = false,
                                        analysisState = if (cached != null) AnalysisState.READY else AnalysisState.PENDING,
                                        analysis = cached,
                                        stableKey = stableKey
                                    ),
                                    rank = rank,
                                    dateAdded = dateAdded
                                )
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                }

                rankedList
                    .sortedWith(compareByDescending<RankedTrack> { it.rank }.thenByDescending { it.dateAdded })
                    .take(MediaLibraryFilter.MAX_AUTO_SCAN_TRACKS)
                    .map { it.track }
            }

            if (scanned.isNotEmpty()) {
                synchronized(folderTracksByFolderId) {
                    mediaStoreScanned.clear()
                    mediaStoreScanned.addAll(scanned)
                }
                if (_uiState.value.folders.any { it.isSelected }) {
                    _uiState.update {
                        it.copy(statusBanner = "${scanned.size} canciones escaneadas (desactiva carpetas para usarlas)")
                    }
                } else {
                    rebuildActiveUserLibrary(preloadIdleDecks = true)
                    _uiState.update { it.copy(statusBanner = "${scanned.size} canciones encontradas en el dispositivo") }
                }
            } else if (!silentIfEmpty) {
                _uiState.update {
                    it.copy(statusBanner = "No se encontraron canciones automáticas — agrega una Carpeta musical")
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        analysisManager.stopAll()
        autoDj.stopAll()
        engine.stop()
    }
}
