package com.auradj.ai.ai

import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.AppMode
import com.auradj.ai.model.AutoDjPhase
import com.auradj.ai.model.AutoDjUiState
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TransitionStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * The Autonomous DJ ("AURA AI") Brain:
 * Monitors active playback, selects harmonic & tempo-matched next tracks,
 * plans phrase-accurate mix points, and automates EQ, Filters, Beat FX,
 * Beatmatch Sync, and Crossfader choreography in real time.
 */
class AutoDjController(
    private val engine: DjAudioEngine,
    private val scope: CoroutineScope,
    private val onNeedNextTrack: suspend () -> PcmAudioTrack?,
    private val onGetLibrarySnapshot: () -> List<TrackInfo>,
    private val onStateChanged: (AutoDjUiState) -> Unit
) {
    @Volatile
    var state: AutoDjUiState = AutoDjUiState()
        private set

    @Volatile
    var currentAppMode: AppMode = AppMode.AUTO_DJ

    private var monitorJob: Job? = null
    private var transitionJob: Job? = null
    private var lastStyleIndex = 0
    private var lastAutoSparkleBar = -1

    private fun updateState(transform: (AutoDjUiState) -> AutoDjUiState) {
        state = transform(state)
        onStateChanged(state)
    }

    private fun pushLog(entry: String) {
        updateState { s ->
            val updated = (listOf(entry) + s.aiLog).take(6)
            s.copy(aiLog = updated)
        }
    }

    fun startMonitor() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(120)
                tickMonitor()
            }
        }
    }

    fun stopAll() {
        transitionJob?.cancel()
        monitorJob?.cancel()
    }

    fun setAutoDjEnabled(enabled: Boolean) {
        if (!enabled) {
            transitionJob?.cancel()
            updateState {
                it.copy(
                    enabled = false,
                    phase = AutoDjPhase.IDLE,
                    transitionProgress = 0f,
                    aiHeadline = "Modo Manual + Co-Piloto IA",
                    aiDetail = "Control total en tus manos. Usa los botones IA cuando quieras asistencia."
                )
            }
            pushLog("🎛️ Auto-DJ pausado • Modo control manual")
        } else {
            updateState {
                it.copy(
                    enabled = true,
                    phase = AutoDjPhase.MONITORING,
                    aiHeadline = "AURA AI al mando del set",
                    aiDetail = "Monitoreando fraseo, BPM y energía para la próxima transición."
                )
            }
            pushLog("🤖 Auto-DJ activado • Mezcla autónoma en línea")
        }
    }

    fun setSelectedStyle(style: TransitionStyle) {
        updateState { it.copy(selectedStyle = style) }
        pushLog("✨ Estilo de mezcla: ${style.label}")
    }

    fun setTransitionBeats(beats: Int) {
        updateState { it.copy(transitionBeats = beats.coerceIn(8, 32)) }
    }

    fun setAutoFxEnabled(enabled: Boolean) {
        updateState { it.copy(autoFxEnabled = enabled) }
    }

    fun setHarmonicSortEnabled(enabled: Boolean) {
        updateState { it.copy(harmonicSortEnabled = enabled) }
    }

    fun setMasterDeck(deckId: DeckId) {
        updateState { it.copy(masterDeck = deckId) }
    }

    private suspend fun tickMonitor() {
        val deckA = engine.deckA
        val deckB = engine.deckB

        // Determine active master deck based on playback + crossfader
        val masterId = when {
            deckA.isPlaying && !deckB.isPlaying -> DeckId.A
            deckB.isPlaying && !deckA.isPlaying -> DeckId.B
            engine.crossfader <= 0f -> DeckId.A
            else -> DeckId.B
        }
        val master = engine.deck(masterId)
        val masterTrack = master.loadedTrack?.info

        // Always update AI harmonic recommendations & DJ Pro Co-Pilot tips
        updateCoPilotRecommendations(masterId, masterTrack)

        // If Auto-DJ is off or currently executing a transition, skip auto-trigger logic
        if (!state.enabled || transitionJob?.isActive == true) return

        // If nothing is playing yet, stay idle
        if (!master.isPlaying || masterTrack == null) {
            if (state.phase != AutoDjPhase.IDLE) {
                updateState { it.copy(phase = AutoDjPhase.IDLE, countdownBeats = 0) }
            }
            return
        }

        val posMs = master.getPositionMs()
        val durationMs = master.loadedTrack?.durationMs ?: masterTrack.durationMs
        val effectiveBpm = master.getEffectiveBpm().coerceIn(70f, 175f)
        val msPerBeat = 60000.0 / effectiveBpm

        // Calculate mix-out trigger point (leave enough room for full transition duration)
        val transitionDurationMs = (state.transitionBeats * msPerBeat).toLong()
        val idealMixOutMs = min(
            masterTrack.mixOutMs,
            (durationMs - transitionDurationMs - 2500L).coerceAtLeast(durationMs / 2)
        ).coerceAtLeast((durationMs * 0.48).toLong())

        val msUntilMix = idealMixOutMs - posMs
        val beatsUntilMix = (msUntilMix / msPerBeat).toInt().coerceAtLeast(0)

        // Subtle live club FX flourishes during Auto-DJ sets (e.g., short tasteful echo tail at phrase end)
        if (state.autoFxEnabled && msUntilMix > 5000L && posMs > 8000L) {
            val currentBar = ((posMs - masterTrack.firstBeatMs) / (msPerBeat * 4.0)).toInt()
            if (currentBar > 0 && currentBar % 8 == 7 && currentBar != lastAutoSparkleBar) {
                lastAutoSparkleBar = currentBar
                scope.launch(Dispatchers.Default) {
                    if (transitionJob?.isActive != true && state.enabled && master.isPlaying) {
                        master.activeFx = BeatFxType.ECHO
                        master.fxWet = 0.28f
                        delay((msPerBeat * 1.5).toLong())
                        if (transitionJob?.isActive != true && master.activeFx == BeatFxType.ECHO) {
                            master.activeFx = BeatFxType.NONE
                        }
                    }
                }
            }
        }

        if (msUntilMix <= 0L) {
            triggerTransition(fromDeck = masterId, forcedStyle = null)
        } else {
            val headline = if (beatsUntilMix <= 16) {
                "Mezcla inminente en $beatsUntilMix beats"
            } else {
                "En vivo • ${masterTrack.title} (${"%.1f".format(effectiveBpm)} BPM)"
            }
            val detail = "Deck ${masterId.name} • Key ${masterTrack.camelotKey} (${masterTrack.musicalKey}) • Estilo: ${state.selectedStyle.label}"
            updateState {
                it.copy(
                    masterDeck = masterId,
                    phase = if (beatsUntilMix <= 12) AutoDjPhase.PREPARING else AutoDjPhase.MONITORING,
                    countdownBeats = beatsUntilMix,
                    aiHeadline = headline,
                    aiDetail = detail
                )
            }
        }
    }

    private fun updateCoPilotRecommendations(masterId: DeckId, masterTrack: TrackInfo?) {
        if (masterTrack == null) return
        val library = onGetLibrarySnapshot()
        val otherId = if (masterId == DeckId.A) DeckId.B else DeckId.A
        val otherDeck = engine.deck(otherId)

        var bestCandidate: TrackInfo? = null
        var bestScore = -1
        var bestReason = ""

        for (cand in library) {
            if (cand.id == masterTrack.id) continue
            val (score, reason) = TrackAnalyzer.computeMixCompatibility(masterTrack, cand)
            if (score > bestScore) {
                bestScore = score
                bestCandidate = cand
                bestReason = reason
            }
        }

        val coachTip = when {
            transitionJob?.isActive == true ->
                "IA ejecutando ${state.activeStyle.label} (${(state.transitionProgress * 100).toInt()}%) — puedes intervenir con EQ o FX en cualquier momento."
            otherDeck.loadedTrack == null ->
                "Carga '${bestCandidate?.title ?: "otro track"}' en Deck ${otherId.name} (${bestScore}% match armónico) para preparar tu mezcla."
            !otherDeck.isPlaying -> {
                val otherTrack = otherDeck.loadedTrack!!.info
                val bpmDiff = abs(otherTrack.bpm - engine.deck(masterId).getEffectiveBpm())
                if (bpmDiff > 11f) {
                    "Salto de BPM (${bpmDiff.toInt()} BPM): usa 'IA Echo Out' o 'Drop Cut' para cambiar de ritmo como DJ pro."
                } else {
                    "Deck ${otherId.name} listo (${otherTrack.camelotKey}). Activa SYNC y dispara 'IA Bass Swap' en el próximo compás."
                }
            }
            !otherDeck.syncEnabled ->
                "Ambos decks sonando: pulsa SYNC en Deck ${otherId.name} o recorta el LOW de Deck ${masterId.name} para limpiar los graves."
            else ->
                "¡Beatmatch clavado! Prueba barrer el filtro Color FX o aplicar Echo 3/4 antes de cerrar Deck ${masterId.name}."
        }

        if (bestCandidate?.id != state.recommendedNextTrackId || coachTip != state.aiCoachTip) {
            updateState {
                it.copy(
                    masterDeck = masterId,
                    recommendedNextTrackId = bestCandidate?.id,
                    recommendedMatchScore = bestScore.coerceAtLeast(0),
                    recommendedReason = bestReason,
                    aiCoachTip = coachTip
                )
            }
        }
    }

    /**
     * Triggers an immediate professional AI-choreographed transition from the currently active deck
     * into the opposite deck (auto-loading the next queued track if needed).
     */
    fun triggerTransition(fromDeck: DeckId? = null, forcedStyle: TransitionStyle? = null) {
        if (transitionJob?.isActive == true) return

        val outgoingId = fromDeck ?: when {
            engine.deckA.isPlaying && !engine.deckB.isPlaying -> DeckId.A
            engine.deckB.isPlaying && !engine.deckA.isPlaying -> DeckId.B
            engine.crossfader <= 0f -> DeckId.A
            else -> DeckId.B
        }
        val incomingId = if (outgoingId == DeckId.A) DeckId.B else DeckId.A

        transitionJob = scope.launch(Dispatchers.Default) {
            try {
                runTransitionChoreography(outgoingId, incomingId, forcedStyle)
            } finally {
                if (state.phase == AutoDjPhase.MIXING || state.phase == AutoDjPhase.PREPARING) {
                    updateState {
                        it.copy(
                            phase = if (it.enabled) AutoDjPhase.MONITORING else AutoDjPhase.IDLE,
                            transitionProgress = 0f
                        )
                    }
                }
            }
        }
    }

    private suspend fun runTransitionChoreography(
        outgoingId: DeckId,
        incomingId: DeckId,
        forcedStyle: TransitionStyle?
    ) {
        val outgoing = engine.deck(outgoingId)
        val incoming = engine.deck(incomingId)

        updateState {
            it.copy(
                phase = AutoDjPhase.PREPARING,
                transitionProgress = 0f,
                aiHeadline = "Preparando transición hacia Deck ${incomingId.name}...",
                aiDetail = "Analizando BPM, tonalidad Camelot y fase rítmica"
            )
        }

        // Load next track into incoming deck if empty, paused at end, or in Auto-DJ mode
        val needsLoad = incoming.loadedTrack == null ||
            (state.enabled && !incoming.isPlaying) ||
            (incoming.loadedTrack?.info?.id == outgoing.loadedTrack?.info?.id)

        if (needsLoad) {
            val nextPcm = onNeedNextTrack()
            if (nextPcm == null) {
                updateState {
                    it.copy(
                        phase = AutoDjPhase.IDLE,
                        aiHeadline = "Cola vacía",
                        aiDetail = "Agrega más canciones a la cola para continuar mezclando."
                    )
                }
                return
            }
            incoming.loadTrack(nextPcm, autoSeekMs = nextPcm.info.mixInMs)
            incoming.resetMixerNeutral()
        }

        val outTrack = outgoing.loadedTrack?.info
        val inTrack = incoming.loadedTrack?.info ?: return

        // If outgoing isn't playing, just start incoming cleanly
        if (!outgoing.isPlaying || outTrack == null) {
            incoming.resetMixerNeutral()
            incoming.playbackRate = 1.0f
            engine.crossfader = if (incomingId == DeckId.A) -1.0f else 1.0f
            incoming.isPlaying = true
            updateState {
                it.copy(
                    masterDeck = incomingId,
                    phase = if (it.enabled) AutoDjPhase.MONITORING else AutoDjPhase.IDLE,
                    aiHeadline = "Iniciando set • ${inTrack.title}",
                    aiDetail = "Deck ${incomingId.name} • ${"%.1f".format(inTrack.bpm)} BPM • ${inTrack.camelotKey}"
                )
            }
            pushLog("▶️ Inicio de set en Deck ${incomingId.name}: ${inTrack.title}")
            return
        }

        // Decide optimal pro transition strategy
        val outBpm = outgoing.getEffectiveBpm()
        val bpmDelta = abs(outBpm - inTrack.bpm)
        val chosenStyle = resolveTransitionStyle(forcedStyle ?: state.selectedStyle, bpmDelta)

        // Sync incoming deck if tempo gap allows musical beatmatch
        val canSync = engine.syncDeckTo(incomingId, outgoingId, snapPhase = false)

        updateState {
            it.copy(
                phase = AutoDjPhase.MIXING,
                activeStyle = chosenStyle,
                aiHeadline = "${chosenStyle.label} → ${inTrack.title}",
                aiDetail = if (canSync) {
                    "Beatmatch bloqueado a ${"%.1f".format(outBpm)} BPM • ${outTrack.camelotKey}→${inTrack.camelotKey}"
                } else {
                    "Cambio creativo de tempo (${"%.0f".format(outBpm)}→${"%.0f".format(inTrack.bpm)} BPM)"
                }
            )
        }
        pushLog("🎚️ ${chosenStyle.label}: ${outTrack.title} → ${inTrack.title}")

        // Wait briefly for next beat boundary (quantized launch, max 600ms wait)
        val startWait = System.currentTimeMillis()
        while (System.currentTimeMillis() - startWait < 550L) {
            val (phase, _) = outgoing.getBeatPhaseAndBar()
            if (phase < 0.14f) break
            delay(16)
        }

        val msPerBeat = (60000.0 / outBpm.coerceIn(75f, 175f))
        val beats = when (chosenStyle) {
            TransitionStyle.DROP_CUT -> min(12, state.transitionBeats)
            TransitionStyle.ECHO_OUT -> min(12, state.transitionBeats)
            else -> state.transitionBeats
        }
        val totalDurationMs = (beats * msPerBeat).toLong().coerceIn(4000L, 18000L)
        val steps = (totalDurationMs / 30L).toInt().coerceAtLeast(60)

        val xfStart = if (outgoingId == DeckId.A) -1.0f else 1.0f
        val xfEnd = if (incomingId == DeckId.A) -1.0f else 1.0f

        when (chosenStyle) {
            TransitionStyle.BASS_SWAP, TransitionStyle.AUTO_AI -> {
                executeBassSwap(outgoing, incoming, outgoingId, incomingId, xfStart, xfEnd, steps, totalDurationMs, canSync)
            }
            TransitionStyle.FILTER_SWEEP -> {
                executeFilterSweep(outgoing, incoming, outgoingId, incomingId, xfStart, xfEnd, steps, totalDurationMs, canSync)
            }
            TransitionStyle.ECHO_OUT -> {
                executeEchoOut(outgoing, incoming, outgoingId, incomingId, xfStart, xfEnd, steps, totalDurationMs, canSync)
            }
            TransitionStyle.DROP_CUT -> {
                executeDropCut(outgoing, incoming, outgoingId, incomingId, xfStart, xfEnd, steps, totalDurationMs, canSync)
            }
        }

        // Clean finish: stop outgoing, restore neutral mixer, smoothly relax incoming tempo toward native BPM
        outgoing.isPlaying = false
        outgoing.resetMixerNeutral()
        outgoing.syncEnabled = false
        engine.crossfader = xfEnd
        incoming.eqLow = 0.5f
        incoming.eqMid = 0.5f
        incoming.eqHigh = 0.5f
        incoming.filterValue = 0f
        incoming.channelVolume = 1.0f
        incoming.activeFx = BeatFxType.NONE

        // Gently relax incoming playbackRate back toward 1.0 over 3 seconds so track breathes naturally
        if (abs(incoming.playbackRate - 1.0f) > 0.005f) {
            val startRate = incoming.playbackRate
            for (k in 1..30) {
                val p = k / 30f
                incoming.playbackRate = startRate + (1.0f - startRate) * p
                delay(80)
            }
            incoming.playbackRate = 1.0f
            incoming.syncEnabled = false
        }

        updateState {
            it.copy(
                masterDeck = incomingId,
                phase = if (it.enabled) AutoDjPhase.MONITORING else AutoDjPhase.IDLE,
                transitionProgress = 0f,
                aiHeadline = "Mezcla completada • ${inTrack.title}",
                aiDetail = "Deck ${incomingId.name} en Master • ${"%.1f".format(inTrack.bpm)} BPM • Key ${inTrack.camelotKey}"
            )
        }
        pushLog("✅ Deck ${incomingId.name} al mando: ${inTrack.title}")
    }

    private suspend fun executeBassSwap(
        outgoing: com.auradj.ai.audio.DjDeckChannel,
        incoming: com.auradj.ai.audio.DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        xfStart: Float,
        xfEnd: Float,
        steps: Int,
        totalDurationMs: Long,
        canSync: Boolean
    ) {
        incoming.eqLow = 0.06f // Cut incoming sub-bass so kicks never clash!
        incoming.eqMid = 0.36f
        incoming.eqHigh = 0.42f
        incoming.filterValue = 0f
        incoming.channelVolume = 1.0f
        incoming.isPlaying = true
        if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)

        var bassSwapped = false
        val stepDelay = (totalDurationMs / steps).coerceAtLeast(20L)

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val smooth = (0.5 - 0.5 * cos(t * PI)).toFloat()

            // Crossfader moves smoothly across the blend
            engine.crossfader = xfStart + (xfEnd - xfStart) * smooth

            if (t < 0.48f) {
                val p = t / 0.48f
                incoming.eqMid = 0.36f + 0.14f * p
                incoming.eqHigh = 0.42f + 0.08f * p
                if (state.autoFxEnabled && t > 0.30f) {
                    outgoing.filterValue = ((t - 0.30f) / 0.18f) * 0.14f
                }
            } else {
                if (!bassSwapped) {
                    bassSwapped = true
                    pushLog("⚡ Bass Swap limpio • Graves transferidos a Deck ${incomingId.name}")
                }
                val p = ((t - 0.48f) / 0.52f).coerceIn(0f, 1f)
                // Rapid pro bass swap in first 12% after midpoint
                val swapP = (p / 0.22f).coerceIn(0f, 1f)
                incoming.eqLow = 0.06f + 0.46f * swapP
                outgoing.eqLow = 0.5f * (1f - swapP * 0.90f)
                outgoing.eqMid = 0.5f * (1f - p * 0.55f)
                outgoing.filterValue = 0.14f + p * 0.45f
                if (state.autoFxEnabled && p > 0.45f) {
                    outgoing.activeFx = BeatFxType.ECHO
                    outgoing.fxWet = 0.35f + p * 0.3f
                }
            }

            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    private suspend fun executeFilterSweep(
        outgoing: com.auradj.ai.audio.DjDeckChannel,
        incoming: com.auradj.ai.audio.DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        xfStart: Float,
        xfEnd: Float,
        steps: Int,
        totalDurationMs: Long,
        canSync: Boolean
    ) {
        incoming.eqLow = 0.14f
        incoming.eqMid = 0.5f
        incoming.eqHigh = 0.5f
        incoming.filterValue = -0.68f // Start warm muffled LPF
        incoming.channelVolume = 1.0f
        incoming.isPlaying = true
        if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)

        val stepDelay = (totalDurationMs / steps).coerceAtLeast(20L)
        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val smooth = (0.5 - 0.5 * cos(t * PI)).toFloat()

            engine.crossfader = xfStart + (xfEnd - xfStart) * smooth
            // Sweeping HPF on outgoing + opening LPF on incoming
            outgoing.filterValue = t * 0.72f
            incoming.filterValue = -0.68f * (1f - smooth)

            if (t > 0.45f) {
                val p = ((t - 0.45f) / 0.25f).coerceIn(0f, 1f)
                incoming.eqLow = 0.14f + 0.36f * p
                outgoing.eqLow = 0.5f * (1f - p * 0.85f)
            }
            if (state.autoFxEnabled && t in 0.55f..0.85f) {
                outgoing.activeFx = BeatFxType.REVERB
                outgoing.fxWet = 0.42f
            }

            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    private suspend fun executeEchoOut(
        outgoing: com.auradj.ai.audio.DjDeckChannel,
        incoming: com.auradj.ai.audio.DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        xfStart: Float,
        xfEnd: Float,
        steps: Int,
        totalDurationMs: Long,
        canSync: Boolean
    ) {
        outgoing.activeFx = BeatFxType.ECHO
        outgoing.fxWet = 0.45f
        var launchedIncoming = false
        val stepDelay = (totalDurationMs / steps).coerceAtLeast(20L)

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()

            if (t < 0.38f) {
                val p = t / 0.38f
                outgoing.fxWet = 0.45f + p * 0.42f
                outgoing.filterValue = p * 0.42f
            } else {
                if (!launchedIncoming) {
                    launchedIncoming = true
                    incoming.resetMixerNeutral()
                    if (!canSync) {
                        incoming.playbackRate = 1.0f
                    }
                    incoming.isPlaying = true
                    if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)
                    pushLog("🌊 Echo Out 3/4 + entrada limpia en Deck ${incomingId.name}")
                }
                val p = ((t - 0.38f) / 0.62f).coerceIn(0f, 1f)
                val smooth = (0.5 - 0.5 * cos(p * PI)).toFloat()
                engine.crossfader = xfStart + (xfEnd - xfStart) * smooth
                outgoing.eqLow = 0.5f * (1f - p)
                outgoing.filterValue = 0.42f + p * 0.40f
                outgoing.channelVolume = (1f - p * 0.85f).coerceAtLeast(0.15f)
            }

            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    private suspend fun executeDropCut(
        outgoing: com.auradj.ai.audio.DjDeckChannel,
        incoming: com.auradj.ai.audio.DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        xfStart: Float,
        xfEnd: Float,
        steps: Int,
        totalDurationMs: Long,
        canSync: Boolean
    ) {
        val inTrack = incoming.loadedTrack?.info
        // Cue incoming near drop/groove for high-impact cut
        if (inTrack != null && !canSync) {
            incoming.seekMs(inTrack.mixInMs)
        }

        var dropped = false
        val stepDelay = (totalDurationMs / steps).coerceAtLeast(20L)

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()

            when {
                t < 0.25f -> {
                    outgoing.activeFx = BeatFxType.ROLL_1_4
                    outgoing.fxWet = 0.82f
                    outgoing.filterValue = (t / 0.25f) * 0.28f
                }
                t < 0.46f -> {
                    outgoing.activeFx = BeatFxType.ROLL_1_8
                    outgoing.fxWet = 0.90f
                    outgoing.filterValue = 0.28f + ((t - 0.25f) / 0.21f) * 0.30f
                }
                t < 0.55f -> {
                    outgoing.activeFx = BeatFxType.ROLL_1_16
                    outgoing.fxWet = 0.95f
                    outgoing.filterValue = 0.65f
                }
                else -> {
                    if (!dropped) {
                        dropped = true
                        incoming.resetMixerNeutral()
                        incoming.isPlaying = true
                        if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)
                        engine.crossfader = xfEnd
                        outgoing.activeFx = BeatFxType.REVERB
                        outgoing.fxWet = 0.65f
                        outgoing.channelVolume = 0.22f
                        pushLog("🔥 DROP CUT ejecutado hacia Deck ${incomingId.name}")
                    }
                    val p = ((t - 0.55f) / 0.45f).coerceIn(0f, 1f)
                    outgoing.channelVolume = 0.22f * (1f - p)
                }
            }

            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    private fun resolveTransitionStyle(selected: TransitionStyle, bpmDelta: Float): TransitionStyle {
        if (selected != TransitionStyle.AUTO_AI) return selected
        // Large BPM gap (e.g. Tech House 126 -> Reggaeton 98): use Echo Out or Drop Cut like a pro DJ
        if (bpmDelta > 10.5f) {
            return if (lastStyleIndex++ % 2 == 0) TransitionStyle.ECHO_OUT else TransitionStyle.DROP_CUT
        }
        val clubRotation = listOf(
            TransitionStyle.BASS_SWAP,
            TransitionStyle.FILTER_SWEEP,
            TransitionStyle.ECHO_OUT,
            TransitionStyle.BASS_SWAP,
            TransitionStyle.DROP_CUT
        )
        val style = clubRotation[lastStyleIndex % clubRotation.size]
        lastStyleIndex++
        return style
    }
}
