package com.auradj.ai

import com.auradj.ai.ai.AdaptiveMixTimingEngine
import com.auradj.ai.ai.AutoDjUserPreferences
import com.auradj.ai.ai.MixPlanner
import com.auradj.ai.ai.PlaybackContext
import com.auradj.ai.ai.PlannerHistory
import com.auradj.ai.audio.MusicalHighlightAnalyzer
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.ANALYSIS_ALGO_VERSION
import com.auradj.ai.model.ActiveQuickAction
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.HighlightType
import com.auradj.ai.model.MixPacing
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.MusicalHighlight
import com.auradj.ai.model.QuickActionType
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SessionStylePreferences
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import com.auradj.ai.model.TransitionStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Modules 9B & 9C — Adaptive Mix Duration, Highlight Detection, Early Party Exits,
 * Edge Scenarios, and User Quick Actions Tests.
 */
class AdaptivePacingAndHighlightsTest {

    private fun buildRichTrack(
        id: String,
        durationSec: Int,
        bpm: Float = 96f,
        bpmConfidence: Float = 0.90f,
        key: String = "8A",
        vocalLevel: Float = 0.45f,
        highlights: List<MusicalHighlight> = emptyList(),
        sections: List<SongSection>? = null,
        repetitionGlobal: Float = 0.45f
    ): TrackInfo {
        val durMs = durationSec * 1000L
        val defaultSections = sections ?: listOf(
            SongSection(SectionType.INTRO, 0L, (durMs * 0.10).toLong(), 0.45f, vocalLevel * 0.3f, 0.50f),
            SongSection(SectionType.VERSE_VOCAL, (durMs * 0.10).toLong(), (durMs * 0.25).toLong(), 0.65f, vocalLevel, 0.65f),
            SongSection(SectionType.DROP, (durMs * 0.25).toLong(), (durMs * 0.48).toLong(), 0.88f, vocalLevel * 0.9f, 0.85f),
            SongSection(SectionType.BREAKDOWN, (durMs * 0.48).toLong(), (durMs * 0.58).toLong(), 0.50f, vocalLevel * 0.25f, 0.40f),
            SongSection(SectionType.GROOVE, (durMs * 0.58).toLong(), (durMs * 0.82).toLong(), 0.84f, vocalLevel * 0.85f, 0.80f),
            SongSection(SectionType.OUTRO, (durMs * 0.82).toLong(), durMs, 0.40f, 0.15f, 0.45f)
        )
        val defaultHighlights = if (highlights.isNotEmpty()) highlights else listOf(
            MusicalHighlight(
                startMs = (durMs * 0.22).toLong(),
                endMs = (durMs * 0.40).toLong(),
                highlightScore = 0.84f,
                repetitionScore = 0.65f,
                energyScore = 0.85f,
                vocalScore = vocalLevel,
                noveltyScore = 0.62f,
                confidence = 0.78f,
                type = HighlightType.POSSIBLE_CHORUS
            ),
            MusicalHighlight(
                startMs = (durMs * 0.60).toLong(),
                endMs = (durMs * 0.76).toLong(),
                highlightScore = 0.80f,
                repetitionScore = 0.72f,
                energyScore = 0.82f,
                vocalScore = vocalLevel,
                noveltyScore = 0.48f,
                confidence = 0.74f,
                type = HighlightType.POSSIBLE_CHORUS
            )
        )
        val analysis = MusicalAnalysis(
            revision = TrackAnalyzer.nextRevision(),
            analysisVersion = ANALYSIS_ALGO_VERSION,
            bpm = bpm,
            bpmConfidence = bpmConfidence,
            camelotKey = key,
            musicalKey = "Am",
            keyConfidence = 0.82f,
            firstBeatMs = 0L,
            beatPhaseConfidence = bpmConfidence,
            mixInMs = (durMs * 0.08).toLong(),
            dropMs = (durMs * 0.22).toLong(),
            breakdownMs = (durMs * 0.48).toLong(),
            grooveLoopMs = (durMs * 0.35).toLong(),
            mixOutMs = (durMs * 0.82).toLong(),
            energy = 0.76f,
            vocalScore = vocalLevel,
            sections = defaultSections,
            waveform = emptyList(),
            hotCues = emptyList(),
            highlights = defaultHighlights,
            noveltyCurve = List(24) { if (it % 6 == 0) 0.72f else 0.25f },
            repetitionScoreGlobal = repetitionGlobal
        )
        return TrackInfo(
            id = id,
            title = id,
            artist = "Test Artist",
            genre = "Reguetón",
            durationMs = durMs,
            source = TrackSource.LocalUri("content://test/$id"),
            isDemo = false,
            analysisState = AnalysisState.READY,
            analysis = analysis
        )
    }

    @Test
    fun testDuration01_allDurationsAndAllProfilesNeverCrashAndFollowOrdering() {
        val durationsSec = listOf(45, 90, 120, 180, 240, 300, 360)
        val incoming = buildRichTrack("in_ref", durationSec = 210, bpm = 98f)
        val averagesByProfile = LinkedHashMap<MixPacing, Double>()

        for (pacing in MixPacing.entries) {
            val style = SessionStylePreferences(
                pacing = pacing,
                customMinSec = 65,
                customMaxSec = 110
            )
            val playedSecs = mutableListOf<Double>()
            for (dSec in durationsSec) {
                val out = buildRichTrack("out_${pacing.name}_$dSec", durationSec = dSec, bpm = 96f)
                val plan = MixPlanner.buildMixPlan(
                    outgoingTrack = out,
                    incomingTrack = incoming,
                    playbackContext = PlaybackContext(
                        outgoingDeck = DeckId.A,
                        incomingDeck = DeckId.B,
                        outgoingPositionMs = 5_000L,
                        outgoingDurationMs = out.durationMs,
                        outgoingEffectiveBpm = 96f,
                        outgoingEntryPositionMs = 0L,
                        audiblePlayedMs = 5_000L
                    ),
                    userPreferences = AutoDjUserPreferences(sessionStyle = style),
                    rng = Random(42 + dSec)
                )
                assertTrue(
                    "triggerAtMs (${plan.triggerAtMs}) must be within track duration (${out.durationMs}) for $pacing/${dSec}s",
                    plan.triggerAtMs in 5_000L until out.durationMs
                )
                playedSecs += plan.triggerAtMs / 1000.0
            }
            averagesByProfile[pacing] = playedSecs.average()
        }

        // Evaluate 240s reference track ordering specifically
        val ref240 = buildRichTrack("ref240", durationSec = 240, bpm = 96f)
        fun plannedSecFor(pacing: MixPacing): Double {
            val plan = MixPlanner.buildMixPlan(
                outgoingTrack = ref240,
                incomingTrack = incoming,
                playbackContext = PlaybackContext(DeckId.A, DeckId.B, 5_000L, ref240.durationMs, 96f, audiblePlayedMs = 5_000L),
                userPreferences = AutoDjUserPreferences(sessionStyle = SessionStylePreferences(pacing = pacing)),
                rng = Random(100)
            )
            return plan.triggerAtMs / 1000.0
        }

        val turboSec = plannedSecFor(MixPacing.TURBO)
        val partySec = plannedSecFor(MixPacing.PARTY)
        val clubSec = plannedSecFor(MixPacing.CLUB)
        val adaptiveSec = plannedSecFor(MixPacing.ADAPTIVE)
        val relaxedSec = plannedSecFor(MixPacing.RELAXED)
        val fullSec = plannedSecFor(MixPacing.FULL_TRACK)

        println(
            "PACING 240s TRACK: TURBO=${"%.1f".format(turboSec)}s, PARTY=${"%.1f".format(partySec)}s, " +
                "ADAPTIVE=${"%.1f".format(adaptiveSec)}s, CLUB=${"%.1f".format(clubSec)}s, " +
                "RELAXED=${"%.1f".format(relaxedSec)}s, FULL=${"%.1f".format(fullSec)}s"
        )

        assertTrue("TURBO ($turboSec) must change sooner than CLUB ($clubSec)", turboSec < clubSec)
        assertTrue("PARTY ($partySec) must change sooner than RELAXED ($relaxedSec)", partySec < relaxedSec)
        assertTrue("ADAPTIVE ($adaptiveSec) must NOT systematically wait past 80% (192s)", adaptiveSec < 175.0)
        assertTrue("FULL_TRACK ($fullSec) must keep extended playback (>= 170s)", fullSec >= 170.0)
    }

    @Test
    fun testDuration02_lateEntryTracksRealAudiblePlaytimeNotFilePosition() {
        // Track enters directly at 1:20 (80,000 ms), user has only heard 10s so far!
        val out = buildRichTrack("late_entry", durationSec = 240, bpm = 124f)
        val incoming = buildRichTrack("late_in", durationSec = 220, bpm = 125f)

        val plan = MixPlanner.buildMixPlan(
            outgoingTrack = out,
            incomingTrack = incoming,
            playbackContext = PlaybackContext(
                outgoingDeck = DeckId.A,
                incomingDeck = DeckId.B,
                outgoingPositionMs = 90_000L,      // 1:30 in file
                outgoingDurationMs = out.durationMs,
                outgoingEffectiveBpm = 124f,
                outgoingEntryPositionMs = 80_000L, // entered at 1:20
                audiblePlayedMs = 10_000L          // only 10s heard!
            ),
            userPreferences = AutoDjUserPreferences(sessionStyle = SessionStylePreferences(pacing = MixPacing.PARTY)),
            rng = Random(77)
        )

        val projectedAudibleMs = 10_000L + (plan.triggerAtMs - 90_000L)
        assertTrue(
            "Late-entry track should still play at least ~45s of real audible audio (projected=${projectedAudibleMs / 1000}s)",
            projectedAudibleMs >= 45_000L
        )
    }

    @Test
    fun testMusical01_controlledHighlightScenarioPartyTakes85sExitInsteadOf220sOutro() {
        // Exact Module 9C controlled scenario:
        // 1. Highlight 1 between 45s and 70s
        // 2. Instrumental clean exit around 85s
        // 3. Second similar highlight much later (155s..180s)
        // 4. Perfect outro at 220s (track duration 250s)
        val sections = listOf(
            SongSection(SectionType.INTRO, 0L, 20_000L, 0.45f, 0.15f, 0.50f),
            SongSection(SectionType.VERSE_VOCAL, 20_000L, 45_000L, 0.65f, 0.72f, 0.65f),
            SongSection(SectionType.DROP, 45_000L, 70_000L, 0.90f, 0.80f, 0.85f),
            SongSection(SectionType.BREAKDOWN, 78_000L, 96_000L, 0.58f, 0.12f, 0.50f), // Clean instrumental exit at ~85s
            SongSection(SectionType.VERSE_VOCAL, 96_000L, 155_000L, 0.68f, 0.75f, 0.70f),
            SongSection(SectionType.DROP, 155_000L, 180_000L, 0.90f, 0.82f, 0.85f),
            SongSection(SectionType.GROOVE, 180_000L, 220_000L, 0.74f, 0.50f, 0.75f),
            SongSection(SectionType.OUTRO, 220_000L, 250_000L, 0.35f, 0.05f, 0.30f)     // "Perfect" outro at 220s
        )
        val highlights = listOf(
            MusicalHighlight(45_000L, 70_000L, 0.88f, 0.72f, 0.90f, 0.80f, 0.68f, 0.84f, HighlightType.POSSIBLE_CHORUS),
            MusicalHighlight(78_000L, 96_000L, 0.60f, 0.30f, 0.58f, 0.12f, 0.55f, 0.72f, HighlightType.BREAKDOWN),
            MusicalHighlight(155_000L, 180_000L, 0.87f, 0.84f, 0.89f, 0.82f, 0.52f, 0.82f, HighlightType.POSSIBLE_CHORUS)
        )
        val out = buildRichTrack(
            id = "fiesta_scenario",
            durationSec = 250,
            bpm = 96f,
            highlights = highlights,
            sections = sections
        )
        val incoming = buildRichTrack("fiesta_next", durationSec = 210, bpm = 97f, vocalLevel = 0.25f)

        val partyPlan = MixPlanner.buildMixPlan(
            outgoingTrack = out,
            incomingTrack = incoming,
            playbackContext = PlaybackContext(DeckId.A, DeckId.B, 10_000L, out.durationMs, 96f, audiblePlayedMs = 10_000L),
            userPreferences = AutoDjUserPreferences(sessionStyle = SessionStylePreferences(pacing = MixPacing.PARTY)),
            rng = Random(2026)
        )

        println("CONTROLLED SCENARIO (PARTY): triggerAt=${partyPlan.triggerAtMs / 1000.0}s, opp=${partyPlan.opportunityLabel}, reason=${partyPlan.selectionReason}")

        // Must exit AFTER the first highlight (70s) and take the ~75..105s window instead of waiting until 220s!
        assertTrue("Must not cut mid-first-chorus before 68s (got ${partyPlan.triggerAtMs}ms)", partyPlan.triggerAtMs >= 68_000L)
        assertTrue("PARTY must take early exit (~70-112s) instead of waiting for 220s outro (got ${partyPlan.triggerAtMs}ms)", partyPlan.triggerAtMs <= 112_000L)
    }

    @Test
    fun testMusical02_realPcmHighlightAnalyzerDetectsRepeatedChorusAndMarksFlatNoiseUnknown() {
        val sr = 44100
        // 1. Construct 48-second synthetic PCM:
        //    0..12s: low quiet verse (220 Hz)
        //    12..24s: bright chord chorus A (440 + 554 + 659 Hz + bass 90 Hz)
        //    24..36s: quiet verse (220 Hz)
        //    36..48s: IDENTICAL bright chord chorus A (exact acoustic repetition!)
        val durSec = 48
        val totalFrames = sr * durSec
        val pcm = ShortArray(totalFrames * 2)
        for (f in 0 until totalFrames) {
            val t = f.toDouble() / sr
            val isChorus = (t in 12.0..24.0) || (t in 36.0..48.0)
            val sample = if (isChorus) {
                val beatEnv = if ((t * 2.0) % 1.0 < 0.25) 0.45 else 0.15
                beatEnv * sin(2 * PI * 90.0 * t) +
                    0.22 * sin(2 * PI * 440.0 * t) +
                    0.18 * sin(2 * PI * 554.37 * t) +
                    0.16 * sin(2 * PI * 659.25 * t)
            } else {
                0.18 * sin(2 * PI * 220.0 * t)
            }
            val s = (sample * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            pcm[f * 2] = s
            pcm[f * 2 + 1] = s
        }

        val structuredOut = MusicalHighlightAnalyzer.analyze(pcm, sr, bpm = 120f, bpmConfidence = 0.85f, firstBeatMs = 0L)
        assertTrue("Structured PCM must produce highlights", structuredOut.highlights.isNotEmpty())
        assertTrue(
            "Repeated chorus sections must yield high repetition score (max=${structuredOut.highlights.maxOf { it.repetitionScore }})",
            structuredOut.highlights.maxOf { it.repetitionScore } >= 0.45f
        )

        // 2. Flat constant low-variance sine wave -> low confidence / UNKNOWN (no fake chorus claim!)
        val flatPcm = ShortArray(sr * 30 * 2)
        for (f in 0 until sr * 30) {
            val s = (sin(2 * PI * 300.0 * f / sr) * 0.25 * 32767.0).toInt().toShort()
            flatPcm[f * 2] = s
            flatPcm[f * 2 + 1] = s
        }
        val flatOut = MusicalHighlightAnalyzer.analyze(flatPcm, sr, bpm = 120f, bpmConfidence = 0.20f, firstBeatMs = 0L)
        assertTrue(
            "Flat structureless audio must conservatively report UNKNOWN or low-interest, never fake confirmed chorus",
            flatOut.highlights.none { it.type == HighlightType.POSSIBLE_CHORUS && it.confidence >= 0.65f }
        )
    }

    @Test
    fun testMusical03_edgeScenariosRepeatedChorusConstantVocalsLowConfidenceAndIncompatibleBpm() {
        // A. Incompatible BPM (94 -> 128): NEVER beatmatched weave even under PARTY or SMOOTH!
        val reggaeton = buildRichTrack("rg94", 210, bpm = 94f)
        val guaracha = buildRichTrack("gu128", 210, bpm = 128f)
        val incompPlan = MixPlanner.buildMixPlan(
            reggaeton, guaracha,
            PlaybackContext(DeckId.A, DeckId.B, 10_000L, reggaeton.durationMs, 94f, audiblePlayedMs = 10_000L),
            AutoDjUserPreferences(sessionStyle = SessionStylePreferences(pacing = MixPacing.PARTY, preferSmoothMixes = true)),
            rng = Random(5)
        )
        assertTrue(
            "Incompatible BPM must NEVER use BEATMATCHED_WEAVE (got ${incompPlan.strategy})",
            incompPlan.strategy != TransitionStrategy.BEATMATCHED_WEAVE &&
                incompPlan.strategy != TransitionStrategy.SHORT_PHRASE_BLEND
        )

        // B. Low rhythmic confidence (<0.35): must still plan safely without beatmatch reliance
        val lowConf = buildRichTrack("low_conf", 200, bpm = 112f, bpmConfidence = 0.22f)
        val lowConfIn = buildRichTrack("low_conf_in", 200, bpm = 113f, bpmConfidence = 0.25f)
        val lowPlan = MixPlanner.buildMixPlan(
            lowConf, lowConfIn,
            PlaybackContext(DeckId.A, DeckId.B, 10_000L, lowConf.durationMs, 112f, audiblePlayedMs = 10_000L),
            AutoDjUserPreferences(),
            rng = Random(9)
        )
        assertTrue(
            "Low rhythmic confidence must avoid long beatmatched blends (got ${lowPlan.strategy})",
            lowPlan.strategy != TransitionStrategy.BEATMATCHED_WEAVE
        )

        // C. Constant high vocals on both tracks: stem vocal duck or low-vocal window or short cut must mitigate clash
        val vocOut = buildRichTrack("voc_out", 210, bpm = 100f, vocalLevel = 0.90f)
        val vocIn = buildRichTrack("voc_in", 210, bpm = 101f, vocalLevel = 0.90f)
        val vocPlan = MixPlanner.buildMixPlan(
            vocOut, vocIn,
            PlaybackContext(DeckId.A, DeckId.B, 10_000L, vocOut.durationMs, 100f, audiblePlayedMs = 10_000L),
            AutoDjUserPreferences(sessionStyle = SessionStylePreferences(avoidVocalOverlap = true)),
            rng = Random(11)
        )
        val vocProd = vocOut.analysis!!.vocalDensityInRange(vocPlan.triggerAtMs, (vocPlan.triggerAtMs + vocPlan.plannedDurationMs).coerceAtMost(vocOut.durationMs)) *
            vocIn.analysis!!.vocalDensityInRange(vocPlan.incomingEntryMs, (vocPlan.incomingEntryMs + vocPlan.plannedDurationMs).coerceAtMost(vocIn.durationMs))
        assertTrue("High-vocal pair must produce a valid mitigation plan", vocPlan.useStemVocalDuck || vocProd < 0.75f || vocPlan.strategy != TransitionStrategy.BEATMATCHED_WEAVE)

        // D. Repeated chorus (REPETITIVE_SECTION at 110..135s) triggers exit before dragging to outro
        val repTrack = buildRichTrack(
            "rep_track", 240, bpm = 124f, repetitionGlobal = 0.78f,
            highlights = listOf(
                MusicalHighlight(40_000L, 65_000L, 0.85f, 0.70f, 0.85f, 0.6f, 0.6f, 0.80f, HighlightType.POSSIBLE_CHORUS),
                MusicalHighlight(105_000L, 128_000L, 0.72f, 0.88f, 0.82f, 0.6f, 0.25f, 0.76f, HighlightType.REPETITIVE_SECTION)
            )
        )
        val repPlan = MixPlanner.buildMixPlan(
            repTrack, buildRichTrack("rep_in", 210, bpm = 125f),
            PlaybackContext(DeckId.A, DeckId.B, 10_000L, repTrack.durationMs, 124f, audiblePlayedMs = 10_000L),
            AutoDjUserPreferences(sessionStyle = SessionStylePreferences(pacing = MixPacing.ADAPTIVE)),
            rng = Random(12)
        )
        assertTrue("Repetitive track should exit well before final 80% (got ${repPlan.triggerAtMs / 1000}s)", repPlan.triggerAtMs <= 145_000L)
    }

    @Test
    fun testQuickActions_allFiveActionsModifyPlanAndAfterChorusReportsLowConfidenceHonestly() {
        val out = buildRichTrack("qa_out", 240, bpm = 122f)
        val inc = buildRichTrack("qa_in", 220, bpm = 123f)
        val curPos = 60_000L

        // 1. MIX_SOON: schedules within 4..16s ahead
        val soonPlan = MixPlanner.buildMixPlan(
            out, inc,
            PlaybackContext(
                DeckId.A, DeckId.B, curPos, out.durationMs, 122f, audiblePlayedMs = curPos,
                activeQuickAction = ActiveQuickAction(QuickActionType.MIX_SOON, QuickActionType.MIX_SOON.label, out.id)
            ),
            AutoDjUserPreferences(),
            rng = Random(1)
        )
        assertTrue("MIX_SOON must schedule within 4..16s ahead (delta=${(soonPlan.triggerAtMs - curPos) / 1000.0}s)", (soonPlan.triggerAtMs - curPos) in 3_500L..16_500L)

        // 2. MIX_NOW: schedules nearly immediately (<= 2.5s)
        val nowPlan = MixPlanner.buildMixPlan(
            out, inc,
            PlaybackContext(
                DeckId.A, DeckId.B, curPos, out.durationMs, 122f, audiblePlayedMs = curPos,
                activeQuickAction = ActiveQuickAction(QuickActionType.MIX_NOW, QuickActionType.MIX_NOW.label, out.id)
            ),
            AutoDjUserPreferences(),
            rng = Random(2)
        )
        assertTrue("MIX_NOW must trigger immediately (delta=${nowPlan.triggerAtMs - curPos}ms)", (nowPlan.triggerAtMs - curPos) <= 2_500L)

        // 3. LET_FINISH: extends to near end without changing global profile
        val finishPlan = MixPlanner.buildMixPlan(
            out, inc,
            PlaybackContext(
                DeckId.A, DeckId.B, curPos, out.durationMs, 122f, audiblePlayedMs = curPos,
                activeQuickAction = ActiveQuickAction(QuickActionType.LET_FINISH, QuickActionType.LET_FINISH.label, out.id)
            ),
            AutoDjUserPreferences(sessionStyle = SessionStylePreferences(pacing = MixPacing.TURBO)),
            rng = Random(3)
        )
        assertTrue("LET_FINISH must hold song to final stretch (>=170s, got ${finishPlan.triggerAtMs / 1000}s)", finishPlan.triggerAtMs >= 170_000L)

        // 4. LET_PLAY_MORE: extends once by ~30s compared to base TURBO plan
        val baseTurbo = MixPlanner.buildMixPlan(
            out, inc,
            PlaybackContext(DeckId.A, DeckId.B, 25_000L, out.durationMs, 122f, audiblePlayedMs = 25_000L),
            AutoDjUserPreferences(sessionStyle = SessionStylePreferences(pacing = MixPacing.TURBO)),
            rng = Random(4)
        )
        val extended = MixPlanner.buildMixPlan(
            out, inc,
            PlaybackContext(
                DeckId.A, DeckId.B, 25_000L, out.durationMs, 122f, audiblePlayedMs = 25_000L,
                activeQuickAction = ActiveQuickAction(QuickActionType.LET_PLAY_MORE, QuickActionType.LET_PLAY_MORE.label, out.id, extraExtensionMs = 30_000L)
            ),
            AutoDjUserPreferences(sessionStyle = SessionStylePreferences(pacing = MixPacing.TURBO)),
            rng = Random(4)
        )
        assertTrue("LET_PLAY_MORE (${extended.triggerAtMs}) must extend past base (${baseTurbo.triggerAtMs})", extended.triggerAtMs > baseTurbo.triggerAtMs + 10_000L)

        // 5. AFTER_CHORUS on track WITHOUT confident highlight must honestly report fallback notice!
        val noHighlightTrack = buildRichTrack(
            "no_hl", 240, bpm = 122f,
            highlights = listOf(MusicalHighlight(0L, 240_000L, 0.3f, 0.1f, 0.5f, 0.4f, 0.1f, 0.18f, HighlightType.UNKNOWN))
        )
        val afterChorusDecision = AdaptiveMixTimingEngine.selectOptimalMix(
            outA = noHighlightTrack.analysis!!,
            inA = inc.analysis!!,
            outDurationMs = noHighlightTrack.durationMs,
            ctx = PlaybackContext(
                DeckId.A, DeckId.B, 60_000L, noHighlightTrack.durationMs, 122f, audiblePlayedMs = 60_000L,
                activeQuickAction = ActiveQuickAction(QuickActionType.AFTER_CHORUS, QuickActionType.AFTER_CHORUS.label, noHighlightTrack.id)
            ),
            style = SessionStylePreferences(),
            syncDecision = com.auradj.ai.audio.SyncPolicy.evaluate(122f, 123f, 0.9f, 0.9f),
            compatibility = TrackAnalyzer.computeMixCompatibility(noHighlightTrack, inc),
            history = PlannerHistory(),
            rng = Random(5)
        )
        assertNotNull("AFTER_CHORUS without confident highlight must surface honest limitation notice", afterChorusDecision.quickActionNotice)
        assertTrue(afterChorusDecision.quickActionNotice!!.contains("frase", ignoreCase = true))
    }
}
