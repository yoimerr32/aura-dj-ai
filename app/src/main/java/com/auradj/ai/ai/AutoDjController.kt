package com.auradj.ai.ai

import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.DjDeckChannel
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.AppMode
import com.auradj.ai.model.AutoDjPhase
import com.auradj.ai.model.AutoDjUiState
import com.auradj.ai.model.AuxDeckRole
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.ComposedMixPlan
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DjEnergyBias
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.TrackInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.random.Random

/**
 * AURA Generative AI DJ Composer:
 * Dynamically composes unique, non-repetitive transitions per pair of tracks using:
 * - Real song anatomy (Intro, Vocal, Drop, Breakdown/"Calma", Groove, Outro)
 * - 14 studio DSP effects (Phaser, Flanger, Ping-Pong, Shimmer Air Space, Radio, Lo-Fi Crush,
 *   Auto-Pan, Beat Gate, Noise Riser, Echo Freeze, Rolls, Backspin, Vinyl Brake, Dub Echo)
 * - Intelligent Stem vocal/rhythm handoffs
 * - Organic, occasional Auxiliary Deck C usage (Percussive Bridge, Acapella Vocal Tease, or Tension Loop)
 *   — strictly staying in STANDBY when a clean 2-deck transition serves the music better.
 */
class AutoDjController(
    private val engine: DjAudioEngine,
    private val scope: CoroutineScope,
    private val onGetActiveQueue: () -> List<TrackInfo>,
    private val onGetEligiblePool: () -> List<TrackInfo>,
    private val onResolveTrack: suspend (TrackInfo) -> PcmAudioTrack?,
    private val onConsumeFromQueue: (String) -> Unit,
    private val onStateChanged: (AutoDjUiState) -> Unit
) {
    @Volatile
    var state: AutoDjUiState = AutoDjUiState()
        private set

    @Volatile
    var currentAppMode: AppMode = AppMode.AUTO_DJ

    private var monitorJob: Job? = null
    private var transitionJob: Job? = null
    private var plannedKey: String? = null
    private val recentPrepFx = ArrayDeque<BeatFxType>()
    private val recentExitFx = ArrayDeque<BeatFxType>()
    private var mixesSinceAuxUsed = 1
    private var lastFlourishBar = -1
    private val rng = Random(System.currentTimeMillis())

    private fun updateState(transform: (AutoDjUiState) -> AutoDjUiState) {
        state = transform(state)
        onStateChanged(state)
    }

    private fun pushLog(entry: String) {
        updateState { s -> s.copy(aiLog = (listOf(entry) + s.aiLog).take(8)) }
    }

    fun startMonitor() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(100)
                tickMonitor()
            }
        }
    }

    fun stopAll() {
        transitionJob?.cancel()
        monitorJob?.cancel()
    }

    fun invalidatePlan() {
        plannedKey = null
        updateState { it.copy(currentPlan = null) }
    }

    fun setAutoDjEnabled(enabled: Boolean) {
        if (!enabled) {
            transitionJob?.cancel()
            releaseAuxDeck()
            updateState {
                it.copy(
                    enabled = false,
                    phase = AutoDjPhase.IDLE,
                    auxRole = AuxDeckRole.STANDBY,
                    transitionProgress = 0f,
                    aiHeadline = "Control manual activo",
                    aiDetail = "Cabina en tus manos. Puedes invocar una mezcla improvisada por IA en cualquier momento."
                )
            }
            pushLog("Auto-DJ en pausa • Control manual")
        } else {
            plannedKey = null
            updateState {
                it.copy(
                    enabled = true,
                    phase = AutoDjPhase.LISTENING,
                    aiHeadline = "AURA AI al mando",
                    aiDetail = "Escuchando estructura, voces y fraseo para componer la siguiente mezcla."
                )
            }
            pushLog("AURA AI activo (${state.energyBias.label})")
        }
    }

    fun setEnergyBias(bias: DjEnergyBias) {
        plannedKey = null
        updateState { it.copy(energyBias = bias) }
        pushLog("Dinámica ajustada a ${bias.label}")
    }

    fun setHarmonicFlowEnabled(enabled: Boolean) {
        plannedKey = null
        updateState { it.copy(harmonicFlowEnabled = enabled) }
    }

    fun setMasterDeck(deckId: DeckId) {
        if (deckId == DeckId.C) return
        updateState { it.copy(masterDeck = deckId) }
        plannedKey = null
    }

    private fun releaseAuxDeck() {
        engine.deckC.isPlaying = false
        engine.deckC.loopActive = false
        engine.deckC.resetMixerNeutral()
        engine.deckCMixLevel = 0f
    }

    private suspend fun tickMonitor() {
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

        updateRecommendations(masterId, masterTrack)

        if (!state.enabled || transitionJob?.isActive == true) return

        if (!master.isPlaying || masterTrack == null) {
            if (state.phase != AutoDjPhase.IDLE) {
                updateState { it.copy(phase = AutoDjPhase.IDLE, countdownBeats = 0) }
            }
            return
        }

        val key = "${masterId.name}_${masterTrack.id}_${state.energyBias.name}"
        if (plannedKey != key || state.currentPlan == null) {
            val composed = composeUniquePlan(masterId, masterTrack)
            plannedKey = key
            updateState {
                it.copy(
                    masterDeck = masterId,
                    currentPlan = composed,
                    phase = AutoDjPhase.LISTENING
                )
            }
            if (composed != null) {
                pushLog("Plan: ${composed.summaryLine} → '${composed.incomingTrackTitle}'")
            }
        }

        val plan = state.currentPlan ?: return
        val posMs = master.getPositionMs()
        val effectiveBpm = master.getEffectiveBpm().coerceIn(70f, 185f)
        val msPerBeat = 60000.0 / effectiveBpm

        // Subtle, organic musical micro-touches during playback (rare & tasteful!)
        if (posMs > 12000L && plan.triggerAtMs - posMs > 7000L) {
            val currentBar = ((posMs - masterTrack.firstBeatMs) / (msPerBeat * 4.0)).toInt()
            if (currentBar > 4 && currentBar % 16 == 15 && currentBar != lastFlourishBar) {
                lastFlourishBar = currentBar
                scope.launch(Dispatchers.Default) {
                    if (transitionJob?.isActive != true && state.enabled && master.isPlaying) {
                        val subtleFx = listOf(BeatFxType.PING_PONG, BeatFxType.PHASER, BeatFxType.ECHO).random(rng)
                        master.activeFx = subtleFx
                        master.fxWet = 0.24f
                        delay((msPerBeat * 1.5).toLong())
                        if (transitionJob?.isActive != true) master.activeFx = BeatFxType.NONE
                    }
                }
            }
        }

        val msUntilMix = plan.triggerAtMs - posMs
        val beatsUntilMix = (msUntilMix / msPerBeat).toInt().coerceAtLeast(0)

        if (msUntilMix <= 0L) {
            triggerImprovisedTransition(fromDeck = masterId, existingPlan = plan)
        } else {
            val secLabel = master.getCurrentSection().label
            val headline = if (beatsUntilMix <= 16) {
                "En $beatsUntilMix beats → ${plan.incomingTrackTitle}"
            } else {
                "${masterTrack.title}  •  $secLabel"
            }
            updateState {
                it.copy(
                    masterDeck = masterId,
                    phase = if (beatsUntilMix <= 12) AutoDjPhase.PREPARING else AutoDjPhase.LISTENING,
                    countdownBeats = beatsUntilMix,
                    aiHeadline = headline,
                    aiDetail = plan.rationale
                )
            }
        }
    }

    /**
     * Composes a unique, non-scripted transition blueprint by analyzing both tracks'
     * BPM, harmonic distance, vocal overlap, song sections, and energy curve.
     */
    private fun composeUniquePlan(outgoingId: DeckId, current: TrackInfo): ComposedMixPlan? {
        val incomingId = if (outgoingId == DeckId.A) DeckId.B else DeckId.A
        val pool = onGetEligiblePool().filter { it.id != current.id }
        val queue = onGetActiveQueue().filter { it.id != current.id && pool.any { p -> p.id == it.id } }

        val next = if (queue.isNotEmpty()) {
            if (state.harmonicFlowEnabled) {
                queue.take(4).maxByOrNull { TrackAnalyzer.computeMixCompatibility(current, it).first }
            } else queue.first()
        } else {
            if (state.harmonicFlowEnabled) {
                pool.maxByOrNull { TrackAnalyzer.computeMixCompatibility(current, it).first }
            } else pool.firstOrNull()
        } ?: return null

        val bpmDelta = abs(current.bpm - next.bpm)
        val canSync = bpmDelta <= 10.5f || (maxOf(current.bpm, next.bpm) / minOf(current.bpm, next.bpm).coerceAtLeast(1f) in 1.92f..2.08f)
        val (compatScore, _) = TrackAnalyzer.computeMixCompatibility(current, next)
        val vocalRisk = current.vocalScore * next.vocalScore
        val msPerBar = ((60000.0 / current.bpm.coerceIn(70f, 185f)) * 4.0).toLong()
        val dur = current.durationMs
        val curPos = engine.deck(outgoingId).getPositionMs()

        // 1. Dynamically pick timing window (mid-track, pre-breakdown, breakdown, or outro)
        val timingChoice = when {
            !canSync -> if (rng.nextFloat() < 0.55f) "PRE_CALMA" else "CALMA"
            state.energyBias == DjEnergyBias.DYNAMIC -> listOf("MID_DROP", "PRE_CALMA", "POST_DROP").random(rng)
            state.energyBias == DjEnergyBias.SMOOTH -> listOf("CALMA", "OUTRO", "POST_DROP").random(rng)
            else -> listOf("MID_DROP", "PRE_CALMA", "CALMA", "OUTRO").random(rng)
        }

        val rawTriggerMs = when (timingChoice) {
            "MID_DROP" -> (current.dropMs + msPerBar * 5).coerceIn((dur * 0.40).toLong(), (dur * 0.62).toLong())
            "PRE_CALMA" -> (current.breakdownMs - msPerBar * 2).coerceIn((dur * 0.38).toLong(), (dur * 0.72).toLong())
            "CALMA" -> current.breakdownMs.coerceIn((dur * 0.40).toLong(), (dur * 0.75).toLong())
            "POST_DROP" -> (current.breakdownMs + msPerBar * 4).coerceIn((dur * 0.52).toLong(), (dur * 0.76).toLong())
            else -> (current.mixOutMs - msPerBar * 2).coerceIn((dur * 0.58).toLong(), (dur * 0.80).toLong())
        }
        val safeTriggerMs = rawTriggerMs.coerceIn(
            (curPos + 4500L).coerceAtMost((dur * 0.82).toLong()),
            (dur * 0.82).toLong().coerceAtLeast(10000L)
        )

        // 2. Compose core handoff mechanics
        val useDryImpactCut = !canSync && rng.nextFloat() < 0.62f ||
            (canSync && timingChoice == "PRE_CALMA" && state.energyBias != DjEnergyBias.SMOOTH && rng.nextFloat() < 0.42f)
        val useBackspinExit = useDryImpactCut && rng.nextFloat() < 0.38f
        val useTempoGlide = !canSync && !useDryImpactCut && abs(current.bpm - next.bpm) <= 22f
        val useStemVocalDuck = canSync && !useDryImpactCut && (vocalRisk >= 0.25f || rng.nextFloat() < 0.65f)
        val useTeaseStabs = canSync && !useDryImpactCut && state.energyBias != DjEnergyBias.SMOOTH && rng.nextFloat() < 0.30f

        // 3. Pick fresh Prep FX & Exit FX from our 14-effect studio rack (no recent repeats!)
        val prepCandidates = when {
            useDryImpactCut -> listOf(BeatFxType.NOISE_RISER, BeatFxType.ROLL_1_8, BeatFxType.RADIO_BANDPASS, BeatFxType.LOFI_CRUSH)
            state.energyBias == DjEnergyBias.SMOOTH -> listOf(BeatFxType.NONE, BeatFxType.SHIMMER_VERB, BeatFxType.PHASER, BeatFxType.AUTO_PAN)
            else -> listOf(BeatFxType.NONE, BeatFxType.PHASER, BeatFxType.FLANGER, BeatFxType.RADIO_BANDPASS, BeatFxType.TRANCE_GATE, BeatFxType.AUTO_PAN, BeatFxType.LOFI_CRUSH, BeatFxType.PING_PONG)
        }
        val prepFx = prepCandidates.filter { it !in recentPrepFx }.ifEmpty { prepCandidates }.random(rng)

        val exitCandidates = when {
            useBackspinExit -> listOf(BeatFxType.BACKSPIN)
            useDryImpactCut -> listOf(BeatFxType.ECHO_SLAM, BeatFxType.VINYL_BRAKE, BeatFxType.ECHO_SLAM)
            useTempoGlide -> listOf(BeatFxType.SHIMMER_VERB, BeatFxType.REVERB, BeatFxType.PING_PONG)
            else -> listOf(BeatFxType.ECHO, BeatFxType.PING_PONG, BeatFxType.SHIMMER_VERB, BeatFxType.REVERB, BeatFxType.NONE)
        }
        val exitFx = exitCandidates.filter { it !in recentExitFx }.ifEmpty { exitCandidates }.random(rng)

        // 4. Organic Auxiliary Deck C decision (ONLY ~30% of transitions when >= 3 eligible tracks exist!)
        val auxCandidates = pool.filter { it.id != next.id && abs(it.bpm - current.bpm) <= 10.5f }
        val shouldUseAux = canSync && !useDryImpactCut && auxCandidates.isNotEmpty() && mixesSinceAuxUsed >= 2 && rng.nextFloat() < 0.42f
        val auxTrack = if (shouldUseAux) auxCandidates.random(rng) else null
        val auxRole = if (auxTrack != null) {
            listOf(AuxDeckRole.PERCUSSIVE_BRIDGE, AuxDeckRole.VOCAL_TEASE, AuxDeckRole.TENSION_LOOP).random(rng)
        } else {
            AuxDeckRole.STANDBY
        }

        // 5. Duration & entry point
        val durationBeats = when {
            useDryImpactCut -> 8
            state.energyBias == DjEnergyBias.SMOOTH -> listOf(24, 32).random(rng)
            auxRole == AuxDeckRole.PERCUSSIVE_BRIDGE -> 24
            else -> listOf(16, 20, 24).random(rng)
        }
        val incomingEntryMs = when {
            useDryImpactCut -> next.dropMs
            timingChoice == "MID_DROP" && rng.nextFloat() < 0.4f -> next.grooveLoopMs
            else -> next.mixInMs
        }

        // Human-readable concise studio summary
        val timingText = when (timingChoice) {
            "MID_DROP" -> "mitad del tema"
            "PRE_CALMA" -> "antes de la calma"
            "CALMA" -> "en la calma"
            "POST_DROP" -> "tras el segundo drop"
            else -> "en el cierre rítmico"
        }
        val handoffMode = when {
            useBackspinExit -> "Backspin + Drop"
            useDryImpactCut && exitFx == BeatFxType.ECHO_SLAM -> "Corte seco + Echo Freeze"
            useDryImpactCut -> "Tape Brake + Drop"
            useTempoGlide -> "Tempo Glide"
            useStemVocalDuck -> "Stems Vocal Swap"
            useTeaseStabs -> "Tease + Bass Swap"
            else -> "EQ + Filtro orgánico"
        }
        val fxSummary = buildList {
            if (prepFx != BeatFxType.NONE) add(prepFx.shortLabel)
            if (exitFx != BeatFxType.NONE) add(exitFx.shortLabel)
            if (auxRole != AuxDeckRole.STANDBY) add("Aux C: ${auxRole.label}")
        }.joinToString(" • ")

        val rationale = "Entra $timingText (${formatTime(safeTriggerMs)}) • $handoffMode" +
            (if (fxSummary.isNotBlank()) " • $fxSummary" else "") +
            " • Match $compatScore%"

        return ComposedMixPlan(
            outgoingDeck = outgoingId,
            incomingDeck = incomingId,
            incomingTrackId = next.id,
            incomingTrackTitle = next.title,
            triggerAtMs = safeTriggerMs,
            incomingEntryMs = incomingEntryMs,
            durationBeats = durationBeats,
            prepFx = prepFx,
            exitFx = exitFx,
            handoffMode = handoffMode,
            auxRole = auxRole,
            auxTrackTitle = auxTrack?.title ?: "",
            useStemVocalDuck = useStemVocalDuck,
            useTempoGlide = useTempoGlide,
            useDryImpactCut = useDryImpactCut,
            useBackspinExit = useBackspinExit,
            useTeaseStabs = useTeaseStabs,
            summaryLine = handoffMode,
            rationale = rationale
        )
    }

    /**
     * Improvises and executes a transition right now (either automatically at the planned bar
     * or when the user taps "Siguiente Mezcla").
     */
    fun triggerImprovisedTransition(fromDeck: DeckId? = null, existingPlan: ComposedMixPlan? = null) {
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
                executeComposedTransition(outgoingId, incomingId, existingPlan)
            } finally {
                releaseAuxDeck()
                plannedKey = null
                updateState {
                    it.copy(
                        auxRole = AuxDeckRole.STANDBY,
                        transitionProgress = 0f,
                        phase = if (it.enabled) AutoDjPhase.LISTENING else AutoDjPhase.IDLE
                    )
                }
            }
        }
    }

    private suspend fun executeComposedTransition(
        outgoingId: DeckId,
        incomingId: DeckId,
        existingPlan: ComposedMixPlan?
    ) {
        val outgoing = engine.deck(outgoingId)
        val incoming = engine.deck(incomingId)
        val outTrack = outgoing.loadedTrack?.info

        updateState {
            it.copy(
                phase = AutoDjPhase.PREPARING,
                transitionProgress = 0f,
                aiHeadline = "Componiendo mezcla hacia Deck ${incomingId.name}",
                aiDetail = "Sincronizando fase, analizando stems y preparando efectos"
            )
        }

        // Resolve target incoming track strictly from the eligible pool (never mixing user songs into demos!)
        val pool = onGetEligiblePool()
        val plannedInfo = existingPlan?.incomingTrackId?.let { id -> pool.firstOrNull { it.id == id } }
        val needsLoad = incoming.loadedTrack == null ||
            (state.enabled && !incoming.isPlaying) ||
            (incoming.loadedTrack?.info?.id == outTrack?.id) ||
            (pool.none { it.id == incoming.loadedTrack?.info?.id })

        if (needsLoad) {
            val chosenInfo = plannedInfo ?: pickNextEligibleTrack(outTrack)
            val pcm = chosenInfo?.let { onResolveTrack(it) }
            if (pcm == null) {
                updateState {
                    it.copy(
                        phase = AutoDjPhase.IDLE,
                        aiHeadline = "Agrega más pistas a tu biblioteca",
                        aiDetail = "Importa al menos 2 canciones locales para mezclar de forma continua."
                    )
                }
                return
            }
            onConsumeFromQueue(pcm.info.id)
            incoming.loadTrack(pcm, autoSeekMs = existingPlan?.incomingEntryMs ?: pcm.info.mixInMs)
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
                    phase = if (it.enabled) AutoDjPhase.LISTENING else AutoDjPhase.IDLE,
                    aiHeadline = inTrack.title,
                    aiDetail = "Deck ${incomingId.name} • ${"%.1f".format(inTrack.bpm)} BPM • ${inTrack.camelotKey}"
                )
            }
            pushLog("Inicio en Deck ${incomingId.name}: ${inTrack.title}")
            return
        }

        // Compose fresh plan if user triggered manually without one
        val plan = existingPlan?.takeIf { it.incomingTrackId == inTrack.id }
            ?: composeUniquePlan(outgoingId, outTrack)?.copy(incomingTrackId = inTrack.id, incomingTrackTitle = inTrack.title)
            ?: ComposedMixPlan(outgoingDeck = outgoingId, incomingDeck = incomingId, incomingTrackId = inTrack.id, incomingTrackTitle = inTrack.title)

        // Track FX variety history
        if (plan.prepFx != BeatFxType.NONE) {
            recentPrepFx.addLast(plan.prepFx)
            while (recentPrepFx.size > 3) recentPrepFx.removeFirst()
        }
        if (plan.exitFx != BeatFxType.NONE) {
            recentExitFx.addLast(plan.exitFx)
            while (recentExitFx.size > 3) recentExitFx.removeFirst()
        }

        val outBpm = outgoing.getEffectiveBpm()
        val canSync = engine.syncDeckTo(incomingId, outgoingId, snapPhase = false)

        // Optional Auxiliary Deck C setup (only when AI decided Aux C adds real musical value)
        var activeAuxRole = AuxDeckRole.STANDBY
        if (plan.auxRole != AuxDeckRole.STANDBY && canSync) {
            val auxInfo = pool.firstOrNull { it.id != outTrack.id && it.id != inTrack.id && abs(it.bpm - outBpm) <= 10.5f }
            val auxPcm = auxInfo?.let { onResolveTrack(it) }
            if (auxPcm != null) {
                activeAuxRole = plan.auxRole
                mixesSinceAuxUsed = 0
                setupAuxDeckC(auxPcm, activeAuxRole, outgoingId)
            }
        } else {
            mixesSinceAuxUsed++
        }

        updateState {
            it.copy(
                phase = AutoDjPhase.MIXING,
                auxRole = activeAuxRole,
                aiHeadline = "${plan.handoffMode} → ${inTrack.title}",
                aiDetail = plan.rationale
            )
        }
        pushLog("Mezclando: ${plan.handoffMode} → '${inTrack.title}'")

        waitForNextBeat(outgoing, maxWaitMs = 520L)

        val msPerBeat = 60000.0 / outBpm.coerceIn(72f, 185f)
        val xfStart = if (outgoingId == DeckId.A) -1.0f else 1.0f
        val xfEnd = if (incomingId == DeckId.A) -1.0f else 1.0f

        if (plan.useDryImpactCut) {
            runDynamicImpactTransition(outgoing, incoming, outgoingId, incomingId, plan, xfStart, xfEnd, msPerBeat, canSync)
        } else {
            runDynamicMusicalWeave(outgoing, incoming, outgoingId, incomingId, plan, activeAuxRole, xfStart, xfEnd, msPerBeat, canSync)
        }

        // Clean finish & restore
        outgoing.isPlaying = false
        outgoing.resetMixerNeutral()
        outgoing.syncEnabled = false
        releaseAuxDeck()

        engine.crossfader = xfEnd
        incoming.resetMixerNeutral()

        // Gently relax tempo back toward incoming track's natural BPM
        if (abs(incoming.playbackRate - 1.0f) > 0.005f) {
            val startRate = incoming.playbackRate
            for (k in 1..32) {
                incoming.playbackRate = startRate + (1.0f - startRate) * (k / 32f)
                delay(85)
            }
            incoming.playbackRate = 1.0f
            incoming.syncEnabled = false
        }

        updateState {
            it.copy(
                masterDeck = incomingId,
                auxRole = AuxDeckRole.STANDBY,
                phase = if (it.enabled) AutoDjPhase.LISTENING else AutoDjPhase.IDLE,
                transitionProgress = 0f,
                aiHeadline = inTrack.title,
                aiDetail = "Deck ${incomingId.name} en Master • ${"%.1f".format(inTrack.bpm)} BPM • ${inTrack.camelotKey}"
            )
        }
        pushLog("En cabina (Deck ${incomingId.name}): ${inTrack.title}")
    }

    private fun setupAuxDeckC(auxTrack: PcmAudioTrack, role: AuxDeckRole, masterId: DeckId) {
        val c = engine.deckC
        c.resetMixerNeutral()
        when (role) {
            AuxDeckRole.PERCUSSIVE_BRIDGE -> {
                c.loadTrack(auxTrack, autoSeekMs = auxTrack.info.grooveLoopMs)
                c.engageQuantizedLoopAt(auxTrack.info.grooveLoopMs, beats = 16)
                c.stemVocal = 0.0f
                c.stemMelody = 0.45f
                c.stemBeat = 1.0f
                c.eqLow = 0.16f
            }
            AuxDeckRole.VOCAL_TEASE -> {
                // Isolate center vocal hook + Ping-Pong Delay + Air Space for subtle live acapella tease!
                c.loadTrack(auxTrack, autoSeekMs = auxTrack.info.dropMs)
                c.engageQuantizedLoopAt(auxTrack.info.dropMs, beats = 8)
                c.stemVocal = 1.0f
                c.stemBeat = 0.0f
                c.stemMelody = 0.18f
                c.eqLow = 0.05f
                c.activeFx = BeatFxType.PING_PONG
                c.fxWet = 0.55f
            }
            AuxDeckRole.TENSION_LOOP -> {
                c.loadTrack(auxTrack, autoSeekMs = auxTrack.info.grooveLoopMs)
                c.engageQuantizedLoopAt(auxTrack.info.grooveLoopMs, beats = 4)
                c.stemVocal = 0.0f
                c.eqLow = 0.10f
                c.filterValue = 0.35f
                c.activeFx = BeatFxType.TRANCE_GATE
                c.fxWet = 0.60f
            }
            AuxDeckRole.STANDBY -> return
        }
        engine.syncDeckTo(DeckId.C, masterId, snapPhase = true)
        engine.deckCMixLevel = 0.0f
        c.isPlaying = true
        pushLog("Aux Deck C (${role.label}): ${auxTrack.info.title}")
    }

    private suspend fun runDynamicImpactTransition(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        plan: ComposedMixPlan,
        xfStart: Float,
        xfEnd: Float,
        msPerBeat: Double,
        canSync: Boolean
    ) {
        val inTrack = incoming.loadedTrack!!.info
        incoming.seekMs(plan.incomingEntryMs)
        incoming.resetMixerNeutral()
        if (!canSync) incoming.playbackRate = 1.0f

        val totalMs = (plan.durationBeats * msPerBeat).toLong().coerceIn(3600L, 6500L)
        val steps = (totalMs / 25L).toInt().coerceAtLeast(80)
        val stepDelay = (totalMs / steps).coerceAtLeast(20L)

        var cutFired = false
        var droppedIn = false

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            when {
                // Stage 1: Tension build with composed Prep FX
                t < 0.44f -> {
                    val p = t / 0.44f
                    if (plan.prepFx != BeatFxType.NONE) {
                        outgoing.activeFx = plan.prepFx
                        outgoing.fxWet = 0.25f + p * 0.65f
                    }
                    outgoing.filterValue = p * 0.40f
                }
                // Stage 2: Impact Cut (Echo Freeze / Vinyl Backspin / Tape Brake)
                t < 0.65f -> {
                    if (!cutFired) {
                        cutFired = true
                        outgoing.filterValue = 0.18f
                        when {
                            plan.useBackspinExit -> outgoing.triggerBackspin(540)
                            plan.exitFx == BeatFxType.VINYL_BRAKE -> outgoing.triggerVinylBrake(true)
                            else -> {
                                outgoing.activeFx = BeatFxType.ECHO_SLAM
                                outgoing.fxWet = 0.90f
                            }
                        }
                    }
                }
                // Stage 3: Beat-1 Drop Slam
                else -> {
                    if (!droppedIn) {
                        droppedIn = true
                        incoming.isPlaying = true
                        if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)
                        engine.crossfader = xfEnd
                        outgoing.channelVolume = 0.30f
                    }
                    val p = (t - 0.65f) / 0.35f
                    outgoing.channelVolume = (0.30f * (1f - p)).coerceAtLeast(0f)
                }
            }
            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    private suspend fun runDynamicMusicalWeave(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        plan: ComposedMixPlan,
        auxRole: AuxDeckRole,
        xfStart: Float,
        xfEnd: Float,
        msPerBeat: Double,
        canSync: Boolean
    ) {
        val inTrack = incoming.loadedTrack!!.info
        val outBpm = outgoing.getEffectiveBpm()

        incoming.seekMs(plan.incomingEntryMs)
        incoming.resetMixerNeutral()
        incoming.eqLow = 0.08f
        incoming.eqMid = 0.38f
        incoming.eqHigh = 0.44f
        if (plan.useStemVocalDuck) {
            incoming.stemVocal = 0.0f
            incoming.stemMelody = 0.72f
        }
        val useIncomingLpf = plan.useTempoGlide || plan.prepFx == BeatFxType.SHIMMER_VERB || plan.prepFx == BeatFxType.NONE
        if (useIncomingLpf) incoming.filterValue = -0.58f

        incoming.isPlaying = true
        if (canSync) engine.syncDeckTo(incomingId, outgoingId, snapPhase = true)

        val totalMs = (plan.durationBeats * msPerBeat).toLong().coerceIn(7500L, 20000L)
        val steps = (totalMs / 30L).toInt().coerceAtLeast(100)
        val stepDelay = (totalMs / steps).coerceAtLeast(22L)
        var handoffDone = false

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val smooth = (0.5 - 0.5 * cos(t * PI)).toFloat()

            // Optional Aux Deck C arc (peaks gently in middle of transition, releases cleanly before end!)
            if (auxRole != AuxDeckRole.STANDBY) {
                val auxBell = sinBell(t)
                val maxAux = when (auxRole) {
                    AuxDeckRole.VOCAL_TEASE -> 0.58f
                    AuxDeckRole.TENSION_LOOP -> 0.52f
                    else -> 0.76f
                }
                engine.deckCMixLevel = auxBell * maxAux
                if (auxRole == AuxDeckRole.PERCUSSIVE_BRIDGE) {
                    engine.deckC.eqLow = 0.16f + auxBell * 0.28f
                }
            }

            // Optional Tempo Glide when bridging two different tempos smoothly
            if (plan.useTempoGlide) {
                val targetBpm = outBpm + (inTrack.bpm - outBpm) * smooth
                engine.setSyncedTempoBpm(targetBpm, incomingId)
            }

            // Optional subtle tease stabs during first 20%
            if (plan.useTeaseStabs && t < 0.22f) {
                val stabWindow = ((t / 0.22f) * 4f) % 1f
                incoming.channelVolume = if (stabWindow > 0.55f) 0.90f else 0.15f
            } else {
                incoming.channelVolume = 1.0f
            }

            when {
                // Phase 1 (0%..46%): Weave incoming groove + Prep FX
                t < 0.46f -> {
                    val p = t / 0.46f
                    val s = (0.5 - 0.5 * cos(p * PI)).toFloat()
                    engine.crossfader = xfStart + (0.0f - xfStart) * s
                    if (useIncomingLpf) incoming.filterValue = -0.58f * (1f - s)
                    incoming.eqMid = 0.38f + 0.12f * s
                    incoming.eqHigh = 0.44f + 0.06f * s
                    if (plan.useStemVocalDuck) {
                        outgoing.stemMelody = 1.0f - 0.28f * s
                    }
                    if (plan.prepFx != BeatFxType.NONE && p > 0.35f) {
                        outgoing.activeFx = plan.prepFx
                        outgoing.fxWet = ((p - 0.35f) / 0.65f) * 0.42f
                    }
                }
                // Phase 2 (46%..56%): Musical Phrase Handoff (Bass Swap + Vocal Stem Swap)
                t < 0.56f -> {
                    val p = (t - 0.46f) / 0.10f
                    if (!handoffDone) {
                        handoffDone = true
                        if (plan.prepFx != BeatFxType.NONE && plan.prepFx != plan.exitFx) {
                            outgoing.activeFx = BeatFxType.NONE
                        }
                    }
                    incoming.eqLow = 0.08f + 0.44f * p
                    outgoing.eqLow = 0.50f * (1f - p * 0.90f)
                    if (plan.useStemVocalDuck) {
                        outgoing.stemVocal = (1f - p).coerceIn(0f, 1f)
                        incoming.stemVocal = p.coerceIn(0f, 1f)
                        incoming.stemMelody = 0.72f + 0.28f * p
                    }
                    engine.crossfader = 0.0f
                }
                // Phase 3 (56%..100%): Clean Exit FX & Crossfader completion
                else -> {
                    val p = (t - 0.56f) / 0.44f
                    val s = (0.5 - 0.5 * cos(p * PI)).toFloat()
                    outgoing.filterValue = s * 0.55f
                    if (plan.exitFx != BeatFxType.NONE && p > 0.20f) {
                        outgoing.activeFx = plan.exitFx
                        outgoing.fxWet = 0.32f + p * 0.42f
                    }
                    engine.crossfader = 0.0f + (xfEnd - 0.0f) * s
                }
            }

            updateState { it.copy(transitionProgress = t) }
            delay(stepDelay)
        }
    }

    private fun sinBell(t: Float): Float {
        return kotlin.math.sin(t.coerceIn(0f, 1f) * PI).toFloat()
    }

    private fun updateRecommendations(masterId: DeckId, masterTrack: TrackInfo?) {
        if (masterTrack == null) return
        val pool = onGetEligiblePool()
        val otherId = if (masterId == DeckId.A) DeckId.B else DeckId.A
        val otherDeck = engine.deck(otherId)

        var bestCandidate: TrackInfo? = null
        var bestScore = -1
        var bestReason = ""
        for (cand in pool) {
            if (cand.id == masterTrack.id) continue
            val (score, reason) = TrackAnalyzer.computeMixCompatibility(masterTrack, cand)
            if (score > bestScore) {
                bestScore = score
                bestCandidate = cand
                bestReason = reason
            }
        }

        val sec = engine.deck(masterId).getCurrentSection()
        val tip = when {
            transitionJob?.isActive == true ->
                "Mezclando en vivo (${(state.transitionProgress * 100).toInt()}%) • ${state.currentPlan?.handoffMode ?: "IA"}"
            pool.size < 2 ->
                "Importa al menos 2 canciones locales desde Biblioteca para mezclar tu propia música."
            sec == SectionType.BREAKDOWN ->
                "Sección calma detectada — excelente ventana para cambiar tempo o filtrar entrada."
            otherDeck.loadedTrack == null ->
                "Siguiente sugerencia armónica: '${bestCandidate?.title ?: ""}' ($bestScore% match)."
            else ->
                "Deck ${otherId.name} cargado • Puedes usar Stems, FX o pulsar 'Mezclar IA' cuando gustes."
        }

        if (bestCandidate?.id != state.recommendedNextTrackId || tip != state.aiCoachTip) {
            updateState {
                it.copy(
                    masterDeck = masterId,
                    recommendedNextTrackId = bestCandidate?.id,
                    recommendedMatchScore = bestScore.coerceAtLeast(0),
                    recommendedReason = bestReason,
                    aiCoachTip = tip
                )
            }
        }
    }

    private fun pickNextEligibleTrack(current: TrackInfo?): TrackInfo? {
        val pool = onGetEligiblePool()
        val q = onGetActiveQueue().filter { it.id != current?.id && pool.any { p -> p.id == it.id } }
        if (q.isNotEmpty()) {
            return if (state.harmonicFlowEnabled && current != null) {
                q.take(4).maxByOrNull { TrackAnalyzer.computeMixCompatibility(current, it).first }
            } else q.first()
        }
        return pool.firstOrNull { it.id != current?.id } ?: pool.firstOrNull()
    }

    private suspend fun waitForNextBeat(deck: DjDeckChannel, maxWaitMs: Long) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < maxWaitMs) {
            val (phase, _) = deck.getBeatPhaseAndBar()
            if (phase < 0.15f) break
            delay(14)
        }
    }

    private fun formatTime(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(s / 60, s % 60)
    }
}
