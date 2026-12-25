package com.auradj.ai.ai

import com.auradj.ai.audio.MixCompatibility
import com.auradj.ai.audio.SyncPolicy
import com.auradj.ai.model.ActiveQuickAction
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.HighlightType
import com.auradj.ai.model.MixPacing
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.MusicalHighlight
import com.auradj.ai.model.QuickActionType
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SessionStylePreferences
import com.auradj.ai.model.SyncDecision
import com.auradj.ai.model.TransitionStrategy
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.random.Random

/**
 * Dynamic play-duration target window expressed in REAL audible played milliseconds
 * (excluding pauses, preloads, and skipped track intro before entry point).
 */
data class DynamicPacingWindow(
    val minPlayMs: Long,
    val preferredMinMs: Long,
    val preferredMaxMs: Long,
    val maxPlayMs: Long,
    val maxGraceExtensionMs: Long
)

data class TimingDecision(
    val triggerAtMs: Long,
    val incomingEntryMs: Long,
    val strategy: TransitionStrategy,
    val durationBeats: Int,
    val plannedDurationMs: Long,
    val prepFx: BeatFxType,
    val exitFx: BeatFxType,
    val useStemVocalDuck: Boolean,
    val opportunityLabel: String,
    val musicalReason: String,
    val overlapVocalProduct: Float,
    val overlapBassProduct: Float,
    val targetPlayedDurationMs: Long,
    val extendedReason: String?,
    val extensionCount: Int,
    val quickActionNotice: String? = null
)

/**
 * Joint adaptive timing & transition decision engine (Modules 2, 4, 5, 6).
 *
 * Jointly optimizes `(outgoingExit, incomingEntry, transitionStrategy, transitionDuration, effects)`
 * using real audible played duration, structural highlights, repetition, vocal intervals,
 * Key-Lock-aware pitch-shift sensitivity, progressive prolongation penalty, and a limited
 * good-enough planning horizon.
 */
object AdaptiveMixTimingEngine {

    private val flashyEffects = setOf(
        BeatFxType.BACKSPIN,
        BeatFxType.VINYL_BRAKE,
        BeatFxType.NOISE_RISER,
        BeatFxType.LOFI_CRUSH,
        BeatFxType.ECHO_SLAM
    )

    private data class ExitOpportunity(
        val triggerAtMs: Long,
        val label: String,
        val musicalQuality: Float,
        val isPostHighlight: Boolean = false,
        val isPostSecondHighlight: Boolean = false,
        val isPostRepetitive: Boolean = false,
        val isVocalPauseOrInstrumental: Boolean = false,
        val isBeforeEnergyDrop: Boolean = false,
        val isOutro: Boolean = false
    )

    private data class JointCandidate(
        val exit: ExitOpportunity,
        val incomingEntryMs: Long,
        val strategy: TransitionStrategy,
        val durationBeats: Int,
        val plannedDurationMs: Long,
        val overlapVocal: Float,
        val overlapBass: Float,
        val projectedPlayedMs: Long,
        val extendedReason: String?,
        val totalScore: Float
    )

    /**
     * Computes a safe, track-length-aware target duration window in REAL audible played ms.
     * Never throws invalid range errors on short tracks or late entry positions.
     */
    fun computeDynamicPacingWindow(
        style: SessionStylePreferences,
        audiblePlayedMs: Long,
        remainingAudioMs: Long,
        outAnalysis: MusicalAnalysis,
        recentPlayedDurationsMs: List<Long>,
        quickAction: ActiveQuickAction?
    ): DynamicPacingWindow {
        val minReserveForMixMs = 3500L
        val maxPossiblePlayedMs = (audiblePlayedMs + (remainingAudioMs - minReserveForMixMs).coerceAtLeast(1500L))
            .coerceAtLeast(audiblePlayedMs + 1500L)

        val effectivePacing = if (quickAction?.type == QuickActionType.LET_FINISH) {
            MixPacing.FULL_TRACK
        } else {
            style.pacing
        }

        val (rawMinSec, rawPrefMinSec, rawPrefMaxSec, rawMaxSec) = when (effectivePacing) {
            MixPacing.TURBO -> Quad(30, 35, 52, 60)
            MixPacing.PARTY -> Quad(55, 65, 92, 105)
            MixPacing.CLUB -> Quad(75, 90, 130, 150)
            MixPacing.ADAPTIVE -> {
                // Adaptive central preference: 80..120s, shifted musically by structure & session pacing history
                val avgRecentSec = if (recentPlayedDurationsMs.isNotEmpty()) {
                    recentPlayedDurationsMs.takeLast(3).average() / 1000.0
                } else 95.0
                val highRepetition = outAnalysis.repetitionScoreGlobal > 0.62f
                val richHighlights = outAnalysis.highlights.count { it.type.isPrimaryHighlight && it.confidence >= 0.42f } >= 2
                val shiftSec = when {
                    highRepetition && avgRecentSec > 105.0 -> -14
                    highRepetition -> -8
                    richHighlights && avgRecentSec < 85.0 -> +12
                    avgRecentSec > 125.0 -> -10
                    else -> 0
                }
                Quad(45, (80 + shiftSec).coerceIn(55, 105), (120 + shiftSec).coerceIn(90, 145), 180)
            }
            MixPacing.RELAXED -> Quad(120, 140, 200, 240)
            MixPacing.FULL_TRACK -> {
                val totalUsableSec = (maxPossiblePlayedMs / 1000L).toInt().coerceAtLeast(15)
                val fullMin = (totalUsableSec * 0.72).toInt().coerceAtLeast(15)
                val fullPrefMin = (totalUsableSec * 0.80).toInt().coerceAtLeast(fullMin)
                val fullPrefMax = (totalUsableSec * 0.92).toInt().coerceAtLeast(fullPrefMin)
                Quad(fullMin, fullPrefMin, fullPrefMax, totalUsableSec)
            }
            MixPacing.CUSTOM -> {
                val cMin = style.safeCustomMinSec
                val cMax = style.safeCustomMaxSec
                val span = (cMax - cMin).coerceAtLeast(10)
                Quad(cMin, cMin + (span * 0.20).toInt(), cMax - (span * 0.15).toInt(), cMax)
            }
        }

        val oneTimeExtensionMs = if (quickAction?.type == QuickActionType.LET_PLAY_MORE) {
            quickAction.extraExtensionMs.coerceIn(0L, 35_000L)
        } else 0L

        // Dynamically scale down for short songs (e.g., 45s or 90s) or late entry positions so bounds are always valid
        val rawMaxMs = rawMaxSec * 1000L + oneTimeExtensionMs
        val scale = if (maxPossiblePlayedMs < rawMaxMs && effectivePacing != MixPacing.FULL_TRACK) {
            (maxPossiblePlayedMs.toDouble() / rawMaxMs.toDouble()).coerceIn(0.30, 1.0)
        } else 1.0

        val safeMax = min(maxPossiblePlayedMs, (rawMaxMs * scale).toLong()).coerceAtLeast(audiblePlayedMs + 2000L)
        val safeMin = min((rawMinSec * 1000L * scale).toLong() + oneTimeExtensionMs, (safeMax * 0.70).toLong())
            .coerceAtLeast(min(12_000L, safeMax - 2000L).coerceAtLeast(2000L))
        val safePrefMin = ((rawPrefMinSec * 1000L * scale).toLong() + oneTimeExtensionMs).coerceIn(safeMin, safeMax)
        val safePrefMax = ((rawPrefMaxSec * 1000L * scale).toLong() + oneTimeExtensionMs).coerceIn(safePrefMin, safeMax)
        val graceMs = when (effectivePacing) {
            MixPacing.TURBO -> 8_000L
            MixPacing.PARTY -> 12_000L
            MixPacing.FULL_TRACK -> 6_000L
            else -> 15_000L
        }

        return DynamicPacingWindow(
            minPlayMs = safeMin,
            preferredMinMs = safePrefMin,
            preferredMaxMs = safePrefMax,
            maxPlayMs = safeMax,
            maxGraceExtensionMs = graceMs
        )
    }

    /**
     * Jointly selects `(outgoingExit, incomingEntry, transitionStrategy, duration, effects)`.
     */
    fun selectOptimalMix(
        outA: MusicalAnalysis,
        inA: MusicalAnalysis,
        outDurationMs: Long,
        ctx: PlaybackContext,
        style: SessionStylePreferences,
        syncDecision: SyncDecision,
        compatibility: MixCompatibility?,
        history: PlannerHistory,
        rng: Random
    ): TimingDecision {
        val curPos = ctx.outgoingPositionMs.coerceAtLeast(0L)
        val audiblePlayed = ctx.audiblePlayedMs.coerceAtLeast(0L)
        val remainingMs = (outDurationMs - curPos).coerceAtLeast(0L)
        val refBpm = (ctx.outgoingEffectiveBpm ?: outA.bpm).coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)
        val msPerBeat = 60000.0 / refBpm
        val msPerBar = msPerBeat * 4.0

        val window = computeDynamicPacingWindow(
            style = style,
            audiblePlayedMs = audiblePlayed,
            remainingAudioMs = remainingMs,
            outAnalysis = outA,
            recentPlayedDurationsMs = ctx.recentPlayedDurationsMs,
            quickAction = ctx.activeQuickAction
        )

        // 1. Build allowed strategy candidates (HARD invariant: beatmatched ONLY when syncDecision.canSync!)
        val allowedStrategies = buildAllowedStrategies(syncDecision, style, remainingMs)

        // 2. Generate rich multi-zone exit opportunities across the song
        val (exits, quickNotice) = generateExitOpportunities(
            outA = outA,
            outDurationMs = outDurationMs,
            curPosMs = curPos,
            audiblePlayedMs = audiblePlayed,
            window = window,
            msPerBar = msPerBar,
            msPerBeat = msPerBeat,
            quickAction = ctx.activeQuickAction
        )

        // 3. Build incoming entry candidates
        val inEntries = buildIncomingEntryCandidates(inA, style)

        // 4. Key-Lock-aware harmonic reliability (do NOT fake harmonic match when pitch shifted!)
        val rawHarmonicScore = compatibility?.harmonicScore ?: 70
        val absSemitones = abs(syncDecision.semitoneShift)
        val pitchIntegrity = (1.0f - absSemitones * 0.85f).coerceIn(0.15f, 1.0f)
        val effectiveHarmonicScore = 70f + (rawHarmonicScore - 70f) * pitchIntegrity

        val confidentHighlights = outA.highlights.filter { it.type.isPrimaryHighlight && it.confidence >= 0.40f }
        val repetitiveSections = outA.highlights.filter { it.type == HighlightType.REPETITIVE_SECTION && it.confidence >= 0.35f }
        val earliestReasonableExitMs = exits
            .filter { audiblePlayed + (it.triggerAtMs - curPos) >= window.preferredMinMs - 6000L }
            .minOfOrNull { it.triggerAtMs }
            ?: exits.minOf { it.triggerAtMs }

        // 5. Joint evaluation of all (exit, incomingEntry, strategy) tuples
        val scored = ArrayList<JointCandidate>(exits.size * inEntries.size * allowedStrategies.size)

        for (strategy in allowedStrategies) {
            val (durBeats, rawDurMs) = computeStrategyDuration(strategy, style, msPerBeat, remainingMs, absSemitones)
            for (exit in exits) {
                val availAfterExit = (outDurationMs - exit.triggerAtMs).coerceAtLeast(0L)
                if (availAfterExit < 1800L) continue
                val effectiveDurMs = min(rawDurMs, (availAfterExit - 400L).coerceAtLeast(1800L))
                val projectedPlayedMs = audiblePlayed + (exit.triggerAtMs - curPos).coerceAtLeast(0L)

                val outEnd = (exit.triggerAtMs + effectiveDurMs).coerceAtMost(outDurationMs)
                val outVoc = outA.vocalDensityInRange(exit.triggerAtMs, outEnd)
                val outBass = outA.bassDensityInRange(exit.triggerAtMs, outEnd)
                val outEnergy = outA.energyInRange(exit.triggerAtMs, outEnd)

                for (inEntry in inEntries) {
                    val inVoc = inA.vocalDensityInRange(inEntry, inEntry + effectiveDurMs)
                    val inBass = inA.bassDensityInRange(inEntry, inEntry + effectiveDurMs)
                    val inEnergy = inA.energyInRange(inEntry, inEntry + effectiveDurMs)

                    val overlapVocal = (outVoc * inVoc).coerceIn(0f, 1f)
                    val overlapBass = (outBass * inBass).coerceIn(0f, 1f)

                    var score = 100f
                    var extendedReason: String? = null

                    // A. Exit & entry musical quality
                    score += exit.musicalQuality
                    if (inEntry == inA.mixInMs) score += 6f
                    if (inEntry == inA.grooveLoopMs) score += 5f
                    if (strategy == TransitionStrategy.IMPACT_DROP_SLAM && inEntry == inA.dropMs) score += 12f
                    if (strategy != TransitionStrategy.IMPACT_DROP_SLAM && inEntry == inA.dropMs && style.preferSmoothMixes) score -= 6f

                    // B. Strategy smoothness, pacing decoupling & Key-Lock pitch-shift sensitivity (Module 6)
                    score += scoreStrategyFit(
                        strategy = strategy,
                        syncDecision = syncDecision,
                        effectiveHarmonicScore = effectiveHarmonicScore,
                        absSemitones = absSemitones,
                        outBass = outBass,
                        outEnergy = outEnergy,
                        inEnergy = inEnergy,
                        style = style,
                        history = history
                    )

                    // C. Vocal & bass clash avoidance
                    val vocalWeight = if (style.avoidVocalOverlap) 54f else 24f
                    score -= overlapVocal * vocalWeight
                    if (!strategy.requiresBeatSync) {
                        score += (1f - outBass) * 14f // non-synced cuts sound cleaner in low-bass windows
                    } else if (overlapBass > 0.70f && strategy == TransitionStrategy.BEATMATCHED_WEAVE) {
                        score += 4f // Bass Swap handles synced bass cleanly
                    }

                    // D. Energy continuity
                    val energyJump = abs(inEnergy - outEnergy)
                    score -= energyJump * (if (style.preferSmoothMixes) 10f else 4f)

                    // E. Adaptive Pacing + Progressive Prolongation Penalty (Modules 2 & 4)
                    val isQuickOverride = ctx.activeQuickAction?.type in setOf(
                        QuickActionType.MIX_SOON, QuickActionType.MIX_NOW, QuickActionType.AFTER_CHORUS
                    )
                    if (!isQuickOverride) {
                        when {
                            projectedPlayedMs < window.minPlayMs -> {
                                val shortSec = (window.minPlayMs - projectedPlayedMs) / 1000f
                                score -= 28f + shortSec * 1.4f
                            }
                            projectedPlayedMs in window.preferredMinMs..window.preferredMaxMs -> {
                                score += 20f
                            }
                            projectedPlayedMs < window.preferredMinMs -> {
                                // Between minPlay and preferredMin: gently viable if musical opportunity is great
                                val distSec = (window.preferredMinMs - projectedPlayedMs) / 1000f
                                score += (12f - distSec * 0.35f).coerceAtLeast(2f)
                            }
                            projectedPlayedMs <= window.maxPlayMs -> {
                                // Past preferredMax: progressive prolongation penalty
                                val overSec = (projectedPlayedMs - window.preferredMaxMs) / 1000f
                                score -= overSec * 0.65f
                            }
                            else -> {
                                // Beyond maxPlayMs: steep prolongation penalty; allow bounded grace only if needed
                                val excessMs = projectedPlayedMs - window.maxPlayMs
                                val excessSec = excessMs / 1000f
                                val withinBoundedGrace = ctx.existingExtensionCount == 0 && excessMs <= window.maxGraceExtensionMs
                                if (withinBoundedGrace && (exit.isPostHighlight || exit.isVocalPauseOrInstrumental)) {
                                    score -= 8f + excessSec * 1.1f
                                    extendedReason = "Extensión breve (${excessSec.toInt()}s) para cerrar frase/destacado"
                                } else {
                                    score -= 32f + excessSec * 2.2f
                                    extendedReason = "Ventana segura excede máximo (${excessSec.toInt()}s)"
                                }
                            }
                        }

                        // F. Good-Enough Limited-Horizon Rule (Module 4):
                        // Once past preferredMinMs, waiting 60s for a tiny gain is strongly penalized
                        if (style.pacing != MixPacing.FULL_TRACK && projectedPlayedMs >= window.preferredMinMs - 5000L) {
                            val waitPastEarliestSec = ((exit.triggerAtMs - earliestReasonableExitMs).coerceAtLeast(0L)) / 1000f
                            score -= waitPastEarliestSec * 0.42f
                        }

                        // Penalize waiting all the way to outro when not in FULL_TRACK / RELAXED
                        if (exit.isOutro && style.pacing !in setOf(MixPacing.FULL_TRACK, MixPacing.RELAXED)) {
                            score -= 14f
                        }
                    }

                    // G. Highlight Protection & Repetition Intelligence (Module 5)
                    if (style.protectHighlights && confidentHighlights.isNotEmpty() &&
                        ctx.activeQuickAction?.type != QuickActionType.MIX_NOW
                    ) {
                        // Never cut through the middle of a confident chorus/hook!
                        val cutsMidHighlight = confidentHighlights.any { h ->
                            h.durationMs >= 6000L && exit.triggerAtMs > (h.startMs + 2200L) && exit.triggerAtMs < (h.endMs - 2000L)
                        }
                        if (cutsMidHighlight) {
                            score -= 40f
                        }

                        // Reward letting at least one highlight complete before exiting
                        val completedBeforeExit = confidentHighlights.count { it.endMs <= exit.triggerAtMs + 2500L }
                        val firstHighlightEnd = confidentHighlights.minOf { it.endMs }
                        if (completedBeforeExit >= 1) {
                            score += 14f
                            if (exit.isPostHighlight) score += 10f
                        } else if (firstHighlightEnd <= curPos + (window.maxPlayMs - audiblePlayed) + window.maxGraceExtensionMs) {
                            score -= 22f
                        }

                        // Avoid 3rd unnecessary repetition: reward exiting before/at repetitive section
                        val entersRepetitive = repetitiveSections.any { exit.triggerAtMs >= it.startMs - 4000L }
                        if (exit.isPostRepetitive || (completedBeforeExit >= 1 && entersRepetitive)) {
                            score += 12f
                        }
                    }

                    // Slight bonus for instrumental/vocal pause when vocal avoidance is enabled
                    if (style.avoidVocalOverlap && exit.isVocalPauseOrInstrumental) {
                        score += 10f
                    }

                    scored.add(
                        JointCandidate(
                            exit = exit,
                            incomingEntryMs = inEntry,
                            strategy = strategy,
                            durationBeats = durBeats,
                            plannedDurationMs = effectiveDurMs,
                            overlapVocal = overlapVocal,
                            overlapBass = overlapBass,
                            projectedPlayedMs = projectedPlayedMs,
                            extendedReason = extendedReason,
                            totalScore = score
                        )
                    )
                }
            }
        }

        // Select among top-scoring valid candidates; creativity (0..100) scales the exploration band!
        val sorted = scored.sortedByDescending { it.totalScore }
        val topScore = sorted.first().totalScore
        val creativityBand = 2.0f + (style.safeCreativity / 100f) * 9.0f // 2..11 pts
        val finalists = sorted.filter { it.totalScore >= topScore - creativityBand }.take(6)
        val chosen = finalists[rng.nextInt(finalists.size)]

        // Stem vocal ducking ONLY on genuine unavoidable vocal clash in synced blends (never random!)
        val useStemVocalDuck = syncDecision.canSync &&
            chosen.strategy.requiresBeatSync &&
            style.avoidVocalOverlap &&
            chosen.overlapVocal >= MixPlanner.VOCAL_CONFLICT_DUCK_THRESHOLD

        // FX selection respecting fxIntensity (0..100), preferSmoothMixes, and flashy-FX cooldowns
        val (prepFx, exitFx) = selectEffects(chosen.strategy, style, history, rng)

        val nextExtCount = if (chosen.extendedReason != null) ctx.existingExtensionCount + 1 else ctx.existingExtensionCount
        val musicalReason = buildMusicalReason(chosen, syncDecision, useStemVocalDuck, style, quickNotice)

        return TimingDecision(
            triggerAtMs = chosen.exit.triggerAtMs,
            incomingEntryMs = chosen.incomingEntryMs,
            strategy = chosen.strategy,
            durationBeats = chosen.durationBeats,
            plannedDurationMs = chosen.plannedDurationMs,
            prepFx = prepFx,
            exitFx = exitFx,
            useStemVocalDuck = useStemVocalDuck,
            opportunityLabel = chosen.exit.label,
            musicalReason = musicalReason,
            overlapVocalProduct = chosen.overlapVocal,
            overlapBassProduct = chosen.overlapBass,
            targetPlayedDurationMs = chosen.projectedPlayedMs,
            extendedReason = chosen.extendedReason,
            extensionCount = nextExtCount,
            quickActionNotice = quickNotice
        )
    }

    private fun buildAllowedStrategies(
        syncDecision: SyncDecision,
        style: SessionStylePreferences,
        remainingMs: Long
    ): List<TransitionStrategy> {
        if (remainingMs < 7500L) {
            return listOf(TransitionStrategy.ECHO_OUT_SWITCH, TransitionStrategy.EMERGENCY_FADE_OUT)
        }
        return if (syncDecision.canSync) {
            buildList {
                add(TransitionStrategy.BEATMATCHED_WEAVE)
                add(TransitionStrategy.SHORT_PHRASE_BLEND)
                add(TransitionStrategy.ECHO_OUT_SWITCH)
                if (!style.preferSmoothMixes || style.safeFxIntensity >= 55) {
                    add(TransitionStrategy.IMPACT_DROP_SLAM)
                }
            }
        } else {
            // HARD INVARIANT (Phase 1.5 & Module 6): NEVER allow beatmatched blend when !canSync!
            listOf(
                TransitionStrategy.ECHO_OUT_SWITCH,
                TransitionStrategy.FILTER_LOW_DENSITY_CUT,
                TransitionStrategy.IMPACT_DROP_SLAM
            )
        }
    }

    private fun computeStrategyDuration(
        strategy: TransitionStrategy,
        style: SessionStylePreferences,
        msPerBeat: Double,
        remainingMs: Long,
        absSemitones: Float
    ): Pair<Int, Long> {
        val beats = when (strategy) {
            TransitionStrategy.BEATMATCHED_WEAVE -> when {
                absSemitones >= 0.55f -> 12 // Keep pitch-shifted overlap tighter to protect musicality
                style.pacing == MixPacing.TURBO -> 12
                style.preferSmoothMixes -> 16
                else -> 16
            }
            TransitionStrategy.SHORT_PHRASE_BLEND -> 8
            TransitionStrategy.ECHO_OUT_SWITCH -> 8
            TransitionStrategy.FILTER_LOW_DENSITY_CUT -> 6
            TransitionStrategy.IMPACT_DROP_SLAM -> 8
            TransitionStrategy.EMERGENCY_FADE_OUT -> 6
        }
        val rawMs = (beats * msPerBeat).toLong()
        val clampedMs = when (strategy) {
            TransitionStrategy.BEATMATCHED_WEAVE -> rawMs.coerceIn(5500L, 14000L)
            TransitionStrategy.SHORT_PHRASE_BLEND -> rawMs.coerceIn(3800L, 7500L)
            TransitionStrategy.ECHO_OUT_SWITCH -> rawMs.coerceIn(3000L, 5500L)
            TransitionStrategy.FILTER_LOW_DENSITY_CUT -> rawMs.coerceIn(2600L, 4800L)
            TransitionStrategy.IMPACT_DROP_SLAM -> rawMs.coerceIn(2800L, 5200L)
            TransitionStrategy.EMERGENCY_FADE_OUT -> rawMs.coerceIn(2200L, 4000L)
        }
        val safeMs = min(clampedMs, (remainingMs - 600L).coerceAtLeast(1800L))
        return beats to safeMs
    }

    private fun generateExitOpportunities(
        outA: MusicalAnalysis,
        outDurationMs: Long,
        curPosMs: Long,
        audiblePlayedMs: Long,
        window: DynamicPacingWindow,
        msPerBar: Double,
        msPerBeat: Double,
        quickAction: ActiveQuickAction?
    ): Pair<List<ExitOpportunity>, String?> {
        val minTrigger = (curPosMs + 1200L).coerceAtMost((outDurationMs - 2200L).coerceAtLeast(curPosMs))
        val maxTrigger = (outDurationMs - 2600L).coerceAtLeast(minTrigger)
        var notice: String? = null

        // Handle explicit Quick Actions cleanly first
        when (quickAction?.type) {
            QuickActionType.MIX_NOW -> {
                val immediate = snapToPulse(curPosMs + 600L, outA.firstBeatMs, msPerBeat)
                    .coerceIn(curPosMs + 200L, (curPosMs + 2400L).coerceAtMost(maxTrigger).coerceAtLeast(curPosMs + 200L))
                return listOf(ExitOpportunity(immediate, "cambio inmediato solicitado", 25f)) to null
            }
            QuickActionType.MIX_SOON -> {
                val soonStart = (curPosMs + 4000L).coerceAtMost(maxTrigger)
                val soonEnd = (curPosMs + 16000L).coerceIn(soonStart, maxTrigger)
                val soonCandidates = ArrayList<ExitOpportunity>()
                // Prefer phrase/highlight ends inside 4..16s window
                outA.highlights.filter { it.endMs in soonStart..soonEnd }.forEach { h ->
                    soonCandidates.add(
                        ExitOpportunity(
                            h.endMs,
                            "cierre próximo (${h.type.label})",
                            18f,
                            isPostHighlight = h.type.isPrimaryHighlight
                        )
                    )
                }
                val step = (msPerBar * 2.0).toLong().coerceIn(3000L, 5000L)
                var pos = snapToPulse(soonStart, outA.firstBeatMs, msPerBeat).coerceIn(soonStart, soonEnd)
                while (pos <= soonEnd) {
                    val voc = outA.vocalDensityInRange(pos, (pos + 6000L).coerceAtMost(outDurationMs))
                    soonCandidates.add(
                        ExitOpportunity(
                            pos,
                            if (voc < 0.38f) "ventana instrumental próxima" else "final de frase próximo",
                            if (voc < 0.38f) 14f else 10f,
                            isVocalPauseOrInstrumental = voc < 0.38f
                        )
                    )
                    pos += step
                }
                if (soonCandidates.isEmpty()) {
                    soonCandidates.add(ExitOpportunity(soonStart, "mezcla pronta", 10f))
                }
                return soonCandidates.distinctBy { it.triggerAtMs / 1500L } to null
            }
            QuickActionType.AFTER_CHORUS -> {
                val nextHighlight = outA.highlights
                    .filter { it.type.isPrimaryHighlight && it.confidence >= 0.40f && it.endMs in (curPosMs + 2000L)..maxTrigger }
                    .minByOrNull { it.endMs }
                if (nextHighlight != null) {
                    return listOf(
                        ExitOpportunity(
                            nextHighlight.endMs.coerceIn(minTrigger, maxTrigger),
                            "final de ${nextHighlight.type.label.lowercase()}",
                            28f,
                            isPostHighlight = true
                        )
                    ) to null
                } else {
                    // Honest fallback when no confident chorus/highlight is detected!
                    notice = "Sin coro confirmado con confianza suficiente; usando próximo final de frase estimado."
                    val nextPhrase = snapToPhrase(curPosMs + (msPerBar * 4).toLong(), outA.firstBeatMs, msPerBar)
                        .coerceIn(minTrigger, maxTrigger)
                    return listOf(ExitOpportunity(nextPhrase, "próximo final de frase estimado", 15f)) to notice
                }
            }
            else -> Unit
        }

        val candidates = ArrayList<ExitOpportunity>()
        val primaryHighlights = outA.highlights
            .filter { it.type.isPrimaryHighlight && it.confidence >= 0.38f }
            .sortedBy { it.startMs }

        // 1. Ends of detected highlights (after 1st highlight, after 2nd highlight, etc.)
        primaryHighlights.forEachIndexed { idx, h ->
            if (h.endMs in minTrigger..maxTrigger) {
                val label = when {
                    h.type == HighlightType.POSSIBLE_CHORUS -> "final de posible coro"
                    idx == 0 -> "tras 1.er momento destacado"
                    idx == 1 -> "tras 2.º momento destacado"
                    else -> "final de ${h.type.label.lowercase()}"
                }
                candidates.add(
                    ExitOpportunity(
                        triggerAtMs = h.endMs,
                        label = label,
                        musicalQuality = 18f + h.confidence * 8f,
                        isPostHighlight = true,
                        isPostSecondHighlight = idx >= 1
                    )
                )
            }
        }

        // 2. Ends/starts of repetitive sections (avoid unnecessary 3rd repeat!)
        outA.highlights
            .filter { it.type == HighlightType.REPETITIVE_SECTION && it.confidence >= 0.35f }
            .forEach { rep ->
                if (rep.startMs in minTrigger..maxTrigger) {
                    candidates.add(
                        ExitOpportunity(
                            triggerAtMs = rep.startMs,
                            label = "cambio anticipado por repetición musical",
                            musicalQuality = 17f,
                            isPostRepetitive = true
                        )
                    )
                }
                if (rep.endMs in minTrigger..maxTrigger) {
                    candidates.add(
                        ExitOpportunity(
                            triggerAtMs = rep.endMs,
                            label = "final de sección repetitiva",
                            musicalQuality = 15f,
                            isPostRepetitive = true
                        )
                    )
                }
            }

        // 3. ALL low-vocal / instrumental / breakdown sections across early, mid, and late zones
        outA.sections.forEachIndexed { i, sec ->
            if (sec.startMs in minTrigger..maxTrigger) {
                when {
                    sec.type == SectionType.BREAKDOWN -> candidates.add(
                        ExitOpportunity(
                            triggerAtMs = sec.startMs,
                            label = "entrada de sección calma",
                            musicalQuality = 16f,
                            isVocalPauseOrInstrumental = sec.vocalDensity < 0.45f,
                            isBeforeEnergyDrop = true
                        )
                    )
                    sec.type == SectionType.OUTRO -> candidates.add(
                        ExitOpportunity(
                            triggerAtMs = sec.startMs,
                            label = "cierre instrumental (outro)",
                            musicalQuality = 14f,
                            isVocalPauseOrInstrumental = sec.vocalDensity < 0.45f,
                            isOutro = true
                        )
                    )
                    sec.vocalDensity < 0.38f -> candidates.add(
                        ExitOpportunity(
                            triggerAtMs = sec.startMs,
                            label = "pausa vocal / tramo instrumental",
                            musicalQuality = 16f,
                            isVocalPauseOrInstrumental = true
                        )
                    )
                    i > 0 && outA.sections[i - 1].energy - sec.energy >= 0.22f -> candidates.add(
                        ExitOpportunity(
                            triggerAtMs = sec.startMs,
                            label = "antes de caída de energía",
                            musicalQuality = 14f,
                            isBeforeEnergyDrop = true
                        )
                    )
                }
            }
        }

        // 4. Structural novelty peaks from MusicalHighlightAnalyzer
        if (outA.highlights.size == outA.noveltyCurve.size) {
            outA.highlights.forEachIndexed { idx, h ->
                if (outA.noveltyCurve[idx] >= 0.55f && h.startMs in minTrigger..maxTrigger) {
                    candidates.add(
                        ExitOpportunity(
                            triggerAtMs = h.startMs,
                            label = "cambio de estructura musical",
                            musicalQuality = 13f + outA.noveltyCurve[idx] * 5f
                        )
                    )
                }
            }
        }

        // 5. Distributed phrase boundaries across target pacing range (guarantees rich mid-song options even on flat/unknown tracks!)
        val targetTriggers = listOf(
            curPosMs + (window.minPlayMs - audiblePlayedMs).coerceAtLeast(2000L),
            curPosMs + (window.preferredMinMs - audiblePlayedMs).coerceAtLeast(2500L),
            curPosMs + (((window.preferredMinMs + window.preferredMaxMs) / 2L) - audiblePlayedMs).coerceAtLeast(3000L),
            curPosMs + (window.preferredMaxMs - audiblePlayedMs).coerceAtLeast(3500L),
            curPosMs + (window.maxPlayMs - audiblePlayedMs).coerceAtLeast(4000L)
        )
        for (rawT in targetTriggers) {
            val snapped = snapToPhrase(rawT, outA.firstBeatMs, msPerBar).coerceIn(minTrigger, maxTrigger)
            val voc = outA.vocalDensityInRange(snapped, (snapped + 7000L).coerceAtMost(outDurationMs))
            candidates.add(
                ExitOpportunity(
                    triggerAtMs = snapped,
                    label = if (voc < 0.38f) "final de frase instrumental" else "final de frase musical",
                    musicalQuality = if (voc < 0.38f) 13f else 9f,
                    isVocalPauseOrInstrumental = voc < 0.38f
                )
            )
        }

        // Deduplicate candidates closer than 2.2s keeping the highest musicalQuality
        val deduped = candidates
            .sortedByDescending { it.musicalQuality }
            .fold(mutableListOf<ExitOpportunity>()) { acc, cand ->
                if (acc.none { abs(it.triggerAtMs - cand.triggerAtMs) < 2200L }) {
                    acc.add(cand)
                }
                acc
            }
            .sortedBy { it.triggerAtMs }

        return (deduped.ifEmpty { listOf(ExitOpportunity(minTrigger, "salida disponible", 5f)) }) to notice
    }

    private fun buildIncomingEntryCandidates(inA: MusicalAnalysis, style: SessionStylePreferences): List<Long> {
        return buildList {
            add(inA.mixInMs)
            add(inA.grooveLoopMs)
            // First low-vocal instrumental intro/groove section
            inA.sections.firstOrNull { it.vocalDensity < 0.35f && it.startMs < inA.mixOutMs }?.let { add(it.startMs) }
            // Avoid long empty/low-energy intro if pacing is TURBO/PARTY by offering first active drop/hook entry
            if (style.pacing in setOf(MixPacing.TURBO, MixPacing.PARTY) || !style.preferSmoothMixes) {
                add(inA.dropMs)
            }
        }.distinct()
    }

    private fun scoreStrategyFit(
        strategy: TransitionStrategy,
        syncDecision: SyncDecision,
        effectiveHarmonicScore: Float,
        absSemitones: Float,
        outBass: Float,
        outEnergy: Float,
        inEnergy: Float,
        style: SessionStylePreferences,
        history: PlannerHistory
    ): Float {
        var s = 0f
        val smoothPref = style.preferSmoothMixes
        val fxLevel = style.safeFxIntensity / 100f

        when (strategy) {
            TransitionStrategy.BEATMATCHED_WEAVE -> {
                s += 18f
                if (smoothPref) s += 12f
                if (effectiveHarmonicScore >= 76f) s += 8f
                if (absSemitones <= 0.40f) s += 7f
                // Without Key Lock, heavy pitch shift makes long melodic weaves riskier
                if (absSemitones >= 0.65f) s -= 8f
            }
            TransitionStrategy.SHORT_PHRASE_BLEND -> {
                s += 15f
                if (absSemitones >= 0.45f) s += 10f // Cleaner melodic handoff when pitch-shifted!
                if (effectiveHarmonicScore < 72f) s += 8f
                if (style.pacing in setOf(MixPacing.TURBO, MixPacing.PARTY)) s += 6f
            }
            TransitionStrategy.ECHO_OUT_SWITCH -> {
                s += if (!syncDecision.canSync) 20f else 6f
                if (smoothPref && !syncDecision.canSync) s += 8f
                if (effectiveHarmonicScore < 68f) s += 6f
            }
            TransitionStrategy.FILTER_LOW_DENSITY_CUT -> {
                s += if (!syncDecision.canSync) 17f else 2f
                if (outBass < 0.50f || outEnergy < 0.55f) s += 8f
                if (smoothPref && !syncDecision.canSync) s += 6f
            }
            TransitionStrategy.IMPACT_DROP_SLAM -> {
                s += if (!syncDecision.canSync) 12f else 4f
                if (smoothPref) s -= 12f
                if (fxLevel < 0.35f) s -= 14f
                if (inEnergy - outEnergy > 0.12f) s += 6f
            }
            TransitionStrategy.EMERGENCY_FADE_OUT -> s -= 10f
        }

        // Anti-repetition penalty on recent strategies
        if (history.recentStrategies.lastOrNull() == strategy) s -= 7f
        if (history.recentStrategies.takeLast(2).all { it == strategy } && history.recentStrategies.size >= 2) s -= 12f

        return s
    }

    /**
     * Selects tasteful Prep & Exit FX honoring [SessionStylePreferences.fxIntensity],
     * [SessionStylePreferences.preferSmoothMixes], and strict flashy-FX cooldowns (Module 6).
     */
    private fun selectEffects(
        strategy: TransitionStrategy,
        style: SessionStylePreferences,
        history: PlannerHistory,
        rng: Random
    ): Pair<BeatFxType, BeatFxType> {
        val fxIntensity = style.safeFxIntensity
        val recentAllFx = history.recentPrepFx + history.recentExitFx
        val flashyCooldownActive = recentAllFx.takeLast(3).any { it in flashyEffects }

        // At very low FX intensity, prefer NONE almost always (except required Echo/Impact mechanics)
        if (fxIntensity <= 15 && strategy.requiresBeatSync) {
            return BeatFxType.NONE to BeatFxType.NONE
        }

        val prepCandidates = when (strategy) {
            TransitionStrategy.IMPACT_DROP_SLAM -> buildList {
                add(BeatFxType.NONE to 86f)
                add(BeatFxType.RADIO_BANDPASS to (72f + fxIntensity * 0.15f))
                if (!flashyCooldownActive && fxIntensity >= 40) {
                    add(BeatFxType.NOISE_RISER to (64f + fxIntensity * 0.28f))
                    add(BeatFxType.ROLL_1_8 to (60f + fxIntensity * 0.22f))
                }
            }
            TransitionStrategy.ECHO_OUT_SWITCH,
            TransitionStrategy.FILTER_LOW_DENSITY_CUT,
            TransitionStrategy.EMERGENCY_FADE_OUT -> listOf(BeatFxType.NONE to 100f)
            else -> buildList {
                // NONE is strongly favored when preferSmoothMixes or moderate fxIntensity
                val noneBase = 96f - fxIntensity * 0.22f + (if (style.preferSmoothMixes) 6f else 0f)
                add(BeatFxType.NONE to noneBase)
                if (fxIntensity >= 30) {
                    add(BeatFxType.PHASER to (66f + fxIntensity * 0.16f))
                    add(BeatFxType.SHIMMER_VERB to (68f + fxIntensity * 0.16f))
                    add(BeatFxType.PING_PONG to (66f + fxIntensity * 0.18f))
                }
                if (fxIntensity >= 60 && !style.preferSmoothMixes && !flashyCooldownActive) {
                    add(BeatFxType.FLANGER to (58f + fxIntensity * 0.20f))
                    add(BeatFxType.TRANCE_GATE to (54f + fxIntensity * 0.22f))
                    add(BeatFxType.LOFI_CRUSH to (50f + fxIntensity * 0.18f))
                }
            }
        }.map { (fx, sc) ->
            val pen = if (fx != BeatFxType.NONE && fx in history.recentPrepFx) 16f else 0f
            fx to (sc - pen)
        }

        val exitCandidates = when (strategy) {
            TransitionStrategy.IMPACT_DROP_SLAM -> buildList {
                add(BeatFxType.ECHO_SLAM to 82f)
                if (!flashyCooldownActive && fxIntensity >= 45) {
                    add(BeatFxType.BACKSPIN to (70f + fxIntensity * 0.14f))
                    add(BeatFxType.VINYL_BRAKE to (68f + fxIntensity * 0.14f))
                }
            }
            TransitionStrategy.ECHO_OUT_SWITCH -> listOf(
                BeatFxType.ECHO to 90f,
                BeatFxType.PING_PONG to 78f,
                BeatFxType.REVERB to 80f
            )
            TransitionStrategy.FILTER_LOW_DENSITY_CUT -> listOf(
                BeatFxType.NONE to 86f,
                BeatFxType.REVERB to 80f,
                BeatFxType.ECHO to 78f
            )
            TransitionStrategy.EMERGENCY_FADE_OUT -> listOf(BeatFxType.ECHO to 90f)
            else -> buildList {
                val noneBase = 92f - fxIntensity * 0.18f + (if (style.preferSmoothMixes) 6f else 0f)
                add(BeatFxType.NONE to noneBase)
                if (fxIntensity >= 20) {
                    add(BeatFxType.ECHO to (78f + fxIntensity * 0.12f))
                    add(BeatFxType.REVERB to (76f + fxIntensity * 0.10f))
                    add(BeatFxType.SHIMMER_VERB to (72f + fxIntensity * 0.10f))
                }
                if (fxIntensity >= 45) {
                    add(BeatFxType.PING_PONG to (70f + fxIntensity * 0.12f))
                }
            }
        }.map { (fx, sc) ->
            val pen = if (fx != BeatFxType.NONE && fx in history.recentExitFx) 14f else 0f
            fx to (sc - pen)
        }

        val band = 4.0f + (style.safeCreativity / 100f) * 6.0f
        val chosenPrep = pickFromBand(prepCandidates, band, rng)
        val chosenExit = pickFromBand(exitCandidates, band, rng)
        return chosenPrep to chosenExit
    }

    private fun pickFromBand(items: List<Pair<BeatFxType, Float>>, band: Float, rng: Random): BeatFxType {
        val sorted = items.sortedByDescending { it.second }
        val top = sorted.first().second
        val eligible = sorted.filter { it.second >= top - band }
        return eligible[rng.nextInt(eligible.size)].first
    }

    private fun buildMusicalReason(
        chosen: JointCandidate,
        syncDecision: SyncDecision,
        useStemVocalDuck: Boolean,
        style: SessionStylePreferences,
        quickNotice: String?
    ): String {
        if (quickNotice != null) return quickNotice
        return when {
            chosen.exit.isPostRepetitive -> "Cambio anticipado por repetición musical."
            chosen.exit.isPostHighlight -> "Esperando el final de una sección destacada (${chosen.exit.label})."
            useStemVocalDuck -> "Reduciendo la superposición vocal durante la mezcla."
            chosen.exit.isVocalPauseOrInstrumental -> "Preparando una entrada instrumental limpia."
            !syncDecision.canSync -> "Cambio elegante sin forzar BPM incompatibles (${chosen.strategy.label})."
            chosen.extendedReason != null -> chosen.extendedReason
            else -> "${chosen.exit.label.replaceFirstChar { it.uppercase() }} • ritmo ${style.pacing.label}."
        }
    }

    private fun snapToPhrase(targetMs: Long, firstBeatMs: Long, msPerBar: Double): Long {
        if (msPerBar <= 0.0) return targetMs
        val phraseMs = msPerBar * 2.0 // 2-bar (8-beat) quantization balances precision and timeliness
        val idx = round((targetMs - firstBeatMs) / phraseMs)
        return (firstBeatMs + idx * phraseMs).toLong().coerceAtLeast(0L)
    }

    private fun snapToPulse(targetMs: Long, firstBeatMs: Long, msPerBeat: Double): Long {
        if (msPerBeat <= 0.0) return targetMs
        val idx = round((targetMs - firstBeatMs) / msPerBeat)
        return (firstBeatMs + idx * msPerBeat).toLong().coerceAtLeast(0L)
    }

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: Int)
}
