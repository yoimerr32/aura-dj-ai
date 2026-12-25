package com.auradj.ai.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DeckUiState
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SyncDecision
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Real-time stereo DJ deck with lock-free block-boundary state handoff:
 * - No allocations, blocking locks, disk I/O, or UI callbacks inside [renderBlock]
 * - Smooth per-sample gain ramping and anti-click phase snap crossfade
 * - Split dry/insert path and post-crossfader Echo/Reverb tail bus
 * - Configurable Vinyl Brake & reverse Backspin durations for exact back-timed transitions
 */
class DjDeckChannel(val deckId: DeckId, private val sampleRate: Int = 44100) {

    private data class PendingTrackLoad(
        val track: PcmAudioTrack,
        val seekMs: Long,
        val resetMixer: Boolean
    )

    private data class PendingBackspin(val durationMs: Int)
    private data class PendingVinylBrake(val enable: Boolean, val durationMs: Int)

    private val pendingLoad = AtomicReference<PendingTrackLoad?>(null)
    private val pendingSeekMs = AtomicReference<Long?>(null)
    private val pendingPhaseSnapFrames = AtomicReference<Double?>(null)
    private val pendingBackspin = AtomicReference<PendingBackspin?>(null)
    private val pendingVinylBrake = AtomicReference<PendingVinylBrake?>(null)
    @Volatile private var pendingResetMixer = false
    @Volatile private var pendingClearTrack = false

    /** Incremented atomically when a track reaches natural end inside audio thread. */
    val trackEndedCount = AtomicInteger(0)

    @Volatile var loadedTrack: PcmAudioTrack? = null
        private set

    @Volatile var isPlaying: Boolean = false
    @Volatile var positionFrames: Double = 0.0
    @Volatile var playbackRate: Float = 1.0f

    // Jog wheel, Vinyl Brake, and Reverse Vinyl Backspin dynamics
    @Volatile var jogNudgeRate: Float = 0f
    @Volatile var isVinylBraking: Boolean = false
    @Volatile private var vinylBrakeSpeed: Float = 1.0f
    @Volatile private var vinylBrakeDecelPerSample: Float = 1.0f / (sampleRate * 0.85f)
    @Volatile var isBackspinning: Boolean = false
    @Volatile private var backspinFramesLeft: Int = 0
    @Volatile private var backspinTotalFrames: Int = 1

    // 3-Band EQ & Color Filter
    @Volatile var eqLow: Float = 0.5f
    @Volatile var eqMid: Float = 0.5f
    @Volatile var eqHigh: Float = 0.5f
    @Volatile var killLow: Boolean = false
    @Volatile var killMid: Boolean = false
    @Volatile var killHigh: Boolean = false
    @Volatile var filterValue: Float = 0.0f
    @Volatile var channelVolume: Float = 1.0f
    @Volatile var syncEnabled: Boolean = false

    // Real-time 3-Stem Levels (0.0 = muted, 1.0 = full)
    @Volatile var stemVocal: Float = 1.0f
    @Volatile var stemMelody: Float = 1.0f
    @Volatile var stemBeat: Float = 1.0f

    // Beat FX
    @Volatile var activeFx: BeatFxType = BeatFxType.NONE
    @Volatile var fxWet: Float = 0.55f

    // Quantized Loop State
    @Volatile var loopActive: Boolean = false
    @Volatile var loopBeats: Int = 4
    @Volatile var loopStartFrame: Double = 0.0
    @Volatile var loopEndFrame: Double = 0.0

    // Telemetry
    @Volatile var vuLeft: Float = 0f
    @Volatile var vuRight: Float = 0f
    @Volatile var platterAngleDeg: Float = 0f
    @Volatile var onTrackEnded: ((DeckId) -> Unit)? = null

    // Audio-thread-only smoothed states & anti-click phase crossfade
    private var smoothChannelVol = 1.0f
    private var crossfadeActive = false
    private var crossfadeOldPos = 0.0
    private var crossfadeFramesLeft = 0
    private val crossfadeTotalFrames = 256

    private val stemSeparator = RealTimeStemSeparator(sampleRate.toFloat())
    private val toneProcessor = DeckToneProcessor(sampleRate.toFloat())
    private val fxRack = DeckBeatFxRack(sampleRate)

    /**
     * Thread-safe load: updates visible metadata immediately while deferring DSP state resets
     * cleanly to the next block boundary on the audio thread (preventing data races).
     */
    fun loadTrack(track: PcmAudioTrack, autoSeekMs: Long = 0L, resetMixer: Boolean = true) {
        isPlaying = false
        loopActive = false
        isVinylBraking = false
        isBackspinning = false
        vinylBrakeSpeed = 1.0f
        loadedTrack = track
        val maxFrame = (track.totalFrames - 2).coerceAtLeast(0).toDouble()
        positionFrames = ((autoSeekMs.coerceAtLeast(0L) / 1000.0) * sampleRate).coerceIn(0.0, maxFrame)
        if (resetMixer) applyMixerNeutralFields()
        pendingSeekMs.set(null)
        pendingPhaseSnapFrames.set(null)
        pendingBackspin.set(null)
        pendingVinylBrake.set(null)
        pendingClearTrack = false
        pendingLoad.set(PendingTrackLoad(track, autoSeekMs, resetMixer))
    }

    /** Clears loaded track safely on the next audio block boundary. */
    fun unloadTrack() {
        isPlaying = false
        loopActive = false
        isVinylBraking = false
        isBackspinning = false
        loadedTrack = null
        positionFrames = 0.0
        applyMixerNeutralFields()
        pendingLoad.set(null)
        pendingClearTrack = true
    }

    /** Updates TrackInfo (e.g. after background analysis completes) without interrupting playback. */
    fun updateTrackInfoIfMatching(updatedInfo: com.auradj.ai.model.TrackInfo) {
        val current = loadedTrack ?: return
        if (current.info.id == updatedInfo.id) {
            loadedTrack = PcmAudioTrack(updatedInfo, current.pcmStereo, current.sampleRate)
        }
    }

    fun seekMs(ms: Long) {
        val t = loadedTrack ?: return
        val maxFrame = (t.totalFrames - 2).coerceAtLeast(0).toDouble()
        val clamped = ((ms.coerceAtLeast(0L) / 1000.0) * sampleRate).coerceIn(0.0, maxFrame)
        positionFrames = clamped
        pendingSeekMs.set(ms.coerceAtLeast(0L))
    }

    internal fun requestSmoothPhaseJump(newFramePos: Double) {
        if (!isPlaying) {
            positionFrames = newFramePos
            pendingSeekMs.set(((newFramePos / sampleRate) * 1000.0).toLong())
        } else {
            pendingPhaseSnapFrames.set(newFramePos)
        }
    }

    fun getPositionMs(): Long = ((positionFrames / sampleRate) * 1000.0).toLong()

    fun getRemainingMs(): Long {
        val dur = loadedTrack?.durationMs ?: return 0L
        return (dur - getPositionMs()).coerceAtLeast(0L)
    }

    /** Returns effective BPM if track analysis is READY, or null when BPM is unknown. */
    fun getEffectiveBpmOrNull(): Float? {
        val baseBpm = loadedTrack?.info?.bpmOrNull ?: return null
        return baseBpm * playbackRate.coerceIn(SyncPolicy.ENGINE_MIN_RATE, SyncPolicy.ENGINE_MAX_RATE)
    }

    /** Legacy helper for DSP FX beat timing when analysis may still be pending (falls back to 120 BPM only for FX clock). */
    fun getEffectiveBpm(): Float = getEffectiveBpmOrNull() ?: 120f

    fun getCurrentSection(): SectionType? {
        val info = loadedTrack?.info ?: return null
        if (!info.isAnalysisReady) return null
        val pos = getPositionMs()
        return info.sections.firstOrNull { pos >= it.startMs && pos < it.endMs }?.type
            ?: info.sections.lastOrNull()?.type
    }

    fun getBeatPhaseAndBar(): Pair<Float, Int> {
        val analysis = loadedTrack?.info?.analysis ?: return 0f to 0
        val bpm = analysis.bpm.coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)
        val msPerBeat = 60000.0 / bpm
        val posMs = getPositionMs().toDouble()
        val relMs = posMs - analysis.firstBeatMs
        val totalBeats = relMs / msPerBeat
        val beatIdx = floor(totalBeats).toInt()
        val phase = (totalBeats - floor(totalBeats)).toFloat().coerceIn(0f, 1f)
        val barBeat = ((beatIdx % 4) + 4) % 4
        return phase to barBeat
    }

    fun engageQuantizedLoopAt(startMs: Long, beats: Int) {
        val track = loadedTrack ?: return
        val bpm = track.info.bpmOrNull ?: return
        val framesPerBeat = (60.0 / bpm.coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)) * sampleRate
        val startF = ((startMs.coerceAtLeast(0L) / 1000.0) * sampleRate)
            .coerceIn(0.0, (track.totalFrames - 4096).coerceAtLeast(0).toDouble())
        val endF = (startF + framesPerBeat * beats).coerceAtMost((track.totalFrames - 2).toDouble())
        if (endF > startF + 2048) {
            loopBeats = beats
            loopStartFrame = startF
            loopEndFrame = endF
            seekMs(startMs)
            loopActive = true
        }
    }

    fun toggleLoop(beats: Int) {
        val track = loadedTrack ?: return
        if (loopActive && loopBeats == beats) {
            loopActive = false
            return
        }
        val bpm = track.info.bpmOrNull ?: 120f
        loopBeats = beats
        val framesPerBeat = (60.0 / bpm.coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)) * sampleRate
        val start = positionFrames
        val end = (start + framesPerBeat * beats).coerceAtMost((track.totalFrames - 2).toDouble())
        if (end > start + 2048) {
            loopStartFrame = start
            loopEndFrame = end
            loopActive = true
        }
    }

    fun triggerVinylBrake(enable: Boolean, durationMs: Int = 850) {
        val safeDur = durationMs.coerceIn(180, 2200)
        isVinylBraking = enable
        if (enable) {
            isBackspinning = false
            activeFx = BeatFxType.VINYL_BRAKE
            vinylBrakeDecelPerSample = 1.0f / (sampleRate * (safeDur / 1000.0f))
        } else {
            if (activeFx == BeatFxType.VINYL_BRAKE) activeFx = BeatFxType.NONE
        }
        pendingVinylBrake.set(PendingVinylBrake(enable, safeDur))
    }

    fun triggerBackspin(durationMs: Int = 540) {
        if (!isPlaying) return
        val safeDur = durationMs.coerceIn(220, 1800)
        isVinylBraking = false
        isBackspinning = true
        activeFx = BeatFxType.BACKSPIN
        val total = ((safeDur / 1000.0) * sampleRate).toInt().coerceIn(8000, sampleRate * 2)
        backspinTotalFrames = total
        backspinFramesLeft = total
        pendingBackspin.set(PendingBackspin(safeDur))
    }

    fun resetMixerNeutral(clearFxTails: Boolean = false) {
        applyMixerNeutralFields()
        if (clearFxTails) pendingResetMixer = true
    }

    private fun applyMixerNeutralFields() {
        eqLow = 0.5f
        eqMid = 0.5f
        eqHigh = 0.5f
        killLow = false
        killMid = false
        killHigh = false
        stemVocal = 1.0f
        stemMelody = 1.0f
        stemBeat = 1.0f
        filterValue = 0.0f
        channelVolume = 1.0f
        activeFx = BeatFxType.NONE
        isVinylBraking = false
        isBackspinning = false
        vinylBrakeSpeed = 1.0f
    }

    fun hasActiveFxTails(): Boolean = fxRack.hasActiveTails()

    private fun consumePendingCommandsOnAudioThread() {
        if (pendingClearTrack) {
            pendingClearTrack = false
            stemSeparator.reset()
            toneProcessor.reset()
            fxRack.reset()
            crossfadeActive = false
            smoothChannelVol = 1.0f
            return
        }

        val load = pendingLoad.getAndSet(null)
        if (load != null) {
            stemSeparator.reset()
            toneProcessor.reset()
            fxRack.reset()
            crossfadeActive = false
            smoothChannelVol = channelVolume.coerceIn(0f, 1.2f)
        }

        if (pendingResetMixer) {
            pendingResetMixer = false
            stemSeparator.reset()
            toneProcessor.reset()
            fxRack.reset()
        }

        val seek = pendingSeekMs.getAndSet(null)
        if (seek != null) {
            val t = loadedTrack
            if (t != null) {
                val maxFrame = (t.totalFrames - 2).coerceAtLeast(0).toDouble()
                positionFrames = ((seek / 1000.0) * sampleRate).coerceIn(0.0, maxFrame)
                crossfadeActive = false
            }
        }

        val phaseTarget = pendingPhaseSnapFrames.getAndSet(null)
        if (phaseTarget != null) {
            val t = loadedTrack
            if (t != null) {
                val maxFrame = (t.totalFrames - 2).coerceAtLeast(0).toDouble()
                crossfadeOldPos = positionFrames
                positionFrames = phaseTarget.coerceIn(0.0, maxFrame)
                crossfadeFramesLeft = crossfadeTotalFrames
                crossfadeActive = true
            }
        }

        val brake = pendingVinylBrake.getAndSet(null)
        if (brake != null) {
            if (brake.enable) {
                isBackspinning = false
                isVinylBraking = true
                vinylBrakeSpeed = 1.0f
                vinylBrakeDecelPerSample = 1.0f / (sampleRate * (brake.durationMs / 1000.0f))
            } else {
                isVinylBraking = false
                vinylBrakeSpeed = 1.0f
            }
        }

        val spin = pendingBackspin.getAndSet(null)
        if (spin != null && isPlaying) {
            isVinylBraking = false
            isBackspinning = true
            val total = ((spin.durationMs / 1000.0) * sampleRate).toInt().coerceIn(8000, sampleRate * 2)
            backspinTotalFrames = total
            backspinFramesLeft = total
        }
    }

    /** Convenience single-buffer render for callers/tests that do not need split FX tails. */
    fun renderBlock(outL: FloatArray, outR: FloatArray, frames: Int) {
        val tailL = FloatArray(frames)
        val tailR = FloatArray(frames)
        renderBlockSplit(outL, outR, tailL, tailR, frames, crossfaderSendScale = 1.0f)
        for (i in 0 until frames) {
            outL[i] += tailL[i]
            outR[i] += tailR[i]
        }
    }

    /**
     * Zero-allocation block render producing:
     * - [outL]/[outR]: channel dry + insert audio (multiplied by smoothed channelVolume)
     * - [tailOutL]/[tailOutR]: post-fader Echo/Reverb tails (bypassing crossfader attenuation)
     */
    fun renderBlockSplit(
        outL: FloatArray,
        outR: FloatArray,
        tailOutL: FloatArray,
        tailOutR: FloatArray,
        frames: Int,
        crossfaderSendScale: Float = 1.0f
    ) {
        consumePendingCommandsOnAudioThread()

        val track = loadedTrack
        if (track == null || track.totalFrames < 4) {
            for (i in 0 until frames) {
                outL[i] = 0f; outR[i] = 0f
                tailOutL[i] = 0f; tailOutR[i] = 0f
            }
            vuLeft *= 0.85f
            vuRight *= 0.85f
            return
        }

        val pcm = track.pcmStereo
        val maxFrame = track.totalFrames - 2
        val playing = isPlaying

        var peakL = 0f
        var peakR = 0f

        if (playing) {
            val baseRate = playbackRate.coerceIn(SyncPolicy.ENGINE_MIN_RATE, SyncPolicy.ENGINE_MAX_RATE)
            val nudge = jogNudgeRate.coerceIn(-0.4f, 0.4f)
            var currentPos = positionFrames
            var lastSpeed = baseRate

            for (i in 0 until frames) {
                var step: Double
                if (isBackspinning) {
                    if (backspinFramesLeft <= 0) {
                        isBackspinning = false
                        isPlaying = false
                        if (activeFx == BeatFxType.BACKSPIN) activeFx = BeatFxType.NONE
                        for (j in i until frames) {
                            outL[j] = 0f
                            outR[j] = 0f
                        }
                        break
                    }
                    val p = 1f - (backspinFramesLeft.toFloat() / backspinTotalFrames.toFloat())
                    val spinSpeed = if (p < 0.22f) {
                        -(0.8f + (p / 0.22f) * 2.8f)
                    } else {
                        val decel = (p - 0.22f) / 0.78f
                        -(3.6f * (1f - decel) * (1f - decel) + 0.15f)
                    }
                    backspinFramesLeft--
                    step = spinSpeed.toDouble()
                    lastSpeed = spinSpeed
                } else {
                    if (isVinylBraking) {
                        vinylBrakeSpeed = max(0f, vinylBrakeSpeed - vinylBrakeDecelPerSample)
                        if (vinylBrakeSpeed <= 0.001f) {
                            isPlaying = false
                            isVinylBraking = false
                            vinylBrakeSpeed = 1.0f
                            if (activeFx == BeatFxType.VINYL_BRAKE) activeFx = BeatFxType.NONE
                            for (j in i until frames) {
                                outL[j] = 0f
                                outR[j] = 0f
                            }
                            break
                        }
                    } else if (vinylBrakeSpeed < 1.0f) {
                        vinylBrakeSpeed = min(1.0f, vinylBrakeSpeed + 0.002f)
                    }
                    val eff = (baseRate + nudge) * vinylBrakeSpeed
                    step = eff.toDouble().coerceAtLeast(0.0)
                    lastSpeed = eff
                }

                if (currentPos < 0.0) {
                    currentPos = 0.0
                    if (isBackspinning) {
                        outL[i] = 0f
                        outR[i] = 0f
                        continue
                    }
                }
                val idx0 = currentPos.toInt()
                if (idx0 >= maxFrame) {
                    isPlaying = false
                    currentPos = maxFrame.toDouble()
                    for (j in i until frames) {
                        outL[j] = 0f
                        outR[j] = 0f
                    }
                    trackEndedCount.incrementAndGet()
                    onTrackEnded?.invoke(deckId)
                    break
                }

                val frac = (currentPos - idx0).toFloat()
                val base0 = idx0 * 2
                val base1 = base0 + 2

                val l0 = pcm[base0] / 32768f
                val r0 = pcm[base0 + 1] / 32768f
                val l1 = pcm[base1] / 32768f
                val r1 = pcm[base1 + 1] / 32768f

                var sL = l0 + (l1 - l0) * frac
                var sR = r0 + (r1 - r0) * frac

                // Smooth crossfade from old read pointer during phase snap (prevents click)
                if (crossfadeActive && crossfadeFramesLeft > 0) {
                    val oIdx = crossfadeOldPos.toInt().coerceIn(0, maxFrame)
                    val oFrac = (crossfadeOldPos - oIdx).toFloat().coerceIn(0f, 1f)
                    val oBase = oIdx * 2
                    val ol = (pcm[oBase] + (pcm[oBase + 2] - pcm[oBase]) * oFrac) / 32768f
                    val or = (pcm[oBase + 1] + (pcm[oBase + 3] - pcm[oBase + 1]) * oFrac) / 32768f
                    val alpha = 1f - (crossfadeFramesLeft.toFloat() / crossfadeTotalFrames.toFloat())
                    sL = ol * (1f - alpha) + sL * alpha
                    sR = or * (1f - alpha) + sR * alpha
                    crossfadeOldPos += step
                    crossfadeFramesLeft--
                    if (crossfadeFramesLeft <= 0) crossfadeActive = false
                }

                // Fade backspin tail gently at very end to prevent click
                if (isBackspinning && backspinFramesLeft < 2400) {
                    val fade = backspinFramesLeft / 2400f
                    sL *= fade
                    sR *= fade
                }

                outL[i] = sL
                outR[i] = sR

                currentPos += step
                if (!isBackspinning && loopActive && currentPos >= loopEndFrame && loopEndFrame > loopStartFrame) {
                    currentPos = loopStartFrame + (currentPos - loopEndFrame)
                }
            }
            positionFrames = currentPos.coerceIn(0.0, maxFrame.toDouble())
            val blockSec = frames.toFloat() / sampleRate.toFloat()
            platterAngleDeg = ((platterAngleDeg + blockSec * 200f * lastSpeed) % 360f + 360f) % 360f
        } else {
            for (i in 0 until frames) {
                outL[i] = 0f
                outR[i] = 0f
            }
        }

        // 1. Crossover + Mid/Side Stem Processor
        stemSeparator.processBlock(outL, outR, frames, stemVocal, stemMelody, stemBeat)

        // 2. 3-Band EQ & Color FX Filter
        toneProcessor.updateParameters(eqLow, eqMid, eqHigh, killLow, killMid, killHigh, filterValue)
        toneProcessor.processBlock(outL, outR, frames)

        // 3. Beat FX Rack (split dry vs post-crossfader Echo/Reverb tails)
        val targetVol = channelVolume.coerceIn(0f, 1.2f)
        val sendScale = (targetVol * crossfaderSendScale).coerceIn(0f, 1.2f)
        fxRack.processBlockSplit(outL, outR, tailOutL, tailOutR, frames, activeFx, fxWet, getEffectiveBpm(), sendScale)

        // 4. Smoothed channel fader volume + VU telemetry
        val volStep = (targetVol - smoothChannelVol) / frames.toFloat()
        var v = smoothChannelVol
        for (i in 0 until frames) {
            v += volStep
            val l = outL[i] * v
            val r = outR[i] * v
            outL[i] = l
            outR[i] = r
            val al = max(abs(l), abs(tailOutL[i]))
            val ar = max(abs(r), abs(tailOutR[i]))
            if (al > peakL) peakL = al
            if (ar > peakR) peakR = ar
        }
        smoothChannelVol = targetVol

        vuLeft = if (peakL > vuLeft) peakL else vuLeft * 0.86f + peakL * 0.14f
        vuRight = if (peakR > vuRight) peakR else vuRight * 0.86f + peakR * 0.14f
    }

    fun toUiState(): DeckUiState {
        val (phase, barBeat) = getBeatPhaseAndBar()
        val t = loadedTrack
        return DeckUiState(
            deckId = deckId,
            track = t?.info,
            isPlaying = isPlaying,
            isLoaded = t != null,
            positionMs = getPositionMs(),
            durationMs = t?.durationMs ?: 0L,
            playbackRate = playbackRate,
            effectiveBpm = getEffectiveBpmOrNull(),
            currentSection = getCurrentSection(),
            eqLow = eqLow,
            eqMid = eqMid,
            eqHigh = eqHigh,
            killLow = killLow,
            killMid = killMid,
            killHigh = killHigh,
            stemVocal = stemVocal,
            stemMelody = stemMelody,
            stemBeat = stemBeat,
            filterValue = filterValue,
            channelVolume = channelVolume,
            syncEnabled = syncEnabled,
            loopActive = loopActive,
            loopBeats = loopBeats,
            loopStartMs = ((loopStartFrame / sampleRate) * 1000.0).toLong(),
            loopEndMs = ((loopEndFrame / sampleRate) * 1000.0).toLong(),
            activeFx = activeFx,
            fxWet = fxWet,
            vuLeft = vuLeft.coerceIn(0f, 1f),
            vuRight = vuRight.coerceIn(0f, 1f),
            beatPhase = phase,
            barBeat = barBeat,
            platterAngleDeg = platterAngleDeg,
            isVinylBraking = isVinylBraking,
            isBackspinning = isBackspinning
        )
    }
}

/**
 * Triple-Deck real-time stereo PCM club mixer:
 * - Deck A + Deck B on equal-power smoothed Crossfader
 * - Deck C independent Auxiliary channel
 * - Post-crossfader Echo/Reverb tail bus preserving FX tails across cuts
 * - Shared [renderMasterBlock] used identically by live AudioTrack and offline DSP test renderer
 */
class DjAudioEngine(val sampleRate: Int = 44100) {
    val deckA = DjDeckChannel(DeckId.A, sampleRate)
    val deckB = DjDeckChannel(DeckId.B, sampleRate)
    val deckC = DjDeckChannel(DeckId.C, sampleRate)

    @Volatile var crossfader: Float = -1.0f // -1.0 = A, 0.0 = Center, +1.0 = B
    @Volatile var deckCMixLevel: Float = 0.0f // 0.0 .. 1.0 independent 3rd deck fader
    @Volatile var masterVolume: Float = 0.92f
    @Volatile var masterVuLeft: Float = 0f
    @Volatile var masterVuRight: Float = 0f

    @Volatile private var running = false
    private var audioThread: Thread? = null

    // Smoothed master-bus gains (audio-thread only)
    private var smoothGainA = 1.0f
    private var smoothGainB = 0.0f
    private var smoothGainC = 0.0f
    private var smoothMaster = 0.92f

    // Pre-allocated scratch buffers for zero-allocation audio loop
    private val maxScratchFrames = 2048
    private val aL = FloatArray(maxScratchFrames)
    private val aR = FloatArray(maxScratchFrames)
    private val aTailL = FloatArray(maxScratchFrames)
    private val aTailR = FloatArray(maxScratchFrames)
    private val bL = FloatArray(maxScratchFrames)
    private val bR = FloatArray(maxScratchFrames)
    private val bTailL = FloatArray(maxScratchFrames)
    private val bTailR = FloatArray(maxScratchFrames)
    private val cL = FloatArray(maxScratchFrames)
    private val cR = FloatArray(maxScratchFrames)
    private val cTailL = FloatArray(maxScratchFrames)
    private val cTailR = FloatArray(maxScratchFrames)

    fun deck(id: DeckId): DjDeckChannel = when (id) {
        DeckId.A -> deckA
        DeckId.B -> deckB
        DeckId.C -> deckC
    }

    fun oppositeMainDeck(id: DeckId): DjDeckChannel = if (id == DeckId.A) deckB else deckA

    /**
     * Synchronizes target deck using centralized [SyncPolicy].
     * Refuses to sync if master is braking/backspinning, or if either track lacks READY BPM.
     */
    fun syncDeckTo(
        targetId: DeckId,
        masterId: DeckId,
        snapPhase: Boolean = true,
        mode: SyncMode = SyncMode.AUTO_DJ
    ): Boolean = syncDeckToDetailed(targetId, masterId, snapPhase, mode).canSync

    fun syncDeckToDetailed(
        targetId: DeckId,
        masterId: DeckId,
        snapPhase: Boolean = true,
        mode: SyncMode = SyncMode.AUTO_DJ
    ): SyncDecision {
        val target = deck(targetId)
        val master = deck(masterId)
        val targetTrack = target.loadedTrack?.info
        val masterTrack = master.loadedTrack?.info

        if (targetTrack == null || masterTrack == null || !targetTrack.isAnalysisReady || !masterTrack.isAnalysisReady) {
            target.playbackRate = 1.0f
            target.syncEnabled = false
            return SyncDecision(canSync = false, reason = "Análisis no disponible para sincronizar")
        }

        // Never use a braking or backspinning deck as a phase/tempo reference
        if (master.isVinylBraking || master.isBackspinning) {
            return SyncDecision(canSync = false, reason = "Deck maestro frenando o en backspin")
        }

        val masterBpm = master.getEffectiveBpmOrNull()
        val targetBaseBpm = targetTrack.bpmOrNull
        val decision = SyncPolicy.evaluate(
            masterEffectiveBpm = masterBpm,
            targetBaseBpm = targetBaseBpm,
            masterConfidence = masterTrack.analysis?.bpmConfidence ?: 0f,
            targetConfidence = targetTrack.analysis?.bpmConfidence ?: 0f,
            mode = mode
        )

        if (!decision.canSync) {
            target.playbackRate = 1.0f
            target.syncEnabled = false
            return decision
        }

        target.playbackRate = decision.playbackRate
        target.syncEnabled = true

        if (snapPhase && master.isPlaying && !master.isVinylBraking && !master.isBackspinning) {
            val (masterPhase, _) = master.getBeatPhaseAndBar()
            val (targetPhase, _) = target.getBeatPhaseAndBar()
            var deltaBeats = (masterPhase - targetPhase).toDouble()
            if (deltaBeats > 0.5) deltaBeats -= 1.0
            if (deltaBeats < -0.5) deltaBeats += 1.0

            val framesPerBeat = (60.0 / targetBaseBpm!!) * sampleRate
            val newPos = (target.positionFrames + deltaBeats * framesPerBeat)
                .coerceIn(0.0, (target.loadedTrack!!.totalFrames - 2).toDouble())
            target.requestSmoothPhaseJump(newPos)
        }
        return decision
    }

    /**
     * Manual Pro helper to adjust synced tempo across decks.
     * Note: Auto-DJ Tempo Glide is intentionally disabled in v3.1.0 while Key Lock is absent.
     */
    fun setSyncedTempoBpm(targetBpm: Float, primaryId: DeckId) {
        val clamped = targetBpm.coerceIn(SyncPolicy.ENGINE_MIN_BPM, SyncPolicy.ENGINE_MAX_BPM)
        listOf(deckA, deckB, deckC).forEach { d ->
            val baseBpm = d.loadedTrack?.info?.bpmOrNull ?: return@forEach
            if (d.deckId == primaryId || d.syncEnabled) {
                val decision = SyncPolicy.evaluate(
                    masterEffectiveBpm = clamped,
                    targetBaseBpm = baseBpm,
                    mode = SyncMode.MANUAL_PRO
                )
                if (decision.canSync) {
                    d.playbackRate = decision.playbackRate
                }
            }
        }
    }

    /**
     * Renders one stereo float block through the EXACT production DSP graph.
     * Called by [runAudioLoop] AND by offline DSP tests (zero parallel implementations).
     */
    fun renderMasterBlock(mixOutL: FloatArray, mixOutR: FloatArray, frames: Int) {
        val blockFrames = frames.coerceIn(1, maxScratchFrames)

        val xf = crossfader.coerceIn(-1f, 1f)
        val t = (xf + 1f) * 0.5f
        val targetGainA = cos(t * PI * 0.5).toFloat().coerceIn(0f, 1f)
        val targetGainB = sin(t * PI * 0.5).toFloat().coerceIn(0f, 1f)
        val renderC = deckC.isPlaying || deckCMixLevel > 0.01f || deckC.hasActiveFxTails()
        val targetGainC = if (renderC) deckCMixLevel.coerceIn(0f, 1.0f) else 0f
        val targetMaster = masterVolume.coerceIn(0f, 1.25f)

        // Feed FX sends with current channel crossfader presence (for Echo Slam, always full send during capture)
        val sendA = if (deckA.activeFx == BeatFxType.ECHO_SLAM) 1.0f else targetGainA
        val sendB = if (deckB.activeFx == BeatFxType.ECHO_SLAM) 1.0f else targetGainB

        deckA.renderBlockSplit(aL, aR, aTailL, aTailR, blockFrames, crossfaderSendScale = sendA)
        deckB.renderBlockSplit(bL, bR, bTailL, bTailR, blockFrames, crossfaderSendScale = sendB)
        if (renderC) {
            deckC.renderBlockSplit(cL, cR, cTailL, cTailR, blockFrames, crossfaderSendScale = targetGainC)
        } else {
            deckC.vuLeft *= 0.8f
            deckC.vuRight *= 0.8f
        }

        val stepA = (targetGainA - smoothGainA) / blockFrames.toFloat()
        val stepB = (targetGainB - smoothGainB) / blockFrames.toFloat()
        val stepC = (targetGainC - smoothGainC) / blockFrames.toFloat()
        val stepM = (targetMaster - smoothMaster) / blockFrames.toFloat()

        var gA = smoothGainA
        var gB = smoothGainB
        var gC = smoothGainC
        var gM = smoothMaster

        var peakL = 0f
        var peakR = 0f

        for (i in 0 until blockFrames) {
            gA += stepA
            gB += stepB
            gC += stepC
            gM += stepM

            // Dry signals follow smoothed crossfader; Echo/Reverb tails return independently post-crossfader!
            var sumL = aL[i] * gA + aTailL[i] + bL[i] * gB + bTailL[i]
            var sumR = aR[i] * gA + aTailR[i] + bR[i] * gB + bTailR[i]
            if (renderC) {
                sumL += cL[i] * gC + cTailL[i]
                sumR += cR[i] * gC + cTailR[i]
            }

            val mL = MasterLimiter.process(sumL * gM)
            val mR = MasterLimiter.process(sumR * gM)
            mixOutL[i] = mL
            mixOutR[i] = mR

            val al = abs(mL)
            val ar = abs(mR)
            if (al > peakL) peakL = al
            if (ar > peakR) peakR = ar
        }

        smoothGainA = targetGainA
        smoothGainB = targetGainB
        smoothGainC = targetGainC
        smoothMaster = targetMaster

        masterVuLeft = if (peakL > masterVuLeft) peakL else masterVuLeft * 0.85f + peakL * 0.15f
        masterVuRight = if (peakR > masterVuRight) peakR else masterVuRight * 0.85f + peakR * 0.15f
    }

    fun start() {
        if (running) return
        running = true
        audioThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            runAudioLoop()
        }, "AuraDJ-AudioThread").apply { start() }
    }

    fun stop() {
        running = false
        try {
            audioThread?.join(500)
        } catch (_: InterruptedException) {
        }
        audioThread = null
    }

    private fun runAudioLoop() {
        val blockFrames = 512
        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(blockFrames * 4 * 4)

        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(minBufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        val mixL = FloatArray(blockFrames)
        val mixR = FloatArray(blockFrames)
        val outShort = ShortArray(blockFrames * 2)

        try {
            audioTrack.play()
            while (running) {
                renderMasterBlock(mixL, mixR, blockFrames)
                for (i in 0 until blockFrames) {
                    outShort[i * 2] = (mixL[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    outShort[i * 2 + 1] = (mixR[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                }
                audioTrack.write(outShort, 0, outShort.size)
            }
        } catch (_: Throwable) {
        } finally {
            try {
                audioTrack.pause()
                audioTrack.flush()
                audioTrack.release()
            } catch (_: Throwable) {
            }
        }
    }
}
