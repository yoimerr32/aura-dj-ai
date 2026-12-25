package com.auradj.ai.audio

import com.auradj.ai.model.SyncDecision
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

enum class SyncMode {
    AUTO_DJ,
    MANUAL_PRO
}

/**
 * Centralized synchronization policy shared identically by [com.auradj.ai.ai.MixPlanner],
 * [com.auradj.ai.ai.AutoDjController], and [DjAudioEngine].
 *
 * Because v3.1.0 resamples without Key Lock (pitch shifts by 12 * log2(rate) semitones),
 * automatic synchronization enforces a conservative semitone cap to prevent audible vocal
 * and harmonic detuning while allowing multi-genre half-time/double-time matching.
 */
object SyncPolicy {

    /**
     * Conservative Auto-DJ pitch shift limit without Key Lock: +/- 1.00 semitone.
     * 2^(1/12) = 1.059463 (+5.95%), 2^(-1/12) = 0.943874 (-5.61%).
     * Examples:
     * - Reggaeton 92 -> 96 BPM: rate = 0.9583 (-0.74 st) -> ALLOWED
     * - Electronic 126 -> 128 BPM: rate = 0.9844 (-0.27 st) -> ALLOWED
     * - Salsa 180 -> 188 BPM: rate = 0.9574 (-0.75 st) -> ALLOWED
     * - Reggaeton 94 -> Guaracha 128 BPM: rate = 0.7344 (-5.34 st) -> REJECTED
     * - Vallenato 108 -> Guaracha 130 BPM: rate = 0.8308 (-3.21 st) -> REJECTED
     */
    const val AUTO_DJ_MAX_SEMITONE_SHIFT: Float = 1.00f
    val AUTO_DJ_MIN_RATE: Float = 2.0.pow(-AUTO_DJ_MAX_SEMITONE_SHIFT / 12.0).toFloat() // ~0.9439
    val AUTO_DJ_MAX_RATE: Float = 2.0.pow(AUTO_DJ_MAX_SEMITONE_SHIFT / 12.0).toFloat()  // ~1.0595

    /** Minimum BPM confidence required before Auto-DJ trusts beatmatching. */
    const val AUTO_DJ_MIN_BPM_CONFIDENCE: Float = 0.35f

    /** Wider speed range for explicit manual Pro DJ sync (~ +/- 3.0 semitones). */
    const val MANUAL_MIN_RATE: Float = 0.84f
    const val MANUAL_MAX_RATE: Float = 1.18f

    /** Physical engine resampling bounds for clean operation. */
    const val ENGINE_MIN_BPM: Float = 60.0f
    const val ENGINE_MAX_BPM: Float = 210.0f
    const val ENGINE_MIN_RATE: Float = 0.60f
    const val ENGINE_MAX_RATE: Float = 1.65f

    fun semitonesForRate(rate: Float): Float {
        if (rate <= 0f) return 0f
        return (12.0 * (ln(rate.toDouble()) / ln(2.0))).toFloat()
    }

    /**
     * Evaluates whether [targetBaseBpm] can be beatmatched to [masterEffectiveBpm]
     * under [mode] constraints, considering native (1x), double-time (2x), and half-time (0.5x).
     */
    fun evaluate(
        masterEffectiveBpm: Float?,
        targetBaseBpm: Float?,
        masterConfidence: Float = 1.0f,
        targetConfidence: Float = 1.0f,
        mode: SyncMode = SyncMode.AUTO_DJ
    ): SyncDecision {
        if (masterEffectiveBpm == null || targetBaseBpm == null) {
            return SyncDecision(
                canSync = false,
                playbackRate = 1.0f,
                reason = "BPM desconocido (análisis pendiente o fallido)"
            )
        }
        if (masterEffectiveBpm !in ENGINE_MIN_BPM..ENGINE_MAX_BPM ||
            targetBaseBpm !in ENGINE_MIN_BPM..ENGINE_MAX_BPM
        ) {
            return SyncDecision(
                canSync = false,
                playbackRate = 1.0f,
                bpmDeltaAbsolute = abs(masterEffectiveBpm - targetBaseBpm),
                reason = "BPM fuera de rango seguro del motor"
            )
        }
        if (mode == SyncMode.AUTO_DJ &&
            (masterConfidence < AUTO_DJ_MIN_BPM_CONFIDENCE || targetConfidence < AUTO_DJ_MIN_BPM_CONFIDENCE)
        ) {
            return SyncDecision(
                canSync = false,
                playbackRate = 1.0f,
                bpmDeltaAbsolute = abs(masterEffectiveBpm - targetBaseBpm),
                reason = "Confianza de BPM insuficiente para beatmatch automático"
            )
        }

        val minRate = if (mode == SyncMode.AUTO_DJ) AUTO_DJ_MIN_RATE else MANUAL_MIN_RATE
        val maxRate = if (mode == SyncMode.AUTO_DJ) AUTO_DJ_MAX_RATE else MANUAL_MAX_RATE

        // Evaluate 1x first (preferred), then 2x (half-time master vs double-time target), then 0.5x
        val candidates = listOf(1.0f, 2.0f, 0.5f).map { scale ->
            val scaledTarget = targetBaseBpm * scale
            val rate = masterEffectiveBpm / scaledTarget
            val semi = semitonesForRate(rate)
            val fits = rate in minRate..maxRate && rate in ENGINE_MIN_RATE..ENGINE_MAX_RATE
            Candidate(scale, scaledTarget, rate, semi, fits)
        }

        val bestFit = candidates
            .filter { it.fits }
            .minByOrNull { abs(it.semitones) + if (it.scale == 1.0f) 0f else 0.08f }

        if (bestFit != null) {
            val scaleTag = when (bestFit.scale) {
                2.0f -> " (doble tiempo)"
                0.5f -> " (medio tiempo)"
                else -> ""
            }
            return SyncDecision(
                canSync = true,
                playbackRate = bestFit.rate,
                tempoScaleMultiplier = bestFit.scale,
                semitoneShift = bestFit.semitones,
                effectiveTargetBpm = bestFit.scaledTarget * bestFit.rate,
                bpmDeltaAbsolute = abs(masterEffectiveBpm - bestFit.scaledTarget),
                reason = "Sync válido$scaleTag • rate ${"%.3f".format(bestFit.rate)} (${"%+.2f".format(bestFit.semitones)} st)"
            )
        }

        val closest = candidates.minBy { abs(it.semitones) }
        return SyncDecision(
            canSync = false,
            playbackRate = 1.0f,
            tempoScaleMultiplier = closest.scale,
            semitoneShift = closest.semitones,
            effectiveTargetBpm = targetBaseBpm,
            bpmDeltaAbsolute = abs(masterEffectiveBpm - closest.scaledTarget),
            reason = "Incompatibilidad rítmica/tonal (${"%+.2f".format(closest.semitones)} st excede límite sin Key Lock)"
        )
    }

    private data class Candidate(
        val scale: Float,
        val scaledTarget: Float,
        val rate: Float,
        val semitones: Float,
        val fits: Boolean
    )
}
