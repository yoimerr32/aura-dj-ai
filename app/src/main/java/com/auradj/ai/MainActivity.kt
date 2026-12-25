package com.auradj.ai

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.auradj.ai.model.AppMode
import com.auradj.ai.ui.screens.AutoDjScreen
import com.auradj.ai.ui.screens.LibraryOverlay
import com.auradj.ai.ui.screens.ProDjScreen
import com.auradj.ai.ui.theme.AuraColors
import com.auradj.ai.ui.theme.AuraDjTheme
import com.auradj.ai.viewmodel.DjViewModel
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private val djViewModel: DjViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            AuraDjTheme {
                AuraDjRootApp(viewModel = djViewModel)
            }
        }
    }
}

@Composable
private fun AuraDjRootApp(viewModel: DjViewModel) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var showLibrary by rememberSaveable { mutableStateOf(false) }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importLocalUris(uris)
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) viewModel.addMusicFolder(treeUri)
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) viewModel.scanDeviceMusicLibrary()
    }

    fun triggerScanDevice() {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED) {
            viewModel.scanDeviceMusicLibrary()
        } else {
            audioPermissionLauncher.launch(perm)
        }
    }

    fun triggerImportFiles() {
        filePickerLauncher.launch(arrayOf("audio/*"))
    }

    fun triggerAddFolder() {
        folderPickerLauncher.launch(null)
    }

    LaunchedEffect(state.statusBanner) {
        if (state.statusBanner != null) {
            delay(4000)
            viewModel.clearBanner()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AuraColors.BgDeep)
            .safeDrawingPadding()
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isLandscape = maxWidth >= 660.dp

            Column(modifier = Modifier.fillMaxSize()) {
                StudioTopBar(
                    mode = state.mode,
                    masterBpm = state.masterBpm,
                    userTrackCount = state.userLibrary.size,
                    onModeSelected = { viewModel.setAppMode(it) },
                    onOpenLibrary = { showLibrary = true }
                )

                if (state.folderScanProgress.isScanning) {
                    val fProg = state.folderScanProgress
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF0E141C))
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Explorando '${fProg.folderName}'...",
                            color = AuraColors.DeckACyan,
                            fontSize = 9.5.sp,
                            maxLines = 1,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${fProg.processedFiles} pistas",
                            color = AuraColors.TextSecondary,
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                } else if (state.analysisProgress.isActive) {
                    val prog = state.analysisProgress
                    val frac = if (prog.totalCount > 0) (prog.completedCount.toFloat() / prog.totalCount.toFloat()).coerceIn(0f, 1f) else 0f
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF0E1118))
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Analizando (${prog.completedCount}/${prog.totalCount}): ${prog.currentTrackTitle}",
                            color = AuraColors.TextMuted,
                            fontSize = 9.5.sp,
                            maxLines = 1,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${(frac * 100).toInt()}%",
                            color = AuraColors.DeckACyan,
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    when (state.mode) {
                        AppMode.AUTO_DJ -> AutoDjScreen(
                            state = state,
                            viewModel = viewModel,
                            isLandscape = isLandscape,
                            onOpenLibrary = { showLibrary = true },
                            onAddFolder = { triggerAddFolder() },
                            onImportFiles = { triggerImportFiles() },
                            onScanDevice = { triggerScanDevice() }
                        )
                        AppMode.PRO_DJ -> ProDjScreen(
                            state = state,
                            viewModel = viewModel,
                            isLandscape = isLandscape,
                            onOpenLibrary = { showLibrary = true }
                        )
                    }
                }
            }
        }

        if (showLibrary) {
            LibraryOverlay(
                state = state,
                viewModel = viewModel,
                onAddFolder = { triggerAddFolder() },
                onImportFiles = { triggerImportFiles() },
                onScanDevice = { triggerScanDevice() },
                onClose = { showLibrary = false }
            )
        }

        state.statusBanner?.let { msg ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 56.dp, start = 16.dp, end = 16.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xF2151820))
                    .border(1.dp, AuraColors.BorderActive, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp)
            ) {
                Text(msg, color = AuraColors.TextPrimary, fontSize = 11.5.sp, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = null,
                    tint = AuraColors.TextMuted,
                    modifier = Modifier.size(16.dp).clickable { viewModel.clearBanner() }
                )
            }
        }

        if (state.isLoading) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f))
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(AuraColors.SurfaceCard)
                        .border(1.dp, AuraColors.BorderActive, RoundedCornerShape(12.dp))
                        .padding(24.dp)
                ) {
                    CircularProgressIndicator(color = AuraColors.AiViolet, strokeWidth = 2.5.dp)
                    Text(
                        text = state.loadingMessage.ifBlank { "Analizando pista..." },
                        color = AuraColors.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun StudioTopBar(
    mode: AppMode,
    masterBpm: Float?,
    userTrackCount: Int,
    onModeSelected: (AppMode) -> Unit,
    onOpenLibrary: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(AuraColors.SurfaceDark)
            .border(0.5.dp, AuraColors.BorderSubtle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = AuraColors.DeckACyan, modifier = Modifier.size(18.dp))
            Column {
                Text("AURA", color = AuraColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.2.sp)
                Text(
                    text = masterBpm?.let { "${"%.1f".format(it)} BPM" } ?: "-- BPM",
                    color = AuraColors.TextMuted,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF0A0C11))
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            StudioModePill("AUTO", mode == AppMode.AUTO_DJ) { onModeSelected(AppMode.AUTO_DJ) }
            StudioModePill("PRO", mode == AppMode.PRO_DJ) { onModeSelected(AppMode.PRO_DJ) }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .background(AuraColors.SurfaceElevated)
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(7.dp))
                .clickable(onClick = onOpenLibrary)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = AuraColors.TextPrimary, modifier = Modifier.size(14.dp))
            Text(
                text = if (userTrackCount > 0) "$userTrackCount" else "Música",
                color = AuraColors.TextPrimary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = if (userTrackCount > 0) FontFamily.Monospace else FontFamily.Default
            )
        }
    }
}

@Composable
private fun StudioModePill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(if (selected) AuraColors.SurfaceElevated else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (selected) AuraColors.TextPrimary else AuraColors.TextMuted,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            letterSpacing = 1.sp
        )
    }
}
