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
import com.auradj.ai.audio.AudioDecoder
import com.auradj.ai.audio.DemoTrackGenerator
import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.AppMode
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DjConsoleState
import com.auradj.ai.model.DjEnergyBias
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import com.auradj.ai.model.WaveformColumn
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

    private val engine = DjAudioEngine(44100)
    private val decodedCache = LinkedHashMap<String, PcmAudioTrack>(8, 0.75f, true)

    private val _uiState = MutableStateFlow(
        DjConsoleState(isLoading = true, loadingMessage = "Iniciando motor de audio AURA...")
    )
    val uiState: StateFlow<DjConsoleState> = _uiState.asStateFlow()

    /**
     * Strictly returns ONLY real user music whenever the user has imported/scanned tracks
     * (unless they explicitly toggled includeDemosInAutoDj = true).
     */
    private fun getEligiblePool(): List<TrackInfo> {
        val s = _uiState.value
        return when {
            s.userLibrary.isNotEmpty() && !s.includeDemosInAutoDj -> s.userLibrary
            s.userLibrary.isNotEmpty() && s.includeDemosInAutoDj -> s.userLibrary + s.demoLibrary
            else -> s.demoLibrary
        }
    }

    private val autoDj = AutoDjController(
        engine = engine,
        scope = viewModelScope,
        onGetActiveQueue = { _uiState.value.queue },
        onGetEligiblePool = { getEligiblePool() },
        onResolveTrack = { info ->
            try { resolvePcm(info) } catch (_: Throwable) { null }
        },
        onConsumeFromQueue = { consumedId ->
            _uiState.update { cur ->
                val item = cur.queue.firstOrNull { it.id == consumedId }
                val remaining = cur.queue.filterNot { it.id == consumedId }
                cur.copy(queue = if (item != null) remaining + item else remaining)
            }
        },
        onStateChanged = { autoState ->
            _uiState.update { it.copy(autoDj = autoState) }
        }
    )

    init {
        engine.start()
        autoDj.startMonitor()
        startUiRefreshLoop()
        initializeLibrary()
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
                // Keep demos separated in demoLibrary (NEVER force-mix them with user's real music!)
                val demos = DemoTrackGenerator.getOrGenerateAll()
                demos.forEach { cacheTrack(it) }
                val demoInfos = demos.map { it.info }

                _uiState.update {
                    it.copy(
                        demoLibrary = demoInfos,
                        isLoading = false,
                        loadingMessage = ""
                    )
                }

                // If audio permission is already granted on this device, auto-scan user's real music!
                val ctx = getApplication<Application>()
                val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Manifest.permission.READ_MEDIA_AUDIO
                } else {
                    Manifest.permission.READ_EXTERNAL_STORAGE
                }
                if (ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED) {
                    scanDeviceMusicLibrary(silentIfEmpty = true)
                }
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(isLoading = false, statusBanner = "Error de inicio: ${e.message}")
                }
            }
        }
    }

    /**
     * Explicit opt-in if the user wants to test with built-in demo tracks before importing their own music.
     */
    fun loadDemoSession() {
        viewModelScope.launch {
            val demos = _uiState.value.demoLibrary
            if (demos.size < 2) return@launch
            val a = resolvePcm(demos[0])
            val b = resolvePcm(demos[1])
            engine.deckA.loadTrack(a, autoSeekMs = a.info.mixInMs)
            engine.deckB.loadTrack(b, autoSeekMs = b.info.mixInMs)
            engine.crossfader = -1.0f
            _uiState.update {
                it.copy(
                    queue = demos.drop(1) + demos.first(),
                    statusBanner = "Sesión de prueba cargada • Importa tu música real cuando quieras"
                )
            }
            autoDj.invalidatePlan()
        }
    }

    private fun cacheTrack(track: PcmAudioTrack) {
        synchronized(decodedCache) {
            decodedCache[track.info.id] = track
            while (decodedCache.size > 7) {
                val oldestKey = decodedCache.keys.firstOrNull {
                    it != engine.deckA.loadedTrack?.info?.id &&
                        it != engine.deckB.loadedTrack?.info?.id &&
                        it != engine.deckC.loadedTrack?.info?.id
                } ?: break
                decodedCache.remove(oldestKey)
            }
        }
    }

    private suspend fun resolvePcm(info: TrackInfo): PcmAudioTrack {
        synchronized(decodedCache) {
            decodedCache[info.id]?.let { return it }
        }
        return when (val src = info.source) {
            is TrackSource.Demo -> {
                val t = DemoTrackGenerator.getOrGenerate(src.demoId)
                cacheTrack(t)
                t
            }
            is TrackSource.LocalUri -> {
                _uiState.update { it.copy(isLoading = true, loadingMessage = "Analizando '${info.title}'...") }
                try {
                    val decoded = AudioDecoder.decodeAndAnalyze(getApplication(), info)
                    cacheTrack(decoded)
                    _uiState.update { cur ->
                        cur.copy(
                            userLibrary = cur.userLibrary.map { if (it.id == info.id) decoded.info else it },
                            queue = cur.queue.map { if (it.id == info.id) decoded.info else it },
                            isLoading = false,
                            loadingMessage = ""
                        )
                    }
                    decoded
                } catch (e: Throwable) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingMessage = "",
                            statusBanner = "No se pudo leer '${info.title}': ${e.message}"
                        )
                    }
                    throw e
                }
            }
        }
    }

    // ==================== MODE & AI CONTROLS ====================

    fun setAppMode(mode: AppMode) {
        autoDj.currentAppMode = mode
        _uiState.update { it.copy(mode = mode) }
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
                if (engine.deckA.loadedTrack == null) {
                    val pool = getEligiblePool()
                    if (pool.isEmpty()) return@launch
                    val firstPcm = resolvePcm(pool.first())
                    engine.deckA.loadTrack(firstPcm, autoSeekMs = firstPcm.info.mixInMs)
                    if (pool.size >= 2 && engine.deckB.loadedTrack == null) {
                        val secondPcm = resolvePcm(pool[1])
                        engine.deckB.loadTrack(secondPcm, autoSeekMs = secondPcm.info.mixInMs)
                    }
                }
                if (engine.deckA.loadedTrack != null) {
                    engine.crossfader = -1.0f
                    engine.deckA.resetMixerNeutral()
                    engine.deckA.isPlaying = true
                    autoDj.setMasterDeck(DeckId.A)
                }
            }
        }
    }

    fun pauseAllDecks() {
        engine.deckA.isPlaying = false
        engine.deckB.isPlaying = false
        engine.deckC.isPlaying = false
    }

    fun triggerMixNow() {
        autoDj.triggerImprovisedTransition()
    }

    fun setEnergyBias(bias: DjEnergyBias) = autoDj.setEnergyBias(bias)
    fun setHarmonicFlowEnabled(enabled: Boolean) {
        autoDj.setHarmonicFlowEnabled(enabled)
        if (enabled) sortQueueHarmonically()
    }

    fun setIncludeDemosInAutoDj(include: Boolean) {
        _uiState.update { cur ->
            val updatedQueue = if (!include) cur.queue.filterNot { it.isDemo } else cur.queue
            cur.copy(includeDemosInAutoDj = include, queue = updatedQueue)
        }
        autoDj.invalidatePlan()
    }

    fun sortQueueHarmonically() {
        val curMaster = engine.deck(_uiState.value.autoDj.masterDeck).loadedTrack?.info ?: return
        _uiState.update { state ->
            val sorted = state.queue.sortedByDescending { cand ->
                TrackAnalyzer.computeMixCompatibility(curMaster, cand).first
            }
            state.copy(queue = sorted, statusBanner = "Cola ordenada por afinidad armónica")
        }
        autoDj.invalidatePlan()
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
                val startPos = if (deckId == DeckId.C) pcm.info.grooveLoopMs else pcm.info.mixInMs
                target.loadTrack(pcm, autoSeekMs = startPos)
                target.resetMixerNeutral()
                if (deckId == DeckId.C) {
                    target.stemVocal = 0.0f
                    target.engageQuantizedLoopAt(pcm.info.grooveLoopMs, beats = 16)
                }
                autoDj.invalidatePlan()
                _uiState.update {
                    it.copy(statusBanner = "Deck ${deckId.name}: '${pcm.info.title}' (${"%.1f".format(pcm.info.bpm)} BPM • ${pcm.info.camelotKey})")
                }
            } catch (_: Throwable) {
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
                engine.syncDeckTo(DeckId.C, _uiState.value.autoDj.masterDeck, snapPhase = true)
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
        deck.seekMs(track.mixInMs)
    }

    fun seekDeckFraction(deckId: DeckId, fraction: Float) {
        val deck = engine.deck(deckId)
        val dur = deck.loadedTrack?.durationMs ?: return
        deck.seekMs((fraction.coerceIn(0f, 1f) * dur).toLong())
    }

    fun jumpToHotCue(deckId: DeckId, positionMs: Long) {
        val deck = engine.deck(deckId)
        deck.seekMs(positionMs)
        if (!deck.isPlaying) deck.isPlaying = true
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
            val ok = engine.syncDeckTo(deckId, refId, snapPhase = true)
            if (!ok) {
                _uiState.update { it.copy(statusBanner = "Diferencia alta de BPM — usa filtro, Tempo Glide o corte seco") }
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
            BeatFxType.BACKSPIN -> d.triggerBackspin(560)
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

    // ==================== LIBRARY & STRICT USER-ONLY QUEUE ====================

    fun addToQueue(info: TrackInfo) {
        _uiState.update { cur ->
            val filtered = cur.queue.filterNot { it.id == info.id }
            cur.copy(
                queue = listOf(info) + filtered,
                statusBanner = "'${info.title}' en primer lugar de la cola"
            )
        }
        autoDj.invalidatePlan()
    }

    fun removeFromQueue(trackId: String) {
        _uiState.update { cur -> cur.copy(queue = cur.queue.filterNot { it.id == trackId }) }
        autoDj.invalidatePlan()
    }

    /**
     * When real user songs arrive, purge ANY demo tracks from queue and idle decks so
     * AURA AI mixes exclusively with the user's real music!
     */
    private suspend fun onboardUserTracks(fresh: List<TrackInfo>) {
        if (fresh.isEmpty()) return

        _uiState.update { cur ->
            val existingIds = cur.userLibrary.map { it.id }.toSet()
            val uniqueFresh = fresh.filterNot { it.id in existingIds }
            val updatedUserLib = uniqueFresh + cur.userLibrary
            // Purge demos from queue immediately!
            val cleanQueue = (uniqueFresh + cur.queue.filterNot { it.isDemo }).distinctBy { it.id }
            cur.copy(
                userLibrary = updatedUserLib,
                queue = cleanQueue,
                includeDemosInAutoDj = false,
                isLoading = false,
                loadingMessage = "",
                statusBanner = "${uniqueFresh.size} pista(s) agregada(s) • Demos excluidas del Auto-DJ"
            )
        }

        // Evict any demo currently sitting in idle decks and preload user's first real track!
        val realLib = _uiState.value.userLibrary
        if (realLib.isNotEmpty() && (!engine.deckA.isPlaying && (engine.deckA.loadedTrack == null || engine.deckA.loadedTrack?.info?.isDemo == true))) {
            try {
                val firstPcm = resolvePcm(realLib[0])
                engine.deckA.loadTrack(firstPcm, autoSeekMs = firstPcm.info.mixInMs)
            } catch (_: Throwable) {}
        }
        if (realLib.size >= 2 && (!engine.deckB.isPlaying && (engine.deckB.loadedTrack == null || engine.deckB.loadedTrack?.info?.isDemo == true))) {
            try {
                val secondPcm = resolvePcm(realLib[1])
                engine.deckB.loadTrack(secondPcm, autoSeekMs = secondPcm.info.mixInMs)
            } catch (_: Throwable) {}
        }
        if (engine.deckC.loadedTrack?.info?.isDemo == true && !engine.deckC.isPlaying) {
            engine.deckC.resetMixerNeutral()
        }
        autoDj.invalidatePlan()
    }

    fun importLocalUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, loadingMessage = "Importando ${uris.size} pista(s)...") }
            val ctx = getApplication<Application>()
            val imported = mutableListOf<TrackInfo>()
            for (uri in uris) {
                try {
                    try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) {}
                    imported.add(AudioDecoder.readTrackMetadata(ctx, uri))
                } catch (_: Throwable) {}
            }
            if (imported.isNotEmpty()) {
                onboardUserTracks(imported)
            } else {
                _uiState.update { it.copy(isLoading = false, loadingMessage = "", statusBanner = "No se pudieron leer los archivos") }
            }
        }
    }

    fun scanDeviceMusicLibrary(silentIfEmpty: Boolean = false) {
        viewModelScope.launch {
            if (!silentIfEmpty) {
                _uiState.update { it.copy(isLoading = true, loadingMessage = "Escaneando tu música local...") }
            }
            val scanned = withContext(Dispatchers.IO) {
                val list = mutableListOf<TrackInfo>()
                val ctx = getApplication<Application>()
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION
                )
                val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 20000"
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
                        val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                        var count = 0
                        while (cursor.moveToNext() && count < 80) {
                            val id = cursor.getLong(idCol)
                            val title = cursor.getString(titleCol) ?: "Sin título"
                            val artist = cursor.getString(artistCol)?.takeIf { it != "<unknown>" } ?: "Artista Local"
                            val durationMs = cursor.getLong(durCol).coerceAtLeast(30_000L)
                            val contentUri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                            list.add(
                                TrackInfo(
                                    id = "ms_$id",
                                    title = title,
                                    artist = artist,
                                    genre = "Audio Local",
                                    bpm = 124f,
                                    camelotKey = "8A",
                                    musicalKey = "Auto",
                                    durationMs = durationMs,
                                    firstBeatMs = 0L,
                                    mixInMs = 0L,
                                    dropMs = durationMs / 4,
                                    breakdownMs = durationMs / 2,
                                    grooveLoopMs = durationMs / 3,
                                    mixOutMs = (durationMs * 3) / 4,
                                    energy = 0.7f,
                                    vocalScore = 0.6f,
                                    sections = listOf(
                                        SongSection(SectionType.INTRO, 0L, durationMs / 5, 0.45f, 0.2f, 0.5f),
                                        SongSection(SectionType.DROP, durationMs / 5, durationMs / 2, 0.85f, 0.6f, 0.9f),
                                        SongSection(SectionType.BREAKDOWN, durationMs / 2, (durationMs * 2) / 3, 0.45f, 0.7f, 0.35f),
                                        SongSection(SectionType.OUTRO, (durationMs * 2) / 3, durationMs, 0.6f, 0.3f, 0.6f)
                                    ),
                                    waveform = List(120) { i ->
                                        val v = 0.25f + 0.45f * kotlin.math.abs(kotlin.math.sin((i + id) * 0.21f))
                                        WaveformColumn(v, v * 0.8f, v * 0.6f, v, 0.4f)
                                    },
                                    hotCues = emptyList(),
                                    source = TrackSource.LocalUri(contentUri.toString()),
                                    isDemo = false
                                )
                            )
                            count++
                        }
                    }
                } catch (_: Throwable) {}
                list
            }

            if (scanned.isNotEmpty()) {
                onboardUserTracks(scanned)
            } else if (!silentIfEmpty) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadingMessage = "",
                        statusBanner = "No se encontraron canciones automáticas — usa 'Importar archivos'"
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        autoDj.stopAll()
        engine.stop()
    }
}
