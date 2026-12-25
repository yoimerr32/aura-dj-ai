package com.auradj.ai.audio

import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.HotCue
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import com.auradj.ai.model.WaveformColumn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * On-demand synthesizer for 5 built-in demo tracks.
 *
 * Phase 1.10 memory optimization:
 * - [getDemoCatalog] exposes lightweight metadata + known mathematical structure immediately
 *   with ZERO PCM synthesis at startup (saves ~53 MB RAM when the user uses local music).
 * - [getOrGenerate] synthesizes PCM strictly on demand and does NOT retain an unbounded static
 *   PCM cache; buffer lifecycle is managed exclusively by [PcmMemoryCache].
 */
object DemoTrackGenerator {

    private const val SAMPLE_RATE = 44100

    data class DemoSpec(
        val id: String,
        val title: String,
        val artist: String,
        val genre: String,
        val bpm: Float,
        val camelot: String,
        val musicalKey: String,
        val rootMidi: Int,
        val scaleIntervals: IntArray,
        val patternStyle: PatternStyle,
        val bars: Int = 32
    )

    enum class PatternStyle {
        TECH_HOUSE, AFRO_HOUSE, GUARACHA, MELODIC_TECHNO, REGGAETON
    }

    val specs = listOf(
        DemoSpec(
            id = "demo_neon_pulse",
            title = "Neon Pulse",
            artist = "AURA AI • Studio",
            genre = "Tech House",
            bpm = 124.0f,
            camelot = "8A",
            musicalKey = "Am",
            rootMidi = 45,
            scaleIntervals = intArrayOf(0, 3, 5, 7, 10, 12),
            patternStyle = PatternStyle.TECH_HOUSE,
            bars = 32
        ),
        DemoSpec(
            id = "demo_medallo_sunset",
            title = "Medallo Sunset",
            artist = "AURA AI • Afro",
            genre = "Afro House",
            bpm = 122.0f,
            camelot = "8A",
            musicalKey = "Am",
            rootMidi = 45,
            scaleIntervals = intArrayOf(0, 2, 3, 7, 10, 12),
            patternStyle = PatternStyle.AFRO_HOUSE,
            bars = 32
        ),
        DemoSpec(
            id = "demo_aleteo_3000",
            title = "Aleteo 3000",
            artist = "AURA AI • Club",
            genre = "Guaracha",
            bpm = 128.0f,
            camelot = "9A",
            musicalKey = "Em",
            rootMidi = 40,
            scaleIntervals = intArrayOf(0, 3, 5, 7, 8, 12),
            patternStyle = PatternStyle.GUARACHA,
            bars = 32
        ),
        DemoSpec(
            id = "demo_cyber_mirage",
            title = "Cyber Mirage",
            artist = "AURA AI • Afterhours",
            genre = "Melodic Techno",
            bpm = 126.0f,
            camelot = "7A",
            musicalKey = "Dm",
            rootMidi = 38,
            scaleIntervals = intArrayOf(0, 2, 3, 5, 7, 10),
            patternStyle = PatternStyle.MELODIC_TECHNO,
            bars = 32
        ),
        DemoSpec(
            id = "demo_perreo_nocturno",
            title = "Perreo Nocturno",
            artist = "AURA AI • Urbano",
            genre = "Reggaeton",
            bpm = 98.0f,
            camelot = "8A",
            musicalKey = "Am",
            rootMidi = 45,
            scaleIntervals = intArrayOf(0, 3, 5, 7, 8, 10),
            patternStyle = PatternStyle.REGGAETON,
            bars = 28
        )
    )

    /**
     * Lightweight metadata catalog with exact mathematical demo anatomy — allocates zero PCM.
     */
    fun getDemoCatalog(): List<TrackInfo> = specs.map { spec ->
        val msPerBar = ((60000.0 / spec.bpm) * 4.0).toLong()
        val durationMs = msPerBar * spec.bars
        val sections = buildDemoSections(spec, msPerBar, durationMs)
        val previewWave = List(160) { i ->
            val frac = i / 160f
            val bar = (frac * spec.bars).toInt()
            val e = when {
                bar < 4 -> 0.45f
                bar in 16..19 -> 0.40f
                bar >= spec.bars - 4 -> 0.58f
                else -> 0.88f
            }
            WaveformColumn(e * 0.9f, e * 0.72f, e * 0.55f, e, if (bar in 4..19) 0.72f else 0.15f)
        }
        buildTrackInfo(spec, durationMs, sections, previewWave, overallEnergy = 0.82f)
    }

    /**
     * Synthesizes a single demo track's PCM on demand (zero startup overhead).
     */
    suspend fun getOrGenerate(demoId: String): PcmAudioTrack = withContext(Dispatchers.Default) {
        val spec = specs.first { it.id == demoId }
        val pcm = synthesizeTrack(spec)
        val analysis = TrackAnalyzer.analyze(
            pcmStereo = pcm,
            sampleRate = SAMPLE_RATE,
            knownBpm = spec.bpm,
            knownCamelot = spec.camelot,
            knownKeyName = spec.musicalKey
        )

        val msPerBar = ((60000.0 / spec.bpm) * 4.0).toLong()
        val durationMs = ((pcm.size / 2) * 1000L) / SAMPLE_RATE
        val sections = buildDemoSections(spec, msPerBar, durationMs)
        val info = buildTrackInfo(spec, durationMs, sections, analysis.waveform, analysis.energy)
        PcmAudioTrack(info, pcm, SAMPLE_RATE)
    }

    private fun buildDemoSections(spec: DemoSpec, msPerBar: Long, durationMs: Long): List<SongSection> = listOf(
        SongSection(SectionType.INTRO, 0L, msPerBar * 4, 0.48f, 0.15f, 0.65f),
        SongSection(SectionType.VERSE_VOCAL, msPerBar * 4, msPerBar * 8, 0.68f, 0.85f, 0.72f),
        SongSection(SectionType.DROP, msPerBar * 8, msPerBar * 16, 0.96f, 0.78f, 0.98f),
        SongSection(SectionType.BREAKDOWN, msPerBar * 16, msPerBar * 20, 0.42f, 0.90f, 0.18f),
        SongSection(SectionType.BUILDUP, msPerBar * 20, msPerBar * 22, 0.76f, 0.65f, 0.40f),
        SongSection(SectionType.DROP, msPerBar * 22, msPerBar * (spec.bars - 4), 0.98f, 0.72f, 0.98f),
        SongSection(SectionType.GROOVE, msPerBar * (spec.bars - 4), durationMs, 0.62f, 0.12f, 0.82f)
    )

    private fun buildTrackInfo(
        spec: DemoSpec,
        durationMs: Long,
        sections: List<SongSection>,
        waveform: List<WaveformColumn>,
        overallEnergy: Float
    ): TrackInfo {
        val msPerBar = ((60000.0 / spec.bpm) * 4.0).toLong()
        val analysis = MusicalAnalysis(
            revision = TrackAnalyzer.nextRevision(),
            bpm = spec.bpm,
            bpmConfidence = 1.0f,
            camelotKey = spec.camelot,
            musicalKey = spec.musicalKey,
            keyConfidence = 1.0f,
            firstBeatMs = 0L,
            beatPhaseConfidence = 1.0f,
            mixInMs = 0L,
            dropMs = msPerBar * 8,
            breakdownMs = msPerBar * 16,
            grooveLoopMs = msPerBar * (spec.bars - 4),
            mixOutMs = msPerBar * (spec.bars - 6),
            energy = overallEnergy,
            vocalScore = 0.78f,
            sections = sections,
            waveform = waveform,
            hotCues = listOf(
                HotCue(0, 0L, "INTRO", 0xFF00E5FF),
                HotCue(1, msPerBar * 8, "DROP", 0xFFFF5E3A),
                HotCue(2, msPerBar * 16, "CALMA", 0xFF38BDF8),
                HotCue(3, msPerBar * (spec.bars - 4), "GROOVE", 0xFF10B981)
            )
        )
        return TrackInfo(
            id = spec.id,
            title = spec.title,
            artist = spec.artist,
            genre = spec.genre,
            durationMs = durationMs,
            source = TrackSource.Demo(spec.id),
            isDemo = true,
            analysisState = AnalysisState.READY,
            analysis = analysis
        )
    }

    private fun midiToHz(midi: Float): Double = 440.0 * 2.0.pow((midi - 69.0) / 12.0)

    private fun synthesizeTrack(spec: DemoSpec): ShortArray {
        val framesPerBeat = (60.0 / spec.bpm) * SAMPLE_RATE
        val totalBeats = spec.bars * 4
        val totalFrames = (totalBeats * framesPerBeat).toInt()
        val out = ShortArray(totalFrames * 2)

        val framesPer16th = framesPerBeat / 4.0
        var bassPhase = 0.0
        var vocalPhase = 0.0
        var vocalFormantPhase = 0.0
        var padPhase1 = 0.0
        var padPhase2 = 0.0
        var padPhase3 = 0.0
        var noiseState = (spec.id.hashCode().toLong() shl 16) xor 0x1337BEEFL

        fun nextNoise(): Float {
            noiseState = noiseState * 6364136223846793005L + 1442695040888963407L
            return (((noiseState ushr 33).toInt() / 2147483647f) * 2f - 1f)
        }

        val bassPattern = when (spec.patternStyle) {
            PatternStyle.TECH_HOUSE -> intArrayOf(0, -1, 0, -1, -1, 0, 2, -1, 0, -1, 3, -1, -1, 2, 0, -1)
            PatternStyle.AFRO_HOUSE -> intArrayOf(0, -1, -1, 0, -1, -1, 2, -1, 0, -1, 3, -1, 2, -1, -1, 0)
            PatternStyle.GUARACHA -> intArrayOf(0, -1, 0, 2, -1, 0, 3, -1, 0, -1, 2, 0, 3, -1, 5, -1)
            PatternStyle.MELODIC_TECHNO -> intArrayOf(0, 0, -1, 0, 2, -1, 0, 3, 0, 0, -1, 2, 3, -1, 5, -1)
            PatternStyle.REGGAETON -> intArrayOf(0, -1, -1, 0, -1, -1, 3, -1, 0, -1, -1, 2, -1, -1, 0, -1)
        }

        val vocalPattern = when (spec.patternStyle) {
            PatternStyle.GUARACHA -> intArrayOf(0, -1, 2, 3, -1, 5, 3, -1, 2, -1, 3, 5, 4, -1, 2, -1)
            PatternStyle.REGGAETON -> intArrayOf(0, -1, -1, 2, -1, 3, -1, 2, 0, -1, 4, -1, 3, -1, 2, -1)
            PatternStyle.AFRO_HOUSE -> intArrayOf(0, -1, 2, -1, -1, 3, 2, -1, 0, -1, -1, 5, 3, -1, 2, -1)
            else -> intArrayOf(0, -1, 3, -1, 2, -1, 5, -1, 3, -1, 2, -1, 0, -1, -1, -1)
        }

        val chord1 = midiToHz((spec.rootMidi + 12).toFloat())
        val chord2 = midiToHz((spec.rootMidi + 12 + spec.scaleIntervals[1]).toFloat())
        val chord3 = midiToHz((spec.rootMidi + 12 + spec.scaleIntervals[3]).toFloat())

        for (f in 0 until totalFrames) {
            val exactBeat = f / framesPerBeat
            val beatIdx = exactBeat.toInt()
            val bar = beatIdx / 4
            val beatFrac = exactBeat - beatIdx
            val tBeat = beatFrac * (60.0 / spec.bpm)

            val step16Global = (f / framesPer16th).toInt()
            val step16 = step16Global % 16
            val tStep = (f - step16Global * framesPer16th) / SAMPLE_RATE

            val isIntro = bar < 4
            val isVerse = bar in 4..7
            val isDrop1 = bar in 8..15
            val isBreakdown = bar in 16..19
            val isBuildup = bar in 20..21
            val isDrop2 = bar in 22..(spec.bars - 5)
            val isGrooveOutro = bar >= (spec.bars - 4)

            val hasKick = when {
                isBreakdown -> false
                isBuildup -> (step16 % 2 == 0)
                else -> true
            }
            var kick = 0f
            if (hasKick) {
                val kickTime = if (isBuildup) tStep * 2.0 else tBeat
                if (kickTime < 0.24) {
                    val fKick = 44.0 + 135.0 * exp(-kickTime * 36.0)
                    val kEnv = exp(-kickTime * 11.5)
                    val click = if (kickTime < 0.005) (1.0 - kickTime / 0.005) * 0.35 else 0.0
                    val kGain = if (isIntro || isGrooveOutro) 0.56f else if (isVerse) 0.62f else 0.72f
                    kick = ((sin(2.0 * PI * fKick * kickTime) * kEnv + click) * kGain).toFloat()
                }
            }

            var snareL = 0f
            var snareR = 0f
            val isSnareStep = when (spec.patternStyle) {
                PatternStyle.REGGAETON -> (step16 == 3 || step16 == 6 || step16 == 11 || step16 == 14)
                else -> (step16 == 4 || step16 == 12)
            }
            if ((isSnareStep && !isIntro && !isBreakdown) || (isBuildup && step16 % 2 == 0)) {
                if (tStep < 0.14) {
                    val sEnv = exp(-tStep * 24.0).toFloat()
                    val tone = sin(2.0 * PI * 195.0 * tStep).toFloat() * 0.45f
                    val nL = nextNoise()
                    val nR = nextNoise()
                    snareL = (nL * 0.48f + tone) * sEnv * 0.38f
                    snareR = (nR * 0.48f + tone) * sEnv * 0.38f
                }
            }

            var hatL = 0f
            var hatR = 0f
            if (!isBreakdown && (step16 % 2 == 1 || (spec.patternStyle == PatternStyle.GUARACHA && step16 % 4 == 2))) {
                if (tStep < 0.07) {
                    val hEnv = exp(-tStep * 52.0).toFloat()
                    val hAmp = if (isIntro || isGrooveOutro) 0.15f else 0.21f
                    hatL = nextNoise() * hEnv * hAmp
                    hatR = nextNoise() * hEnv * hAmp * 0.92f
                }
            }

            var bass = 0f
            val sidechain = if (hasKick) (0.28f + 0.72f * (1.0 - exp(-tBeat * 15.0)).toFloat()) else 1.0f
            if (!isIntro && !isBreakdown) {
                val deg = bassPattern[step16]
                if (deg >= 0) {
                    val semi = spec.scaleIntervals[deg % spec.scaleIntervals.size]
                    val freq = midiToHz((spec.rootMidi + semi).toFloat())
                    bassPhase += 2.0 * PI * freq / SAMPLE_RATE
                    if (bassPhase > 2.0 * PI) bassPhase -= 2.0 * PI
                    val wave = (sin(bassPhase) + 0.45 * sin(2.0 * bassPhase) + 0.22 * sin(3.0 * bassPhase)).toFloat()
                    val bEnv = exp(-tStep * 6.5).toFloat()
                    val bGain = if (isDrop1 || isDrop2) 0.38f else 0.26f
                    bass = tanh(wave * 1.4f) * bEnv * sidechain * bGain
                }
            }

            var padL = 0f
            var padR = 0f
            if (!isIntro && !isGrooveOutro) {
                val chordShift = if ((bar % 4) >= 2) 1.0 else 1.12246
                padPhase1 += 2.0 * PI * chord1 * chordShift / SAMPLE_RATE
                padPhase2 += 2.0 * PI * chord2 * chordShift / SAMPLE_RATE
                padPhase3 += 2.0 * PI * chord3 * chordShift / SAMPLE_RATE
                val p1 = sin(padPhase1).toFloat()
                val p2 = sin(padPhase2 + 0.5).toFloat()
                val p3 = sin(padPhase3 + 1.4).toFloat()
                val padGain = when {
                    isBreakdown -> 0.24f
                    isBuildup -> 0.22f
                    isDrop1 || isDrop2 -> 0.17f * sidechain
                    else -> 0.12f * sidechain
                }
                padL = (p1 * 0.5f + p2 * 0.9f - p3 * 0.45f) * padGain
                padR = (p1 * 0.5f - p2 * 0.45f + p3 * 0.9f) * padGain
            }

            var vocalCenter = 0f
            if (isVerse || isDrop1 || isBreakdown || isDrop2) {
                val deg = vocalPattern[step16]
                if (deg >= 0) {
                    val octOffset = if (spec.patternStyle == PatternStyle.GUARACHA) 24 else 12
                    val semi = spec.scaleIntervals[deg % spec.scaleIntervals.size]
                    val freq = midiToHz((spec.rootMidi + octOffset + semi).toFloat())
                    val bend = if (spec.patternStyle == PatternStyle.GUARACHA) (1.0 + 0.11 * exp(-tStep * 30.0)) else 1.0
                    val vibrato = 1.0 + 0.008 * sin(exactBeat * 6.0 * PI)
                    vocalPhase += 2.0 * PI * freq * bend * vibrato / SAMPLE_RATE
                    vocalFormantPhase += 2.0 * PI * (freq * 2.5) / SAMPLE_RATE
                    if (vocalPhase > 2.0 * PI) vocalPhase -= 2.0 * PI
                    if (vocalFormantPhase > 2.0 * PI) vocalFormantPhase -= 2.0 * PI

                    val carrier = sin(vocalPhase).toFloat() * 0.65f + sin(vocalFormantPhase).toFloat() * 0.45f
                    val env = exp(-tStep * 10.5).toFloat()
                    val lvl = if (isBreakdown) 0.30f else if (isDrop1 || isDrop2) 0.26f else 0.22f
                    vocalCenter = carrier * env * lvl
                }
            }

            val edgeEnv = when {
                f < SAMPLE_RATE / 3 -> f.toFloat() / (SAMPLE_RATE / 3f)
                f > totalFrames - SAMPLE_RATE -> ((totalFrames - f) / SAMPLE_RATE.toFloat()).coerceAtLeast(0f)
                else -> 1f
            }

            val rawL = (kick + bass + snareL + hatL + padL + vocalCenter) * edgeEnv
            val rawR = (kick + bass + snareR + hatR + padR + vocalCenter) * edgeEnv

            out[f * 2] = (tanh(rawL * 1.05f) * 0.92f * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            out[f * 2 + 1] = (tanh(rawR * 1.05f) * 0.92f * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }

        return out
    }
}
