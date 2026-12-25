package com.auradj.ai.ai

import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.DjDeckChannel
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.AppMode
import com.auradj.ai.model.AutoDjPhase
import com.auradj.ai.model.AutoDjUiState
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DjPersonality
import com.auradj.ai.model.MixPlan
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TransitionTechnique
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min

/**
 * AURA AI DJ Director:
 * Understands song anatomy (Intro, Vocal, Drop, Breakdown/"Calmita", Groove, Outro),
 * dynamically plans WHERE and WHY to transition (mid-track, pre-breakdown, breakdown glide, or outro),
 * and executes 6 authentic pro DJ routines including real-time Vocal Stem Mashups,
 * Echo Slam dry-cuts, Vinyl Backspin drops, and 3-Deck Rhythm Bridging!
 */
class AutoDjController(
    private val engine: DjAudioEngine,
    private val scope: CoroutineScope,
    private val onPeekNextTracks: () -> List<TrackInfo>,
    private val onResolveTrack: suspend (TrackInfo) -> PcmAudioTrack?,
    private val onConsumeFromQueue: (String) -> Unit,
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
    private var plannedForTrackId: String? = null
    private var recentTechniques = ArrayDeque<TransitionTechnique>()
    private var lastFlourishBar = -1

    private fun updateState(transform: (AutoDjUiState) -> AutoDjUiState) {
        state = transform(state)
        onStateChanged(state)
    }

    private fun pushLog(entry: String) {
        updateState { s ->
            s.copy(aiLog = (listOf(entry) + s.aiLog).take(8))
        }
    }

    fun startMonitor() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(100)
                tickDirector()
            }
        }
    }

    fun stopAll() {
        transitionJob?.cancel()
        monitorJob?.cancel()
    }

    fun invalidatePlan() {
        plannedForTrackId = null
    }

    fun setAutoDjEnabled(enabled: Boolean) {
        if (!enabled) {
            transitionJob?.cancel()
            engine.deckC.isPlaying = false
            engine.deckCMixLevel = 0f
            updateState {
                it.copy(
                    enabled = false,
                    phase = AutoDjPhase.IDLE,
                    transitionProgress = 0f,
                    aiHeadline = "Modo Manual + Co-Piloto IA",
                    aiDetail = "Control total de 3 Decks, Stems y FX. Dispara rutinas IA cuando quieras."
                )
            }
            pushLog("🎛️ Auto-DJ pausado • Modo DJ Pro manual")
        } else {
            plannedForTrackId = null
            updateState {
                it.copy(
                    enabled = true,
                    phase = AutoDjPhase.MONITORING,
                    aiHeadline = "AURA AI Director activo",
                    aiDetail = "Analizando estructura musical para planear la próxima mezcla inteligente..."
                )
            }
            pushLog("🤖 AURA AI Director tomando cabina (${state.personality.label})")
        }
    }

    fun setPersonality(personality: DjPersonality) {
        plannedForTrackId = null
        updateState { it.copy(personality = personality) }
        pushLog("🎧 Estilo DJ cambiado a: ${personality.label}")
    }

    fun setAllowTripleDeck(enabled: Boolean) {
        plannedForTrackId = null
        updateState { it.copy(allowTripleDeck = enabled) }
    }

    fun setAutoStemsEnabled(enabled: Boolean) {
        plannedForTrackId = null
        updateState { it.copy(autoStemsEnabled = enabled) }
    }

    fun setAutoFxEnabled(enabled: Boolean) {
        updateState { it.copy(autoFxEnabled = enabled) }
    }

    fun setHarmonicSortEnabled(enabled: Boolean) {
        plannedForTrackId = null
        updateState { it.copy(harmonicSortEnabled = enabled) }
    }

    fun setMasterDeck(deckId: DeckId) {
        if (deckId == DeckId.C) return
        updateState { it.copy(masterDeck = deckId) }
        plannedForTrackId = null
    }

    private suspend fun tickDirector() {
        val deckA = engine.deckA
        val deckB = engine.deckB

        val masterId = when {
            deckA.isPlaying && !deckB.isPlaying -> DeckId.A
            deckB.isPlaying && !deckA.isPlaying -> DeckId.B
            engine.crossfader <= 0f -> DeckId.A
            else -> DeckId.B
        }
        val master = engine.deck(masterId)
        val masterTrack = master.loadedTrack?.info

        updateCoPilotRecommendations(masterId, masterTrack)

        if (!state.enabled || transitionJob?.isActive == true) return

        if (!master.isPlaying || masterTrack == null) {
            if (state.phase != AutoDjPhase.IDLE) {
                updateState { it.copy(phase = AutoDjPhase.IDLE, countdownBeats = 0) }
            }
            return
        }

        // Build a bespoke musical MixPlan whenever a new track takes over the Master deck!
        val planKey = "${masterId.name}_${masterTrack.id}_${state.personality.name}"
        if (plannedForTrackId != planKey || state.currentPlan == null) {
            val newPlan = createSmartMixPlan(masterId, masterTrack)
            plannedForTrackId = planKey
            updateState {
                it.copy(
                    masterDeck = masterId,
                    currentPlan = newPlan,
                    phase = AutoDjPhase.MONITORING
                )
            }
            if (newPlan != null) {
                pushLog("🧠 Plan IA: ${newPlan.technique.shortLabel} → '${newPlan.incomingTrackTitle}' (${newPlan.triggerReason})")
            }
        }

        val plan = state.currentPlan ?: return
        val posMs = master.getPositionMs()
        val effectiveBpm = master.getEffectiveBpm().coerceIn(70f, 180f)
        val msPerBeat = 60000.0 / effectiveBpm

        // Subtle live club DJ flourishes between mixes (phrase-end 1-beat gate or echo kiss!)
        if (state.autoFxEnabled && posMs > 8000L && plan.triggerAtMs - posMs > 5500L) {
            val currentBar = ((posMs - masterTrack.firstBeatMs) / (msPerBeat * 4.0)).toInt()
            if (currentBar > 2 && currentBar % 8 == 7 && currentBar != lastFlourishBar) {
                lastFlourishBar = currentBar
                scope.launch(Dispatchers.Default) {
                    if (transitionJob?.isActive != true && state.enabled && master.isPlaying) {
                        val useGate = currentBar % 16 == 7
                        master.activeFx = if (useGate) BeatFxType.TRANCE_GATE else BeatFxType.ECHO
                        master.fxWet = if (useGate) 0.55f else 0.30f
                        delay((msPerBeat * 1.0).toLong())
                        if (transitionJob?.isActive != true) {
                            master.activeFx = BeatFxType.NONE
                        }
                    }
                }
            }
        }

        val msUntilMix = plan.triggerAtMs - posMs
        val beatsUntilMix = (msUntilMix / msPerBeat).toInt().coerceAtLeast(0)

        if (msUntilMix <= 0L) {
            triggerTransition(fromDeck = masterId, forcedTechnique = plan.technique, existingPlan = plan)
        } else {
            val secLabel = master.getCurrentSection().label
            val headline = if (beatsUntilMix <= 16) {
                "En $beatsUntilMix beats: ${plan.technique.label}"
            } else {
                "[$secLabel] ${masterTrack.title} → ${plan.technique.shortLabel}"
            }
            updateState {
                it.copy(
                    masterDeck = masterId,
                    phase = if (beatsUntilMix <= 12) AutoDjPhase.PREPARING else AutoDjPhase.MONITORING,
                    countdownBeats = beatsUntilMix,
                    aiHeadline = headline,
                    aiDetail = plan.triggerReason
                )
            }
        }
    }

    /**
     * Analyzes the current song's sections (Drop, Breakdown/"Calmita", Vocal, Groove, Outro)
     * plus the incoming song's BPM/Camelot/energy to pick the ideal technique AND exact mix point!
     */
    private fun createSmartMixPlan(outgoingId: DeckId, current: TrackInfo): MixPlan? {
        val incomingId = if (outgoingId == DeckId.A) DeckId.B else DeckId.A
        val candidates = onPeekNextTracks().filter { it.id != current.id }
        val next = if (state.harmonicSortEnabled && candidates.isNotEmpty()) {
            candidates.take(4).maxByOrNull { TrackAnalyzer.computeMixCompatibility(current, it).first }
        } else {
            candidates.firstOrNull()
        } ?: onGetLibrarySnapshot().firstOrNull { it.id != current.id } ?: return null

        val bridge = if (state.allowTripleDeck) {
            (candidates + onGetLibrarySnapshot()).firstOrNull {
                it.id != current.id && it.id != next.id && abs(it.bpm - current.bpm) <= 10f
            }
        } else null

        val bpmDelta = abs(current.bpm - next.bpm)
        val (compatScore, _) = TrackAnalyzer.computeMixCompatibility(current, next)
        val canSync = bpmDelta <= 10.5f

        // Score & select a fresh, musically justified pro DJ technique!
        val technique = chooseBestTechnique(canSync, compatScore, current, next, bridge != null)

        val msPerBar = ((60000.0 / current.bpm.coerceIn(70f, 180f)) * 4.0).toLong()
        val dur = current.durationMs
        val currentPos = engine.deck(outgoingId).getPositionMs()

        // Dynamically decide WHERE in the song to mix and WHY!
        val (rawTriggerMs, triggerReason, entryMs, beats) = when (technique) {
            TransitionTechnique.ECHO_SLAM_DROP -> {
                // Mix RIGHT BEFORE "la calmita" (breakdown) so energy never dips, OR after Drop 1!
                val preBreakdown = (current.breakdownMs - msPerBar * 2).coerceAtLeast(current.dropMs + msPerBar * 3)
                val targetTrigger = if (preBreakdown > currentPos + 4000L && preBreakdown < dur - 8000L) {
                    preBreakdown
                } else {
                    (current.mixOutMs - msPerBar).coerceAtLeast((dur * 0.52).toLong())
                }
                Quad(
                    targetTrigger,
                    "Antes de la calmita • Golpe en seco con Echo corto y slam directo al Drop de '${next.title}'",
                    next.dropMs,
                    8
                )
            }
            TransitionTechnique.VOCAL_STEM_MASHUP -> {
                // Mix mid-track right over the Drop/Vocal groove so both tracks ride as a live remix!
                val midGroove = if (state.personality == DjPersonality.PARTY_HYPE) {
                    (current.dropMs + msPerBar * 4).coerceAtMost(current.breakdownMs)
                } else {
                    (current.breakdownMs + msPerBar * 3).coerceAtMost(current.mixOutMs)
                }
                val targetTrigger = if (midGroove > currentPos + 4000L && midGroove < dur - 12000L) {
                    midGroove
                } else {
                    (dur * 0.48).toLong()
                }
                Quad(
                    targetTrigger,
                    "Match $compatScore% (${current.camelotKey}→${next.camelotKey}) • Quita voz a '${next.title}', mezcla ritmos y hace Vocal Swap en compás",
                    next.mixInMs,
                    24
                )
            }
            TransitionTechnique.TRIPLE_DECK_BRIDGE -> {
                // Mid-to-late energetic phrase where Deck C locks a 4-bar instrumental rhythm bridge!
                val bridgePoint = (current.dropMs + msPerBar * 5).coerceIn((dur * 0.42).toLong(), (dur * 0.72).toLong())
                val targetTrigger = if (bridgePoint > currentPos + 4000L) bridgePoint else (dur * 0.56).toLong()
                Quad(
                    targetTrigger,
                    "3 Decks en vivo • Deck C (${bridge?.title ?: "Puente"}) sostiene el ritmo sin voz mientras cruza A → '${next.title}'",
                    next.mixInMs,
                    24
                )
            }
            TransitionTechnique.BACKSPIN_DROP -> {
                // High-impact rewind right at the climax of a drop before the breakdown!
                val climax = (current.breakdownMs - msPerBar).coerceIn((dur * 0.40).toLong(), (dur * 0.76).toLong())
                val targetTrigger = if (climax > currentPos + 4000L) climax else (dur * 0.62).toLong()
                Quad(
                    targetTrigger,
                    "Clímax del Drop • Build-up + Vinyl Backspin explosivo cayendo al Drop de '${next.title}'",
                    next.dropMs,
                    8
                )
            }
            TransitionTechnique.BREAKDOWN_GLIDE -> {
                // Enter RIGHT inside "la calmita" (Breakdown) to glide BPM smoothly without clashing kicks!
                val calmStart = current.breakdownMs.coerceIn((dur * 0.38).toLong(), (dur * 0.74).toLong())
                val targetTrigger = if (calmStart > currentPos + 3500L) calmStart else (dur * 0.55).toLong()
                Quad(
                    targetTrigger,
                    "En la calmita (${formatSimple(targetTrigger)}) • Desliza tempo ${"%.0f".format(current.bpm)}→${"%.0f".format(next.bpm)} BPM y doble caída",
                    next.mixInMs,
                    16
                )
            }
            TransitionTechnique.HYPNOTIC_LONG_BLEND -> {
                // Long 32-beat club journey riding into the outro
                val longStart = (current.mixOutMs - msPerBar * 3).coerceIn((dur * 0.54).toLong(), (dur * 0.76).toLong())
                val targetTrigger = if (longStart > currentPos + 4000L) longStart else (dur * 0.62).toLong()
                Quad(
                    targetTrigger,
                    "Flujo armónico $compatScore% • Mezcla lenta de 32 beats tejiendo hi-hats, filtro y Bass Swap",
                    next.mixInMs,
                    32
                )
            }
        }

        // Ensure trigger never fires past 82% of track duration so transitions always have room!
        val safeTriggerMs = rawTriggerMs.coerceIn(
            (currentPos + 3500L).coerceAtMost((dur * 0.80).toLong()),
            (dur * 0.80).toLong().coerceAtLeast(8000L)
        )

        return MixPlan(
            outgoingDeck = outgoingId,
            incomingDeck = incomingId,
            useBridgeDeckC = technique == TransitionTechnique.TRIPLE_DECK_BRIDGE && bridge != null,
            technique = technique,
            triggerAtMs = safeTriggerMs,
            triggerReason = triggerReason,
            targetEntryMs = entryMs,
            incomingTrackTitle = next.title,
            bridgeTrackTitle = bridge?.title ?: "",
            plannedBeats = beats
        )
    }

    private fun chooseBestTechnique(
        canSync: Boolean,
        compatScore: Int,
        current: TrackInfo,
        next: TrackInfo,
        hasBridgeTrack: Boolean
    ): TransitionTechnique {
        // Large BPM gap (e.g. House 126 <-> Reggaeton 98): pick tempo-smart pro moves!
        if (!canSync) {
            val tempoGapMoves = listOf(
                TransitionTechnique.ECHO_SLAM_DROP,
                TransitionTechnique.BACKSPIN_DROP,
                TransitionTechnique.BREAKDOWN_GLIDE
            )
            return tempoGapMoves.firstOrNull { it !in recentTechniques } ?: TransitionTechnique.ECHO_SLAM_DROP
        }

        val pool = when (state.personality) {
            DjPersonality.STEM_MASHUP -> buildList {
                if (state.autoStemsEnabled) add(TransitionTechnique.VOCAL_STEM_MASHUP)
                if (state.allowTripleDeck && hasBridgeTrack) add(TransitionTechnique.TRIPLE_DECK_BRIDGE)
                add(TransitionTechnique.ECHO_SLAM_DROP)
                add(TransitionTechnique.HYPNOTIC_LONG_BLEND)
            }
            DjPersonality.PARTY_HYPE -> buildList {
                add(TransitionTechnique.ECHO_SLAM_DROP)
                if (state.autoStemsEnabled) add(TransitionTechnique.VOCAL_STEM_MASHUP)
                add(TransitionTechnique.BACKSPIN_DROP)
                if (state.allowTripleDeck && hasBridgeTrack) add(TransitionTechnique.TRIPLE_DECK_BRIDGE)
            }
            DjPersonality.DEEP_SMOOTH -> listOf(
                TransitionTechnique.HYPNOTIC_LONG_BLEND,
                TransitionTechnique.VOCAL_STEM_MASHUP,
                TransitionTechnique.BREAKDOWN_GLIDE
            )
            DjPersonality.CLUB_PRO -> buildList {
                if (state.autoStemsEnabled && compatScore >= 72) add(TransitionTechnique.VOCAL_STEM_MASHUP)
                add(TransitionTechnique.ECHO_SLAM_DROP)
                if (state.allowTripleDeck && hasBridgeTrack) add(TransitionTechnique.TRIPLE_DECK_BRIDGE)
                add(TransitionTechnique.HYPNOTIC_LONG_BLEND)
                add(TransitionTechnique.BACKSPIN_DROP)
                add(TransitionTechnique.BREAKDOWN_GLIDE)
            }
        }

        val fresh = pool.firstOrNull { it !in recentTechniques } ?: pool.first()
        return fresh
    }

    private fun recordTechnique(t: TransitionTechnique) {
        recentTechniques.addLast(t)
        while (recentTechniques.size > 2) recentTechniques.removeFirst()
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

        val sec = engine.deck(masterId).getCurrentSection()
        val coachTip = when {
            transitionJob?.isActive == true ->
                "IA ejecutando ${state.activeTechnique.label} (${(state.transitionProgress * 100).toInt()}%) — Stems y FX en vivo."
            sec == SectionType.BREAKDOWN ->
                "Estás en la CALMITA: momento perfecto para 'Calmita Glide' o lanzar un 'Echo Slam' hacia el Drop!"
            otherDeck.loadedTrack == null ->
                "Carga '${bestCandidate?.title ?: "track"}' ($bestScore% match) en Deck ${otherId.name} y prueba 'Vocal Swap' o '3-Deck Mix'."
            !otherDeck.isPlaying -> {
                val otherTrack = otherDeck.loadedTrack!!.info
                val bpmDiff = abs(otherTrack.bpm - engine.deck(masterId).getEffectiveBpm())
                if (bpmDiff > 11f) {
                    "Cambio fuerte de ritmo (${bpmDiff.toInt()} BPM): dispara 'Echo Slam' o 'Backspin' para caer directo al Drop."
                } else {
                    "Deck ${otherId.name} compatible (${otherTrack.camelotKey}): silencia VOCAL en ${otherId.name} para mezclar ritmos o pulsa 'Vocal Swap'."
                }
            }
            else ->
                "¡Mezclando en vivo! Prueba mutear VOCAL en Deck ${masterId.name} y activar Deck C como puente rítmico."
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
     * Triggers an immediate pro DJ transition routine (either planned automatically or invoked via 1-tap AI button).
     */
    fun triggerTransition(
        fromDeck: DeckId? = null,
        forcedTechnique: TransitionTechnique? = null,
        existingPlan: MixPlan? = null
    ) {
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
                runTransitionRoutine(outgoingId, incomingId, forcedTechnique, existingPlan)
            } finally {
                engine.deckC.isPlaying = false
                engine.deckC.loopActive = false
                engine.deckCMixLevel = 0f
                plannedForTrackId = null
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

    private suspend fun runTransitionRoutine(
        outgoingId: DeckId,
        incomingId: DeckId,
        forcedTechnique: TransitionTechnique?,
        existingPlan: MixPlan?
    ) {
        val outgoing = engine.deck(outgoingId)
        val incoming = engine.deck(incomingId)
        val outTrack = outgoing.loadedTrack?.info

        updateState {
            it.copy(
                phase = AutoDjPhase.PREPARING,
                transitionProgress = 0f,
                aiHeadline = "Preparando transición hacia Deck ${incomingId.name}...",
                aiDetail = "Sincronizando fase, analizando Stems y punto exacto de entrada"
            )
        }

        // Resolve incoming track if needed (auto-load next track from queue!)
        val needsLoad = incoming.loadedTrack == null ||
            (state.enabled && !incoming.isPlaying) ||
            (incoming.loadedTrack?.info?.id == outTrack?.id)

        if (needsLoad) {
            val nextInfo = pickNextTrackInfo(outTrack)
            val nextPcm = nextInfo?.let { onResolveTrack(it) }
            if (nextPcm == null) {
                updateState {
                    it.copy(
                        phase = AutoDjPhase.IDLE,
                        aiHeadline = "Sin canciones en cola",
                        aiDetail = "Agrega más tracks a la biblioteca o cola."
                    )
                }
                return
            }
            onConsumeFromQueue(nextPcm.info.id)
            incoming.loadTrack(nextPcm, autoSeekMs = nextPcm.info.mixInMs)
            incoming.resetMixerNeutral()
        }

        val inTrack = incoming.loadedTrack?.info ?: return

        // If outgoing isn't playing, launch incoming cleanly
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
            pushLog("▶️ Inicio en Deck ${incomingId.name}: ${inTrack.title}")
            return
        }

        val outBpm = outgoing.getEffectiveBpm()
        val bpmDelta = abs(outBpm - inTrack.bpm)
        val canSync = engine.syncDeckTo(incomingId, outgoingId, snapPhase = false)

        // Pick routine (honoring forced button or intelligent plan)
        var technique = forcedTechnique ?: existingPlan?.technique ?: chooseBestTechnique(
            canSync = canSync,
            compatScore = TrackAnalyzer.computeMixCompatibility(outTrack, inTrack).first,
            current = outTrack,
            next = inTrack,
            hasBridgeTrack = state.allowTripleDeck && onGetLibrarySnapshot().size >= 3
        )
        // If user forced a synced mashup on an incompatible tempo gap, smartly adapt to Echo Slam!
        if (!canSync && (technique == TransitionTechnique.VOCAL_STEM_MASHUP || technique == TransitionTechnique.HYPNOTIC_LONG_BLEND)) {
            if (forcedTechnique == null) technique = TransitionTechnique.ECHO_SLAM_DROP
        }

        // Load 3rd Bridge Deck C if doing TRIPLE_DECK_BRIDGE
        var bridgePcm: PcmAudioTrack? = null
        if (technique == TransitionTechnique.TRIPLE_DECK_BRIDGE) {
            val bridgeInfo = onGetLibrarySnapshot().firstOrNull {
                it.id != outTrack.id && it.id != inTrack.id && abs(it.bpm - outBpm) <= 10.5f
            } ?: onGetLibrarySnapshot().firstOrNull { it.id != outTrack.id && it.id != inTrack.id }
            bridgePcm = bridgeInfo?.let { onResolveTrack(it) }
            if (bridgePcm == null) {
                technique = TransitionTechnique.VOCAL_STEM_MASHUP
            }
        }

        recordTechnique(technique)

        updateState {
            it.copy(
                phase = AutoDjPhase.MIXING,
                activeTechnique = technique,
                aiHeadline = "${technique.label} → ${inTrack.title}",
                aiDetail = if (canSync) {
                    "Sync ${"%.1f".format(outBpm)} BPM • ${outTrack.camelotKey}→${inTrack.camelotKey} • Stems & FX activos"
                } else {
                    "Cambio creativo ${"%.0f".format(outBpm)}→${"%.0f".format(inTrack.bpm)} BPM"
                }
            )
        }
        pushLog("🔥 ${technique.label}: '${outTrack.title}' → '${inTrack.title}'")

        // Wait briefly for next beat boundary so every transition starts dead-on the beat!
        waitForNextBeat(outgoing, maxWaitMs = 550L)

        val msPerBeat = 60000.0 / outBpm.coerceIn(72f, 180f)
        val xfStart = if (outgoingId == DeckId.A) -1.0f else 1.0f
        val xfEnd = if (incomingId == DeckId.A) -1.0f else 1.0f

        when (technique) {
            TransitionTechnique.VOCAL_STEM_MASHUP -> executeVocalStemMashup(
                outgoing, incoming, outgoingId, incomingId, xfStart, xfEnd, msPerBeat, canSync
            )
            TransitionTechnique.ECHO_SLAM_DROP -> executeEchoSlamDrop(
                outgoing, incoming, outgoingId, incomingId, xfStart, xfEnd, msPerBeat, canSync
            )
            TransitionTechnique.TRIPLE_DECK_BRIDGE -> executeTripleDeckBridge(
                outgoing, incoming, outgoingId, incomingId, bridgePcm!!, xfStart, xfEnd, msPerBeat, canSync
            )
            TransitionTechnique.BACKSPIN_DROP -> executeBackspinDrop(
                outgoing, incoming, outgoingId, incomingId, xfStart, xfEnd, msPerBeat, canSync
            )
            TransitionTechnique.BREAKDOWN_GLIDE -> executeBreakdownGlide(
                outgoing, incoming, outgoingId, incomingId, xfStart, xfEnd, msPerBeat
            )
            TransitionTechnique.HYPNOTIC_LONG_BLEND -> executeHypnoticLongBlend(
                outgoing, incoming, outgoingId, incomingId, xfStart, xfEnd, msPerBeat, canSync
            )
        }

        // Clean post-mix stabilization
        outgoing.isPlaying = false
        outgoing.resetMixerNeutral()
        outgoing.syncEnabled = false
        engine.deckC.isPlaying = false
        engine.deckC.loopActive = false
        engine.deckC.resetMixerNeutral()
        engine.deckCMixLevel = 0f

        engine.crossfader = xfEnd
        incoming.resetMixerNeutral()

        // Smoothly glide incoming back to its natural native BPM over 3.5 seconds
        if (abs(incoming.playbackRate - 1.0f) > 0.005f) {
            val startRate = incoming.playbackRate
            for (k in 1..35) {
                incoming.playbackRate = startRate + (1.0f - startRate) * (k / 35f)
                delay(90)
            }
            incoming.playbackRate = 1.0f
            incoming.syncEnabled = false
        }

        updateState {
            it.copy(
                masterDeck = incomingId,
                phase = if (it.enabled) AutoDjPhase.MONITORING else AutoDjPhase.IDLE,
                transitionProgress = 0f,
                aiHeadline = "En vivo • ${inTrack.title}",
                aiDetail = "Deck ${incomingId.name} en Master • ${"%.1f".format(inTrack.bpm)} BPM • Key ${inTrack.camelotKey}"
            )
        }
        pushLog("✅ Deck ${incomingId.name} al mando: ${inTrack.title}")
    }

    // =========================================================================
    // 1. VOCAL STEM MASHUP ("Quita la voz a B, mezcla su ritmo con la voz de A,
    //    y en el momento perfecto hace el Vocal + Bass Swap en vivo!")
    // =========================================================================
    private suspend fun executeVocalStemMashup(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        xfStart: Float,
        xfEnd: Float,
        msPerBeat: Double,
        canSync: Boolean
    ) {
        val inTrack = incoming.loadedTrack!!.info
        incoming.seekMs(inTrack.mixInMs)
        // Strip incoming VOCAL & sub-bass so its beat/groove interlocks cleanly beneath outgoing's vocal!
        incoming.stemVocal = 0.0f
        incoming.stemMelody = 0.72f
        incoming.stemBeat = 0.92f
        incoming.eqLow = 0.08f
        incoming.eqMid = 0.45f
        incoming.eqHigh = 0.48f
        incoming.filterValue = 0f
        incoming.channelVolume = 1.0f
        incoming.isPlaying = true
        if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)

        pushLog("🎤 Mashup Stems: Voz de Deck ${outgoingId.name} + Ritmo sin voz de Deck ${incomingId.name}")

        val totalMs = (24 * msPerBeat).toLong().coerceIn(8000L, 18000L)
        val steps = (totalMs / 30L).toInt().coerceAtLeast(100)
        val stepDelay = (totalMs / steps).coerceAtLeast(22L)
        var vocalSwapped = false

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()

            when {
                // Phase 1 (0%..46%): Bring Deck B rhythm into center mix under Deck A's vocal!
                t < 0.46f -> {
                    val p = t / 0.46f
                    val smooth = (0.5 - 0.5 * cos(p * PI)).toFloat()
                    engine.crossfader = xfStart + (0.0f - xfStart) * smooth
                    // Thin outgoing melody slightly so the live mashup breathes cleanly
                    outgoing.stemMelody = 1.0f - 0.32f * smooth
                    incoming.stemVocal = 0.0f
                    incoming.eqLow = 0.08f + 0.08f * smooth
                }
                // Phase 2 (46%..56%): PHRASE DOWNBEAT -> INSTANT VOCAL + BASS SWAP!!
                t < 0.56f -> {
                    if (!vocalSwapped) {
                        vocalSwapped = true
                        pushLog("⚡ ¡VOCAL + BASS SWAP! Suelta voz de '${inTrack.title}' y quita voz de Deck ${outgoingId.name}")
                    }
                    val p = (t - 0.46f) / 0.10f
                    outgoing.stemVocal = (1.0f - p).coerceIn(0f, 1f)
                    incoming.stemVocal = p.coerceIn(0f, 1f)
                    incoming.stemMelody = 0.72f + 0.28f * p
                    incoming.eqLow = 0.16f + 0.36f * p
                    outgoing.eqLow = 0.50f * (1f - p * 0.88f)
                    engine.crossfader = 0.0f
                }
                // Phase 3 (56%..100%): Ride Deck A's voiceless rhythm underneath for 8 beats, then dub echo out!
                else -> {
                    val p = (t - 0.56f) / 0.44f
                    val smooth = (0.5 - 0.5 * cos(p * PI)).toFloat()
                    outgoing.stemVocal = 0.0f
                    outgoing.stemBeat = (0.85f * (1f - p * 0.6f)).coerceIn(0.2f, 0.85f)
                    outgoing.filterValue = p * 0.52f
                    if (state.autoFxEnabled && p > 0.35f) {
                        outgoing.activeFx = BeatFxType.ECHO
                        outgoing.fxWet = 0.38f + p * 0.35f
                    }
                    engine.crossfader = 0.0f + (xfEnd - 0.0f) * smooth
                }
            }

            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    // =========================================================================
    // 2. ECHO SLAM DROP ("Golpe en seco con echo corto + PUM entra el Drop!")
    // =========================================================================
    private suspend fun executeEchoSlamDrop(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        xfStart: Float,
        xfEnd: Float,
        msPerBeat: Double,
        canSync: Boolean
    ) {
        val inTrack = incoming.loadedTrack!!.info
        // Cue incoming right onto its punchy DROP (or vocal impact)
        incoming.seekMs(inTrack.dropMs)
        incoming.resetMixerNeutral()
        if (!canSync) incoming.playbackRate = 1.0f

        val totalMs = (8 * msPerBeat).toLong().coerceIn(3600L, 6500L)
        val steps = (totalMs / 25L).toInt().coerceAtLeast(80)
        val stepDelay = (totalMs / steps).coerceAtLeast(20L)

        var slammedDry = false
        var droppedIncoming = false

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()

            when {
                // Phase 1 (0%..44%): High-energy build with Noise Riser + HPF lift
                t < 0.44f -> {
                    val p = t / 0.44f
                    outgoing.activeFx = BeatFxType.NOISE_RISER
                    outgoing.fxWet = 0.25f + p * 0.65f
                    outgoing.filterValue = p * 0.38f
                }
                // Phase 2 (44%..64%): GOLPE EN SECO -> ECHO SLAM! Dry track cuts dead, short echo bounces "PA-PA-PA"
                t < 0.64f -> {
                    if (!slammedDry) {
                        slammedDry = true
                        outgoing.filterValue = 0.25f
                        outgoing.activeFx = BeatFxType.ECHO_SLAM
                        outgoing.fxWet = 0.92f
                        pushLog("💥 ¡GOLPE EN SECO! Echo Slam corto en Deck ${outgoingId.name}...")
                    }
                }
                // Phase 3 (64%..100%): PUM!! Incoming track SLAMS in on Beat 1 at 100% energy!
                else -> {
                    if (!droppedIncoming) {
                        droppedIncoming = true
                        incoming.isPlaying = true
                        if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)
                        engine.crossfader = xfEnd
                        outgoing.channelVolume = 0.35f // Let echo tail ring faintly over the drop
                        pushLog("🚀 ¡DROP SLAM! '${inTrack.title}' cae a máxima potencia")
                    }
                    val p = (t - 0.64f) / 0.36f
                    outgoing.channelVolume = (0.35f * (1f - p)).coerceAtLeast(0f)
                }
            }

            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    // =========================================================================
    // 3. TRIPLE DECK RHYTHM BRIDGE ("Mezcla 3 canciones: Deck C conserva un ritmo
    //    limpio sin voz como puente mientras cambian A y B encima!")
    // =========================================================================
    private suspend fun executeTripleDeckBridge(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        bridgeTrack: PcmAudioTrack,
        xfStart: Float,
        xfEnd: Float,
        msPerBeat: Double,
        canSync: Boolean
    ) {
        val deckC = engine.deckC
        val inTrack = incoming.loadedTrack!!.info

        // Prepare Deck C: 4-bar quantized rhythmic groove loop with VOCAL MUTED!
        deckC.loadTrack(bridgeTrack, autoSeekMs = bridgeTrack.info.grooveLoopMs)
        deckC.resetMixerNeutral()
        deckC.engageQuantizedLoopAt(bridgeTrack.info.grooveLoopMs, beats = 16)
        deckC.stemVocal = 0.0f // Pure instrumental rhythm bridge!
        deckC.stemBeat = 1.0f
        deckC.stemMelody = 0.50f
        deckC.eqLow = 0.16f
        engine.syncDeckTo(DeckId.C, outgoingId, snapPhase = true)
        engine.deckCMixLevel = 0.0f
        deckC.isPlaying = true

        pushLog("🎛️ 3 DECKS: Deck C ('${bridgeTrack.info.title}') entra como puente rítmico sin voz")

        val totalMs = (24 * msPerBeat).toLong().coerceIn(9500L, 19000L)
        val steps = (totalMs / 30L).toInt().coerceAtLeast(120)
        val stepDelay = (totalMs / steps).coerceAtLeast(22L)

        var incomingStarted = false
        var swappedToB = false

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()

            when {
                // Phase 1 (0%..28%): Bring Deck C's locked beat under Deck A, strip Deck A's bass -> A vocal + C rhythm!
                t < 0.28f -> {
                    val p = t / 0.28f
                    engine.deckCMixLevel = p * 0.85f
                    deckC.eqLow = 0.16f + p * 0.34f
                    outgoing.eqLow = 0.50f * (1f - p * 0.85f)
                    outgoing.stemBeat = 1.0f - p * 0.65f
                }
                // Phase 2 (28%..62%): Launch Deck B on top -> ALL 3 DECKS PULSING IN PHASE!
                t < 0.62f -> {
                    if (!incomingStarted) {
                        incomingStarted = true
                        incoming.seekMs(inTrack.mixInMs)
                        incoming.resetMixerNeutral()
                        incoming.stemVocal = 0.0f // Hold vocal until phrase swap
                        incoming.eqLow = 0.10f
                        incoming.filterValue = -0.45f
                        incoming.isPlaying = true
                        if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)
                        pushLog("🔥 3 DECKS ACTIVOS: A (Voz) + C (Ritmo Puente) + B ('${inTrack.title}' entrando)")
                    }
                    val p = (t - 0.28f) / 0.34f
                    val smooth = (0.5 - 0.5 * cos(p * PI)).toFloat()
                    incoming.filterValue = -0.45f * (1f - smooth)
                    engine.crossfader = xfStart + (0.0f - xfStart) * smooth
                    if (state.autoFxEnabled && p > 0.55f) {
                        outgoing.activeFx = BeatFxType.TRANCE_GATE
                        outgoing.fxWet = 0.60f
                    }
                }
                // Phase 3 (62%..100%): Unleash Deck B's Vocal & Bass, wash out Deck A, then smoothly release Deck C!
                else -> {
                    val p = (t - 0.62f) / 0.38f
                    if (!swappedToB) {
                        swappedToB = true
                        outgoing.stemVocal = 0.0f
                        outgoing.activeFx = BeatFxType.ECHO
                        outgoing.fxWet = 0.68f
                        incoming.stemVocal = 1.0f
                        incoming.eqLow = 0.52f
                        deckC.eqLow = 0.12f
                        pushLog("⚡ Cambio completado: '${inTrack.title}' toma el mando, liberando Deck C")
                    }
                    val smooth = (0.5 - 0.5 * cos(p * PI)).toFloat()
                    engine.crossfader = 0.0f + (xfEnd - 0.0f) * smooth
                    deckC.filterValue = p * 0.65f
                    engine.deckCMixLevel = (0.85f * (1f - smooth)).coerceAtLeast(0f)
                }
            }

            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    // =========================================================================
    // 4. VINYL BACKSPIN DROP ("Build-up + Rewind de vinilo explosivo + Drop!")
    // =========================================================================
    private suspend fun executeBackspinDrop(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        xfStart: Float,
        xfEnd: Float,
        msPerBeat: Double,
        canSync: Boolean
    ) {
        val inTrack = incoming.loadedTrack!!.info
        incoming.seekMs(inTrack.dropMs)
        incoming.resetMixerNeutral()
        if (!canSync) incoming.playbackRate = 1.0f

        val totalMs = (8 * msPerBeat).toLong().coerceIn(3600L, 6200L)
        val steps = (totalMs / 25L).toInt().coerceAtLeast(80)
        val stepDelay = (totalMs / steps).coerceAtLeast(20L)

        var spun = false
        var dropped = false

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()

            when {
                t < 0.28f -> {
                    outgoing.activeFx = BeatFxType.ROLL_1_4
                    outgoing.fxWet = 0.85f
                    outgoing.filterValue = (t / 0.28f) * 0.25f
                }
                t < 0.48f -> {
                    outgoing.activeFx = BeatFxType.ROLL_1_8
                    outgoing.fxWet = 0.92f
                    outgoing.filterValue = 0.25f + ((t - 0.28f) / 0.20f) * 0.35f
                }
                t < 0.68f -> {
                    if (!spun) {
                        spun = true
                        outgoing.filterValue = 0f
                        outgoing.triggerBackspin(durationMs = 560)
                        pushLog("⏪ ¡VINYL BACKSPIN! Rewind en Deck ${outgoingId.name} → Drop!")
                    }
                }
                else -> {
                    if (!dropped) {
                        dropped = true
                        incoming.isPlaying = true
                        if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)
                        engine.crossfader = xfEnd
                        pushLog("💥 '${inTrack.title}' cae al Drop tras el Backspin")
                    }
                }
            }

            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    // =========================================================================
    // 5. BREAKDOWN TEMPO GLIDE ("Aprovecha la calmita para deslizar BPM y caer juntos")
    // =========================================================================
    private suspend fun executeBreakdownGlide(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        xfStart: Float,
        xfEnd: Float,
        msPerBeat: Double
    ) {
        val outBpm = outgoing.getEffectiveBpm()
        val inTrack = incoming.loadedTrack!!.info
        val targetBpm = inTrack.bpm

        incoming.seekMs(inTrack.mixInMs)
        incoming.resetMixerNeutral()
        incoming.filterValue = -0.72f
        incoming.eqLow = 0.12f
        incoming.isPlaying = true

        val totalMs = (16 * msPerBeat).toLong().coerceIn(7000L, 14000L)
        val steps = (totalMs / 30L).toInt().coerceAtLeast(100)
        val stepDelay = (totalMs / steps).coerceAtLeast(22L)

        pushLog("🌊 Puente en Calmita: deslizando ${"%.0f".format(outBpm)} → ${"%.0f".format(targetBpm)} BPM")

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val smooth = (0.5 - 0.5 * cos(t * PI)).toFloat()

            // Wash outgoing gently with Club Reverb + rising HPF
            outgoing.activeFx = BeatFxType.REVERB
            outgoing.fxWet = 0.35f + smooth * 0.45f
            outgoing.filterValue = smooth * 0.65f
            outgoing.eqLow = 0.50f * (1f - smooth * 0.85f)

            // Open incoming filter + smoothly glide tempo toward incoming's natural BPM!
            incoming.filterValue = -0.72f * (1f - smooth)
            if (t > 0.45f) {
                val p = ((t - 0.45f) / 0.35f).coerceIn(0f, 1f)
                incoming.eqLow = 0.12f + 0.38f * p
            }

            // Smooth Tempo Glide across the breakdown
            val glideBpm = outBpm + (targetBpm - outBpm) * smooth
            if (abs(targetBpm - outBpm) <= 18f) {
                engine.setSyncedTempoBpm(glideBpm, incomingId)
            }

            engine.crossfader = xfStart + (xfEnd - xfStart) * smooth
            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    // =========================================================================
    // 6. HYPNOTIC LONG BLEND ("Mezcla lenta y elegante de 32 beats estilo club")
    // =========================================================================
    private suspend fun executeHypnoticLongBlend(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        xfStart: Float,
        xfEnd: Float,
        msPerBeat: Double,
        canSync: Boolean
    ) {
        val inTrack = incoming.loadedTrack!!.info
        incoming.seekMs(inTrack.mixInMs)
        incoming.resetMixerNeutral()
        incoming.eqLow = 0.05f
        incoming.eqMid = 0.32f
        incoming.eqHigh = 0.38f
        incoming.stemVocal = 0.20f
        incoming.isPlaying = true
        if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)

        val totalMs = (32 * msPerBeat).toLong().coerceIn(11000L, 21000L)
        val steps = (totalMs / 35L).toInt().coerceAtLeast(130)
        val stepDelay = (totalMs / steps).coerceAtLeast(24L)
        var bassHandedOff = false

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val smooth = (0.5 - 0.5 * cos(t * PI)).toFloat()

            engine.crossfader = xfStart + (xfEnd - xfStart) * smooth

            if (t < 0.50f) {
                val p = t / 0.50f
                incoming.eqHigh = 0.38f + 0.14f * p
                incoming.eqMid = 0.32f + 0.18f * p
                incoming.stemVocal = 0.20f + 0.45f * p
                if (state.autoFxEnabled && t in 0.25f..0.46f) {
                    outgoing.activeFx = BeatFxType.FLANGER
                    outgoing.fxWet = 0.32f
                } else {
                    outgoing.activeFx = BeatFxType.NONE
                }
            } else {
                if (!bassHandedOff) {
                    bassHandedOff = true
                    outgoing.activeFx = BeatFxType.NONE
                    pushLog("🎛️ Bass Swap sedoso en el compás 16 • Transición hipnótica")
                }
                val p = (t - 0.50f) / 0.50f
                val swapP = (p / 0.24f).coerceIn(0f, 1f)
                incoming.eqLow = 0.05f + 0.47f * swapP
                incoming.stemVocal = 0.65f + 0.35f * swapP
                outgoing.eqLow = 0.50f * (1f - swapP * 0.92f)
                outgoing.stemVocal = (1f - p * 1.1f).coerceIn(0f, 1f)
                outgoing.filterValue = p * 0.55f
                if (state.autoFxEnabled && p > 0.50f) {
                    outgoing.activeFx = BeatFxType.ECHO
                    outgoing.fxWet = 0.35f + p * 0.35f
                }
            }

            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    private suspend fun waitForNextBeat(deck: DjDeckChannel, maxWaitMs: Long) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < maxWaitMs) {
            val (phase, _) = deck.getBeatPhaseAndBar()
            if (phase < 0.15f) break
            delay(14)
        }
    }

    private fun pickNextTrackInfo(current: TrackInfo?): TrackInfo? {
        val q = onPeekNextTracks().filter { it.id != current?.id }
        if (q.isNotEmpty()) {
            return if (state.harmonicSortEnabled && current != null) {
                q.take(4).maxByOrNull { TrackAnalyzer.computeMixCompatibility(current, it).first }
            } else q.first()
        }
        return onGetLibrarySnapshot().firstOrNull { it.id != current?.id } ?: onGetLibrarySnapshot().firstOrNull()
    }

    private fun formatSimple(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
