package com.auradj.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.auradj.ai.model.AutoDjPhase
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DeckUiState
import com.auradj.ai.model.DjConsoleState
import com.auradj.ai.model.DjPersonality
import com.auradj.ai.model.TransitionTechnique
import com.auradj.ai.ui.components.BeatPhaseLeds
import com.auradj.ai.ui.components.JogWheelPlatter
import com.auradj.ai.ui.components.ProCrossfader
import com.auradj.ai.ui.components.RgbWaveformView
import com.auradj.ai.ui.components.StemControlRow
import com.auradj.ai.ui.components.VuMeterBar
import com.auradj.ai.ui.components.formatTimeMs
import com.auradj.ai.ui.theme.AuraColors
import com.auradj.ai.viewmodel.DjViewModel

@Composable
fun AutoDjScreen(
    state: DjConsoleState,
    viewModel: DjViewModel,
    isLandscape: Boolean,
    onOpenLibrary: () -> Unit,
    onImportFiles: () -> Unit
) {
    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1.25f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AiDirectorHeroCard(state, viewModel)
                TripleDeckLiveMonitor(state, viewModel, compact = true)
                ProCrossfader(
                    value = state.crossfader,
                    isAiDriven = state.autoDj.phase == AutoDjPhase.MIXING,
                    onValueChange = { viewModel.setCrossfader(it) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(AuraColors.SurfaceCard)
                        .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(12.dp))
                        .padding(10.dp)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PersonalityAndMovesCard(state, viewModel)
                InstantFxStripCard(state, viewModel)
                UpcomingQueueCard(state, viewModel, onOpenLibrary, onImportFiles)
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AiDirectorHeroCard(state, viewModel)
            TripleDeckLiveMonitor(state, viewModel, compact = false)
            ProCrossfader(
                value = state.crossfader,
                isAiDriven = state.autoDj.phase == AutoDjPhase.MIXING,
                onValueChange = { viewModel.setCrossfader(it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AuraColors.SurfaceCard)
                    .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            )
            PersonalityAndMovesCard(state, viewModel)
            InstantFxStripCard(state, viewModel)
            UpcomingQueueCard(state, viewModel, onOpenLibrary, onImportFiles)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AiDirectorHeroCard(state: DjConsoleState, viewModel: DjViewModel) {
    val auto = state.autoDj
    val isPlayingAny = state.deckA.isPlaying || state.deckB.isPlaying
    val isMixing = auto.phase == AutoDjPhase.MIXING
    val plan = auto.currentPlan

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF1A1236), AuraColors.SurfaceCard, Color(0xFF0E1D2B))
                )
            )
            .border(
                width = if (isMixing) 1.5.dp else 1.dp,
                color = if (isMixing) AuraColors.AiViolet else AuraColors.BorderSubtle,
                shape = RoundedCornerShape(14.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isMixing -> AuraColors.AiViolet
                                isPlayingAny && auto.enabled -> AuraColors.SyncEmerald
                                else -> AuraColors.WarnAmber
                            }
                        )
                )
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = AuraColors.AiViolet, modifier = Modifier.size(16.dp))
                Text(
                    text = "AURA AI DIRECTOR • ${auto.phase.label.uppercase()}",
                    color = AuraColors.AiViolet,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.6.sp
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (auto.enabled) AuraColors.AiVioletDim else AuraColors.SurfaceElevated)
                    .clickable { viewModel.toggleAutoDj() }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (auto.enabled) "AUTO-DJ ON" else "AUTO-DJ OFF",
                    color = if (auto.enabled) Color.White else AuraColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Text(
            text = auto.aiHeadline,
            color = AuraColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        // Explain WHY and WHEN the AI is mixing!
        Text(
            text = auto.aiDetail,
            color = AuraColors.TextSecondary,
            fontSize = 11.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        if (plan != null && !isMixing && isPlayingAny) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF121829))
                    .border(0.8.dp, AuraColors.AiViolet.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SIGUIENTE JUGADA: ${plan.technique.label.uppercase()}",
                        color = AuraColors.DeckACyan,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "Entra '${plan.incomingTrackTitle}' en ${formatTimeMs(plan.triggerAtMs)}${if (plan.useBridgeDeckC) " • Puente C: ${plan.bridgeTrackTitle}" else ""}",
                        color = AuraColors.TextPrimary,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "${auto.countdownBeats}B",
                    color = AuraColors.AiViolet,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        if (isMixing) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(
                    progress = { auto.transitionProgress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = AuraColors.AiViolet,
                    trackColor = Color(0xFF1F273B)
                )
                Text(
                    text = "Rutina activa: ${auto.activeTechnique.label} • ${(auto.transitionProgress * 100).toInt()}%",
                    color = AuraColors.DeckACyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { if (isPlayingAny) viewModel.pauseAllDecks() else viewModel.startAutonomousSet() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isPlayingAny) AuraColors.SurfaceElevated else AuraColors.SyncEmerald,
                    contentColor = if (isPlayingAny) Color.White else Color.Black
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).height(42.dp)
            ) {
                Icon(if (isPlayingAny) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(5.dp))
                Text(if (isPlayingAny) "PAUSAR" else "INICIAR SET IA", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
            }

            Button(
                onClick = { viewModel.triggerMixNow() },
                colors = ButtonDefaults.buttonColors(containerColor = AuraColors.AiViolet, contentColor = Color.White),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).height(42.dp)
            ) {
                Icon(Icons.Rounded.SkipNext, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(4.dp))
                Text("MEZCLAR AHORA", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
            }
        }

        if (auto.aiLog.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0A0D16))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                auto.aiLog.take(3).forEachIndexed { idx, entry ->
                    Text(
                        text = entry,
                        color = if (idx == 0) AuraColors.TextPrimary else AuraColors.TextMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun TripleDeckLiveMonitor(
    state: DjConsoleState,
    viewModel: DjViewModel,
    compact: Boolean
) {
    val plan = state.autoDj.currentPlan
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Parallel stacked waveforms with song anatomy sections & AI Planned Mix Marker!
        RgbWaveformView(
            deck = state.deckA,
            accentColor = AuraColors.DeckACyan,
            plannedMixMs = if (plan?.outgoingDeck == DeckId.A) plan.triggerAtMs else null,
            onSeekFraction = { viewModel.seekDeckFraction(DeckId.A, it) },
            modifier = Modifier.fillMaxWidth().height(if (compact) 40.dp else 46.dp)
        )
        RgbWaveformView(
            deck = state.deckB,
            accentColor = AuraColors.DeckBCoral,
            plannedMixMs = if (plan?.outgoingDeck == DeckId.B) plan.triggerAtMs else null,
            onSeekFraction = { viewModel.seekDeckFraction(DeckId.B, it) },
            modifier = Modifier.fillMaxWidth().height(if (compact) 40.dp else 46.dp)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MiniLiveDeckWithStems(
                deck = state.deckA,
                accentColor = AuraColors.DeckACyan,
                isMaster = state.autoDj.masterDeck == DeckId.A,
                viewModel = viewModel,
                modifier = Modifier.weight(1f)
            )

            Row(
                modifier = Modifier.width(20.dp).height(136.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                VuMeterBar(level = state.masterVuLeft, modifier = Modifier.weight(1f).fillMaxHeight())
                VuMeterBar(level = state.masterVuRight, modifier = Modifier.weight(1f).fillMaxHeight())
            }

            MiniLiveDeckWithStems(
                deck = state.deckB,
                accentColor = AuraColors.DeckBCoral,
                isMaster = state.autoDj.masterDeck == DeckId.B,
                viewModel = viewModel,
                modifier = Modifier.weight(1f)
            )
        }

        // DECK C (3rd Bridge / Rhythm Loop Deck) live strip!
        val deckC = state.deckC
        val cActive = deckC.isPlaying || state.deckCVolume > 0.05f
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(if (cActive) Color(0xFF0E2922) else Color(0xFF0B0F1A))
                .border(
                    1.dp,
                    if (cActive) AuraColors.SyncEmerald else AuraColors.BorderSubtle,
                    RoundedCornerShape(9.dp)
                )
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("DECK C • PUENTE 3-DECK", color = AuraColors.SyncEmerald, fontSize = 9.5.sp, fontWeight = FontWeight.Black)
                    if (deckC.loopActive) {
                        Text("LOOP ${deckC.loopBeats}B", color = AuraColors.WarnAmber, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                    }
                    if (deckC.stemVocal < 0.25f) {
                        Text("SIN VOZ", color = AuraColors.AiViolet, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Text(
                    text = deckC.track?.title ?: "Listo para ritmo puente",
                    color = if (cActive) Color.White else AuraColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${(state.deckCVolume * 100).toInt()}%",
                    color = AuraColors.SyncEmerald,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (deckC.isPlaying) AuraColors.SyncEmerald else AuraColors.SurfaceElevated)
                        .clickable { viewModel.togglePlay(DeckId.C) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (deckC.isPlaying) "ON" else "PLAY C",
                        color = if (deckC.isPlaying) Color.Black else AuraColors.TextSecondary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniLiveDeckWithStems(
    deck: DeckUiState,
    accentColor: Color,
    isMaster: Boolean,
    viewModel: DjViewModel,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0C101A))
            .border(
                width = if (deck.isPlaying) 1.dp else 0.7.dp,
                color = if (deck.isPlaying) accentColor.copy(alpha = 0.65f) else AuraColors.BorderSubtle,
                shape = RoundedCornerShape(10.dp)
            )
            .padding(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("DECK ${deck.deckId.name}", color = accentColor, fontSize = 10.sp, fontWeight = FontWeight.Black)
            if (isMaster) {
                Text("MASTER", color = AuraColors.SyncEmerald, fontSize = 8.sp, fontWeight = FontWeight.ExtraBold)
            } else if (deck.syncEnabled) {
                Text("SYNC", color = AuraColors.AiViolet, fontSize = 8.sp, fontWeight = FontWeight.ExtraBold)
            }
        }

        JogWheelPlatter(
            deck = deck,
            accentColor = accentColor,
            sizeDp = 82.dp,
            onNudge = { viewModel.setJogNudge(deck.deckId, it) },
            onTogglePlay = { viewModel.togglePlay(deck.deckId) }
        )

        Text(
            text = deck.track?.title ?: "Vacío",
            color = AuraColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        BeatPhaseLeds(barBeat = deck.barBeat, isPlaying = deck.isPlaying, accentColor = accentColor)

        // Live Interactive 3-Stem Isolation Pads (watch AI mute VOCAL or tap yourself!)
        StemControlRow(
            deck = deck,
            onToggleVocal = { viewModel.toggleStemVocal(deck.deckId) },
            onToggleMelody = { viewModel.toggleStemMelody(deck.deckId) },
            onToggleBeat = { viewModel.toggleStemBeat(deck.deckId) },
            compact = true
        )
    }
}

@Composable
private fun PersonalityAndMovesCard(state: DjConsoleState, viewModel: DjViewModel) {
    val auto = state.autoDj
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "PERSONALIDAD DEL DJ AUTÓNOMO",
            color = AuraColors.TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DjPersonality.entries.forEach { p ->
                val sel = auto.personality == p
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (sel) AuraColors.AiViolet else AuraColors.SurfaceElevated)
                        .border(1.dp, if (sel) Color.White.copy(alpha = 0.4f) else AuraColors.BorderSubtle, RoundedCornerShape(9.dp))
                        .clickable { viewModel.setPersonality(p) }
                        .padding(horizontal = 11.dp, vertical = 7.dp)
                ) {
                    Text(p.label, color = if (sel) Color.White else AuraColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Text(auto.personality.description, color = AuraColors.TextMuted, fontSize = 11.sp)

        // Direct 1-Tap Pro DJ Techniques so user can fire ANY move immediately!
        Text(
            text = "DISPARAR RUTINA PRO AHORA (1 TOQUE)",
            color = AuraColors.TextSecondary,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TransitionTechnique.entries.forEach { tech ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(AuraColors.AiVioletDim)
                        .border(1.dp, AuraColors.AiViolet.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .clickable { viewModel.triggerMixNow(tech) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(tech.shortLabel, color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Pro AI toggles: 3 Decks Bridge, Auto-Stems, Auto-FX
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TogglePill("3 Decks", auto.allowTripleDeck, AuraColors.SyncEmerald) { viewModel.setAllowTripleDeck(it) }
            TogglePill("Auto-Stems", auto.autoStemsEnabled, AuraColors.AiViolet) { viewModel.setAutoStemsEnabled(it) }
            TogglePill("Auto-FX", auto.autoFxEnabled, AuraColors.DeckACyan) { viewModel.setAutoFxEnabled(it) }
        }
    }
}

@Composable
private fun TogglePill(label: String, checked: Boolean, color: Color, onToggle: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (checked) color.copy(alpha = 0.16f) else AuraColors.SurfaceElevated)
            .border(1.dp, if (checked) color.copy(alpha = 0.7f) else AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
            .clickable { onToggle(!checked) }
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (checked) color else AuraColors.TextMuted)
        )
        Text(label, color = if (checked) Color.White else AuraColors.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun InstantFxStripCard(state: DjConsoleState, viewModel: DjViewModel) {
    val activeDeckId = state.autoDj.masterDeck
    val activeDeck = if (activeDeckId == DeckId.A) state.deckA else state.deckB
    val pads = listOf(
        BeatFxType.ECHO_SLAM,
        BeatFxType.BACKSPIN,
        BeatFxType.ECHO,
        BeatFxType.TRANCE_GATE,
        BeatFxType.NOISE_RISER,
        BeatFxType.ROLL_1_8,
        BeatFxType.REVERB
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = AuraColors.WarnAmber, modifier = Modifier.size(16.dp))
                Text(
                    text = "EFECTOS PRO EN VIVO (DECK ${activeDeckId.name})",
                    color = AuraColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (activeDeck.activeFx != BeatFxType.NONE) {
                Text(
                    text = "APAGAR FX",
                    color = AuraColors.PeakRed,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { viewModel.setBeatFx(activeDeckId, activeDeck.activeFx) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            pads.forEach { fx ->
                val isOn = activeDeck.activeFx == fx
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isOn) AuraColors.AiViolet else AuraColors.SurfaceElevated)
                        .border(1.dp, if (isOn) Color.White.copy(alpha = 0.5f) else AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
                        .clickable { viewModel.setBeatFx(activeDeckId, fx) }
                        .padding(horizontal = 11.dp)
                ) {
                    Text(fx.shortLabel, color = if (isOn) Color.White else AuraColors.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                }
            }
        }
    }
}

@Composable
private fun UpcomingQueueCard(
    state: DjConsoleState,
    viewModel: DjViewModel,
    onOpenLibrary: () -> Unit,
    onImportFiles: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("COLA DEL SET (${state.queue.size})", color = AuraColors.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(AuraColors.SurfaceElevated)
                        .clickable { viewModel.sortQueueHarmonically() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Rounded.Shuffle, contentDescription = null, tint = AuraColors.SyncEmerald, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Orden IA", color = AuraColors.SyncEmerald, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(AuraColors.DeckACyanDim)
                        .clickable { onImportFiles() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = AuraColors.DeckACyan, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("+ MP3", color = AuraColors.DeckACyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(AuraColors.AiVioletDim)
                        .clickable { onOpenLibrary() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = AuraColors.AiViolet, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Biblioteca", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        state.queue.take(5).forEachIndexed { index, track ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0C101A))
                    .clickable { viewModel.addToQueue(track) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${index + 1}. ${track.title}",
                        color = if (index == 0) AuraColors.DeckACyan else AuraColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${track.artist} • ${track.genre}",
                        color = AuraColors.TextMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("%.0f BPM".format(track.bpm), color = AuraColors.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(AuraColors.SurfaceElevated)
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text(track.camelotKey, color = AuraColors.AiViolet, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
