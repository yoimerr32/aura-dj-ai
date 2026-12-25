package com.auradj.ai.ai

import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.DjDeckChannel
import com.auradj.ai.audio.SyncMode
import com.auradj.ai.audio.SyncPolicy
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.ActiveQuickAction
import com.auradj.ai.model.AutoDjPhase
import com.auradj.ai.model.AutoDjUiState
import com.auradj.ai.model.AuxDeckRole
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.ComposedMixPlan
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DjEnergyBias
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.QuickActionType
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SessionStylePreferences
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
 * AURA Autonomous DJ Controller (v3.2.0):
 * - Tracks REAL audible protagonist playtime (excluding pauses, preloads, and skipped intro offset)
 * - Integrates [SessionStylePreferences] (MixPacing, creativity, fxIntensity, highlight protection)
 * - Supports all 5 cancelable Quick Actions (MIX_SOON, MIX_NOW, LET_PLAY_MORE, LET_FINISH, AFTER_CHORUS)
 * - Enforces active-pool isolation, [SyncPolicy] hard invariants, back-timed Impact transitions,
 *   and exact Auxiliary Deck C ID binding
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
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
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
    private val recentPlayedDurationsMs = ArrayDeque<Long>()
    private var mixesSinceAuxUsed = 2
    private var lastObservedTrackEndA = 0
    private var lastObservedTrackEndB = 0
    private var lastPreloadRequestedKey: String? = null

    // Real audible playtime tracking (strictly decoupled from file position!)
    private var protagonistTrackKey: String? = null
    private var protagonistEntryPosMs: Long = 0L
    private var audiblePlayedMs: Long = 0L
    private var lastPlayingSampleClockMs: Long = 0L
    private var currentTrackExtensionCount: Int = 0

    private fun updateState(transform: (AutoDjUiState) -> AutoDjUiState) {
        state = transform(state)
        onStateChanged(state)
    }

    private fun pushLog(entry: String) {
        updateState { s -> s.copy(aiLog = (listOf(entry) + s.aiLog).take(12)) }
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
            pushLog("Plan actualizado: $reason")
        }
    }

    fun setSessionStyle(style: SessionStylePreferences) {
        val syncedBias = when {
            style.preferSmoothMixes && style.safeFxIntensity <= 35 -> DjEnergyBias.SMOOTH
            !style.preferSmoothMixes && style.safeFxIntensity >= 65 -> DjEnergyBias.DYNAMIC
            else -> DjEnergyBias.CLUB
        }
        lastPreloadRequestedKey = null
        updateState {
            it.copy(
                sessionStyle = style,
                energyBias = syncedBias,
                harmonicFlowEnabled = style.harmonicFlowEnabled,
                currentPlan = null
            )
        }
        pushLog("Estilo: ${style.pacing.label} • Creat. ${style.safeCreativity}% • FX ${style.safeFxIntensity}%")
    }

    /**
     * Applies one of the 5 cancelable Quick Actions (Module 7) affecting ONLY the active track.
     */
    fun applyQuickAction(type: QuickActionType) {
        val masterId = resolveActiveMasterDeckId()
        val masterTrack = engine.deck(masterId).loadedTrack?.info ?: return

        if (type == QuickActionType.NONE) {
            cancelQuickAction()
            return
        }
        if (type == QuickActionType.MIX_NOW) {
            updateState {
                it.copy(
                    activeQuickAction = ActiveQuickAction(
                        type = QuickActionType.MIX_NOW,
                        label = QuickActionType.MIX_NOW.label,
                        trackId = masterTrack.id
                    )
                )
            }
            pushLog("Acción rápida: Mezclar ahora")
            triggerImprovisedTransition(fromDeck = masterId, existingPlan = null)
            return
        }

        val action = when (type) {
            QuickActionType.MIX_SOON -> ActiveQuickAction(
                type = QuickActionType.MIX_SOON,
                label = "Mezclar pronto (4–16s)",
                trackId = masterTrack.id
            )
            QuickActionType.LET_PLAY_MORE -> {
                val alreadyExtended = state.activeQuickAction?.type == QuickActionType.LET_PLAY_MORE &&
                    state.activeQuickAction?.trackId == masterTrack.id
                if (alreadyExtended) {
                    pushLog("Extensión +30s ya aplicada a esta pista")
                    return
                }
                ActiveQuickAction(
                    type = QuickActionType.LET_PLAY_MORE,
                    label = "+30s en pista actual",
                    trackId = masterTrack.id,
                    extraExtensionMs = 30_000L
                )
            }
            QuickActionType.LET_FINISH -> ActiveQuickAction(
                type = QuickActionType.LET_FINISH,
                label = "Dejar terminar pista",
                trackId = masterTrack.id
            )
            QuickActionType.AFTER_CHORUS -> {
                val pos = engine.deck(masterId).getPositionMs()
                val hasConfidentHighlight = masterTrack.highlights.any {
                    it.type.isPrimaryHighlight && it.confidence >= 0.40f && it.endMs > pos + 2000L
                }
                val notice = if (!hasConfidentHighlight) {
                    "Sin coro confirmado con confianza suficiente; se usará el próximo final de frase estimado."
                } else null
                ActiveQuickAction(
                    type = QuickActionType.AFTER_CHORUS,
                    label = "Salir después del coro",
                    trackId = masterTrack.id,
                    noticeMessage = notice
                )
            }
            else -> return
        }

        lastPreloadRequestedKey = null
        updateState { it.copy(activeQuickAction = action, currentPlan = null) }
        pushLog("Acción rápida: ${action.label}" + (action.noticeMessage?.let { " ($it)" } ?: ""))
    }

    fun cancelQuickAction() {
        if (state.activeQuickAction == null) return
        lastPreloadRequestedKey = null
        updateState { it.copy(activeQuickAction = null, currentPlan = null) }
        pushLog("Acción rápida cancelada • volviendo al perfil ${state.sessionStyle.pacing.label}")
    }

    fun onManualSeekOrCue(deckId: DeckId) {
        val currentPlan = state.currentPlan
        if (deckId == resolveActiveMasterDeckId()) {
            // Reset real audible playtime baseline on explicit user seek/cue
            lastPlayingSampleClockMs = 0L
        }
        if (currentPlan != null && currentPlan.outgoingDeck == deckId && transitionJob?.isActive != true) {
            invalidatePlan("Seek/Cue manual en Deck ${deckId.name}")
        }
    }

    fun onTrackAnalysisUpdated(updated: TrackInfo) {
        val currentPlan = state.currentPlan
        if (transitionJob?.isActive == true) return
        if (currentPlan != null && (
                currentPlan.outgoingTrackId == updated.id ||
                currentPlan.incomingTrackId == updated.id ||
                currentPlan.auxTrackId == updated.id
            )
        ) {
            invalidatePlan("Análisis listo: ${updated.title}")
        } else if (currentPlan == null && state.enabled) {
            lastPreloadRequestedKey = null
        }
    }

    fun setAutoDjEnabled(enabled: Boolean) {
        if (!enabled) {
            transitionJob?.cancel()
            releaseAuxDeck()
            lastPlayingSampleClockMs = 0L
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
                    aiDetail = "Evaluando estructura, destacados y ritmo ${state.sessionStyle.pacing.label}."
                )
            }
            pushLog("AURA AI activo (${state.sessionStyle.pacing.label})")
        }
    }

    fun setEnergyBias(bias: DjEnergyBias) {
        val updatedStyle = when (bias) {
            DjEnergyBias.SMOOTH -> state.sessionStyle.copy(preferSmoothMixes = true, fxIntensity = 25)
            DjEnergyBias.CLUB -> state.sessionStyle.copy(preferSmoothMixes = true, fxIntensity = 45)
            DjEnergyBias.DYNAMIC -> state.sessionStyle.copy(preferSmoothMixes = false, fxIntensity = 70)
        }
        updateState { it.copy(energyBias = bias, sessionStyle = updatedStyle, currentPlan = null) }
        pushLog("Dinámica ajustada a ${bias.label}")
    }

    fun setHarmonicFlowEnabled(enabled: Boolean) {
        updateState {
            it.copy(
                harmonicFlowEnabled = enabled,
                sessionStyle = it.sessionStyle.copy(harmonicFlowEnabled = enabled),
                currentPlan = null
            )
        }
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
            harmonicFlowEnabled = state.harmonicFlowEnabled,
            sessionStyle = state.sessionStyle.copy(harmonicFlowEnabled = state.harmonicFlowEnabled)
        )

    private fun currentHistory(): PlannerHistory =
        PlannerHistory(
            recentStrategies = recentStrategies.toList(),
            recentPrepFx = recentPrepFx.toList(),
            recentExitFx = recentExitFx.toList(),
            mixesSinceAuxUsed = mixesSinceAuxUsed
        )

    private fun updateAudiblePlaytime(masterId: DeckId, master: DjDeckChannel, masterTrack: TrackInfo?) {
        val now = clockMs()
        if (masterTrack == null || !master.isPlaying || transitionJob?.isActive == true) {
            lastPlayingSampleClockMs = 0L
            return
        }
        val key = "${masterId.name}:${masterTrack.id}"
        if (protagonistTrackKey != key) {
            if (audiblePlayedMs > 10_000L) {
                recentPlayedDurationsMs.addLast(audiblePlayedMs)
                while (recentPlayedDurationsMs.size > 8) recentPlayedDurationsMs.removeFirst()
            }
            protagonistTrackKey = key
            protagonistEntryPosMs = master.getPositionMs()
            audiblePlayedMs = 0L
            currentTrackExtensionCount = 0
            lastPlayingSampleClockMs = now
            // Clear any quick action belonging to a previous track
            if (state.activeQuickAction != null && state.activeQuickAction?.trackId != masterTrack.id) {
                updateState { it.copy(activeQuickAction = null) }
            }
        } else {
            if (lastPlayingSampleClockMs > 0L) {
                val delta = (now - lastPlayingSampleClockMs).coerceIn(0L, 1000L)
                audiblePlayedMs += delta
            }
            lastPlayingSampleClockMs = now
        }
    }

    internal suspend fun tickMonitor() {
        val masterId = resolveActiveMasterDeckId()
        val master = engine.deck(masterId)
        val masterTrack = master.loadedTrack?.info

        updateAudiblePlaytime(masterId, master, masterTrack)
        updateRecommendations(masterId, masterTrack)

        if (!state.enabled || transitionJob?.isActive == true) return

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
                updateState { it.copy(phase = AutoDjPhase.IDLE, countdownBeats = 0, estimatedSecondsToMix = 0) }
            }
            return
        }

        val pool = onGetEligiblePool()
        val queue = onGetActiveQueue()
        val incomingId = if (masterId == DeckId.A) DeckId.B else DeckId.A
        val activeQuick = state.activeQuickAction?.takeIf { it.trackId == masterTrack.id }

        val playbackContext = PlaybackContext(
            outgoingDeck = masterId,
            incomingDeck = incomingId,
            outgoingPositionMs = master.getPositionMs(),
            outgoingDurationMs = master.loadedTrack?.durationMs ?: masterTrack.durationMs,
            outgoingEffectiveBpm = master.getEffectiveBpmOrNull(),
            isUserRequestedIncoming = userRequestedNextId != null,
            outgoingEntryPositionMs = protagonistEntryPosMs,
            audiblePlayedMs = audiblePlayedMs,
            recentPlayedDurationsMs = recentPlayedDurationsMs.toList(),
            activeQuickAction = activeQuick,
            existingExtensionCount = currentTrackExtensionCount
        )
        val prefs = currentPreferences()

        var activePlan = state.currentPlan
        if (activePlan != null) {
            val latestOut = onGetTrackById(activePlan.outgoingTrackId) ?: masterTrack
            val latestIn = pool.firstOrNull { it.id == activePlan.incomingTrackId }
            val latestAux = activePlan.auxTrackId?.let { id -> pool.firstOrNull { it.id == id } }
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

        if (activePlan == null) {
            val selectedNext = MixPlanner.selectNextTrack(
                outgoing = masterTrack,
                queue = queue,
                pool = pool,
                harmonicFlowEnabled = prefs.harmonicFlowEnabled,
                userRequestedTrackId = userRequestedNextId
            )
            if (selectedNext == null) {
                val pendingCandidates = (queue + pool).filter { it.id != masterTrack.id && !it.isAnalysisReady }.take(4)
                if (pendingCandidates.isNotEmpty()) {
                    onRequestAnalysisPriority(pendingCandidates, userRequestedNextId)
                    updateState {
                        it.copy(
                            masterDeck = masterId,
                            activePlayedMs = audiblePlayedMs,
                            incomingPrepStatus = "Analizando candidatas...",
                            phase = AutoDjPhase.LISTENING,
                            aiHeadline = "${masterTrack.title} • Esperando análisis",
                            aiDetail = "Analizando pistas de tu selección en segundo plano."
                        )
                    }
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
            if (composed.extensionCount > currentTrackExtensionCount) {
                currentTrackExtensionCount = composed.extensionCount
            }
            activePlan = composed
            updateState {
                it.copy(
                    masterDeck = masterId,
                    currentPlan = composed,
                    activePlayedMs = audiblePlayedMs,
                    phase = AutoDjPhase.LISTENING
                )
            }
            pushLog("Plan (${prefs.sessionStyle.pacing.shortLabel}): ${composed.summaryLine} → '${composed.incomingTrackTitle}'")
        }

        val plan = activePlan ?: return
        val posMs = master.getPositionMs()
        val msUntilMix = plan.triggerAtMs - posMs

        // Proactive silent preload well ahead of triggerAtMs
        if (msUntilMix <= 22_000L) {
            val preloadKey = "${plan.planGeneration}_${plan.incomingTrackId}_${plan.auxTrackId}"
            if (lastPreloadRequestedKey != preloadKey) {
                lastPreloadRequestedKey = preloadKey
                pool.firstOrNull { it.id == plan.incomingTrackId }?.let { onRequestPreload(it, false) }
                plan.auxTrackId?.let { auxId -> pool.firstOrNull { it.id == auxId }?.let { onRequestPreload(it, true) } }
            }
        }

        val incomingCached = onIsPcmCached(plan.incomingTrackId) ||
            engine.deck(plan.incomingDeck).loadedTrack?.info?.id == plan.incomingTrackId
        val prepStatus = when {
            engine.deck(plan.incomingDeck).loadedTrack?.info?.id == plan.incomingTrackId -> "Listo en Deck ${plan.incomingDeck.name}"
            incomingCached -> "PCM listo en caché"
            msUntilMix <= 22_000L -> "Precargando audio..."
            else -> "En cola (${plan.incomingTrackTitle})"
        }

        val refBpm = (master.getEffectiveBpmOrNull() ?: 120f).coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)
        val msPerBeat = 60000.0 / refBpm
        val beatsUntilMix = (msUntilMix / msPerBeat).toInt().coerceAtLeast(0)
        val estSecToMix = (msUntilMix / 1000L).toInt().coerceAtLeast(0)

        if (msUntilMix <= 0L) {
            val remainingMs = playbackContext.remainingMs
            if (!incomingCached && remainingMs > 12_000L) {
                val delayedTrigger = (posMs + 2500L).coerceAtMost((playbackContext.outgoingDurationMs - 7000L).coerceAtLeast(posMs + 500L))
                val updatedPlan = plan.copy(
                    triggerAtMs = delayedTrigger,
                    targetDropInMs = if (plan.useDryImpactCut) delayedTrigger + (plan.targetDropInMs - plan.triggerAtMs).coerceAtLeast(1500L) else delayedTrigger
                )
                pool.firstOrNull { it.id == plan.incomingTrackId }?.let { onRequestPreload(it, false) }
                updateState {
                    it.copy(
                        currentPlan = updatedPlan,
                        activePlayedMs = audiblePlayedMs,
                        estimatedSecondsToMix = 3,
                        incomingPrepStatus = "Precargando audio...",
                        phase = AutoDjPhase.PREPARING,
                        aiHeadline = "Precargando ${plan.incomingTrackTitle}...",
                        aiDetail = "Reprogramando brevemente para evitar silencios."
                    )
                }
                return
            }

            if (!incomingCached && userRequestedNextId != plan.incomingTrackId) {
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
            val headline = if (estSecToMix <= 15) {
                "Mezcla prevista en ${estSecToMix}s → ${plan.incomingTrackTitle}"
            } else {
                "${masterTrack.title}  •  ${plan.opportunityLabel.ifBlank { master.getCurrentSection()?.label ?: "AUDIO" }}"
            }
            updateState {
                it.copy(
                    masterDeck = masterId,
                    phase = if (estSecToMix <= 10) AutoDjPhase.PREPARING else AutoDjPhase.LISTENING,
                    countdownBeats = beatsUntilMix,
                    activePlayedMs = audiblePlayedMs,
                    estimatedSecondsToMix = estSecToMix,
                    incomingPrepStatus = prepStatus,
                    aiHeadline = headline,
                    aiDetail = plan.selectionReason.ifBlank { plan.rationale }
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
                        activeQuickAction = null,
                        auxRole = AuxDeckRole.STANDBY,
                        transitionProgress = 0f,
                        estimatedSecondsToMix = 0,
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
                incomingPrepStatus = "Cargando Deck ${incomingId.name}...",
                aiHeadline = "Preparando transición hacia Deck ${incomingId.name}",
                aiDetail = "Validando sincronización y entrada musical"
            )
        }

        val plannedInfo = existingPlan?.incomingTrackId?.let { id ->
            pool.firstOrNull { it.id == id }
        }
        val alreadyLoadedValid = incoming.loadedTrack != null &&
            incoming.loadedTrack?.info?.id != outTrack?.id &&
            pool.any { it.id == incoming.loadedTrack?.info?.id } &&
            (plannedInfo == null || incoming.loadedTrack?.info?.id == plannedInfo.id)

        val resolvedPcm: PcmAudioTrack? = if (alreadyLoadedValid && !state.enabled) {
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
                        aiDetail = "Selecciona una carpeta musical o importa al menos 2 canciones."
                    )
                }
                return
            }

            resolveWithFallback(chosen, outTrack?.id, queue, pool)
        }

        if (resolvedPcm == null) {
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
        if (userRequestedNextId == inTrack.id) userRequestedNextId = null

        if (!outgoing.isPlaying || outTrack == null) {
            onConsumeFromQueue(inTrack.id)
            incoming.loadTrack(resolvedPcm, autoSeekMs = inTrack.mixInMsOrZero, resetMixer = true)
            incoming.playbackRate = 1.0f
            engine.crossfader = if (incomingId == DeckId.A) -1.0f else 1.0f
            incoming.isPlaying = true
            protagonistTrackKey = "${incomingId.name}:${inTrack.id}"
            protagonistEntryPosMs = inTrack.mixInMsOrZero
            audiblePlayedMs = 0L
            lastPlayingSampleClockMs = clockMs()
            updateState {
                it.copy(
                    masterDeck = incomingId,
                    activePlayedMs = 0L,
                    phase = if (it.enabled) AutoDjPhase.LISTENING else AutoDjPhase.IDLE,
                    aiHeadline = inTrack.title,
                    aiDetail = "Deck ${incomingId.name} • ${inTrack.displayBpm} BPM • ${inTrack.displayKey}"
                )
            }
            pushLog("Inicio en Deck ${incomingId.name}: ${inTrack.title}")
            return
        }

        val latestOutTrack = onGetTrackById(outTrack.id)?.takeIf { it.analysisRevision >= outTrack.analysisRevision } ?: outTrack
        val playbackContext = PlaybackContext(
            outgoingDeck = outgoingId,
            incomingDeck = incomingId,
            outgoingPositionMs = outgoing.getPositionMs(),
            outgoingDurationMs = outgoing.loadedTrack?.durationMs ?: latestOutTrack.durationMs,
            outgoingEffectiveBpm = outgoing.getEffectiveBpmOrNull(),
            isUserRequestedIncoming = plannedInfo?.id == inTrack.id,
            outgoingEntryPositionMs = protagonistEntryPosMs,
            audiblePlayedMs = audiblePlayedMs,
            recentPlayedDurationsMs = recentPlayedDurationsMs.toList(),
            activeQuickAction = state.activeQuickAction?.takeIf { it.trackId == latestOutTrack.id },
            existingExtensionCount = currentTrackExtensionCount
        )
        val prefs = currentPreferences()

        var plan: ComposedMixPlan = if (existingPlan != null) {
            val auxInfo = existingPlan.auxTrackId?.let { id -> pool.firstOrNull { it.id == id } }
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

        onConsumeFromQueue(inTrack.id)
        if (incoming.loadedTrack?.info?.id != inTrack.id) {
            incoming.loadTrack(resolvedPcm, autoSeekMs = plan.incomingEntryMs, resetMixer = true)
        } else {
            incoming.seekMs(plan.incomingEntryMs)
            incoming.resetMixerNeutral(clearFxTails = false)
        }

        val syncResult = engine.syncDeckToDetailed(incomingId, outgoingId, snapPhase = false, mode = SyncMode.AUTO_DJ)
        if (plan.strategy.requiresBeatSync && !syncResult.canSync) {
            pushLog("Sync rechazado (${syncResult.reason}) • cambiando a Echo Out suave")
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
                plannedDurationMs = plan.plannedDurationMs.coerceIn(3200L, 5200L)
            )
        }

        var activeAuxRole = AuxDeckRole.STANDBY
        val plannedAuxId = plan.auxTrackId
        if (plan.auxRole != AuxDeckRole.STANDBY && plannedAuxId != null && syncResult.canSync && plan.strategy.requiresBeatSync) {
            val auxInfo = pool.firstOrNull { it.id == plannedAuxId }
            val auxValid = auxInfo != null &&
                auxInfo.isAnalysisReady &&
                auxInfo.id != latestOutTrack.id &&
                auxInfo.id != inTrack.id &&
                auxInfo.isDemo == latestOutTrack.isDemo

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

        recordHistory(plan)

        updateState {
            it.copy(
                currentPlan = plan,
                phase = AutoDjPhase.MIXING,
                auxRole = activeAuxRole,
                incomingPrepStatus = "Mezclando en Deck ${incomingId.name}",
                aiHeadline = "${plan.handoffMode} → ${inTrack.title}",
                aiDetail = plan.selectionReason.ifBlank { plan.rationale }
            )
        }
        pushLog("Mezclando: ${plan.handoffMode} → '${inTrack.title}'")

        val outBpm = (outgoing.getEffectiveBpmOrNull() ?: 120f).coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)
        val msPerBeat = 60000.0 / outBpm
        val xfStart = if (outgoingId == DeckId.A) -1.0f else 1.0f
        val xfEnd = if (incomingId == DeckId.A) -1.0f else 1.0f

        if (latestOutTrack.isAnalysisReady && plan.strategy != TransitionStrategy.EMERGENCY_FADE_OUT) {
            waitForNextBeat(outgoing, maxWaitMs = (msPerBeat * 0.95).toLong().coerceIn(240L, 520L))
        }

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

        // Record actual played duration of outgoing track before handing off protagonist status
        if (audiblePlayedMs > 10_000L) {
            recentPlayedDurationsMs.addLast(audiblePlayedMs)
            while (recentPlayedDurationsMs.size > 8) recentPlayedDurationsMs.removeFirst()
        }

        outgoing.isPlaying = false
        outgoing.syncEnabled = false
        outgoing.activeFx = BeatFxType.NONE
        outgoing.resetMixerNeutral(clearFxTails = false)
        releaseAuxDeck()

        engine.crossfader = xfEnd
        incoming.resetMixerNeutral(clearFxTails = false)

        if (abs(incoming.playbackRate - 1.0f) > 0.004f) {
            val startRate = incoming.playbackRate
            for (k in 1..24) {
                incoming.playbackRate = startRate + (1.0f - startRate) * (k / 24f)
                delay(75)
            }
            incoming.playbackRate = 1.0f
            incoming.syncEnabled = false
        }

        // Initialize new protagonist real playtime starting from its audible entry!
        protagonistTrackKey = "${incomingId.name}:${inTrack.id}"
        protagonistEntryPosMs = plan.incomingEntryMs
        audiblePlayedMs = (plan.plannedDurationMs / 2L).coerceAtMost(8000L)
        currentTrackExtensionCount = 0
        lastPlayingSampleClockMs = clockMs()

        updateState {
            it.copy(
                masterDeck = incomingId,
                auxRole = AuxDeckRole.STANDBY,
                activePlayedMs = audiblePlayedMs,
                incomingPrepStatus = "En espera",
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
            engine.syncDeckTo(incomingId, outgoingId, snapPhase = false, mode = SyncMode.AUTO_DJ)
        } else {
            incoming.playbackRate = 1.0f
            incoming.syncEnabled = false
        }

        val cutDurMs: Long = when {
            plan.useBackspinExit -> 540L
            plan.exitFx == BeatFxType.VINYL_BRAKE -> 680L
            else -> (msPerBeat * 1.5).toLong().coerceIn(600L, 1200L)
        }
        val prepDurMs: Long = (plan.plannedDurationMs - cutDurMs - 600L).coerceIn(1100L, 2600L)
        val tailWatchMs = 550L

        val startClockMs = clockMs()
        val cutStartClockMs = startClockMs + prepDurMs
        val targetDropClockMs = cutStartClockMs + cutDurMs
        val endClockMs = targetDropClockMs + tailWatchMs
        val totalSpanMs = (endClockMs - startClockMs).coerceAtLeast(1000L)

        var cutFired = false
        var droppedIn = false

        while (true) {
            val now = clockMs()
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
                        incoming.channelVolume = 1.0f
                        incoming.isPlaying = true
                        engine.crossfader = xfEnd
                        if (!plan.useBackspinExit && plan.exitFx != BeatFxType.VINYL_BRAKE) {
                            outgoing.activeFx = BeatFxType.NONE
                        }
                    }
                }
            }

            updateState { it.copy(transitionProgress = progress) }
            if (now >= endClockMs || (!outgoing.isPlaying && droppedIn && now >= targetDropClockMs + 150L)) {
                break
            }
            delay(16)
        }
    }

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
        val startMs = clockMs()
        var incomingStarted = false

        while (true) {
            val elapsed = clockMs() - startMs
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
                engine.crossfader = xfStart + (xfEnd - xfStart) * s
                outgoing.filterValue = 0.35f + s * 0.30f
                incoming.filterValue = -0.25f * (1f - s)
                if (p > 0.45f) outgoing.activeFx = BeatFxType.NONE
            }

            updateState { it.copy(transitionProgress = t) }
            if (t >= 1f) break
            delay(20)
        }
    }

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
        val startMs = clockMs()
        var incomingStarted = false

        while (true) {
            val elapsed = clockMs() - startMs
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

        val totalMs = plan.plannedDurationMs.coerceIn(3800L, 16000L)
        val startMs = clockMs()
        var handoffDone = false

        while (true) {
            val elapsed = clockMs() - startMs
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
                    if (plan.useStemVocalDuck) outgoing.stemMelody = 1.0f - 0.24f * s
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
        while (recentStrategies.size > 4) recentStrategies.removeFirst()
        if (plan.prepFx != BeatFxType.NONE) {
            recentPrepFx.addLast(plan.prepFx)
            while (recentPrepFx.size > 4) recentPrepFx.removeFirst()
        }
        if (plan.exitFx != BeatFxType.NONE) {
            recentExitFx.addLast(plan.exitFx)
            while (recentExitFx.size > 4) recentExitFx.removeFirst()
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
                "Selecciona una carpeta de música o importa al menos 2 canciones."
            !masterTrack.isAnalysisReady ->
                "Analizando pista actual en segundo plano..."
            sec == SectionType.BREAKDOWN ->
                "Sección calma detectada — buena ventana para transición o cambio de tempo."
            otherDeck.loadedTrack == null && bestCandidate != null ->
                "Sugerencia armónica: '${bestCandidate.title}' ($bestScore% match)."
            else ->
                "Ritmo ${state.sessionStyle.pacing.label} activo • ${state.currentPlan?.opportunityLabel?.ifBlank { "escuchando" } ?: "escuchando"}."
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
        val start = clockMs()
        while (clockMs() - start < maxWaitMs) {
            val (phase, _) = deck.getBeatPhaseAndBar()
            if (phase < 0.14f) break
            delay(12)
        }
    }
}
