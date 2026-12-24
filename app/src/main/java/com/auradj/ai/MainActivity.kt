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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Equalizer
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

    // SAF Multi-File Picker (works on ALL Android versions without needing broad storage permissions)
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importLocalUris(uris)
        }
    }

    // Runtime permission launcher for MediaStore device scanner
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.scanDeviceMusicLibrary()
        }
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

    // Auto-dismiss info toast banner after 4 seconds
    LaunchedEffect(state.statusBanner) {
        if (state.statusBanner != null) {
            delay(4200)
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
                // Top Club Header & Mode Switcher (AUTO-DJ IA | DJ PRO + IA)
                AuraTopBar(
                    mode = state.mode,
                    masterBpm = state.masterBpm,
                    onModeSelected = { viewModel.setAppMode(it) },
                    onOpenLibrary = { showLibrary = true }
                )

                // Adaptive Screen Content
                Box(modifier = Modifier.weight(1f)) {
                    when (state.mode) {
                        AppMode.AUTO_DJ -> AutoDjScreen(
                            state = state,
                            viewModel = viewModel,
                            isLandscape = isLandscape,
                            onOpenLibrary = { showLibrary = true },
                            onImportFiles = { triggerImportFiles() }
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

        // Library & Queue Bottom Sheet Overlay
        if (showLibrary) {
            LibraryOverlay(
                state = state,
                viewModel = viewModel,
                onImportFiles = { triggerImportFiles() },
                onScanDevice = { triggerScanDevice() },
                onClose = { showLibrary = false }
            )
        }

        // Status Banner Toast
        state.statusBanner?.let { msg ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 56.dp, start = 16.dp, end = 16.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xEE182034))
                    .border(1.dp, AuraColors.DeckACyan.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = msg,
                    color = AuraColors.TextPrimary,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = null,
                    tint = AuraColors.TextMuted,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable { viewModel.clearBanner() }
                )
            }
        }

        // Loading / Analyzing Overlay
        if (state.isLoading) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f))
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(AuraColors.SurfaceCard)
                        .border(1.dp, AuraColors.AiViolet, RoundedCornerShape(16.dp))
                        .padding(24.dp)
                ) {
                    CircularProgressIndicator(color = AuraColors.AiViolet)
                    Text(
                        text = state.loadingMessage.ifBlank { "Procesando audio..." },
                        color = AuraColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun AuraTopBar(
    mode: AppMode,
    masterBpm: Float,
    onModeSelected: (AppMode) -> Unit,
    onOpenLibrary: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(AuraColors.SurfaceDark)
            .border(0.5.dp, AuraColors.BorderSubtle)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Brand Logo
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(
                Icons.Rounded.Equalizer,
                contentDescription = null,
                tint = AuraColors.DeckACyan,
                modifier = Modifier.size(18.dp)
            )
            Column {
                Text(
                    text = "AURA DJ",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.sp
                )
                Text(
                    text = "${"%.1f".format(masterBpm)} BPM",
                    color = AuraColors.SyncEmerald,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Segmented Mode Toggle: AUTO-DJ IA | DJ PRO + IA
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(AuraColors.BgDeep)
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(10.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            ModePill(
                label = "AUTO-DJ IA",
                selected = mode == AppMode.AUTO_DJ,
                accent = AuraColors.AiViolet,
                onClick = { onModeSelected(AppMode.AUTO_DJ) }
            )
            ModePill(
                label = "DJ PRO + IA",
                selected = mode == AppMode.PRO_DJ,
                accent = AuraColors.DeckACyan,
                onClick = { onModeSelected(AppMode.PRO_DJ) }
            )
        }

        // Library Quick Access Button
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(AuraColors.SurfaceElevated)
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
                .clickable(onClick = onOpenLibrary)
                .padding(horizontal = 9.dp, vertical = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(
                    Icons.Rounded.LibraryMusic,
                    contentDescription = "Biblioteca",
                    tint = AuraColors.DeckACyan,
                    modifier = Modifier.size(15.dp)
                )
                Text("Tracks", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ModePill(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) accent else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        if (selected) {
            Icon(
                Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = if (accent == AuraColors.DeckACyan) Color.Black else Color.White,
                modifier = Modifier.size(12.dp)
            )
        }
        Text(
            text = label,
            color = when {
                selected && accent == AuraColors.DeckACyan -> Color.Black
                selected -> Color.White
                else -> AuraColors.TextSecondary
            },
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}
