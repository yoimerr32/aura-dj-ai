package com.auradj.ai.model

import androidx.compose.runtime.Immutable
import kotlin.math.max
import kotlin.math.min

const val ANALYSIS_ALGO_VERSION: Int = 2

sealed class TrackSource {
    data class Demo(val demoId: String) : TrackSource()
    data class LocalUri(val uriString: String) : TrackSource()
}

/**
 * Explicit lifecycle state of musical analysis for a track.
 * Tracks not in [READY] never participate in musical compatibility or transition math.
 */
enum class AnalysisState(val label: String) {
    PENDING("Pendiente"),
    ANALYZING("Analizando"),
    READY("Listo"),
    FAILED("Error")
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
    INTRO("INTRO", 0xFF38BDF8),
    VERSE_VOCAL("VOCAL", 0xFF818CF8),
    BUILDUP("BUILD", 0xFFF59E0B),
    DROP("DROP", 0xFFFB7185),
    BREAKDOWN("CALMA", 0xFF2DD4BF),
    GROOVE("GROOVE", 0xFF34D399),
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

/**
 * Structural musical highlight classification estimated from real PCM features + self-similarity.
 * Uses [UNKNOWN] honestly whenever evidence/confidence is insufficient.
 */
enum class HighlightType(val label: String, val isPrimaryHighlight: Boolean) {
    POSSIBLE_CHORUS("Posible coro", true),
    VOCAL_HOOK("Gancho vocal", true),
    INSTRUMENTAL_HOOK("Gancho instrumental", true),
    DROP("Drop principal", true),
    ENERGY_PEAK("Pico de energía", true),
    RHYTHMIC_GROOVE("Groove rítmico", false),
    BREAKDOWN("Sección calma", false),
    REPETITIVE_SECTION("Sección repetitiva", false),
    LOW_INTEREST_SECTION("Baja actividad", false),
    UNKNOWN("Sin confirmar", false)
}

@Immutable
data class MusicalHighlight(
    val startMs: Long,
    val endMs: Long,
    val highlightScore: Float,
    val repetitionScore: Float,
    val energyScore: Float,
    val vocalScore: Float,
    val noveltyScore: Float,
    val confidence: Float,
    val type: HighlightType
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/**
 * Computed musical analysis decoupled from raw file metadata.
 * Only exists when [TrackInfo.analysisState] == [AnalysisState.READY].
 */
@Immutable
data class MusicalAnalysis(
    val revision: Long,
    val bpm: Float,
    val bpmConfidence: Float,
    val camelotKey: String,
    val musicalKey: String,
    val keyConfidence: Float,
    val firstBeatMs: Long,
    val beatPhaseConfidence: Float,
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
    val analysisVersion: Int = ANALYSIS_ALGO_VERSION,
    val highlights: List<MusicalHighlight> = emptyList(),
    val noveltyCurve: List<Float> = emptyList(),
    val repetitionScoreGlobal: Float = 0f
) {
    fun vocalDensityInRange(startMs: Long, endMs: Long): Float =
        weightedSectionMetric(startMs, endMs) { it.vocalDensity } ?: vocalScore

    fun bassDensityInRange(startMs: Long, endMs: Long): Float =
        weightedSectionMetric(startMs, endMs) { it.bassDensity } ?: 0.5f

    fun energyInRange(startMs: Long, endMs: Long): Float =
        weightedSectionMetric(startMs, endMs) { it.energy } ?: energy

    private inline fun weightedSectionMetric(
        startMs: Long,
        endMs: Long,
        selector: (SongSection) -> Float
    ): Float? {
        if (sections.isEmpty() || endMs <= startMs) return null
        var weightedSum = 0.0
        var coveredMs = 0L
        for (sec in sections) {
            val ovStart = max(startMs, sec.startMs)
            val ovEnd = min(endMs, sec.endMs)
            if (ovEnd > ovStart) {
                val dur = ovEnd - ovStart
                weightedSum += selector(sec) * dur.toDouble()
                coveredMs += dur
            }
        }
        return if (coveredMs > 0L) (weightedSum / coveredMs.toDouble()).toFloat().coerceIn(0f, 1f) else null
    }
}

@Immutable
data class TrackInfo(
    val id: String,
    val title: String,
    val artist: String,
    val genre: String,
    val durationMs: Long,
    val source: TrackSource,
    val isDemo: Boolean = false,
    val analysisState: AnalysisState = AnalysisState.PENDING,
    val analysis: MusicalAnalysis? = null,
    val analysisError: String? = null,
    val folderId: String? = null,
    val fileSizeBytes: Long = 0L,
    val lastModifiedMs: Long = 0L,
    val stableKey: String = "",
    val isIndividualImport: Boolean = false
) {
    val isAnalysisReady: Boolean
        get() = analysisState == AnalysisState.READY && analysis != null

    val analysisRevision: Long
        get() = analysis?.revision ?: 0L

    val bpmOrNull: Float?
        get() = if (isAnalysisReady) analysis?.bpm else null

    val camelotKeyOrNull: String?
        get() = if (isAnalysisReady) analysis?.camelotKey else null

    val musicalKeyOrNull: String?
        get() = if (isAnalysisReady) analysis?.musicalKey else null

    val sections: List<SongSection>
        get() = if (isAnalysisReady) analysis?.sections.orEmpty() else emptyList()

    val highlights: List<MusicalHighlight>
        get() = if (isAnalysisReady) analysis?.highlights.orEmpty() else emptyList()

    val waveform: List<WaveformColumn>
        get() = if (isAnalysisReady) analysis?.waveform.orEmpty() else emptyList()

    val hotCues: List<HotCue>
        get() = if (isAnalysisReady) analysis?.hotCues.orEmpty() else emptyList()

    val mixInMsOrZero: Long
        get() = if (isAnalysisReady) (analysis?.mixInMs ?: 0L) else 0L

    val displayBpm: String
        get() = when {
            isAnalysisReady -> "%.1f".format(analysis!!.bpm)
            analysisState == AnalysisState.ANALYZING -> "..."
            analysisState == AnalysisState.FAILED -> "ERR"
            else -> "--"
        }

    val displayKey: String
        get() = when {
            isAnalysisReady -> analysis!!.camelotKey
            analysisState == AnalysisState.ANALYZING -> "..."
            analysisState == AnalysisState.FAILED -> "ERR"
            else -> "--"
        }
}

enum class FolderStatus(val label: String) {
    READY("Activa"),
    SCANNING("Explorando..."),
    PERMISSION_REVOKED("Sin permiso"),
    MISSING("No encontrada"),
    ERROR("Error")
}

@Immutable
data class MusicFolderEntry(
    val id: String,
    val treeUri: String,
    val displayName: String,
    val includeSubfolders: Boolean = true,
    val isSelected: Boolean = true,
    val trackCount: Int = 0,
    val status: FolderStatus = FolderStatus.READY,
    val lastScannedMs: Long = 0L,
    val errorMessage: String? = null
)

@Immutable
data class FolderScanProgress(
    val isScanning: Boolean = false,
    val folderName: String = "",
    val discoveredFiles: Int = 0,
    val processedFiles: Int = 0
)

enum class DeckId { A, B, C }

enum class AppMode { AUTO_DJ, PRO_DJ }

enum class BeatFxType(val label: String, val shortLabel: String) {
    NONE("Off", "OFF"),
    ECHO("Dub Echo", "ECHO"),
    ECHO_SLAM("Echo Freeze", "FREEZE"),
    PING_PONG("Ping Pong", "PING"),
    REVERB("Club Hall", "HALL"),
    SHIMMER_VERB("Air Space", "SPACE"),
    FLANGER("Jet Flanger", "FLNG"),
    PHASER("Stereo Phaser", "PHAS"),
    TRANCE_GATE("Beat Gate", "GATE"),
    NOISE_RISER("Sweep Riser", "SWEEP"),
    RADIO_BANDPASS("Radio Filter", "RADIO"),
    LOFI_CRUSH("Lo-Fi Crush", "CRUSH"),
    AUTO_PAN("Auto Pan", "PAN"),
    ROLL_1_4("Roll 1/4", "1/4"),
    ROLL_1_8("Roll 1/8", "1/8"),
    ROLL_1_16("Roll 1/16", "1/16"),
    BACKSPIN("Backspin", "SPIN"),
    VINYL_BRAKE("Tape Brake", "BRAKE")
}

/**
 * Independent musical change-frequency pacing profile (decoupled from transition aggressiveness).
 */
enum class MixPacing(
    val label: String,
    val shortLabel: String,
    val minSec: Int,
    val preferredMinSec: Int,
    val preferredMaxSec: Int,
    val maxSec: Int
) {
    TURBO("Turbo", "Turbo", 30, 35, 52, 60),
    PARTY("Fiesta", "Fiesta", 55, 65, 92, 105),
    CLUB("Discoteca", "Club", 75, 90, 130, 150),
    ADAPTIVE("Adaptativo", "Adapt.", 45, 80, 120, 180),
    RELAXED("Relajado", "Relax", 120, 140, 200, 240),
    FULL_TRACK("Completo", "Comp.", 180, 240, 360, 480),
    CUSTOM("Personalizado", "Custom", 60, 75, 125, 140)
}

/**
 * Persistent user session style preferences (Module 7).
 */
@Immutable
data class SessionStylePreferences(
    val pacing: MixPacing = MixPacing.ADAPTIVE,
    val creativity: Int = 65,
    val fxIntensity: Int = 45,
    val protectHighlights: Boolean = true,
    val avoidVocalOverlap: Boolean = true,
    val preferSmoothMixes: Boolean = true,
    val customMinSec: Int = 60,
    val customMaxSec: Int = 140,
    val harmonicFlowEnabled: Boolean = true
) {
    val safeCreativity: Int get() = creativity.coerceIn(0, 100)
    val safeFxIntensity: Int get() = fxIntensity.coerceIn(0, 100)
    val safeCustomMinSec: Int get() = customMinSec.coerceIn(20, 300)
    val safeCustomMaxSec: Int get() = customMaxSec.coerceIn(safeCustomMinSec + 10, 420)
}

enum class QuickActionType(val label: String) {
    NONE("Sin acción"),
    MIX_SOON("Mezclar pronto"),
    MIX_NOW("Mezclar ahora"),
    LET_PLAY_MORE("Dejar sonar +30s"),
    LET_FINISH("Dejar terminar"),
    AFTER_CHORUS("Después del coro")
}

@Immutable
data class ActiveQuickAction(
    val type: QuickActionType,
    val label: String,
    val trackId: String,
    val extraExtensionMs: Long = 0L,
    val noticeMessage: String? = null
)

enum class DjEnergyBias(val label: String, val subtitle: String) {
    SMOOTH("Progresivo", "Transiciones largas, limpias y atmosféricas"),
    CLUB("Club Inteligente", "Equilibrio natural: mezcla orgánica, efectos creativos y cambios precisos"),
    DYNAMIC("Dinámico", "Cortes más frecuentes, energía alta y transiciones directas")
}

enum class AuxDeckRole(val label: String) {
    STANDBY("En espera"),
    PERCUSSIVE_BRIDGE("Puente rítmico"),
    VOCAL_TEASE("Acapella tease"),
    TENSION_LOOP("Loop de tensión")
}

enum class AutoDjPhase(val label: String) {
    IDLE("En espera"),
    LISTENING("Analizando fraseo"),
    PREPARING("Preparando transición"),
    MIXING("Mezclando en vivo")
}

enum class TransitionStrategy(val label: String, val requiresBeatSync: Boolean) {
    BEATMATCHED_WEAVE("Mezcla rítmica EQ", true),
    SHORT_PHRASE_BLEND("Blend de frase corta", true),
    ECHO_OUT_SWITCH("Salida con Echo", false),
    FILTER_LOW_DENSITY_CUT("Corte filtrado en calma", false),
    IMPACT_DROP_SLAM("Corte de impacto + Drop", false),
    EMERGENCY_FADE_OUT("Salida segura de emergencia", false)
}

enum class MixRiskLevel(val label: String) {
    LOW("Bajo"),
    MEDIUM("Medio"),
    HIGH("Alto")
}

@Immutable
data class SyncDecision(
    val canSync: Boolean = false,
    val playbackRate: Float = 1.0f,
    val tempoScaleMultiplier: Float = 1.0f,
    val semitoneShift: Float = 0.0f,
    val effectiveTargetBpm: Float = 0.0f,
    val bpmDeltaAbsolute: Float = 0.0f,
    val reason: String = "Sin datos de BPM"
)

@Immutable
data class ComposedMixPlan(
    val planGeneration: Long = 0L,
    val outgoingDeck: DeckId = DeckId.A,
    val incomingDeck: DeckId = DeckId.B,
    val outgoingTrackId: String = "",
    val outgoingAnalysisRevision: Long = 0L,
    val outgoingEffectiveBpm: Float? = null,
    val incomingTrackId: String = "",
    val incomingTrackTitle: String = "",
    val incomingAnalysisRevision: Long = 0L,
    val incomingBaseBpm: Float? = null,
    val triggerAtMs: Long = 0L,
    val targetDropInMs: Long = 0L,
    val incomingEntryMs: Long = 0L,
    val durationBeats: Int = 16,
    val plannedDurationMs: Long = 8000L,
    val strategy: TransitionStrategy = TransitionStrategy.ECHO_OUT_SWITCH,
    val riskLevel: MixRiskLevel = MixRiskLevel.LOW,
    val syncDecision: SyncDecision = SyncDecision(),
    val energyBiasSnapshot: DjEnergyBias = DjEnergyBias.CLUB,
    val harmonicFlowSnapshot: Boolean = true,
    val sessionStyleSnapshot: SessionStylePreferences = SessionStylePreferences(),
    val prepFx: BeatFxType = BeatFxType.NONE,
    val exitFx: BeatFxType = BeatFxType.ECHO,
    val handoffMode: String = "Salida con Echo",
    val opportunityLabel: String = "",
    val selectionReason: String = "",
    val playedAtPlanTimeMs: Long = 0L,
    val targetPlayedDurationMs: Long = 90_000L,
    val extendedReason: String? = null,
    val extensionCount: Int = 0,
    val auxRole: AuxDeckRole = AuxDeckRole.STANDBY,
    val auxTrackId: String? = null,
    val auxTrackTitle: String = "",
    val auxAnalysisRevision: Long = 0L,
    val useStemVocalDuck: Boolean = false,
    val useTempoGlide: Boolean = false,
    val useDryImpactCut: Boolean = false,
    val useBackspinExit: Boolean = false,
    val useTeaseStabs: Boolean = false,
    val summaryLine: String = "Escuchando pista actual...",
    val rationale: String = ""
)

@Immutable
data class AnalysisProgressState(
    val isActive: Boolean = false,
    val analyzingCount: Int = 0,
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val currentTrackTitle: String = ""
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
    val effectiveBpm: Float? = null,
    val currentSection: SectionType? = null,
    val eqLow: Float = 0.5f,
    val eqMid: Float = 0.5f,
    val eqHigh: Float = 0.5f,
    val killLow: Boolean = false,
    val killMid: Boolean = false,
    val killHigh: Boolean = false,
    val stemVocal: Float = 1.0f,
    val stemMelody: Float = 1.0f,
    val stemBeat: Float = 1.0f,
    val filterValue: Float = 0.0f,
    val channelVolume: Float = 1.0f,
    val syncEnabled: Boolean = false,
    val loopActive: Boolean = false,
    val loopBeats: Int = 4,
    val loopStartMs: Long = 0L,
    val loopEndMs: Long = 0L,
    val activeFx: BeatFxType = BeatFxType.NONE,
    val fxWet: Float = 0.50f,
    val vuLeft: Float = 0f,
    val vuRight: Float = 0f,
    val beatPhase: Float = 0f,
    val barBeat: Int = 0,
    val platterAngleDeg: Float = 0f,
    val isVinylBraking: Boolean = false,
    val isBackspinning: Boolean = false
) {
    val displayEffectiveBpm: String
        get() = effectiveBpm?.let { "%.1f".format(it) } ?: "--"
}

@Immutable
data class AutoDjUiState(
    val enabled: Boolean = true,
    val phase: AutoDjPhase = AutoDjPhase.IDLE,
    val energyBias: DjEnergyBias = DjEnergyBias.CLUB,
    val sessionStyle: SessionStylePreferences = SessionStylePreferences(),
    val auxRole: AuxDeckRole = AuxDeckRole.STANDBY,
    val harmonicFlowEnabled: Boolean = true,
    val masterDeck: DeckId = DeckId.A,
    val transitionProgress: Float = 0f,
    val countdownBeats: Int = 0,
    val activePlayedMs: Long = 0L,
    val estimatedSecondsToMix: Int = 0,
    val incomingPrepStatus: String = "En espera",
    val activeQuickAction: ActiveQuickAction? = null,
    val currentPlan: ComposedMixPlan? = null,
    val aiHeadline: String = "AURA AI en espera",
    val aiDetail: String = "Selecciona una carpeta de música o inicia sesión para que la IA tome la cabina",
    val aiCoachTip: String = "Ajusta el estilo de sesión o deja que AURA AI adapte el ritmo.",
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
    val masterBpm: Float? = null,
    val autoDj: AutoDjUiState = AutoDjUiState(),
    val analysisProgress: AnalysisProgressState = AnalysisProgressState(),
    val folderScanProgress: FolderScanProgress = FolderScanProgress(),
    val folders: List<MusicFolderEntry> = emptyList(),
    val activeSourceSummary: String = "Sin música cargada",
    val userLibrary: List<TrackInfo> = emptyList(),
    val demoLibrary: List<TrackInfo> = emptyList(),
    val queue: List<TrackInfo> = emptyList(),
    val includeDemosInAutoDj: Boolean = false,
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
    val sizeBytes: Long get() = pcmStereo.size.toLong() * 2L
}
