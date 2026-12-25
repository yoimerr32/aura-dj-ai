package com.auradj.ai

import com.auradj.ai.audio.DeckBeatFxRack
import com.auradj.ai.audio.DeckToneProcessor
import com.auradj.ai.audio.DemoTrackGenerator
import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.MasterLimiter
import com.auradj.ai.audio.RealTimeStemSeparator
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.SectionType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class DjEngineUnitTest {

    @Test
    fun demoTracksHaveRichAnatomySectionsAndBpm() = runBlocking {
        val track = DemoTrackGenerator.getOrGenerate("demo_neon_pulse")
        assertEquals(124.0f, track.info.bpm, 0.1f)
        assertTrue("Track should have > 45s duration", track.durationMs > 45_000L)
        assertTrue("Sections should include BREAKDOWN (calmita)", track.info.sections.any { it.type == SectionType.BREAKDOWN })
        assertTrue("Sections should include DROP", track.info.sections.any { it.type == SectionType.DROP })
        assertTrue("Breakdown should come after first drop", track.info.breakdownMs > track.info.dropMs)

        // Blind DSP analyzer detects BPM and generates sections on raw PCM
        val blindAnalysis = TrackAnalyzer.analyze(track.pcmStereo, 44100)
        assertTrue("Estimated BPM (${blindAnalysis.bpm}) close to 124", abs(blindAnalysis.bpm - 124f) < 6f)
        assertTrue("Blind analysis should segment track into multiple sections", blindAnalysis.sections.size >= 4)
    }

    @Test
    fun realTimeStemSeparatorAttenuatesCenterVocalWhileKeepingBass() {
        val sep = RealTimeStemSeparator(44100f)
        val frames = 2048
        val left = FloatArray(frames)
        val right = FloatArray(frames)

        // Synthesize a test signal: 70Hz mono kick/bass + 1200Hz center vocal + 1200Hz wide stereo synth (L = +s, R = -s)
        for (i in 0 until frames) {
            val t = i / 44100.0
            val bass = (0.45 * sin(2.0 * PI * 70.0 * t)).toFloat()
            val vocalCenter = (0.45 * sin(2.0 * PI * 1200.0 * t)).toFloat()
            left[i] = bass + vocalCenter
            right[i] = bass + vocalCenter
        }

        // Mute VOCAL stem while keeping BEAT=1.0 and MELODY=1.0
        val outL = left.copyOf()
        val outR = right.copyOf()
        // Process twice to settle smoother
        sep.processBlock(outL, outR, frames, targetVocal = 0.0f, targetMelody = 1.0f, targetBeat = 1.0f)
        sep.processBlock(outL, outR, frames, targetVocal = 0.0f, targetMelody = 1.0f, targetBeat = 1.0f)

        val rmsOrig = sqrt(left.map { it * it }.average().toFloat())
        val rmsNoVocal = sqrt(outL.map { it * it }.average().toFloat())
        assertTrue("Muting VOCAL should significantly attenuate center 1200Hz vocal ($rmsNoVocal < $rmsOrig)", rmsNoVocal < rmsOrig * 0.85f)
        assertTrue("Low 70Hz bass must remain punchy when VOCAL is muted ($rmsNoVocal > 0.15)", rmsNoVocal > 0.15f)
    }

    @Test
    fun allProDspFxIncludingEchoSlamGateAndRiserRemainStable() {
        val tone = DeckToneProcessor(44100f)
        val fx = DeckBeatFxRack(44100)
        val frames = 512
        val left = FloatArray(frames) { if (it % 4 == 0) 0.8f else -0.6f }
        val right = FloatArray(frames) { if (it % 4 == 0) -0.7f else 0.5f }

        tone.updateParameters(0.2f, 0.6f, 0.8f, false, false, false, 0.45f)
        tone.processBlock(left, right, frames)

        for (fxType in BeatFxType.entries) {
            fx.processBlock(left, right, frames, fxType, 0.75f, 126f)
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
    fun tripleDeckEngineSyncsAllThreeDecksAndExecutesReverseBackspin() = runBlocking {
        val engine = DjAudioEngine(44100)
        val tA = DemoTrackGenerator.getOrGenerate("demo_neon_pulse")     // 124 BPM
        val tB = DemoTrackGenerator.getOrGenerate("demo_medallo_sunset") // 122 BPM
        val tC = DemoTrackGenerator.getOrGenerate("demo_aleteo_3000")    // 128 BPM

        engine.deckA.loadTrack(tA, autoSeekMs = 15_000L)
        engine.deckB.loadTrack(tB, autoSeekMs = 0L)
        engine.deckC.loadTrack(tC, autoSeekMs = tC.info.grooveLoopMs)

        engine.deckA.isPlaying = true
        assertTrue(engine.syncDeckTo(DeckId.B, DeckId.A, snapPhase = true))
        assertTrue(engine.syncDeckTo(DeckId.C, DeckId.A, snapPhase = true))
        assertEquals(124.0f, engine.deckB.getEffectiveBpm(), 0.2f)
        assertEquals(124.0f, engine.deckC.getEffectiveBpm(), 0.2f)

        // Verify Vinyl Backspin actually reverses deck position!
        val posBefore = engine.deckA.positionFrames
        engine.deckA.triggerBackspin(durationMs = 500)
        val tmpL = FloatArray(512)
        val tmpR = FloatArray(512)
        repeat(6) { engine.deckA.renderBlock(tmpL, tmpR, 512) }
        assertTrue("Backspin must rewind playback position backward", engine.deckA.positionFrames < posBefore)
    }
}
