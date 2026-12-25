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
    val peak: Float,
    val vocalPresence: Float = 0f
)

@Immutable
data class HotCue(
    val index: Int,
    val positionMs: Long,
    val label: String,
    val colorHex: Long
)

enum class SectionType(val label: String, val colorHex: Long) {
    INTRO("INTRO", 0xFF0EA5E9),
    VERSE_VOCAL("VOCAL", 0xFFA855F7),
    BUILDUP("BUILD", 0xFFF59E0B),
    DROP("DROP", 0xFFFF5E3A),
    BREAKDOWN("CALMITA", 0xFF38BDF8),
    GROOVE("GROOVE", 0xFF10B981),
    OUTRO("OUTRO", 0xFF64748B)
}

@Immutable
data class SongSection(
    val type: SectionType,
    val startMs: Long,
    val endMs: Long,
    val energy: Float,
    val vocalDensity: Float,
    val bassDensity: Float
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
    val breakdownMs: Long,
    val grooveLoopMs: Long,
    val mixOutMs: Long,
    val energy: Float,
    val vocalScore: Float,
    val sections: List<SongSection>,
    val waveform: List<WaveformColumn>,
    val hotCues: List<HotCue>,
    val source: TrackSource,
    val isDemo: Boolean = false
)

enum class DeckId { A, B, C }

enum class AppMode { AUTO_DJ, PRO_DJ }

enum class BeatFxType(val label: String, val shortLabel: String) {
    NONE("Off", "OFF"),
    ECHO("Echo 3/4", "ECHO"),
    ECHO_SLAM("Echo Slam", "SLAM"),
    BACKSPIN("Backspin", "SPIN"),
    REVERB("Club Reverb", "REV"),
    FLANGER("Jet Flanger", "FLNG"),
    TRANCE_GATE("Beat Gate", "GATE"),
    NOISE_RISER("Noise Riser", "RISER"),
    ROLL_1_4("Roll 1/4", "1/4"),
    ROLL_1_8("Roll 1/8", "1/8"),
    ROLL_1_16("Roll 1/16", "1/16"),
    VINYL_BRAKE("Vinyl Brake", "BRAKE")
}

/**
 * High-level DJ personality / club vibe modes for the Autonomous DJ Director.
 */
enum class DjPersonality(val label: String, val description: String) {
    CLUB_PRO("Club Pro IA", "La IA analiza cada canción y combina Stems, 3 Decks, Echo Slams, Backspins y mezclas largas"),
    STEM_MASHUP("Stems & 3 Decks", "Quita y cruza voces/ritmos en vivo y usa Deck C como puente rítmico"),
    PARTY_HYPE("Fiesta / Hype", "Cambios dinámicos a mitad de canción o antes de la calmita con Echo Slam, Rolls y Backspin"),
    DEEP_SMOOTH("Deep & Suave", "Mezclas progresivas de 32 beats, Bass Swaps sedosos y puentes en la calmita")
}

/**
 * Concrete pro DJ transition routines orchestrated by the AI DJ Director.
 */
enum class TransitionTechnique(val label: String, val shortLabel: String) {
    VOCAL_STEM_MASHUP("Vocal Stem Mashup", "Vocal Swap"),
    ECHO_SLAM_DROP("Golpe en Seco (Echo Slam)", "Echo Slam"),
    TRIPLE_DECK_BRIDGE("Mezcla 3 Decks (Puente)", "3-Deck Mix"),
    BACKSPIN_DROP("Vinyl Backspin + Drop", "Backspin"),
    BREAKDOWN_GLIDE("Puente en Calmita + Glide", "Calmita"),
    HYPNOTIC_LONG_BLEND("Mezcla Progresiva 32B", "Long Blend")
}

enum class AutoDjPhase(val label: String) {
    IDLE("En espera"),
    ANALYZING_PLAN("Planeando mezcla"),
    MONITORING("Escuchando estructura"),
    PREPARING("Sincronizando Decks"),
    MIXING("Mezclando en vivo")
}

@Immutable
data class MixPlan(
    val outgoingDeck: DeckId = DeckId.A,
    val incomingDeck: DeckId = DeckId.B,
    val useBridgeDeckC: Boolean = false,
    val technique: TransitionTechnique = TransitionTechnique.VOCAL_STEM_MASHUP,
    val triggerAtMs: Long = 0L,
    val triggerReason: String = "Analizando estructura musical...",
    val targetEntryMs: Long = 0L,
    val incomingTrackTitle: String = "",
    val bridgeTrackTitle: String = "",
    val plannedBeats: Int = 16
)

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
    val currentSection: SectionType = SectionType.INTRO,
    // 3-Band Isolator EQ
    val eqLow: Float = 0.5f,
    val eqMid: Float = 0.5f,
    val eqHigh: Float = 0.5f,
    val killLow: Boolean = false,
    val killMid: Boolean = false,
    val killHigh: Boolean = false,
    // Real-time 3-Stem Isolation (0f = muted, 1f = full)
    val stemVocal: Float = 1.0f,
    val stemMelody: Float = 1.0f,
    val stemBeat: Float = 1.0f,
    // Color FX & Volume
    val filterValue: Float = 0.0f,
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
    val beatPhase: Float = 0f,
    val barBeat: Int = 0,
    val platterAngleDeg: Float = 0f,
    val isVinylBraking: Boolean = false,
    val isBackspinning: Boolean = false
)

@Immutable
data class AutoDjUiState(
    val enabled: Boolean = true,
    val phase: AutoDjPhase = AutoDjPhase.IDLE,
    val personality: DjPersonality = DjPersonality.CLUB_PRO,
    val activeTechnique: TransitionTechnique = TransitionTechnique.VOCAL_STEM_MASHUP,
    val allowTripleDeck: Boolean = true,
    val autoStemsEnabled: Boolean = true,
    val autoFxEnabled: Boolean = true,
    val harmonicSortEnabled: Boolean = true,
    val masterDeck: DeckId = DeckId.A,
    val transitionProgress: Float = 0f,
    val countdownBeats: Int = 0,
    val currentPlan: MixPlan? = null,
    val aiHeadline: String = "AURA AI Director listo",
    val aiDetail: String = "Analiza frases, voces, drops y calmitas para mezclar como un DJ profesional",
    val aiCoachTip: String = "Usa VOCAL/BEAT en cada deck para aislar voces y hacer mashups en vivo.",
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
    val deckC: DeckUiState = DeckUiState(DeckId.C),
    val crossfader: Float = -1.0f,
    val deckCVolume: Float = 0.0f,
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

class PcmAudioTrack(
    val info: TrackInfo,
    val pcmStereo: ShortArray,
    val sampleRate: Int = 44100
) {
    val totalFrames: Int get() = pcmStereo.size / 2
    val durationMs: Long get() = (totalFrames * 1000L) / sampleRate
}
