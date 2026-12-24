package com.auradj.ai.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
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
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import com.auradj.ai.model.TransitionStyle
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
    private val decodedCache = LinkedHashMap<String, PcmAudioTrack>(6, 0.75f, true)

    private val _uiState = MutableStateFlow(DjConsoleState(isLoading = true, loadingMessage = "Generando pistas club demo y motor DSP..."))
    val uiState: StateFlow<DjConsoleState> = _uiState.asStateFlow()

    private val autoDj = AutoDjController(
        engine = engine,
        scope = viewModelScope,
        onNeedNextTrack = { dequeueNextPlayableTrack() },
        onGetLibrarySnapshot = { _uiState.value.library },
        onStateChanged = { autoState ->
            _uiState.update { it.copy(autoDj = autoState) }
        }
    )

    init {
        engine.start()
        autoDj.startMonitor()
        startUiRefreshLoop()
        initializeDemoTracks()
    }

    private fun startUiRefreshLoop() {
        viewModelScope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(33) // ~30 FPS silky waveforms, rotating platters, and VU meters
                val aState = engine.deckA.toUiState()
                val bState = engine.deckB.toUiState()
                val masterDeck = if (_uiState.value.autoDj.masterDeck == DeckId.A) aState else bState
                _uiState.update { cur ->
                    cur.copy(
                        deckA = aState,
                        deckB = bState,
                        crossfader = engine.crossfader,
                        masterVolume = engine.masterVolume,
                        masterVuLeft = engine.masterVuLeft.coerceIn(0f, 1f),
                        masterVuRight = engine.masterVuRight.coerceIn(0f, 1f),
                        masterBpm = masterDeck.effectiveBpm
                    )
                }
            }
        }
    }

    private fun initializeDemoTracks() {
        viewModelScope.launch {
            try {
                val demos = DemoTrackGenerator.getOrGenerateAll()
                demos.forEach { cacheTrack(it) }
                val infos = demos.map { it.info }

                // Load first two harmonically compatible demos into Deck A and Deck B ready to mix!
                engine.deckA.loadTrack(demos[0], autoSeekMs = demos[0].info.mixInMs)
                engine.deckB.loadTrack(demos[1], autoSeekMs = demos[1].info.mixInMs)
                engine.crossfader = -1.0f

                val initialQueue = infos.drop(2) + infos.take(2)
                _uiState.update {
                    it.copy(
                        library = infos,
                        queue = initialQueue,
                        isLoading = false,
                        loadingMessage = "",
                        statusBanner = "5 pistas club demo listas • También puedes importar tus MP3/WAV"
                    )
                }
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusBanner = "Error inicializando demos: ${e.message}"
                    )
                }
            }
        }
    }

    private fun cacheTrack(track: PcmAudioTrack) {
        synchronized(decodedCache) {
            decodedCache[track.info.id] = track
            // Keep max 5 decoded local tracks in LRU cache (demos stay fast to regenerate or cached)
            while (decodedCache.size > 7) {
                val oldestKey = decodedCache.keys.firstOrNull {
                    it != engine.deckA.loadedTrack?.info?.id && it != engine.deckB.loadedTrack?.info?.id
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
                _uiState.update { it.copy(isLoading = true, loadingMessage = "Analizando BPM, Key y onda de '${info.title}'...") }
                try {
                    val decoded = AudioDecoder.decodeAndAnalyze(getApplication(), info)
                    cacheTrack(decoded)
                    // Update library & queue with real analyzed BPM/Key/Waveform!
                    _uiState.update { cur ->
                        cur.copy(
                            library = cur.library.map { if (it.id == info.id) decoded.info else it },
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
                            statusBanner = "No se pudo decodificar '${info.title}': ${e.message}"
                        )
                    }
                    throw e
                }
            }
        }
    }

    private suspend fun dequeueNextPlayableTrack(): PcmAudioTrack? {
        val currentQueue = _uiState.value.queue
        val currentMasterTrack = engine.deck(_uiState.value.autoDj.masterDeck).loadedTrack?.info

        val picked: TrackInfo? = if (currentQueue.isNotEmpty()) {
            val selected = if (_uiState.value.autoDj.harmonicSortEnabled && currentMasterTrack != null) {
                // Pick the highest harmonic/BPM match among the top 4 queued tracks
                currentQueue.take(4).maxByOrNull { cand ->
                    if (cand.id == currentMasterTrack.id) -100
                    else TrackAnalyzer.computeMixCompatibility(currentMasterTrack, cand).first
                } ?: currentQueue.first()
            } else {
                currentQueue.first()
            }
            // Rotate selected track to the back of the queue so the party never stops!
            _uiState.update { cur ->
                val remaining = cur.queue.filterNot { it.id == selected.id }
                cur.copy(queue = remaining + selected)
            }
            selected
        } else {
            _uiState.value.library.firstOrNull { it.id != currentMasterTrack?.id }
                ?: _uiState.value.library.firstOrNull()
        }

        return picked?.let {
            try {
                resolvePcm(it)
            } catch (_: Throwable) {
                null
            }
        }
    }

    // ==================== MODE & AUTO-DJ CONTROLS ====================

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
            if (engine.deckA.loadedTrack != null) {
                engine.crossfader = -1.0f
                engine.deckA.resetMixerNeutral()
                engine.deckA.isPlaying = true
                autoDj.setMasterDeck(DeckId.A)
            } else if (engine.deckB.loadedTrack != null) {
                engine.crossfader = 1.0f
                engine.deckB.resetMixerNeutral()
                engine.deckB.isPlaying = true
                autoDj.setMasterDeck(DeckId.B)
            }
        }
    }

    fun pauseAllDecks() {
        engine.deckA.isPlaying = false
        engine.deckB.isPlaying = false
    }

    fun triggerMixNow(forcedStyle: TransitionStyle? = null) {
        autoDj.triggerTransition(forcedStyle = forcedStyle)
    }

    fun setTransitionStyle(style: TransitionStyle) = autoDj.setSelectedStyle(style)
    fun setTransitionBeats(beats: Int) = autoDj.setTransitionBeats(beats)
    fun setAutoFxEnabled(enabled: Boolean) = autoDj.setAutoFxEnabled(enabled)
    fun setHarmonicSortEnabled(enabled: Boolean) {
        autoDj.setHarmonicSortEnabled(enabled)
        if (enabled) sortQueueHarmonically()
    }

    fun sortQueueHarmonically() {
        val curMaster = engine.deck(_uiState.value.autoDj.masterDeck).loadedTrack?.info ?: return
        _uiState.update { state ->
            val sorted = state.queue.sortedByDescending { cand ->
                TrackAnalyzer.computeMixCompatibility(curMaster, cand).first
            }
            state.copy(queue = sorted, statusBanner = "Cola ordenada por afinidad armónica (Camelot + BPM)")
        }
    }

    fun loadRecommendedToInactiveDeck() {
        val recId = _uiState.value.autoDj.recommendedNextTrackId ?: return
        val track = _uiState.value.library.firstOrNull { it.id == recId } ?: return
        val inactiveId = if (_uiState.value.autoDj.masterDeck == DeckId.A) DeckId.B else DeckId.A
        loadTrackToDeck(track, inactiveId)
    }

    // ==================== DECK & MIXER CONTROLS ====================

    fun loadTrackToDeck(info: TrackInfo, deckId: DeckId) {
        viewModelScope.launch {
            try {
                val pcm = resolvePcm(info)
                val target = engine.deck(deckId)
                target.loadTrack(pcm, autoSeekMs = pcm.info.mixInMs)
                target.resetMixerNeutral()
                _uiState.update {
                    it.copy(statusBanner = "Cargado '${pcm.info.title}' (${"%.1f".format(pcm.info.bpm)} BPM • ${pcm.info.camelotKey}) en Deck ${deckId.name}")
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun togglePlay(deckId: DeckId) {
        val deck = engine.deck(deckId)
        if (deck.loadedTrack == null) return
        deck.isPlaying = !deck.isPlaying
        if (deck.isPlaying && !engine.otherDeck(deckId).isPlaying) {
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
        val otherId = if (deckId == DeckId.A) DeckId.B else DeckId.A
        if (deck.syncEnabled) {
            deck.syncEnabled = false
            deck.playbackRate = 1.0f
        } else {
            val ok = engine.syncDeckTo(deckId, otherId, snapPhase = true)
            if (!ok) {
                _uiState.update {
                    it.copy(statusBanner = "Diferencia de BPM alta para Sync directo — usa IA Echo Out o Drop Cut")
                }
            }
        }
    }

    fun setPlaybackRate(deckId: DeckId, rate: Float) {
        val deck = engine.deck(deckId)
        deck.syncEnabled = false
        deck.playbackRate = rate.coerceIn(0.80f, 1.25f)
    }

    fun setJogNudge(deckId: DeckId, delta: Float) {
        engine.deck(deckId).jogNudgeRate = delta.coerceIn(-0.35f, 0.35f)
    }

    fun setEqLow(deckId: DeckId, v: Float) { engine.deck(deckId).eqLow = v.coerceIn(0f, 1f) }
    fun setEqMid(deckId: DeckId, v: Float) { engine.deck(deckId).eqMid = v.coerceIn(0f, 1f) }
    fun setEqHigh(deckId: DeckId, v: Float) { engine.deck(deckId).eqHigh = v.coerceIn(0f, 1f) }
    fun toggleKillLow(deckId: DeckId) { val d = engine.deck(deckId); d.killLow = !d.killLow }
    fun toggleKillMid(deckId: DeckId) { val d = engine.deck(deckId); d.killMid = !d.killMid }
    fun toggleKillHigh(deckId: DeckId) { val d = engine.deck(deckId); d.killHigh = !d.killHigh }
    fun setFilter(deckId: DeckId, v: Float) { engine.deck(deckId).filterValue = v.coerceIn(-1f, 1f) }
    fun setChannelVolume(deckId: DeckId, v: Float) { engine.deck(deckId).channelVolume = v.coerceIn(0f, 1f) }

    fun toggleLoop(deckId: DeckId, beats: Int) {
        engine.deck(deckId).toggleLoop(beats)
    }

    fun setBeatFx(deckId: DeckId, fx: BeatFxType) {
        val d = engine.deck(deckId)
        if (fx == BeatFxType.VINYL_BRAKE) {
            d.triggerVinylBrake(!d.isVinylBraking)
            return
        }
        d.triggerVinylBrake(false)
        d.activeFx = if (d.activeFx == fx) BeatFxType.NONE else fx
    }

    fun setFxWet(deckId: DeckId, wet: Float) {
        engine.deck(deckId).fxWet = wet.coerceIn(0f, 1f)
    }

    fun setCrossfader(value: Float) {
        engine.crossfader = value.coerceIn(-1f, 1f)
    }

    fun setMasterVolume(value: Float) {
        engine.masterVolume = value.coerceIn(0f, 1.15f)
    }

    fun clearBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    // ==================== LIBRARY & LOCAL AUDIO IMPORT ====================

    fun addToQueue(info: TrackInfo) {
        _uiState.update { cur ->
            val filtered = cur.queue.filterNot { it.id == info.id }
            cur.copy(
                queue = listOf(info) + filtered,
                statusBanner = "'${info.title}' puesta de primera en la cola del Auto-DJ"
            )
        }
    }

    fun removeFromQueue(trackId: String) {
        _uiState.update { cur ->
            cur.copy(queue = cur.queue.filterNot { it.id == trackId })
        }
    }

    fun importLocalUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, loadingMessage = "Importando ${uris.size} canción(es) del dispositivo...") }
            val ctx = getApplication<Application>()
            val imported = mutableListOf<TrackInfo>()
            for (uri in uris) {
                try {
                    try {
                        ctx.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: Throwable) {
                    }
                    val info = AudioDecoder.readTrackMetadata(ctx, uri)
                    imported.add(info)
                } catch (_: Throwable) {
                }
            }
            if (imported.isNotEmpty()) {
                _uiState.update { cur ->
                    val existingIds = cur.library.map { it.id }.toSet()
                    val fresh = imported.filterNot { it.id in existingIds }
                    cur.copy(
                        library = fresh + cur.library,
                        queue = fresh + cur.queue,
                        isLoading = false,
                        loadingMessage = "",
                        statusBanner = "${fresh.size} pista(s) local(es) agregadas a la biblioteca y cola"
                    )
                }
            } else {
                _uiState.update {
                    it.copy(isLoading = false, loadingMessage = "", statusBanner = "No se pudieron leer los archivos seleccionados")
                }
            }
        }
    }

    /**
     * Scans Android MediaStore for local audio tracks (MP3/M4A/WAV/FLAC) once storage permission is granted.
     */
    fun scanDeviceMusicLibrary() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, loadingMessage = "Escaneando música local del celular...") }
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
                        while (cursor.moveToNext() && count < 60) {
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
                                    genre = "Música Local",
                                    bpm = 124f,
                                    camelotKey = "8A",
                                    musicalKey = "Auto",
                                    durationMs = durationMs,
                                    firstBeatMs = 0L,
                                    mixInMs = 0L,
                                    dropMs = durationMs / 3,
                                    mixOutMs = (durationMs * 3) / 4,
                                    energy = 0.7f,
                                    waveform = List(120) { i ->
                                        val v = 0.25f + 0.45f * kotlin.math.abs(kotlin.math.sin((i + id) * 0.21f))
                                        com.auradj.ai.model.WaveformColumn(v, v * 0.8f, v * 0.6f, v)
                                    },
                                    hotCues = emptyList(),
                                    source = TrackSource.LocalUri(contentUri.toString()),
                                    isDemo = false
                                )
                            )
                            count++
                        }
                    }
                } catch (_: Throwable) {
                }
                list
            }

            _uiState.update { cur ->
                val existingIds = cur.library.map { it.id }.toSet()
                val fresh = scanned.filterNot { it.id in existingIds }
                cur.copy(
                    library = fresh + cur.library,
                    queue = if (fresh.isNotEmpty()) fresh.take(10) + cur.queue else cur.queue,
                    isLoading = false,
                    loadingMessage = "",
                    statusBanner = if (fresh.isNotEmpty()) {
                        "Encontradas ${fresh.size} canciones en tu dispositivo"
                    } else {
                        "No se encontraron pistas nuevas (puedes usar 'Importar' para elegir archivos)"
                    }
                )
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        autoDj.stopAll()
        engine.stop()
    }
}
