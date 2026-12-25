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
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.auradj.ai.model.AutoDjPhase
import com.auradj.ai.model.AuxDeckRole
import com.auradj.ai.model.BeatFxType
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DeckUiState
import com.auradj.ai.model.DjConsoleState
import com.auradj.ai.model.DjEnergyBias
import com.auradj.ai.model.MixPacing
import com.auradj.ai.model.QuickActionType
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
    onAddFolder: () -> Unit,
    onImportFiles: () -> Unit,
    onScanDevice: () -> Unit
) {
    val hasAnyLoaded = state.deckA.isLoaded || state.deckB.isLoaded

    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1.25f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!hasAnyLoaded && state.userLibrary.isEmpty()) {
                    StudioEmptyMusicCard(onAddFolder, onImportFiles, onScanDevice) { viewModel.loadDemoSession() }
                }
                StudioDirectorCard(state, viewModel)
                DualDeckStageCard(state, viewModel, compact = true)
                CrossfaderStudioCard(state, viewModel)
            }

            Column(
                modifier = Modifier
                    .weight(0.95f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SessionStyleCard(state, viewModel)
                StudioQueueCard(state, viewModel, onOpenLibrary, onAddFolder)
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!hasAnyLoaded && state.userLibrary.isEmpty()) {
                StudioEmptyMusicCard(onAddFolder, onImportFiles, onScanDevice) { viewModel.loadDemoSession() }
            }
            StudioDirectorCard(state, viewModel)
            DualDeckStageCard(state, viewModel, compact = false)
            CrossfaderStudioCard(state, viewModel)
            SessionStyleCard(state, viewModel)
            StudioQueueCard(state, viewModel, onOpenLibrary, onAddFolder)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StudioEmptyMusicCard(
    onAddFolder: () -> Unit,
    onImportFiles: () -> Unit,
    onScanDevice: () -> Unit,
    onTryDemos: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderActive, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Album, contentDescription = null, tint = AuraColors.DeckACyan, modifier = Modifier.size(20.dp))
            Text("Carga tu biblioteca musical", color = AuraColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(
            text = "Selecciona carpetas completas de música o importa canciones en MP3, WAV, M4A o FLAC. AURA AI analizará cada tema y mezclará exclusivamente con tu música.",
            color = AuraColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        Button(
            onClick = onAddFolder,
            colors = ButtonDefaults.buttonColors(containerColor = AuraColors.DeckACyan, contentColor = Color.Black),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().height(40.dp)
        ) {
            Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Seleccionar carpeta de música", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onImportFiles,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(38.dp)
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = AuraColors.TextPrimary, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("Archivos", color = AuraColors.TextPrimary, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
            }
            OutlinedButton(
                onClick = onScanDevice,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(38.dp)
            ) {
                Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, tint = AuraColors.TextPrimary, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("Escanear celular", color = AuraColors.TextPrimary, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
            }
        }
        Text(
            text = "O cargar pistas de prueba internas para testear el motor",
            color = AuraColors.TextMuted,
            fontSize = 11.sp,
            modifier = Modifier.clickable(onClick = onTryDemos).padding(top = 2.dp)
        )
    }
}

@Composable
private fun StudioDirectorCard(state: DjConsoleState, viewModel: DjViewModel) {
    val auto = state.autoDj
    val isPlayingAny = state.deckA.isPlaying || state.deckB.isPlaying
    val isMixing = auto.phase == AutoDjPhase.MIXING
    val plan = auto.currentPlan

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AuraColors.SurfaceCard)
            .border(
                width = 1.dp,
                color = if (isMixing) AuraColors.AiViolet.copy(alpha = 0.7f) else AuraColors.BorderSubtle,
                shape = RoundedCornerShape(12.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header row: status LED + phase + Auto switch
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isMixing -> AuraColors.AiViolet
                                isPlayingAny && auto.enabled -> AuraColors.SyncEmerald
                                else -> AuraColors.TextMuted
                            }
                        )
                )
                Text(
                    text = "AURA DIRECTOR  •  ${auto.phase.label.uppercase()}",
                    color = AuraColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (auto.enabled) AuraColors.AiVioletDim else AuraColors.SurfaceElevated)
                    .border(
                        1.dp,
                        if (auto.enabled) AuraColors.AiViolet.copy(alpha = 0.5f) else AuraColors.BorderSubtle,
                        RoundedCornerShape(6.dp)
                    )
                    .clickable { viewModel.toggleAutoDj() }
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = if (auto.enabled) AuraColors.AiViolet else AuraColors.TextMuted,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = if (auto.enabled) "AUTO ON" else "AUTO OFF",
                    color = if (auto.enabled) AuraColors.TextPrimary else AuraColors.TextMuted,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp
                )
            }
        }

        // Main OLED Headline & AI Rationale
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = auto.aiHeadline,
                color = AuraColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = auto.aiDetail,
                color = AuraColors.TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Subtle live progress or upcoming countdown bar
        if (isMixing) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(
                    progress = { auto.transitionProgress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    color = AuraColors.AiViolet,
                    trackColor = AuraColors.SurfaceElevated
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = plan?.handoffMode ?: "Mezcla en curso",
                        color = AuraColors.AiViolet,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "${(auto.transitionProgress * 100).toInt()}%",
                        color = AuraColors.TextSecondary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        } else if (plan != null && isPlayingAny) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0xFF0C0E14))
                    .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(7.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Siguiente: ${plan.incomingTrackTitle}",
                        color = AuraColors.TextPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "En ${auto.estimatedSecondsToMix}s",
                        color = AuraColors.AiViolet,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Escuchado ${formatTimeMs(auto.activePlayedMs)} • ${plan.handoffMode}",
                        color = AuraColors.TextSecondary,
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = auto.incomingPrepStatus,
                        color = AuraColors.SyncEmerald,
                        fontSize = 9.5.sp,
                        maxLines = 1
                    )
                }
                if (plan.opportunityLabel.isNotBlank()) {
                    Text(
                        text = "Oportunidad: ${plan.opportunityLabel}" +
                            (if (plan.auxRole != AuxDeckRole.STANDBY) " • Aux C: ${plan.auxRole.label}" else ""),
                        color = AuraColors.TextMuted,
                        fontSize = 9.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Active Quick Action pill with Cancel button
        auto.activeQuickAction?.let { qa ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(7.dp))
                    .background(AuraColors.AiVioletDim)
                    .border(1.dp, AuraColors.AiViolet.copy(alpha = 0.55f), RoundedCornerShape(7.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(qa.label, color = AuraColors.TextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                    qa.noticeMessage?.let { note ->
                        Text(note, color = AuraColors.TextSecondary, fontSize = 9.5.sp, maxLines = 2)
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color(0xFF151822))
                        .clickable { viewModel.cancelQuickAction() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null, tint = AuraColors.TextSecondary, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Cancelar", color = AuraColors.TextSecondary, fontSize = 9.5.sp)
                }
            }
        }

        // Clean Primary Transport Controls
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { if (isPlayingAny) viewModel.pauseAllDecks() else viewModel.startAutonomousSet() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isPlayingAny) AuraColors.SurfaceElevated else AuraColors.SyncEmerald,
                    contentColor = if (isPlayingAny) AuraColors.TextPrimary else Color.Black
                ),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(42.dp)
            ) {
                Icon(if (isPlayingAny) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (isPlayingAny) "Pausar" else "Iniciar Sesión", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }

            Button(
                onClick = { viewModel.triggerQuickAction(QuickActionType.MIX_NOW) },
                colors = ButtonDefaults.buttonColors(containerColor = AuraColors.AiVioletDim, contentColor = AuraColors.TextPrimary),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .border(1.dp, AuraColors.AiViolet.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
            ) {
                Icon(Icons.Rounded.SkipNext, contentDescription = null, tint = AuraColors.AiViolet, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(5.dp))
                Text("Mezclar Ahora", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        // Quick Actions Strip (Module 7)
        if (isPlayingAny && !isMixing) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                QuickActionChip("Mezclar pronto", auto.activeQuickAction?.type == QuickActionType.MIX_SOON) {
                    viewModel.triggerQuickAction(QuickActionType.MIX_SOON)
                }
                QuickActionChip("Después del coro", auto.activeQuickAction?.type == QuickActionType.AFTER_CHORUS) {
                    viewModel.triggerQuickAction(QuickActionType.AFTER_CHORUS)
                }
                QuickActionChip("Dejar +30s", auto.activeQuickAction?.type == QuickActionType.LET_PLAY_MORE) {
                    viewModel.triggerQuickAction(QuickActionType.LET_PLAY_MORE)
                }
                QuickActionChip("Dejar terminar", auto.activeQuickAction?.type == QuickActionType.LET_FINISH) {
                    viewModel.triggerQuickAction(QuickActionType.LET_FINISH)
                }
            }
        }
    }
}

@Composable
private fun DualDeckStageCard(
    state: DjConsoleState,
    viewModel: DjViewModel,
    compact: Boolean
) {
    val plan = state.autoDj.currentPlan
    val auxActive = state.deckC.isPlaying || state.deckCVolume > 0.04f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Parallel Precision Waveforms
        RgbWaveformView(
            deck = state.deckA,
            accentColor = AuraColors.DeckACyan,
            plannedMixMs = if (plan?.outgoingDeck == DeckId.A) plan.triggerAtMs else null,
            onSeekFraction = { viewModel.seekDeckFraction(DeckId.A, it) },
            modifier = Modifier.fillMaxWidth().height(if (compact) 38.dp else 44.dp)
        )
        RgbWaveformView(
            deck = state.deckB,
            accentColor = AuraColors.DeckBCoral,
            plannedMixMs = if (plan?.outgoingDeck == DeckId.B) plan.triggerAtMs else null,
            onSeekFraction = { viewModel.seekDeckFraction(DeckId.B, it) },
            modifier = Modifier.fillMaxWidth().height(if (compact) 38.dp else 44.dp)
        )

        // Side-by-side Hardware Decks + Center Stereo Master VU
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StudioMiniDeck(
                deck = state.deckA,
                accentColor = AuraColors.DeckACyan,
                isMaster = state.autoDj.masterDeck == DeckId.A,
                viewModel = viewModel,
                modifier = Modifier.weight(1f)
            )

            Row(
                modifier = Modifier.width(16.dp).height(132.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                VuMeterBar(level = state.masterVuLeft, modifier = Modifier.weight(1f).fillMaxHeight())
                VuMeterBar(level = state.masterVuRight, modifier = Modifier.weight(1f).fillMaxHeight())
            }

            StudioMiniDeck(
                deck = state.deckB,
                accentColor = AuraColors.DeckBCoral,
                isMaster = state.autoDj.masterDeck == DeckId.B,
                viewModel = viewModel,
                modifier = Modifier.weight(1f)
            )
        }

        // Auxiliary Deck C only expands prominently when active (otherwise stays quiet & unobtrusive)
        if (auxActive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(AuraColors.AuxTealDim)
                    .border(1.dp, AuraColors.AuxTeal.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Layers, contentDescription = null, tint = AuraColors.AuxTeal, modifier = Modifier.size(15.dp))
                    Column {
                        Text(
                            text = "AUX C • ${state.autoDj.auxRole.label.uppercase()}",
                            color = AuraColors.AuxTeal,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        )
                        Text(
                            text = state.deckC.track?.title ?: "",
                            color = AuraColors.TextPrimary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    text = "${(state.deckCVolume * 100).toInt()}%",
                    color = AuraColors.AuxTeal,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun StudioMiniDeck(
    deck: DeckUiState,
    accentColor: Color,
    isMaster: Boolean,
    viewModel: DjViewModel,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(Color(0xFF0C0E14))
            .border(
                width = 1.dp,
                color = if (deck.isPlaying) accentColor.copy(alpha = 0.45f) else AuraColors.BorderSubtle,
                shape = RoundedCornerShape(9.dp)
            )
            .padding(9.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("DECK ${deck.deckId.name}", color = accentColor, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
            Text(
                text = when {
                    isMaster -> "MASTER"
                    deck.syncEnabled -> "SYNC"
                    deck.activeFx != BeatFxType.NONE -> deck.activeFx.shortLabel
                    else -> deck.currentSection?.label ?: deck.track?.analysisState?.label ?: "--"
                },
                color = if (isMaster) AuraColors.SyncEmerald else AuraColors.TextMuted,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace
            )
        }

        JogWheelPlatter(
            deck = deck,
            accentColor = accentColor,
            sizeDp = 86.dp,
            onNudge = { viewModel.setJogNudge(deck.deckId, it) },
            onTogglePlay = { viewModel.togglePlay(deck.deckId) }
        )

        Text(
            text = deck.track?.title ?: "Sin pista",
            color = AuraColors.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        BeatPhaseLeds(barBeat = deck.barBeat, isPlaying = deck.isPlaying, accentColor = accentColor)

        StemControlRow(
            deck = deck,
            onToggleVocal = { viewModel.toggleStemVocal(deck.deckId) },
            onToggleMelody = { viewModel.toggleStemMelody(deck.deckId) },
            onToggleBeat = { viewModel.toggleStemBeat(deck.deckId) }
        )
    }
}

@Composable
private fun CrossfaderStudioCard(state: DjConsoleState, viewModel: DjViewModel) {
    ProCrossfader(
        value = state.crossfader,
        isAiDriven = state.autoDj.phase == AutoDjPhase.MIXING,
        onValueChange = { viewModel.setCrossfader(it) },
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    )
}

@Composable
private fun QuickActionChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) AuraColors.AiVioletDim else Color(0xFF0C0E14))
            .border(1.dp, if (active) AuraColors.AiViolet else AuraColors.BorderSubtle, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (active) AuraColors.TextPrimary else AuraColors.TextSecondary,
            fontSize = 10.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

@Composable
private fun SessionStyleCard(state: DjConsoleState, viewModel: DjViewModel) {
    val style = state.autoDj.sessionStyle
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("ESTILO DE SESIÓN", color = AuraColors.TextSecondary, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            Text(
                text = if (style.harmonicFlowEnabled) "Armonía Camelot ON" else "Orden libre",
                color = if (style.harmonicFlowEnabled) AuraColors.SyncEmerald else AuraColors.TextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.clickable { viewModel.setHarmonicFlowEnabled(!style.harmonicFlowEnabled) }
            )
        }

        // 1. Frecuencia de cambios (7 pacing modes)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Frecuencia de cambios", color = AuraColors.TextMuted, fontSize = 10.sp)
                val rangeText = when (style.pacing) {
                    MixPacing.FULL_TRACK -> "Casi completa"
                    MixPacing.CUSTOM -> "${style.safeCustomMinSec}–${style.safeCustomMaxSec}s"
                    else -> "${style.pacing.minSec}–${style.pacing.maxSec}s"
                }
                Text("${style.pacing.label} ($rangeText)", color = AuraColors.DeckACyan, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                MixPacing.entries.forEach { pacing ->
                    val sel = style.pacing == pacing
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (sel) AuraColors.SurfaceElevated else Color(0xFF0C0E14))
                            .border(1.dp, if (sel) AuraColors.DeckACyan else AuraColors.BorderSubtle, RoundedCornerShape(6.dp))
                            .clickable { viewModel.updateSessionStyle { it.copy(pacing = pacing) } }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = pacing.shortLabel,
                            color = if (sel) AuraColors.TextPrimary else AuraColors.TextMuted,
                            fontSize = 10.sp,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        if (style.pacing == MixPacing.CUSTOM) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CompactStyleSlider(
                    label = "Mín",
                    valueText = "${style.safeCustomMinSec}s",
                    value = style.safeCustomMinSec.toFloat(),
                    range = 20f..240f,
                    accent = AuraColors.DeckACyan,
                    onValueChange = { v ->
                        val minS = v.toInt()
                        viewModel.updateSessionStyle { it.copy(customMinSec = minS, customMaxSec = maxOf(it.customMaxSec, minS + 15)) }
                    },
                    modifier = Modifier.weight(1f)
                )
                CompactStyleSlider(
                    label = "Máx",
                    valueText = "${style.safeCustomMaxSec}s",
                    value = style.safeCustomMaxSec.toFloat(),
                    range = 40f..360f,
                    accent = AuraColors.DeckACyan,
                    onValueChange = { v ->
                        val maxS = v.toInt()
                        viewModel.updateSessionStyle { it.copy(customMaxSec = maxS, customMinSec = minOf(it.customMinSec, maxS - 15)) }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 2 & 3. Creatividad (0..100) + Intensidad de efectos (0..100)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CompactStyleSlider(
                label = "Creatividad",
                valueText = "${style.safeCreativity}",
                value = style.safeCreativity.toFloat(),
                range = 0f..100f,
                accent = AuraColors.AiViolet,
                onValueChange = { v -> viewModel.updateSessionStyle { it.copy(creativity = v.toInt()) } },
                modifier = Modifier.weight(1f)
            )
            CompactStyleSlider(
                label = "Efectos",
                valueText = "${style.safeFxIntensity}",
                value = style.safeFxIntensity.toFloat(),
                range = 0f..100f,
                accent = AuraColors.DeckBCoral,
                onValueChange = { v -> viewModel.updateSessionStyle { it.copy(fxIntensity = v.toInt()) } },
                modifier = Modifier.weight(1f)
            )
        }

        // 3 Musical Protection Toggles
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StyleToggleChip("Proteger destacados", style.protectHighlights) {
                viewModel.updateSessionStyle { it.copy(protectHighlights = !it.protectHighlights) }
            }
            StyleToggleChip("Evitar voces", style.avoidVocalOverlap) {
                viewModel.updateSessionStyle { it.copy(avoidVocalOverlap = !it.avoidVocalOverlap) }
            }
            StyleToggleChip("Mezclas suaves", style.preferSmoothMixes) {
                viewModel.updateSessionStyle { it.copy(preferSmoothMixes = !it.preferSmoothMixes) }
            }
        }
    }
}

@Composable
private fun CompactStyleSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = AuraColors.TextMuted, fontSize = 9.5.sp)
            Text(valueText, color = accent, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = AuraColors.SurfaceElevated
            ),
            modifier = Modifier.height(26.dp)
        )
    }
}

@Composable
private fun StyleToggleChip(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (enabled) AuraColors.SyncEmerald.copy(alpha = 0.14f) else Color(0xFF0C0E14))
            .border(1.dp, if (enabled) AuraColors.SyncEmerald.copy(alpha = 0.55f) else AuraColors.BorderSubtle, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (enabled) AuraColors.SyncEmerald else AuraColors.TextMuted,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun StudioQueueCard(
    state: DjConsoleState,
    viewModel: DjViewModel,
    onOpenLibrary: () -> Unit,
    onAddFolder: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "PRÓXIMAS EN CABINA (${state.queue.size})",
                    color = AuraColors.TextSecondary,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
                Text(
                    text = state.activeSourceSummary,
                    color = AuraColors.TextMuted,
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SmallStudioAction(Icons.Rounded.Shuffle, "Ordenar", AuraColors.TextSecondary) { viewModel.sortQueueHarmonically() }
                SmallStudioAction(Icons.Rounded.CreateNewFolder, "Carpeta", AuraColors.DeckACyan, onAddFolder)
                SmallStudioAction(Icons.Rounded.LibraryMusic, "Biblioteca", AuraColors.TextPrimary, onOpenLibrary)
            }
        }

        if (state.queue.isEmpty()) {
            Text(
                text = "Tu cola está vacía. Importa canciones desde tu celular para empezar.",
                color = AuraColors.TextMuted,
                fontSize = 11.5.sp,
                modifier = Modifier.padding(vertical = 6.dp)
            )
        } else {
            state.queue.take(5).forEachIndexed { idx, track ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xFF0C0E14))
                        .clickable { viewModel.addToQueue(track) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            color = if (idx == 0) AuraColors.DeckACyan else AuraColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = track.artist,
                            color = AuraColors.TextMuted,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(track.displayBpm, color = AuraColors.TextSecondary, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                        Text(track.displayKey, color = AuraColors.AiViolet, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallStudioAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(AuraColors.SurfaceElevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(12.dp))
        Text(label, color = tint, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
}
