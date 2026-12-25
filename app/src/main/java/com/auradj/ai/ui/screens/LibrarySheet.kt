package com.auradj.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.auradj.ai.audio.TrackAnalyzer
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DjConsoleState
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.ui.components.formatTimeMs
import com.auradj.ai.ui.theme.AuraColors
import com.auradj.ai.viewmodel.DjViewModel

@Composable
fun LibraryOverlay(
    state: DjConsoleState,
    viewModel: DjViewModel,
    onImportFiles: () -> Unit,
    onScanDevice: () -> Unit,
    onClose: () -> Unit
) {
    // 0 = Mi Música, 1 = Cola, 2 = Pruebas (Demos aisladas!)
    var tab by remember { mutableIntStateOf(0) }
    val masterTrack = if (state.autoDj.masterDeck == DeckId.A) state.deckA.track else state.deckB.track

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.78f))
            .clickable(onClick = onClose),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .background(AuraColors.SurfaceDark)
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .clickable(enabled = false) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = AuraColors.DeckACyan, modifier = Modifier.size(18.dp))
                    Text("BIBLIOTECA", color = AuraColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "Cerrar", tint = AuraColors.TextSecondary)
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LibraryActionPill(Icons.Rounded.FolderOpen, "Importar MP3/WAV", AuraColors.TextPrimary, Color.Black, onImportFiles, Modifier.weight(1f))
                LibraryActionPill(Icons.Rounded.PhoneAndroid, "Escanear celular", AuraColors.SurfaceElevated, AuraColors.TextPrimary, onScanDevice, Modifier.weight(1f))
                LibraryActionPill(Icons.Rounded.Shuffle, "Armónico", AuraColors.SurfaceElevated, AuraColors.SyncEmerald, { viewModel.sortQueueHarmonically() }, Modifier.weight(0.75f))
            }

            // 3 Strict Tabs: User Music | Queue | Isolated Demos
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0A0C11))
                    .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                listOf(
                    "Mi Música (${state.userLibrary.size})",
                    "Cola (${state.queue.size})",
                    "Pruebas (${state.demoLibrary.size})"
                ).forEachIndexed { idx, title ->
                    val sel = tab == idx
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (sel) AuraColors.SurfaceElevated else Color.Transparent)
                            .clickable { tab = idx }
                            .padding(vertical = 8.dp)
                    ) {
                        Text(
                            text = title,
                            color = if (sel) AuraColors.TextPrimary else AuraColors.TextMuted,
                            fontSize = 10.5.sp,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }

            val itemsList = when (tab) {
                0 -> state.userLibrary
                1 -> state.queue
                else -> state.demoLibrary
            }

            if (tab == 2) {
                Text(
                    text = "Las pistas de prueba están aisladas y nunca se mezclan automáticamente con tu música real.",
                    color = AuraColors.TextMuted,
                    fontSize = 11.sp
                )
            }

            if (itemsList.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxWidth().weight(1f)
                ) {
                    Text(
                        text = if (tab == 0) "Aún no has importado canciones locales.\nUsa 'Importar MP3/WAV' o 'Escanear celular'." else "Cola vacía.",
                        color = AuraColors.TextMuted,
                        fontSize = 12.sp
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(itemsList, key = { "${tab}_${it.id}" }) { track ->
                        LibraryTrackRow(
                            track = track,
                            masterTrack = masterTrack,
                            isQueueTab = tab == 1,
                            onLoadA = { viewModel.loadTrackToDeck(track, DeckId.A); onClose() },
                            onLoadB = { viewModel.loadTrackToDeck(track, DeckId.B); onClose() },
                            onLoadC = { viewModel.loadTrackToDeck(track, DeckId.C); onClose() },
                            onQueueAction = {
                                if (tab == 1) viewModel.removeFromQueue(track.id)
                                else viewModel.addToQueue(track)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    bg: Color,
    fg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp)
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = fg, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LibraryTrackRow(
    track: TrackInfo,
    masterTrack: TrackInfo?,
    isQueueTab: Boolean,
    onLoadA: () -> Unit,
    onLoadB: () -> Unit,
    onLoadC: () -> Unit,
    onQueueAction: () -> Unit
) {
    val compat = remember(track.id, track.analysisRevision, masterTrack?.id, masterTrack?.analysisRevision) {
        if (masterTrack != null && masterTrack.id != track.id && masterTrack.isAnalysisReady && track.isAnalysisReady) {
            TrackAnalyzer.computeMixCompatibility(masterTrack, track)
        } else null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = track.title,
                color = AuraColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val metaLine = if (track.isAnalysisReady) {
                "${track.artist}  •  ${track.displayBpm} BPM  •  ${track.displayKey}  •  ${formatTimeMs(track.durationMs)}"
            } else {
                "${track.artist}  •  ${track.analysisState.label}  •  ${formatTimeMs(track.durationMs)}"
            }
            Text(
                text = metaLine,
                color = AuraColors.TextSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (compat != null) {
                Text(
                    text = "Match ${compat.score}%  •  ${compat.reason}",
                    color = if (compat.score >= 82) AuraColors.SyncEmerald else AuraColors.TextMuted,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (!track.isAnalysisReady) {
                Text(
                    text = track.analysisError ?: when (track.analysisState) {
                        com.auradj.ai.model.AnalysisState.ANALYZING -> "Analizando audio en segundo plano..."
                        com.auradj.ai.model.AnalysisState.FAILED -> "Error de análisis (reproducción manual disponible)"
                        else -> "Pendiente de análisis (reproducción manual disponible)"
                    },
                    color = if (track.analysisState == com.auradj.ai.model.AnalysisState.FAILED) AuraColors.PeakRed else AuraColors.TextMuted,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DeckLoadChip("A", AuraColors.DeckACyan, onLoadA)
            DeckLoadChip("B", AuraColors.DeckBCoral, onLoadB)
            DeckLoadChip("C", AuraColors.AuxTeal, onLoadC)
            DeckLoadChip(if (isQueueTab) "−" else "+", if (isQueueTab) AuraColors.PeakRed else AuraColors.AiViolet, onQueueAction)
        }
    }
}

@Composable
private fun DeckLoadChip(label: String, color: Color, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(width = 30.dp, height = 28.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF0C0E14))
            .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
    ) {
        Text(label, color = color, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
    }
}
