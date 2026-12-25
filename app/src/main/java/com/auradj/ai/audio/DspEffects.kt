package com.auradj.ai.audio

import com.auradj.ai.model.BeatFxType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Stereo biquad filter (Audio EQ Cookbook) with zero per-sample allocations.
 */
class StereoBiquad {
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f

    private var z1L = 0f
    private var z2L = 0f
    private var z1R = 0f
    private var z2R = 0f

    fun reset() {
        z1L = 0f; z2L = 0f
        z1R = 0f; z2R = 0f
    }

    fun setBypass() {
        b0 = 1f; b1 = 0f; b2 = 0f; a1 = 0f; a2 = 0f
    }

    fun setLowShelf(sampleRate: Float, freq: Float, gainDb: Float, slope: Float = 0.85f) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sampleRate
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

        val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
        b0 = ((a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0).toFloat()
        b1 = ((2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)) / a0).toFloat()
        b2 = ((a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0).toFloat()
        a1 = ((-2.0 * ((a - 1.0) + (a + 1.0) * cosW0)) / a0).toFloat()
        a2 = (((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat()
    }

    fun setHighShelf(sampleRate: Float, freq: Float, gainDb: Float, slope: Float = 0.85f) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sampleRate
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

        val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
        b0 = ((a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0).toFloat()
        b1 = ((-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)) / a0).toFloat()
        b2 = ((a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0).toFloat()
        a1 = ((2.0 * ((a - 1.0) - (a + 1.0) * cosW0)) / a0).toFloat()
        a2 = (((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat()
    }

    fun setPeaking(sampleRate: Float, freq: Float, gainDb: Float, q: Float = 0.9f) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)

        val a0 = 1.0 + alpha / a
        b0 = ((1.0 + alpha * a) / a0).toFloat()
        b1 = ((-2.0 * cosW0) / a0).toFloat()
        b2 = ((1.0 - alpha * a) / a0).toFloat()
        a1 = ((-2.0 * cosW0) / a0).toFloat()
        a2 = ((1.0 - alpha / a) / a0).toFloat()
    }

    fun setLowPass(sampleRate: Float, freq: Float, q: Float = 1.1f) {
        val clamped = freq.coerceIn(40f, sampleRate * 0.45f)
        val w0 = 2.0 * PI * clamped / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)

        val a0 = 1.0 + alpha
        b0 = (((1.0 - cosW0) * 0.5) / a0).toFloat()
        b1 = ((1.0 - cosW0) / a0).toFloat()
        b2 = (((1.0 - cosW0) * 0.5) / a0).toFloat()
        a1 = ((-2.0 * cosW0) / a0).toFloat()
        a2 = ((1.0 - alpha) / a0).toFloat()
    }

    fun setHighPass(sampleRate: Float, freq: Float, q: Float = 1.1f) {
        val clamped = freq.coerceIn(25f, sampleRate * 0.45f)
        val w0 = 2.0 * PI * clamped / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)

        val a0 = 1.0 + alpha
        b0 = (((1.0 + cosW0) * 0.5) / a0).toFloat()
        b1 = (-(1.0 + cosW0) / a0).toFloat()
        b2 = (((1.0 + cosW0) * 0.5) / a0).toFloat()
        a1 = ((-2.0 * cosW0) / a0).toFloat()
        a2 = ((1.0 - alpha) / a0).toFloat()
    }

    fun setBandPass(sampleRate: Float, freq: Float, q: Float = 1.2f) {
        val clamped = freq.coerceIn(60f, sampleRate * 0.44f)
        val w0 = 2.0 * PI * clamped / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)

        val a0 = 1.0 + alpha
        b0 = (alpha / a0).toFloat()
        b1 = 0f
        b2 = (-alpha / a0).toFloat()
        a1 = ((-2.0 * cosW0) / a0).toFloat()
        a2 = ((1.0 - alpha) / a0).toFloat()
    }

    fun processLeft(x: Float): Float {
        val y = b0 * x + z1L
        z1L = b1 * x - a1 * y + z2L
        z2L = b2 * x - a2 * y
        if (abs(z1L) < 1e-18f) z1L = 0f
        if (abs(z2L) < 1e-18f) z2L = 0f
        return y
    }

    fun processRight(x: Float): Float {
        val y = b0 * x + z1R
        z1R = b1 * x - a1 * y + z2R
        z2R = b2 * x - a2 * y
        if (abs(z1R) < 1e-18f) z1R = 0f
        if (abs(z2R) < 1e-18f) z2R = 0f
        return y
    }
}

/**
 * Real-time zero-latency 3-Stem Separator per deck (VOCAL / MELODY / BEAT+BASS).
 * Uses Linkwitz/Butterworth frequency splitting + Stereo Mid/Side Center-Vocal Extraction
 * so muting VOCAL removes lead center vocals while keeping punchy mono kicks/bass & stereo groove intact!
 */
class RealTimeStemSeparator(sampleRate: Float = 44100f) {
    private val lowSplit = StereoBiquad().apply { setLowPass(sampleRate, 235f, 0.78f) }
    private val highSplit = StereoBiquad().apply { setHighPass(sampleRate, 4400f, 0.78f) }
    private val vocalFormant = StereoBiquad().apply { setBandPass(sampleRate, 1350f, 0.62f) }

    // Smoothed gains so instant AI vocal swaps never click
    private var curVocal = 1f
    private var curMelody = 1f
    private var curBeat = 1f

    fun reset() {
        lowSplit.reset()
        highSplit.reset()
        vocalFormant.reset()
        curVocal = 1f
        curMelody = 1f
        curBeat = 1f
    }

    fun processBlock(
        left: FloatArray,
        right: FloatArray,
        frames: Int,
        targetVocal: Float,
        targetMelody: Float,
        targetBeat: Float
    ) {
        val tv = targetVocal.coerceIn(0f, 1.35f)
        val tm = targetMelody.coerceIn(0f, 1.35f)
        val tb = targetBeat.coerceIn(0f, 1.35f)

        // Fast bypass when all stems are neutral
        if (abs(tv - 1f) < 0.01f && abs(tm - 1f) < 0.01f && abs(tb - 1f) < 0.01f &&
            abs(curVocal - 1f) < 0.01f && abs(curMelody - 1f) < 0.01f && abs(curBeat - 1f) < 0.01f
        ) {
            return
        }

        for (i in 0 until frames) {
            curVocal += 0.008f * (tv - curVocal)
            curMelody += 0.008f * (tm - curMelody)
            curBeat += 0.008f * (tb - curBeat)

            val xL = left[i]
            val xR = right[i]

            // 1. Sub/Kick Low Band (<235 Hz) -> BEAT STEM
            val lowL = lowSplit.processLeft(xL)
            val lowR = lowSplit.processRight(xR)

            // 2. High Hat / Air Band (>4400 Hz) -> shared between BEAT & MELODY/VOCAL air
            val hiL = highSplit.processLeft(xL)
            val hiR = highSplit.processRight(xR)

            // 3. Core Mid Band (235 Hz - 4400 Hz) -> Mid/Side decomposition
            val midL = xL - lowL - hiL
            val midR = xR - lowR - hiR

            val centerMid = (midL + midR) * 0.5f
            val sideMid = (midL - midR) * 0.5f

            // Center formant vocal extraction (300Hz - 3800Hz mono center)
            val vocalCore = vocalFormant.processLeft(centerMid)
            val nonVocalCenter = centerMid - vocalCore

            // Recombine stems cleanly:
            // - Beat stem = full Low kick/sub + 60% of high hats + subtle percussive center transient
            // - Vocal stem = center vocal formant core (+ slight vocal air presence when soloed)
            // - Melody/Inst stem = wide Stereo Side mids + non-vocal center mids + 40% high sparkle
            val beatHiGain = (curBeat * 0.62f + curMelody * 0.28f + curVocal * 0.10f)
            val outMidCenter = vocalCore * curVocal + nonVocalCenter * (curMelody * 0.65f + curBeat * 0.35f)
            val outMidSide = sideMid * curMelody

            // Subtle loudness compensation when vocal is soloed (acapella mode) so it cuts cleanly over another beat!
            val vocalBoost = if (curBeat < 0.25f && curVocal > 0.7f) 1.32f else 1.0f

            left[i] = lowL * curBeat + (outMidCenter + outMidSide) * vocalBoost + hiL * beatHiGain
            right[i] = lowR * curBeat + (outMidCenter - outMidSide) * vocalBoost + hiR * beatHiGain
        }
    }
}

/**
 * 3-Band DJ Isolator EQ + Pioneer-style Color FX Resonant Filter.
 */
class DeckToneProcessor(private val sampleRate: Float = 44100f) {
    private val lowShelf = StereoBiquad()
    private val midPeak = StereoBiquad()
    private val highShelf = StereoBiquad()
    private val colorFilter = StereoBiquad()

    private var lastLow = -1f
    private var lastMid = -1f
    private var lastHigh = -1f
    private var lastFilter = 99f
    private var filterActive = false

    fun reset() {
        lowShelf.reset()
        midPeak.reset()
        highShelf.reset()
        colorFilter.reset()
        lastLow = -1f; lastMid = -1f; lastHigh = -1f; lastFilter = 99f
    }

    fun updateParameters(
        eqLow: Float,
        eqMid: Float,
        eqHigh: Float,
        killLow: Boolean,
        killMid: Boolean,
        killHigh: Boolean,
        filterValue: Float
    ) {
        val effLow = if (killLow) 0f else eqLow.coerceIn(0f, 1f)
        val effMid = if (killMid) 0f else eqMid.coerceIn(0f, 1f)
        val effHigh = if (killHigh) 0f else eqHigh.coerceIn(0f, 1f)

        if (abs(effLow - lastLow) > 0.005f) {
            lastLow = effLow
            lowShelf.setLowShelf(sampleRate, 240f, knobToDb(effLow), 0.9f)
        }
        if (abs(effMid - lastMid) > 0.005f) {
            lastMid = effMid
            midPeak.setPeaking(sampleRate, 1150f, knobToDb(effMid), 0.85f)
        }
        if (abs(effHigh - lastHigh) > 0.005f) {
            lastHigh = effHigh
            highShelf.setHighShelf(sampleRate, 4200f, knobToDb(effHigh), 0.9f)
        }

        val clampedFilter = filterValue.coerceIn(-1f, 1f)
        if (abs(clampedFilter - lastFilter) > 0.005f) {
            lastFilter = clampedFilter
            when {
                abs(clampedFilter) < 0.03f -> {
                    filterActive = false
                    colorFilter.setBypass()
                }
                clampedFilter < 0f -> {
                    filterActive = true
                    val amount = (-clampedFilter).coerceIn(0f, 1f)
                    val freq = (16000.0 * (120.0 / 16000.0).pow(amount.toDouble())).toFloat()
                    colorFilter.setLowPass(sampleRate, freq, 0.85f + amount * 2.1f)
                }
                else -> {
                    filterActive = true
                    val amount = clampedFilter.coerceIn(0f, 1f)
                    val freq = (35.0 * (7600.0 / 35.0).pow(amount.toDouble())).toFloat()
                    colorFilter.setHighPass(sampleRate, freq, 0.85f + amount * 2.1f)
                }
            }
        }
    }

    private fun knobToDb(knob: Float): Float {
        return if (knob <= 0.5f) {
            val t = knob / 0.5f
            -28f * (1f - t * t)
        } else {
            ((knob - 0.5f) / 0.5f) * 6f
        }
    }

    fun processBlock(left: FloatArray, right: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            var l = lowShelf.processLeft(left[i])
            var r = lowShelf.processRight(right[i])
            l = midPeak.processLeft(l)
            r = midPeak.processRight(r)
            l = highShelf.processLeft(l)
            r = highShelf.processRight(r)
            if (filterActive) {
                l = colorFilter.processLeft(l)
                r = colorFilter.processRight(r)
            }
            left[i] = l
            right[i] = r
        }
    }
}

/**
 * Pro Club Multi-FX Rack per deck:
 * - ECHO (3/4 beat warm dub echo)
 * - ECHO_SLAM ("Golpe en seco": crisp short 1/4-beat frozen echo burst with instant dry cut!)
 * - REVERB (lush stereo club wash)
 * - FLANGER (2-bar stereo jet sweep)
 * - TRANCE_GATE (rhythmic 1/8th beat chopper)
 * - NOISE_RISER (Pioneer DJM sweeping white-noise tension builder)
 * - ROLL_1_4 / ROLL_1_8 / ROLL_1_16 (quantized stutter rolls)
 */
class DeckBeatFxRack(private val sampleRate: Int = 44100) {
    // Echo delay line (up to 2 seconds)
    private val maxDelay = sampleRate * 2
    private val echoBufL = FloatArray(maxDelay)
    private val echoBufR = FloatArray(maxDelay)
    private var echoWrite = 0
    private var echoHpStateL = 0f
    private var echoHpStateR = 0f

    // Echo Slam capture state ("golpe en seco con echo corto")
    private var slamCaptureRemaining = 0

    // Reverb (4 parallel comb filters + 2 allpass per channel)
    private val combDelaysL = intArrayOf(1557, 1617, 1491, 1422)
    private val combDelaysR = intArrayOf(1580, 1640, 1514, 1445)
    private val combsL = Array(4) { FloatArray(combDelaysL[it]) }
    private val combsR = Array(4) { FloatArray(combDelaysR[it]) }
    private val combIdxL = IntArray(4)
    private val combIdxR = IntArray(4)
    private val combDampL = FloatArray(4)
    private val combDampR = FloatArray(4)
    private val apDelays = intArrayOf(225, 556)
    private val apL = Array(2) { FloatArray(apDelays[it]) }
    private val apR = Array(2) { FloatArray(apDelays[it]) }
    private val apIdxL = IntArray(2)
    private val apIdxR = IntArray(2)

    // Flanger
    private val flangerBufL = FloatArray(2048)
    private val flangerBufR = FloatArray(2048)
    private var flangerWrite = 0
    private var flangerPhase = 0.0

    // Beat Gate
    private var gateSampleCount = 0L
    private var gateEnv = 1f

    // Noise Riser
    private var noiseSeed = 0x5DEECE66DL
    private val riserFilter = StereoBiquad()
    private var lastRiserWet = -1f

    // Beat Roll buffer
    private val rollBufL = FloatArray(44100)
    private val rollBufR = FloatArray(44100)
    private var rollCaptured = false
    private var rollCapturePos = 0
    private var rollReadPos = 0
    private var rollLength = 11025
    private var lastFx: BeatFxType = BeatFxType.NONE

    fun reset() {
        echoBufL.fill(0f); echoBufR.fill(0f)
        for (i in 0 until 4) {
            combsL[i].fill(0f); combsR[i].fill(0f)
            combDampL[i] = 0f; combDampR[i] = 0f
        }
        for (i in 0 until 2) {
            apL[i].fill(0f); apR[i].fill(0f)
        }
        flangerBufL.fill(0f); flangerBufR.fill(0f)
        riserFilter.reset()
        rollCaptured = false
        rollCapturePos = 0
        rollReadPos = 0
        slamCaptureRemaining = 0
        lastFx = BeatFxType.NONE
    }

    private fun nextNoise(): Float {
        noiseSeed = noiseSeed * 6364136223846793005L + 1442695040888963407L
        return (((noiseSeed ushr 33).toInt() / 2147483647f) * 2f - 1f)
    }

    fun processBlock(
        left: FloatArray,
        right: FloatArray,
        frames: Int,
        fxType: BeatFxType,
        wet: Float,
        bpm: Float
    ) {
        val clampedBpm = bpm.coerceIn(70f, 185f)
        val framesPerBeat = ((60.0 / clampedBpm) * sampleRate).toInt().coerceIn(8000, 40000)
        val w = wet.coerceIn(0f, 1f)

        if (fxType != lastFx) {
            when (fxType) {
                BeatFxType.ROLL_1_4, BeatFxType.ROLL_1_8, BeatFxType.ROLL_1_16 -> {
                    rollCaptured = false
                    rollCapturePos = 0
                    rollReadPos = 0
                    rollLength = when (fxType) {
                        BeatFxType.ROLL_1_4 -> (framesPerBeat / 4).coerceIn(1024, rollBufL.size - 1)
                        BeatFxType.ROLL_1_8 -> (framesPerBeat / 8).coerceIn(512, rollBufL.size - 1)
                        else -> (framesPerBeat / 16).coerceIn(256, rollBufL.size - 1)
                    }
                }
                BeatFxType.ECHO_SLAM -> {
                    // Capture a tight punchy 1/4-beat transient hit, then cut dry signal so echo bounces cleanly!
                    slamCaptureRemaining = (framesPerBeat / 3).coerceIn(2048, 12000)
                }
                else -> {}
            }
            lastFx = fxType
        }

        if (fxType == BeatFxType.NOISE_RISER && abs(w - lastRiserWet) > 0.01f) {
            lastRiserWet = w
            val freq = (320.0 * (6800.0 / 320.0).pow(w.toDouble())).toFloat()
            riserFilter.setBandPass(sampleRate.toFloat(), freq, 2.2f + w * 2.5f)
        }

        val echoActive = fxType == BeatFxType.ECHO
        val echoSlamActive = fxType == BeatFxType.ECHO_SLAM
        val reverbActive = fxType == BeatFxType.REVERB

        // Short snappy 1/3 beat repeat for Echo Slam, lush 3/4 beat for Club Echo
        val echoDelayFrames = if (echoSlamActive) {
            (framesPerBeat / 2).coerceIn(4096, maxDelay - 1)
        } else {
            ((framesPerBeat * 3) / 4).coerceIn(4096, maxDelay - 1)
        }
        val echoFeedback = when {
            echoSlamActive -> 0.72f
            echoActive -> 0.56f + w * 0.24f
            else -> 0.44f
        }

        val gateStepFrames = (framesPerBeat / 4).coerceAtLeast(1024) // 16th/8th chopper rhythm

        for (i in 0 until frames) {
            var inL = left[i]
            var inR = right[i]

            // 1. Beat Roll (quantized stutter slice)
            if (fxType == BeatFxType.ROLL_1_4 || fxType == BeatFxType.ROLL_1_8 || fxType == BeatFxType.ROLL_1_16) {
                if (!rollCaptured) {
                    rollBufL[rollCapturePos] = inL
                    rollBufR[rollCapturePos] = inR
                    rollCapturePos++
                    if (rollCapturePos >= rollLength) {
                        rollCaptured = true
                        rollReadPos = 0
                    }
                } else {
                    val fadeSamples = 48
                    var env = 1f
                    if (rollReadPos < fadeSamples) env = rollReadPos.toFloat() / fadeSamples
                    else if (rollReadPos > rollLength - fadeSamples) env = (rollLength - rollReadPos).toFloat() / fadeSamples

                    val rl = rollBufL[rollReadPos] * env
                    val rr = rollBufR[rollReadPos] * env
                    inL = inL * (1f - w) + rl * w
                    inR = inR * (1f - w) + rr * w
                    rollReadPos++
                    if (rollReadPos >= rollLength) rollReadPos = 0
                }
            }

            // 2. Beat-Synced Trance Gate
            if (fxType == BeatFxType.TRANCE_GATE) {
                val posInStep = (gateSampleCount % gateStepFrames).toFloat() / gateStepFrames.toFloat()
                val targetGate = if (posInStep < 0.52f) 1f else (1f - w * 0.92f)
                gateEnv += 0.04f * (targetGate - gateEnv)
                inL *= gateEnv
                inR *= gateEnv
                gateSampleCount++
            } else {
                gateEnv = 1f
            }

            // 3. Jet Flanger
            if (fxType == BeatFxType.FLANGER) {
                flangerBufL[flangerWrite] = inL
                flangerBufR[flangerWrite] = inR

                val lfoRateHz = (clampedBpm / 60.0) / 8.0
                flangerPhase += 2.0 * PI * lfoRateHz / sampleRate
                if (flangerPhase > 2.0 * PI) flangerPhase -= 2.0 * PI

                val modL = 0.5 + 0.5 * sin(flangerPhase)
                val modR = 0.5 + 0.5 * sin(flangerPhase + 0.65)
                val delayL = (22.0 + modL * 240.0).toInt()
                val delayR = (22.0 + modR * 240.0).toInt()

                val readL = (flangerWrite - delayL + flangerBufL.size) and (flangerBufL.size - 1)
                val readR = (flangerWrite - delayR + flangerBufR.size) and (flangerBufR.size - 1)
                val flL = flangerBufL[readL]
                val flR = flangerBufR[readR]

                flangerBufL[flangerWrite] = (inL + flL * 0.48f).coerceIn(-1.5f, 1.5f)
                flangerBufR[flangerWrite] = (inR + flR * 0.48f).coerceIn(-1.5f, 1.5f)
                flangerWrite = (flangerWrite + 1) and (flangerBufL.size - 1)

                inL = inL * (1f - w * 0.45f) + flL * (w * 0.65f)
                inR = inR * (1f - w * 0.45f) + flR * (w * 0.65f)
            }

            // 4. Noise Riser Sweep (adds dramatic festival sweep over track)
            if (fxType == BeatFxType.NOISE_RISER) {
                val nL = riserFilter.processLeft(nextNoise())
                val nR = riserFilter.processRight(nextNoise())
                val riserGain = (0.12f + w * 0.48f) * w
                inL += nL * riserGain
                inR += nR * riserGain
            }

            // 5. Echo / Echo Slam ("Golpe en seco con echo corto")
            var readIdx = echoWrite - echoDelayFrames
            if (readIdx < 0) readIdx += maxDelay
            val delL = echoBufL[readIdx]
            val delR = echoBufR[readIdx]

            echoHpStateL += 0.045f * (delL - echoHpStateL)
            echoHpStateR += 0.045f * (delR - echoHpStateR)
            val hpDelL = delL - echoHpStateL
            val hpDelR = delR - echoHpStateR

            val dryPass: Float
            val echoSend: Float
            val echoReturn: Float
            if (echoSlamActive) {
                if (slamCaptureRemaining > 0) {
                    slamCaptureRemaining--
                    dryPass = 1.0f
                    echoSend = 0.95f
                    echoReturn = 0.65f
                } else {
                    // DRY CUT ("golpe en seco") -> ONLY the rhythmic echo burst bounces!
                    dryPass = 0.0f
                    echoSend = 0.0f
                    echoReturn = 0.95f
                }
            } else {
                dryPass = 1.0f
                echoSend = if (echoActive) w else 0f
                echoReturn = if (echoActive) (0.78f * w) else 0.48f
            }

            echoBufL[echoWrite] = (inL * echoSend + hpDelR * echoFeedback).coerceIn(-1.5f, 1.5f)
            echoBufR[echoWrite] = (inR * echoSend + hpDelL * echoFeedback).coerceIn(-1.5f, 1.5f)
            echoWrite++
            if (echoWrite >= maxDelay) echoWrite = 0

            val outAfterEchoL = inL * dryPass + delL * echoReturn
            val outAfterEchoR = inR * dryPass + delR * echoReturn

            // 6. Club Reverb
            val revSend = if (reverbActive) w else 0f
            val revMix = if (reverbActive) w * 0.72f else 0.32f
            val revFb = if (reverbActive) 0.85f else 0.64f

            var sumL = 0f
            var sumR = 0f
            val revInL = outAfterEchoL * revSend * 0.25f
            val revInR = outAfterEchoR * revSend * 0.25f

            for (c in 0 until 4) {
                val iL = combIdxL[c]
                val outCL = combsL[c][iL]
                combDampL[c] = outCL * 0.72f + combDampL[c] * 0.28f
                combsL[c][iL] = revInL + combDampL[c] * revFb
                combIdxL[c] = if (iL + 1 >= combsL[c].size) 0 else iL + 1
                sumL += outCL

                val iR = combIdxR[c]
                val outCR = combsR[c][iR]
                combDampR[c] = outCR * 0.72f + combDampR[c] * 0.28f
                combsR[c][iR] = revInR + combDampR[c] * revFb
                combIdxR[c] = if (iR + 1 >= combsR[c].size) 0 else iR + 1
                sumR += outCR
            }

            var apOutL = sumL
            var apOutR = sumR
            for (a in 0 until 2) {
                val idxL = apIdxL[a]
                val bufL = apL[a][idxL]
                apL[a][idxL] = apOutL + bufL * 0.5f
                apOutL = bufL - apOutL * 0.5f
                apIdxL[a] = if (idxL + 1 >= apL[a].size) 0 else idxL + 1

                val idxR = apIdxR[a]
                val bufR = apR[a][idxR]
                apR[a][idxR] = apOutR + bufR * 0.5f
                apOutR = bufR - apOutR * 0.5f
                apIdxR[a] = if (idxR + 1 >= apR[a].size) 0 else idxR + 1
            }

            left[i] = outAfterEchoL * (1f - (if (reverbActive) w * 0.24f else 0f)) + apOutL * revMix
            right[i] = outAfterEchoR * (1f - (if (reverbActive) w * 0.24f else 0f)) + apOutR * revMix
        }
    }
}

object MasterLimiter {
    fun process(sample: Float): Float {
        val absVal = abs(sample)
        return if (absVal < 0.78f) {
            sample
        } else {
            val excess = (absVal - 0.78f) / 0.22f
            val limited = 0.78f + 0.20f * tanh(excess)
            if (sample >= 0f) limited else -limited
        }
    }
}
