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
        a2 = (((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)) .toFloat() / a0.toFloat()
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
 * Uses dual-stage crossover + Stereo Mid/Side Vocal Formant extraction with smooth anti-click ramping.
 */
class RealTimeStemSeparator(sampleRate: Float = 44100f) {
    private val lowSplit = StereoBiquad().apply { setLowPass(sampleRate, 230f, 0.78f) }
    private val highSplit = StereoBiquad().apply { setHighPass(sampleRate, 4600f, 0.78f) }
    private val vocalFormant1 = StereoBiquad().apply { setBandPass(sampleRate, 950f, 0.72f) }
    private val vocalFormant2 = StereoBiquad().apply { setBandPass(sampleRate, 2400f, 0.85f) }

    private var curVocal = 1f
    private var curMelody = 1f
    private var curBeat = 1f

    fun reset() {
        lowSplit.reset()
        highSplit.reset()
        vocalFormant1.reset()
        vocalFormant2.reset()
        curVocal = 1f; curMelody = 1f; curBeat = 1f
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

            // Dual formant vocal extraction (fundamental chest/throat + clarity presence)
            val vf1 = vocalFormant1.processLeft(centerMid)
            val vf2 = vocalFormant2.processLeft(centerMid)
            val vocalCore = (vf1 + vf2 * 0.85f).coerceIn(-1.5f, 1.5f)
            val nonVocalCenter = centerMid - vocalCore * 0.88f

            val beatHiGain = curBeat * 0.60f + curMelody * 0.28f + curVocal * 0.12f
            val outMidCenter = vocalCore * curVocal + nonVocalCenter * (curMelody * 0.65f + curBeat * 0.35f)
            val outMidSide = sideMid * curMelody
            val acapellaGain = if (curBeat < 0.25f && curVocal > 0.7f) 1.34f else 1.0f

            left[i] = lowL * curBeat + (outMidCenter + outMidSide) * acapellaGain + hiL * beatHiGain
            right[i] = lowR * curBeat + (outMidCenter - outMidSide) * acapellaGain + hiR * beatHiGain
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
        lowShelf.reset(); midPeak.reset(); highShelf.reset(); colorFilter.reset()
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
 * Studio-Grade 14-Effect Pro Club DSP Rack per deck:
 * ECHO, ECHO_SLAM, PING_PONG, REVERB, SHIMMER_VERB, FLANGER, PHASER,
 * TRANCE_GATE, NOISE_RISER, RADIO_BANDPASS, LOFI_CRUSH, AUTO_PAN, ROLL 1/4-1/16.
 */
class DeckBeatFxRack(private val sampleRate: Int = 44100) {
    private val maxDelay = sampleRate * 2
    private val echoBufL = FloatArray(maxDelay)
    private val echoBufR = FloatArray(maxDelay)
    private var echoWrite = 0
    private var echoHpStateL = 0f
    private var echoHpStateR = 0f
    private var slamCaptureRemaining = 0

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

    // Flanger
    private val flangerBufL = FloatArray(2048)
    private val flangerBufR = FloatArray(2048)
    private var flangerWrite = 0
    private var modPhase = 0.0

    // 4-Stage Stereo All-Pass Phaser
    private val phaserApL = FloatArray(4)
    private val phaserApR = FloatArray(4)
    private var phaserFbL = 0f
    private var phaserFbR = 0f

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

    fun reset() {
        echoBufL.fill(0f); echoBufR.fill(0f)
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
                    rollCaptured = false; rollCapturePos = 0; rollReadPos = 0
                    rollLength = when (fxType) {
                        BeatFxType.ROLL_1_4 -> (framesPerBeat / 4).coerceIn(1024, rollBufL.size - 1)
                        BeatFxType.ROLL_1_8 -> (framesPerBeat / 8).coerceIn(512, rollBufL.size - 1)
                        else -> (framesPerBeat / 16).coerceIn(256, rollBufL.size - 1)
                    }
                }
                BeatFxType.ECHO_SLAM -> {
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
        val pingPongActive = fxType == BeatFxType.PING_PONG
        val echoSlamActive = fxType == BeatFxType.ECHO_SLAM
        val reverbActive = fxType == BeatFxType.REVERB || fxType == BeatFxType.SHIMMER_VERB
        val isShimmer = fxType == BeatFxType.SHIMMER_VERB

        val echoDelayFrames = when {
            echoSlamActive -> (framesPerBeat / 2).coerceIn(4096, maxDelay - 1)
            pingPongActive -> (framesPerBeat / 2).coerceIn(4096, maxDelay - 1)
            else -> ((framesPerBeat * 3) / 4).coerceIn(4096, maxDelay - 1)
        }
        val echoFeedback = when {
            echoSlamActive -> 0.72f
            pingPongActive -> 0.54f + w * 0.24f
            echoActive -> 0.56f + w * 0.24f
            else -> 0.44f
        }

        val gateStepFrames = (framesPerBeat / 4).coerceAtLeast(1024)
        val lfoRateHz = (clampedBpm / 60.0) / 8.0
        val panRateHz = (clampedBpm / 60.0) / 2.0
        val crushFactor = (2 + (w * 10f).toInt()).coerceIn(2, 14)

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

            // 4. Stereo 4-Stage Phaser
            if (fxType == BeatFxType.PHASER) {
                modPhase += 2.0 * PI * lfoRateHz / sampleRate
                if (modPhase > 2.0 * PI) modPhase -= 2.0 * PI
                val sweep = (0.5 + 0.5 * sin(modPhase)).toFloat()
                val coeff = (-0.82f + sweep * 1.42f).coerceIn(-0.88f, 0.88f)

                var pL = inL + phaserFbL * 0.42f
                var pR = inR + phaserFbR * 0.42f
                for (st in 0 until 4) {
                    val yL = coeff * pL + phaserApL[st]
                    phaserApL[st] = pL - coeff * yL
                    pL = yL

                    val yR = coeff * pR + phaserApR[st]
                    phaserApR[st] = pR - coeff * yR
                    pR = yR
                }
                phaserFbL = pL.coerceIn(-1.2f, 1.2f)
                phaserFbR = pR.coerceIn(-1.2f, 1.2f)
                inL = inL * (1f - w * 0.45f) + pL * (w * 0.55f)
                inR = inR * (1f - w * 0.45f) + pR * (w * 0.55f)
            }

            // 5. Jet Flanger
            if (fxType == BeatFxType.FLANGER) {
                flangerBufL[flangerWrite] = inL
                flangerBufR[flangerWrite] = inR
                modPhase += 2.0 * PI * lfoRateHz / sampleRate
                if (modPhase > 2.0 * PI) modPhase -= 2.0 * PI
                val delayL = (22.0 + (0.5 + 0.5 * sin(modPhase)) * 240.0).toInt()
                val delayR = (22.0 + (0.5 + 0.5 * sin(modPhase + 0.65)) * 240.0).toInt()
                val flL = flangerBufL[(flangerWrite - delayL + flangerBufL.size) and (flangerBufL.size - 1)]
                val flR = flangerBufR[(flangerWrite - delayR + flangerBufR.size) and (flangerBufR.size - 1)]
                flangerBufL[flangerWrite] = (inL + flL * 0.48f).coerceIn(-1.5f, 1.5f)
                flangerBufR[flangerWrite] = (inR + flR * 0.48f).coerceIn(-1.5f, 1.5f)
                flangerWrite = (flangerWrite + 1) and (flangerBufL.size - 1)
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

            // 9. Dub Echo / Ping-Pong / Echo Slam Freeze
            var readIdx = echoWrite - echoDelayFrames
            if (readIdx < 0) readIdx += maxDelay
            val delL = echoBufL[readIdx]
            val delR = echoBufR[readIdx]

            echoHpStateL += 0.045f * (delL - echoHpStateL)
            echoHpStateR += 0.045f * (delR - echoHpStateR)
            val hpDelL = delL - echoHpStateL
            val hpDelR = delR - echoHpStateR

            val dryPass: Float
            val sendL: Float
            val sendR: Float
            val echoReturn: Float
            when {
                echoSlamActive -> {
                    if (slamCaptureRemaining > 0) {
                        slamCaptureRemaining--
                        dryPass = 1.0f; sendL = 0.95f; sendR = 0.95f; echoReturn = 0.65f
                    } else {
                        dryPass = 0.0f; sendL = 0.0f; sendR = 0.0f; echoReturn = 0.95f
                    }
                }
                pingPongActive -> {
                    dryPass = 1.0f; sendL = w; sendR = 0f; echoReturn = 0.80f * w
                }
                echoActive -> {
                    dryPass = 1.0f; sendL = w; sendR = w; echoReturn = 0.78f * w
                }
                else -> {
                    dryPass = 1.0f; sendL = 0f; sendR = 0f; echoReturn = 0.48f
                }
            }

            echoBufL[echoWrite] = (inL * sendL + hpDelR * echoFeedback).coerceIn(-1.5f, 1.5f)
            echoBufR[echoWrite] = (inR * sendR + hpDelL * echoFeedback).coerceIn(-1.5f, 1.5f)
            echoWrite++
            if (echoWrite >= maxDelay) echoWrite = 0

            val outAfterEchoL = inL * dryPass + delL * echoReturn
            val outAfterEchoR = inR * dryPass + delR * echoReturn

            // 10. Club Hall / Shimmer Air Space Reverb
            val revSend = if (reverbActive) w else 0f
            val revMix = if (reverbActive) w * 0.72f else 0.30f
            val revFb = if (isShimmer) 0.89f else if (reverbActive) 0.84f else 0.64f

            var sumL = 0f
            var sumR = 0f
            val revInL = (if (isShimmer) shimmerHp.processLeft(outAfterEchoL) else outAfterEchoL) * revSend * 0.25f
            val revInR = (if (isShimmer) shimmerHp.processRight(outAfterEchoR) else outAfterEchoR) * revSend * 0.25f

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
