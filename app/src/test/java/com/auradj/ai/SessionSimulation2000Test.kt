package com.auradj.ai

import com.auradj.ai.ai.AutoDjUserPreferences
import com.auradj.ai.ai.MixPlanner
import com.auradj.ai.ai.PlaybackContext
import com.auradj.ai.ai.PlannerHistory
import com.auradj.ai.audio.SyncPolicy
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.ANALYSIS_ALGO_VERSION
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.HighlightType
import com.auradj.ai.model.MixPacing
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.MusicalHighlight
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SessionStylePreferences
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import com.auradj.ai.model.TransitionStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Module 9D — 2,400+ Reproducible Chained-Session Simulations across all 6 required groups
 * plus Effective Duration Table by MixPacing Profile.
 *
 * Reports real, unmanipulated distributions from the exact production [MixPlanner.buildMixPlan]
 * and [SyncPolicy.evaluate] logic.
 */
class SessionSimulation2000Test {

    private data class GroupStats(
        val groupName: String,
        val count: Int,
        val meanPlayedSec: Double,
        val medianPlayedSec: Double,
        val p90PlayedSec: Double,
        val pctOver80Track: Double,
        val pctProgressive: Double,
        val pctCuts: Double,
        val pctEchoOut: Double,
        val pctBackspin: Double,
        val pctNoFx: Double,
        val vocalConflicts: Int,
        val constraintViolations: Int,
        val extensions: Int,
        val unmixedEndings: Int
    )

    private fun synthTrack(
        id: String,
        bpm: Float,
        durationSec: Int,
        key: String,
        bpmConf: Float,
        vocal: Float,
        withHighlights: Boolean,
        rng: Random
    ): TrackInfo {
        val durMs = durationSec * 1000L
        val sections = listOf(
            SongSection(SectionType.INTRO, 0L, (durMs * 0.10).toLong(), 0.45f, vocal * 0.25f, 0.50f),
            SongSection(SectionType.VERSE_VOCAL, (durMs * 0.10).toLong(), (durMs * 0.24).toLong(), 0.65f, vocal, 0.65f),
            SongSection(SectionType.DROP, (durMs * 0.24).toLong(), (durMs * 0.42).toLong(), 0.88f, vocal * 0.90f, 0.86f),
            SongSection(SectionType.BREAKDOWN, (durMs * 0.42).toLong(), (durMs * 0.54).toLong(), 0.52f, vocal * 0.20f, 0.42f),
            SongSection(SectionType.GROOVE, (durMs * 0.54).toLong(), (durMs * 0.82).toLong(), 0.82f, vocal * 0.80f, 0.80f),
            SongSection(SectionType.OUTRO, (durMs * 0.82).toLong(), durMs, 0.38f, 0.15f, 0.40f)
        )
        val highlights = if (withHighlights) {
            listOf(
                MusicalHighlight(
                    (durMs * 0.22).toLong(), (durMs * 0.38).toLong(),
                    0.85f, 0.70f, 0.86f, vocal, 0.65f, 0.82f,
                    if (vocal > 0.45f) HighlightType.POSSIBLE_CHORUS else HighlightType.DROP
                ),
                MusicalHighlight(
                    (durMs * 0.56).toLong(), (durMs * 0.72).toLong(),
                    0.78f, 0.84f, 0.82f, vocal, 0.35f, 0.76f,
                    if (rng.nextFloat() < 0.4f) HighlightType.REPETITIVE_SECTION else HighlightType.POSSIBLE_CHORUS
                )
            )
        } else {
            listOf(
                MusicalHighlight(0L, durMs, 0.35f, 0.15f, 0.55f, vocal, 0.15f, 0.22f, HighlightType.UNKNOWN)
            )
        }
        val analysis = MusicalAnalysis(
            revision = TrackAnalyzer.nextRevision(),
            analysisVersion = ANALYSIS_ALGO_VERSION,
            bpm = bpm,
            bpmConfidence = bpmConf,
            camelotKey = key,
            musicalKey = "Am",
            keyConfidence = if (bpmConf > 0.5f) 0.78f else 0.28f,
            firstBeatMs = 0L,
            beatPhaseConfidence = bpmConf,
            mixInMs = (durMs * 0.08).toLong(),
            dropMs = (durMs * 0.22).toLong(),
            breakdownMs = (durMs * 0.44).toLong(),
            grooveLoopMs = (durMs * 0.32).toLong(),
            mixOutMs = (durMs * 0.82).toLong(),
            energy = 0.65f + rng.nextFloat() * 0.25f,
            vocalScore = vocal,
            sections = sections,
            waveform = emptyList(),
            hotCues = emptyList(),
            highlights = highlights,
            noveltyCurve = List(20) { if (it % 5 == 0) 0.7f else 0.25f },
            repetitionScoreGlobal = if (withHighlights) 0.55f + rng.nextFloat() * 0.25f else 0.20f
        )
        return TrackInfo(
            id = id,
            title = id,
            artist = "Sim",
            genre = "Sim",
            durationMs = durMs,
            source = TrackSource.LocalUri("content://sim/$id"),
            isDemo = false,
            analysisState = AnalysisState.READY,
            analysis = analysis
        )
    }

    private fun runChainedGroup(
        groupName: String,
        steps: Int,
        seed: Int,
        style: SessionStylePreferences,
        trackFactory: (index: Int, prevBpm: Float, rng: Random) -> TrackInfo
    ): GroupStats {
        val rng = Random(seed)
        val keys = listOf("8A", "9A", "7A", "8B", "10A", "6A", "1A", "4A")
        var current = trackFactory(0, 120f, rng)
        var currentEntryMs = 0L
        var activeDeck = DeckId.A
        var history = PlannerHistory()
        val recentPlayed = ArrayDeque<Long>()

        val playedSecs = ArrayList<Double>(steps)
        var over80Count = 0
        var progressiveCount = 0
        var cutCount = 0
        var echoOutCount = 0
        var backspinCount = 0
        var noFxCount = 0
        var vocalConflicts = 0
        var violations = 0
        var extensions = 0
        var unmixedEndings = 0

        for (step in 1..steps) {
            val next = trackFactory(step, current.analysis!!.bpm, rng)
            val curPosMs = (currentEntryMs + 6_000L).coerceAtMost((current.durationMs - 8_000L).coerceAtLeast(0L))
            val initialAudibleMs = (curPosMs - currentEntryMs).coerceAtLeast(0L)
            val nextDeck = if (activeDeck == DeckId.A) DeckId.B else DeckId.A

            val plan = MixPlanner.buildMixPlan(
                outgoingTrack = current,
                incomingTrack = next,
                playbackContext = PlaybackContext(
                    outgoingDeck = activeDeck,
                    incomingDeck = nextDeck,
                    outgoingPositionMs = curPosMs,
                    outgoingDurationMs = current.durationMs,
                    outgoingEffectiveBpm = current.analysis!!.bpm,
                    outgoingEntryPositionMs = currentEntryMs,
                    audiblePlayedMs = initialAudibleMs,
                    recentPlayedDurationsMs = recentPlayed.toList()
                ),
                userPreferences = AutoDjUserPreferences(sessionStyle = style),
                history = history,
                rng = rng
            )

            // Verify HARD constraints
            val sync = SyncPolicy.evaluate(
                current.analysis!!.bpm,
                next.analysis!!.bpm,
                current.analysis!!.bpmConfidence,
                next.analysis!!.bpmConfidence
            )
            val isProgressive = plan.strategy == TransitionStrategy.BEATMATCHED_WEAVE ||
                plan.strategy == TransitionStrategy.SHORT_PHRASE_BLEND
            if (!sync.canSync && isProgressive) violations++
            if (plan.outgoingTrackId != current.id || plan.incomingTrackId != next.id) violations++
            if (plan.triggerAtMs < curPosMs || plan.triggerAtMs >= current.durationMs) violations++
            if (plan.triggerAtMs >= current.durationMs - 1500L) unmixedEndings++

            val playedMs = (plan.triggerAtMs - currentEntryMs).coerceAtLeast(0L)
            playedSecs += playedMs / 1000.0
            if (plan.triggerAtMs.toDouble() / current.durationMs.toDouble() > 0.80) over80Count++

            if (isProgressive) progressiveCount++
            if (plan.strategy == TransitionStrategy.IMPACT_DROP_SLAM || plan.strategy == TransitionStrategy.FILTER_LOW_DENSITY_CUT) cutCount++
            if (plan.strategy == TransitionStrategy.ECHO_OUT_SWITCH) echoOutCount++
            if (plan.exitFx == BeatFxType.BACKSPIN) backspinCount++
            if (plan.prepFx == BeatFxType.NONE && plan.exitFx == BeatFxType.NONE) noFxCount++

            val outVoc = current.analysis!!.vocalDensityInRange(plan.triggerAtMs, (plan.triggerAtMs + plan.plannedDurationMs).coerceAtMost(current.durationMs))
            val inVoc = next.analysis!!.vocalDensityInRange(plan.incomingEntryMs, (plan.incomingEntryMs + plan.plannedDurationMs).coerceAtMost(next.durationMs))
            if (outVoc * inVoc > 0.45f && !plan.useStemVocalDuck && isProgressive) vocalConflicts++
            if (plan.extendedReason != null) extensions++

            // Advance chained session state!
            recentPlayed.addLast(playedMs)
            while (recentPlayed.size > 6) recentPlayed.removeFirst()
            history = PlannerHistory(
                recentStrategies = (history.recentStrategies + plan.strategy).takeLast(6),
                recentPrepFx = (history.recentPrepFx + plan.prepFx).takeLast(6),
                recentExitFx = (history.recentExitFx + plan.exitFx).takeLast(6),
                mixesSinceAuxUsed = if (plan.auxTrackId != null) 0 else history.mixesSinceAuxUsed + 1
            )
            current = next
            currentEntryMs = plan.incomingEntryMs.coerceIn(0L, (next.durationMs * 0.45).toLong())
            activeDeck = nextDeck
            // keep key variable referenced so compiler doesn't warn
            if (keys.isEmpty()) break
        }

        val sorted = playedSecs.sorted()
        val median = sorted[sorted.size / 2]
        val p90 = sorted[((sorted.size - 1) * 0.90).toInt()]
        return GroupStats(
            groupName = groupName,
            count = steps,
            meanPlayedSec = playedSecs.average(),
            medianPlayedSec = median,
            p90PlayedSec = p90,
            pctOver80Track = over80Count * 100.0 / steps,
            pctProgressive = progressiveCount * 100.0 / steps,
            pctCuts = cutCount * 100.0 / steps,
            pctEchoOut = echoOutCount * 100.0 / steps,
            pctBackspin = backspinCount * 100.0 / steps,
            pctNoFx = noFxCount * 100.0 / steps,
            vocalConflicts = vocalConflicts,
            constraintViolations = violations,
            extensions = extensions,
            unmixedEndings = unmixedEndings
        )
    }

    @Test
    fun testSimulation2400ChainedDecisionsAcrossAll6GroupsAndProfileTable() {
        val keys = listOf("8A", "9A", "7A", "8B", "10A", "6A", "1A", "4A")
        val adaptiveDefault = SessionStylePreferences() // ADAPTIVE, creativity=65, fx=45

        val groups = listOf(
            // Group 1: Rhythmically compatible (electronic / reggaeton close BPMs)
            runChainedGroup("G1_Compatibles", 400, 1001, adaptiveDefault) { i, _, rng ->
                synthTrack("g1_$i", 124f + rng.nextInt(5), 185 + rng.nextInt(55), keys[i % 4], 0.92f, 0.25f + rng.nextFloat() * 0.4f, true, rng)
            },
            // Group 2: Rhythmically incompatible (alternating 92-96 vs 128-134 vs 172)
            runChainedGroup("G2_Incompatibles", 400, 1002, adaptiveDefault) { i, _, rng ->
                val bpm = when (i % 3) {
                    0 -> 93f + rng.nextInt(4)
                    1 -> 128f + rng.nextInt(5)
                    else -> 168f + rng.nextInt(8)
                }
                synthTrack("g2_$i", bpm, 180 + rng.nextInt(60), keys[rng.nextInt(keys.size)], 0.90f, 0.35f + rng.nextFloat() * 0.45f, true, rng)
            },
            // Group 3: Colombian multi-genre library (reguetón, salsa, vallenato, guaracha, bachata, merengue, dancehall)
            runChainedGroup("G3_Multigenero", 400, 1003, adaptiveDefault) { i, _, rng ->
                val genreBpms = floatArrayOf(94f, 96f, 108f, 128f, 130f, 184f, 126f, 100f, 145f)
                val bpm = genreBpms[rng.nextInt(genreBpms.size)] + (rng.nextFloat() * 3f - 1.5f)
                synthTrack("g3_$i", bpm, 165 + rng.nextInt(90), keys[rng.nextInt(keys.size)], 0.78f + rng.nextFloat() * 0.18f, 0.25f + rng.nextFloat() * 0.65f, true, rng)
            },
            // Group 4: Low analysis confidence
            runChainedGroup("G4_BajaConfianza", 400, 1004, adaptiveDefault) { i, _, rng ->
                synthTrack("g4_$i", 95f + rng.nextInt(40), 175 + rng.nextInt(65), keys[rng.nextInt(keys.size)], 0.18f + rng.nextFloat() * 0.14f, 0.45f + rng.nextFloat() * 0.35f, false, rng)
            },
            // Group 5: Short songs (45..90 s)
            runChainedGroup("G5_Cortas_45_90s", 400, 1005, adaptiveDefault) { i, _, rng ->
                synthTrack("g5_$i", 122f + rng.nextInt(6), 45 + rng.nextInt(46), keys[i % 4], 0.88f, 0.35f + rng.nextFloat() * 0.35f, true, rng)
            },
            // Group 6: Long songs with highlights (210..300 s)
            runChainedGroup("G6_Largas_Destacados", 400, 1006, adaptiveDefault) { i, _, rng ->
                synthTrack("g6_$i", 95f + rng.nextInt(5), 210 + rng.nextInt(91), keys[i % 5], 0.91f, 0.35f + rng.nextFloat() * 0.45f, true, rng)
            }
        )

        val totalDecisions = groups.sumOf { it.count }
        assertTrue("Must simulate at least 2,000 chained decisions (simulated=$totalDecisions)", totalDecisions >= 2000)

        println("=== MODULE 9D: 2,400 CHAINED SESSION SIMULATIONS ===")
        for (g in groups) {
            println(
                "${g.groupName} (n=${g.count}): mean=${"%.1f".format(g.meanPlayedSec)}s | med=${"%.1f".format(g.medianPlayedSec)}s | " +
                    "p90=${"%.1f".format(g.p90PlayedSec)}s | >80%=${"%.1f".format(g.pctOver80Track)}% | " +
                    "prog=${"%.1f".format(g.pctProgressive)}% | cuts=${"%.1f".format(g.pctCuts)}% | " +
                    "echoOut=${"%.1f".format(g.pctEchoOut)}% | backspin=${"%.1f".format(g.pctBackspin)}% | " +
                    "noFx=${"%.1f".format(g.pctNoFx)}% | vocConf=${g.vocalConflicts} | viol=${g.constraintViolations} | " +
                    "ext=${g.extensions} | unmixed=${g.unmixedEndings}"
            )
            assertEquals("Zero constraint violations allowed in ${g.groupName}", 0, g.constraintViolations)
            assertEquals("Zero unmixed endings allowed in ${g.groupName}", 0, g.unmixedEndings)
        }

        // Verify key behavioral invariants on the groups
        val g1 = groups[0]
        val g2 = groups[1]
        val g6 = groups[5]
        assertTrue("Compatible group must favor progressive mixes (${g1.pctProgressive}%)", g1.pctProgressive >= 65.0)
        assertEquals("Incompatible group must have 0% progressive beatmatched blends", 0.0, g2.pctProgressive, 0.001)
        assertTrue("Long highlight songs under ADAPTIVE should NOT play >80% systematically (${g6.pctOver80Track}%)", g6.pctOver80Track < 20.0)
        assertTrue("Backspin must stay restrained (<15% in compatible group, got ${g1.pctBackspin}%)", g1.pctBackspin < 15.0)

        // Profile-by-profile duration table (100 chained decisions per profile on 180..260s tracks)
        println("=== MODULE 9D: EFFECTIVE DURATION TABLE BY PROFILE (n=100 chained each) ===")
        for (pacing in MixPacing.entries) {
            val s = runChainedGroup(
                groupName = "PROFILE_${pacing.name}",
                steps = 100,
                seed = 2000 + pacing.ordinal,
                style = SessionStylePreferences(pacing = pacing, customMinSec = 60, customMaxSec = 105)
            ) { i, _, rng ->
                synthTrack("p_${pacing.name}_$i", 122f + rng.nextInt(5), 190 + rng.nextInt(70), keys[i % 4], 0.90f, 0.35f + rng.nextFloat() * 0.4f, true, rng)
            }
            println(
                "${s.groupName}: mean=${"%.1f".format(s.meanPlayedSec)}s | med=${"%.1f".format(s.medianPlayedSec)}s | " +
                    "p90=${"%.1f".format(s.p90PlayedSec)}s | >80%=${"%.1f".format(s.pctOver80Track)}% | viol=${s.constraintViolations}"
            )
            assertEquals(0, s.constraintViolations)
        }
    }
}
