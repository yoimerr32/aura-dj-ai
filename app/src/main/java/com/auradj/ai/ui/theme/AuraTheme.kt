package com.auradj.ai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object AuraColors {
    val BgDeep = Color(0xFF07090E)
    val SurfaceDark = Color(0xFF0F131E)
    val SurfaceCard = Color(0xFF151B2A)
    val SurfaceElevated = Color(0xFF1D2538)
    val BorderSubtle = Color(0xFF28334D)

    val DeckACyan = Color(0xFF00E5FF)
    val DeckACyanDim = Color(0xFF0B3A47)
    val DeckBCoral = Color(0xFFFF5E3A)
    val DeckBCoralDim = Color(0xFF4A2018)

    val AiViolet = Color(0xFFA855F7)
    val AiVioletDim = Color(0xFF331B4F)
    val SyncEmerald = Color(0xFF10B981)
    val WarnAmber = Color(0xFFF59E0B)
    val PeakRed = Color(0xFFEF4444)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
}

private val AuraDarkScheme = darkColorScheme(
    primary = AuraColors.AiViolet,
    secondary = AuraColors.DeckACyan,
    tertiary = AuraColors.DeckBCoral,
    background = AuraColors.BgDeep,
    surface = AuraColors.SurfaceDark,
    surfaceVariant = AuraColors.SurfaceCard,
    onPrimary = Color.White,
    onSecondary = Color.Black,
    onTertiary = Color.White,
    onBackground = AuraColors.TextPrimary,
    onSurface = AuraColors.TextPrimary,
    onSurfaceVariant = AuraColors.TextSecondary,
    outline = AuraColors.BorderSubtle
)

@Composable
fun AuraDjTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AuraDarkScheme,
        content = content
    )
}
