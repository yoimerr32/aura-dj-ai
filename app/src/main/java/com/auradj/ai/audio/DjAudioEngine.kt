package com.auradj.ai.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DeckUiState
import com.auradj.ai.model.PcmAudioTrack
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Single real-time audio deck with fractional resampling, beat-grid tracking,
 * auto-looping, vinyl brake, jog nudge/scratch, 3-band EQ, Color FX filter, and Beat FX.
 */
class DjDeckChannel(val deckId: DeckId, private val sampleRate: Int = 44100) {
    @Volatile var loadedTrack: PcmAudioTrack? = null
        private set

    @Volatile var isPlaying: Boolean = false
    @Volatile var positionFrames: Double = 0.0
    @Volatile var playbackRate: Float = 1.0f

    // Jog wheel & Vinyl Brake dynamics
    @Volatile var jogNudgeRate: Float = 0f
    @Volatile var isVinylBraking: Boolean = false
    @Volatile private var vinylBrakeSpeed: Float = 1.0f

    // Mixer parameters
    @Volatile var eqLow: Float = 0.5f
    @Volatile var eqMid: Float = 0.5f
    @Volatile var eqHigh: Float = 0.5f
    @Volatile var killLow: Boolean = false
    @Volatile var killMid: Boolean = false
    @Volatile var killHigh: Boolean = false
    @Volatile var filterValue: Float = 0.0f
    @Volatile var channelVolume: Float = 1.0f
    @Volatile var syncEnabled: Boolean = false

    // Beat FX
    @Volatile var activeFx: BeatFxType = BeatFxType.NONE
    @Volatile var fxWet: Float = 0.55f

    // Loop state
    @Volatile var loopActive: Boolean = false
    @Volatile var loopBeats: Int = 4
    @Volatile var loopStartFrame: Double = 0.0
    @Volatile var loopEndFrame: Double = 0.0

    // Telemetry updated on audio thread
    @Volatile var vuLeft: Float = 0f
    @Volatile var vuRight: Float = 0f
    @Volatile var platterAngleDeg: Float = 0f

    // Callback when track reaches end
    @Volatile var onTrackEnded: ((DeckId) -> Unit)? = null

    private val toneProcessor = DeckToneProcessor(sampleRate.toFloat())
    private val fxRack = DeckBeatFxRack(sampleRate)

    fun loadTrack(track: PcmAudioTrack, autoSeekMs: Long = 0L) {
        isPlaying = false
        loopActive = false
        isVinylBraking = false
        vinylBrakeSpeed = 1.0f
        activeFx = BeatFxType.NONE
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

    fun getPositionMs(): Long {
        return ((positionFrames / sampleRate) * 1000.0).toLong()
    }

    fun getEffectiveBpm(): Float {
        val baseBpm = loadedTrack?.info?.bpm ?: 124f
        return baseBpm * playbackRate.coerceIn(0.5f, 2.0f)
    }

    fun getBeatPhaseAndBar(): Pair<Float, Int> {
        val track = loadedTrack?.info ?: return 0f to 0
        val bpm = track.bpm.coerceIn(60f, 200f)
        val msPerBeat = 60000.0 / bpm
        val posMs = getPositionMs().toDouble()
        val relMs = posMs - track.firstBeatMs
        val totalBeats = relMs / msPerBeat
        val beatIdx = kotlin.math.floor(totalBeats).toInt()
        val phase = (totalBeats - kotlin.math.floor(totalBeats)).toFloat().coerceIn(0f, 1f)
        val barBeat = ((beatIdx % 4) + 4) % 4
        return phase to barBeat
    }

    fun toggleLoop(beats: Int) {
        val track = loadedTrack?.info ?: return
        if (loopActive && loopBeats == beats) {
            loopActive = false
            return
        }
        loopBeats = beats
        val framesPerBeat = (60.0 / track.bpm.coerceIn(60f, 200f)) * sampleRate
        val start = positionFrames
        val end = (start + framesPerBeat * beats).coerceAtMost((loadedTrack!!.totalFrames - 2).toDouble())
        if (end > start + 2048) {
            loopStartFrame = start
            loopEndFrame = end
            loopActive = true
        }
    }

    fun triggerVinylBrake(enable: Boolean) {
        isVinylBraking = enable
        if (enable) {
            activeFx = BeatFxType.VINYL_BRAKE
            vinylBrakeSpeed = 1.0f
        } else {
            if (activeFx == BeatFxType.VINYL_BRAKE) activeFx = BeatFxType.NONE
            vinylBrakeSpeed = 1.0f
        }
    }

    fun resetMixerNeutral() {
        eqLow = 0.5f
        eqMid = 0.5f
        eqHigh = 0.5f
        killLow = false
        killMid = false
        killHigh = false
        filterValue = 0.0f
        channelVolume = 1.0f
        activeFx = BeatFxType.NONE
        isVinylBraking = false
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

            for (i in 0 until frames) {
                if (isVinylBraking) {
                    vinylBrakeSpeed = max(0f, vinylBrakeSpeed - (1.0f / (sampleRate * 0.9f)))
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

                val step = ((baseRate + nudge) * vinylBrakeSpeed).toDouble().coerceAtLeast(0.0)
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

                outL[i] = l0 + (l1 - l0) * frac
                outR[i] = r0 + (r1 - r0) * frac

                currentPos += step
                if (loopActive && currentPos >= loopEndFrame && loopEndFrame > loopStartFrame) {
                    currentPos = loopStartFrame + (currentPos - loopEndFrame)
                }
            }
            positionFrames = currentPos
            // Vinyl platter rotation (~33.3 RPM = 200 deg/sec)
            val blockSec = frames.toFloat() / sampleRate.toFloat()
            platterAngleDeg = (platterAngleDeg + blockSec * 200f * (baseRate + nudge) * vinylBrakeSpeed) % 360f
        } else {
            for (i in 0 until frames) {
                outL[i] = 0f
                outR[i] = 0f
            }
        }

        // Apply 3-band EQ & Color FX resonant filter
        toneProcessor.updateParameters(eqLow, eqMid, eqHigh, killLow, killMid, killHigh, filterValue)
        toneProcessor.processBlock(outL, outR, frames)

        // Apply Beat-Synced FX Rack (runs even on pause so Echo/Reverb tails ring out!)
        fxRack.processBlock(outL, outR, frames, activeFx, fxWet, getEffectiveBpm())

        // Apply channel fader volume & compute VU meter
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

        // Smooth VU meter ballistics (fast attack, smooth release)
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
            eqLow = eqLow,
            eqMid = eqMid,
            eqHigh = eqHigh,
            killLow = killLow,
            killMid = killMid,
            killHigh = killHigh,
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
            isVinylBraking = isVinylBraking
        )
    }
}

/**
 * Dual-Deck real-time stereo PCM mixer powered by Android AudioTrack.
 */
class DjAudioEngine(private val sampleRate: Int = 44100) {
    val deckA = DjDeckChannel(DeckId.A, sampleRate)
    val deckB = DjDeckChannel(DeckId.B, sampleRate)

    @Volatile var crossfader: Float = -1.0f // -1.0 = A, 0.0 = center, +1.0 = B
    @Volatile var masterVolume: Float = 0.92f
    @Volatile var masterVuLeft: Float = 0f
    @Volatile var masterVuRight: Float = 0f

    @Volatile private var running = false
    private var audioThread: Thread? = null

    fun deck(id: DeckId): DjDeckChannel = if (id == DeckId.A) deckA else deckB
    fun otherDeck(id: DeckId): DjDeckChannel = if (id == DeckId.A) deckB else deckA

    /**
     * Synchronizes target deck's BPM and fractional beat phase to the reference deck.
     * Returns true if BPM sync was within musical range, false if BPM gap was too large (e.g. >18%).
     */
    fun syncDeckTo(targetId: DeckId, masterId: DeckId, snapPhase: Boolean = true): Boolean {
        val target = deck(targetId)
        val master = deck(masterId)
        val targetTrack = target.loadedTrack?.info ?: return false
        val masterTrack = master.loadedTrack?.info ?: return false

        val masterBpm = master.getEffectiveBpm().coerceIn(65f, 190f)
        var targetBaseBpm = targetTrack.bpm.coerceIn(65f, 190f)

        // Smart double/half time matching (e.g. 70 BPM <-> 140 BPM)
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
        val outShort = ShortArray(blockFrames * 2)

        try {
            audioTrack.play()
            while (running) {
                deckA.renderBlock(aL, aR, blockFrames)
                deckB.renderBlock(bL, bR, blockFrames)

                // Equal-power DJ club crossfader curve (both full at center 0.0)
                val xf = crossfader.coerceIn(-1f, 1f)
                val t = (xf + 1f) * 0.5f // 0..1
                // Club smooth curve: slight boost in center so transitions stay full-energy
                val gainA = cos(t * PI * 0.5).toFloat().coerceIn(0f, 1f)
                val gainB = sin(t * PI * 0.5).toFloat().coerceIn(0f, 1f)
                val master = masterVolume.coerceIn(0f, 1.25f)

                var peakL = 0f
                var peakR = 0f

                for (i in 0 until blockFrames) {
                    val mixL = MasterLimiter.process((aL[i] * gainA + bL[i] * gainB) * master)
                    val mixR = MasterLimiter.process((aR[i] * gainA + bR[i] * gainB) * master)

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
            // AudioTrack released or interrupted cleanly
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
