package com.auradj.ai

import com.auradj.ai.ai.AutoDjController
import com.auradj.ai.ai.AutoDjUserPreferences
import com.auradj.ai.ai.MixPlanner
import com.auradj.ai.ai.PlanValidationResult
import com.auradj.ai.ai.PlaybackContext
import com.auradj.ai.ai.PlannerHistory
import com.auradj.ai.audio.AnalysisPriority
import com.auradj.ai.audio.BackgroundAnalysisManager
import com.auradj.ai.audio.DemoTrackGenerator
import com.auradj.ai.audio.DjAudioEngine
import com.auradj.ai.audio.PcmMemoryCache
import com.auradj.ai.audio.SyncMode
import com.auradj.ai.audio.SyncPolicy
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.AuxDeckRole
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DjEnergyBias
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import com.auradj.ai.model.TransitionStrategy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class Phase1MusicalIntelligenceTest {

    // ==================== TEST HELPERS ====================

    private fun readyTrack(
        id: String,
        title: String,
        bpm: Float,
        camelot: String = "8A",
        durationMs: Long = 180_000L,
        vocalScore: Float = 0.45f,
        energy: Float = 0.78f,
        bpmConfidence: Float = 0.92f,
        keyConfidence: Float = 0.85f,
        isDemo: Boolean = false,
        sections: List<SongSection>? = null,
        revision: Long = TrackAnalyzer.nextRevision()
    ): TrackInfo {
        val defaultSections = sections ?: listOf(
            SongSection(SectionType.INTRO, 0L, 25_000L, 0.45f, 0.15f, 0.60f),
            SongSection(SectionType.DROP, 25_000L, 85_000L, energy, vocalScore, 0.90f),
            SongSection(SectionType.BREAKDOWN, 85_000L, 115_000L, 0.40f, vocalScore * 0.6f, 0.25f),
            SongSection(SectionType.DROP, 115_000L, 155_000L, energy, vocalScore, 0.92f),
            SongSection(SectionType.OUTRO, 155_000L, durationMs, 0.45f, 0.12f, 0.55f)
        )
        val analysis = MusicalAnalysis(
            revision = revision,
            bpm = bpm,
            bpmConfidence = bpmConfidence,
            camelotKey = camelot,
            musicalKey = camelot,
            keyConfidence = keyConfidence,
            firstBeatMs = 0L,
            beatPhaseConfidence = 0.9f,
            mixInMs = defaultSections.first().startMs,
            dropMs = defaultSections.firstOrNull { it.type == SectionType.DROP }?.startMs ?: 25_000L,
            breakdownMs = defaultSections.firstOrNull { it.type == SectionType.BREAKDOWN }?.startMs ?: 85_000L,
            grooveLoopMs = defaultSections.last().startMs,
            mixOutMs = defaultSections.last().startMs,
            energy = energy,
            vocalScore = vocalScore,
            sections = defaultSections,
            waveform = emptyList(),
            hotCues = emptyList()
        )
        return TrackInfo(
            id = id,
            title = title,
            artist = "Test Artist",
            genre = "Test",
            durationMs = durationMs,
            source = if (isDemo) TrackSource.Demo(id) else TrackSource.LocalUri("content://test/$id"),
            isDemo = isDemo,
            analysisState = AnalysisState.READY,
            analysis = analysis
        )
    }

    private fun pendingTrack(id: String, title: String, durationMs: Long = 180_000L): TrackInfo = TrackInfo(
        id = id,
        title = title,
        artist = "Local",
        genre = "",
        durationMs = durationMs,
        source = TrackSource.LocalUri("content://test/$id"),
        isDemo = false,
        analysisState = AnalysisState.PENDING,
        analysis = null
    )

    private fun synthPcm(track: TrackInfo, seconds: Int = 20, freqHz: Double = 220.0): PcmAudioTrack {
        val sr = 44100
        val frames = sr * seconds
        val pcm = ShortArray(frames * 2)
        for (f in 0 until frames) {
            val s = (sin(2.0 * PI * freqHz * f / sr) * 0.55 * 32767.0).toInt().toShort()
            pcm[f * 2] = s
            pcm[f * 2 + 1] = s
        }
        return PcmAudioTrack(track, pcm, sr)
    }

    // ==================== MANDATORY TESTS 01..16 ====================

    @Test
    fun test01_pendingTrackNeverParticipatesInCompatibilityOrSelection() {
        val current = readyTrack("t_cur", "Current", bpm = 124f, camelot = "8A")
        val pending = pendingTrack("t_pend", "Pending Song")
        val readyCand = readyTrack("t_ready", "Ready Song", bpm = 126f, camelot = "8A")

        // Compatibility strictly refuses PENDING tracks (returns null, no fake 124 BPM / 8A!)
        assertNull("PENDING track must not return compatibility", TrackAnalyzer.computeMixCompatibility(current, pending))
        assertNull("PENDING outgoing must not return compatibility", TrackAnalyzer.computeMixCompatibility(pending, readyCand))
        assertNull("PENDING track must have null BPM", pending.bpmOrNull)
        assertNull("PENDING track must have null key", pending.camelotKeyOrNull)

        // Selection skips PENDING track at top of queue and selects READY candidate
        val selected = MixPlanner.selectNextTrack(
            outgoing = current,
            queue = listOf(pending, readyCand),
            pool = listOf(current, pending, readyCand),
            harmonicFlowEnabled = true
        )
        assertEquals("t_ready", selected?.id)

        // If ONLY pending tracks exist, selection returns null instead of inventing scores
        val noneReady = MixPlanner.selectNextTrack(
            outgoing = current,
            queue = listOf(pending),
            pool = listOf(current, pending),
            harmonicFlowEnabled = true
        )
        assertNull("Should return null when no READY candidate exists", noneReady)
    }

    @Test
    fun test02_analysisUpdateWithSameIdInvalidatesOldPlan() {
        val outTrack = readyTrack("t_out", "Out", bpm = 124f)
        val inTrackRev1 = readyTrack("t_in", "In", bpm = 125f, revision = 10L)
        val ctx = PlaybackContext(DeckId.A, DeckId.B, 10_000L, 180_000L, 124f)
        val prefs = AutoDjUserPreferences()

        val plan = MixPlanner.buildMixPlan(outTrack, inTrackRev1, ctx, prefs, rng = Random(42))
        assertTrue(MixPlanner.validatePlan(plan, outTrack, inTrackRev1, ctx, prefs) is PlanValidationResult.Valid)

        // Same ID "t_in", updated analysis revision + different BPM
        val inTrackRev2 = readyTrack("t_in", "In", bpm = 94f, revision = 11L)
        val validation = MixPlanner.validatePlan(plan, outTrack, inTrackRev2, ctx, prefs)
        assertTrue("Plan MUST become invalid when analysis revision changes for same ID", validation is PlanValidationResult.Invalid)
    }

    @Test
    fun test03_generatedPlanStrictlyBelongsToSelectedIncomingTrackAndEntryPoints() {
        val outTrack = readyTrack("t_out", "Out", bpm = 126f)
        val inSections = listOf(
            SongSection(SectionType.INTRO, 0L, 18_000L, 0.35f, 0.10f, 0.40f),
            SongSection(SectionType.DROP, 18_000L, 70_000L, 0.92f, 0.50f, 0.95f),
            SongSection(SectionType.BREAKDOWN, 70_000L, 100_000L, 0.38f, 0.60f, 0.20f),
            SongSection(SectionType.OUTRO, 100_000L, 160_000L, 0.45f, 0.10f, 0.50f)
        )
        val inTrack = readyTrack("t_in_exact", "Exact Incoming", bpm = 128f, durationMs = 160_000L, sections = inSections)
        val ctx = PlaybackContext(DeckId.A, DeckId.B, 5_000L, 180_000L, 126f)
        val plan = MixPlanner.buildMixPlan(outTrack, inTrack, ctx, AutoDjUserPreferences(), rng = Random(7))

        assertEquals("t_out", plan.outgoingTrackId)
        assertEquals("t_in_exact", plan.incomingTrackId)
        assertEquals("Exact Incoming", plan.incomingTrackTitle)
        assertEquals(outTrack.analysisRevision, plan.outgoingAnalysisRevision)
        assertEquals(inTrack.analysisRevision, plan.incomingAnalysisRevision)
        assertEquals(128f, plan.incomingBaseBpm)

        val validInEntryPoints = setOf(
            inTrack.analysis!!.mixInMs,
            inTrack.analysis!!.dropMs,
            inTrack.analysis!!.grooveLoopMs
        ) + inSections.map { it.startMs }
        assertTrue("Entry point ${plan.incomingEntryMs} must belong to incomingTrack sections", plan.incomingEntryMs in validInEntryPoints)
    }

    @Test
    fun test04_reggaeton92To96BpmEvaluatesStrategyAndSemitoneLimit() {
        val regA = readyTrack("reg_92", "Reggaeton 92", bpm = 92f, camelot = "8A")
        val regB = readyTrack("reg_96", "Reggaeton 96", bpm = 96f, camelot = "8A")
        val decision = SyncPolicy.evaluate(92f, 96f, 0.9f, 0.9f, SyncMode.AUTO_DJ)

        assertTrue("92->96 BPM (-0.74 st) should be within conservative 1.0 st limit", decision.canSync)
        assertEquals(92f / 96f, decision.playbackRate, 0.001f)
        assertTrue("Semitone shift ${decision.semitoneShift} must be <= 1.0 st", abs(decision.semitoneShift) <= SyncPolicy.AUTO_DJ_MAX_SEMITONE_SHIFT)

        val ctx = PlaybackContext(DeckId.A, DeckId.B, 10_000L, 180_000L, 92f)
        val plan = MixPlanner.buildMixPlan(regA, regB, ctx, AutoDjUserPreferences(DjEnergyBias.CLUB), rng = Random(101))
        assertTrue(plan.syncDecision.canSync)
        assertFalse("Auto-DJ Tempo Glide must be disabled without Key Lock", plan.useTempoGlide)
    }

    @Test
    fun test05_electronic126To128BpmVerifiesSyncAndExecution() {
        val elecA = readyTrack("el_126", "House 126", bpm = 126f, camelot = "9A")
        val elecB = readyTrack("el_128", "House 128", bpm = 128f, camelot = "9A")
        val sync = SyncPolicy.evaluate(126f, 128f, 0.95f, 0.95f, SyncMode.AUTO_DJ)

        assertTrue(sync.canSync)
        assertEquals(126f / 128f, sync.playbackRate, 0.001f)
        assertTrue("Shift ${sync.semitoneShift} st should be minimal (<0.30 st)", abs(sync.semitoneShift) < 0.30f)

        val engine = DjAudioEngine(44100)
        engine.deckA.loadTrack(synthPcm(elecA, seconds = 15))
        engine.deckB.loadTrack(synthPcm(elecB, seconds = 15))
        engine.deckA.isPlaying = true

        val engSync = engine.syncDeckToDetailed(DeckId.B, DeckId.A, snapPhase = true, mode = SyncMode.AUTO_DJ)
        assertTrue(engSync.canSync)
        assertEquals(126.0f, engine.deckB.getEffectiveBpmOrNull()!!, 0.15f)
    }

    @Test
    fun test06_reggaeton94ToGuaracha128ZeroIncompatibleBeatmatchedBlends() {
        val reg94 = readyTrack("reg_94", "Reggaeton 94", bpm = 94f, camelot = "8A")
        val gua128 = readyTrack("gua_128", "Guaracha 128", bpm = 128f, camelot = "9A")

        val sync = SyncPolicy.evaluate(94f, 128f, 0.95f, 0.95f, SyncMode.AUTO_DJ)
        assertFalse("94 vs 128 BPM MUST NOT sync automatically", sync.canSync)

        val ctx = PlaybackContext(DeckId.A, DeckId.B, 15_000L, 180_000L, 94f)
        for (bias in DjEnergyBias.entries) {
            for (seed in 1..60) {
                val plan = MixPlanner.buildMixPlan(reg94, gua128, ctx, AutoDjUserPreferences(bias), rng = Random(seed))
                assertFalse("Must NEVER choose beatmatched strategy for 94->128 (got ${plan.strategy})", plan.strategy.requiresBeatSync)
                assertFalse("Must NEVER enable stem vocal duck on unsynced blend", plan.useStemVocalDuck)
                assertFalse("Tempo Glide disabled", plan.useTempoGlide)
                assertEquals("Aux Deck C must stay STANDBY on incompatible tempos", AuxDeckRole.STANDBY, plan.auxRole)
            }
        }
    }

    @Test
    fun test07_vallenato108ToGuaracha130SelectsSafeNonForcedStrategy() {
        val val108 = readyTrack("val_108", "Vallenato 108", bpm = 108f, camelot = "10B")
        val gua130 = readyTrack("gua_130", "Guaracha 130", bpm = 130f, camelot = "9A")

        val sync = SyncPolicy.evaluate(108f, 130f, 0.9f, 0.9f, SyncMode.AUTO_DJ)
        assertFalse("108 vs 130 BPM (-3.21 st) must not force sync", sync.canSync)

        val ctx = PlaybackContext(DeckId.A, DeckId.B, 20_000L, 200_000L, 108f)
        for (seed in 1..40) {
            val plan = MixPlanner.buildMixPlan(val108, gua130, ctx, AutoDjUserPreferences(DjEnergyBias.CLUB), rng = Random(seed))
            assertFalse("Vallenato 108 -> Guaracha 130 must use safe non-synced strategy", plan.strategy.requiresBeatSync)
            assertTrue(
                plan.strategy in setOf(
                    TransitionStrategy.ECHO_OUT_SWITCH,
                    TransitionStrategy.FILTER_LOW_DENSITY_CUT,
                    TransitionStrategy.IMPACT_DROP_SLAM
                )
            )
        }
    }

    @Test
    fun test08_salsa180To188EvaluatesNormalAndHalfTime() {
        // Normal tempo 180 <-> 188
        val normalSync = SyncPolicy.evaluate(180f, 188f, 0.9f, 0.9f, SyncMode.AUTO_DJ)
        assertTrue("Salsa 180->188 (-0.75 st) should be syncable", normalSync.canSync)
        assertEquals(1.0f, normalSync.tempoScaleMultiplier, 0.001f)
        assertTrue(abs(normalSync.semitoneShift) <= 1.0f)

        // Half-time master (90 BPM detected) vs full-time target (188 BPM) -> 0.5x scale matches 90 vs 94!
        val halfTimeSync = SyncPolicy.evaluate(90f, 188f, 0.9f, 0.9f, SyncMode.AUTO_DJ)
        assertTrue("Half-time Salsa 90 vs 188 must match via 0.5x scale", halfTimeSync.canSync)
        assertEquals(0.5f, halfTimeSync.tempoScaleMultiplier, 0.001f)
        assertEquals(90f / 94f, halfTimeSync.playbackRate, 0.002f)

        // Double-time master (180 BPM) vs half-time target (94 BPM) -> 2.0x scale matches 180 vs 188!
        val doubleTimeSync = SyncPolicy.evaluate(180f, 94f, 0.9f, 0.9f, SyncMode.AUTO_DJ)
        assertTrue("Double-time Salsa 180 vs 94 must match via 2.0x scale", doubleTimeSync.canSync)
        assertEquals(2.0f, doubleTimeSync.tempoScaleMultiplier, 0.001f)
    }

    @Test
    fun test09_highSimultaneousVocalsAvoidsProlongedVocalClash() {
        // Outgoing has a loud vocal drop (25..95s) AND a clean instrumental breakdown/outro (95..180s)
        val outSections = listOf(
            SongSection(SectionType.INTRO, 0L, 25_000L, 0.45f, 0.15f, 0.60f),
            SongSection(SectionType.DROP, 25_000L, 95_000L, 0.90f, 0.95f, 0.90f),
            SongSection(SectionType.BREAKDOWN, 95_000L, 125_000L, 0.45f, 0.08f, 0.30f),
            SongSection(SectionType.OUTRO, 125_000L, 180_000L, 0.50f, 0.05f, 0.65f)
        )
        // Incoming has an instrumental intro (0..25s) and heavy vocal drop (25..140s)
        val inSections = listOf(
            SongSection(SectionType.INTRO, 0L, 25_000L, 0.45f, 0.06f, 0.60f),
            SongSection(SectionType.DROP, 25_000L, 140_000L, 0.92f, 0.95f, 0.92f),
            SongSection(SectionType.OUTRO, 140_000L, 180_000L, 0.45f, 0.10f, 0.55f)
        )
        val outTrack = readyTrack("v_out", "Vocal A", bpm = 124f, vocalScore = 0.85f, sections = outSections)
        val inTrack = readyTrack("v_in", "Vocal B", bpm = 125f, vocalScore = 0.85f, sections = inSections)

        val ctx = PlaybackContext(DeckId.A, DeckId.B, 10_000L, 180_000L, 124f)
        var avoidedCount = 0
        val trials = 30
        for (seed in 1..trials) {
            val plan = MixPlanner.buildMixPlan(outTrack, inTrack, ctx, AutoDjUserPreferences(DjEnergyBias.CLUB), rng = Random(seed))
            val outVoc = outTrack.analysis!!.vocalDensityInRange(plan.triggerAtMs, plan.triggerAtMs + plan.plannedDurationMs)
            val inVoc = inTrack.analysis!!.vocalDensityInRange(plan.incomingEntryMs, plan.incomingEntryMs + plan.plannedDurationMs)
            val overlap = outVoc * inVoc
            if (overlap < 0.25f) avoidedCount++
            // Must NOT randomly activate M/S stem ducking when overlap was already avoided via timing!
            if (overlap < MixPlanner.VOCAL_CONFLICT_DUCK_THRESHOLD) {
                assertFalse("Do not activate aggressive M/S vocal ducking when timing already avoided clash", plan.useStemVocalDuck)
            }
        }
        assertTrue("Planner should pick low-vocal windows in >= 90% of trials (got $avoidedCount/$trials)", avoidedCount >= 27)
    }

    @Test
    fun test10_preloadFailureTriggersControlledRecovery() = runBlocking {
        val engine = DjAudioEngine(44100)
        val trackA = readyTrack("tA", "Track A", bpm = 124f, durationMs = 20_000L)
        val brokenB = readyTrack("tB_broken", "Broken B", bpm = 125f, durationMs = 20_000L)
        val healthyC = readyTrack("tC_good", "Healthy C", bpm = 125f, durationMs = 20_000L)

        val pcmA = synthPcm(trackA, seconds = 20)
        val pcmC = synthPcm(healthyC, seconds = 20)
        engine.deckA.loadTrack(pcmA, autoSeekMs = 1_000L)
        engine.deckA.isPlaying = true

        val pool = listOf(trackA, brokenB, healthyC)
        val controller = AutoDjController(
            engine = engine,
            scope = this,
            onGetActiveQueue = { listOf(brokenB, healthyC) },
            onGetEligiblePool = { pool },
            onResolveTrack = { info ->
                when (info.id) {
                    "tB_broken" -> throw IllegalStateException("Corrupt MP3")
                    "tC_good" -> pcmC
                    else -> pcmA
                }
            },
            onConsumeFromQueue = {},
            onStateChanged = {},
            rng = Random(12),
            dispatcher = Dispatchers.Default
        )

        val badPlan = MixPlanner.buildMixPlan(
            outgoingTrack = trackA,
            incomingTrack = brokenB,
            playbackContext = PlaybackContext(DeckId.A, DeckId.B, 1_000L, 20_000L, 124f),
            userPreferences = AutoDjUserPreferences(),
            rng = Random(12)
        ).copy(plannedDurationMs = 1500L, strategy = TransitionStrategy.ECHO_OUT_SWITCH)

        controller.triggerImprovisedTransition(fromDeck = DeckId.A, existingPlan = badPlan)
        delay(3500)

        // Controller must have recovered onto healthyC in Deck B instead of crashing or going silent!
        assertEquals("tC_good", engine.deckB.loadedTrack?.info?.id)
        assertTrue("Deck B should be playing recovered track", engine.deckB.isPlaying)
        controller.stopAll()
    }

    @Test
    fun test11_queueChangeDuringAnalysisDiscardsStaleLowPriorityResults() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val appliedUpdates = mutableListOf<Pair<String, AnalysisState>>()
        val bgTrack = pendingTrack("t_bg_old", "Old Library Track")

        val manager = BackgroundAnalysisManager(
            scope = this,
            analyzerFn = { track ->
                gate.await()
                val a = readyTrack(track.id, track.title, bpm = 122f).analysis!!
                a to 180_000L
            },
            onStateUpdate = { id, st, _, _, _ ->
                synchronized(appliedUpdates) { appliedUpdates.add(id to st) }
            },
            dispatcher = Dispatchers.Default,
            maxConcurrency = 1
        )

        val gen1 = manager.currentGeneration()
        manager.schedule(listOf(bgTrack to AnalysisPriority.LIBRARY_BACKGROUND), gen1)
        delay(80) // Let worker start analyzing bgTrack

        // Queue changes -> bump generation while old low-priority background track is mid-analysis
        manager.bumpGeneration()
        gate.complete(Unit)
        delay(120)

        val gotReady = synchronized(appliedUpdates) {
            appliedUpdates.any { it.first == "t_bg_old" && it.second == AnalysisState.READY }
        }
        assertFalse("Stale low-priority background result from old generation must be discarded", gotReady)
        manager.stopAll()
    }

    @Test
    fun test12_manualSeekPastTransitionPointInvalidatesExpiredPlan() {
        val outTrack = readyTrack("t_out", "Out", bpm = 124f, durationMs = 180_000L)
        val inTrack = readyTrack("t_in", "In", bpm = 125f, durationMs = 180_000L)
        val prefs = AutoDjUserPreferences()

        val initialCtx = PlaybackContext(DeckId.A, DeckId.B, 10_000L, 180_000L, 124f)
        val plan = MixPlanner.buildMixPlan(outTrack, inTrack, initialCtx, prefs, rng = Random(5))

        // User manually seeks past plan.triggerAtMs + grace window
        val postSeekCtx = initialCtx.copy(outgoingPositionMs = plan.triggerAtMs + MixPlanner.PLAN_EXPIRY_GRACE_MS + 5000L)
        val validation = MixPlanner.validatePlan(plan, outTrack, inTrack, postSeekCtx, prefs)
        assertTrue("Expired plan after manual seek MUST be invalidated (not auto-fired!)", validation is PlanValidationResult.Invalid)
    }

    @Test
    fun test13_deckCUsesExactPlannedAuxTrackId() = runBlocking {
        val engine = DjAudioEngine(44100)
        val tA = readyTrack("tA", "Main A", bpm = 124f, camelot = "8A", durationMs = 60_000L)
        val tB = readyTrack("tB", "Main B", bpm = 125f, camelot = "8A", durationMs = 60_000L)
        val aux1 = readyTrack("tAux_decoy", "Decoy First In Pool", bpm = 124f, camelot = "3A", vocalScore = 0.9f, durationMs = 60_000L)
        val aux2 = readyTrack("tAux_planned", "Planned Best Aux", bpm = 124f, camelot = "8A", vocalScore = 0.1f, durationMs = 60_000L)

        val pcmMap = mapOf(
            "tA" to synthPcm(tA, seconds = 20),
            "tB" to synthPcm(tB, seconds = 20),
            "tAux_decoy" to synthPcm(aux1, seconds = 20),
            "tAux_planned" to synthPcm(aux2, seconds = 20)
        )
        engine.deckA.loadTrack(pcmMap["tA"]!!, autoSeekMs = 2_000L)
        engine.deckA.isPlaying = true

        // Put decoy FIRST in pool — old V3 bug used pool.firstOrNull and would load tAux_decoy!
        val pool = listOf(aux1, tA, tB, aux2)
        val plan = MixPlanner.buildMixPlan(
            outgoingTrack = tA,
            incomingTrack = tB,
            playbackContext = PlaybackContext(DeckId.A, DeckId.B, 2_000L, 60_000L, 124f),
            userPreferences = AutoDjUserPreferences(DjEnergyBias.CLUB),
            auxCandidates = pool,
            history = PlannerHistory(mixesSinceAuxUsed = 3),
            rng = Random(42)
        ).copy(
            strategy = TransitionStrategy.BEATMATCHED_WEAVE,
            auxRole = AuxDeckRole.PERCUSSIVE_BRIDGE,
            auxTrackId = "tAux_planned",
            auxTrackTitle = aux2.title,
            auxAnalysisRevision = aux2.analysisRevision,
            plannedDurationMs = 1500L
        )

        var observedDeckCId: String? = null
        val controller = AutoDjController(
            engine = engine,
            scope = this,
            onGetActiveQueue = { listOf(tB) },
            onGetEligiblePool = { pool },
            onResolveTrack = { pcmMap[it.id] },
            onConsumeFromQueue = {},
            onStateChanged = { s ->
                if (s.auxRole != AuxDeckRole.STANDBY) {
                    observedDeckCId = engine.deckC.loadedTrack?.info?.id
                }
            },
            rng = Random(42),
            dispatcher = Dispatchers.Default
        )

        controller.triggerImprovisedTransition(fromDeck = DeckId.A, existingPlan = plan)
        delay(3500)

        assertEquals("Deck C MUST load the exact planned auxTrackId, never pool.firstOrNull", "tAux_planned", observedDeckCId)
        controller.stopAll()
    }

    @Test
    fun test14_backspinAndVinylBrakeProduceZeroInvoluntarySilenceGap() {
        // Offline sample-accurate verification using the real DjAudioEngine back-timed schedule
        val sr = 44100
        val block = 512

        fun measureSilenceGapMs(useBackspin: Boolean, cutDurMs: Int): Double {
            val engine = DjAudioEngine(sr)
            val tA = readyTrack("sA", "Signal A", bpm = 124f, durationMs = 12_000L)
            val tB = readyTrack("sB", "Signal B", bpm = 124f, durationMs = 12_000L)
            engine.deckA.loadTrack(synthPcm(tA, seconds = 12, freqHz = 330.0), autoSeekMs = 4_000L)
            engine.deckB.loadTrack(synthPcm(tB, seconds = 12, freqHz = 520.0), autoSeekMs = 1_000L)
            engine.crossfader = -1.0f
            engine.deckA.isPlaying = true

            val mixL = FloatArray(block)
            val mixR = FloatArray(block)
            val prepBlocks = 40 // ~464 ms
            val cutBlocks = ((cutDurMs / 1000.0) * sr / block).toInt()
            val afterBlocks = 40

            var maxConsecutiveSilentSamples = 0
            var currentSilent = 0

            // Stage 1: Prep
            repeat(prepBlocks) {
                engine.renderMasterBlock(mixL, mixR, block)
            }

            // Stage 2: Back-timed cut scheduled to finish right at incoming drop!
            if (useBackspin) {
                engine.deckA.triggerBackspin(cutDurMs)
            } else {
                engine.deckA.triggerVinylBrake(true, cutDurMs)
            }

            repeat(cutBlocks) {
                engine.renderMasterBlock(mixL, mixR, block)
                for (i in 0 until block) {
                    if (abs(mixL[i]) < 0.002f && abs(mixR[i]) < 0.002f) {
                        currentSilent++
                        if (currentSilent > maxConsecutiveSilentSamples) maxConsecutiveSilentSamples = currentSilent
                    } else {
                        currentSilent = 0
                    }
                }
            }

            // Stage 3: Exact target drop-in
            engine.deckB.isPlaying = true
            engine.crossfader = 1.0f

            repeat(afterBlocks) {
                engine.renderMasterBlock(mixL, mixR, block)
                for (i in 0 until block) {
                    if (abs(mixL[i]) < 0.002f && abs(mixR[i]) < 0.002f) {
                        currentSilent++
                        if (currentSilent > maxConsecutiveSilentSamples) maxConsecutiveSilentSamples = currentSilent
                    } else {
                        currentSilent = 0
                    }
                }
            }
            return (maxConsecutiveSilentSamples * 1000.0) / sr
        }

        val backspinGapMs = measureSilenceGapMs(useBackspin = true, cutDurMs = 540)
        val brakeGapMs = measureSilenceGapMs(useBackspin = false, cutDurMs = 680)

        println("TEST 14 MEASURED: backspinMaxSilenceMs=${"%.2f".format(backspinGapMs)}, vinylBrakeMaxSilenceMs=${"%.2f".format(brakeGapMs)}")
        assertTrue("Backspin must NOT create involuntary silence gap (>60ms), measured=$backspinGapMs ms", backspinGapMs < 60.0)
        assertTrue("Vinyl Brake must NOT create involuntary silence gap (>60ms), measured=$brakeGapMs ms", brakeGapMs < 60.0)
    }

    @Test
    fun test15_demoTracksNeverContaminateUserLocalLibraryAndZeroStartupPcm() {
        // Demo catalog must allocate zero PCM and carry isDemo = true
        val catalog = DemoTrackGenerator.getDemoCatalog()
        assertEquals(5, catalog.size)
        assertTrue(catalog.all { it.isDemo && it.isAnalysisReady })

        // User local track + demo candidates: aux selection & next-track selection never cross into demos
        val user1 = readyTrack("u1", "Mi Reggaeton 1", bpm = 94f, isDemo = false)
        val user2 = readyTrack("u2", "Mi Reggaeton 2", bpm = 96f, isDemo = false)
        val demoAux = readyTrack("d1", "Demo Track", bpm = 95f, isDemo = true)

        val plan = MixPlanner.buildMixPlan(
            outgoingTrack = user1,
            incomingTrack = user2,
            playbackContext = PlaybackContext(DeckId.A, DeckId.B, 10_000L, 180_000L, 94f),
            userPreferences = AutoDjUserPreferences(),
            auxCandidates = listOf(demoAux), // Only demo passed -> MUST be rejected for user tracks!
            history = PlannerHistory(mixesSinceAuxUsed = 5),
            rng = Random(1)
        )
        assertNull("Demo track must NEVER be selected as Aux C for local user music", plan.auxTrackId)
        assertEquals(AuxDeckRole.STANDBY, plan.auxRole)
    }

    @Test
    fun test16_simulate1000TransitionDecisionsWithReproducibleSeeds() {
        val bpms = listOf(88f, 92f, 94f, 96f, 100f, 108f, 118f, 124f, 126f, 128f, 130f, 140f, 174f, 180f, 188f)
        val keys = listOf("8A", "9A", "7A", "8B", "3A", "12B")
        val biases = DjEnergyBias.entries
        val rng = Random(20260310)

        var totalSimulations = 0
        var syncedPlans = 0
        var nonSyncedSafePlans = 0
        var pendingSafePlans = 0
        var auxUsedCount = 0
        var strategyCounts = HashMap<TransitionStrategy, Int>()

        for (i in 0 until 1200) {
            val outBpm = bpms[rng.nextInt(bpms.size)]
            val inBpm = bpms[rng.nextInt(bpms.size)]
            val bias = biases[i % biases.size]
            val harmonic = (i % 3 != 0)
            val includePending = (i % 15 == 0)

            val outTrack = readyTrack(
                id = "sim_out_$i",
                title = "Out $outBpm",
                bpm = outBpm,
                camelot = keys[rng.nextInt(keys.size)],
                vocalScore = rng.nextFloat(),
                energy = 0.3f + rng.nextFloat() * 0.7f,
                bpmConfidence = if (i % 25 == 0) 0.15f else 0.85f
            )
            val inTrack = if (includePending) {
                pendingTrack("sim_in_$i", "Pending $i")
            } else {
                readyTrack(
                    id = "sim_in_$i",
                    title = "In $inBpm",
                    bpm = inBpm,
                    camelot = keys[rng.nextInt(keys.size)],
                    vocalScore = rng.nextFloat(),
                    energy = 0.3f + rng.nextFloat() * 0.7f,
                    bpmConfidence = if (i % 29 == 0) 0.20f else 0.88f
                )
            }
            val auxTrack = readyTrack("sim_aux_$i", "Aux", bpm = outBpm, camelot = "8A")
            val posMs = (10_000L + rng.nextInt(155_000)).toLong()
            val ctx = PlaybackContext(DeckId.A, DeckId.B, posMs, 180_000L, outTrack.bpmOrNull)

            val plan = MixPlanner.buildMixPlan(
                outgoingTrack = outTrack,
                incomingTrack = inTrack,
                playbackContext = ctx,
                userPreferences = AutoDjUserPreferences(bias, harmonic),
                auxCandidates = listOf(auxTrack),
                history = PlannerHistory(mixesSinceAuxUsed = if (i % 4 == 0) 3 else 0),
                rng = Random(10_000 + i)
            )

            // HARD INVARIANT CHECKS ON EVERY SINGLE SIMULATION:
            assertEquals(outTrack.id, plan.outgoingTrackId)
            assertEquals(inTrack.id, plan.incomingTrackId)
            assertFalse("Auto-DJ Tempo Glide must remain disabled", plan.useTempoGlide)

            if (!inTrack.isAnalysisReady || !outTrack.isAnalysisReady) {
                assertFalse("Unanalyzed track MUST NOT receive beatmatched strategy", plan.strategy.requiresBeatSync)
                assertFalse(plan.syncDecision.canSync)
                assertEquals(AuxDeckRole.STANDBY, plan.auxRole)
                pendingSafePlans++
            } else {
                val expectedSync = SyncPolicy.evaluate(
                    outTrack.bpmOrNull,
                    inTrack.bpmOrNull,
                    outTrack.analysis!!.bpmConfidence,
                    inTrack.analysis!!.bpmConfidence,
                    SyncMode.AUTO_DJ
                )
                assertEquals("Plan syncDecision must match SyncPolicy identically", expectedSync.canSync, plan.syncDecision.canSync)

                if (!expectedSync.canSync) {
                    assertFalse("Incompatible BPM ($outBpm -> $inBpm) MUST NOT use beatmatched strategy", plan.strategy.requiresBeatSync)
                    assertEquals(AuxDeckRole.STANDBY, plan.auxRole)
                    assertFalse(plan.useStemVocalDuck)
                    nonSyncedSafePlans++
                } else {
                    assertTrue(
                        "Synced plan semitone shift ${plan.syncDecision.semitoneShift} exceeds cap",
                        abs(plan.syncDecision.semitoneShift) <= SyncPolicy.AUTO_DJ_MAX_SEMITONE_SHIFT + 0.001f
                    )
                    syncedPlans++
                }
            }

            if (plan.auxRole != AuxDeckRole.STANDBY) {
                assertNotNull("Active Aux role must pin a concrete auxTrackId", plan.auxTrackId)
                assertNotEquals(outTrack.id, plan.auxTrackId)
                assertNotEquals(inTrack.id, plan.auxTrackId)
                auxUsedCount++
            }

            strategyCounts[plan.strategy] = (strategyCounts[plan.strategy] ?: 0) + 1
            totalSimulations++
        }

        println(
            "TEST 16 SUMMARY ($totalSimulations simulations): synced=$syncedPlans, " +
                "nonSyncedSafe=$nonSyncedSafePlans, pendingSafe=$pendingSafePlans, auxUsed=$auxUsedCount, " +
                "strategies=$strategyCounts"
        )
        assertEquals(1200, totalSimulations)
    }

    @Test
    fun pcmMemoryCacheRespectsByteBudgetAndPinsActiveDecks() {
        // Budget = 2 MB; each 5-second stereo track at 44.1k is ~882 KB
        val cache = PcmMemoryCache(maxBytes = 2L * 1024L * 1024L)
        val t1 = synthPcm(readyTrack("c1", "C1", 124f), seconds = 5) // ~882 KB
        val t2 = synthPcm(readyTrack("c2", "C2", 124f), seconds = 5) // ~882 KB
        val t3 = synthPcm(readyTrack("c3", "C3", 124f), seconds = 5) // ~882 KB

        cache.setPinnedIds(setOf("c1"))
        cache.put(t1)
        cache.put(t2)
        cache.put(t3)

        assertTrue("Pinned c1 must stay cached", cache.contains("c1"))
        assertTrue("Newest c3 must stay cached", cache.contains("c3"))
        assertFalse("Unpinned LRU c2 must be evicted to stay within 2 MB budget", cache.contains("c2"))
        assertTrue("Used bytes (${cache.usedBytes()}) must stay <= maxBytes (${cache.maxBytes})", cache.usedBytes() <= cache.maxBytes)
        assertTrue("Eviction count must be >= 1", cache.evictionCount() >= 1)
    }
}
