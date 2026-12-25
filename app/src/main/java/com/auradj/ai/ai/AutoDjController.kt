package com.auradj.ai.ai

import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.DjDeckChannel
import com.auradj.ai.audio.SyncMode
import com.auradj.ai.audio.SyncPolicy
import com.auradj.ai.audio.TrackAnalyzer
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
import com.auradj.ai.model.TransitionStrategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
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
 * AURA Autonomous DJ Controller (v3.1.0):
 * - Delegates selection, scoring, composition, and validation strictly to [MixPlanner]
 * - Proactively requests background pre-analysis & PCM preloading ahead of [ComposedMixPlan.triggerAtMs]
 * - Re-validates plans against track IDs, analysis revisions, effective BPM, and playhead position
 * - Guarantees ZERO incompatible rhythmic blends (enforcing [com.auradj.ai.audio.SyncPolicy])
 * - Back-times Impact transitions (Backspin / Vinyl Brake / Echo Freeze) to exact drop-in instants
 * - Uses ONLY the planned [ComposedMixPlan.auxTrackId] for Deck C and degrades gracefully on failure
 * - Recovers cleanly from preload failures, corrupt tracks, and unexpected end-of-track
 */
class AutoDjController(
    private val engine: DjAudioEngine,
    private val scope: CoroutineScope,
    private val onGetActiveQueue: () -> List<TrackInfo>,
    private val onGetEligiblePool: () -> List<TrackInfo>,
    private val onGetTrackById: (String) -> TrackInfo? = { id ->
        onGetEligiblePool().firstOrNull { it.id == id }
    },
    private val onResolveTrack: suspend (TrackInfo) -> PcmAudioTrack?,
    private val onRequestPreload: (TrackInfo, Boolean) -> Unit = { _, _ -> },
    private val onIsPcmCached: (String) -> Boolean = { false },
    private val onRequestAnalysisPriority: (List<TrackInfo>, String?) -> Unit = { _, _ -> },
    private val onConsumeFromQueue: (String) -> Unit,
    private val onStateChanged: (AutoDjUiState) -> Unit,
    private val rng: Random = Random(System.currentTimeMillis()),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    @Volatile
    var state: AutoDjUiState = AutoDjUiState()
        private set

    @Volatile
    private var userRequestedNextId: String? = null

    private var monitorJob: Job? = null
    private var transitionJob: Job? = null
    private val recentStrategies = ArrayDeque<TransitionStrategy>()
    private val recentPrepFx = ArrayDeque<BeatFxType>()
    private val recentExitFx = ArrayDeque<BeatFxType>()
    private var mixesSinceAuxUsed = 2
    private var lastObservedTrackEndA = 0
    private var lastObservedTrackEndB = 0
    private var lastPreloadRequestedKey: String? = null

    private fun updateState(transform: (AutoDjUiState) -> AutoDjUiState) {
        state = transform(state)
        onStateChanged(state)
    }

    private fun pushLog(entry: String) {
        updateState { s -> s.copy(aiLog = (listOf(entry) + s.aiLog).take(10)) }
    }

    fun startMonitor() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch(dispatcher) {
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

    fun setUserRequestedNextTrack(trackId: String?) {
        userRequestedNextId = trackId
        invalidatePlan("Usuario seleccionó siguiente pista")
    }

    fun invalidatePlan(reason: String? = null) {
        lastPreloadRequestedKey = null
        updateState { it.copy(currentPlan = null) }
        if (reason != null && state.enabled && transitionJob?.isActive != true) {
            pushLog("Reevaluando plan: $reason")
        }
    }

    /** Called by ViewModel after manual seek or hot cue jump on a deck. */
    fun onManualSeekOrCue(deckId: DeckId) {
        val currentPlan = state.currentPlan ?: return
        if (currentPlan.outgoingDeck == deckId && transitionJob?.isActive != true) {
            invalidatePlan("Seek/Cue manual en Deck ${deckId.name}")
        }
    }

    /** Called by ViewModel whenever a track finishes musical analysis with a new revision. */
    fun onTrackAnalysisUpdated(updated: TrackInfo) {
        val currentPlan = state.currentPlan
        if (transitionJob?.isActive == true) {
            // Never corrupt an actively running transition; next plan will pick up new revisions
            return
        }
        if (currentPlan != null && (
                currentPlan.outgoingTrackId == updated.id ||
                currentPlan.incomingTrackId == updated.id ||
                currentPlan.auxTrackId == updated.id
            )
        ) {
            invalidatePlan("Análisis listo: ${updated.title}")
        } else if (currentPlan == null && state.enabled) {
            // Allow next tickMonitor to compose immediately now that a READY candidate exists
            lastPreloadRequestedKey = null
        }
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
                    aiDetail = "Cabina en tus manos. Puedes invocar una mezcla por IA en cualquier momento."
                )
            }
            pushLog("Auto-DJ en pausa • Control manual")
        } else {
            invalidatePlan()
            updateState {
                it.copy(
                    enabled = true,
                    phase = AutoDjPhase.LISTENING,
                    aiHeadline = "AURA AI al mando",
                    aiDetail = "Evaluando análisis musical y preparando la siguiente mezcla."
                )
            }
            pushLog("AURA AI activo (${state.energyBias.label})")
        }
    }

    fun setEnergyBias(bias: DjEnergyBias) {
        updateState { it.copy(energyBias = bias, currentPlan = null) }
        pushLog("Dinámica ajustada a ${bias.label}")
    }

    fun setHarmonicFlowEnabled(enabled: Boolean) {
        updateState { it.copy(harmonicFlowEnabled = enabled, currentPlan = null) }
    }

    fun setMasterDeck(deckId: DeckId) {
        if (deckId == DeckId.C) return
        updateState { it.copy(masterDeck = deckId, currentPlan = null) }
    }

    private fun releaseAuxDeck() {
        engine.deckC.isPlaying = false
        engine.deckC.loopActive = false
        engine.deckC.resetMixerNeutral(clearFxTails = false)
        engine.deckCMixLevel = 0f
    }

    private fun resolveActiveMasterDeckId(): DeckId = when {
        engine.deckA.isPlaying && !engine.deckB.isPlaying -> DeckId.A
        engine.deckB.isPlaying && !engine.deckA.isPlaying -> DeckId.B
        engine.crossfader <= 0f -> DeckId.A
        else -> DeckId.B
    }

    private fun currentPreferences(): AutoDjUserPreferences =
        AutoDjUserPreferences(
            energyBias = state.energyBias,
            harmonicFlowEnabled = state.harmonicFlowEnabled
        )

    private fun currentHistory(): PlannerHistory =
        PlannerHistory(
            recentStrategies = recentStrategies.toList(),
            recentPrepFx = recentPrepFx.toList(),
            recentExitFx = recentExitFx.toList(),
            mixesSinceAuxUsed = mixesSinceAuxUsed
        )

    /** Exposed internal for deterministic unit tests (Phase 1.11). */
    internal suspend fun tickMonitor() {
        val masterId = resolveActiveMasterDeckId()
        val master = engine.deck(masterId)
        val masterTrack = master.loadedTrack?.info

        updateRecommendations(masterId, masterTrack)

        if (!state.enabled || transitionJob?.isActive == true) return

        // Handle unexpected natural end-of-track recovery (Phase 1.9)
        val endedA = engine.deckA.trackEndedCount.get()
        val endedB = engine.deckB.trackEndedCount.get()
        val naturalEndTriggered = (endedA != lastObservedTrackEndA && masterId == DeckId.A) ||
            (endedB != lastObservedTrackEndB && masterId == DeckId.B)
        lastObservedTrackEndA = endedA
        lastObservedTrackEndB = endedB

        if (naturalEndTriggered && !master.isPlaying) {
            pushLog("Fin de pista detectado • recuperando flujo continuo")
            triggerImprovisedTransition(fromDeck = masterId, existingPlan = null)
            return
        }

        if (!master.isPlaying || masterTrack == null) {
            if (state.phase != AutoDjPhase.IDLE) {
                updateState { it.copy(phase = AutoDjPhase.IDLE, countdownBeats = 0) }
            }
            return
        }

        val pool = onGetEligiblePool()
        val queue = onGetActiveQueue()
        val incomingId = if (masterId == DeckId.A) DeckId.B else DeckId.A
        val playbackContext = PlaybackContext(
            outgoingDeck = masterId,
            incomingDeck = incomingId,
            outgoingPositionMs = master.getPositionMs(),
            outgoingDurationMs = master.loadedTrack?.durationMs ?: masterTrack.durationMs,
            outgoingEffectiveBpm = master.getEffectiveBpmOrNull(),
            isUserRequestedIncoming = userRequestedNextId != null
        )
        val prefs = currentPreferences()

        // Validate existing plan against ALL invalidation triggers (Phase 1.4)
        var activePlan = state.currentPlan
        if (activePlan != null) {
            val latestOut = onGetTrackById(activePlan.outgoingTrackId) ?: masterTrack
            val latestIn = onGetTrackById(activePlan.incomingTrackId)
            val latestAux = activePlan.auxTrackId?.let { onGetTrackById(it) }
            val validation = MixPlanner.validatePlan(
                plan = activePlan,
                outgoingTrack = latestOut,
                incomingTrack = latestIn,
                playbackContext = playbackContext,
                userPreferences = prefs,
                auxTrack = latestAux
            )
            when (validation) {
                is PlanValidationResult.Valid -> Unit
                is PlanValidationResult.ValidWithoutAux -> {
                    activePlan = activePlan.copy(
                        auxRole = AuxDeckRole.STANDBY,
                        auxTrackId = null,
                        auxTrackTitle = "",
                        auxAnalysisRevision = 0L
                    )
                    updateState { it.copy(currentPlan = activePlan) }
                }
                is PlanValidationResult.Invalid -> {
                    activePlan = null
                    lastPreloadRequestedKey = null
                    updateState { it.copy(currentPlan = null) }
                }
            }
        }

        // Compose fresh plan only when needed (never continuously on playhead advance!)
        if (activePlan == null) {
            val selectedNext = MixPlanner.selectNextTrack(
                outgoing = masterTrack,
                queue = queue,
                pool = pool,
                harmonicFlowEnabled = prefs.harmonicFlowEnabled,
                userRequestedTrackId = userRequestedNextId
            )
            if (selectedNext == null) {
                // Prioritize background analysis of top candidates; never fabricate fake BPMs!
                val pendingCandidates = (queue + pool).filter { it.id != masterTrack.id && !it.isAnalysisReady }.take(4)
                if (pendingCandidates.isNotEmpty()) {
                    onRequestAnalysisPriority(pendingCandidates, userRequestedNextId)
                    updateState {
                        it.copy(
                            masterDeck = masterId,
                            phase = AutoDjPhase.LISTENING,
                            aiHeadline = "${masterTrack.title} • Esperando análisis",
                            aiDetail = "Analizando siguiente pista en segundo plano antes de planificar mezcla."
                        )
                    }
                    // Emergency exit if track is almost over while analysis is still running
                    if (playbackContext.remainingMs <= 6500L) {
                        val fallbackTrack = pendingCandidates.first()
                        val emergencyPlan = MixPlanner.buildMixPlan(
                            outgoingTrack = masterTrack,
                            incomingTrack = fallbackTrack,
                            playbackContext = playbackContext,
                            userPreferences = prefs,
                            rng = rng
                        )
                        triggerImprovisedTransition(fromDeck = masterId, existingPlan = emergencyPlan)
                    }
                }
                return
            }

            val composed = MixPlanner.buildMixPlan(
                outgoingTrack = masterTrack,
                incomingTrack = selectedNext,
                playbackContext = playbackContext,
                userPreferences = prefs,
                auxCandidates = pool,
                history = currentHistory(),
                rng = rng
            )
            activePlan = composed
            updateState {
                it.copy(
                    masterDeck = masterId,
                    currentPlan = composed,
                    phase = AutoDjPhase.LISTENING
                )
            }
            pushLog("Plan: ${composed.summaryLine} → '${composed.incomingTrackTitle}'")
        }

        val plan = activePlan ?: return
        val posMs = master.getPositionMs()
        val msUntilMix = plan.triggerAtMs - posMs

        // Proactive silent preload well ahead of triggerAtMs (Phase 1.2: NEVER wait until triggerAtMs!)
        if (msUntilMix <= 22_000L) {
            val preloadKey = "${plan.planGeneration}_${plan.incomingTrackId}_${plan.auxTrackId}"
            if (lastPreloadRequestedKey != preloadKey) {
                lastPreloadRequestedKey = preloadKey
                onGetTrackById(plan.incomingTrackId)?.let { onRequestPreload(it, false) }
                plan.auxTrackId?.let { auxId -> onGetTrackById(auxId)?.let { onRequestPreload(it, true) } }
            }
        }

        val refBpm = (master.getEffectiveBpmOrNull() ?: 120f).coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)
        val msPerBeat = 60000.0 / refBpm
        val beatsUntilMix = (msUntilMix / msPerBeat).toInt().coerceAtLeast(0)

        if (msUntilMix <= 0L) {
            // Check PCM readiness before launching transition (Phase 1.2 recovery!)
            val incomingReadyInCache = onIsPcmCached(plan.incomingTrackId) ||
                engine.deck(plan.incomingDeck).loadedTrack?.info?.id == plan.incomingTrackId
            val remainingMs = playbackContext.remainingMs

            if (!incomingReadyInCache && remainingMs > 12_000L) {
                // Still plenty of audio left: keep current song playing & delay trigger by 2.5s while preload finishes
                val delayedTrigger = (posMs + 2500L).coerceAtMost((playbackContext.outgoingDurationMs - 7000L).coerceAtLeast(posMs + 500L))
                val updatedPlan = plan.copy(
                    triggerAtMs = delayedTrigger,
                    targetDropInMs = if (plan.useDryImpactCut) delayedTrigger + (plan.targetDropInMs - plan.triggerAtMs).coerceAtLeast(1500L) else delayedTrigger
                )
                onGetTrackById(plan.incomingTrackId)?.let { onRequestPreload(it, false) }
                updateState {
                    it.copy(
                        currentPlan = updatedPlan,
                        phase = AutoDjPhase.PREPARING,
                        aiHeadline = "Precargando ${plan.incomingTrackTitle}...",
                        aiDetail = "Reprogramando entrada para evitar silencios."
                    )
                }
                return
            }

            if (!incomingReadyInCache && userRequestedNextId != plan.incomingTrackId) {
                // Not user-pinned & preload not ready in time: try an already-cached READY alternative
                val readyAlternative = (queue + pool).firstOrNull { cand ->
                    cand.id != masterTrack.id && cand.id != plan.incomingTrackId &&
                        cand.isAnalysisReady && onIsPcmCached(cand.id)
                }
                if (readyAlternative != null) {
                    val altPlan = MixPlanner.buildMixPlan(
                        outgoingTrack = masterTrack,
                        incomingTrack = readyAlternative,
                        playbackContext = playbackContext,
                        userPreferences = prefs,
                        auxCandidates = pool,
                        history = currentHistory(),
                        rng = rng
                    )
                    pushLog("Alternativa lista en caché → '${readyAlternative.title}'")
                    triggerImprovisedTransition(fromDeck = masterId, existingPlan = altPlan)
                    return
                }
            }

            triggerImprovisedTransition(fromDeck = masterId, existingPlan = plan)
        } else {
            val secLabel = master.getCurrentSection()?.label ?: "AUDIO"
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

    fun triggerImprovisedTransition(fromDeck: DeckId? = null, existingPlan: ComposedMixPlan? = null) {
        if (transitionJob?.isActive == true) return

        val outgoingId = fromDeck ?: resolveActiveMasterDeckId()
        val incomingId = if (outgoingId == DeckId.A) DeckId.B else DeckId.A

        transitionJob = scope.launch(dispatcher) {
            try {
                executeComposedTransition(outgoingId, incomingId, existingPlan)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pushLog("Recuperación de transición: ${e.message ?: "error inesperado"}")
            } finally {
                releaseAuxDeck()
                lastPreloadRequestedKey = null
                updateState {
                    it.copy(
                        currentPlan = null,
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
        val pool = onGetEligiblePool()
        val queue = onGetActiveQueue()

        updateState {
            it.copy(
                phase = AutoDjPhase.PREPARING,
                transitionProgress = 0f,
                aiHeadline = "Preparando transición hacia Deck ${incomingId.name}",
                aiDetail = "Validando análisis, sincronización y buffer de audio"
            )
        }

        // 1. Resolve incoming track strictly from eligible pool (respecting planned/user-requested track)
        val plannedInfo = existingPlan?.incomingTrackId?.let { id ->
            onGetTrackById(id) ?: pool.firstOrNull { it.id == id }
        }
        val alreadyLoadedValid = incoming.loadedTrack != null &&
            incoming.loadedTrack?.info?.id != outTrack?.id &&
            pool.any { it.id == incoming.loadedTrack?.info?.id } &&
            (plannedInfo == null || incoming.loadedTrack?.info?.id == plannedInfo.id)

        var resolvedPcm: PcmAudioTrack? = if (alreadyLoadedValid && !state.enabled) {
            incoming.loadedTrack
        } else {
            val chosen = plannedInfo ?: if (outTrack != null) {
                MixPlanner.selectNextTrack(
                    outgoing = outTrack,
                    queue = queue,
                    pool = pool,
                    harmonicFlowEnabled = state.harmonicFlowEnabled,
                    userRequestedTrackId = userRequestedNextId
                ) ?: (queue + pool).firstOrNull { it.id != outTrack.id }
            } else {
                (queue + pool).firstOrNull()
            }

            if (chosen == null) {
                updateState {
                    it.copy(
                        phase = AutoDjPhase.IDLE,
                        aiHeadline = "Agrega más pistas a tu biblioteca",
                        aiDetail = "Importa al menos 2 canciones locales para mezclar de forma continua."
                    )
                }
                return
            }

            resolveWithFallback(chosen, outTrack?.id, queue, pool)
        }

        if (resolvedPcm == null) {
            // Preload failed completely -> controlled emergency fade-out if outgoing is running
            if (outgoing.isPlaying) {
                pushLog("Fallo de precarga • ejecutando salida controlada")
                runEmergencyFadeOut(outgoing, incoming = null, xfEnd = if (incomingId == DeckId.A) -1f else 1f)
            }
            updateState {
                it.copy(
                    phase = AutoDjPhase.IDLE,
                    aiHeadline = "No se pudo cargar la siguiente pista",
                    aiDetail = "Verifica que el archivo de audio sea accesible."
                )
            }
            return
        }

        val inTrack = resolvedPcm.info
        if (userRequestedNextId == inTrack.id) {
            userRequestedNextId = null
        }

        // 2. If outgoing is not playing, launch incoming cleanly
        if (!outgoing.isPlaying || outTrack == null) {
            onConsumeFromQueue(inTrack.id)
            incoming.loadTrack(resolvedPcm, autoSeekMs = inTrack.mixInMsOrZero, resetMixer = true)
            incoming.playbackRate = 1.0f
            engine.crossfader = if (incomingId == DeckId.A) -1.0f else 1.0f
            incoming.isPlaying = true
            updateState {
                it.copy(
                    masterDeck = incomingId,
                    phase = if (it.enabled) AutoDjPhase.LISTENING else AutoDjPhase.IDLE,
                    aiHeadline = inTrack.title,
                    aiDetail = "Deck ${incomingId.name} • ${inTrack.displayBpm} BPM • ${inTrack.displayKey}"
                )
            }
            pushLog("Inicio en Deck ${incomingId.name}: ${inTrack.title}")
            return
        }

        // 3. Re-validate existingPlan against the ACTUAL resolved outTrack & inTrack;
        //    NEVER reuse a plan by merely overwriting incomingTrackId/Title!
        val latestOutTrack = onGetTrackById(outTrack.id)?.takeIf { it.analysisRevision >= outTrack.analysisRevision } ?: outTrack
        val playbackContext = PlaybackContext(
            outgoingDeck = outgoingId,
            incomingDeck = incomingId,
            outgoingPositionMs = outgoing.getPositionMs(),
            outgoingDurationMs = outgoing.loadedTrack?.durationMs ?: latestOutTrack.durationMs,
            outgoingEffectiveBpm = outgoing.getEffectiveBpmOrNull(),
            isUserRequestedIncoming = plannedInfo?.id == inTrack.id
        )
        val prefs = currentPreferences()

        var plan: ComposedMixPlan = if (existingPlan != null) {
            val auxInfo = existingPlan.auxTrackId?.let { onGetTrackById(it) }
            when (MixPlanner.validatePlan(existingPlan, latestOutTrack, inTrack, playbackContext, prefs, auxInfo)) {
                is PlanValidationResult.Valid -> existingPlan
                is PlanValidationResult.ValidWithoutAux -> existingPlan.copy(
                    auxRole = AuxDeckRole.STANDBY,
                    auxTrackId = null,
                    auxTrackTitle = "",
                    auxAnalysisRevision = 0L
                )
                is PlanValidationResult.Invalid -> MixPlanner.buildMixPlan(
                    outgoingTrack = latestOutTrack,
                    incomingTrack = inTrack,
                    playbackContext = playbackContext,
                    userPreferences = prefs,
                    auxCandidates = pool,
                    history = currentHistory(),
                    rng = rng
                )
            }
        } else {
            MixPlanner.buildMixPlan(
                outgoingTrack = latestOutTrack,
                incomingTrack = inTrack,
                playbackContext = playbackContext,
                userPreferences = prefs,
                auxCandidates = pool,
                history = currentHistory(),
                rng = rng
            )
        }

        // Load incoming track at its exact planned entry point
        onConsumeFromQueue(inTrack.id)
        if (incoming.loadedTrack?.info?.id != inTrack.id) {
            incoming.loadTrack(resolvedPcm, autoSeekMs = plan.incomingEntryMs, resetMixer = true)
        } else {
            incoming.seekMs(plan.incomingEntryMs)
            incoming.resetMixerNeutral(clearFxTails = false)
        }

        // 4. Hard sync verification on the real engine (Phase 1.5!)
        val syncResult = engine.syncDeckToDetailed(incomingId, outgoingId, snapPhase = false, mode = SyncMode.AUTO_DJ)
        if (plan.strategy.requiresBeatSync && !syncResult.canSync) {
            // HARD INVARIANT: Never execute a beatmatched weave when syncDeckTo fails!
            pushLog("Sync rechazado (${syncResult.reason}) • cambiando a Echo Out seguro")
            plan = plan.copy(
                strategy = TransitionStrategy.ECHO_OUT_SWITCH,
                handoffMode = TransitionStrategy.ECHO_OUT_SWITCH.label,
                syncDecision = syncResult,
                useStemVocalDuck = false,
                useDryImpactCut = false,
                useBackspinExit = false,
                auxRole = AuxDeckRole.STANDBY,
                auxTrackId = null,
                exitFx = BeatFxType.ECHO,
                plannedDurationMs = plan.plannedDurationMs.coerceIn(3200L, 5500L)
            )
        }

        // 5. Setup Auxiliary Deck C STRICTLY from plan.auxTrackId (Phase 1.8 — NEVER pool.firstOrNull!)
        var activeAuxRole = AuxDeckRole.STANDBY
        val plannedAuxId = plan.auxTrackId
        if (plan.auxRole != AuxDeckRole.STANDBY && plannedAuxId != null && syncResult.canSync && plan.strategy.requiresBeatSync) {
            val auxInfo = onGetTrackById(plannedAuxId)
            val auxValid = auxInfo != null &&
                auxInfo.isAnalysisReady &&
                auxInfo.id != latestOutTrack.id &&
                auxInfo.id != inTrack.id &&
                auxInfo.isDemo == latestOutTrack.isDemo &&
                pool.any { it.id == auxInfo.id }

            if (auxValid) {
                val auxPcm = try {
                    onResolveTrack(auxInfo!!)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                if (auxPcm != null && setupAuxDeckC(auxPcm, plan.auxRole, outgoingId)) {
                    activeAuxRole = plan.auxRole
                    mixesSinceAuxUsed = 0
                } else {
                    pushLog("Aux Deck C omitido • continuando transición principal")
                    releaseAuxDeck()
                }
            }
        } else {
            mixesSinceAuxUsed++
        }

        // Record history for anti-repetition
        recordHistory(plan)

        updateState {
            it.copy(
                currentPlan = plan,
                phase = AutoDjPhase.MIXING,
                auxRole = activeAuxRole,
                aiHeadline = "${plan.handoffMode} → ${inTrack.title}",
                aiDetail = plan.rationale
            )
        }
        pushLog("Mezclando: ${plan.handoffMode} → '${inTrack.title}'")

        val outBpm = (outgoing.getEffectiveBpmOrNull() ?: 120f).coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)
        val msPerBeat = 60000.0 / outBpm
        val xfStart = if (outgoingId == DeckId.A) -1.0f else 1.0f
        val xfEnd = if (incomingId == DeckId.A) -1.0f else 1.0f

        // Wait for nearest beat pulse if outgoing has READY analysis & strategy benefits from pulse alignment
        if (latestOutTrack.isAnalysisReady && plan.strategy != TransitionStrategy.EMERGENCY_FADE_OUT) {
            waitForNextBeat(outgoing, maxWaitMs = (msPerBeat * 0.95).toLong().coerceIn(240L, 520L))
        }

        // 6. Execute strategy-specific transition
        when (plan.strategy) {
            TransitionStrategy.BEATMATCHED_WEAVE,
            TransitionStrategy.SHORT_PHRASE_BLEND -> {
                runBeatmatchedWeave(outgoing, incoming, outgoingId, incomingId, plan, activeAuxRole, xfStart, xfEnd, msPerBeat)
            }
            TransitionStrategy.IMPACT_DROP_SLAM -> {
                runBackTimedImpactTransition(outgoing, incoming, outgoingId, incomingId, plan, xfStart, xfEnd, msPerBeat, syncResult.canSync)
            }
            TransitionStrategy.ECHO_OUT_SWITCH -> {
                runEchoOutSwitch(outgoing, incoming, plan, xfStart, xfEnd)
            }
            TransitionStrategy.FILTER_LOW_DENSITY_CUT -> {
                runFilterLowDensityCut(outgoing, incoming, plan, xfStart, xfEnd)
            }
            TransitionStrategy.EMERGENCY_FADE_OUT -> {
                runEmergencyFadeOut(outgoing, incoming, xfEnd)
            }
        }

        // 7. Clean handoff: stop outgoing dry deck WITHOUT clearing post-crossfader Echo/Reverb tails!
        outgoing.isPlaying = false
        outgoing.syncEnabled = false
        outgoing.activeFx = BeatFxType.NONE
        outgoing.resetMixerNeutral(clearFxTails = false)
        releaseAuxDeck()

        engine.crossfader = xfEnd
        incoming.resetMixerNeutral(clearFxTails = false)

        // Gently relax tempo back to 1.0 only if within conservative limit
        if (abs(incoming.playbackRate - 1.0f) > 0.004f) {
            val startRate = incoming.playbackRate
            for (k in 1..24) {
                incoming.playbackRate = startRate + (1.0f - startRate) * (k / 24f)
                delay(75)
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
                aiDetail = "Deck ${incomingId.name} en Master • ${inTrack.displayBpm} BPM • ${inTrack.displayKey}"
            )
        }
        pushLog("En cabina (Deck ${incomingId.name}): ${inTrack.title}")
    }

    private suspend fun resolveWithFallback(
        primary: TrackInfo,
        outgoingTrackId: String?,
        queue: List<TrackInfo>,
        pool: List<TrackInfo>
    ): PcmAudioTrack? {
        try {
            onResolveTrack(primary)?.let { return it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            pushLog("Error al cargar '${primary.title}': ${e.message ?: "archivo dañado"}")
        }

        // If user explicitly requested this track and it failed, notify and try next valid track so music never stops
        val alternatives = (queue + pool).filter { it.id != primary.id && it.id != outgoingTrackId }.distinctBy { it.id }
        for (alt in alternatives.take(3)) {
            try {
                onResolveTrack(alt)?.let {
                    pushLog("Recuperación: usando '${alt.title}'")
                    return it
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun setupAuxDeckC(auxTrack: PcmAudioTrack, role: AuxDeckRole, masterId: DeckId): Boolean {
        val c = engine.deckC
        val analysis = auxTrack.info.analysis ?: return false
        when (role) {
            AuxDeckRole.PERCUSSIVE_BRIDGE -> {
                c.loadTrack(auxTrack, autoSeekMs = analysis.grooveLoopMs, resetMixer = true)
                c.engageQuantizedLoopAt(analysis.grooveLoopMs, beats = 16)
                c.stemVocal = 0.0f
                c.stemMelody = 0.45f
                c.stemBeat = 1.0f
                c.eqLow = 0.16f
            }
            AuxDeckRole.VOCAL_TEASE -> {
                c.loadTrack(auxTrack, autoSeekMs = analysis.dropMs, resetMixer = true)
                c.engageQuantizedLoopAt(analysis.dropMs, beats = 8)
                c.stemVocal = 1.0f
                c.stemBeat = 0.0f
                c.stemMelody = 0.18f
                c.eqLow = 0.05f
                c.activeFx = BeatFxType.PING_PONG
                c.fxWet = 0.55f
            }
            AuxDeckRole.TENSION_LOOP -> {
                c.loadTrack(auxTrack, autoSeekMs = analysis.grooveLoopMs, resetMixer = true)
                c.engageQuantizedLoopAt(analysis.grooveLoopMs, beats = 4)
                c.stemVocal = 0.0f
                c.eqLow = 0.10f
                c.filterValue = 0.35f
                c.activeFx = BeatFxType.TRANCE_GATE
                c.fxWet = 0.60f
            }
            AuxDeckRole.STANDBY -> return false
        }

        val syncOk = engine.syncDeckTo(DeckId.C, masterId, snapPhase = true, mode = SyncMode.AUTO_DJ)
        if (!syncOk) {
            releaseAuxDeck()
            return false
        }
        engine.deckCMixLevel = 0.0f
        c.isPlaying = true
        pushLog("Aux Deck C (${role.label}): ${auxTrack.info.title}")
        return true
    }

    /**
     * Phase 1.6 Back-timed Impact transition:
     * Computes exact target drop-in wall-clock instant first, then schedules Backspin / Vinyl Brake /
     * Echo Freeze backwards so the cut effect finishes precisely as incoming drops — ZERO dead silence,
     * ZERO syncing against a braking/backspinning deck, and post-crossfader FX tails preserved!
     */
    private suspend fun runBackTimedImpactTransition(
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
        incoming.seekMs(plan.incomingEntryMs)
        incoming.resetMixerNeutral(clearFxTails = false)
        if (canSync) {
            // Lock playbackRate BEFORE outgoing starts braking or backspinning!
            engine.syncDeckTo(incomingId, outgoingId, snapPhase = false, mode = SyncMode.AUTO_DJ)
        } else {
            incoming.playbackRate = 1.0f
            incoming.syncEnabled = false
        }

        val cutDurMs: Long = when {
            plan.useBackspinExit -> 540L
            plan.exitFx == BeatFxType.VINYL_BRAKE -> 680L
            else -> (msPerBeat * 1.5).toLong().coerceIn(600L, 1200L) // Echo Freeze
        }
        val prepDurMs: Long = (plan.plannedDurationMs - cutDurMs - 600L).coerceIn(1100L, 2600L)
        val tailWatchMs = 550L

        val startClockMs = System.currentTimeMillis()
        val cutStartClockMs = startClockMs + prepDurMs
        val targetDropClockMs = cutStartClockMs + cutDurMs
        val endClockMs = targetDropClockMs + tailWatchMs
        val totalSpanMs = (endClockMs - startClockMs).coerceAtLeast(1000L)

        var cutFired = false
        var droppedIn = false

        while (true) {
            val now = System.currentTimeMillis()
            val progress = ((now - startClockMs).toFloat() / totalSpanMs.toFloat()).coerceIn(0f, 1f)

            when {
                now < cutStartClockMs -> {
                    val p = ((now - startClockMs).toFloat() / prepDurMs.toFloat()).coerceIn(0f, 1f)
                    if (plan.prepFx != BeatFxType.NONE) {
                        outgoing.activeFx = plan.prepFx
                        outgoing.fxWet = 0.22f + p * 0.62f
                    }
                    outgoing.filterValue = p * 0.38f
                }
                now < targetDropClockMs -> {
                    if (!cutFired) {
                        cutFired = true
                        outgoing.filterValue = 0.14f
                        when {
                            plan.useBackspinExit -> outgoing.triggerBackspin(cutDurMs.toInt())
                            plan.exitFx == BeatFxType.VINYL_BRAKE -> outgoing.triggerVinylBrake(true, cutDurMs.toInt())
                            else -> {
                                outgoing.activeFx = BeatFxType.ECHO_SLAM
                                outgoing.fxWet = 0.90f
                            }
                        }
                    }
                }
                else -> {
                    if (!droppedIn) {
                        droppedIn = true
                        // Start incoming cleanly right as Backspin/Brake finishes (never sync to braking outgoing!)
                        incoming.channelVolume = 1.0f
                        incoming.isPlaying = true
                        // Smooth crossfader transition (engine ramps per-sample across block -> zero click,
                        // while Echo Freeze / Reverb tail keeps ringing on the post-crossfader tail bus!)
                        engine.crossfader = xfEnd
                        if (!plan.useBackspinExit && plan.exitFx != BeatFxType.VINYL_BRAKE) {
                            // Turn off ECHO_SLAM capture send while letting frozen echo tail decay over incoming
                            outgoing.activeFx = BeatFxType.NONE
                        }
                    }
                }
            }

            updateState { it.copy(transitionProgress = progress) }
            if (now >= endClockMs || !outgoing.isPlaying && droppedIn && now >= targetDropClockMs + 150L) {
                break
            }
            delay(16)
        }
    }

    /**
     * Safe non-beatmatched transition for BPM-incompatible genres (e.g. Reggaeton 94 -> Guaracha 128):
     * Feeds outgoing into Dub Echo / Ping-Pong / Reverb, ramps crossfader smoothly to incoming
     * entering at its native tempo, while outgoing's echo tail decays organically post-crossfader.
     */
    private suspend fun runEchoOutSwitch(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        plan: ComposedMixPlan,
        xfStart: Float,
        xfEnd: Float
    ) {
        incoming.seekMs(plan.incomingEntryMs)
        incoming.resetMixerNeutral(clearFxTails = false)
        incoming.playbackRate = 1.0f
        incoming.syncEnabled = false
        incoming.filterValue = -0.25f

        val exitFx = if (plan.exitFx == BeatFxType.NONE) BeatFxType.ECHO else plan.exitFx
        val totalMs = plan.plannedDurationMs.coerceIn(3000L, 6000L)
        val startMs = System.currentTimeMillis()
        var incomingStarted = false

        while (true) {
            val elapsed = System.currentTimeMillis() - startMs
            val t = (elapsed.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)

            if (t < 0.45f) {
                val p = t / 0.45f
                outgoing.activeFx = exitFx
                outgoing.fxWet = 0.25f + p * 0.55f
                outgoing.filterValue = p * 0.35f
            } else {
                val p = ((t - 0.45f) / 0.55f).coerceIn(0f, 1f)
                val s = (0.5 - 0.5 * cos(p * PI)).toFloat()
                if (!incomingStarted) {
                    incomingStarted = true
                    incoming.isPlaying = true
                }
                // Crossfader glides smoothly to incoming; Echo/Reverb tail keeps ringing post-crossfader!
                engine.crossfader = xfStart + (xfEnd - xfStart) * s
                outgoing.filterValue = 0.35f + s * 0.30f
                incoming.filterValue = -0.25f * (1f - s)
                if (p > 0.45f) {
                    outgoing.activeFx = BeatFxType.NONE // stop feeding new dry signal; let tail decay
                }
            }

            updateState { it.copy(transitionProgress = t) }
            if (t >= 1f) break
            delay(20)
        }
    }

    /**
     * Safe short low-density filter switch for incompatible tempos in calm/breakdown windows.
     */
    private suspend fun runFilterLowDensityCut(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        plan: ComposedMixPlan,
        xfStart: Float,
        xfEnd: Float
    ) {
        incoming.seekMs(plan.incomingEntryMs)
        incoming.resetMixerNeutral(clearFxTails = false)
        incoming.playbackRate = 1.0f
        incoming.syncEnabled = false
        incoming.eqLow = 0.15f
        incoming.filterValue = -0.42f

        val totalMs = plan.plannedDurationMs.coerceIn(2600L, 5200L)
        val startMs = System.currentTimeMillis()
        var incomingStarted = false

        while (true) {
            val elapsed = System.currentTimeMillis() - startMs
            val t = (elapsed.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
            val s = (0.5 - 0.5 * cos(t * PI)).toFloat()

            outgoing.filterValue = s * 0.62f
            if (plan.exitFx != BeatFxType.NONE && t > 0.35f && t < 0.78f) {
                outgoing.activeFx = plan.exitFx
                outgoing.fxWet = 0.38f + t * 0.25f
            } else if (t >= 0.78f) {
                outgoing.activeFx = BeatFxType.NONE
            }

            if (t >= 0.35f) {
                val p = ((t - 0.35f) / 0.65f).coerceIn(0f, 1f)
                val sp = (0.5 - 0.5 * cos(p * PI)).toFloat()
                if (!incomingStarted) {
                    incomingStarted = true
                    incoming.isPlaying = true
                }
                engine.crossfader = xfStart + (xfEnd - xfStart) * sp
                incoming.filterValue = -0.42f * (1f - sp)
                incoming.eqLow = 0.15f + 0.35f * sp
            }

            updateState { it.copy(transitionProgress = t) }
            if (t >= 1f) break
            delay(20)
        }
    }

    /**
     * Beatmatched EQ/Filter weave (ONLY reachable when [com.auradj.ai.audio.SyncPolicy] approved sync).
     */
    private suspend fun runBeatmatchedWeave(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel,
        outgoingId: DeckId,
        incomingId: DeckId,
        plan: ComposedMixPlan,
        auxRole: AuxDeckRole,
        xfStart: Float,
        xfEnd: Float,
        msPerBeat: Double
    ) {
        incoming.seekMs(plan.incomingEntryMs)
        incoming.resetMixerNeutral(clearFxTails = false)
        incoming.eqLow = 0.08f
        incoming.eqMid = 0.38f
        incoming.eqHigh = 0.44f
        if (plan.useStemVocalDuck) {
            incoming.stemVocal = 0.0f
            incoming.stemMelody = 0.76f
        }
        val useIncomingLpf = plan.prepFx == BeatFxType.SHIMMER_VERB || plan.prepFx == BeatFxType.NONE
        if (useIncomingLpf) incoming.filterValue = -0.48f

        incoming.isPlaying = true
        engine.syncDeckTo(incomingId, outgoingId, snapPhase = true, mode = SyncMode.AUTO_DJ)

        val totalMs = plan.plannedDurationMs.coerceIn(4500L, 18000L)
        val startMs = System.currentTimeMillis()
        var handoffDone = false

        while (true) {
            // Stop smoothly if outgoing ran out of audio early
            val elapsed = System.currentTimeMillis() - startMs
            val t = if (!outgoing.isPlaying && elapsed > 500L) 1.0f else (elapsed.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)

            if (auxRole != AuxDeckRole.STANDBY) {
                val auxBell = kotlin.math.sin(t * PI).toFloat()
                val maxAux = when (auxRole) {
                    AuxDeckRole.VOCAL_TEASE -> 0.55f
                    AuxDeckRole.TENSION_LOOP -> 0.48f
                    else -> 0.72f
                }
                engine.deckCMixLevel = auxBell * maxAux
                if (auxRole == AuxDeckRole.PERCUSSIVE_BRIDGE) {
                    engine.deckC.eqLow = 0.16f + auxBell * 0.26f
                }
            }

            when {
                t < 0.45f -> {
                    val p = t / 0.45f
                    val s = (0.5 - 0.5 * cos(p * PI)).toFloat()
                    engine.crossfader = xfStart + (0.0f - xfStart) * s
                    if (useIncomingLpf) incoming.filterValue = -0.48f * (1f - s)
                    incoming.eqMid = 0.38f + 0.12f * s
                    incoming.eqHigh = 0.44f + 0.06f * s
                    if (plan.useStemVocalDuck) {
                        outgoing.stemMelody = 1.0f - 0.24f * s
                    }
                    if (plan.prepFx != BeatFxType.NONE && p > 0.35f) {
                        outgoing.activeFx = plan.prepFx
                        outgoing.fxWet = ((p - 0.35f) / 0.65f) * 0.40f
                    }
                }
                t < 0.55f -> {
                    val p = (t - 0.45f) / 0.10f
                    if (!handoffDone) {
                        handoffDone = true
                        if (plan.prepFx != BeatFxType.NONE && plan.prepFx != plan.exitFx) {
                            outgoing.activeFx = BeatFxType.NONE
                        }
                    }
                    incoming.eqLow = 0.08f + 0.42f * p
                    outgoing.eqLow = 0.50f * (1f - p * 0.88f)
                    if (plan.useStemVocalDuck) {
                        outgoing.stemVocal = (1f - p).coerceIn(0f, 1f)
                        incoming.stemVocal = p.coerceIn(0f, 1f)
                        incoming.stemMelody = 0.76f + 0.24f * p
                    }
                    engine.crossfader = 0.0f
                }
                else -> {
                    val p = ((t - 0.55f) / 0.45f).coerceIn(0f, 1f)
                    val s = (0.5 - 0.5 * cos(p * PI)).toFloat()
                    outgoing.filterValue = s * 0.52f
                    if (plan.exitFx != BeatFxType.NONE && p > 0.20f && p < 0.85f) {
                        outgoing.activeFx = plan.exitFx
                        outgoing.fxWet = 0.30f + p * 0.38f
                    } else if (p >= 0.85f) {
                        outgoing.activeFx = BeatFxType.NONE
                    }
                    engine.crossfader = 0.0f + (xfEnd - 0.0f) * s
                }
            }

            updateState { it.copy(transitionProgress = t) }
            if (t >= 1f) break
            delay(20)
        }
    }

    private suspend fun runEmergencyFadeOut(
        outgoing: DjDeckChannel,
        incoming: DjDeckChannel?,
        xfEnd: Float
    ) {
        val xfStart = engine.crossfader
        outgoing.activeFx = BeatFxType.ECHO
        outgoing.fxWet = 0.50f
        if (incoming != null) {
            incoming.resetMixerNeutral(clearFxTails = false)
            incoming.playbackRate = 1.0f
            incoming.isPlaying = true
        }
        val steps = 40
        for (i in 1..steps) {
            val t = i.toFloat() / steps.toFloat()
            val s = (0.5 - 0.5 * cos(t * PI)).toFloat()
            engine.crossfader = xfStart + (xfEnd - xfStart) * s
            outgoing.channelVolume = (1f - s).coerceAtLeast(0f)
            if (t > 0.6f) outgoing.activeFx = BeatFxType.NONE
            updateState { it.copy(transitionProgress = t) }
            delay(45)
        }
    }

    private fun recordHistory(plan: ComposedMixPlan) {
        recentStrategies.addLast(plan.strategy)
        while (recentStrategies.size > 3) recentStrategies.removeFirst()
        if (plan.prepFx != BeatFxType.NONE) {
            recentPrepFx.addLast(plan.prepFx)
            while (recentPrepFx.size > 3) recentPrepFx.removeFirst()
        }
        if (plan.exitFx != BeatFxType.NONE) {
            recentExitFx.addLast(plan.exitFx)
            while (recentExitFx.size > 3) recentExitFx.removeFirst()
        }
    }

    private fun updateRecommendations(masterId: DeckId, masterTrack: TrackInfo?) {
        if (masterTrack == null) return
        val pool = onGetEligiblePool()
        val otherId = if (masterId == DeckId.A) DeckId.B else DeckId.A
        val otherDeck = engine.deck(otherId)

        var bestCandidate: TrackInfo? = null
        var bestScore = -1
        var bestReason = ""
        if (masterTrack.isAnalysisReady) {
            for (cand in pool) {
                if (cand.id == masterTrack.id || !cand.isAnalysisReady) continue
                val compat = TrackAnalyzer.computeMixCompatibility(masterTrack, cand) ?: continue
                if (compat.score > bestScore) {
                    bestScore = compat.score
                    bestCandidate = cand
                    bestReason = compat.reason
                }
            }
        }

        val sec = engine.deck(masterId).getCurrentSection()
        val tip = when {
            transitionJob?.isActive == true ->
                "Mezclando en vivo (${(state.transitionProgress * 100).toInt()}%) • ${state.currentPlan?.handoffMode ?: "IA"}"
            pool.size < 2 ->
                "Importa al menos 2 canciones locales desde Biblioteca para mezclar tu propia música."
            !masterTrack.isAnalysisReady ->
                "Analizando pista actual en segundo plano..."
            sec == SectionType.BREAKDOWN ->
                "Sección calma detectada — buena ventana para transición o cambio de tempo."
            otherDeck.loadedTrack == null && bestCandidate != null ->
                "Siguiente sugerencia armónica: '${bestCandidate.title}' ($bestScore% match)."
            else ->
                "Deck ${otherId.name} listo • Puedes usar Stems, FX o pulsar 'Mezclar IA' cuando gustes."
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

    private suspend fun waitForNextBeat(deck: DjDeckChannel, maxWaitMs: Long) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < maxWaitMs) {
            val (phase, _) = deck.getBeatPhaseAndBar()
            if (phase < 0.14f) break
            delay(12)
        }
    }
}
