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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Real-time stereo DJ deck with:
 * - Fractional resampling & reverse Vinyl Backspin ("rewind")
 * - Real-time 3-Stem Isolation (Vocal / Melody / Beat)
 * - 3-Band Isolator EQ + Resonant Color FX Filter
 * - Pro Club Beat FX Rack (Echo Slam, Gate, Riser, Flanger, Reverb, Rolls)
 * - Quantized Auto-Loop & Beat-Phase Grid
 */
class DjDeckChannel(val deckId: DeckId, private val sampleRate: Int = 44100) {
    @Volatile var loadedTrack: PcmAudioTrack? = null
        private set

    @Volatile var isPlaying: Boolean = false
    @Volatile var positionFrames: Double = 0.0
    @Volatile var playbackRate: Float = 1.0f

    // Jog wheel, Vinyl Brake, and Reverse Vinyl Backspin dynamics
    @Volatile var jogNudgeRate: Float = 0f
    @Volatile var isVinylBraking: Boolean = false
    @Volatile private var vinylBrakeSpeed: Float = 1.0f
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

    private val stemSeparator = RealTimeStemSeparator(sampleRate.toFloat())
    private val toneProcessor = DeckToneProcessor(sampleRate.toFloat())
    private val fxRack = DeckBeatFxRack(sampleRate)

    fun loadTrack(track: PcmAudioTrack, autoSeekMs: Long = 0L) {
        isPlaying = false
        loopActive = false
        isVinylBraking = false
        isBackspinning = false
        vinylBrakeSpeed = 1.0f
        activeFx = BeatFxType.NONE
        stemSeparator.reset()
        toneProcessor.reset()
        fxRack.reset()
        loadedTrack = track
        seekMs(autoSeekMs)
    }

    fun seekMs(ms: Long) {
        val t = loadedTrack ?: return
        val maxFrame = (t.totalFrames - 2).coerceAtLeast(0).toDouble()
        positionFrames = ((ms.coerceAtLeast(0L) / 1000.0) * sampleRate).coerceIn(0.0, maxFrame)
    }

    fun getPositionMs(): Long = ((positionFrames / sampleRate) * 1000.0).toLong()

    fun getEffectiveBpm(): Float {
        val baseBpm = loadedTrack?.info?.bpm ?: 124f
        return baseBpm * playbackRate.coerceIn(0.55f, 1.85f)
    }

    fun getCurrentSection(): SectionType {
        val info = loadedTrack?.info ?: return SectionType.INTRO
        val pos = getPositionMs()
        return info.sections.firstOrNull { pos >= it.startMs && pos < it.endMs }?.type
            ?: info.sections.lastOrNull()?.type
            ?: SectionType.GROOVE
    }

    fun getBeatPhaseAndBar(): Pair<Float, Int> {
        val track = loadedTrack?.info ?: return 0f to 0
        val bpm = track.bpm.coerceIn(60f, 200f)
        val msPerBeat = 60000.0 / bpm
        val posMs = getPositionMs().toDouble()
        val relMs = posMs - track.firstBeatMs
        val totalBeats = relMs / msPerBeat
        val beatIdx = floor(totalBeats).toInt()
        val phase = (totalBeats - floor(totalBeats)).toFloat().coerceIn(0f, 1f)
        val barBeat = ((beatIdx % 4) + 4) % 4
        return phase to barBeat
    }

    fun engageQuantizedLoopAt(startMs: Long, beats: Int) {
        val track = loadedTrack ?: return
        val framesPerBeat = (60.0 / track.info.bpm.coerceIn(60f, 200f)) * sampleRate
        val startF = ((startMs.coerceAtLeast(0L) / 1000.0) * sampleRate).coerceIn(0.0, (track.totalFrames - 4096).coerceAtLeast(0).toDouble())
        val endF = (startF + framesPerBeat * beats).coerceAtMost((track.totalFrames - 2).toDouble())
        if (endF > startF + 2048) {
            loopBeats = beats
            loopStartFrame = startF
            loopEndFrame = endF
            positionFrames = startF
            loopActive = true
        }
    }

    fun toggleLoop(beats: Int) {
        val track = loadedTrack ?: return
        if (loopActive && loopBeats == beats) {
            loopActive = false
            return
        }
        loopBeats = beats
        val framesPerBeat = (60.0 / track.info.bpm.coerceIn(60f, 200f)) * sampleRate
        val start = positionFrames
        val end = (start + framesPerBeat * beats).coerceAtMost((track.totalFrames - 2).toDouble())
        if (end > start + 2048) {
            loopStartFrame = start
            loopEndFrame = end
            loopActive = true
        }
    }

    fun triggerVinylBrake(enable: Boolean) {
        isVinylBraking = enable
        if (enable) {
            isBackspinning = false
            activeFx = BeatFxType.VINYL_BRAKE
            vinylBrakeSpeed = 1.0f
        } else {
            if (activeFx == BeatFxType.VINYL_BRAKE) activeFx = BeatFxType.NONE
            vinylBrakeSpeed = 1.0f
        }
    }

    /**
     * Triggers an authentic reverse DJ Vinyl Backspin ("rewind spinback") over [durationMs].
     */
    fun triggerBackspin(durationMs: Int = 620) {
        if (!isPlaying) return
        isVinylBraking = false
        isBackspinning = true
        activeFx = BeatFxType.BACKSPIN
        val total = ((durationMs / 1000.0) * sampleRate).toInt().coerceIn(8000, sampleRate * 2)
        backspinTotalFrames = total
        backspinFramesLeft = total
    }

    fun resetMixerNeutral() {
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

    fun renderBlock(outL: FloatArray, outR: FloatArray, frames: Int) {
        val track = loadedTrack
        if (track == null || track.totalFrames < 4) {
            for (i in 0 until frames) {
                outL[i] = 0f
                outR[i] = 0f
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
            val baseRate = playbackRate.coerceIn(0.55f, 1.75f)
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
                    // Authentic DJ spinback curve: rockets backward to -3.6x then coasts down to stop!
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
                        vinylBrakeSpeed = max(0f, vinylBrakeSpeed - (1.0f / (sampleRate * 0.85f)))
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

        // 1. Real-time 3-Stem Separator (Vocal / Melody / Beat)
        stemSeparator.processBlock(outL, outR, frames, stemVocal, stemMelody, stemBeat)

        // 2. 3-Band Isolator EQ & Color FX Filter
        toneProcessor.updateParameters(eqLow, eqMid, eqHigh, killLow, killMid, killHigh, filterValue)
        toneProcessor.processBlock(outL, outR, frames)

        // 3. Pro Beat FX Rack (Echo Slam, Reverb, Flanger, Gate, Riser, Rolls)
        fxRack.processBlock(outL, outR, frames, activeFx, fxWet, getEffectiveBpm())

        // 4. Channel fader volume + VU telemetry
        val vol = channelVolume.coerceIn(0f, 1.2f)
        for (i in 0 until frames) {
            val l = outL[i] * vol
            val r = outR[i] * vol
            outL[i] = l
            outR[i] = r
            val al = abs(l)
            val ar = abs(r)
            if (al > peakL) peakL = al
            if (ar > peakR) peakR = ar
        }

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
            effectiveBpm = getEffectiveBpm(),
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
 * Triple-Deck real-time stereo PCM club mixer (Deck A + Deck B on Crossfader,
 * plus Deck C as independent Rhythm Bridge / Loop / 3-Deck Mashup Channel!).
 */
class DjAudioEngine(private val sampleRate: Int = 44100) {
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

    fun deck(id: DeckId): DjDeckChannel = when (id) {
        DeckId.A -> deckA
        DeckId.B -> deckB
        DeckId.C -> deckC
    }

    fun oppositeMainDeck(id: DeckId): DjDeckChannel = if (id == DeckId.A) deckB else deckA

    /**
     * Synchronizes target deck's BPM and exact beat phase to reference deck.
     * Supports wide musical range (including double/half-time matching).
     */
    fun syncDeckTo(targetId: DeckId, masterId: DeckId, snapPhase: Boolean = true): Boolean {
        val target = deck(targetId)
        val master = deck(masterId)
        val targetTrack = target.loadedTrack?.info ?: return false
        val masterTrack = master.loadedTrack?.info ?: return false

        val masterBpm = master.getEffectiveBpm().coerceIn(65f, 190f)
        var targetBaseBpm = targetTrack.bpm.coerceIn(65f, 190f)

        if (masterBpm / targetBaseBpm > 1.65f) targetBaseBpm *= 2f
        else if (targetBaseBpm / masterBpm > 1.65f) targetBaseBpm *= 0.5f

        val desiredRate = masterBpm / targetBaseBpm
        val withinRange = desiredRate in 0.84f..1.18f
        if (!withinRange) {
            target.playbackRate = 1.0f
            target.syncEnabled = false
            return false
        }

        target.playbackRate = desiredRate
        target.syncEnabled = true

        if (snapPhase && master.isPlaying) {
            val (masterPhase, _) = master.getBeatPhaseAndBar()
            val (targetPhase, _) = target.getBeatPhaseAndBar()
            var deltaBeats = (masterPhase - targetPhase).toDouble()
            if (deltaBeats > 0.5) deltaBeats -= 1.0
            if (deltaBeats < -0.5) deltaBeats += 1.0

            val framesPerBeat = (60.0 / targetTrack.bpm) * sampleRate
            val newPos = (target.positionFrames + deltaBeats * framesPerBeat)
                .coerceIn(0.0, (target.loadedTrack!!.totalFrames - 2).toDouble())
            target.positionFrames = newPos
        }
        return true
    }

    /**
     * Sets target BPM across all playing decks that have Sync enabled (for smooth Tempo Glides).
     */
    fun setSyncedTempoBpm(targetBpm: Float, primaryId: DeckId) {
        val clamped = targetBpm.coerceIn(72f, 175f)
        listOf(deckA, deckB, deckC).forEach { d ->
            val t = d.loadedTrack?.info ?: return@forEach
            if (d.deckId == primaryId || d.syncEnabled) {
                var base = t.bpm.coerceIn(65f, 190f)
                if (clamped / base > 1.65f) base *= 2f
                else if (base / clamped > 1.65f) base *= 0.5f
                d.playbackRate = (clamped / base).coerceIn(0.75f, 1.30f)
            }
        }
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

        val aL = FloatArray(blockFrames)
        val aR = FloatArray(blockFrames)
        val bL = FloatArray(blockFrames)
        val bR = FloatArray(blockFrames)
        val cL = FloatArray(blockFrames)
        val cR = FloatArray(blockFrames)
        val outShort = ShortArray(blockFrames * 2)

        try {
            audioTrack.play()
            while (running) {
                deckA.renderBlock(aL, aR, blockFrames)
                deckB.renderBlock(bL, bR, blockFrames)
                val renderC = deckC.isPlaying || deckCMixLevel > 0.01f
                if (renderC) {
                    deckC.renderBlock(cL, cR, blockFrames)
                } else {
                    deckC.vuLeft *= 0.8f
                    deckC.vuRight *= 0.8f
                }

                val xf = crossfader.coerceIn(-1f, 1f)
                val t = (xf + 1f) * 0.5f
                val gainA = cos(t * PI * 0.5).toFloat().coerceIn(0f, 1f)
                val gainB = sin(t * PI * 0.5).toFloat().coerceIn(0f, 1f)
                val gainC = if (renderC) deckCMixLevel.coerceIn(0f, 1.0f) else 0f
                val master = masterVolume.coerceIn(0f, 1.25f)

                var peakL = 0f
                var peakR = 0f

                for (i in 0 until blockFrames) {
                    val sumL = aL[i] * gainA + bL[i] * gainB + (if (renderC) cL[i] * gainC else 0f)
                    val sumR = aR[i] * gainA + bR[i] * gainB + (if (renderC) cR[i] * gainC else 0f)

                    val mixL = MasterLimiter.process(sumL * master)
                    val mixR = MasterLimiter.process(sumR * master)

                    val al = abs(mixL)
                    val ar = abs(mixR)
                    if (al > peakL) peakL = al
                    if (ar > peakR) peakR = ar

                    outShort[i * 2] = (mixL * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    outShort[i * 2 + 1] = (mixR * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                }

                masterVuLeft = if (peakL > masterVuLeft) peakL else masterVuLeft * 0.85f + peakL * 0.15f
                masterVuRight = if (peakR > masterVuRight) peakR else masterVuRight * 0.85f + peakR * 0.15f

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
