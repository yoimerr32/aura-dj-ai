package com.auradj.ai.audio

import com.auradj.ai.model.HighlightType
import com.auradj.ai.model.MusicalHighlight
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

data class HighlightAnalysisOutput(
    val highlights: List<MusicalHighlight>,
    val noveltyCurve: List<Float>,
    val repetitionScoreGlobal: Float
)

/**
 * Local musical structure and highlight analyzer optimized for mid-range Android devices
 * (Samsung Galaxy A35 / Xiaomi Redmi Note 15).
 *
 * Extracts compact segment-level acoustic & chroma vectors directly from PCM, builds a bounded
 * Self-Similarity Matrix (<= 96x96 floats ≈ 36 KB RAM), computes checkerboard structural novelty
 * and recurrence patterns, and classifies highlights with explicit confidence (defaulting to
 * [HighlightType.UNKNOWN] whenever acoustic evidence is weak or flat).
 */
object MusicalHighlightAnalyzer {

    private const val MAX_SEGMENTS = 96
    private const val MIN_SEGMENTS = 4

    private data class SegmentFeatures(
        val startMs: Long,
        val endMs: Long,
        val rmsLow: Float,
        val rmsMid: Float,
        val rmsHigh: Float,
        val energyRaw: Float,
        val spectralFlux: Float,
        val rhythmicActivity: Float,
        val vocalPresence: Float,
        val chroma: FloatArray // length 12, L2 normalized
    )

    fun analyze(
        pcmStereo: ShortArray,
        sampleRate: Int,
        bpm: Float,
        bpmConfidence: Float,
        firstBeatMs: Long
    ): HighlightAnalysisOutput {
        val totalFrames = pcmStereo.size / 2
        val durationMs = (totalFrames * 1000L) / sampleRate
        if (totalFrames < sampleRate * 6 || durationMs < 6000L) {
            return HighlightAnalysisOutput(
                highlights = listOf(
                    MusicalHighlight(
                        startMs = 0L,
                        endMs = durationMs,
                        highlightScore = 0.35f,
                        repetitionScore = 0f,
                        energyScore = 0.5f,
                        vocalScore = 0.3f,
                        noveltyScore = 0f,
                        confidence = 0.15f,
                        type = HighlightType.UNKNOWN
                    )
                ),
                noveltyCurve = listOf(0f),
                repetitionScoreGlobal = 0f
            )
        }

        // Choose beat/bar-aligned window when rhythm confidence is adequate; fixed ~4s windows otherwise
        val msPerBar = (60000.0 / bpm.coerceIn(70f, 195f)) * 4.0
        val rawSegMs = when {
            bpmConfidence >= 0.40f && durationMs < 95_000L -> (msPerBar * 2.0).toLong().coerceIn(3200L, 6000L)
            bpmConfidence >= 0.40f -> (msPerBar * 4.0).toLong().coerceIn(4500L, 9500L)
            else -> 4500L
        }
        val anchorMs = if (bpmConfidence >= 0.40f) firstBeatMs.coerceIn(0L, 4000L) else 0L
        val segCount = ((durationMs - anchorMs) / rawSegMs).toInt().coerceIn(MIN_SEGMENTS, MAX_SEGMENTS)
        val effectiveSegMs = ((durationMs - anchorMs) / segCount.toDouble()).toLong().coerceAtLeast(2500L)

        // 1. Extract compact acoustic + chroma features per segment directly from PCM
        val segments = ArrayList<SegmentFeatures>(segCount)
        val lpAlpha = 0.068f // at stride=4 (fs_eff=11025 Hz) -> ~120 Hz lowpass
        val hpAlpha = 0.55f  // at stride=4 -> ~2200 Hz highpass
        var lpL = 0f; var lpR = 0f
        var hpLpL = 0f; var hpLpR = 0f

        for (s in 0 until segCount) {
            val sMs = if (s == 0) 0L else (anchorMs + s * effectiveSegMs).coerceAtMost(durationMs)
            val eMs = if (s == segCount - 1) durationMs else (anchorMs + (s + 1) * effectiveSegMs).coerceAtMost(durationMs)
            val fStart = ((sMs / 1000.0) * sampleRate).toInt().coerceIn(0, totalFrames - 1)
            val fEnd = ((eMs / 1000.0) * sampleRate).toInt().coerceIn(fStart + 1, totalFrames)

            var sumLow = 0.0
            var sumMid = 0.0
            var sumHigh = 0.0
            var sumCenter = 0.0
            var sumSide = 0.0
            var count = 0

            // Sub-window RMS profile (16 sub-windows) to measure spectral flux & rhythmic activity
            val subBins = 16
            val subLen = max(1, (fEnd - fStart) / subBins)
            val subRms = FloatArray(subBins)
            val subBass = FloatArray(subBins)

            for (b in 0 until subBins) {
                val bStart = fStart + b * subLen
                val bEnd = if (b == subBins - 1) fEnd else min(fEnd, bStart + subLen)
                var bSumAll = 0.0
                var bSumLow = 0.0
                var bCount = 0

                var f = bStart
                while (f < bEnd) {
                    val idx = f * 2
                    val l = pcmStereo[idx] / 32768f
                    val r = pcmStereo[idx + 1] / 32768f
                    lpL += lpAlpha * (l - lpL)
                    lpR += lpAlpha * (r - lpR)
                    hpLpL += hpAlpha * (l - hpLpL)
                    hpLpR += hpAlpha * (r - hpLpR)

                    val low = (lpL + lpR) * 0.5f
                    val hiL = l - hpLpL
                    val hiR = r - hpLpR
                    val high = (hiL + hiR) * 0.5f
                    val midL = l - lpL - hiL
                    val midR = r - lpR - hiR
                    val cMid = (midL + midR) * 0.5f
                    val sMid = (midL - midR) * 0.5f

                    val lowSq = (low * low).toDouble()
                    val midSq = (cMid * cMid + sMid * sMid).toDouble()
                    val hiSq = (high * high).toDouble()
                    sumLow += lowSq
                    sumMid += midSq
                    sumHigh += hiSq
                    sumCenter += (cMid * cMid).toDouble()
                    sumSide += (sMid * sMid).toDouble()
                    bSumAll += lowSq + midSq + hiSq
                    bSumLow += lowSq
                    count++
                    bCount++
                    f += 4
                }
                if (bCount > 0) {
                    subRms[b] = sqrt((bSumAll / bCount).toFloat())
                    subBass[b] = sqrt((bSumLow / bCount).toFloat())
                }
            }

            val inv = if (count > 0) 1.0 / count else 1.0
            val rLow = sqrt((sumLow * inv).toFloat())
            val rMid = sqrt((sumMid * inv).toFloat())
            val rHigh = sqrt((sumHigh * inv).toFloat())
            val rCenter = sqrt((sumCenter * inv).toFloat())
            val rSide = sqrt((sumSide * inv).toFloat())
            val energyRaw = sqrt(((sumLow + sumMid + sumHigh) * inv).toFloat())
            val vocal = (rCenter / (rCenter + rSide + 0.015f) * (rMid / (rLow + rMid + 0.015f))).coerceIn(0f, 1f)

            // Spectral flux & rhythmic variance across sub-windows
            var flux = 0f
            var meanSub = 0f
            for (b in 0 until subBins) {
                meanSub += subRms[b]
                if (b > 0) {
                    flux += max(0f, subRms[b] - subRms[b - 1]) + 0.6f * max(0f, subBass[b] - subBass[b - 1])
                }
            }
            meanSub /= subBins
            var varSub = 0f
            for (b in 0 until subBins) {
                val d = subRms[b] - meanSub
                varSub += d * d
            }
            val rhythmic = if (meanSub > 0.005f) (sqrt(varSub / subBins) / (meanSub + 0.02f)).coerceIn(0f, 1.5f) else 0f

            // Compact 12-bin chroma on segment midpoint (2048 frames stepped by 4 -> 512 samples @ 11025 Hz)
            val chroma = extractCompactChroma(pcmStereo, sampleRate, fStart, fEnd)

            segments.add(
                SegmentFeatures(
                    startMs = sMs,
                    endMs = eMs,
                    rmsLow = rLow,
                    rmsMid = rMid,
                    rmsHigh = rHigh,
                    energyRaw = energyRaw,
                    spectralFlux = flux,
                    rhythmicActivity = rhythmic,
                    vocalPresence = vocal,
                    chroma = chroma
                )
            )
        }

        // Normalize scalar features across the track
        val maxEnergy = segments.maxOf { it.energyRaw }.coerceAtLeast(0.01f)
        val maxBass = segments.maxOf { it.rmsLow }.coerceAtLeast(0.01f)
        val maxFlux = segments.maxOf { it.spectralFlux }.coerceAtLeast(0.001f)
        val maxRhythm = segments.maxOf { it.rhythmicActivity }.coerceAtLeast(0.01f)
        val meanEnergy = segments.map { it.energyRaw / maxEnergy }.average().toFloat()
        val energyStd = sqrt(segments.map { val d = it.energyRaw / maxEnergy - meanEnergy; d * d }.average().toFloat())

        // 2. Build compact unit-norm descriptor vectors & cosine Self-Similarity Matrix (SSM)
        val n = segments.size
        val vectors = Array(n) { i ->
            val seg = segments[i]
            val v = FloatArray(17)
            for (c in 0 until 12) v[c] = seg.chroma[c] * 0.90f
            v[12] = (seg.rmsLow / maxBass) * 0.65f
            v[13] = (seg.rmsMid / maxEnergy) * 0.55f
            v[14] = (seg.rmsHigh / maxEnergy) * 0.45f
            v[15] = seg.vocalPresence * 0.70f
            v[16] = (seg.rhythmicActivity / maxRhythm) * 0.55f
            var norm = 0f
            for (x in v) norm += x * x
            val invNorm = if (norm > 1e-8f) 1f / sqrt(norm) else 0f
            for (k in v.indices) v[k] *= invNorm
            v
        }

        val ssm = Array(n) { FloatArray(n) }
        for (i in 0 until n) {
            ssm[i][i] = 1.0f
            for (j in i + 1 until n) {
                var dot = 0f
                val vi = vectors[i]
                val vj = vectors[j]
                for (k in vi.indices) dot += vi[k] * vj[k]
                val sim = dot.coerceIn(0f, 1f)
                ssm[i][j] = sim
                ssm[j][i] = sim
            }
        }

        // 3. Compute repetition, prior-repeat counts, and checkerboard structural novelty
        val repetition = FloatArray(n)
        val priorRepeats = IntArray(n)
        val novelty = FloatArray(n)
        val minLagSegments = max(2, (12_000L / effectiveSegMs).toInt())

        for (i in 0 until n) {
            var maxSim = 0f
            var repeatsBefore = 0
            for (j in 0 until n) {
                if (abs(i - j) >= minLagSegments) {
                    val sim = ssm[i][j]
                    if (sim > maxSim) maxSim = sim
                    if (j <= i - minLagSegments && sim >= 0.86f) {
                        repeatsBefore++
                    }
                }
            }
            repetition[i] = ((maxSim - 0.55f) / 0.42f).coerceIn(0f, 1f)
            priorRepeats[i] = repeatsBefore

            // 2x2 checkerboard kernel centered on diagonal at i
            if (i in 1 until n - 1) {
                val radius = min(2, min(i, n - 1 - i))
                var sameSum = 0f
                var crossSum = 0f
                var countSame = 0
                var countCross = 0
                for (a in 1..radius) {
                    for (b in 1..radius) {
                        sameSum += ssm[i - a][i - b] + ssm[i + a - 1][i + b - 1]
                        countSame += 2
                        crossSum += ssm[i - a][i + b - 1] + ssm[i + a - 1][i - b]
                        countCross += 2
                    }
                }
                val avgSame = if (countSame > 0) sameSum / countSame else 1f
                val avgCross = if (countCross > 0) crossSum / countCross else 1f
                novelty[i] = (avgSame - avgCross).coerceAtLeast(0f)
            }
        }

        val maxNovelty = novelty.maxOrNull()?.coerceAtLeast(0.05f) ?: 0.05f
        val normNovelty = FloatArray(n) { (novelty[it] / maxNovelty).coerceIn(0f, 1f) }
        val globalRepetition = repetition.average().toFloat().coerceIn(0f, 1f)

        // Check if track has meaningful structural variation (avoid hallucinating choruses on flat noise/drones)
        val ssmOffDiagVariance = computeOffDiagVariance(ssm, n, minLagSegments)
        val trackStructureClarity = ((energyStd * 2.4f) + (ssmOffDiagVariance * 4.5f)).coerceIn(0f, 1f)

        // 4. Score and classify each segment honestly
        val highlights = ArrayList<MusicalHighlight>(n)
        for (i in 0 until n) {
            val seg = segments[i]
            val eScore = (seg.energyRaw / maxEnergy).coerceIn(0f, 1f)
            val bScore = (seg.rmsLow / maxBass).coerceIn(0f, 1f)
            val fScore = (seg.spectralFlux / maxFlux).coerceIn(0f, 1f)
            val rScore = (seg.rhythmicActivity / maxRhythm).coerceIn(0f, 1f)
            val vScore = seg.vocalPresence.coerceIn(0f, 1f)
            val repScore = repetition[i]
            val novScore = normNovelty[i]

            val prevE = if (i > 0) (segments[i - 1].energyRaw / maxEnergy) else eScore
            val prevB = if (i > 0) (segments[i - 1].rmsLow / maxBass) else bScore
            val contrastVsPrev = (abs(eScore - prevE) * 0.6f + abs(bScore - prevB) * 0.4f).coerceIn(0f, 1f)

            // Chroma tonal richness (peakedness of harmonic content distinguishes melodic hooks from noise)
            val chromaMax = seg.chroma.maxOrNull() ?: 0f
            val chromaMean = seg.chroma.average().toFloat().coerceAtLeast(0.01f)
            val melodicSalience = ((chromaMax / chromaMean - 1.2f) / 2.2f).coerceIn(0f, 1f)

            // Multi-factor highlight score: NOT purely loudness!
            val highlightScore = (
                repScore * 0.28f +
                    melodicSalience * 0.18f +
                    rScore * 0.16f +
                    eScore * 0.15f +
                    novScore * 0.13f +
                    fScore * 0.10f
                ).coerceIn(0f, 1f)

            val segConfidence = (
                trackStructureClarity * 0.50f +
                    bpmConfidence.coerceIn(0f, 1f) * 0.25f +
                    max(repScore, contrastVsPrev) * 0.25f
                ).coerceIn(0f, 1f)

            val posFrac = i.toFloat() / n.toFloat()
            val type = when {
                segConfidence < 0.32f || maxEnergy < 0.04f -> HighlightType.UNKNOWN
                priorRepeats[i] >= 2 && novScore < 0.45f -> HighlightType.REPETITIVE_SECTION
                eScore < 0.35f && rScore < 0.40f && novScore < 0.35f -> HighlightType.LOW_INTEREST_SECTION
                posFrac in 0.20f..0.82f && bScore < 0.48f && (prevB - bScore > 0.15f || eScore < 0.58f) ->
                    if (vScore >= 0.55f && melodicSalience >= 0.40f) HighlightType.VOCAL_HOOK else HighlightType.BREAKDOWN
                bScore >= 0.72f && rScore >= 0.55f && (bScore - prevB >= 0.18f || eScore - prevE >= 0.18f) ->
                    HighlightType.DROP
                repScore >= 0.62f && vScore >= 0.45f && highlightScore >= 0.52f ->
                    HighlightType.POSSIBLE_CHORUS
                repScore >= 0.62f && vScore < 0.45f && (melodicSalience >= 0.38f || rScore >= 0.55f) ->
                    HighlightType.INSTRUMENTAL_HOOK
                vScore >= 0.62f && highlightScore >= 0.48f ->
                    HighlightType.VOCAL_HOOK
                eScore >= 0.80f && fScore >= 0.55f ->
                    HighlightType.ENERGY_PEAK
                rScore >= 0.60f && bScore >= 0.52f ->
                    HighlightType.RHYTHMIC_GROOVE
                else -> HighlightType.UNKNOWN
            }

            highlights.add(
                MusicalHighlight(
                    startMs = seg.startMs,
                    endMs = seg.endMs,
                    highlightScore = highlightScore,
                    repetitionScore = repScore,
                    energyScore = eScore,
                    vocalScore = vScore,
                    noveltyScore = novScore,
                    confidence = segConfidence,
                    type = type
                )
            )
        }

        return HighlightAnalysisOutput(
            highlights = highlights,
            noveltyCurve = normNovelty.toList(),
            repetitionScoreGlobal = globalRepetition
        )
    }

    private fun extractCompactChroma(
        pcmStereo: ShortArray,
        sampleRate: Int,
        fStart: Int,
        fEnd: Int
    ): FloatArray {
        val chroma = FloatArray(12)
        val stride = 4
        val effSr = sampleRate / stride.toDouble() // 11025 Hz
        val effN = 512
        val rawSpan = effN * stride
        val segFrames = fEnd - fStart
        if (segFrames < rawSpan) return chroma

        val midStart = fStart + (segFrames - rawSpan) / 2
        val hann = FloatArray(effN) { n -> (0.5 * (1.0 - cos((2.0 * PI * n) / (effN - 1)))).toFloat() }

        for (pc in 0 until 12) {
            var e = 0f
            for (oct in 3..4) {
                val midi = 12 * (oct + 1) + pc
                val freq = 440.0 * 2.0.pow((midi - 69) / 12.0)
                if (freq >= effSr * 0.44) continue
                val omega = (2.0 * PI * freq) / effSr
                val coeff = (2.0 * cos(omega)).toFloat()
                var q0: Float
                var q1 = 0f
                var q2 = 0f
                for (n in 0 until effN) {
                    val idx = (midStart + n * stride) * 2
                    val s = (((pcmStereo[idx] + pcmStereo[idx + 1]) * 0.5f) / 32768f) * hann[n]
                    q0 = coeff * q1 - q2 + s
                    q2 = q1
                    q1 = q0
                }
                e += (q1 * q1 + q2 * q2 - q1 * q2 * coeff).coerceAtLeast(0f)
            }
            chroma[pc] = sqrt(e)
        }

        var norm = 0f
        for (v in chroma) norm += v * v
        if (norm > 1e-8f) {
            val inv = 1f / sqrt(norm)
            for (i in 0 until 12) chroma[i] *= inv
        }
        return chroma
    }

    private fun computeOffDiagVariance(ssm: Array<FloatArray>, n: Int, minLag: Int): Float {
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (i in 0 until n) {
            for (j in i + minLag until n) {
                val v = ssm[i][j].toDouble()
                sum += v
                sumSq += v * v
                count++
            }
        }
        if (count < 2) return 0f
        val mean = sum / count
        return sqrt((sumSq / count - mean * mean).coerceAtLeast(0.0)).toFloat()
    }
}
