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
import com.auradj.ai.model.TransitionStyle
import com.auradj.ai.ui.components.BeatPhaseLeds
import com.auradj.ai.ui.components.JogWheelPlatter
import com.auradj.ai.ui.components.ProCrossfader
import com.auradj.ai.ui.components.RgbWaveformView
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
                AiBrainHeroCard(state, viewModel)
                DualLiveDecksSection(state, viewModel, compact = true)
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
                TransitionControlsCard(state, viewModel)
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
            AiBrainHeroCard(state, viewModel)
            DualLiveDecksSection(state, viewModel, compact = false)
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
            TransitionControlsCard(state, viewModel)
            InstantFxStripCard(state, viewModel)
            UpcomingQueueCard(state, viewModel, onOpenLibrary, onImportFiles)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AiBrainHeroCard(state: DjConsoleState, viewModel: DjViewModel) {
    val auto = state.autoDj
    val isPlayingAny = state.deckA.isPlaying || state.deckB.isPlaying
    val isMixing = auto.phase == AutoDjPhase.MIXING

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF1A1433),
                        AuraColors.SurfaceCard,
                        Color(0xFF0E1C2A)
                    )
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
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
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = AuraColors.AiViolet,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "AURA AI • ${auto.phase.label.uppercase()}",
                    color = AuraColors.AiViolet,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.8.sp
                )
            }

            // Auto-DJ ON/OFF pill
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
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
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = auto.aiDetail,
            color = AuraColors.TextSecondary,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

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
                    text = "Transición ${auto.activeStyle.label} • ${(auto.transitionProgress * 100).toInt()}%",
                    color = AuraColors.DeckACyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    if (isPlayingAny) viewModel.pauseAllDecks() else viewModel.startAutonomousSet()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isPlayingAny) AuraColors.SurfaceElevated else AuraColors.SyncEmerald,
                    contentColor = if (isPlayingAny) Color.White else Color.Black
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
            ) {
                Icon(
                    if (isPlayingAny) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (isPlayingAny) "PAUSAR SET" else "INICIAR SET IA",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }

            Button(
                onClick = { viewModel.triggerMixNow() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = AuraColors.AiViolet,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
            ) {
                Icon(
                    Icons.Rounded.SkipNext,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "MEZCLAR AHORA",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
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
                auto.aiLog.take(2).forEachIndexed { idx, entry ->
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
private fun DualLiveDecksSection(
    state: DjConsoleState,
    viewModel: DjViewModel,
    compact: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Parallel stacked RGB Waveforms (like Rekordbox/Serato!)
        RgbWaveformView(
            deck = state.deckA,
            accentColor = AuraColors.DeckACyan,
            onSeekFraction = { viewModel.seekDeckFraction(DeckId.A, it) },
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 38.dp else 44.dp)
        )
        RgbWaveformView(
            deck = state.deckB,
            accentColor = AuraColors.DeckBCoral,
            onSeekFraction = { viewModel.seekDeckFraction(DeckId.B, it) },
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 38.dp else 44.dp)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MiniLiveDeckCard(
                deck = state.deckA,
                accentColor = AuraColors.DeckACyan,
                isMaster = state.autoDj.masterDeck == DeckId.A,
                viewModel = viewModel,
                modifier = Modifier.weight(1f)
            )

            // Center live Stereo Master VU Meter
            Row(
                modifier = Modifier
                    .width(22.dp)
                    .height(112.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                VuMeterBar(level = state.masterVuLeft, modifier = Modifier.weight(1f).fillMaxHeight())
                VuMeterBar(level = state.masterVuRight, modifier = Modifier.weight(1f).fillMaxHeight())
            }

            MiniLiveDeckCard(
                deck = state.deckB,
                accentColor = AuraColors.DeckBCoral,
                isMaster = state.autoDj.masterDeck == DeckId.B,
                viewModel = viewModel,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun MiniLiveDeckCard(
    deck: DeckUiState,
    accentColor: Color,
    isMaster: Boolean,
    viewModel: DjViewModel,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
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
            Text(
                text = "DECK ${deck.deckId.name}",
                color = accentColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Black
            )
            if (isMaster) {
                Text(
                    text = "MASTER",
                    color = AuraColors.SyncEmerald,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            } else if (deck.syncEnabled) {
                Text(
                    text = "SYNC",
                    color = AuraColors.AiViolet,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }

        JogWheelPlatter(
            deck = deck,
            accentColor = accentColor,
            sizeDp = 86.dp,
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

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BeatPhaseLeds(barBeat = deck.barBeat, isPlaying = deck.isPlaying, accentColor = accentColor)
            Text(
                text = "-${formatTimeMs((deck.durationMs - deck.positionMs).coerceAtLeast(0L))}",
                color = AuraColors.TextMuted,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        // Live indicator of AI EQ/FX activity on this deck
        val fxLabel = when {
            deck.activeFx != BeatFxType.NONE -> "FX: ${deck.activeFx.shortLabel}"
            kotlin.math.abs(deck.filterValue) > 0.08f -> if (deck.filterValue > 0) "HPF ${(deck.filterValue * 100).toInt()}%" else "LPF ${(-deck.filterValue * 100).toInt()}%"
            deck.eqLow < 0.25f -> "LOW CUT"
            else -> deck.track?.genre ?: "--"
        }
        Text(
            text = fxLabel,
            color = if (deck.activeFx != BeatFxType.NONE) AuraColors.AiViolet else AuraColors.TextSecondary,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun TransitionControlsCard(state: DjConsoleState, viewModel: DjViewModel) {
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
            text = "ESTILO DE MEZCLA AUTÓNOMA",
            color = AuraColors.TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TransitionStyle.entries.forEach { style ->
                val selected = auto.selectedStyle == style
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) AuraColors.AiViolet else AuraColors.SurfaceElevated)
                        .border(
                            1.dp,
                            if (selected) Color.White.copy(alpha = 0.4f) else AuraColors.BorderSubtle,
                            RoundedCornerShape(10.dp)
                        )
                        .clickable { viewModel.setTransitionStyle(style) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = style.label,
                        color = if (selected) Color.White else AuraColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Text(
            text = auto.selectedStyle.description,
            color = AuraColors.TextMuted,
            fontSize = 11.sp
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Duración transición", color = AuraColors.TextSecondary, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(8, 16, 32).forEach { beats ->
                    val sel = auto.transitionBeats == beats
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (sel) AuraColors.DeckACyan else AuraColors.SurfaceElevated)
                            .clickable { viewModel.setTransitionBeats(beats) }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "${beats}B",
                            color = if (sel) Color.Black else AuraColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Auto-FX Club", color = AuraColors.TextPrimary, fontSize = 12.sp)
                Switch(
                    checked = auto.autoFxEnabled,
                    onCheckedChange = { viewModel.setAutoFxEnabled(it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = AuraColors.AiViolet)
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Orden Armónico", color = AuraColors.TextPrimary, fontSize = 12.sp)
                Switch(
                    checked = auto.harmonicSortEnabled,
                    onCheckedChange = { viewModel.setHarmonicSortEnabled(it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = AuraColors.SyncEmerald)
                )
            }
        }
    }
}

@Composable
private fun InstantFxStripCard(state: DjConsoleState, viewModel: DjViewModel) {
    val activeDeckId = state.autoDj.masterDeck
    val activeDeck = if (activeDeckId == DeckId.A) state.deckA else state.deckB
    val pads = listOf(
        BeatFxType.ECHO,
        BeatFxType.REVERB,
        BeatFxType.FLANGER,
        BeatFxType.ROLL_1_4,
        BeatFxType.ROLL_1_8,
        BeatFxType.VINYL_BRAKE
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
                    text = "EFECTOS EN VIVO (DECK ${activeDeckId.name})",
                    color = AuraColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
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
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            pads.forEach { fx ->
                val isOn = activeDeck.activeFx == fx
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isOn) AuraColors.AiViolet else AuraColors.SurfaceElevated)
                        .border(
                            1.dp,
                            if (isOn) Color.White.copy(alpha = 0.5f) else AuraColors.BorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { viewModel.setBeatFx(activeDeckId, fx) }
                ) {
                    Text(
                        text = fx.shortLabel,
                        color = if (isOn) Color.White else AuraColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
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
            Text(
                text = "COLA DEL AUTO-DJ (${state.queue.size})",
                color = AuraColors.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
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
                    .clickable {
                        viewModel.addToQueue(track)
                    }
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
                    Text(
                        text = "%.0f BPM".format(track.bpm),
                        color = AuraColors.TextSecondary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(AuraColors.SurfaceElevated)
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = track.camelotKey,
                            color = AuraColors.AiViolet,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
