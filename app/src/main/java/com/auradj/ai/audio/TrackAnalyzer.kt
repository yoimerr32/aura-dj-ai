package com.auradj.ai.audio

import com.auradj.ai.model.HotCue
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.SyncDecision
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.WaveformColumn
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class MixCompatibility(
    val score: Int,
    val harmonicScore: Int,
    val bpmScore: Int,
    val syncDecision: SyncDecision,
    val reason: String
)

/**
 * Musical Structure & DSP Track Analyzer (v3.1.0):
 * - Parabolic-interpolated onset autocorrelation BPM detection (70..195 BPM) with confidence score
 * - Offset-compensated beat phase estimation with phase contrast confidence
 * - Hann-windowed Goertzel chroma key detection at exact effective sample rate with confidence score
 * - 3-band RGB waveform & phrase-aligned song anatomy
 * - Strict refusal to compute compatibility on PENDING/ANALYZING/FAILED tracks
 */
object TrackAnalyzer {

    private val revisionCounter = AtomicLong(1L)

    fun nextRevision(): Long = revisionCounter.getAndIncrement()

    private val majorProfile = floatArrayOf(6.35f, 2.23f, 3.48f, 2.33f, 4.38f, 4.09f, 2.52f, 5.19f, 2.39f, 3.66f, 2.29f, 2.88f)
    private val minorProfile = floatArrayOf(6.33f, 2.68f, 3.52f, 5.38f, 2.60f, 3.53f, 2.54f, 4.75f, 3.98f, 2.69f, 3.34f, 3.17f)

    private val majorCamelot = arrayOf("8B", "3B", "10B", "5B", "12B", "7B", "2B", "9B", "4B", "11B", "6B", "1B")
    private val minorCamelot = arrayOf("5A", "12A", "7A", "2A", "9A", "4A", "11A", "6A", "1A", "8A", "3A", "10A")
    private val noteNames = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    fun analyze(
        pcmStereo: ShortArray,
        sampleRate: Int = 44100,
        knownBpm: Float? = null,
        knownCamelot: String? = null,
        knownKeyName: String? = null
    ): MusicalAnalysis {
        val totalFrames = pcmStereo.size / 2
        val durationMs = (totalFrames * 1000L) / sampleRate
        val rev = nextRevision()

        if (totalFrames < sampleRate * 2) {
            return MusicalAnalysis(
                revision = rev,
                bpm = knownBpm ?: 120f,
                bpmConfidence = if (knownBpm != null) 1.0f else 0.0f,
                camelotKey = knownCamelot ?: "8A",
                musicalKey = knownKeyName ?: "Am",
                keyConfidence = if (knownCamelot != null) 1.0f else 0.0f,
                firstBeatMs = 0L,
                beatPhaseConfidence = if (knownBpm != null) 1.0f else 0.0f,
                mixInMs = 0L,
                dropMs = durationMs / 3,
                breakdownMs = durationMs / 2,
                grooveLoopMs = 0L,
                mixOutMs = (durationMs * 3) / 4,
                energy = 0.5f,
                vocalScore = 0.4f,
                sections = listOf(SongSection(SectionType.GROOVE, 0L, durationMs, 0.5f, 0.4f, 0.5f)),
                waveform = List(160) { WaveformColumn(0.2f, 0.2f, 0.15f, 0.2f, 0.2f) },
                hotCues = emptyList()
            )
        }

        // 1. Build 3-band RGB waveform + center-mid vocal heuristic profile (280 columns)
        val columnsCount = 280
        val framesPerCol = max(1, totalFrames / columnsCount)
        val rawCols = ArrayList<WaveformColumn>(columnsCount)

        // Subsampled by 4 (fs_eff = 11025 Hz): lpAlpha ~120 Hz, hpAlpha ~2200 Hz
        val lpAlpha = 0.068f
        val hpAlpha = 0.55f
        var lpL = 0f; var lpR = 0f
        var hpLpL = 0f; var hpLpR = 0f
        var maxPeakGlobal = 0.01f
        val colRms = FloatArray(columnsCount)
        val colBass = FloatArray(columnsCount)
        val colVocal = FloatArray(columnsCount)

        for (c in 0 until columnsCount) {
            val startFrame = c * framesPerCol
            val endFrame = min(totalFrames, startFrame + framesPerCol)
            var sumLow = 0f
            var sumMid = 0f
            var sumHigh = 0f
            var sumCenterMid = 0f
            var sumSideMid = 0f
            var peak = 0f
            var count = 0

            var f = startFrame
            while (f < endFrame) {
                val idx = f * 2
                val l = pcmStereo[idx] / 32768f
                val r = pcmStereo[idx + 1] / 32768f
                val absM = max(abs(l), abs(r))
                if (absM > peak) peak = absM

                lpL += lpAlpha * (l - lpL)
                lpR += lpAlpha * (r - lpR)
                hpLpL += hpAlpha * (l - hpLpL)
                hpLpR += hpAlpha * (r - hpLpR)

                val low = (lpL + lpR) * 0.5f
                val highL = l - hpLpL
                val highR = r - hpLpR
                val high = (highL + highR) * 0.5f
                val midL = l - lpL - highL
                val midR = r - lpR - highR
                val centerMid = (midL + midR) * 0.5f
                val sideMid = (midL - midR) * 0.5f

                sumLow += low * low
                sumMid += centerMid * centerMid + sideMid * sideMid
                sumHigh += high * high
                sumCenterMid += centerMid * centerMid
                sumSideMid += sideMid * sideMid
                count++
                f += 4
            }

            val inv = if (count > 0) 1f / count else 1f
            val rLow = sqrt(sumLow * inv)
            val rMid = sqrt(sumMid * inv)
            val rHigh = sqrt(sumHigh * inv)
            val rCenter = sqrt(sumCenterMid * inv)
            val rSide = sqrt(sumSideMid * inv)
            val vocalRatio = (rCenter / (rCenter + rSide + 0.015f) * (rMid / (rLow + rMid + 0.015f))).coerceIn(0f, 1f)

            colRms[c] = sqrt((sumLow + sumMid + sumHigh) * inv)
            colBass[c] = rLow
            colVocal[c] = vocalRatio
            if (peak > maxPeakGlobal) maxPeakGlobal = peak
            rawCols.add(WaveformColumn(rLow, rMid, rHigh, peak, vocalRatio))
        }

        val normScale = 1f / max(0.15f, maxPeakGlobal)
        val normalizedWaveform = rawCols.map { col ->
            val maxBand = max(0.05f, max(col.low, max(col.mid, col.high)))
            WaveformColumn(
                low = (col.low / maxBand * col.peak * normScale).coerceIn(0.04f, 1f),
                mid = (col.mid / maxBand * col.peak * normScale).coerceIn(0.04f, 1f),
                high = (col.high / maxBand * col.peak * normScale).coerceIn(0.04f, 1f),
                peak = (col.peak * normScale).coerceIn(0.05f, 1f),
                vocalPresence = col.vocalPresence
            )
        }

        // 2. BPM, Beat Phase & Confidences
        val tempoResult = if (knownBpm != null && knownBpm > 50f) {
            TempoEstimate(knownBpm, 1.0f, 0L, 1.0f)
        } else {
            estimateBpmAndPhase(pcmStereo, sampleRate)
        }
        val bpm = tempoResult.bpm
        val firstBeatMs = tempoResult.firstBeatMs

        // 3. Phrase-Aligned Musical Structure Segmentation (4-bar blocks)
        val msPerBar = (60000.0 / bpm.coerceIn(70f, 200f)) * 4.0
        val phraseMs = (msPerBar * 4.0).toLong().coerceAtLeast(4000L)
        val numPhrases = max(4, (durationMs / phraseMs).toInt())

        val meanRms = colRms.average().toFloat().coerceAtLeast(0.01f)
        val maxBass = colBass.maxOrNull()?.coerceAtLeast(0.01f) ?: 0.2f
        val meanVocal = colVocal.average().toFloat().coerceAtLeast(0.01f)

        data class RawPhrase(
            val idx: Int,
            val startMs: Long,
            val endMs: Long,
            val energy: Float,
            val bass: Float,
            val vocal: Float
        )

        val rawPhrases = (0 until numPhrases).map { p ->
            val sMs = (firstBeatMs + p * phraseMs).coerceAtMost(durationMs)
            val eMs = if (p == numPhrases - 1) durationMs else (firstBeatMs + (p + 1) * phraseMs).coerceAtMost(durationMs)
            val cStart = ((sMs.toFloat() / durationMs) * columnsCount).toInt().coerceIn(0, columnsCount - 1)
            val cEnd = ((eMs.toFloat() / durationMs) * columnsCount).toInt().coerceIn(cStart + 1, columnsCount)
            var eSum = 0f; var bSum = 0f; var vSum = 0f
            for (c in cStart until cEnd) {
                eSum += colRms[c]
                bSum += colBass[c]
                vSum += colVocal[c]
            }
            val n = (cEnd - cStart).coerceAtLeast(1)
            RawPhrase(
                idx = p,
                startMs = sMs,
                endMs = eMs,
                energy = (eSum / n / (meanRms * 1.45f)).coerceIn(0f, 1f),
                bass = (bSum / n / maxBass).coerceIn(0f, 1f),
                vocal = (vSum / n / (meanVocal * 1.4f)).coerceIn(0f, 1f)
            )
        }

        val sections = rawPhrases.mapIndexed { i, p ->
            val next = rawPhrases.getOrNull(i + 1)
            val prev = rawPhrases.getOrNull(i - 1)
            val posFrac = i.toFloat() / numPhrases.toFloat()

            val type = when {
                i == 0 && (p.energy < 0.76f || p.bass < 0.65f) -> SectionType.INTRO
                posFrac >= 0.80f && (p.energy < 0.78f || i == numPhrases - 1) -> SectionType.OUTRO
                posFrac in 0.25f..0.78f && p.bass < 0.56f && (prev == null || prev.bass > p.bass + 0.12f || p.energy < 0.64f) ->
                    SectionType.BREAKDOWN
                next != null && next.bass > p.bass + 0.16f && next.energy > 0.68f -> SectionType.BUILDUP
                p.bass >= 0.66f && p.energy >= 0.68f -> SectionType.DROP
                p.vocal >= 0.64f -> SectionType.VERSE_VOCAL
                else -> SectionType.GROOVE
            }
            SongSection(
                type = type,
                startMs = p.startMs,
                endMs = p.endMs,
                energy = p.energy,
                vocalDensity = p.vocal,
                bassDensity = p.bass
            )
        }

        val mixInMs = sections.firstOrNull { it.energy > 0.22f }?.startMs ?: firstBeatMs
        val dropMs = sections.firstOrNull { it.type == SectionType.DROP }?.startMs
            ?: sections.maxByOrNull { it.bassDensity * 0.6f + it.energy * 0.4f }?.startMs
            ?: (durationMs / 4)
        val breakdownMs = sections.firstOrNull { it.type == SectionType.BREAKDOWN }?.startMs
            ?: sections.filter { it.startMs > dropMs && it.startMs < (durationMs * 0.82).toLong() }
                .minByOrNull { it.bassDensity }?.startMs
            ?: (durationMs / 2)
        val grooveLoopMs = sections
            .filter { it.bassDensity >= 0.50f }
            .minByOrNull { it.vocalDensity }?.startMs
            ?: dropMs
        val mixOutMs = sections.lastOrNull { it.type == SectionType.OUTRO }?.startMs
            ?: sections.getOrNull((sections.size - 2).coerceAtLeast(0))?.startMs
            ?: (durationMs * 3) / 4

        val keyResult = if (knownCamelot != null && knownKeyName != null) {
            KeyEstimate(knownCamelot, knownKeyName, 1.0f)
        } else {
            estimateCamelotKey(pcmStereo, sampleRate)
        }

        val overallEnergy = (meanRms * 3.1f).coerceIn(0.18f, 1.0f)
        val vocalScore = (meanVocal * 2.2f).coerceIn(0.1f, 1.0f)

        val highlightOut = MusicalHighlightAnalyzer.analyze(
            pcmStereo = pcmStereo,
            sampleRate = sampleRate,
            bpm = bpm,
            bpmConfidence = tempoResult.bpmConfidence,
            firstBeatMs = firstBeatMs
        )

        val hotCues = listOf(
            HotCue(0, mixInMs, "INTRO", 0xFF00E5FF),
            HotCue(1, dropMs, "DROP", 0xFFFF5E3A),
            HotCue(2, breakdownMs, "CALMA", 0xFF38BDF8),
            HotCue(3, mixOutMs, "OUTRO", 0xFFA855F7)
        )

        return MusicalAnalysis(
            revision = rev,
            bpm = bpm,
            bpmConfidence = tempoResult.bpmConfidence,
            camelotKey = keyResult.camelot,
            musicalKey = keyResult.musicalKey,
            keyConfidence = keyResult.confidence,
            firstBeatMs = firstBeatMs,
            beatPhaseConfidence = tempoResult.phaseConfidence,
            mixInMs = mixInMs,
            dropMs = dropMs,
            breakdownMs = breakdownMs,
            grooveLoopMs = grooveLoopMs,
            mixOutMs = mixOutMs,
            energy = overallEnergy,
            vocalScore = vocalScore,
            sections = sections,
            waveform = normalizedWaveform,
            hotCues = hotCues,
            analysisVersion = com.auradj.ai.model.ANALYSIS_ALGO_VERSION,
            highlights = highlightOut.highlights,
            noveltyCurve = highlightOut.noveltyCurve,
            repetitionScoreGlobal = highlightOut.repetitionScoreGlobal
        )
    }

    private data class TempoEstimate(
        val bpm: Float,
        val bpmConfidence: Float,
        val firstBeatMs: Long,
        val phaseConfidence: Float
    )

    private data class KeyEstimate(
        val camelot: String,
        val musicalKey: String,
        val confidence: Float
    )

    /**
     * Multi-band onset autocorrelation with parabolic peak interpolation (eliminating integer-lag
     * quantization errors like 128 -> 129.2 BPM), range 70..195 BPM (supporting Salsa & Reggaeton),
     * and startOffset-compensated beat phase estimation.
     */
    private fun estimateBpmAndPhase(pcmStereo: ShortArray, sampleRate: Int): TempoEstimate {
        val totalFrames = pcmStereo.size / 2
        val hop = 256
        val maxAnalyzeFrames = min(totalFrames, sampleRate * 48)
        val startOffset = ((totalFrames - maxAnalyzeFrames) / 3).coerceAtLeast(0)
        val envLen = maxAnalyzeFrames / hop
        if (envLen < 200) return TempoEstimate(120.0f, 0.0f, 0L, 0.0f)

        val bassEnv = FloatArray(envLen)
        val fullEnv = FloatArray(envLen)
        val onset = FloatArray(envLen)
        var lp = 0f

        for (b in 0 until envLen) {
            var sumBass = 0f
            var sumFull = 0f
            val base = startOffset + b * hop
            var i = 0
            while (i < hop) {
                val idx = (base + i) * 2
                val mono = ((pcmStereo[idx] + pcmStereo[idx + 1]) * 0.5f) / 32768f
                lp += 0.045f * (mono - lp)
                sumBass += lp * lp
                sumFull += mono * mono
                i += 2
            }
            val n = hop / 2
            bassEnv[b] = sqrt(sumBass / n)
            fullEnv[b] = sqrt(sumFull / n)
            if (b > 0) {
                val dBass = max(0f, bassEnv[b] - bassEnv[b - 1])
                val dFull = max(0f, fullEnv[b] - fullEnv[b - 1])
                // Blend low-end kick onset (70%) + full-band percussion onset (30%, helps salsa/vallenato)
                onset[b] = dBass * 0.70f + dFull * 0.30f
            }
        }

        val onsetEnergy = onset.sum()
        if (onsetEnergy < 1e-3f) {
            return TempoEstimate(120.0f, 0.0f, 0L, 0.0f)
        }

        val envRate = sampleRate.toDouble() / hop.toDouble()
        // Evaluate lags spanning 70..195 BPM natively at 172.3 Hz envelope resolution
        val minLag = ((60.0 / 195.0) * envRate).toInt().coerceAtLeast(36)
        val maxLag = ((60.0 / 70.0) * envRate).toInt().coerceAtMost(envLen / 3)
        if (maxLag <= minLag + 2) return TempoEstimate(120.0f, 0.0f, 0L, 0.0f)

        val lagScores = FloatArray(maxLag + 1)
        var bestLag = minLag
        var bestScore = -1f
        val validScores = ArrayList<Float>(maxLag - minLag + 1)

        for (lag in minLag..maxLag) {
            var corr = 0f
            val limit = envLen - lag * 2
            if (limit <= 0) continue
            for (i in 0 until limit) {
                corr += onset[i] * (onset[i + lag] + 0.5f * onset[i + lag * 2])
            }
            val bpmCand = (60.0 * envRate) / lag
            val prior = 1.0f + 0.08f * exp(-((bpmCand - 122.0) / 55.0).pow(2)).toFloat()
            val score = (corr / limit) * prior
            lagScores[lag] = score
            validScores.add(score)
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }

        // Parabolic interpolation around bestLag for continuous sub-frame BPM accuracy
        var refinedLag = bestLag.toDouble()
        if (bestLag in (minLag + 1) until maxLag) {
            val y1 = lagScores[bestLag - 1].toDouble()
            val y2 = lagScores[bestLag].toDouble()
            val y3 = lagScores[bestLag + 1].toDouble()
            val denom = (y1 - 2.0 * y2 + y3)
            if (abs(denom) > 1e-12) {
                val delta = (0.5 * (y1 - y3) / denom).coerceIn(-0.5, 0.5)
                refinedLag = bestLag + delta
            }
        }

        var bpm = ((60.0 * envRate) / refinedLag).toFloat()
        if (bpm < 70f) bpm *= 2f
        if (bpm > 195f) bpm *= 0.5f
        bpm = (bpm * 10f).roundToInt() / 10f

        // Compute BPM confidence from peak-to-median autocorrelation SNR
        validScores.sort()
        val median = validScores[validScores.size / 2].coerceAtLeast(1e-7f)
        val peakRatio = bestScore / median
        val bpmConfidence = ((peakRatio - 1.15f) / 2.2f).coerceIn(0f, 1f)

        // Exact floating-point phase binning compensated for startOffset!
        val phaseBins = 64
        val phaseAccum = FloatArray(phaseBins)
        val beatPeriodFrames = (60.0 / bpm) * sampleRate
        for (i in 0 until envLen) {
            val absFrame = startOffset.toDouble() + i.toDouble() * hop
            val frac = ((absFrame % beatPeriodFrames) / beatPeriodFrames).coerceIn(0.0, 0.999999)
            val bin = (frac * phaseBins).toInt().coerceIn(0, phaseBins - 1)
            phaseAccum[bin] += onset[i]
        }

        var bestPhaseBin = 0
        var maxPhaseVal = -1f
        var sumPhaseVal = 0f
        for (p in 0 until phaseBins) {
            sumPhaseVal += phaseAccum[p]
            if (phaseAccum[p] > maxPhaseVal) {
                maxPhaseVal = phaseAccum[p]
                bestPhaseBin = p
            }
        }
        val meanPhaseVal = (sumPhaseVal / phaseBins).coerceAtLeast(1e-7f)
        val phaseConfidence = (((maxPhaseVal / meanPhaseVal) - 1.3f) / 3.5f).coerceIn(0f, 1f)
        val firstBeatFrame = (bestPhaseBin.toDouble() / phaseBins.toDouble()) * beatPeriodFrames
        val firstBeatMs = ((firstBeatFrame * 1000.0) / sampleRate).toLong().coerceAtLeast(0L)

        return TempoEstimate(bpm, bpmConfidence, firstBeatMs, phaseConfidence)
    }

    /**
     * Hann-windowed Goertzel chroma estimator evaluated at exact effective sample rate
     * (step = 2 -> fs_eff = sampleRate / 2, N_eff = 4096 -> 5.38 Hz/bin resolution)
     * with zero-mean Pearson correlation against Krumhansl profiles and confidence score.
     */
    private fun estimateCamelotKey(pcmStereo: ShortArray, sampleRate: Int): KeyEstimate {
        val totalFrames = pcmStereo.size / 2
        val rawWindowFrames = 8192 // step=2 -> effN = 4096 samples at effSampleRate = sampleRate / 2
        val effN = rawWindowFrames / 2
        val effSampleRate = sampleRate / 2.0
        if (totalFrames < rawWindowFrames) {
            return KeyEstimate("8A", "Am", 0.0f)
        }

        val numWindows = 14
        val chroma = FloatArray(12)
        val hann = FloatArray(effN) { n ->
            (0.5 * (1.0 - cos((2.0 * PI * n) / (effN - 1)))).toFloat()
        }

        for (w in 0 until numWindows) {
            val start = ((totalFrames.toLong() * (w + 1)) / (numWindows + 2))
                .toInt()
                .coerceIn(0, totalFrames - rawWindowFrames)
            for (pc in 0 until 12) {
                var energy = 0f
                for (octave in 3..5) {
                    val midi = 12 * (octave + 1) + pc
                    val freq = 440.0 * 2.0.pow((midi - 69) / 12.0)
                    if (freq >= effSampleRate * 0.45) continue
                    val omega = (2.0 * PI * freq) / effSampleRate
                    val coeff = (2.0 * cos(omega)).toFloat()
                    var q0: Float
                    var q1 = 0f
                    var q2 = 0f
                    for (n in 0 until effN) {
                        val idx = (start + n * 2) * 2
                        val s = (((pcmStereo[idx] + pcmStereo[idx + 1]) * 0.5f) / 32768f) * hann[n]
                        q0 = coeff * q1 - q2 + s
                        q2 = q1
                        q1 = q0
                    }
                    energy += (q1 * q1 + q2 * q2 - q1 * q2 * coeff).coerceAtLeast(0f)
                }
                chroma[pc] += sqrt(energy)
            }
        }

        val chromaMean = chroma.average().toFloat()
        var chromaVar = 0f
        for (i in 0 until 12) {
            val d = chroma[i] - chromaMean
            chromaVar += d * d
        }
        if (chromaVar < 1e-8f) {
            return KeyEstimate("8A", "Am", 0.0f)
        }
        val chromaStd = sqrt(chromaVar)

        val majMean = majorProfile.average().toFloat()
        val majStd = sqrt(majorProfile.sumOf { ((it - majMean) * (it - majMean)).toDouble() }).toFloat()
        val minMean = minorProfile.average().toFloat()
        val minStd = sqrt(minorProfile.sumOf { ((it - minMean) * (it - minMean)).toDouble() }).toFloat()

        var bestScore = Float.NEGATIVE_INFINITY
        var secondBest = Float.NEGATIVE_INFINITY
        var bestCamelot = "8A"
        var bestName = "Am"

        fun consider(score: Float, camelot: String, name: String) {
            if (score > bestScore) {
                secondBest = bestScore
                bestScore = score
                bestCamelot = camelot
                bestName = name
            } else if (score > secondBest) {
                secondBest = score
            }
        }

        for (root in 0 until 12) {
            var majNum = 0f
            var minNum = 0f
            for (i in 0 until 12) {
                val c = chroma[(root + i) % 12] - chromaMean
                majNum += c * (majorProfile[i] - majMean)
                minNum += c * (minorProfile[i] - minMean)
            }
            consider(majNum / (chromaStd * majStd), majorCamelot[root], "${noteNames[root]} Maj")
            consider(minNum / (chromaStd * minStd), minorCamelot[root], "${noteNames[root]}m")
        }

        val margin = (bestScore - secondBest).coerceAtLeast(0f)
        val confidence = ((bestScore.coerceAtLeast(0f) * 0.65f) + (margin * 2.2f)).coerceIn(0f, 1f)
        return KeyEstimate(bestCamelot, bestName, confidence)
    }

    /**
     * Evaluates musical mix compatibility between two tracks.
     * STRICTLY returns null if either track is not in [AnalysisState.READY] (never uses fictional defaults).
     */
    fun computeMixCompatibility(current: TrackInfo, candidate: TrackInfo): MixCompatibility? {
        val curA = current.analysis ?: return null
        val candA = candidate.analysis ?: return null
        if (!current.isAnalysisReady || !candidate.isAnalysisReady) return null

        val syncDecision = SyncPolicy.evaluate(
            masterEffectiveBpm = curA.bpm,
            targetBaseBpm = candA.bpm,
            masterConfidence = curA.bpmConfidence,
            targetConfidence = candA.bpmConfidence,
            mode = SyncMode.AUTO_DJ
        )

        val absSemi = abs(syncDecision.semitoneShift)
        val bpmScore = when {
            syncDecision.canSync && absSemi <= 0.35f -> 100
            syncDecision.canSync && absSemi <= 0.70f -> 92
            syncDecision.canSync -> 84
            absSemi <= 1.8f -> 64
            absSemi <= 3.0f -> 45
            else -> 25
        }

        val harmonic = camelotCompatibility(curA.camelotKey, candA.camelotKey)
        val keyReliability = min(curA.keyConfidence, candA.keyConfidence).coerceIn(0f, 1f)
        // Blend harmonic score toward neutral (70) when key confidence is low
        val effectiveHarmonicScore = (harmonic.first * keyReliability + 70f * (1f - keyReliability)).roundToInt()
        val harmonicWeight = 0.20f + 0.25f * keyReliability // 20%..45%
        val bpmWeight = 1.0f - harmonicWeight

        val total = (effectiveHarmonicScore * harmonicWeight + bpmScore * bpmWeight).roundToInt().coerceIn(20, 99)
        val bpmDelta = candA.bpm - curA.bpm
        val bpmSign = if (bpmDelta >= 0f) "+" else ""
        val reason = "${harmonic.second} • ${curA.camelotKey}→${candA.camelotKey} • $bpmSign${"%.1f".format(bpmDelta)} BPM"

        return MixCompatibility(
            score = total,
            harmonicScore = effectiveHarmonicScore,
            bpmScore = bpmScore,
            syncDecision = syncDecision,
            reason = reason
        )
    }

    fun camelotCompatibility(k1: String, k2: String): Pair<Int, String> {
        val n1 = k1.dropLast(1).toIntOrNull() ?: return 70 to "Flujo libre"
        val m1 = k1.lastOrNull() ?: 'A'
        val n2 = k2.dropLast(1).toIntOrNull() ?: return 70 to "Flujo libre"
        val m2 = k2.lastOrNull() ?: 'A'

        val dist = min((n1 - n2 + 12) % 12, (n2 - n1 + 12) % 12)
        return when {
            n1 == n2 && m1 == m2 -> 100 to "Armonía perfecta"
            n1 == n2 && m1 != m2 -> 94 to "Cambio relativo"
            dist == 1 && m1 == m2 -> 92 to "Mezcla armónica"
            dist == 2 && m1 == m2 -> 80 to "Subida de energía"
            dist == 1 && m1 != m2 -> 75 to "Puente armónico"
            else -> 58 to "Contraste creativo"
        }
    }
}
