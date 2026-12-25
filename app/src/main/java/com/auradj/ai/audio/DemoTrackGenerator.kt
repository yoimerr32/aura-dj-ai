package com.auradj.ai.audio

import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Synthesizes 5 club-ready, multi-section stereo PCM tracks with authentic song anatomy:
 * Intro -> Vocal-Formant Verse -> Drop 1 -> Breakdown ("La Calmita") -> Build-up -> Drop 2 -> Groove Outro.
 * Center vocal-formant hooks contrast with wide stereo chords/percussion so real-time Stem Isolation,
 * Vocal Swaps, 3-Deck Bridges, Echo Slams, and Backspins shine immediately out of the box!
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

    private val cache = mutableMapOf<String, PcmAudioTrack>()

    suspend fun getOrGenerateAll(): List<PcmAudioTrack> = withContext(Dispatchers.Default) {
        specs.map { getOrGenerate(it.id) }
    }

    suspend fun getOrGenerate(demoId: String): PcmAudioTrack = withContext(Dispatchers.Default) {
        synchronized(cache) {
            cache[demoId]?.let { return@withContext it }
        }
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
        val sections = listOf(
            SongSection(SectionType.INTRO, 0L, msPerBar * 4, 0.48f, 0.15f, 0.65f),
            SongSection(SectionType.VERSE_VOCAL, msPerBar * 4, msPerBar * 8, 0.68f, 0.85f, 0.72f),
            SongSection(SectionType.DROP, msPerBar * 8, msPerBar * 16, 0.96f, 0.78f, 0.98f),
            SongSection(SectionType.BREAKDOWN, msPerBar * 16, msPerBar * 20, 0.42f, 0.90f, 0.18f),
            SongSection(SectionType.BUILDUP, msPerBar * 20, msPerBar * 22, 0.76f, 0.65f, 0.40f),
            SongSection(SectionType.DROP, msPerBar * 22, msPerBar * (spec.bars - 4), 0.98f, 0.72f, 0.98f),
            SongSection(SectionType.GROOVE, msPerBar * (spec.bars - 4), durationMs, 0.62f, 0.12f, 0.82f)
        )

        val info = TrackInfo(
            id = spec.id,
            title = spec.title,
            artist = spec.artist,
            genre = spec.genre,
            bpm = spec.bpm,
            camelotKey = spec.camelot,
            musicalKey = spec.musicalKey,
            durationMs = durationMs,
            firstBeatMs = 0L,
            mixInMs = 0L,
            dropMs = msPerBar * 8,
            breakdownMs = msPerBar * 16,
            grooveLoopMs = msPerBar * (spec.bars - 4),
            mixOutMs = msPerBar * (spec.bars - 6),
            energy = analysis.energy,
            vocalScore = 0.78f,
            sections = sections,
            waveform = analysis.waveform,
            hotCues = listOf(
                com.auradj.ai.model.HotCue(0, 0L, "INTRO", 0xFF00E5FF),
                com.auradj.ai.model.HotCue(1, msPerBar * 8, "DROP", 0xFFFF5E3A),
                com.auradj.ai.model.HotCue(2, msPerBar * 16, "CALMA", 0xFF38BDF8),
                com.auradj.ai.model.HotCue(3, msPerBar * (spec.bars - 4), "GROOVE", 0xFF10B981)
            ),
            source = TrackSource.Demo(spec.id),
            isDemo = true
        )
        val track = PcmAudioTrack(info, pcm, SAMPLE_RATE)
        synchronized(cache) {
            cache[demoId] = track
        }
        track
    }

    private fun midiToHz(midi: Float): Double = 440.0 * 2.0.pow((midi - 69.0) / 12.0)

    private fun synthesizeTrack(spec: DemoSpec): ShortArray {
        val secPerBeat = 60.0 / spec.bpm
        val totalBeats = spec.bars * 4
        val totalFrames = (totalBeats * secPerBeat * SAMPLE_RATE).toInt()
        val out = ShortArray(totalFrames * 2)

        val framesPerBeat = secPerBeat * SAMPLE_RATE
        val framesPer16th = framesPerBeat / 4.0

        var noiseSeed = spec.id.hashCode().toLong() * 6364136223846793005L + 1442695040888963407L
        fun nextNoise(): Float {
            noiseSeed = noiseSeed * 6364136223846793005L + 1442695040888963407L
            return (((noiseSeed ushr 33).toInt() / 2147483647f) * 2f - 1f)
        }

        val bassPattern = when (spec.patternStyle) {
            PatternStyle.TECH_HOUSE -> intArrayOf(0, -1, 0, -1, -1, 0, 2, -1, 0, -1, 3, -1, -1, 2, 0, -1)
            PatternStyle.AFRO_HOUSE -> intArrayOf(0, -1, -1, 0, -1, -1, 2, -1, 0, -1, 3, -1, -1, 1, -1, 0)
            PatternStyle.GUARACHA -> intArrayOf(0, 0, -1, 0, 2, -1, 0, 3, 0, 0, -1, 2, 4, -1, 3, 0)
            PatternStyle.MELODIC_TECHNO -> intArrayOf(0, 0, 0, 0, 0, 0, 2, 2, 3, 3, 3, 3, 2, 2, 1, 1)
            PatternStyle.REGGAETON -> intArrayOf(0, -1, -1, 0, -1, -1, 0, -1, 3, -1, -1, 3, -1, -1, 2, -1)
        }

        // Center-panned rhythmic vocal-formant melody hook
        val vocalPattern = when (spec.patternStyle) {
            PatternStyle.TECH_HOUSE -> intArrayOf(4, -1, 4, -1, 3, -1, 2, -1, 4, -1, 5, -1, 3, -1, 2, -1)
            PatternStyle.AFRO_HOUSE -> intArrayOf(0, -1, 2, 3, -1, 2, 0, -1, 3, -1, 4, 3, -1, 2, 0, -1)
            PatternStyle.GUARACHA -> intArrayOf(5, -1, 5, 4, 5, -1, 3, 4, 5, -1, 5, 3, 2, -1, 3, 4)
            PatternStyle.MELODIC_TECHNO -> intArrayOf(0, 2, 4, 5, 4, 2, 3, 5, 0, 2, 4, 5, 3, 2, 1, 2)
            PatternStyle.REGGAETON -> intArrayOf(4, -1, -1, 3, 2, -1, 3, -1, 4, -1, -1, 5, 3, -1, 2, -1)
        }

        var bassPhase = 0.0
        var vocalPhase = 0.0
        var vocalFormantPhase = 0.0
        var padPhase1 = 0.0
        var padPhase2 = 0.0
        var padPhase3 = 0.0
        var bassLp = 0f
        var hatHp = 0f
        var prevNoise = 0f

        val chord1 = midiToHz((spec.rootMidi + 12).toFloat())
        val chord2 = midiToHz((spec.rootMidi + 12 + spec.scaleIntervals[1]).toFloat())
        val chord3 = midiToHz((spec.rootMidi + 12 + spec.scaleIntervals[3]).toFloat())

        for (f in 0 until totalFrames) {
            val exactBeat = f / framesPerBeat
            val bar = (exactBeat / 4.0).toInt()
            val beatInBar = (exactBeat % 4.0).toInt()
            val beatFrac = exactBeat - exactBeat.toInt()
            val step16 = ((f / framesPer16th).toInt()) % 16
            val stepFrac = (f / framesPer16th) - (f / framesPer16th).toInt()

            val isIntro = bar < 4
            val isVerse = bar in 4..7
            val isDrop1 = bar in 8..15
            val isBreakdown = bar in 16..19 // "La calmita" — bass/kick cuts out, vocal & stereo pads float!
            val isBuildup = bar in 20..21
            val isDrop2 = bar in 22..(spec.bars - 5)
            val isGrooveOutro = bar >= (spec.bars - 4)

            // 1. PUNCHY KICK (drops out in Breakdown / "calmita" and final buildup bar!)
            val kickActive = !isBreakdown && !(isBuildup && bar == 21 && beatInBar >= 2)
            val triggerKick = step16 % 4 == 0
            var kick = 0f
            if (kickActive && triggerKick) {
                val tBeat = beatFrac * secPerBeat
                if (tBeat < 0.28) {
                    val pitchSweep = 46.0 + 135.0 * exp(-tBeat * 36.0)
                    val env = exp(-tBeat * 11.5)
                    val click = exp(-tBeat * 180.0) * 0.45
                    kick = (sin(2.0 * PI * pitchSweep * tBeat) * env + click).toFloat() * 0.78f
                }
            }

            // 2. CLAP / DEMBOW SNARE / BUILDUP ROLL
            val tStep = stepFrac * (secPerBeat / 4.0)
            val noise = nextNoise()
            val hpNoise = noise - prevNoise * 0.88f
            prevNoise = noise

            val triggerSnare = when (spec.patternStyle) {
                PatternStyle.REGGAETON -> (step16 == 3 || step16 == 6 || step16 == 11 || step16 == 14)
                else -> (step16 == 4 || step16 == 12)
            }
            val triggerBuildRoll = isBuildup && (if (bar == 20) step16 % 4 == 0 else if (beatInBar < 2) step16 % 2 == 0 else true)

            var snareL = 0f
            var snareR = 0f
            if ((triggerSnare && !isIntro && !isBreakdown) || triggerBuildRoll) {
                val env = exp(-tStep * 28.0).toFloat()
                val body = sin(2.0 * PI * (185.0 + 90.0 * exp(-tStep * 40.0)) * tStep).toFloat() * 0.42f
                val snap = hpNoise * 0.65f
                val lvl = if (triggerBuildRoll) 0.28f + 0.36f * (beatInBar / 3f) else 0.42f
                snareL = (body + snap * 0.90f) * env * lvl
                snareR = (body + snap * 1.10f) * env * lvl
            }

            // 3. WIDE STEREO HI-HATS & SHAKERS
            val hatAccent = when (spec.patternStyle) {
                PatternStyle.AFRO_HOUSE -> if (step16 % 2 == 0) 0.38f else 0.78f
                PatternStyle.GUARACHA -> if (step16 % 4 == 2) 0.88f else 0.26f
                else -> if (step16 % 4 == 2) 0.76f else if (step16 % 2 == 1) 0.30f else 0.12f
            }
            hatHp = hpNoise - hatHp * 0.3f
            val hatEnv = exp(-tStep * (if (step16 % 4 == 2) 22.0 else 56.0)).toFloat()
            val hatBase = hatHp * hatEnv * hatAccent * (if (isBreakdown) 0.08f else 0.23f)
            val hatPan = if (step16 % 2 == 0) 0.35f else -0.35f
            val hatL = hatBase * (1f - hatPan)
            val hatR = hatBase * (1f + hatPan)

            // 4. ROLLING MONO SUB/BASS (with sidechain pump, muted during Breakdown!)
            val sidechain = if (kickActive) (1.0 - exp(-beatFrac * 7.5)).toFloat().coerceIn(0.14f, 1f) else 1f
            val bassDegree = bassPattern[step16]
            var bass = 0f
            if (bassDegree >= 0 && !isBreakdown && !isBuildup) {
                val semi = spec.scaleIntervals[bassDegree % spec.scaleIntervals.size]
                val freq = midiToHz((spec.rootMidi + semi).toFloat())
                bassPhase += 2.0 * PI * freq / SAMPLE_RATE
                if (bassPhase > 2.0 * PI) bassPhase -= 2.0 * PI
                val saw = ((bassPhase / PI) - 1.0).toFloat()
                val sub = sin(bassPhase).toFloat()
                val rawBass = sub * 0.68f + saw * 0.40f
                val cutoff = if (isDrop1 || isDrop2) 0.22f else 0.10f
                bassLp += cutoff * (rawBass - bassLp)
                val noteEnv = exp(-tStep * 8.5).toFloat()
                bass = bassLp * noteEnv * sidechain * 0.56f
            }

            // 5. WIDE STEREO CHORD PADS (anti-phase wide L/R so Stem Melody stays rich even when Vocal is muted!)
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
                // Deliberate stereo width (Mid + Side)
                padL = (p1 * 0.5f + p2 * 0.9f - p3 * 0.45f) * padGain
                padR = (p1 * 0.5f - p2 * 0.45f + p3 * 0.9f) * padGain
            }

            // 6. CENTER-PANNED FORMANT VOCAL-STYLE LEAD HOOK (active in Verse, Drop, & Breakdown — strictly Mono Center!)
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
                    // Vowel-like formant carrier around 1150 Hz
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
