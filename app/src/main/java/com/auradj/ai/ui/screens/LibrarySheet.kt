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
    var tab by remember { mutableIntStateOf(0) } // 0 = Biblioteca, 1 = Cola Auto-DJ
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
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(AuraColors.SurfaceDark)
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .clickable(enabled = false) {}
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = AuraColors.DeckACyan)
                    Text(
                        text = "BIBLIOTECA & COLA IA",
                        color = AuraColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "Cerrar", tint = AuraColors.TextSecondary)
                }
            }

            // Action Buttons: Import MP3/WAV, Scan Phone, Harmonic Sort
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ActionChip(
                    icon = Icons.Rounded.FolderOpen,
                    label = "Importar MP3/WAV",
                    bg = AuraColors.DeckACyanDim,
                    fg = AuraColors.DeckACyan,
                    onClick = onImportFiles,
                    modifier = Modifier.weight(1f)
                )
                ActionChip(
                    icon = Icons.Rounded.PhoneAndroid,
                    label = "Escanear Celular",
                    bg = AuraColors.AiVioletDim,
                    fg = Color.White,
                    onClick = onScanDevice,
                    modifier = Modifier.weight(1f)
                )
                ActionChip(
                    icon = Icons.Rounded.Shuffle,
                    label = "Orden IA",
                    bg = AuraColors.SurfaceElevated,
                    fg = AuraColors.SyncEmerald,
                    onClick = { viewModel.sortQueueHarmonically() },
                    modifier = Modifier.weight(0.75f)
                )
            }

            // Tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(AuraColors.BgDeep)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf("Biblioteca (${state.library.size})", "Cola Auto-DJ (${state.queue.size})").forEachIndexed { idx, title ->
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (tab == idx) AuraColors.SurfaceElevated else Color.Transparent)
                            .clickable { tab = idx }
                            .padding(vertical = 8.dp)
                    ) {
                        Text(
                            text = title,
                            color = if (tab == idx) Color.White else AuraColors.TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            val itemsList = if (tab == 0) state.library else state.queue

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(itemsList, key = { "${tab}_${it.id}" }) { track ->
                    LibraryTrackRow(
                        track = track,
                        masterTrack = masterTrack,
                        isQueueTab = tab == 1,
                        onLoadA = {
                            viewModel.loadTrackToDeck(track, DeckId.A)
                            onClose()
                        },
                        onLoadB = {
                            viewModel.loadTrackToDeck(track, DeckId.B)
                            onClose()
                        },
                        onLoadC = {
                            viewModel.loadTrackToDeck(track, DeckId.C)
                            onClose()
                        },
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

@Composable
private fun ActionChip(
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
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp)
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            color = fg,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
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
    val compat = remember(track.id, masterTrack?.id) {
        if (masterTrack != null && masterTrack.id != track.id) {
            TrackAnalyzer.computeMixCompatibility(masterTrack, track)
        } else null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = track.title,
                    color = AuraColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (track.isDemo) {
                    Text(
                        text = "DEMO",
                        color = AuraColors.DeckACyan,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(AuraColors.DeckACyanDim)
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
            Text(
                text = "${track.artist} • ${"%.1f".format(track.bpm)} BPM • ${track.camelotKey} • ${formatTimeMs(track.durationMs)}",
                color = AuraColors.TextSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (compat != null) {
                val badgeColor = when {
                    compat.first >= 85 -> AuraColors.SyncEmerald
                    compat.first >= 70 -> AuraColors.WarnAmber
                    else -> AuraColors.TextMuted
                }
                Text(
                    text = "IA ${compat.first}% • ${compat.second}",
                    color = badgeColor,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.width(6.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SmallDeckButton("A", AuraColors.DeckACyan, onLoadA)
            SmallDeckButton("B", AuraColors.DeckBCoral, onLoadB)
            SmallDeckButton("C", AuraColors.SyncEmerald, onLoadC)
            SmallDeckButton(
                label = if (isQueueTab) "✕" else "+Q",
                color = if (isQueueTab) AuraColors.PeakRed else AuraColors.AiViolet,
                onClick = onQueueAction
            )
        }
    }
}

@Composable
private fun SmallDeckButton(label: String, color: Color, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(width = 32.dp, height = 30.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(color.copy(alpha = 0.2f))
            .border(1.dp, color.copy(alpha = 0.75f), RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}
