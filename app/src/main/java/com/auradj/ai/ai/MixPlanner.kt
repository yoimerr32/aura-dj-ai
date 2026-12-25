package com.auradj.ai.ai

import com.auradj.ai.audio.MixCompatibility
import com.auradj.ai.audio.SyncMode
import com.auradj.ai.audio.SyncPolicy
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.ActiveQuickAction
import com.auradj.ai.model.AuxDeckRole
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.ComposedMixPlan
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DjEnergyBias
import com.auradj.ai.model.MixRiskLevel
import com.auradj.ai.model.SessionStylePreferences
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TransitionStrategy
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

data class PlaybackContext(
    val outgoingDeck: DeckId,
    val incomingDeck: DeckId,
    val outgoingPositionMs: Long,
    val outgoingDurationMs: Long,
    val outgoingEffectiveBpm: Float?,
    val isUserRequestedIncoming: Boolean = false,
    val outgoingEntryPositionMs: Long = 0L,
    val audiblePlayedMs: Long = outgoingPositionMs.coerceAtLeast(0L),
    val recentPlayedDurationsMs: List<Long> = emptyList(),
    val activeQuickAction: ActiveQuickAction? = null,
    val existingExtensionCount: Int = 0
) {
    val remainingMs: Long
        get() = (outgoingDurationMs - outgoingPositionMs).coerceAtLeast(0L)
}

data class AutoDjUserPreferences(
    val energyBias: DjEnergyBias = DjEnergyBias.CLUB,
    val harmonicFlowEnabled: Boolean = true,
    val sessionStyle: SessionStylePreferences = SessionStylePreferences(harmonicFlowEnabled = harmonicFlowEnabled)
)

data class PlannerHistory(
    val recentStrategies: List<TransitionStrategy> = emptyList(),
    val recentPrepFx: List<BeatFxType> = emptyList(),
    val recentExitFx: List<BeatFxType> = emptyList(),
    val mixesSinceAuxUsed: Int = 2
)

sealed class PlanValidationResult {
    data object Valid : PlanValidationResult()
    data class ValidWithoutAux(val auxReason: String) : PlanValidationResult()
    data class Invalid(val reason: String, val requiresImmediateReplan: Boolean = true) : PlanValidationResult()
}

/**
 * Pure, testable musical planner (v3.2.0) delegating joint exit/entry/strategy/FX optimization
 * to [AdaptiveMixTimingEngine] while enforcing all Phase 1 hard invariants:
 * - Zero fictional metadata on PENDING/ANALYZING/FAILED tracks
 * - Strict binding to (outgoingTrack, incomingTrack) with revision tracking
 * - Centralized [SyncPolicy] forbidding beatmatched blends on incompatible BPMs
 * - Exact Auxiliary Deck C track ID binding & user-library isolation
 */
object MixPlanner {

    private val generationCounter = AtomicLong(1L)

    const val PLAN_EXPIRY_GRACE_MS = 1800L
    const val BPM_DRIFT_INVALIDATION_THRESHOLD = 0.8f
    const val MIN_REMAINING_FOR_NORMAL_MIX_MS = 7500L
    const val VOCAL_CONFLICT_DUCK_THRESHOLD = 0.42f

    fun nextPlanGeneration(): Long = generationCounter.getAndIncrement()

    fun selectNextTrack(
        outgoing: TrackInfo,
        queue: List<TrackInfo>,
        pool: List<TrackInfo>,
        harmonicFlowEnabled: Boolean,
        userRequestedTrackId: String? = null
    ): TrackInfo? {
        val eligiblePool = pool.filter { it.id != outgoing.id }
        if (eligiblePool.isEmpty()) return null

        if (userRequestedTrackId != null) {
            eligiblePool.firstOrNull { it.id == userRequestedTrackId }?.let { return it }
        }

        val eligibleQueue = queue.filter { q -> q.id != outgoing.id && eligiblePool.any { it.id == q.id } }

        val readyQueue = eligibleQueue.filter { it.isAnalysisReady }
        if (readyQueue.isNotEmpty()) {
            return if (harmonicFlowEnabled && outgoing.isAnalysisReady) {
                readyQueue.take(4).maxByOrNull { cand ->
                    TrackAnalyzer.computeMixCompatibility(outgoing, cand)?.score ?: -1
                }
            } else {
                readyQueue.first()
            }
        }

        val readyPool = eligiblePool.filter { it.isAnalysisReady }
        if (readyPool.isNotEmpty()) {
            return if (harmonicFlowEnabled && outgoing.isAnalysisReady) {
                readyPool.maxByOrNull { cand ->
                    TrackAnalyzer.computeMixCompatibility(outgoing, cand)?.score ?: -1
                }
            } else {
                readyPool.first()
            }
        }

        return null
    }

    fun buildMixPlan(
        outgoingTrack: TrackInfo,
        incomingTrack: TrackInfo,
        playbackContext: PlaybackContext,
        userPreferences: AutoDjUserPreferences,
        auxCandidates: List<TrackInfo> = emptyList(),
        history: PlannerHistory = PlannerHistory(),
        rng: Random = Random.Default
    ): ComposedMixPlan {
        val planGen = nextPlanGeneration()
        val outAnalysis = outgoingTrack.analysis
        val inAnalysis = incomingTrack.analysis
        val outEffBpm = playbackContext.outgoingEffectiveBpm ?: outAnalysis?.bpm
        val inBaseBpm = inAnalysis?.bpm
        val dur = playbackContext.outgoingDurationMs.coerceAtLeast(outgoingTrack.durationMs)
        val curPos = playbackContext.outgoingPositionMs.coerceAtLeast(0L)
        val remainingMs = (dur - curPos).coerceAtLeast(0L)
        val style = userPreferences.sessionStyle.copy(harmonicFlowEnabled = userPreferences.harmonicFlowEnabled)

        val syncDecision = SyncPolicy.evaluate(
            masterEffectiveBpm = outEffBpm,
            targetBaseBpm = inBaseBpm,
            masterConfidence = outAnalysis?.bpmConfidence ?: 0f,
            targetConfidence = inAnalysis?.bpmConfidence ?: 0f,
            mode = SyncMode.AUTO_DJ
        )
        val compatibility: MixCompatibility? = TrackAnalyzer.computeMixCompatibility(outgoingTrack, incomingTrack)
        val compatScore = compatibility?.score ?: 0

        if (!outgoingTrack.isAnalysisReady || !incomingTrack.isAnalysisReady || remainingMs < MIN_REMAINING_FOR_NORMAL_MIX_MS) {
            val safeDurationMs = (remainingMs - 500L).coerceIn(2200L, 4800L)
            val triggerAt = (curPos + 300L).coerceAtMost((dur - safeDurationMs).coerceAtLeast(curPos))
            val strategy = if (remainingMs < MIN_REMAINING_FOR_NORMAL_MIX_MS) {
                TransitionStrategy.EMERGENCY_FADE_OUT
            } else {
                TransitionStrategy.ECHO_OUT_SWITCH
            }
            val reason = when {
                remainingMs < MIN_REMAINING_FOR_NORMAL_MIX_MS -> "Margen final reducido (${remainingMs / 1000}s) • salida segura"
                else -> "Análisis pendiente • transición segura sin beatmatch forzado"
            }
            return ComposedMixPlan(
                planGeneration = planGen,
                outgoingDeck = playbackContext.outgoingDeck,
                incomingDeck = playbackContext.incomingDeck,
                outgoingTrackId = outgoingTrack.id,
                outgoingAnalysisRevision = outgoingTrack.analysisRevision,
                outgoingEffectiveBpm = outEffBpm,
                incomingTrackId = incomingTrack.id,
                incomingTrackTitle = incomingTrack.title,
                incomingAnalysisRevision = incomingTrack.analysisRevision,
                incomingBaseBpm = inBaseBpm,
                triggerAtMs = triggerAt,
                targetDropInMs = triggerAt + (safeDurationMs * 0.45).toLong(),
                incomingEntryMs = incomingTrack.mixInMsOrZero,
                durationBeats = 8,
                plannedDurationMs = safeDurationMs,
                strategy = strategy,
                riskLevel = MixRiskLevel.MEDIUM,
                syncDecision = syncDecision.copy(canSync = false, playbackRate = 1.0f),
                energyBiasSnapshot = userPreferences.energyBias,
                harmonicFlowSnapshot = userPreferences.harmonicFlowEnabled,
                sessionStyleSnapshot = style,
                prepFx = BeatFxType.NONE,
                exitFx = BeatFxType.ECHO,
                handoffMode = strategy.label,
                opportunityLabel = "salida segura",
                selectionReason = reason,
                playedAtPlanTimeMs = playbackContext.audiblePlayedMs,
                targetPlayedDurationMs = playbackContext.audiblePlayedMs + (triggerAt - curPos).coerceAtLeast(0L),
                auxRole = AuxDeckRole.STANDBY,
                auxTrackId = null,
                auxTrackTitle = "",
                auxAnalysisRevision = 0L,
                useStemVocalDuck = false,
                useTempoGlide = false,
                useDryImpactCut = false,
                useBackspinExit = false,
                useTeaseStabs = false,
                summaryLine = strategy.label,
                rationale = reason
            )
        }

        val outA = outAnalysis!!
        val inA = inAnalysis!!
        val refBpm = (outEffBpm ?: outA.bpm).coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)
        val msPerBeat = 60000.0 / refBpm

        // Joint adaptive timing & transition decision
        val decision = AdaptiveMixTimingEngine.selectOptimalMix(
            outA = outA,
            inA = inA,
            outDurationMs = dur,
            ctx = playbackContext,
            style = style,
            syncDecision = syncDecision,
            compatibility = compatibility,
            history = history,
            rng = rng
        )

        val useDryImpactCut = decision.strategy == TransitionStrategy.IMPACT_DROP_SLAM
        val useBackspinExit = useDryImpactCut && decision.exitFx == BeatFxType.BACKSPIN

        val targetDropInMs = if (useDryImpactCut) {
            val cutDurMs = when {
                useBackspinExit -> 540L
                decision.exitFx == BeatFxType.VINYL_BRAKE -> 680L
                else -> (msPerBeat * 1.5).toLong().coerceIn(600L, 1200L)
            }
            val prepLeadMs = (msPerBeat * 3.0).toLong().coerceIn(1100L, 2200L)
            val rawDrop = decision.triggerAtMs + prepLeadMs + cutDurMs
            snapToNearestPulse(rawDrop, outA.firstBeatMs, msPerBeat)
                .coerceAtLeast(decision.triggerAtMs + cutDurMs + 700L)
                .coerceAtMost((dur - 1200L).coerceAtLeast(decision.triggerAtMs + cutDurMs + 500L))
        } else {
            decision.triggerAtMs
        }

        val auxSelection = selectAuxiliaryTrack(
            outgoingTrack = outgoingTrack,
            incomingTrack = incomingTrack,
            outEffBpm = refBpm,
            outBpmConfidence = outA.bpmConfidence,
            strategy = decision.strategy,
            syncDecision = syncDecision,
            auxCandidates = auxCandidates,
            mixesSinceAuxUsed = history.mixesSinceAuxUsed,
            overlapVocalProduct = decision.overlapVocalProduct,
            creativity = style.safeCreativity,
            rng = rng
        )

        val harmonicGood = (compatibility?.harmonicScore ?: 70) >= 75 && abs(syncDecision.semitoneShift) < 0.55f
        val riskLevel = when {
            !syncDecision.canSync && decision.strategy.requiresBeatSync -> MixRiskLevel.HIGH
            !syncDecision.canSync -> MixRiskLevel.MEDIUM
            decision.overlapVocalProduct >= 0.55f || !harmonicGood -> MixRiskLevel.MEDIUM
            else -> MixRiskLevel.LOW
        }

        val handoffMode = when (decision.strategy) {
            TransitionStrategy.IMPACT_DROP_SLAM -> when {
                useBackspinExit -> "Backspin + Drop"
                decision.exitFx == BeatFxType.VINYL_BRAKE -> "Tape Brake + Drop"
                else -> "Echo Freeze + Drop"
            }
            TransitionStrategy.ECHO_OUT_SWITCH -> "Echo Out suave"
            TransitionStrategy.FILTER_LOW_DENSITY_CUT -> "Corte filtrado"
            TransitionStrategy.SHORT_PHRASE_BLEND -> if (decision.useStemVocalDuck) "Blend corto + Duck vocal" else "Blend de frase corta"
            TransitionStrategy.BEATMATCHED_WEAVE -> if (decision.useStemVocalDuck) "Mezcla EQ + Duck vocal" else "Mezcla EQ suave"
            TransitionStrategy.EMERGENCY_FADE_OUT -> "Salida segura"
        }

        val fxSummary = buildList {
            if (decision.prepFx != BeatFxType.NONE) add(decision.prepFx.shortLabel)
            if (decision.exitFx != BeatFxType.NONE) add(decision.exitFx.shortLabel)
            if (auxSelection.role != AuxDeckRole.STANDBY) add("Aux C: ${auxSelection.role.label}")
        }.joinToString(" • ")

        val rationale = "${decision.musicalReason}" +
            (if (fxSummary.isNotBlank()) " • $fxSummary" else "") +
            (if (compatScore > 0) " • Match $compatScore%" else "")

        return ComposedMixPlan(
            planGeneration = planGen,
            outgoingDeck = playbackContext.outgoingDeck,
            incomingDeck = playbackContext.incomingDeck,
            outgoingTrackId = outgoingTrack.id,
            outgoingAnalysisRevision = outgoingTrack.analysisRevision,
            outgoingEffectiveBpm = outEffBpm,
            incomingTrackId = incomingTrack.id,
            incomingTrackTitle = incomingTrack.title,
            incomingAnalysisRevision = incomingTrack.analysisRevision,
            incomingBaseBpm = inBaseBpm,
            triggerAtMs = decision.triggerAtMs,
            targetDropInMs = targetDropInMs,
            incomingEntryMs = decision.incomingEntryMs,
            durationBeats = decision.durationBeats,
            plannedDurationMs = decision.plannedDurationMs,
            strategy = decision.strategy,
            riskLevel = riskLevel,
            syncDecision = syncDecision,
            energyBiasSnapshot = userPreferences.energyBias,
            harmonicFlowSnapshot = userPreferences.harmonicFlowEnabled,
            sessionStyleSnapshot = style,
            prepFx = decision.prepFx,
            exitFx = decision.exitFx,
            handoffMode = handoffMode,
            opportunityLabel = decision.opportunityLabel,
            selectionReason = decision.musicalReason,
            playedAtPlanTimeMs = playbackContext.audiblePlayedMs,
            targetPlayedDurationMs = decision.targetPlayedDurationMs,
            extendedReason = decision.extendedReason,
            extensionCount = decision.extensionCount,
            auxRole = auxSelection.role,
            auxTrackId = auxSelection.track?.id,
            auxTrackTitle = auxSelection.track?.title ?: "",
            auxAnalysisRevision = auxSelection.track?.analysisRevision ?: 0L,
            useStemVocalDuck = decision.useStemVocalDuck,
            useTempoGlide = false,
            useDryImpactCut = useDryImpactCut,
            useBackspinExit = useBackspinExit,
            useTeaseStabs = false,
            summaryLine = handoffMode,
            rationale = rationale
        )
    }

    fun validatePlan(
        plan: ComposedMixPlan,
        outgoingTrack: TrackInfo?,
        incomingTrack: TrackInfo?,
        playbackContext: PlaybackContext,
        userPreferences: AutoDjUserPreferences,
        auxTrack: TrackInfo? = null
    ): PlanValidationResult {
        if (outgoingTrack == null || incomingTrack == null) {
            return PlanValidationResult.Invalid("Pista saliente o entrante no disponible")
        }
        if (plan.outgoingDeck != playbackContext.outgoingDeck) {
            return PlanValidationResult.Invalid("Cambió el deck maestro")
        }
        if (plan.outgoingTrackId != outgoingTrack.id) {
            return PlanValidationResult.Invalid("Cambió la pista saliente")
        }
        if (plan.incomingTrackId != incomingTrack.id) {
            return PlanValidationResult.Invalid("Cambió la pista entrante")
        }
        if (plan.outgoingAnalysisRevision != outgoingTrack.analysisRevision) {
            return PlanValidationResult.Invalid("Se actualizó el análisis de la pista saliente")
        }
        if (plan.incomingAnalysisRevision != incomingTrack.analysisRevision) {
            return PlanValidationResult.Invalid("Se actualizó el análisis de la pista entrante")
        }
        val expectedStyle = userPreferences.sessionStyle.copy(harmonicFlowEnabled = userPreferences.harmonicFlowEnabled)
        if (plan.energyBiasSnapshot != userPreferences.energyBias ||
            plan.harmonicFlowSnapshot != userPreferences.harmonicFlowEnabled ||
            plan.sessionStyleSnapshot != expectedStyle
        ) {
            return PlanValidationResult.Invalid("Cambiaron las preferencias del estilo de sesión")
        }

        val currentEffBpm = playbackContext.outgoingEffectiveBpm ?: outgoingTrack.bpmOrNull
        if (plan.outgoingEffectiveBpm != null && currentEffBpm != null &&
            abs(currentEffBpm - plan.outgoingEffectiveBpm) > BPM_DRIFT_INVALIDATION_THRESHOLD
        ) {
            return PlanValidationResult.Invalid("Cambió significativamente el tempo efectivo")
        }
        if ((plan.outgoingEffectiveBpm == null) != (currentEffBpm == null)) {
            return PlanValidationResult.Invalid("Disponibilidad de BPM cambió")
        }

        if (playbackContext.outgoingPositionMs > plan.triggerAtMs + PLAN_EXPIRY_GRACE_MS) {
            return PlanValidationResult.Invalid("Ventana de transición expirada (seek o hot cue posterior)")
        }

        if (plan.strategy.requiresBeatSync) {
            val freshSync = SyncPolicy.evaluate(
                masterEffectiveBpm = currentEffBpm,
                targetBaseBpm = incomingTrack.bpmOrNull,
                masterConfidence = outgoingTrack.analysis?.bpmConfidence ?: 0f,
                targetConfidence = incomingTrack.analysis?.bpmConfidence ?: 0f,
                mode = SyncMode.AUTO_DJ
            )
            if (!freshSync.canSync) {
                return PlanValidationResult.Invalid("La estrategia sincronizada ya no cumple SyncPolicy")
            }
        }

        val remainingFromTrigger = (playbackContext.outgoingDurationMs - plan.triggerAtMs).coerceAtLeast(0L)
        if (remainingFromTrigger < (plan.plannedDurationMs * 0.65).toLong() &&
            plan.strategy != TransitionStrategy.EMERGENCY_FADE_OUT
        ) {
            return PlanValidationResult.Invalid("Tiempo restante insuficiente para la duración prevista")
        }

        if (plan.auxRole != AuxDeckRole.STANDBY && plan.auxTrackId != null) {
            if (auxTrack == null ||
                auxTrack.id != plan.auxTrackId ||
                !auxTrack.isAnalysisReady ||
                auxTrack.analysisRevision != plan.auxAnalysisRevision ||
                auxTrack.id == outgoingTrack.id ||
                auxTrack.id == incomingTrack.id
            ) {
                return PlanValidationResult.ValidWithoutAux("Pista auxiliar dejó de estar disponible o cambió")
            }
        }

        return PlanValidationResult.Valid
    }

    private data class AuxSelection(val track: TrackInfo?, val role: AuxDeckRole)

    private fun selectAuxiliaryTrack(
        outgoingTrack: TrackInfo,
        incomingTrack: TrackInfo,
        outEffBpm: Float,
        outBpmConfidence: Float,
        strategy: TransitionStrategy,
        syncDecision: com.auradj.ai.model.SyncDecision,
        auxCandidates: List<TrackInfo>,
        mixesSinceAuxUsed: Int,
        overlapVocalProduct: Float,
        creativity: Int,
        rng: Random
    ): AuxSelection {
        if (!syncDecision.canSync || strategy != TransitionStrategy.BEATMATCHED_WEAVE || mixesSinceAuxUsed < 2) {
            return AuxSelection(null, AuxDeckRole.STANDBY)
        }

        val validAux = auxCandidates.filter { cand ->
            cand.id != outgoingTrack.id &&
                cand.id != incomingTrack.id &&
                cand.isAnalysisReady &&
                cand.isDemo == outgoingTrack.isDemo &&
                SyncPolicy.evaluate(
                    masterEffectiveBpm = outEffBpm,
                    targetBaseBpm = cand.bpmOrNull,
                    masterConfidence = outBpmConfidence,
                    targetConfidence = cand.analysis?.bpmConfidence ?: 0f,
                    mode = SyncMode.AUTO_DJ
                ).canSync
        }
        if (validAux.isEmpty()) return AuxSelection(null, AuxDeckRole.STANDBY)

        val bestAux = validAux.maxByOrNull { cand ->
            val compat = TrackAnalyzer.computeMixCompatibility(outgoingTrack, cand)?.score ?: 0
            val grooveCleanliness = ((1f - (cand.analysis?.vocalScore ?: 0.5f)) * 20f).roundToInt()
            compat + grooveCleanliness
        } ?: return AuxSelection(null, AuxDeckRole.STANDBY)

        val engageProb = (0.12f + (creativity / 100f) * 0.28f).coerceIn(0.05f, 0.40f)
        if (rng.nextFloat() >= engageProb) return AuxSelection(null, AuxDeckRole.STANDBY)

        val role = when {
            overlapVocalProduct < 0.25f && (bestAux.analysis?.vocalScore ?: 0f) >= 0.65f && rng.nextFloat() < 0.35f ->
                AuxDeckRole.VOCAL_TEASE
            rng.nextFloat() < 0.65f -> AuxDeckRole.PERCUSSIVE_BRIDGE
            else -> AuxDeckRole.TENSION_LOOP
        }
        return AuxSelection(bestAux, role)
    }

    private fun snapToNearestPulse(targetMs: Long, firstBeatMs: Long, msPerBeat: Double): Long {
        if (msPerBeat <= 0.0) return targetMs
        val rel = (targetMs - firstBeatMs).toDouble()
        val nearestBeat = kotlin.math.round(rel / msPerBeat)
        return (firstBeatMs + nearestBeat * msPerBeat).toLong().coerceAtLeast(0L)
    }
}
