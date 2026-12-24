package com.auradj.ai.model

import androidx.compose.runtime.Immutable

sealed class TrackSource {
    data class Demo(val demoId: String) : TrackSource()
    data class LocalUri(val uriString: String) : TrackSource()
}

@Immutable
data class WaveformColumn(
    val low: Float,
    val mid: Float,
    val high: Float,
    val peak: Float
)

@Immutable
data class HotCue(
    val index: Int,
    val positionMs: Long,
    val label: String,
    val colorHex: Long
)

@Immutable
data class TrackInfo(
    val id: String,
    val title: String,
    val artist: String,
    val genre: String,
    val bpm: Float,
    val camelotKey: String,
    val musicalKey: String,
    val durationMs: Long,
    val firstBeatMs: Long,
    val mixInMs: Long,
    val dropMs: Long,
    val mixOutMs: Long,
    val energy: Float, // 0.0 - 1.0
    val waveform: List<WaveformColumn>,
    val hotCues: List<HotCue>,
    val source: TrackSource,
    val isDemo: Boolean = false
)

enum class DeckId { A, B }

enum class AppMode { AUTO_DJ, PRO_DJ }

enum class BeatFxType(val label: String, val shortLabel: String) {
    NONE("Off", "OFF"),
    ECHO("Echo Out", "ECHO"),
    REVERB("Club Reverb", "REV"),
    FLANGER("Jet Flanger", "FLNG"),
    ROLL_1_4("Roll 1/4", "1/4"),
    ROLL_1_8("Roll 1/8", "1/8"),
    ROLL_1_16("Roll 1/16", "1/16"),
    VINYL_BRAKE("Vinyl Brake", "BRAKE")
}

enum class TransitionStyle(val label: String, val description: String) {
    AUTO_AI("Auto IA", "La IA elige la técnica ideal según BPM, tonalidad y energía"),
    BASS_SWAP("Bass Swap", "Mezcla club clásica: sincroniza beats e intercambia graves en el compás"),
    FILTER_SWEEP("Filter Sweep", "Barrido HPF/LPF cruzado con transición envolvente"),
    ECHO_OUT("Echo Out", "Cola de Echo 3/4 + Reverb lavando el deck saliente al entrar el nuevo"),
    DROP_CUT("Drop Cut", "Build-up con Beat Roll 1/8 + riser y corte explosivo al drop")
}

enum class AutoDjPhase(val label: String) {
    IDLE("En espera"),
    MONITORING("Monitoreando set"),
    PREPARING("Preparando siguiente track"),
    MIXING("Mezclando en vivo"),
    COOLDOWN("Estabilizando groove")
}

@Immutable
data class DeckUiState(
    val deckId: DeckId,
    val track: TrackInfo? = null,
    val isPlaying: Boolean = false,
    val isLoaded: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackRate: Float = 1.0f,
    val effectiveBpm: Float = 124.0f,
    val eqLow: Float = 0.5f,     // 0.0 (kill) .. 0.5 (flat) .. 1.0 (+6dB)
    val eqMid: Float = 0.5f,
    val eqHigh: Float = 0.5f,
    val killLow: Boolean = false,
    val killMid: Boolean = false,
    val killHigh: Boolean = false,
    val filterValue: Float = 0.0f, // -1.0 (LPF) .. 0.0 (Off) .. +1.0 (HPF)
    val channelVolume: Float = 1.0f,
    val syncEnabled: Boolean = false,
    val loopActive: Boolean = false,
    val loopBeats: Int = 4,
    val loopStartMs: Long = 0L,
    val loopEndMs: Long = 0L,
    val activeFx: BeatFxType = BeatFxType.NONE,
    val fxWet: Float = 0.55f,
    val vuLeft: Float = 0f,
    val vuRight: Float = 0f,
    val beatPhase: Float = 0f,     // 0.0 .. 1.0 within current beat
    val barBeat: Int = 0,          // 0, 1, 2, 3
    val platterAngleDeg: Float = 0f,
    val isVinylBraking: Boolean = false
)

@Immutable
data class AutoDjUiState(
    val enabled: Boolean = true,
    val phase: AutoDjPhase = AutoDjPhase.IDLE,
    val selectedStyle: TransitionStyle = TransitionStyle.AUTO_AI,
    val activeStyle: TransitionStyle = TransitionStyle.BASS_SWAP,
    val transitionBeats: Int = 16,
    val autoFxEnabled: Boolean = true,
    val harmonicSortEnabled: Boolean = true,
    val masterDeck: DeckId = DeckId.A,
    val transitionProgress: Float = 0f,
    val countdownBeats: Int = 0,
    val aiHeadline: String = "AURA AI listo para mezclar",
    val aiDetail: String = "Pulsa Iniciar Set o carga tus canciones locales (MP3/WAV/M4A)",
    val aiCoachTip: String = "Activa SYNC en ambos decks para clavar el beatmatch antes de subir el fader.",
    val aiLog: List<String> = emptyList(),
    val recommendedNextTrackId: String? = null,
    val recommendedMatchScore: Int = 0,
    val recommendedReason: String = ""
)

@Immutable
data class DjConsoleState(
    val mode: AppMode = AppMode.AUTO_DJ,
    val deckA: DeckUiState = DeckUiState(DeckId.A),
    val deckB: DeckUiState = DeckUiState(DeckId.B),
    val crossfader: Float = -1.0f, // -1.0 = Full A, 0.0 = Center, +1.0 = Full B
    val masterVolume: Float = 0.92f,
    val masterVuLeft: Float = 0f,
    val masterVuRight: Float = 0f,
    val masterBpm: Float = 124.0f,
    val autoDj: AutoDjUiState = AutoDjUiState(),
    val library: List<TrackInfo> = emptyList(),
    val queue: List<TrackInfo> = emptyList(),
    val isLoading: Boolean = false,
    val loadingMessage: String = "",
    val statusBanner: String? = null
)

/**
 * Decoded stereo 16-bit interleaved PCM audio buffer (44,100 Hz).
 */
class PcmAudioTrack(
    val info: TrackInfo,
    val pcmStereo: ShortArray, // L, R, L, R ...
    val sampleRate: Int = 44100
) {
    val totalFrames: Int get() = pcmStereo.size / 2
    val durationMs: Long get() = (totalFrames * 1000L) / sampleRate
}
