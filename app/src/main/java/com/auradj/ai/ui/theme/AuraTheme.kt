package com.auradj.ai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Mature Studio Hardware Palette (Obsidian Graphite & Precision OLED)
 * Inspired by Pioneer CDJ-3000 / DJM-A9 / Logic Pro — high contrast, restrained accents, zero visual noise.
 */
object AuraColors {
    val BgDeep = Color(0xFF090A0E)
    val SurfaceDark = Color(0xFF101218)
    val SurfaceCard = Color(0xFF151820)
    val SurfaceElevated = Color(0xFF1D212C)
    val BorderSubtle = Color(0xFF282D3B)
    val BorderActive = Color(0xFF3A4256)

    // Functional Deck & Engine Accents (restrained, high-legibility)
    val DeckACyan = Color(0xFF38BDF8)      // Glacier Blue (Deck A)
    val DeckACyanDim = Color(0xFF122838)
    val DeckBCoral = Color(0xFFF59E0B)     // Warm Amber Copper (Deck B)
    val DeckBCoralDim = Color(0xFF332510)
    val AuxTeal = Color(0xFF2DD4BF)        // Studio Teal (Aux Deck C)
    val AuxTealDim = Color(0xFF102A28)

    val AiViolet = Color(0xFF818CF8)       // Electric Indigo (AI Status)
    val AiVioletDim = Color(0xFF1F2242)
    val SyncEmerald = Color(0xFF34D399)    // Precision Mint (Sync / Play)
    val WarnAmber = Color(0xFFFBBF24)
    val PeakRed = Color(0xFFF43F5E)        // Clean Crimson (Kill / Clip)

    val TextPrimary = Color(0xFFF4F6FA)
    val TextSecondary = Color(0xFF98A2B3)
    val TextMuted = Color(0xFF667085)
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
    onTertiary = Color.Black,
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
