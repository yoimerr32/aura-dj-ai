package com.auradj.ai.audio

import com.auradj.ai.model.BeatFxType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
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

    fun setLowPass(sampleRate: Float, freq: Float, q: Float = 1.4f) {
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

    fun setHighPass(sampleRate: Float, freq: Float, q: Float = 1.4f) {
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
            val db = knobToDb(effLow)
            lowShelf.setLowShelf(sampleRate, 240f, db, 0.9f)
        }
        if (abs(effMid - lastMid) > 0.005f) {
            lastMid = effMid
            val db = knobToDb(effMid)
            midPeak.setPeaking(sampleRate, 1150f, db, 0.85f)
        }
        if (abs(effHigh - lastHigh) > 0.005f) {
            lastHigh = effHigh
            val db = knobToDb(effHigh)
            highShelf.setHighShelf(sampleRate, 4200f, db, 0.9f)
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
                    // Logarithmic sweep from 16kHz down to 130Hz
                    val amount = (-clampedFilter).coerceIn(0f, 1f)
                    val freq = (16000.0 * (130.0 / 16000.0).pow(amount.toDouble())).toFloat()
                    val q = 0.85f + amount * 1.9f
                    colorFilter.setLowPass(sampleRate, freq, q)
                }
                else -> {
                    filterActive = true
                    // Logarithmic sweep from 35Hz up to 7200Hz
                    val amount = clampedFilter.coerceIn(0f, 1f)
                    val freq = (35.0 * (7200.0 / 35.0).pow(amount.toDouble())).toFloat()
                    val q = 0.85f + amount * 1.9f
                    colorFilter.setHighPass(sampleRate, freq, q)
                }
            }
        }
    }

    private fun knobToDb(knob: Float): Float {
        return if (knob <= 0.5f) {
            // 0.0 -> -26 dB (deep isolator cut), 0.5 -> 0 dB
            val t = knob / 0.5f
            -26f * (1f - t * t)
        } else {
            // 0.5 -> 0 dB, 1.0 -> +6 dB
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
 * Beat-synced DJ Multi-FX rack per deck: Echo Out, Club Reverb, Jet Flanger, Beat Roll (1/4, 1/8, 1/16).
 */
class DeckBeatFxRack(private val sampleRate: Int = 44100) {
    // Echo delay line (up to 2 seconds)
    private val maxDelay = sampleRate * 2
    private val echoBufL = FloatArray(maxDelay)
    private val echoBufR = FloatArray(maxDelay)
    private var echoWrite = 0
    private var echoHpStateL = 0f
    private var echoHpStateR = 0f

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

    // Beat Roll buffer (max 1 beat at 70 BPM ~= 38000 samples)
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
        rollCaptured = false
        rollCapturePos = 0
        rollReadPos = 0
        lastFx = BeatFxType.NONE
    }

    fun processBlock(
        left: FloatArray,
        right: FloatArray,
        frames: Int,
        fxType: BeatFxType,
        wet: Float,
        bpm: Float
    ) {
        val clampedBpm = bpm.coerceIn(70f, 180f)
        val framesPerBeat = ((60.0 / clampedBpm) * sampleRate).toInt().coerceIn(8000, 40000)
        val w = wet.coerceIn(0f, 1f)

        if (fxType != lastFx) {
            if (fxType == BeatFxType.ROLL_1_4 || fxType == BeatFxType.ROLL_1_8 || fxType == BeatFxType.ROLL_1_16) {
                rollCaptured = false
                rollCapturePos = 0
                rollReadPos = 0
                rollLength = when (fxType) {
                    BeatFxType.ROLL_1_4 -> (framesPerBeat / 4).coerceIn(1024, rollBufL.size - 1)
                    BeatFxType.ROLL_1_8 -> (framesPerBeat / 8).coerceIn(512, rollBufL.size - 1)
                    else -> (framesPerBeat / 16).coerceIn(256, rollBufL.size - 1)
                }
            }
            lastFx = fxType
        }

        // Always decay echo/reverb tails gracefully even when switched off so transitions sound organic
        val echoActive = fxType == BeatFxType.ECHO
        val reverbActive = fxType == BeatFxType.REVERB

        // 3/4 beat echo (classic Pioneer club dub echo)
        val echoDelayFrames = ((framesPerBeat * 3) / 4).coerceIn(4096, maxDelay - 1)
        val echoFeedback = if (echoActive) (0.58f + w * 0.24f) else 0.42f
        val echoSend = if (echoActive) w else 0f
        val echoReturn = if (echoActive) (0.75f * w) else 0.45f

        for (i in 0 until frames) {
            var inL = left[i]
            var inR = right[i]

            // 1. Beat Roll (replaces signal with rhythmic stutter slice)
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
                    // Micro-fade at loop edges to prevent clicks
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

            // 2. Jet Flanger
            if (fxType == BeatFxType.FLANGER) {
                flangerBufL[flangerWrite] = inL
                flangerBufR[flangerWrite] = inR

                val lfoRateHz = (clampedBpm / 60.0) / 8.0 // 2-bar sweep
                flangerPhase += 2.0 * PI * lfoRateHz / sampleRate
                if (flangerPhase > 2.0 * PI) flangerPhase -= 2.0 * PI

                val modL = 0.5 + 0.5 * sin(flangerPhase)
                val modR = 0.5 + 0.5 * sin(flangerPhase + 0.6)
                val delayL = (22.0 + modL * 240.0).toInt()
                val delayR = (22.0 + modR * 240.0).toInt()

                val readL = (flangerWrite - delayL + flangerBufL.size) and (flangerBufL.size - 1)
                val readR = (flangerWrite - delayR + flangerBufR.size) and (flangerBufR.size - 1)
                val flL = flangerBufL[readL]
                val flR = flangerBufR[readR]

                flangerBufL[flangerWrite] = (inL + flL * 0.45f).coerceIn(-1.5f, 1.5f)
                flangerBufR[flangerWrite] = (inR + flR * 0.45f).coerceIn(-1.5f, 1.5f)
                flangerWrite = (flangerWrite + 1) and (flangerBufL.size - 1)

                inL = inL * (1f - w * 0.45f) + flL * (w * 0.65f)
                inR = inR * (1f - w * 0.45f) + flR * (w * 0.65f)
            }

            // 3. Beat-Synced Echo with warm HPF damped feedback
            var readIdx = echoWrite - echoDelayFrames
            if (readIdx < 0) readIdx += maxDelay
            val delL = echoBufL[readIdx]
            val delR = echoBufR[readIdx]

            // Simple 1-pole HPF on echo feedback to clear muddy sub-bass buildup
            echoHpStateL += 0.04f * (delL - echoHpStateL)
            echoHpStateR += 0.04f * (delR - echoHpStateR)
            val hpDelL = delL - echoHpStateL
            val hpDelR = delR - echoHpStateR

            // Ping-pong subtle cross-feedback
            echoBufL[echoWrite] = (inL * echoSend + hpDelR * echoFeedback).coerceIn(-1.5f, 1.5f)
            echoBufR[echoWrite] = (inR * echoSend + hpDelL * echoFeedback).coerceIn(-1.5f, 1.5f)
            echoWrite++
            if (echoWrite >= maxDelay) echoWrite = 0

            val outAfterEchoL = inL + delL * echoReturn
            val outAfterEchoR = inR + delR * echoReturn

            // 4. Club Reverb (Freeverb-style with natural tail decay)
            val revSend = if (reverbActive) w else 0f
            val revMix = if (reverbActive) w * 0.72f else 0.35f
            val revFb = if (reverbActive) 0.84f else 0.65f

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

            left[i] = outAfterEchoL * (1f - (if (reverbActive) w * 0.25f else 0f)) + apOutL * revMix
            right[i] = outAfterEchoR * (1f - (if (reverbActive) w * 0.25f else 0f)) + apOutR * revMix
        }
    }
}

/**
 * Smooth soft-knee master limiter to keep dual-deck club mixes punchy and distortion-free.
 */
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
