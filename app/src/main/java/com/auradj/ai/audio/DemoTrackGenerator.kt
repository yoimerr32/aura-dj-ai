package com.auradj.ai.audio

import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Generates 5 rich, structured, club-ready stereo PCM demo tracks (Tech House, Afro House,
 * Guaracha, Melodic Techno, Reggaeton) with distinct intro, build, drop, and outro phrases
 * so users can experience the Autonomous DJ engine live right on launch.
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
        val bars: Int = 28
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
            rootMidi = 45, // A2
            scaleIntervals = intArrayOf(0, 3, 5, 7, 10, 12),
            patternStyle = PatternStyle.TECH_HOUSE,
            bars = 28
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
            bars = 28
        ),
        DemoSpec(
            id = "demo_aleteo_3000",
            title = "Aleteo 3000",
            artist = "AURA AI • Club",
            genre = "Guaracha",
            bpm = 128.0f,
            camelot = "9A",
            musicalKey = "Em",
            rootMidi = 40, // E2
            scaleIntervals = intArrayOf(0, 3, 5, 7, 8, 12),
            patternStyle = PatternStyle.GUARACHA,
            bars = 28
        ),
        DemoSpec(
            id = "demo_cyber_mirage",
            title = "Cyber Mirage",
            artist = "AURA AI • Afterhours",
            genre = "Melodic Techno",
            bpm = 126.0f,
            camelot = "7A",
            musicalKey = "Dm",
            rootMidi = 38, // D2
            scaleIntervals = intArrayOf(0, 2, 3, 5, 7, 10),
            patternStyle = PatternStyle.MELODIC_TECHNO,
            bars = 28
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
            bars = 24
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
        val info = TrackInfo(
            id = spec.id,
            title = spec.title,
            artist = spec.artist,
            genre = spec.genre,
            bpm = spec.bpm,
            camelotKey = spec.camelot,
            musicalKey = spec.musicalKey,
            durationMs = ((pcm.size / 2) * 1000L) / SAMPLE_RATE,
            firstBeatMs = 0L,
            mixInMs = 0L,
            dropMs = msPerBar * 8,
            mixOutMs = msPerBar * (spec.bars - 8),
            energy = analysis.energy,
            waveform = analysis.waveform,
            hotCues = analysis.hotCues,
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

        // Deterministic fast PRNG for crisp percussion noise
        var noiseSeed = spec.id.hashCode().toLong() * 6364136223846793005L + 1442695040888963407L
        fun nextNoise(): Float {
            noiseSeed = noiseSeed * 6364136223846793005L + 1442695040888963407L
            return (((noiseSeed ushr 33).toInt() / 2147483647f) * 2f - 1f)
        }

        // Bass patterns (16th step index -> scale degree or -1 for rest)
        val bassPattern = when (spec.patternStyle) {
            PatternStyle.TECH_HOUSE -> intArrayOf(0, -1, 0, -1, -1, 0, 2, -1, 0, -1, 3, -1, -1, 2, 0, -1)
            PatternStyle.AFRO_HOUSE -> intArrayOf(0, -1, -1, 0, -1, -1, 2, -1, 0, -1, 3, -1, -1, 1, -1, 0)
            PatternStyle.GUARACHA -> intArrayOf(0, 0, -1, 0, 2, -1, 0, 3, 0, 0, -1, 2, 4, -1, 3, 0)
            PatternStyle.MELODIC_TECHNO -> intArrayOf(0, 0, 0, 0, 0, 0, 2, 2, 3, 3, 3, 3, 2, 2, 1, 1)
            PatternStyle.REGGAETON -> intArrayOf(0, -1, -1, 0, -1, -1, 0, -1, 3, -1, -1, 3, -1, -1, 2, -1)
        }

        val leadPattern = when (spec.patternStyle) {
            PatternStyle.TECH_HOUSE -> intArrayOf(-1, -1, 4, -1, -1, 3, -1, 2, -1, -1, 4, -1, 5, -1, 3, -1)
            PatternStyle.AFRO_HOUSE -> intArrayOf(0, -1, 2, -1, 3, -1, 2, 0, -1, 3, -1, 4, -1, 3, 2, -1)
            PatternStyle.GUARACHA -> intArrayOf(5, -1, 5, 4, 5, -1, 3, 4, 5, -1, 5, 3, 2, -1, 3, 4)
            PatternStyle.MELODIC_TECHNO -> intArrayOf(0, 2, 4, 5, 4, 2, 3, 5, 0, 2, 4, 5, 3, 2, 1, 2)
            PatternStyle.REGGAETON -> intArrayOf(4, -1, -1, 3, -1, 2, 3, -1, 4, -1, -1, 5, -1, 3, 2, -1)
        }

        var bassPhase = 0.0
        var leadPhase1 = 0.0
        var leadPhase2 = 0.0
        var padPhase1 = 0.0
        var padPhase2 = 0.0
        var padPhase3 = 0.0
        var bassLp = 0f
        var leadLp = 0f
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

            // Song Arrangement Structure:
            // Bars 0..3: Intro (kick + light hats + filtered bass)
            // Bars 4..7: Build-up (pads + rising filter + snare roll on bar 7)
            // Bars 8..19: Main Drop (full groove + lead hook + lush chords)
            // Bars 20..end: Outro (stripped groove ready for seamless DJ mix-out!)
            val isIntro = bar < 4
            val isBuild = bar in 4..7
            val isDrop = bar in 8..(spec.bars - 9)
            val isOutro = bar > (spec.bars - 9)

            // 1. PUNCHY KICK DRUM
            val triggerKick = when (spec.patternStyle) {
                PatternStyle.REGGAETON -> (step16 == 0 || step16 == 4 || step16 == 8 || step16 == 12)
                else -> (step16 % 4 == 0)
            }
            val kickDropFactor = if (isBuild && bar == 7 && beatInBar >= 2) 0f else 1f
            var kick = 0f
            if (triggerKick && kickDropFactor > 0f) {
                val tBeat = beatFrac * secPerBeat
                if (tBeat < 0.28) {
                    val pitchSweep = 46.0 + 135.0 * exp(-tBeat * 36.0)
                    val env = exp(-tBeat * 11.5)
                    val click = exp(-tBeat * 180.0) * 0.45
                    kick = (sin(2.0 * PI * pitchSweep * tBeat) * env + click).toFloat() * 0.78f
                }
            }

            // 2. CLAP / DEMBOW SNARE / BUILD ROLL
            val tStep = stepFrac * (secPerBeat / 4.0)
            val noise = nextNoise()
            val hpNoise = noise - prevNoise * 0.88f
            prevNoise = noise

            val triggerSnare = when (spec.patternStyle) {
                PatternStyle.REGGAETON -> (step16 == 3 || step16 == 6 || step16 == 11 || step16 == 14)
                else -> (step16 == 4 || step16 == 12)
            }
            val triggerBuildRoll = isBuild && bar == 7 && (if (beatInBar < 2) step16 % 2 == 0 else true)

            var snare = 0f
            if ((triggerSnare && !isIntro) || triggerBuildRoll) {
                val env = exp(-tStep * 28.0).toFloat()
                val body = sin(2.0 * PI * (185.0 + 90.0 * exp(-tStep * 40.0)) * tStep).toFloat() * 0.45f
                val snap = hpNoise * 0.65f
                val level = if (triggerBuildRoll) 0.25f + 0.35f * (beatInBar / 3f) else 0.42f
                snare = (body + snap) * env * level
            }

            // 3. CRISP OFFBEAT HI-HATS & SHAKERS
            val hatAccent = when (spec.patternStyle) {
                PatternStyle.AFRO_HOUSE -> if (step16 % 2 == 0) 0.35f else 0.75f
                PatternStyle.GUARACHA -> if (step16 % 4 == 2) 0.85f else 0.25f
                else -> if (step16 % 4 == 2) 0.75f else if (step16 % 2 == 1) 0.28f else 0.12f
            }
            hatHp = hpNoise - hatHp * 0.3f
            val hatEnv = exp(-tStep * (if (step16 % 4 == 2) 22.0 else 58.0)).toFloat()
            val hihat = hatHp * hatEnv * hatAccent * (if (isIntro) 0.18f else 0.24f)

            // 4. ROLLING SUB / CLUB BASSLINE (with sidechain ducking on the kick!)
            val sidechain = (1.0 - exp(-beatFrac * 7.5)).toFloat().coerceIn(0.12f, 1f)
            val bassDegree = bassPattern[step16]
            var bass = 0f
            if (bassDegree >= 0) {
                val semi = spec.scaleIntervals[bassDegree % spec.scaleIntervals.size]
                val freq = midiToHz((spec.rootMidi + semi).toFloat())
                bassPhase += 2.0 * PI * freq / SAMPLE_RATE
                if (bassPhase > 2.0 * PI) bassPhase -= 2.0 * PI
                // Rich saw + sub sine blend
                val saw = ((bassPhase / PI) - 1.0).toFloat()
                val sub = sin(bassPhase).toFloat()
                val rawBass = sub * 0.65f + saw * 0.42f
                val cutoff = when {
                    isIntro -> 0.06f
                    isBuild -> 0.08f + ((bar - 4) / 4f) * 0.18f
                    isDrop -> 0.22f
                    else -> 0.09f
                }
                bassLp += cutoff * (rawBass - bassLp)
                val noteEnv = exp(-tStep * 9.0).toFloat()
                bass = bassLp * noteEnv * sidechain * 0.56f
            }

            // 5. STEREO SUPER-CHORD PADS (Build & Drop)
            var padL = 0f
            var padR = 0f
            if (isBuild || isDrop) {
                val chordShift = if ((bar % 4) >= 2) 1.0 else 1.12246 // subtle progression lift
                padPhase1 += 2.0 * PI * chord1 * chordShift / SAMPLE_RATE
                padPhase2 += 2.0 * PI * chord2 * chordShift / SAMPLE_RATE
                padPhase3 += 2.0 * PI * chord3 * chordShift / SAMPLE_RATE
                val p1 = sin(padPhase1).toFloat()
                val p2 = sin(padPhase2 + 0.4).toFloat()
                val p3 = sin(padPhase3 + 1.1).toFloat()
                val padGain = (if (isDrop) 0.16f else 0.11f * ((bar - 3) / 4f)) * sidechain
                padL = (p1 + p2 * 0.8f + p3 * 0.5f) * padGain
                padR = (p1 + p3 * 0.8f + p2 * 0.5f) * padGain
            }

            // 6. MELODIC HOOK / GUARACHA ZAP / TECHNO ARP (Active on Drop!)
            var leadL = 0f
            var leadR = 0f
            if (isDrop) {
                val deg = leadPattern[step16]
                if (deg >= 0) {
                    val octOffset = if (spec.patternStyle == PatternStyle.GUARACHA) 24 else 12
                    val semi = spec.scaleIntervals[deg % spec.scaleIntervals.size]
                    val freq = midiToHz((spec.rootMidi + octOffset + semi).toFloat())
                    // Guaracha signature horn/zap pitch bend
                    val bend = if (spec.patternStyle == PatternStyle.GUARACHA) (1.0 + 0.12 * exp(-tStep * 32.0)) else 1.0
                    leadPhase1 += 2.0 * PI * freq * bend / SAMPLE_RATE
                    leadPhase2 += 2.0 * PI * freq * 1.006 * bend / SAMPLE_RATE
                    if (leadPhase1 > 2.0 * PI) leadPhase1 -= 2.0 * PI
                    if (leadPhase2 > 2.0 * PI) leadPhase2 -= 2.0 * PI

                    val s1 = ((leadPhase1 / PI) - 1.0).toFloat()
                    val s2 = ((leadPhase2 / PI) - 1.0).toFloat()
                    leadLp += 0.24f * ((s1 + s2) * 0.5f - leadLp)
                    val env = exp(-tStep * 13.0).toFloat()
                    val pan = sin(exactBeat * 0.7).toFloat() * 0.35f
                    val lvl = if (spec.patternStyle == PatternStyle.GUARACHA) 0.25f else 0.19f
                    leadL = leadLp * env * lvl * (1f - pan)
                    leadR = leadLp * env * lvl * (1f + pan)
                }
            }

            // Subtle intro/outro fade envelope at extreme ends (first 0.3s and last 1.5s)
            val edgeEnv = when {
                f < SAMPLE_RATE / 3 -> f.toFloat() / (SAMPLE_RATE / 3f)
                f > totalFrames - SAMPLE_RATE * 1.5 -> ((totalFrames - f) / (SAMPLE_RATE * 1.5)).toFloat().coerceAtLeast(0f)
                else -> 1f
            }

            val rawL = (kick + bass + snare * 0.92f + hihat * 1.08f + padL + leadL) * edgeEnv
            val rawR = (kick + bass + snare * 1.08f + hihat * 0.92f + padR + leadR) * edgeEnv

            val outL = tanh(rawL * 1.05f) * 0.92f
            val outR = tanh(rawR * 1.05f) * 0.92f

            out[f * 2] = (outL * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            out[f * 2 + 1] = (outR * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }

        return out
    }
}
