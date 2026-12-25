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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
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
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.DeckId
import com.auradj.ai.model.DjConsoleState
import com.auradj.ai.model.FolderStatus
import com.auradj.ai.model.MusicFolderEntry
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.ui.components.formatTimeMs
import com.auradj.ai.ui.theme.AuraColors
import com.auradj.ai.viewmodel.DjViewModel

@Composable
fun LibraryOverlay(
    state: DjConsoleState,
    viewModel: DjViewModel,
    onAddFolder: () -> Unit,
    onImportFiles: () -> Unit,
    onScanDevice: () -> Unit,
    onClose: () -> Unit
) {
    // 0 = Carpetas, 1 = Mi Música, 2 = Cola, 3 = Pruebas (Demos aisladas!)
    var tab by remember { mutableIntStateOf(if (state.folders.isNotEmpty() || state.userLibrary.isEmpty()) 0 else 1) }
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
                .fillMaxHeight(0.88f)
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .background(AuraColors.SurfaceDark)
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .clickable(enabled = false) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = AuraColors.DeckACyan, modifier = Modifier.size(18.dp))
                        Text("BIBLIOTECA", color = AuraColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    }
                    Text(
                        text = state.activeSourceSummary,
                        color = AuraColors.TextMuted,
                        fontSize = 10.sp
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "Cerrar", tint = AuraColors.TextSecondary)
                }
            }

            // Primary Import Actions: Add SAF Folder | Individual Files | General Device Scan | Harmonic Sort
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LibraryActionPill(Icons.Rounded.CreateNewFolder, "Carpeta", AuraColors.DeckACyan, Color.Black, onAddFolder, Modifier.weight(1.1f))
                LibraryActionPill(Icons.Rounded.FolderOpen, "Archivos", AuraColors.SurfaceElevated, AuraColors.TextPrimary, onImportFiles, Modifier.weight(0.95f))
                LibraryActionPill(Icons.Rounded.PhoneAndroid, "Escanear", AuraColors.SurfaceElevated, AuraColors.TextSecondary, onScanDevice, Modifier.weight(0.95f))
                LibraryActionPill(Icons.Rounded.Shuffle, "Armónico", AuraColors.SurfaceElevated, AuraColors.SyncEmerald, { viewModel.sortQueueHarmonically() }, Modifier.weight(0.9f))
            }

            if (state.folderScanProgress.isScanning) {
                val p = state.folderScanProgress
                Text(
                    text = "Explorando '${p.folderName}': ${p.processedFiles} archivos encontrados...",
                    color = AuraColors.DeckACyan,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace
                )
            } else if (state.analysisProgress.isActive) {
                val a = state.analysisProgress
                Text(
                    text = "Analizando música (${a.completedCount}/${a.totalCount}): ${a.currentTrackTitle}",
                    color = AuraColors.TextSecondary,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // 4 Strict Tabs: Carpetas | Mi Música | Cola | Pruebas
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0A0C11))
                    .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                listOf(
                    "Carpetas (${state.folders.size})",
                    "Música (${state.userLibrary.size})",
                    "Cola (${state.queue.size})",
                    "Demos"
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
                            fontSize = 10.sp,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (tab == 0) {
                FoldersTabContent(
                    folders = state.folders,
                    onAddFolder = onAddFolder,
                    onToggleSelect = { viewModel.toggleFolderSelected(it) },
                    onSoloFolder = { viewModel.selectOnlyFolder(it) },
                    onToggleSubfolders = { viewModel.toggleFolderIncludeSubfolders(it) },
                    onRefreshFolder = { viewModel.refreshFolder(it) },
                    onRemoveFolder = { viewModel.removeFolderFromLibrary(it) }
                )
            } else {
                val itemsList = when (tab) {
                    1 -> state.userLibrary
                    2 -> state.queue
                    else -> state.demoLibrary
                }

                if (itemsList.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = when (tab) {
                                    1 -> "No hay canciones en las fuentes activas"
                                    2 -> "La cola está vacía"
                                    else -> "Sin pistas de prueba"
                                },
                                color = AuraColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Añade una carpeta musical completa desde 'Carpeta' o importa archivos individuales.",
                                color = AuraColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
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
                                isQueueTab = tab == 2,
                                onLoadA = { viewModel.loadTrackToDeck(track, DeckId.A); onClose() },
                                onLoadB = { viewModel.loadTrackToDeck(track, DeckId.B); onClose() },
                                onLoadC = { viewModel.loadTrackToDeck(track, DeckId.C); onClose() },
                                onQueueAction = {
                                    if (tab == 2) viewModel.removeFromQueue(track.id) else viewModel.addToQueue(track)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FoldersTabContent(
    folders: List<MusicFolderEntry>,
    onAddFolder: () -> Unit,
    onToggleSelect: (String) -> Unit,
    onSoloFolder: (String) -> Unit,
    onToggleSubfolders: (String) -> Unit,
    onRefreshFolder: (String) -> Unit,
    onRemoveFolder: (String) -> Unit
) {
    if (folders.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(horizontal = 20.dp)
            ) {
                Icon(Icons.Rounded.Folder, contentDescription = null, tint = AuraColors.DeckACyan, modifier = Modifier.size(36.dp))
                Text(
                    text = "Selecciona tus carpetas musicales",
                    color = AuraColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Puedes agregar varias carpetas (Reguetón, Salsa, Guaracha, Vallenato, Electrónica), incluir subcarpetas y mezclar solo las activas sin audios de WhatsApp ni demos.",
                    color = AuraColors.TextMuted,
                    fontSize = 11.5.sp
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(AuraColors.DeckACyan)
                        .clickable(onClick = onAddFolder)
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                ) {
                    Text("Añadir primera carpeta", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(folders, key = { it.id }) { folder ->
                FolderRowCard(
                    folder = folder,
                    onToggleSelect = { onToggleSelect(folder.id) },
                    onSoloFolder = { onSoloFolder(folder.id) },
                    onToggleSubfolders = { onToggleSubfolders(folder.id) },
                    onRefresh = { onRefreshFolder(folder.id) },
                    onRemove = { onRemoveFolder(folder.id) }
                )
            }
        }
    }
}

@Composable
private fun FolderRowCard(
    folder: MusicFolderEntry,
    onToggleSelect: () -> Unit,
    onSoloFolder: () -> Unit,
    onToggleSubfolders: () -> Unit,
    onRefresh: () -> Unit,
    onRemove: () -> Unit
) {
    val borderColor = when {
        folder.status == FolderStatus.PERMISSION_REVOKED || folder.status == FolderStatus.MISSING || folder.status == FolderStatus.ERROR ->
            AuraColors.PeakRed.copy(alpha = 0.65f)
        folder.isSelected -> AuraColors.DeckACyan.copy(alpha = 0.65f)
        else -> AuraColors.BorderSubtle
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f).clickable(onClick = onToggleSelect)
            ) {
                Icon(
                    imageVector = if (folder.isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (folder.isSelected) AuraColors.DeckACyan else AuraColors.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
                Column {
                    Text(
                        text = folder.displayName,
                        color = AuraColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${folder.trackCount} canciones  •  ${folder.status.label}",
                        color = if (folder.status == FolderStatus.READY) AuraColors.TextSecondary else AuraColors.DeckBCoral,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = onRefresh, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Actualizar carpeta", tint = AuraColors.TextSecondary, modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onRemove, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Quitar carpeta", tint = AuraColors.PeakRed, modifier = Modifier.size(16.dp))
                }
            }
        }

        folder.errorMessage?.let { err ->
            Text(text = err, color = AuraColors.PeakRed, fontSize = 9.5.sp)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmallFolderChip(
                label = if (folder.includeSubfolders) "Subcarpetas: Sí" else "Subcarpetas: No",
                active = folder.includeSubfolders,
                accent = AuraColors.SyncEmerald,
                onClick = onToggleSubfolders
            )
            SmallFolderChip(
                label = "Solo esta carpeta",
                active = false,
                accent = AuraColors.AiViolet,
                onClick = onSoloFolder
            )
        }
    }
}

@Composable
private fun SmallFolderChip(label: String, active: Boolean, accent: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) accent.copy(alpha = 0.16f) else Color(0xFF0C0E14))
            .border(1.dp, if (active) accent.copy(alpha = 0.55f) else AuraColors.BorderSubtle, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = if (active) accent else AuraColors.TextSecondary,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium
        )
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
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp)
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = fg, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                        AnalysisState.ANALYZING -> "Analizando audio en segundo plano..."
                        AnalysisState.FAILED -> "Error de análisis (reproducción manual disponible)"
                        else -> "Pendiente de análisis (reproducción manual disponible)"
                    },
                    color = if (track.analysisState == AnalysisState.FAILED) AuraColors.PeakRed else AuraColors.TextMuted,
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
