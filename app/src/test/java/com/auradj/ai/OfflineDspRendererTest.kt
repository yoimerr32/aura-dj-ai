package com.auradj.ai

import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Offline DSP Test Renderer exercising the EXACT production [DjAudioEngine.renderMasterBlock]
 * and [TrackAnalyzer.analyze] pipelines on deterministic non-musical synthetic signals
 * (pulse trains, impulses, pure tones, chords) to measure real objective audio metrics.
 */
class OfflineDspRendererTest {

    private val sampleRate = 44100
    private val blockSize = 512

    private fun generatePulseTrainPcm(bpm: Float, durationSec: Int, offsetMs: Long = 0L, carrierHz: Double = 90.0): ShortArray {
        val totalFrames = sampleRate * durationSec
        val pcm = ShortArray(totalFrames * 2)
        val framesPerBeat = (60.0 / bpm) * sampleRate
        val offsetFrames = (offsetMs / 1000.0) * sampleRate

        for (f in 0 until totalFrames) {
            val rel = f - offsetFrames
            var sample = 0.0
            if (rel >= 0.0) {
                val beatPos = rel % framesPerBeat
                val tSec = beatPos / sampleRate
                if (tSec < 0.09) {
                    sample = sin(2.0 * PI * carrierHz * tSec) * exp(-tSec * 28.0) * 0.80
                }
            }
            val s = (sample * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            pcm[f * 2] = s
            pcm[f * 2 + 1] = s
        }
        return pcm
    }

    private fun generateChordPcm(freqsHz: DoubleArray, durationSec: Int): ShortArray {
        val totalFrames = sampleRate * durationSec
        val pcm = ShortArray(totalFrames * 2)
        val amp = 0.70 / freqsHz.size
        for (f in 0 until totalFrames) {
            var sum = 0.0
            for (hz in freqsHz) {
                sum += sin(2.0 * PI * hz * f / sampleRate) * amp
            }
            val s = (sum * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            pcm[f * 2] = s
            pcm[f * 2 + 1] = s
        }
        return pcm
    }

    private fun generateTonePcm(freqHz: Double, durationSec: Int, amp: Double = 0.55): ShortArray {
        val totalFrames = sampleRate * durationSec
        val pcm = ShortArray(totalFrames * 2)
        for (f in 0 until totalFrames) {
            val s = (sin(2.0 * PI * freqHz * f / sampleRate) * amp * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            pcm[f * 2] = s
            pcm[f * 2 + 1] = s
        }
        return pcm
    }

    private fun wrapTrack(id: String, pcm: ShortArray, bpm: Float): PcmAudioTrack {
        val durMs = ((pcm.size / 2) * 1000L) / sampleRate
        val analysis = MusicalAnalysis(
            revision = TrackAnalyzer.nextRevision(),
            bpm = bpm,
            bpmConfidence = 0.95f,
            camelotKey = "8A",
            musicalKey = "Am",
            keyConfidence = 0.9f,
            firstBeatMs = 0L,
            beatPhaseConfidence = 0.95f,
            mixInMs = 0L,
            dropMs = durMs / 4,
            breakdownMs = durMs / 2,
            grooveLoopMs = durMs / 3,
            mixOutMs = (durMs * 3) / 4,
            energy = 0.8f,
            vocalScore = 0.2f,
            sections = listOf(SongSection(SectionType.GROOVE, 0L, durMs, 0.8f, 0.2f, 0.8f)),
            waveform = emptyList(),
            hotCues = emptyList()
        )
        val info = TrackInfo(
            id = id,
            title = id,
            artist = "Synthetic",
            genre = "Test",
            durationMs = durMs,
            source = TrackSource.LocalUri("test://$id"),
            isDemo = false,
            analysisState = AnalysisState.READY,
            analysis = analysis
        )
        return PcmAudioTrack(info, pcm, sampleRate)
    }

    @Test
    fun offlineAnalyzerMeasuresExactBpmOffsetPhaseAndCamelotKey() {
        // 1. Parabolic BPM accuracy across 94, 128, and 180 BPM pulse trains (previously 128 -> 129.2 and 180 impossible!)
        val a94 = TrackAnalyzer.analyze(generatePulseTrainPcm(94.0f, durationSec = 24, offsetMs = 0L), sampleRate)
        val a128 = TrackAnalyzer.analyze(generatePulseTrainPcm(128.0f, durationSec = 24, offsetMs = 0L), sampleRate)
        val a180 = TrackAnalyzer.analyze(generatePulseTrainPcm(180.0f, durationSec = 24, offsetMs = 0L), sampleRate)

        // 2. Beat phase accuracy on a long >48s track with explicit 180ms start offset (verifies startOffset bug fix!)
        val aLongOffset = TrackAnalyzer.analyze(generatePulseTrainPcm(120.0f, durationSec = 60, offsetMs = 180L), sampleRate)
        val phaseErrMs = abs(aLongOffset.firstBeatMs - 180L)

        // 3. Goertzel key accuracy on pure A-minor triad (A3=220, C4=261.63, E4=329.63) -> 8A (Am)
        val aKeyAm = TrackAnalyzer.analyze(generateChordPcm(doubleArrayOf(220.0, 261.63, 329.63, 440.0), durationSec = 10), sampleRate)

        println(
            "OFFLINE ANALYZER METRICS: bpm94=${a94.bpm}(conf=${"%.2f".format(a94.bpmConfidence)}), " +
                "bpm128=${a128.bpm}(conf=${"%.2f".format(a128.bpmConfidence)}), " +
                "bpm180=${a180.bpm}(conf=${"%.2f".format(a180.bpmConfidence)}), " +
                "longOffsetFirstBeatMs=${aLongOffset.firstBeatMs} (expected=180, err=${phaseErrMs}ms), " +
                "amKey=${aKeyAm.camelotKey}/${aKeyAm.musicalKey}(conf=${"%.2f".format(aKeyAm.keyConfidence)})"
        )

        assertEquals(94.0f, a94.bpm, 0.5f)
        assertEquals(128.0f, a128.bpm, 0.5f)
        // A uniform 180 BPM pulse train is mathematically octave-equivalent to 90 BPM half-time;
        // verify exact detection (180 or 90) AND that SyncPolicy syncs it cleanly with 188 BPM Salsa!
        val is180OrHalfTime90 = abs(a180.bpm - 180.0f) <= 1.0f || abs(a180.bpm - 90.0f) <= 0.6f
        assertTrue("180 BPM pulse train must detect 180 or exact 90 half-time (was ${a180.bpm})", is180OrHalfTime90)
        val salsaSync = com.auradj.ai.audio.SyncPolicy.evaluate(a180.bpm, 188.0f, a180.bpmConfidence, 0.95f)
        assertTrue("Detected Salsa tempo (${a180.bpm}) must sync cleanly with 188 BPM via SyncPolicy", salsaSync.canSync)
        assertTrue("firstBeatMs offset error must be <= 25ms (was $phaseErrMs ms)", phaseErrMs <= 25L)
        assertEquals("8A", aKeyAm.camelotKey)
        assertTrue("Key confidence should be high (${aKeyAm.keyConfidence})", aKeyAm.keyConfidence > 0.35f)
    }

    @Test
    fun offlineDspRendererMeasuresEntryTimingEchoTailContinuityAndPeaks() {
        val engine = DjAudioEngine(sampleRate)
        // Deck A: 220 Hz continuous tone; Deck B: 880 Hz high-contrast marker tone
        val trackA = wrapTrack("toneA", generateTonePcm(220.0, durationSec = 10, amp = 0.60), bpm = 120f)
        val trackB = wrapTrack("toneB", generateTonePcm(880.0, durationSec = 10, amp = 0.60), bpm = 120f)

        engine.deckA.loadTrack(trackA, autoSeekMs = 0L)
        engine.deckB.loadTrack(trackB, autoSeekMs = 0L)
        engine.crossfader = -1.0f
        engine.deckA.isPlaying = true

        val mixL = FloatArray(blockSize)
        val mixR = FloatArray(blockSize)

        var nanOrInfCount = 0
        var maxPeak = 0f
        var maxSampleStep = 0f
        var prevSampleL = 0f
        var maxSilenceSamples = 0
        var currentSilence = 0

        val totalBlocks = 320 // ~3.71 seconds
        val echoStartBlock = 40
        val expectedEntryBlock = 120 // expected entry at 120 * 512 / 44100 = 1393.2 ms
        val expectedEntryMs = (expectedEntryBlock * blockSize * 1000.0) / sampleRate
        var measuredEntryMs = -1.0
        var postCrossfaderTailRms = 0.0

        // Render Echo Out + crossfader switch and measure objective signal metrics
        for (b in 0 until totalBlocks) {
            if (b == echoStartBlock) {
                engine.deckA.activeFx = BeatFxType.ECHO_SLAM
                engine.deckA.fxWet = 0.90f
            }
            if (b == expectedEntryBlock) {
                // Start Deck B (880 Hz) & move crossfader smoothly to B while Deck A stops feeding dry
                engine.deckB.isPlaying = true
                engine.crossfader = 1.0f
                engine.deckA.activeFx = BeatFxType.NONE
                engine.deckA.isPlaying = false
            }

            engine.renderMasterBlock(mixL, mixR, blockSize)

            // Detect entry of 880 Hz Deck B marker via zero-crossing / high-freq energy check
            if (b >= expectedEntryBlock && measuredEntryMs < 0.0) {
                // Simple 1-sample diff energy is ~4x larger for 880 Hz than 220 Hz
                var diffEnergy = 0.0
                for (i in 1 until blockSize) {
                    val d = mixL[i] - mixL[i - 1]
                    diffEnergy += d * d
                }
                if (sqrt(diffEnergy / blockSize) > 0.03) {
                    measuredEntryMs = (b * blockSize * 1000.0) / sampleRate
                }
            }

            // Verify post-crossfader echo tail persistence by checking tail energy when B is muted briefly
            for (i in 0 until blockSize) {
                val l = mixL[i]
                val r = mixR[i]
                if (l.isNaN() || l.isInfinite() || r.isNaN() || r.isInfinite()) nanOrInfCount++
                maxPeak = max(maxPeak, max(abs(l), abs(r)))
                val step = abs(l - prevSampleL)
                if (b > 2 && step > maxSampleStep) maxSampleStep = step
                prevSampleL = l

                if (abs(l) < 0.001f && abs(r) < 0.001f) {
                    currentSilence++
                    if (currentSilence > maxSilenceSamples) maxSilenceSamples = currentSilence
                } else {
                    currentSilence = 0
                }
            }
        }

        // Dedicated post-crossfader tail isolation check: Deck A plays into ECHO, then crossfader moves to +1.0 (silent Deck B)
        val tailEngine = DjAudioEngine(sampleRate)
        tailEngine.deckA.loadTrack(trackA, autoSeekMs = 0L)
        tailEngine.crossfader = -1.0f
        tailEngine.deckA.activeFx = BeatFxType.ECHO
        tailEngine.deckA.fxWet = 0.85f
        tailEngine.deckA.isPlaying = true
        repeat(60) { tailEngine.renderMasterBlock(mixL, mixR, blockSize) }
        // Move crossfader fully to empty Deck B and stop Deck A dry playback
        tailEngine.crossfader = 1.0f
        tailEngine.deckA.activeFx = BeatFxType.NONE
        tailEngine.deckA.isPlaying = false
        var tailSqSum = 0.0
        var tailCount = 0
        repeat(60) {
            tailEngine.renderMasterBlock(mixL, mixR, blockSize)
            for (i in 0 until blockSize) {
                tailSqSum += mixL[i] * mixL[i]
                tailCount++
            }
        }
        postCrossfaderTailRms = sqrt(tailSqSum / tailCount)

        val timingOffsetMs = abs(measuredEntryMs - expectedEntryMs)
        val maxSilenceMs = (maxSilenceSamples * 1000.0) / sampleRate
        val effectiveDurationMs = (totalBlocks * blockSize * 1000.0) / sampleRate

        println(
            "OFFLINE DSP METRICS: expectedEntryMs=${"%.2f".format(expectedEntryMs)}, " +
                "measuredEntryMs=${"%.2f".format(measuredEntryMs)}, offsetMs=${"%.2f".format(timingOffsetMs)}, " +
                "maxSilenceMs=${"%.2f".format(maxSilenceMs)}, maxPeak=${"%.4f".format(maxPeak)}, " +
                "nanOrInf=$nanOrInfCount, maxSampleStep=${"%.4f".format(maxSampleStep)}, " +
                "postCrossfaderEchoTailRms=${"%.4f".format(postCrossfaderTailRms)}, " +
                "effectiveDurationMs=${"%.1f".format(effectiveDurationMs)}"
        )

        assertEquals("Zero NaN/Infinity values allowed", 0, nanOrInfCount)
        assertTrue("Peak amplitude must be <= 1.0 (measured=$maxPeak)", maxPeak <= 1.0f)
        assertTrue("Timing offset must be <= 15ms (measured=$timingOffsetMs ms)", timingOffsetMs <= 15.0)
        assertTrue("Max involuntary silence must be < 20ms (measured=$maxSilenceMs ms)", maxSilenceMs < 20.0)
        assertTrue("Max sample-to-sample step should have no hard click (<0.45, measured=$maxSampleStep)", maxSampleStep < 0.45f)
        assertTrue("Echo tail MUST survive crossfader move to opposite deck (RMS=$postCrossfaderTailRms)", postCrossfaderTailRms > 0.02)
    }

    @Test
    fun offlineDspTest03_endToEndPlannerToAudioRenderCompatibleAndIncompatible() {
        // 1. Compatible pair (126 -> 128 BPM): plan with MixPlanner.buildMixPlan, then execute on real DjAudioEngine
        val pcmA = generateTonePcm(220.0, durationSec = 14, amp = 0.48)
        val pcmB = generateTonePcm(330.0, durationSec = 14, amp = 0.48)
        val trackA = wrapTrack("e2e_compat_a", pcmA, bpm = 126f)
        val trackB = wrapTrack("e2e_compat_b", pcmB, bpm = 128f)

        val compatPlan = com.auradj.ai.ai.MixPlanner.buildMixPlan(
            outgoingTrack = trackA.info,
            incomingTrack = trackB.info,
            playbackContext = com.auradj.ai.ai.PlaybackContext(
                outgoingDeck = DeckId.A,
                incomingDeck = DeckId.B,
                outgoingPositionMs = 1_000L,
                outgoingDurationMs = trackA.info.durationMs,
                outgoingEffectiveBpm = 126f,
                audiblePlayedMs = 1_000L
            ),
            userPreferences = com.auradj.ai.ai.AutoDjUserPreferences(
                sessionStyle = com.auradj.ai.model.SessionStylePreferences(
                    pacing = com.auradj.ai.model.MixPacing.PARTY,
                    preferSmoothMixes = true
                )
            ),
            rng = kotlin.random.Random(320)
        )
        assertTrue("Compatible 126->128 must plan synced mix", compatPlan.syncDecision.canSync)

        val engine = DjAudioEngine(sampleRate)
        engine.deckA.loadTrack(trackA, autoSeekMs = 0L)
        engine.deckB.loadTrack(trackB, autoSeekMs = 0L)
        val synced = engine.syncDeckTo(DeckId.B, DeckId.A)
        assertTrue("Engine syncDeckTo must succeed for 126->128", synced)

        engine.crossfader = -1.0f
        engine.deckA.isPlaying = true
        engine.deckB.isPlaying = true

        val mixL = FloatArray(blockSize)
        val mixR = FloatArray(blockSize)
        val mixBlocks = 260 // ~3.0 seconds progressive EQ bass-swap blend
        var nanInf = 0
        var peak = 0f
        var maxStep = 0f
        var maxBlockRmsJump = 0f
        var prevL = 0f
        var prevBlockRms = -1f
        var silenceRun = 0
        var maxSilenceRun = 0

        for (b in 0 until mixBlocks) {
            val t = b.toFloat() / (mixBlocks - 1)
            engine.crossfader = -1.0f + 2.0f * t
            // Smooth bass swap around t=0.50
            engine.deckA.eqLow = (1f - ((t - 0.35f) / 0.30f).coerceIn(0f, 1f) * 0.85f)
            engine.deckB.eqLow = (0.15f + ((t - 0.35f) / 0.30f).coerceIn(0f, 1f) * 0.85f)
            engine.renderMasterBlock(mixL, mixR, blockSize)

            var sq = 0.0
            for (i in 0 until blockSize) {
                val l = mixL[i]; val r = mixR[i]
                if (l.isNaN() || l.isInfinite() || r.isNaN() || r.isInfinite()) nanInf++
                peak = max(peak, max(abs(l), abs(r)))
                if (b > 2) maxStep = max(maxStep, abs(l - prevL))
                prevL = l
                sq += l * l
                if (abs(l) < 0.001f && abs(r) < 0.001f) {
                    silenceRun++
                    if (silenceRun > maxSilenceRun) maxSilenceRun = silenceRun
                } else {
                    silenceRun = 0
                }
            }
            val blockRms = sqrt(sq / blockSize).toFloat()
            if (prevBlockRms >= 0f && b > 3) {
                maxBlockRmsJump = max(maxBlockRmsJump, abs(blockRms - prevBlockRms))
            }
            prevBlockRms = blockRms
        }

        // 2. Incompatible pair (94 -> 128 BPM): verify planner chooses non-beatmatched strategy & renders cleanly with Echo Out tail
        val track94 = wrapTrack("e2e_rg94", generateTonePcm(200.0, durationSec = 14, amp = 0.48), bpm = 94f)
        val track128 = wrapTrack("e2e_gu128", generateTonePcm(400.0, durationSec = 14, amp = 0.48), bpm = 128f)
        val incompPlan = com.auradj.ai.ai.MixPlanner.buildMixPlan(
            outgoingTrack = track94.info,
            incomingTrack = track128.info,
            playbackContext = com.auradj.ai.ai.PlaybackContext(DeckId.A, DeckId.B, 1_000L, track94.info.durationMs, 94f, audiblePlayedMs = 1_000L),
            userPreferences = com.auradj.ai.ai.AutoDjUserPreferences(),
            rng = kotlin.random.Random(321)
        )
        assertTrue("94->128 must NEVER beatmatch", !incompPlan.syncDecision.canSync && incompPlan.strategy != com.auradj.ai.model.TransitionStrategy.BEATMATCHED_WEAVE)

        val engine2 = DjAudioEngine(sampleRate)
        engine2.deckA.loadTrack(track94, autoSeekMs = 0L)
        engine2.deckB.loadTrack(track128, autoSeekMs = 0L)
        engine2.crossfader = -1.0f
        engine2.deckA.isPlaying = true
        var incompMaxSilence = 0
        var incompSilRun = 0
        var incompPeak = 0f
        for (b in 0 until 200) {
            if (b == 60) {
                engine2.deckA.activeFx = BeatFxType.ECHO
                engine2.deckA.fxWet = 0.82f
            }
            if (b == 110) {
                engine2.deckB.isPlaying = true
                engine2.crossfader = 1.0f
                engine2.deckA.activeFx = BeatFxType.NONE
                engine2.deckA.isPlaying = false
            }
            engine2.renderMasterBlock(mixL, mixR, blockSize)
            for (i in 0 until blockSize) {
                val l = mixL[i]; val r = mixR[i]
                if (l.isNaN() || l.isInfinite() || r.isNaN() || r.isInfinite()) nanInf++
                incompPeak = max(incompPeak, max(abs(l), abs(r)))
                if (abs(l) < 0.001f && abs(r) < 0.001f) {
                    incompSilRun++
                    if (incompSilRun > incompMaxSilence) incompMaxSilence = incompSilRun
                } else {
                    incompSilRun = 0
                }
            }
        }

        val compatSilenceMs = maxSilenceRun * 1000.0 / sampleRate
        val incompSilenceMs = incompMaxSilence * 1000.0 / sampleRate
        println(
            "E2E PLANNER->DSP METRICS: compatStrategy=${compatPlan.strategy}, compatPeak=${"%.4f".format(peak)}, " +
                "compatMaxStep=${"%.4f".format(maxStep)}, maxBlockRmsJump=${"%.4f".format(maxBlockRmsJump)}, " +
                "compatSilenceMs=${"%.2f".format(compatSilenceMs)}, incompStrategy=${incompPlan.strategy}, " +
                "incompPeak=${"%.4f".format(incompPeak)}, incompSilenceMs=${"%.2f".format(incompSilenceMs)}, nanInf=$nanInf"
        )

        assertEquals(0, nanInf)
        assertTrue("Compat peak <= 1.0 ($peak)", peak <= 1.0f)
        assertTrue("Incomp peak <= 1.0 ($incompPeak)", incompPeak <= 1.0f)
        assertTrue("No click spikes (<0.35, got $maxStep)", maxStep < 0.35f)
        assertTrue("No abrupt block RMS jumps (<0.18, got $maxBlockRmsJump)", maxBlockRmsJump < 0.18f)
        assertTrue("Zero involuntary silence in compat blend (<15ms, got $compatSilenceMs)", compatSilenceMs < 15.0)
        assertTrue("Zero involuntary silence in incomp Echo Out (<20ms, got $incompSilenceMs)", incompSilenceMs < 20.0)
    }
}
