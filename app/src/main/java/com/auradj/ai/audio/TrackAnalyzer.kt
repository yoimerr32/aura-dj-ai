package com.auradj.ai.audio

import com.auradj.ai.model.HotCue
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.WaveformColumn
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class TrackAnalysisResult(
    val bpm: Float,
    val camelotKey: String,
    val musicalKey: String,
    val firstBeatMs: Long,
    val mixInMs: Long,
    val dropMs: Long,
    val breakdownMs: Long,
    val grooveLoopMs: Long,
    val mixOutMs: Long,
    val energy: Float,
    val vocalScore: Float,
    val sections: List<SongSection>,
    val waveform: List<WaveformColumn>,
    val hotCues: List<HotCue>
)

/**
 * Musical Structure & DSP Track Analyzer:
 * Detects BPM, beat phase, Camelot key, 3-band RGB waveform, vocal presence,
 * and phrase-aligned song anatomy (Intro, Verse/Vocal, Build-up, Drop, Breakdown/"Calmita", Groove, Outro).
 */
object TrackAnalyzer {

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
    ): TrackAnalysisResult {
        val totalFrames = pcmStereo.size / 2
        val durationMs = (totalFrames * 1000L) / sampleRate
        if (totalFrames < sampleRate * 2) {
            return TrackAnalysisResult(
                bpm = knownBpm ?: 124f,
                camelotKey = knownCamelot ?: "8A",
                musicalKey = knownKeyName ?: "Am",
                firstBeatMs = 0L,
                mixInMs = 0L,
                dropMs = durationMs / 3,
                breakdownMs = durationMs / 2,
                grooveLoopMs = 0L,
                mixOutMs = (durationMs * 3) / 4,
                energy = 0.65f,
                vocalScore = 0.5f,
                sections = listOf(SongSection(SectionType.GROOVE, 0L, durationMs, 0.7f, 0.5f, 0.7f)),
                waveform = List(160) { WaveformColumn(0.3f, 0.3f, 0.2f, 0.3f, 0.3f) },
                hotCues = emptyList()
            )
        }

        // 1. Build 3-band RGB waveform + center-vocal presence profile (280 columns)
        val columnsCount = 280
        val framesPerCol = max(1, totalFrames / columnsCount)
        val rawCols = ArrayList<WaveformColumn>(columnsCount)

        val lpAlpha = 0.038f
        val hpAlpha = 0.35f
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
                val mono = (l + r) * 0.5f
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

        // 2. BPM & First Beat Phase
        val (bpm, firstBeatMs) = if (knownBpm != null && knownBpm > 50f) {
            knownBpm to 0L
        } else {
            estimateBpmAndPhase(pcmStereo, sampleRate)
        }

        // 3. Phrase-Aligned Musical Structure Segmentation (4-bar blocks)
        val msPerBar = (60000.0 / bpm.coerceIn(70f, 180f)) * 4.0
        val phraseMs = (msPerBar * 4.0).toLong().coerceAtLeast(4000L) // 4-bar phrases (~7-10s)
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

        // Classify each 4-bar phrase musically!
        val sections = rawPhrases.mapIndexed { i, p ->
            val next = rawPhrases.getOrNull(i + 1)
            val prev = rawPhrases.getOrNull(i - 1)
            val posFrac = i.toFloat() / numPhrases.toFloat()

            val type = when {
                // Intro at start if lower energy/bass
                i == 0 && (p.energy < 0.76f || p.bass < 0.65f) -> SectionType.INTRO
                // Outro near end when energy/bass tapers
                posFrac >= 0.80f && (p.energy < 0.78f || i == numPhrases - 1) -> SectionType.OUTRO
                // Mid-song Breakdown ("la calmita"): clear drop in bass/kick energy after an energetic section!
                posFrac in 0.25f..0.78f && p.bass < 0.56f && (prev == null || prev.bass > p.bass + 0.12f || p.energy < 0.64f) ->
                    SectionType.BREAKDOWN
                // Build-up right before a big surge in bass/energy
                next != null && next.bass > p.bass + 0.16f && next.energy > 0.68f -> SectionType.BUILDUP
                // Main Drop / Chorus: high bass + high energy
                p.bass >= 0.66f && p.energy >= 0.68f -> SectionType.DROP
                // Vocal verse: prominent center vocal energy
                p.vocal >= 0.64f -> SectionType.VERSE_VOCAL
                // Clean instrumental groove (awesome for 3-deck bridge loops!)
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

        // Extract key structural landmarks for the AI DJ Director
        val mixInMs = sections.firstOrNull { it.energy > 0.22f }?.startMs ?: firstBeatMs
        val dropMs = sections.firstOrNull { it.type == SectionType.DROP }?.startMs
            ?: sections.maxByOrNull { it.bassDensity * 0.6f + it.energy * 0.4f }?.startMs
            ?: (durationMs / 4)
        val breakdownMs = sections.firstOrNull { it.type == SectionType.BREAKDOWN }?.startMs
            ?: sections.filter { it.startMs > dropMs && it.startMs < (durationMs * 0.82).toLong() }
                .minByOrNull { it.bassDensity }?.startMs
            ?: (durationMs / 2)
        // Best rhythmic/low-vocal groove section for Deck C 3-deck bridging
        val grooveLoopMs = sections
            .filter { it.bassDensity >= 0.50f }
            .minByOrNull { it.vocalDensity }?.startMs
            ?: dropMs
        val mixOutMs = sections.lastOrNull { it.type == SectionType.OUTRO }?.startMs
            ?: sections.getOrNull((sections.size - 2).coerceAtLeast(0))?.startMs
            ?: (durationMs * 3) / 4

        val (camelot, keyName) = if (knownCamelot != null && knownKeyName != null) {
            knownCamelot to knownKeyName
        } else {
            estimateCamelotKey(pcmStereo, sampleRate)
        }

        val overallEnergy = (meanRms * 3.1f).coerceIn(0.18f, 1.0f)
        val vocalScore = (meanVocal * 2.2f).coerceIn(0.1f, 1.0f)

        val hotCues = listOf(
            HotCue(0, mixInMs, "INTRO", 0xFF00E5FF),
            HotCue(1, dropMs, "DROP", 0xFFFF5E3A),
            HotCue(2, breakdownMs, "CALMA", 0xFF38BDF8),
            HotCue(3, mixOutMs, "OUTRO", 0xFFA855F7)
        )

        return TrackAnalysisResult(
            bpm = bpm,
            camelotKey = camelot,
            musicalKey = keyName,
            firstBeatMs = firstBeatMs,
            mixInMs = mixInMs,
            dropMs = dropMs,
            breakdownMs = breakdownMs,
            grooveLoopMs = grooveLoopMs,
            mixOutMs = mixOutMs,
            energy = overallEnergy,
            vocalScore = vocalScore,
            sections = sections,
            waveform = normalizedWaveform,
            hotCues = hotCues
        )
    }

    private fun estimateBpmAndPhase(pcmStereo: ShortArray, sampleRate: Int): Pair<Float, Long> {
        val totalFrames = pcmStereo.size / 2
        val hop = 512
        val maxAnalyzeFrames = min(totalFrames, sampleRate * 48)
        val startOffset = ((totalFrames - maxAnalyzeFrames) / 3).coerceAtLeast(0)
        val envLen = maxAnalyzeFrames / hop
        if (envLen < 120) return 124.0f to 0L

        val bassEnv = FloatArray(envLen)
        val onset = FloatArray(envLen)
        var lp = 0f

        for (b in 0 until envLen) {
            var sum = 0f
            val base = startOffset + b * hop
            var i = 0
            while (i < hop) {
                val idx = (base + i) * 2
                val mono = ((pcmStereo[idx] + pcmStereo[idx + 1]) * 0.5f) / 32768f
                lp += 0.045f * (mono - lp)
                sum += lp * lp
                i += 2
            }
            bassEnv[b] = sqrt(sum / (hop / 2))
            onset[b] = if (b > 0) max(0f, bassEnv[b] - bassEnv[b - 1]) else 0f
        }

        val envRate = sampleRate.toFloat() / hop.toFloat()
        val minLag = ((60f / 168f) * envRate).toInt().coerceAtLeast(15)
        val maxLag = ((60f / 74f) * envRate).toInt().coerceAtMost(envLen / 3)

        var bestLag = ((60f / 124f) * envRate).toInt()
        var bestScore = -1f

        for (lag in minLag..maxLag) {
            var corr = 0f
            val limit = envLen - lag * 2
            if (limit <= 0) continue
            for (i in 0 until limit) {
                corr += onset[i] * (onset[i + lag] + 0.5f * onset[i + lag * 2])
            }
            val bpmCand = (60f * envRate) / lag
            val prior = 1.0f + 0.16f * exp(-((bpmCand - 120f) / 36f).pow(2))
            val score = (corr / limit) * prior
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }

        var bpm = (60f * envRate) / bestLag
        if (bpm < 82f) bpm *= 2f
        if (bpm > 166f) bpm *= 0.5f
        bpm = (bpm * 10f).roundToInt() / 10f

        val beatSamples = ((60f / bpm) * envRate).roundToInt().coerceAtLeast(10)
        val phaseAccum = FloatArray(beatSamples)
        for (i in 0 until envLen) {
            phaseAccum[i % beatSamples] += onset[i]
        }
        var bestPhaseBin = 0
        var maxPhaseVal = -1f
        for (p in 0 until beatSamples) {
            if (phaseAccum[p] > maxPhaseVal) {
                maxPhaseVal = phaseAccum[p]
                bestPhaseBin = p
            }
        }
        val firstBeatMs = ((bestPhaseBin * hop * 1000.0) / sampleRate).toLong()
        return bpm to firstBeatMs
    }

    private fun estimateCamelotKey(pcmStereo: ShortArray, sampleRate: Int): Pair<String, String> {
        val totalFrames = pcmStereo.size / 2
        val windowLen = 4096
        val numWindows = 14
        val chroma = FloatArray(12)

        for (w in 0 until numWindows) {
            val start = ((totalFrames * (w + 1)) / (numWindows + 2)).coerceAtMost((totalFrames - windowLen).coerceAtLeast(0))
            for (pc in 0 until 12) {
                var energy = 0f
                for (octave in 3..4) {
                    val midi = 12 * (octave + 1) + pc
                    val freq = 440.0 * 2.0.pow((midi - 69) / 12.0)
                    val k = ((windowLen * freq) / sampleRate).roundToInt()
                    val omega = (2.0 * PI * k) / windowLen
                    val coeff = (2.0 * cos(omega)).toFloat()
                    var q0: Float
                    var q1 = 0f
                    var q2 = 0f
                    var i = 0
                    while (i < windowLen) {
                        val idx = (start + i) * 2
                        val s = ((pcmStereo[idx] + pcmStereo[idx + 1]) * 0.5f) / 32768f
                        q0 = coeff * q1 - q2 + s
                        q2 = q1
                        q1 = q0
                        i += 2
                    }
                    energy += (q1 * q1 + q2 * q2 - q1 * q2 * coeff).coerceAtLeast(0f)
                }
                chroma[pc] += sqrt(energy)
            }
        }

        var bestScore = Float.NEGATIVE_INFINITY
        var bestCamelot = "8A"
        var bestName = "Am"

        for (root in 0 until 12) {
            var majCorr = 0f
            var minCorr = 0f
            for (i in 0 until 12) {
                val c = chroma[(root + i) % 12]
                majCorr += c * majorProfile[i]
                minCorr += c * minorProfile[i]
            }
            if (majCorr > bestScore) {
                bestScore = majCorr
                bestCamelot = majorCamelot[root]
                bestName = "${noteNames[root]} Maj"
            }
            if (minCorr > bestScore) {
                bestScore = minCorr
                bestCamelot = minorCamelot[root]
                bestName = "${noteNames[root]}m"
            }
        }
        return bestCamelot to bestName
    }

    fun computeMixCompatibility(current: TrackInfo, candidate: TrackInfo): Pair<Int, String> {
        val harmonic = camelotCompatibility(current.camelotKey, candidate.camelotKey)
        val bpmRatio = max(current.bpm, candidate.bpm) / min(current.bpm, candidate.bpm).coerceAtLeast(1f)
        val bpmDelta = abs(current.bpm - candidate.bpm)

        val bpmScore = when {
            bpmDelta <= 3f -> 100
            bpmDelta <= 6f -> 90
            bpmDelta <= 10f -> 76
            bpmRatio in 1.92f..2.08f -> 82
            else -> (55 - (bpmDelta - 10f) * 1.4f).roundToInt().coerceIn(22, 60)
        }

        val total = (harmonic.first * 0.45f + bpmScore * 0.55f).roundToInt().coerceIn(25, 99)
        val bpmSign = if (candidate.bpm >= current.bpm) "+" else ""
        val reason = "${harmonic.second} • ${current.camelotKey}→${candidate.camelotKey} • $bpmSign${"%.1f".format(candidate.bpm - current.bpm)} BPM"
        return total to reason
    }

    private fun camelotCompatibility(k1: String, k2: String): Pair<Int, String> {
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
