package com.auradj.ai.audio

import com.auradj.ai.model.BeatFxType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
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
 * Lightweight crossover + Mid/Side center-formant processor approximating Vocal / Melody / Beat
 * attenuation in real time.
 *
 * NOTE: This is NOT neural source separation; it attenuates center-panned vocal formant bands
 * (950 Hz & 2400 Hz) and splits low (<230 Hz) / high (>4600 Hz) bands. Auto-DJ only activates
 * vocal ducking when overlapping intervals show genuine vocal conflict.
 */
class RealTimeStemSeparator(sampleRate: Float = 44100f) {
    private val lowSplit = StereoBiquad().apply { setLowPass(sampleRate, 230f, 0.78f) }
    private val highSplit = StereoBiquad().apply { setHighPass(sampleRate, 4600f, 0.78f) }
    private val vocalFormant1 = StereoBiquad().apply { setBandPass(sampleRate, 950f, 0.72f) }
    private val vocalFormant2 = StereoBiquad().apply { setBandPass(sampleRate, 2400f, 0.85f) }

    private var curVocal = 1f
    private var curMelody = 1f
    private var curBeat = 1f
    private var curAcapellaGain = 1f

    fun reset() {
        lowSplit.reset()
        highSplit.reset()
        vocalFormant1.reset()
        vocalFormant2.reset()
        curVocal = 1f; curMelody = 1f; curBeat = 1f; curAcapellaGain = 1f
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

            val lowL = lowSplit.processLeft(xL)
            val lowR = lowSplit.processRight(xR)
            val hiL = highSplit.processLeft(xL)
            val hiR = highSplit.processRight(xR)

            val midL = xL - lowL - hiL
            val midR = xR - lowR - hiR
            val centerMid = (midL + midR) * 0.5f
            val sideMid = (midL - midR) * 0.5f

            val vf1 = vocalFormant1.processLeft(centerMid)
            val vf2 = vocalFormant2.processLeft(centerMid)
            val vocalCore = (vf1 + vf2 * 0.85f).coerceIn(-1.5f, 1.5f)
            val nonVocalCenter = centerMid - vocalCore * 0.88f

            val beatHiGain = curBeat * 0.60f + curMelody * 0.28f + curVocal * 0.12f
            val outMidCenter = vocalCore * curVocal + nonVocalCenter * (curMelody * 0.65f + curBeat * 0.35f)
            val outMidSide = sideMid * curMelody
            val targetAcapella = if (curBeat < 0.25f && curVocal > 0.7f) 1.34f else 1.0f
            curAcapellaGain += 0.006f * (targetAcapella - curAcapellaGain)

            left[i] = lowL * curBeat + (outMidCenter + outMidSide) * curAcapellaGain + hiL * beatHiGain
            right[i] = lowR * curBeat + (outMidCenter - outMidSide) * curAcapellaGain + hiR * beatHiGain
        }
    }
}

/**
 * 3-Band DJ EQ + Resonant Color FX Filter with smoothed parameter slewing to prevent clicks.
 */
class DeckToneProcessor(private val sampleRate: Float = 44100f) {
    private val lowShelf = StereoBiquad()
    private val midPeak = StereoBiquad()
    private val highShelf = StereoBiquad()
    private val colorFilter = StereoBiquad()

    private var smoothLow = 0.5f
    private var smoothMid = 0.5f
    private var smoothHigh = 0.5f
    private var smoothFilter = 0.0f

    private var lastLow = -1f
    private var lastMid = -1f
    private var lastHigh = -1f
    private var lastFilter = 99f
    private var lowActive = false
    private var midActive = false
    private var highActive = false
    private var filterActive = false

    fun reset() {
        lowShelf.reset(); midPeak.reset(); highShelf.reset(); colorFilter.reset()
        smoothLow = 0.5f; smoothMid = 0.5f; smoothHigh = 0.5f; smoothFilter = 0.0f
        lastLow = -1f; lastMid = -1f; lastHigh = -1f; lastFilter = 99f
        lowActive = false; midActive = false; highActive = false; filterActive = false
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
        val targetLow = if (killLow) 0f else eqLow.coerceIn(0f, 1f)
        val targetMid = if (killMid) 0f else eqMid.coerceIn(0f, 1f)
        val targetHigh = if (killHigh) 0f else eqHigh.coerceIn(0f, 1f)
        val targetFilter = filterValue.coerceIn(-1f, 1f)

        // Block-level slewing prevents abrupt coefficient jumps while remaining fast (~35ms settle)
        smoothLow += 0.35f * (targetLow - smoothLow)
        if (abs(targetLow - smoothLow) < 0.002f) smoothLow = targetLow
        smoothMid += 0.35f * (targetMid - smoothMid)
        if (abs(targetMid - smoothMid) < 0.002f) smoothMid = targetMid
        smoothHigh += 0.35f * (targetHigh - smoothHigh)
        if (abs(targetHigh - smoothHigh) < 0.002f) smoothHigh = targetHigh
        smoothFilter += 0.32f * (targetFilter - smoothFilter)
        if (abs(targetFilter - smoothFilter) < 0.002f) smoothFilter = targetFilter

        if (abs(smoothLow - lastLow) > 0.004f) {
            lastLow = smoothLow
            if (abs(smoothLow - 0.5f) < 0.008f) {
                lowActive = false
                lowShelf.setBypass()
            } else {
                lowActive = true
                lowShelf.setLowShelf(sampleRate, 240f, knobToDb(smoothLow), 0.9f)
            }
        }
        if (abs(smoothMid - lastMid) > 0.004f) {
            lastMid = smoothMid
            if (abs(smoothMid - 0.5f) < 0.008f) {
                midActive = false
                midPeak.setBypass()
            } else {
                midActive = true
                midPeak.setPeaking(sampleRate, 1150f, knobToDb(smoothMid), 0.85f)
            }
        }
        if (abs(smoothHigh - lastHigh) > 0.004f) {
            lastHigh = smoothHigh
            if (abs(smoothHigh - 0.5f) < 0.008f) {
                highActive = false
                highShelf.setBypass()
            } else {
                highActive = true
                highShelf.setHighShelf(sampleRate, 4200f, knobToDb(smoothHigh), 0.9f)
            }
        }

        if (abs(smoothFilter - lastFilter) > 0.004f) {
            lastFilter = smoothFilter
            when {
                abs(smoothFilter) < 0.03f -> {
                    filterActive = false
                    colorFilter.setBypass()
                }
                smoothFilter < 0f -> {
                    filterActive = true
                    val amount = (-smoothFilter).coerceIn(0f, 1f)
                    val freq = (16000.0 * (120.0 / 16000.0).pow(amount.toDouble())).toFloat()
                    colorFilter.setLowPass(sampleRate, freq, 0.85f + amount * 2.1f)
                }
                else -> {
                    filterActive = true
                    val amount = smoothFilter.coerceIn(0f, 1f)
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
        if (!lowActive && !midActive && !highActive && !filterActive) return
        for (i in 0 until frames) {
            var l = left[i]
            var r = right[i]
            if (lowActive) {
                l = lowShelf.processLeft(l)
                r = lowShelf.processRight(r)
            }
            if (midActive) {
                l = midPeak.processLeft(l)
                r = midPeak.processRight(r)
            }
            if (highActive) {
                l = highShelf.processLeft(l)
                r = highShelf.processRight(r)
            }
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
 * Per-deck Beat FX Rack with split dry/insert path and post-fader independent Echo/Reverb
 * tail return so crossfader transitions preserve decaying tails without abrupt cutoffs.
 */
class DeckBeatFxRack(private val sampleRate: Int = 44100) {
    private val maxDelay = sampleRate * 2
    private val echoBufL = FloatArray(maxDelay)
    private val echoBufR = FloatArray(maxDelay)
    private var echoWrite = 0
    private var echoHpStateL = 0f
    private var echoHpStateR = 0f
    private var slamCaptureRemaining = 0
    private var slamDryEnv = 1.0f
    private var echoTailEnergy = 0f

    // Reverb (Freeverb-style stereo combs + allpass)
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
    private val shimmerHp = StereoBiquad().apply { setHighPass(sampleRate.toFloat(), 1400f, 0.8f) }
    private var reverbTailEnergy = 0f

    // Flanger (independent phase + linear interpolation)
    private val flangerBufL = FloatArray(2048)
    private val flangerBufR = FloatArray(2048)
    private var flangerWrite = 0
    private var flangerPhase = 0.0

    // 4-Stage Stereo All-Pass Phaser (independent phase + stereo LFO offset)
    private val phaserApL = FloatArray(4)
    private val phaserApR = FloatArray(4)
    private var phaserFbL = 0f
    private var phaserFbR = 0f
    private var phaserPhase = 0.0

    // Radio Bandpass Filter
    private val radioFilter = StereoBiquad().apply { setBandPass(sampleRate.toFloat(), 1350f, 2.4f) }

    // Lo-Fi Bitcrusher & Sample-rate holder
    private var crushCounter = 0
    private var crushHoldL = 0f
    private var crushHoldR = 0f

    // Auto-Pan
    private var panPhase = 0.0

    // Beat Gate
    private var gateSampleCount = 0L
    private var gateEnv = 1f

    // Noise Riser
    private var noiseSeed = 0x5DEECE66DL
    private val riserFilter = StereoBiquad()
    private var lastRiserWet = -1f

    // Beat Roll
    private val rollBufL = FloatArray(44100)
    private val rollBufR = FloatArray(44100)
    private var rollCaptured = false
    private var rollCapturePos = 0
    private var rollReadPos = 0
    private var rollLength = 11025
    private var lastFx: BeatFxType = BeatFxType.NONE

    fun hasActiveTails(): Boolean = echoTailEnergy > 1e-5f || reverbTailEnergy > 1e-5f

    fun reset() {
        echoBufL.fill(0f); echoBufR.fill(0f)
        echoHpStateL = 0f; echoHpStateR = 0f
        echoTailEnergy = 0f
        reverbTailEnergy = 0f
        for (i in 0 until 4) {
            combsL[i].fill(0f); combsR[i].fill(0f)
            combDampL[i] = 0f; combDampR[i] = 0f
            phaserApL[i] = 0f; phaserApR[i] = 0f
        }
        for (i in 0 until 2) { apL[i].fill(0f); apR[i].fill(0f) }
        flangerBufL.fill(0f); flangerBufR.fill(0f)
        shimmerHp.reset(); radioFilter.reset(); riserFilter.reset()
        phaserFbL = 0f; phaserFbR = 0f
        rollCaptured = false; rollCapturePos = 0; rollReadPos = 0
        slamCaptureRemaining = 0
        slamDryEnv = 1.0f
        lastFx = BeatFxType.NONE
    }

    private fun nextNoise(): Float {
        noiseSeed = noiseSeed * 6364136223846793005L + 1442695040888963407L
        return (((noiseSeed ushr 33).toInt() / 2147483647f) * 2f - 1f)
    }

    /**
     * Legacy single-buffer entry point (mixes tails directly into [left]/[right]).
     * Used by unit tests and simple callers.
     */
    fun processBlock(
        left: FloatArray,
        right: FloatArray,
        frames: Int,
        fxType: BeatFxType,
        wet: Float,
        bpm: Float
    ) {
        val tailL = FloatArray(frames)
        val tailR = FloatArray(frames)
        processBlockSplit(left, right, tailL, tailR, frames, fxType, wet, bpm, sendScale = 1.0f)
        for (i in 0 until frames) {
            left[i] += tailL[i]
            right[i] += tailR[i]
        }
    }

    /**
     * Zero-allocation split processor:
     * - [left]/[right] receive dry + insert FX (subject to channel fader & crossfader).
     * - [tailOutL]/[tailOutR] receive Echo/Reverb wet tails (routed post-crossfader so tails
     *   decay naturally even when the crossfader moves completely to the incoming deck).
     * - [sendScale] scales the input sent into Echo/Reverb (e.g. current fader/channel level).
     */
    fun processBlockSplit(
        left: FloatArray,
        right: FloatArray,
        tailOutL: FloatArray,
        tailOutR: FloatArray,
        frames: Int,
        fxType: BeatFxType,
        wet: Float,
        bpm: Float,
        sendScale: Float = 1.0f
    ) {
        val clampedBpm = bpm.coerceIn(65f, 200f)
        val framesPerBeat = ((60.0 / clampedBpm) * sampleRate).toInt().coerceIn(7000, 44000)
        val w = wet.coerceIn(0f, 1f)
        val sendGain = sendScale.coerceIn(0f, 1.2f)

        if (fxType != lastFx) {
            when (fxType) {
                BeatFxType.ROLL_1_4, BeatFxType.ROLL_1_8, BeatFxType.ROLL_1_16 -> {
                    rollCaptured = false; rollCapturePos = 0; rollReadPos = 0
                    rollLength = when (fxType) {
                        BeatFxType.ROLL_1_4 -> (framesPerBeat / 4).coerceIn(1024, rollBufL.size - 1)
                        BeatFxType.ROLL_1_8 -> (framesPerBeat / 8).coerceIn(512, rollBufL.size - 1)
                        else -> (framesPerBeat / 16).coerceIn(256, rollBufL.size - 1)
                    }
                }
                BeatFxType.ECHO_SLAM -> {
                    // Match capture duration exactly to echoDelayFrames (1/2 beat) so the first
                    // frozen repeat emerges seamlessly with zero silence gap when dry fades out!
                    slamCaptureRemaining = (framesPerBeat / 2).coerceIn(4096, maxDelay - 1)
                    slamDryEnv = 1.0f
                }
                else -> {
                    if (lastFx == BeatFxType.ECHO_SLAM) {
                        slamCaptureRemaining = 0
                    }
                }
            }
            lastFx = fxType
        }

        if (fxType == BeatFxType.NOISE_RISER && abs(w - lastRiserWet) > 0.01f) {
            lastRiserWet = w
            val freq = (320.0 * (6800.0 / 320.0).pow(w.toDouble())).toFloat()
            riserFilter.setBandPass(sampleRate.toFloat(), freq, 2.2f + w * 2.5f)
        }

        val echoActive = fxType == BeatFxType.ECHO
        val pingPongActive = fxType == BeatFxType.PING_PONG
        val echoSlamActive = fxType == BeatFxType.ECHO_SLAM
        val reverbActive = fxType == BeatFxType.REVERB || fxType == BeatFxType.SHIMMER_VERB
        val isShimmer = fxType == BeatFxType.SHIMMER_VERB

        val runEcho = echoActive || pingPongActive || echoSlamActive || echoTailEnergy > 1e-5f
        val runReverb = reverbActive || reverbTailEnergy > 1e-5f

        val echoDelayFrames = when {
            echoSlamActive -> (framesPerBeat / 2).coerceIn(4096, maxDelay - 1)
            pingPongActive -> (framesPerBeat / 2).coerceIn(4096, maxDelay - 1)
            else -> ((framesPerBeat * 3) / 4).coerceIn(4096, maxDelay - 1)
        }
        val echoFeedback = when {
            echoSlamActive -> 0.72f
            pingPongActive -> 0.54f + w * 0.24f
            echoActive -> 0.56f + w * 0.24f
            else -> 0.52f
        }

        val gateStepFrames = (framesPerBeat / 4).coerceAtLeast(1024)
        val lfoRateHz = (clampedBpm / 60.0) / 8.0
        val panRateHz = (clampedBpm / 60.0) / 2.0
        val crushFactor = (2 + (w * 10f).toInt()).coerceIn(2, 14)
        val flangerMask = flangerBufL.size - 1

        var maxEchoSample = 0f
        var maxRevSample = 0f

        for (i in 0 until frames) {
            var inL = left[i]
            var inR = right[i]

            // 1. Beat Roll
            if (fxType == BeatFxType.ROLL_1_4 || fxType == BeatFxType.ROLL_1_8 || fxType == BeatFxType.ROLL_1_16) {
                if (!rollCaptured) {
                    rollBufL[rollCapturePos] = inL
                    rollBufR[rollCapturePos] = inR
                    rollCapturePos++
                    if (rollCapturePos >= rollLength) { rollCaptured = true; rollReadPos = 0 }
                } else {
                    val fade = 48
                    var env = 1f
                    if (rollReadPos < fade) env = rollReadPos.toFloat() / fade
                    else if (rollReadPos > rollLength - fade) env = (rollLength - rollReadPos).toFloat() / fade
                    inL = inL * (1f - w) + rollBufL[rollReadPos] * env * w
                    inR = inR * (1f - w) + rollBufR[rollReadPos] * env * w
                    rollReadPos++
                    if (rollReadPos >= rollLength) rollReadPos = 0
                }
            }

            // 2. Radio / Telephone Resonant Bandpass
            if (fxType == BeatFxType.RADIO_BANDPASS) {
                val rL = radioFilter.processLeft(inL) * 1.65f
                val rR = radioFilter.processRight(inR) * 1.65f
                inL = inL * (1f - w) + rL * w
                inR = inR * (1f - w) + rR * w
            }

            // 3. Lo-Fi Bitcrusher
            if (fxType == BeatFxType.LOFI_CRUSH) {
                if (crushCounter % crushFactor == 0) {
                    val steps = (24f - w * 18f).coerceAtLeast(4f)
                    crushHoldL = (inL * steps).roundToInt() / steps
                    crushHoldR = (inR * steps).roundToInt() / steps
                }
                crushCounter++
                inL = inL * (1f - w * 0.85f) + crushHoldL * (w * 0.85f)
                inR = inR * (1f - w * 0.85f) + crushHoldR * (w * 0.85f)
            }

            // 4. Stereo 4-Stage Phaser (independent phase + stereo offset)
            if (fxType == BeatFxType.PHASER) {
                phaserPhase += 2.0 * PI * lfoRateHz / sampleRate
                if (phaserPhase > 2.0 * PI) phaserPhase -= 2.0 * PI
                val sweepL = (0.5 + 0.5 * sin(phaserPhase)).toFloat()
                val sweepR = (0.5 + 0.5 * sin(phaserPhase + 0.7)).toFloat()
                val coeffL = (-0.82f + sweepL * 1.42f).coerceIn(-0.88f, 0.88f)
                val coeffR = (-0.82f + sweepR * 1.42f).coerceIn(-0.88f, 0.88f)

                var pL = inL + phaserFbL * 0.42f
                var pR = inR + phaserFbR * 0.42f
                for (st in 0 until 4) {
                    val yL = coeffL * pL + phaserApL[st]
                    phaserApL[st] = pL - coeffL * yL
                    pL = yL

                    val yR = coeffR * pR + phaserApR[st]
                    phaserApR[st] = pR - coeffR * yR
                    pR = yR
                }
                phaserFbL = pL.coerceIn(-1.2f, 1.2f)
                phaserFbR = pR.coerceIn(-1.2f, 1.2f)
                inL = inL * (1f - w * 0.45f) + pL * (w * 0.55f)
                inR = inR * (1f - w * 0.45f) + pR * (w * 0.55f)
            }

            // 5. Jet Flanger (fractional linear interpolation to eliminate zipper noise)
            if (fxType == BeatFxType.FLANGER) {
                flangerPhase += 2.0 * PI * lfoRateHz / sampleRate
                if (flangerPhase > 2.0 * PI) flangerPhase -= 2.0 * PI
                val delayLF = 22.0 + (0.5 + 0.5 * sin(flangerPhase)) * 240.0
                val delayRF = 22.0 + (0.5 + 0.5 * sin(flangerPhase + 0.65)) * 240.0

                val dL0 = delayLF.toInt()
                val fracL = (delayLF - dL0).toFloat()
                val flL0 = flangerBufL[(flangerWrite - dL0 + flangerBufL.size) and flangerMask]
                val flL1 = flangerBufL[(flangerWrite - dL0 - 1 + flangerBufL.size) and flangerMask]
                val flL = flL0 + (flL1 - flL0) * fracL

                val dR0 = delayRF.toInt()
                val fracR = (delayRF - dR0).toFloat()
                val flR0 = flangerBufR[(flangerWrite - dR0 + flangerBufR.size) and flangerMask]
                val flR1 = flangerBufR[(flangerWrite - dR0 - 1 + flangerBufR.size) and flangerMask]
                val flR = flR0 + (flR1 - flR0) * fracR

                flangerBufL[flangerWrite] = (inL + flL * 0.48f).coerceIn(-1.5f, 1.5f)
                flangerBufR[flangerWrite] = (inR + flR * 0.48f).coerceIn(-1.5f, 1.5f)
                flangerWrite = (flangerWrite + 1) and flangerMask
                inL = inL * (1f - w * 0.45f) + flL * (w * 0.65f)
                inR = inR * (1f - w * 0.45f) + flR * (w * 0.65f)
            }

            // 6. Beat-Synced Trance Gate
            if (fxType == BeatFxType.TRANCE_GATE) {
                val posInStep = (gateSampleCount % gateStepFrames).toFloat() / gateStepFrames.toFloat()
                val targetGate = if (posInStep < 0.52f) 1f else (1f - w * 0.92f)
                gateEnv += 0.04f * (targetGate - gateEnv)
                inL *= gateEnv; inR *= gateEnv
                gateSampleCount++
            } else {
                gateEnv = 1f
            }

            // 7. Beat-Synced Auto-Pan
            if (fxType == BeatFxType.AUTO_PAN) {
                panPhase += 2.0 * PI * panRateHz / sampleRate
                if (panPhase > 2.0 * PI) panPhase -= 2.0 * PI
                val pan = (sin(panPhase).toFloat() * w * 0.75f)
                inL *= (1f - pan).coerceIn(0.15f, 1.3f)
                inR *= (1f + pan).coerceIn(0.15f, 1.3f)
            }

            // 8. Noise Riser Sweep
            if (fxType == BeatFxType.NOISE_RISER) {
                val nL = riserFilter.processLeft(nextNoise())
                val nR = riserFilter.processRight(nextNoise())
                val riserGain = (0.10f + w * 0.42f) * w
                inL += nL * riserGain
                inR += nR * riserGain
            }

            // Smooth dry gate for ECHO_SLAM (prevents 1-sample step click)
            val targetSlamDry = if (echoSlamActive && slamCaptureRemaining <= 0) 0.0f else 1.0f
            slamDryEnv += 0.008f * (targetSlamDry - slamDryEnv)

            // 9. Dub Echo / Ping-Pong / Echo Slam Freeze (wet return routed to tailOut)
            var tL = 0f
            var tR = 0f
            if (runEcho) {
                var readIdx = echoWrite - echoDelayFrames
                if (readIdx < 0) readIdx += maxDelay
                val delL = echoBufL[readIdx]
                val delR = echoBufR[readIdx]

                echoHpStateL += 0.045f * (delL - echoHpStateL)
                echoHpStateR += 0.045f * (delR - echoHpStateR)
                val hpDelL = delL - echoHpStateL
                val hpDelR = delR - echoHpStateR

                val sendL: Float
                val sendR: Float
                val echoReturn: Float
                when {
                    echoSlamActive -> {
                        if (slamCaptureRemaining > 0) {
                            slamCaptureRemaining--
                            sendL = 0.95f * sendGain; sendR = 0.95f * sendGain; echoReturn = 0.65f
                        } else {
                            sendL = 0.0f; sendR = 0.0f; echoReturn = 0.92f
                        }
                    }
                    pingPongActive -> {
                        sendL = w * sendGain; sendR = 0f; echoReturn = 0.80f * w
                    }
                    echoActive -> {
                        sendL = w * sendGain; sendR = w * sendGain; echoReturn = 0.78f * w
                    }
                    else -> {
                        sendL = 0f; sendR = 0f; echoReturn = 0.68f
                    }
                }

                val writeL = (inL * sendL + hpDelR * echoFeedback).coerceIn(-1.5f, 1.5f)
                val writeR = (inR * sendR + hpDelL * echoFeedback).coerceIn(-1.5f, 1.5f)
                echoBufL[echoWrite] = writeL
                echoBufR[echoWrite] = writeR
                echoWrite++
                if (echoWrite >= maxDelay) echoWrite = 0

                val retL = delL * echoReturn
                val retR = delR * echoReturn
                tL += retL
                tR += retR
                val aE = maxOf(abs(delL), abs(delR), abs(writeL), abs(writeR))
                if (aE > maxEchoSample) maxEchoSample = aE
            }

            val dryL = inL * slamDryEnv
            val dryR = inR * slamDryEnv

            // 10. Club Hall / Air Space Reverb (wet return routed to tailOut)
            if (runReverb) {
                val revSend = if (reverbActive) w * sendGain else 0f
                val revMix = if (reverbActive) w * 0.72f else 0.45f
                val revFb = if (isShimmer) 0.89f else if (reverbActive) 0.84f else 0.72f

                var sumL = 0f
                var sumR = 0f
                val revSrcL = dryL + tL * 0.35f
                val revSrcR = dryR + tR * 0.35f
                val revInL = (if (isShimmer) shimmerHp.processLeft(revSrcL) else revSrcL) * revSend * 0.25f
                val revInR = (if (isShimmer) shimmerHp.processRight(revSrcR) else revSrcR) * revSend * 0.25f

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

                val revOutL = apOutL * revMix
                val revOutR = apOutR * revMix
                tL += revOutL
                tR += revOutR
                val aR = maxOf(abs(apOutL), abs(apOutR), abs(revInL), abs(revInR))
                if (aR > maxRevSample) maxRevSample = aR
            }

            val dryScale = 1f - (if (reverbActive) w * 0.24f else 0f)
            left[i] = dryL * dryScale
            right[i] = dryR * dryScale
            tailOutL[i] = tL
            tailOutR[i] = tR
        }

        echoTailEnergy = if (runEcho) echoTailEnergy * 0.85f + maxEchoSample * 0.15f else 0f
        reverbTailEnergy = if (runReverb) reverbTailEnergy * 0.85f + maxRevSample * 0.15f else 0f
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
