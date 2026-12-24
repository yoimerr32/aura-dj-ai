package com.auradj.ai

import com.auradj.ai.audio.DeckBeatFxRack
import com.auradj.ai.audio.DeckToneProcessor
import com.auradj.ai.audio.DemoTrackGenerator
import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.MasterLimiter
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DjEngineUnitTest {

    @Test
    fun demoTracksSynthesizeAndAnalyzeCleanly() = runBlocking {
        val track = DemoTrackGenerator.getOrGenerate("demo_neon_pulse")
        assertEquals(124.0f, track.info.bpm, 0.1f)
        assertTrue("Track should have > 20s duration", track.durationMs > 20_000L)
        assertTrue("Waveform columns should be populated", track.info.waveform.size >= 200)
        assertEquals(4, track.info.hotCues.size)

        // Verify real BPM estimator agrees closely on synthesized PCM
        val blindAnalysis = TrackAnalyzer.analyze(track.pcmStereo, 44100)
        assertTrue(
            "Estimated BPM (${blindAnalysis.bpm}) should be close to 124 BPM",
            abs(blindAnalysis.bpm - 124f) < 6f
        )
    }

    @Test
    fun camelotCompatibilityPrefersHarmonicMatches() = runBlocking {
        val t1 = DemoTrackGenerator.getOrGenerate("demo_neon_pulse").info      // 124 BPM, 8A
        val t2 = DemoTrackGenerator.getOrGenerate("demo_medallo_sunset").info  // 122 BPM, 8A
        val t5 = DemoTrackGenerator.getOrGenerate("demo_perreo_nocturno").info // 98 BPM, 8A

        val (scoreClose, _) = TrackAnalyzer.computeMixCompatibility(t1, t2)
        val (scoreFar, _) = TrackAnalyzer.computeMixCompatibility(t1, t5)
        assertTrue("Close BPM & same Camelot ($scoreClose) should outscore large BPM gap ($scoreFar)", scoreClose > scoreFar)
        assertTrue("Close match should be >= 90%", scoreClose >= 90)
    }

    @Test
    fun dspToneAndFxRackRemainFiniteAndBounded() {
        val tone = DeckToneProcessor(44100f)
        val fx = DeckBeatFxRack(44100)
        val frames = 512
        val left = FloatArray(frames) { if (it % 4 == 0) 0.8f else -0.6f }
        val right = FloatArray(frames) { if (it % 4 == 0) -0.7f else 0.5f }

        tone.updateParameters(
            eqLow = 0.2f, eqMid = 0.6f, eqHigh = 0.8f,
            killLow = false, killMid = false, killHigh = false,
            filterValue = 0.45f
        )
        tone.processBlock(left, right, frames)

        for (fxType in BeatFxType.entries) {
            fx.processBlock(left, right, frames, fxType, 0.7f, 126f)
            for (i in 0 until frames) {
                val limL = MasterLimiter.process(left[i])
                val limR = MasterLimiter.process(right[i])
                assertFalse("NaN detected in L for $fxType", limL.isNaN())
                assertFalse("NaN detected in R for $fxType", limR.isNaN())
                assertTrue("Limiter must bound output", abs(limL) <= 1.0f && abs(limR) <= 1.0f)
            }
        }
    }

    @Test
    fun deckSyncMatchesBpmAndRejectsExtremeGaps() = runBlocking {
        val engine = DjAudioEngine(44100)
        val house = DemoTrackGenerator.getOrGenerate("demo_neon_pulse")     // 124 BPM
        val guaracha = DemoTrackGenerator.getOrGenerate("demo_aleteo_3000") // 128 BPM
        val reggaeton = DemoTrackGenerator.getOrGenerate("demo_perreo_nocturno") // 98 BPM

        engine.deckA.loadTrack(house)
        engine.deckB.loadTrack(guaracha)
        engine.deckA.isPlaying = true

        val ok = engine.syncDeckTo(DeckId.B, DeckId.A, snapPhase = true)
        assertTrue("128 -> 124 BPM should beatmatch cleanly", ok)
        assertEquals(124.0f, engine.deckB.getEffectiveBpm(), 0.2f)

        engine.deckB.loadTrack(reggaeton)
        val tooFar = engine.syncDeckTo(DeckId.B, DeckId.A, snapPhase = true)
        assertFalse("98 -> 124 BPM should decline hard pitch stretch so AI uses Echo Out", tooFar)
    }
}
