package com.auradj.ai.audio

import com.auradj.ai.model.HotCue
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import com.auradj.ai.model.WaveformColumn
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class TrackAnalysisResult(
    val bpm: Float,
    val camelotKey: String,
    val musicalKey: String,
    val firstBeatMs: Long,
    val mixInMs: Long,
    val dropMs: Long,
    val mixOutMs: Long,
    val energy: Float,
    val waveform: List<WaveformColumn>,
    val hotCues: List<HotCue>
)

/**
 * DSP audio analyzer: extracts BPM, beat phase grid, 3-band RGB waveform,
 * musical key (Camelot wheel), energy profile, and smart DJ cue points.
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
        if (totalFrames < sampleRate) {
            return TrackAnalysisResult(
                bpm = knownBpm ?: 124f,
                camelotKey = knownCamelot ?: "8A",
                musicalKey = knownKeyName ?: "Am",
                firstBeatMs = 0L,
                mixInMs = 0L,
                dropMs = durationMs / 3,
                mixOutMs = (durationMs * 3) / 4,
                energy = 0.6f,
                waveform = List(160) { WaveformColumn(0.3f, 0.3f, 0.2f, 0.3f) },
                hotCues = emptyList()
            )
        }

        // 1. Build 3-band RGB waveform (280 columns) + energy timeline
        val columnsCount = 280
        val framesPerCol = max(1, totalFrames / columnsCount)
        val waveform = ArrayList<WaveformColumn>(columnsCount)

        // Lightweight 1-pole crossover states
        val lpAlpha = 0.038f  // ~260 Hz low band
        val hpAlpha = 0.35f   // ~2800 Hz high band
        var lpState = 0f
        var hpLpState = 0f
        var maxPeakGlobal = 0.01f
        val colRms = FloatArray(columnsCount)

        for (c in 0 until columnsCount) {
            val startFrame = c * framesPerCol
            val endFrame = min(totalFrames, startFrame + framesPerCol)
            // Stride by 4 for fast analysis without losing accuracy
            var sumLow = 0f
            var sumMid = 0f
            var sumHigh = 0f
            var peak = 0f
            var count = 0

            var f = startFrame
            while (f < endFrame) {
                val idx = f * 2
                val mono = ((pcmStereo[idx] + pcmStereo[idx + 1]) * 0.5f) / 32768f
                val absM = abs(mono)
                if (absM > peak) peak = absM

                lpState += lpAlpha * (mono - lpState)
                hpLpState += hpAlpha * (mono - hpLpState)
                val low = lpState
                val high = mono - hpLpState
                val mid = mono - low - high

                sumLow += low * low
                sumMid += mid * mid
                sumHigh += high * high
                count++
                f += 4
            }
            val inv = if (count > 0) 1f / count else 1f
            val rLow = sqrt(sumLow * inv)
            val rMid = sqrt(sumMid * inv)
            val rHigh = sqrt(sumHigh * inv)
            colRms[c] = sqrt((sumLow + sumMid + sumHigh) * inv)
            if (peak > maxPeakGlobal) maxPeakGlobal = peak
            waveform.add(WaveformColumn(rLow, rMid, rHigh, peak))
        }

        // Normalize waveform columns cleanly for crisp visualization
        val normScale = 1f / max(0.15f, maxPeakGlobal)
        val normalizedWaveform = waveform.map { col ->
            val maxBand = max(0.05f, max(col.low, max(col.mid, col.high)))
            WaveformColumn(
                low = (col.low / maxBand * col.peak * normScale).coerceIn(0.04f, 1f),
                mid = (col.mid / maxBand * col.peak * normScale).coerceIn(0.04f, 1f),
                high = (col.high / maxBand * col.peak * normScale).coerceIn(0.04f, 1f),
                peak = (col.peak * normScale).coerceIn(0.05f, 1f)
            )
        }

        // 2. Estimate BPM and downbeat phase using onset flux autocorrelation
        val (bpm, firstBeatMs) = if (knownBpm != null && knownBpm > 50f) {
            knownBpm to 0L
        } else {
            estimateBpmAndPhase(pcmStereo, sampleRate)
        }

        // 3. Detect smart mix points (Mix-In, Drop, Mix-Out) aligned to phrase bars
        val meanEnergy = colRms.average().toFloat().coerceAtLeast(0.01f)
        val overallEnergy = (meanEnergy * 3.1f).coerceIn(0.15f, 1.0f)

        // Mix-In: first column that crosses 28% of average energy (skipping dead silence)
        var mixInCol = 0
        for (c in 0 until columnsCount / 3) {
            if (colRms[c] > meanEnergy * 0.28f) {
                mixInCol = c
                break
            }
        }
        val rawMixInMs = (mixInCol.toLong() * durationMs) / columnsCount

        // Drop: highest 6-column energy jump in the first 65% of the track
        var bestDropCol = (columnsCount * 0.28f).toInt()
        var bestDropScore = -1f
        for (c in (columnsCount * 0.12f).toInt() until (columnsCount * 0.65f).toInt()) {
            val prevAvg = (max(0, c - 6) until c).map { colRms[it] }.average().toFloat()
            val nextAvg = (c until min(columnsCount, c + 8)).map { colRms[it] }.average().toFloat()
            val score = nextAvg * 1.4f + (nextAvg - prevAvg) * 1.8f
            if (score > bestDropScore) {
                bestDropScore = score
                bestDropCol = c
            }
        }
        val rawDropMs = (bestDropCol.toLong() * durationMs) / columnsCount

        // Mix-Out: ~76% into track or where energy tapers off in last 30%
        val targetOutMin = (columnsCount * 0.68f).toInt()
        val targetOutMax = (columnsCount * 0.86f).toInt()
        var mixOutCol = (columnsCount * 0.76f).toInt()
        for (c in targetOutMin until targetOutMax) {
            if (colRms[c] < meanEnergy * 0.82f) {
                mixOutCol = c
                break
            }
        }
        val rawMixOutMs = ((mixOutCol.toLong() * durationMs) / columnsCount)
            .coerceIn(durationMs / 2, (durationMs - 9000L).coerceAtLeast(durationMs / 2))

        val msPerBar = (60000.0 / bpm.coerceIn(70f, 175f)) * 4.0
        fun snapToBar(ms: Long): Long {
            val bars = ((ms - firstBeatMs) / msPerBar).roundToInt().coerceAtLeast(0)
            return (firstBeatMs + (bars * msPerBar).toLong()).coerceIn(0L, (durationMs - 1000L).coerceAtLeast(0L))
        }

        val mixInMs = if (rawMixInMs < 1500L) firstBeatMs else snapToBar(rawMixInMs)
        val dropMs = snapToBar(rawDropMs)
        val mixOutMs = snapToBar(rawMixOutMs)
        val buildMs = snapToBar((dropMs - (msPerBar * 4).toLong()).coerceAtLeast(mixInMs))

        // 4. Musical Key & Camelot detection
        val (camelot, keyName) = if (knownCamelot != null && knownKeyName != null) {
            knownCamelot to knownKeyName
        } else {
            estimateCamelotKey(pcmStereo, sampleRate)
        }

        // 5. Smart 4 Hot Cues (Intro, Build, Drop, Outro)
        val hotCues = listOf(
            HotCue(0, mixInMs, "INTRO", 0xFF00E5FF),
            HotCue(1, buildMs, "BUILD", 0xFFF59E0B),
            HotCue(2, dropMs, "DROP", 0xFFFF5E3A),
            HotCue(3, mixOutMs, "OUTRO", 0xFFA855F7)
        )

        return TrackAnalysisResult(
            bpm = bpm,
            camelotKey = camelot,
            musicalKey = keyName,
            firstBeatMs = firstBeatMs,
            mixInMs = mixInMs,
            dropMs = dropMs,
            mixOutMs = mixOutMs,
            energy = overallEnergy,
            waveform = normalizedWaveform,
            hotCues = hotCues
        )
    }

    private fun estimateBpmAndPhase(pcmStereo: ShortArray, sampleRate: Int): Pair<Float, Long> {
        val totalFrames = pcmStereo.size / 2
        val hop = 512
        // Analyze up to 45 seconds from the core middle of the track
        val maxAnalyzeFrames = min(totalFrames, sampleRate * 45)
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
                lp += 0.045f * (mono - lp) // Isolate kick/bass transients
                sum += lp * lp
                i += 2
            }
            bassEnv[b] = sqrt(sum / (hop / 2))
            onset[b] = if (b > 0) max(0f, bassEnv[b] - bassEnv[b - 1]) else 0f
        }

        val envRate = sampleRate.toFloat() / hop.toFloat() // ~86.13 Hz
        val minLag = ((60f / 166f) * envRate).toInt().coerceAtLeast(15)
        val maxLag = ((60f / 76f) * envRate).toInt().coerceAtMost(envLen / 3)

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
            // Subtle club-tempo prior centered around 122 BPM so half/double errors are rare
            val prior = 1.0f + 0.18f * kotlin.math.exp(-((bpmCand - 122f) / 34f).pow(2))
            val score = (corr / limit) * prior
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }

        var bpm = (60f * envRate) / bestLag
        if (bpm < 82f) bpm *= 2f
        if (bpm > 165f) bpm *= 0.5f
        // Round to clean 0.1 BPM precision
        bpm = (bpm * 10f).roundToInt() / 10f

        // Estimate first beat phase offset by finding max onset alignment modulo beat lag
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

        // Sample 14 windows across the track body and run Goertzel DFT on octaves 3 & 4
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

    /**
     * Evaluates DJ harmonic + tempo compatibility (0..100%) between two tracks
     * using the Camelot Wheel + BPM proximity.
     */
    fun computeMixCompatibility(current: TrackInfo, candidate: TrackInfo): Pair<Int, String> {
        val harmonic = camelotCompatibility(current.camelotKey, candidate.camelotKey)
        val bpmRatio = max(current.bpm, candidate.bpm) / min(current.bpm, candidate.bpm).coerceAtLeast(1f)
        val bpmDelta = abs(current.bpm - candidate.bpm)

        val bpmScore = when {
            bpmDelta <= 3f -> 100
            bpmDelta <= 6f -> 90
            bpmDelta <= 10f -> 76
            bpmRatio in 1.92f..2.08f -> 82 // Double-time match
            else -> (55 - (bpmDelta - 10f) * 1.4f).roundToInt().coerceIn(20, 60)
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
            else -> 58 to "Contraste tonal"
        }
    }
}
