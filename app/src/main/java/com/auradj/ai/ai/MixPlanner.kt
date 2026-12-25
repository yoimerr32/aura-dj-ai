package com.auradj.ai.ai

import com.auradj.ai.audio.MixCompatibility
import com.auradj.ai.audio.SyncMode
import com.auradj.ai.audio.SyncPolicy
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.AuxDeckRole
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.ComposedMixPlan
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DjEnergyBias
import com.auradj.ai.model.MixRiskLevel
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TransitionStrategy
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

data class PlaybackContext(
    val outgoingDeck: DeckId,
    val incomingDeck: DeckId,
    val outgoingPositionMs: Long,
    val outgoingDurationMs: Long,
    val outgoingEffectiveBpm: Float?,
    val isUserRequestedIncoming: Boolean = false
) {
    val remainingMs: Long
        get() = (outgoingDurationMs - outgoingPositionMs).coerceAtLeast(0L)
}

data class AutoDjUserPreferences(
    val energyBias: DjEnergyBias = DjEnergyBias.CLUB,
    val harmonicFlowEnabled: Boolean = true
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
 * Pure, testable musical planner separating:
 * 1. Next-track selection (strictly ignoring PENDING/ANALYZING/FAILED tracks for musical scoring)
 * 2. Compatibility evaluation (via centralized [SyncPolicy] & [TrackAnalyzer])
 * 3. Candidate-based scored plan composition bound explicitly to (outgoingTrack, incomingTrack)
 * 4. Strict plan validation & invalidation checks
 */
object MixPlanner {

    private val generationCounter = AtomicLong(1L)

    const val PLAN_EXPIRY_GRACE_MS = 1800L
    const val BPM_DRIFT_INVALIDATION_THRESHOLD = 0.8f
    const val MIN_REMAINING_FOR_NORMAL_MIX_MS = 9000L
    const val VOCAL_CONFLICT_DUCK_THRESHOLD = 0.42f

    fun nextPlanGeneration(): Long = generationCounter.getAndIncrement()

    /**
     * Selects the next track to play without ever using fictional metadata from unanalyzed tracks.
     * - If [userRequestedTrackId] is present in [pool], ALWAYS respects the user's explicit choice.
     * - Otherwise selects from READY candidates in [queue] (top 4 when harmonic flow enabled) or [pool].
     * - Returns null if no READY candidate is available yet (caller should wait/prioritize analysis).
     */
    fun selectNextTrack(
        outgoing: TrackInfo,
        queue: List<TrackInfo>,
        pool: List<TrackInfo>,
        harmonicFlowEnabled: Boolean,
        userRequestedTrackId: String? = null
    ): TrackInfo? {
        val eligiblePool = pool.filter { it.id != outgoing.id }
        if (eligiblePool.isEmpty()) return null

        // Respect explicit user request unconditionally (never silently substitute!)
        if (userRequestedTrackId != null) {
            eligiblePool.firstOrNull { it.id == userRequestedTrackId }?.let { return it }
        }

        val eligibleQueue = queue.filter { q -> q.id != outgoing.id && eligiblePool.any { it.id == q.id } }

        // Strictly filter to READY tracks for musical scoring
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

    /**
     * Builds a complete, self-consistent [ComposedMixPlan] bound strictly to [outgoingTrack]
     * and [incomingTrack]. Never substitutes [incomingTrack] internally.
     */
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

        // 1. Evaluate synchronization using centralized SyncPolicy (single source of truth!)
        val syncDecision = SyncPolicy.evaluate(
            masterEffectiveBpm = outEffBpm,
            targetBaseBpm = inBaseBpm,
            masterConfidence = outAnalysis?.bpmConfidence ?: 0f,
            targetConfidence = inAnalysis?.bpmConfidence ?: 0f,
            mode = SyncMode.AUTO_DJ
        )
        val compatibility: MixCompatibility? = TrackAnalyzer.computeMixCompatibility(outgoingTrack, incomingTrack)
        val compatScore = compatibility?.score ?: 0

        // 2. If either track lacks READY analysis OR remaining time is critical -> safe non-synced plan
        if (!outgoingTrack.isAnalysisReady || !incomingTrack.isAnalysisReady || remainingMs < MIN_REMAINING_FOR_NORMAL_MIX_MS) {
            val safeDurationMs = (remainingMs - 500L).coerceIn(2200L, 5000L)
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
                prepFx = BeatFxType.NONE,
                exitFx = BeatFxType.ECHO,
                handoffMode = strategy.label,
                selectionReason = reason,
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

        // Both tracks are guaranteed READY here
        val outA = outAnalysis!!
        val inA = inAnalysis!!
        val refBpm = (outEffBpm ?: outA.bpm).coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)
        val msPerBeat = 60000.0 / refBpm
        val msPerBar = msPerBeat * 4.0

        // 3. Build valid strategy candidates (HARD constraint: beatmatched strategies ONLY when syncDecision.canSync)
        val validStrategies = ArrayList<ScoredStrategy>()
        val harmonicGood = (compatibility?.harmonicScore ?: 70) >= 75
        val energyDelta = inA.energy - outA.energy

        if (syncDecision.canSync) {
            // Beatmatched Weave
            var weaveScore = 76f
            if (userPreferences.energyBias == DjEnergyBias.SMOOTH) weaveScore += 14f
            if (userPreferences.energyBias == DjEnergyBias.CLUB) weaveScore += 10f
            if (harmonicGood) weaveScore += 8f
            if (abs(syncDecision.semitoneShift) <= 0.5f) weaveScore += 6f
            if (history.recentStrategies.lastOrNull() == TransitionStrategy.BEATMATCHED_WEAVE) weaveScore -= 10f
            validStrategies.add(ScoredStrategy(TransitionStrategy.BEATMATCHED_WEAVE, weaveScore))

            // Short Phrase Blend (great when vocals are dense, harmonic clash exists, or DYNAMIC bias)
            var shortScore = 72f
            if (userPreferences.energyBias == DjEnergyBias.DYNAMIC) shortScore += 12f
            if (!harmonicGood) shortScore += 10f
            if (outA.vocalScore * inA.vocalScore >= 0.45f) shortScore += 8f
            if (history.recentStrategies.lastOrNull() == TransitionStrategy.SHORT_PHRASE_BLEND) shortScore -= 10f
            validStrategies.add(ScoredStrategy(TransitionStrategy.SHORT_PHRASE_BLEND, shortScore))

            // Echo Out Switch is always valid as an atmospheric option
            var echoScore = 62f
            if (userPreferences.energyBias == DjEnergyBias.SMOOTH) echoScore += 8f
            if (!harmonicGood) echoScore += 8f
            if (history.recentStrategies.lastOrNull() == TransitionStrategy.ECHO_OUT_SWITCH) echoScore -= 12f
            validStrategies.add(ScoredStrategy(TransitionStrategy.ECHO_OUT_SWITCH, echoScore))

            // Impact Drop Slam (valid for CLUB/DYNAMIC when energy rises or contrast desired)
            if (userPreferences.energyBias != DjEnergyBias.SMOOTH) {
                var impactScore = 64f
                if (userPreferences.energyBias == DjEnergyBias.DYNAMIC) impactScore += 14f
                if (energyDelta > 0.10f) impactScore += 8f
                if (history.recentStrategies.lastOrNull() == TransitionStrategy.IMPACT_DROP_SLAM) impactScore -= 16f
                validStrategies.add(ScoredStrategy(TransitionStrategy.IMPACT_DROP_SLAM, impactScore))
            }
        } else {
            // INCOMPATIBLE BPM / PITCH: Beatmatched blends are STRICTLY FORBIDDEN!
            // Only safe non-beatmatched transitions with minimal/zero rhythmic overlap are allowed:
            var echoScore = 84f
            if (userPreferences.energyBias == DjEnergyBias.SMOOTH) echoScore += 12f
            if (history.recentStrategies.lastOrNull() == TransitionStrategy.ECHO_OUT_SWITCH) echoScore -= 10f
            validStrategies.add(ScoredStrategy(TransitionStrategy.ECHO_OUT_SWITCH, echoScore))

            var filterCutScore = 78f
            if (userPreferences.energyBias == DjEnergyBias.SMOOTH) filterCutScore += 8f
            if (outA.sections.any { it.type == SectionType.BREAKDOWN || it.type == SectionType.OUTRO }) filterCutScore += 8f
            if (history.recentStrategies.lastOrNull() == TransitionStrategy.FILTER_LOW_DENSITY_CUT) filterCutScore -= 10f
            validStrategies.add(ScoredStrategy(TransitionStrategy.FILTER_LOW_DENSITY_CUT, filterCutScore))

            var impactScore = 76f
            if (userPreferences.energyBias == DjEnergyBias.DYNAMIC) impactScore += 16f
            if (userPreferences.energyBias == DjEnergyBias.CLUB) impactScore += 6f
            if (userPreferences.energyBias == DjEnergyBias.SMOOTH) impactScore -= 10f
            if (energyDelta > 0.05f) impactScore += 6f
            if (history.recentStrategies.lastOrNull() == TransitionStrategy.IMPACT_DROP_SLAM) impactScore -= 12f
            validStrategies.add(ScoredStrategy(TransitionStrategy.IMPACT_DROP_SLAM, impactScore))
        }

        // Select among top-scoring valid candidates within a tight band for musical variety without incoherence
        val chosenStrategy = pickTopScored(validStrategies, scoreBand = 8.0f, rng = rng).strategy

        // 4. Determine musical duration in beats & ms for chosen strategy
        val durationBeats = when (chosenStrategy) {
            TransitionStrategy.BEATMATCHED_WEAVE -> when (userPreferences.energyBias) {
                DjEnergyBias.SMOOTH -> if (rng.nextFloat() < 0.55f) 24 else 32
                DjEnergyBias.DYNAMIC -> 16
                DjEnergyBias.CLUB -> if (rng.nextFloat() < 0.55f) 16 else 24
            }
            TransitionStrategy.SHORT_PHRASE_BLEND -> 12
            TransitionStrategy.ECHO_OUT_SWITCH -> 8
            TransitionStrategy.FILTER_LOW_DENSITY_CUT -> 8
            TransitionStrategy.IMPACT_DROP_SLAM -> 8
            TransitionStrategy.EMERGENCY_FADE_OUT -> 6
        }

        val rawDurationMs = (durationBeats * msPerBeat).toLong()
        val plannedDurationMs = when (chosenStrategy) {
            TransitionStrategy.BEATMATCHED_WEAVE -> rawDurationMs.coerceIn(6500L, 18000L)
            TransitionStrategy.SHORT_PHRASE_BLEND -> rawDurationMs.coerceIn(4500L, 9500L)
            TransitionStrategy.ECHO_OUT_SWITCH -> rawDurationMs.coerceIn(3200L, 6000L)
            TransitionStrategy.FILTER_LOW_DENSITY_CUT -> rawDurationMs.coerceIn(2800L, 5200L)
            TransitionStrategy.IMPACT_DROP_SLAM -> rawDurationMs.coerceIn(2800L, 5500L)
            TransitionStrategy.EMERGENCY_FADE_OUT -> rawDurationMs.coerceIn(2200L, 4500L)
        }

        // 5. Select optimal (triggerAtMs, incomingEntryMs) window minimizing vocal overlap & respecting remaining time
        val windowSelection = selectOptimalTimingWindow(
            outA = outA,
            inA = inA,
            outDurationMs = dur,
            curPosMs = curPos,
            plannedDurationMs = plannedDurationMs,
            msPerBar = msPerBar,
            strategy = chosenStrategy,
            energyBias = userPreferences.energyBias,
            rng = rng
        )
        val triggerAtMs = windowSelection.triggerAtMs
        val incomingEntryMs = windowSelection.incomingEntryMs
        val overlapVocalProduct = windowSelection.overlapVocalProduct
        val overlapBassProduct = windowSelection.overlapBassProduct

        // 6. Decide vocal stem ducking strictly from REAL interval overlap evidence (never random!)
        val useStemVocalDuck = syncDecision.canSync &&
            chosenStrategy.requiresBeatSync &&
            overlapVocalProduct >= VOCAL_CONFLICT_DUCK_THRESHOLD

        // 7. Score & pick Prep FX and Exit FX (BeatFxType.NONE is a legitimate first-class candidate)
        val useDryImpactCut = chosenStrategy == TransitionStrategy.IMPACT_DROP_SLAM
        val prepFx = selectPrepFx(chosenStrategy, userPreferences.energyBias, history.recentPrepFx, rng)
        val exitFx = selectExitFx(chosenStrategy, userPreferences.energyBias, history.recentExitFx, rng)
        val useBackspinExit = useDryImpactCut && exitFx == BeatFxType.BACKSPIN

        // 8. Compute exact musical target drop-in instant for back-timed impact transitions
        val targetDropInMs = if (useDryImpactCut) {
            val cutDurMs = when {
                useBackspinExit -> 540L
                exitFx == BeatFxType.VINYL_BRAKE -> 680L
                else -> (msPerBeat * 1.5).toLong().coerceIn(600L, 1200L)
            }
            val prepLeadMs = (msPerBeat * 4.0).toLong().coerceIn(1400L, 2600L)
            val rawDrop = triggerAtMs + prepLeadMs + cutDurMs
            snapToNearestPulse(rawDrop, outA.firstBeatMs, msPerBeat)
                .coerceAtLeast(triggerAtMs + cutDurMs + 900L)
                .coerceAtMost((dur - 1200L).coerceAtLeast(triggerAtMs + cutDurMs + 500L))
        } else {
            triggerAtMs
        }

        // 9. Select verified Auxiliary Deck C track (strictly READY, compatible, and pinned by ID)
        val auxSelection = selectAuxiliaryTrack(
            outgoingTrack = outgoingTrack,
            incomingTrack = incomingTrack,
            outEffBpm = refBpm,
            outBpmConfidence = outA.bpmConfidence,
            strategy = chosenStrategy,
            syncDecision = syncDecision,
            auxCandidates = auxCandidates,
            mixesSinceAuxUsed = history.mixesSinceAuxUsed,
            overlapVocalProduct = overlapVocalProduct,
            rng = rng
        )

        val riskLevel = when {
            !syncDecision.canSync && chosenStrategy.requiresBeatSync -> MixRiskLevel.HIGH // unreachable by construction
            !syncDecision.canSync -> MixRiskLevel.MEDIUM
            overlapVocalProduct >= 0.55f || !harmonicGood -> MixRiskLevel.MEDIUM
            else -> MixRiskLevel.LOW
        }

        val handoffMode = when (chosenStrategy) {
            TransitionStrategy.IMPACT_DROP_SLAM -> when {
                useBackspinExit -> "Backspin + Drop"
                exitFx == BeatFxType.VINYL_BRAKE -> "Tape Brake + Drop"
                else -> "Echo Freeze + Drop"
            }
            TransitionStrategy.ECHO_OUT_SWITCH -> "Echo Out seguro"
            TransitionStrategy.FILTER_LOW_DENSITY_CUT -> "Corte filtrado"
            TransitionStrategy.SHORT_PHRASE_BLEND -> if (useStemVocalDuck) "Blend corto + Duck vocal" else "Blend de frase corta"
            TransitionStrategy.BEATMATCHED_WEAVE -> if (useStemVocalDuck) "Mezcla EQ + Duck vocal" else "Mezcla EQ rítmica"
            TransitionStrategy.EMERGENCY_FADE_OUT -> "Salida de emergencia"
        }

        val fxSummary = buildList {
            if (prepFx != BeatFxType.NONE) add(prepFx.shortLabel)
            if (exitFx != BeatFxType.NONE) add(exitFx.shortLabel)
            if (auxSelection.role != AuxDeckRole.STANDBY) add("Aux C: ${auxSelection.role.label}")
        }.joinToString(" • ")

        val selectionReason = buildString {
            append(windowSelection.label)
            append(" • ")
            append(if (syncDecision.canSync) "Sync ${"%+.2f".format(syncDecision.semitoneShift)} st" else "Sin sync forzado")
            if (overlapBassProduct > 0.6f && chosenStrategy.requiresBeatSync) append(" • Bass Swap")
            if (useStemVocalDuck) append(" • Vocal Duck")
        }

        val rationale = "Entra ${windowSelection.label} (${formatTime(triggerAtMs)}) • $handoffMode" +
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
            triggerAtMs = triggerAtMs,
            targetDropInMs = targetDropInMs,
            incomingEntryMs = incomingEntryMs,
            durationBeats = durationBeats,
            plannedDurationMs = plannedDurationMs,
            strategy = chosenStrategy,
            riskLevel = riskLevel,
            syncDecision = syncDecision,
            energyBiasSnapshot = userPreferences.energyBias,
            harmonicFlowSnapshot = userPreferences.harmonicFlowEnabled,
            prepFx = prepFx,
            exitFx = exitFx,
            handoffMode = handoffMode,
            selectionReason = selectionReason,
            auxRole = auxSelection.role,
            auxTrackId = auxSelection.track?.id,
            auxTrackTitle = auxSelection.track?.title ?: "",
            auxAnalysisRevision = auxSelection.track?.analysisRevision ?: 0L,
            useStemVocalDuck = useStemVocalDuck,
            useTempoGlide = false, // Disabled in v3.1.0 while Key Lock is absent
            useDryImpactCut = useDryImpactCut,
            useBackspinExit = useBackspinExit,
            useTeaseStabs = false,
            summaryLine = handoffMode,
            rationale = rationale
        )
    }

    /**
     * Validates whether an existing [plan] is still valid under current track revisions, playback
     * position, effective BPM, user preferences, and queue state (Phase 1.4).
     */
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
        if (plan.energyBiasSnapshot != userPreferences.energyBias ||
            plan.harmonicFlowSnapshot != userPreferences.harmonicFlowEnabled
        ) {
            return PlanValidationResult.Invalid("Cambiaron las preferencias del Auto-DJ")
        }

        // Check effective BPM drift
        val currentEffBpm = playbackContext.outgoingEffectiveBpm ?: outgoingTrack.bpmOrNull
        if (plan.outgoingEffectiveBpm != null && currentEffBpm != null &&
            abs(currentEffBpm - plan.outgoingEffectiveBpm) > BPM_DRIFT_INVALIDATION_THRESHOLD
        ) {
            return PlanValidationResult.Invalid("Cambió significativamente el tempo efectivo")
        }
        if ((plan.outgoingEffectiveBpm == null) != (currentEffBpm == null)) {
            return PlanValidationResult.Invalid("Disponibilidad de BPM cambió")
        }

        // Check if manual seek / hot cue moved playhead past the trigger window
        if (playbackContext.outgoingPositionMs > plan.triggerAtMs + PLAN_EXPIRY_GRACE_MS) {
            return PlanValidationResult.Invalid("Ventana de transición expirada (seek o hot cue posterior)")
        }

        // Re-check hard sync invariant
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

        // Check sufficient remaining duration when trigger approaches
        val remainingFromTrigger = (playbackContext.outgoingDurationMs - plan.triggerAtMs).coerceAtLeast(0L)
        if (remainingFromTrigger < (plan.plannedDurationMs * 0.65).toLong() &&
            plan.strategy != TransitionStrategy.EMERGENCY_FADE_OUT
        ) {
            return PlanValidationResult.Invalid("Tiempo restante insuficiente para la duración prevista")
        }

        // Validate auxiliary Deck C if planned — degrades gracefully instead of invalidating A->B!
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

    private data class ScoredStrategy(val strategy: TransitionStrategy, val score: Float)
    private data class ScoredFx(val fx: BeatFxType, val score: Float)
    private data class TimingCandidate(
        val label: String,
        val triggerAtMs: Long,
        val incomingEntryMs: Long,
        val overlapVocalProduct: Float,
        val overlapBassProduct: Float,
        val score: Float
    )
    private data class AuxSelection(val track: TrackInfo?, val role: AuxDeckRole)

    private fun selectOptimalTimingWindow(
        outA: com.auradj.ai.model.MusicalAnalysis,
        inA: com.auradj.ai.model.MusicalAnalysis,
        outDurationMs: Long,
        curPosMs: Long,
        plannedDurationMs: Long,
        msPerBar: Double,
        strategy: TransitionStrategy,
        energyBias: DjEnergyBias,
        rng: Random
    ): TimingCandidate {
        val earliestTrigger = (curPosMs + 4000L).coerceAtMost((outDurationMs - plannedDurationMs - 800L).coerceAtLeast(curPosMs + 500L))
        val latestTrigger = (outDurationMs - plannedDurationMs - 800L).coerceAtLeast(earliestTrigger)

        val outPoints = buildList {
            val breakdown = outA.breakdownMs.coerceIn(earliestTrigger, latestTrigger)
            add("en la calma" to breakdown)
            val preCalma = (outA.breakdownMs - (msPerBar * 2).toLong()).coerceIn(earliestTrigger, latestTrigger)
            add("antes de la calma" to preCalma)
            val outro = (outA.mixOutMs - (msPerBar * 1).toLong()).coerceIn(earliestTrigger, latestTrigger)
            add("en el cierre" to outro)
            val midDrop = (outA.dropMs + (msPerBar * 4).toLong()).coerceIn(earliestTrigger, latestTrigger)
            add("mitad del tema" to midDrop)
            // Also include any explicit low-vocal section after current position
            outA.sections
                .filter { it.startMs in earliestTrigger..latestTrigger && it.vocalDensity < 0.40f }
                .minByOrNull { it.vocalDensity }
                ?.let { add("en tramo instrumental" to it.startMs) }
        }.distinctBy { (it.second / 2000L) }

        val inPoints = buildList {
            if (strategy == TransitionStrategy.IMPACT_DROP_SLAM) {
                add(inA.dropMs)
                add(inA.grooveLoopMs)
            } else {
                add(inA.mixInMs)
                add(inA.grooveLoopMs)
                inA.sections.firstOrNull { it.vocalDensity < 0.35f }?.let { add(it.startMs) }
                if (energyBias == DjEnergyBias.DYNAMIC) add(inA.dropMs)
            }
        }.distinct()

        val candidates = ArrayList<TimingCandidate>()
        for ((label, trigMs) in outPoints) {
            val outEnd = (trigMs + plannedDurationMs).coerceAtMost(outDurationMs)
            val outVoc = outA.vocalDensityInRange(trigMs, outEnd)
            val outBass = outA.bassDensityInRange(trigMs, outEnd)
            val outEnergy = outA.energyInRange(trigMs, outEnd)

            for (inEntry in inPoints) {
                val inVoc = inA.vocalDensityInRange(inEntry, inEntry + plannedDurationMs)
                val inBass = inA.bassDensityInRange(inEntry, inEntry + plannedDurationMs)
                val overlapVocal = (outVoc * inVoc).coerceIn(0f, 1f)
                val overlapBass = (outBass * inBass).coerceIn(0f, 1f)

                var score = 100f
                // Strongly prefer avoiding simultaneous vocal clash via timing BEFORE resorting to M/S filters!
                score -= overlapVocal * 52f

                // Strategy-specific musical preferences
                when (strategy) {
                    TransitionStrategy.FILTER_LOW_DENSITY_CUT, TransitionStrategy.ECHO_OUT_SWITCH -> {
                        // Prefer low-density / breakdown / outro windows for non-synced handoffs
                        score += (1f - outBass) * 20f
                        score += (1f - outEnergy) * 12f
                    }
                    TransitionStrategy.IMPACT_DROP_SLAM -> {
                        if (inEntry == inA.dropMs) score += 16f
                        if (label == "antes de la calma" || label == "mitad del tema") score += 10f
                    }
                    else -> {
                        if (energyBias == DjEnergyBias.SMOOTH && (label == "en el cierre" || label == "en la calma")) score += 10f
                        if (energyBias == DjEnergyBias.DYNAMIC && label == "mitad del tema") score += 8f
                    }
                }
                // Avoid triggering too early (<25% of song) unless forced by curPos
                if (outDurationMs > 30_000L && trigMs < (outDurationMs * 0.25).toLong()) {
                    score -= 18f
                }

                candidates.add(TimingCandidate(label, trigMs, inEntry, overlapVocal, overlapBass, score))
            }
        }

        val sorted = candidates.sortedByDescending { it.score }
        val topScore = sorted.first().score
        val topBand = sorted.filter { it.score >= topScore - 5.0f }
        return topBand[rng.nextInt(topBand.size)]
    }

    private fun selectPrepFx(
        strategy: TransitionStrategy,
        bias: DjEnergyBias,
        recentPrep: List<BeatFxType>,
        rng: Random
    ): BeatFxType {
        val pool = when (strategy) {
            TransitionStrategy.IMPACT_DROP_SLAM -> listOf(
                ScoredFx(BeatFxType.NOISE_RISER, 82f),
                ScoredFx(BeatFxType.RADIO_BANDPASS, 76f),
                ScoredFx(BeatFxType.ROLL_1_8, 74f),
                ScoredFx(BeatFxType.NONE, 72f)
            )
            TransitionStrategy.ECHO_OUT_SWITCH, TransitionStrategy.FILTER_LOW_DENSITY_CUT -> listOf(
                ScoredFx(BeatFxType.NONE, 88f),
                ScoredFx(BeatFxType.PHASER, 72f),
                ScoredFx(BeatFxType.SHIMMER_VERB, 76f)
            )
            TransitionStrategy.EMERGENCY_FADE_OUT -> listOf(ScoredFx(BeatFxType.NONE, 100f))
            else -> when (bias) {
                DjEnergyBias.SMOOTH -> listOf(
                    ScoredFx(BeatFxType.NONE, 88f),
                    ScoredFx(BeatFxType.SHIMMER_VERB, 78f),
                    ScoredFx(BeatFxType.PHASER, 74f)
                )
                DjEnergyBias.CLUB -> listOf(
                    ScoredFx(BeatFxType.NONE, 84f),
                    ScoredFx(BeatFxType.PHASER, 76f),
                    ScoredFx(BeatFxType.PING_PONG, 75f),
                    ScoredFx(BeatFxType.FLANGER, 70f),
                    ScoredFx(BeatFxType.RADIO_BANDPASS, 68f)
                )
                DjEnergyBias.DYNAMIC -> listOf(
                    ScoredFx(BeatFxType.NONE, 78f),
                    ScoredFx(BeatFxType.RADIO_BANDPASS, 78f),
                    ScoredFx(BeatFxType.TRANCE_GATE, 74f),
                    ScoredFx(BeatFxType.FLANGER, 74f),
                    ScoredFx(BeatFxType.PING_PONG, 75f)
                )
            }
        }.map { cand ->
            val penalty = if (cand.fx != BeatFxType.NONE && cand.fx in recentPrep) 14f else 0f
            cand.copy(score = cand.score - penalty)
        }
        return pickTopScoredFx(pool, scoreBand = 8.0f, rng = rng)
    }

    private fun selectExitFx(
        strategy: TransitionStrategy,
        bias: DjEnergyBias,
        recentExit: List<BeatFxType>,
        rng: Random
    ): BeatFxType {
        val pool = when (strategy) {
            TransitionStrategy.IMPACT_DROP_SLAM -> listOf(
                ScoredFx(BeatFxType.ECHO_SLAM, 86f),
                ScoredFx(BeatFxType.BACKSPIN, if (bias == DjEnergyBias.DYNAMIC) 84f else 78f),
                ScoredFx(BeatFxType.VINYL_BRAKE, 78f)
            )
            TransitionStrategy.ECHO_OUT_SWITCH -> listOf(
                ScoredFx(BeatFxType.ECHO, 88f),
                ScoredFx(BeatFxType.PING_PONG, 82f),
                ScoredFx(BeatFxType.REVERB, 78f)
            )
            TransitionStrategy.FILTER_LOW_DENSITY_CUT -> listOf(
                ScoredFx(BeatFxType.NONE, 84f),
                ScoredFx(BeatFxType.REVERB, 82f),
                ScoredFx(BeatFxType.ECHO, 80f)
            )
            TransitionStrategy.EMERGENCY_FADE_OUT -> listOf(ScoredFx(BeatFxType.ECHO, 90f))
            else -> listOf(
                ScoredFx(BeatFxType.NONE, 84f),
                ScoredFx(BeatFxType.ECHO, 82f),
                ScoredFx(BeatFxType.REVERB, 78f),
                ScoredFx(BeatFxType.SHIMMER_VERB, 76f),
                ScoredFx(BeatFxType.PING_PONG, 76f)
            )
        }.map { cand ->
            val penalty = if (cand.fx != BeatFxType.NONE && cand.fx in recentExit) 14f else 0f
            cand.copy(score = cand.score - penalty)
        }
        return pickTopScoredFx(pool, scoreBand = 8.0f, rng = rng)
    }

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
        rng: Random
    ): AuxSelection {
        // Deck C auxiliary only participates in synced weaves when cooldown elapsed & clean candidates exist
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

        // Score candidates: prefer strong bass/groove and harmonic affinity
        val bestAux = validAux.maxByOrNull { cand ->
            val compat = TrackAnalyzer.computeMixCompatibility(outgoingTrack, cand)?.score ?: 0
            val grooveCleanliness = ((1f - (cand.analysis?.vocalScore ?: 0.5f)) * 20f).roundToInt()
            compat + grooveCleanliness
        } ?: return AuxSelection(null, AuxDeckRole.STANDBY)

        // Engage Aux Deck C organically (~35% when conditions are ideal)
        if (rng.nextFloat() >= 0.35f) return AuxSelection(null, AuxDeckRole.STANDBY)

        val role = when {
            overlapVocalProduct < 0.25f && (bestAux.analysis?.vocalScore ?: 0f) >= 0.65f && rng.nextFloat() < 0.35f ->
                AuxDeckRole.VOCAL_TEASE
            rng.nextFloat() < 0.65f -> AuxDeckRole.PERCUSSIVE_BRIDGE
            else -> AuxDeckRole.TENSION_LOOP
        }
        return AuxSelection(bestAux, role)
    }

    private fun pickTopScored(items: List<ScoredStrategy>, scoreBand: Float, rng: Random): ScoredStrategy {
        val sorted = items.sortedByDescending { it.score }
        val maxScore = sorted.first().score
        val band = sorted.filter { it.score >= maxScore - scoreBand }
        return band[rng.nextInt(band.size)]
    }

    private fun pickTopScoredFx(items: List<ScoredFx>, scoreBand: Float, rng: Random): BeatFxType {
        val sorted = items.sortedByDescending { it.score }
        val maxScore = sorted.first().score
        val band = sorted.filter { it.score >= maxScore - scoreBand }
        return band[rng.nextInt(band.size)].fx
    }

    private fun snapToNearestPulse(targetMs: Long, firstBeatMs: Long, msPerBeat: Double): Long {
        if (msPerBeat <= 0.0) return targetMs
        val rel = (targetMs - firstBeatMs).toDouble()
        val nearestBeat = kotlin.math.round(rel / msPerBeat)
        return (firstBeatMs + nearestBeat * msPerBeat).toLong().coerceAtLeast(0L)
    }

    private fun formatTime(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(s / 60, s % 60)
    }
}
