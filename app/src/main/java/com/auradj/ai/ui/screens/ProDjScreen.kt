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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.auradj.ai.ui.components.RotaryDjKnob
import com.auradj.ai.ui.components.VuMeterBar
import com.auradj.ai.ui.components.formatTimeMs
import com.auradj.ai.ui.theme.AuraColors
import com.auradj.ai.viewmodel.DjViewModel

@Composable
fun ProDjScreen(
    state: DjConsoleState,
    viewModel: DjViewModel,
    isLandscape: Boolean,
    onOpenLibrary: () -> Unit
) {
    if (isLandscape) {
        LandscapeProConsole(state, viewModel, onOpenLibrary)
    } else {
        PortraitProConsole(state, viewModel, onOpenLibrary)
    }
}

/**
 * Full Pioneer CDJ / DJM-style side-by-side dual-deck Landscape Console with AI Co-Pilot.
 */
@Composable
private fun LandscapeProConsole(
    state: DjConsoleState,
    viewModel: DjViewModel,
    onOpenLibrary: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Top AI Co-Pilot Assist Strip
        AiCoPilotStrip(state, viewModel, compact = true)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // LEFT: DECK A
            ProDeckPanel(
                deck = state.deckA,
                accentColor = AuraColors.DeckACyan,
                viewModel = viewModel,
                onOpenLibrary = onOpenLibrary,
                compact = true,
                modifier = Modifier
                    .weight(1.1f)
                    .fillMaxHeight()
            )

            // CENTER: 2-CHANNEL PRO MIXER + EQ + COLOR FX + VU + CROSSFADER
            Column(
                modifier = Modifier
                    .weight(0.95f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AuraColors.SurfaceCard)
                    .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(8.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                DualChannelMixerBlock(state, viewModel, compact = true)
                Spacer(Modifier.height(6.dp))
                ProCrossfader(
                    value = state.crossfader,
                    isAiDriven = state.autoDj.phase == AutoDjPhase.MIXING,
                    onValueChange = { viewModel.setCrossfader(it) }
                )
            }

            // RIGHT: DECK B
            ProDeckPanel(
                deck = state.deckB,
                accentColor = AuraColors.DeckBCoral,
                viewModel = viewModel,
                onOpenLibrary = onOpenLibrary,
                compact = true,
                modifier = Modifier
                    .weight(1.1f)
                    .fillMaxHeight()
            )
        }
    }
}

/**
 * Ergonomic Portrait DJ Pro Console with stacked parallel waveforms, AI Co-Pilot,
 * segmented Decks / Mixer / FX tabs, and persistent tactile Crossfader.
 */
@Composable
private fun PortraitProConsole(
    state: DjConsoleState,
    viewModel: DjViewModel,
    onOpenLibrary: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Decks, 1 = Mixer & EQ, 2 = Beat FX

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Stacked parallel RGB waveforms always visible for beatmatching!
        RgbWaveformView(
            deck = state.deckA,
            accentColor = AuraColors.DeckACyan,
            onSeekFraction = { viewModel.seekDeckFraction(DeckId.A, it) },
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
        )
        RgbWaveformView(
            deck = state.deckB,
            accentColor = AuraColors.DeckBCoral,
            onSeekFraction = { viewModel.seekDeckFraction(DeckId.B, it) },
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
        )

        // AI Co-Pilot Strip (live suggestion + 1-tap AI transitions!)
        AiCoPilotStrip(state, viewModel, compact = false)

        // Tab Switcher
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(AuraColors.SurfaceDark)
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(10.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("DECKS A / B", "MIXER & EQ", "BEAT FX & PADS").forEachIndexed { idx, label ->
                val sel = selectedTab == idx
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (sel) AuraColors.SurfaceElevated else Color.Transparent)
                        .clickable { selectedTab = idx }
                        .padding(vertical = 7.dp)
                ) {
                    Text(
                        text = label,
                        color = if (sel) Color.White else AuraColors.TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }

        // Main Scrollable Workspace
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            when (selectedTab) {
                0 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ProDeckPanel(
                            deck = state.deckA,
                            accentColor = AuraColors.DeckACyan,
                            viewModel = viewModel,
                            onOpenLibrary = onOpenLibrary,
                            compact = false
                        )
                        ProDeckPanel(
                            deck = state.deckB,
                            accentColor = AuraColors.DeckBCoral,
                            viewModel = viewModel,
                            onOpenLibrary = onOpenLibrary,
                            compact = false
                        )
                    }
                }
                1 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AuraColors.SurfaceCard)
                            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(12.dp))
                            .padding(12.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DualChannelMixerBlock(state, viewModel, compact = false)
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DeckFxAndPadsCard(state.deckA, AuraColors.DeckACyan, viewModel)
                        DeckFxAndPadsCard(state.deckB, AuraColors.DeckBCoral, viewModel)
                    }
                }
            }
        }

        // Persistent Pro Crossfader
        ProCrossfader(
            value = state.crossfader,
            isAiDriven = state.autoDj.phase == AutoDjPhase.MIXING,
            onValueChange = { viewModel.setCrossfader(it) },
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(AuraColors.SurfaceCard)
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun AiCoPilotStrip(
    state: DjConsoleState,
    viewModel: DjViewModel,
    compact: Boolean
) {
    val auto = state.autoDj
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF18122E))
            .border(1.dp, AuraColors.AiViolet.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = if (compact) 5.dp else 7.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = AuraColors.AiViolet,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = auto.aiCoachTip,
                    color = AuraColors.TextPrimary,
                    fontSize = 10.sp,
                    maxLines = if (compact) 1 else 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (auto.recommendedMatchScore > 0) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(AuraColors.SyncEmerald.copy(alpha = 0.22f))
                        .border(1.dp, AuraColors.SyncEmerald.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                        .clickable { viewModel.loadRecommendedToInactiveDeck() }
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = "IA Match ${auto.recommendedMatchScore}%",
                        color = AuraColors.SyncEmerald,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }

        // 1-Tap AI Assisted Pro Transitions right inside DJ Pro mode!
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            val actions = listOf(
                "⚡ IA Bass Swap" to TransitionStyle.BASS_SWAP,
                "🌊 IA Echo Out" to TransitionStyle.ECHO_OUT,
                "🎛️ IA Filter" to TransitionStyle.FILTER_SWEEP,
                "🔥 IA Drop Cut" to TransitionStyle.DROP_CUT
            )
            actions.forEach { (label, style) ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(AuraColors.AiVioletDim)
                        .clickable { viewModel.triggerMixNow(style) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = label,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun ProDeckPanel(
    deck: DeckUiState,
    accentColor: Color,
    viewModel: DjViewModel,
    onOpenLibrary: () -> Unit,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(AuraColors.SurfaceCard)
            .border(
                width = if (deck.isPlaying) 1.2.dp else 1.dp,
                color = if (deck.isPlaying) accentColor.copy(alpha = 0.65f) else AuraColors.BorderSubtle,
                shape = RoundedCornerShape(12.dp)
            )
            .padding(if (compact) 8.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Track Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "DECK ${deck.deckId.name}",
                        color = accentColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black
                    )
                    BeatPhaseLeds(barBeat = deck.barBeat, isPlaying = deck.isPlaying, accentColor = accentColor)
                    Text(
                        text = "${deck.track?.camelotKey ?: "--"} • ${deck.track?.musicalKey ?: ""}",
                        color = AuraColors.AiViolet,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = deck.track?.title ?: "Sin canción cargada",
                    color = AuraColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(AuraColors.SurfaceElevated)
                    .clickable { onOpenLibrary() }
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = accentColor, modifier = Modifier.size(13.dp))
                    Text("Cargar", color = AuraColors.TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (compact) {
            RgbWaveformView(
                deck = deck,
                accentColor = accentColor,
                onSeekFraction = { viewModel.seekDeckFraction(deck.deckId, it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
            )
        }

        // Jog Wheel + Transport + Tempo Pitch
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            JogWheelPlatter(
                deck = deck,
                accentColor = accentColor,
                sizeDp = if (compact) 98.dp else 110.dp,
                onNudge = { viewModel.setJogNudge(deck.deckId, it) },
                onTogglePlay = { viewModel.togglePlay(deck.deckId) }
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Play / Cue / Sync buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1.2f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (deck.isPlaying) AuraColors.SyncEmerald else accentColor)
                            .clickable { viewModel.togglePlay(deck.deckId) }
                    ) {
                        Icon(
                            if (deck.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play",
                            tint = Color.Black,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(AuraColors.SurfaceElevated)
                            .border(1.dp, AuraColors.WarnAmber.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                            .clickable { viewModel.triggerCue(deck.deckId) }
                    ) {
                        Text("CUE", color = AuraColors.WarnAmber, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (deck.syncEnabled) AuraColors.SyncEmerald else AuraColors.SurfaceElevated)
                            .border(1.dp, AuraColors.SyncEmerald.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                            .clickable { viewModel.toggleSync(deck.deckId) }
                    ) {
                        Text(
                            "SYNC",
                            color = if (deck.syncEnabled) Color.Black else AuraColors.SyncEmerald,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }

                // Tempo Slider
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val pct = (deck.playbackRate - 1f) * 100f
                    Text(
                        text = "TEMPO ${if (pct >= 0) "+" else ""}${"%.1f".format(pct)}%",
                        color = AuraColors.TextSecondary,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "RESET",
                        color = accentColor,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { viewModel.setPlaybackRate(deck.deckId, 1.0f) }
                    )
                }
                Slider(
                    value = deck.playbackRate,
                    onValueChange = { viewModel.setPlaybackRate(deck.deckId, it) },
                    valueRange = 0.84f..1.16f,
                    colors = SliderDefaults.colors(
                        thumbColor = accentColor,
                        activeTrackColor = accentColor,
                        inactiveTrackColor = AuraColors.SurfaceElevated
                    ),
                    modifier = Modifier.height(22.dp)
                )

                // Auto-Loop Bar (1, 2, 4, 8 beats)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(1, 2, 4, 8).forEach { beats ->
                        val active = deck.loopActive && deck.loopBeats == beats
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(26.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (active) AuraColors.SyncEmerald else AuraColors.SurfaceElevated)
                                .clickable { viewModel.toggleLoop(deck.deckId, beats) }
                        ) {
                            Text(
                                text = "${beats}B",
                                color = if (active) Color.Black else AuraColors.TextSecondary,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                }
            }
        }

        // 4 Smart Hot Cues (INTRO, BUILD, DROP, OUTRO)
        val cues = deck.track?.hotCues.orEmpty()
        if (cues.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                cues.take(4).forEach { cue ->
                    val cueCol = Color(cue.colorHex)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(28.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(cueCol.copy(alpha = 0.16f))
                            .border(1.dp, cueCol.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                            .clickable { viewModel.jumpToHotCue(deck.deckId, cue.positionMs) }
                    ) {
                        Text(
                            text = "${cue.label} ${formatTimeMs(cue.positionMs)}",
                            color = Color.White,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DualChannelMixerBlock(
    state: DjConsoleState,
    viewModel: DjViewModel,
    compact: Boolean
) {
    val knobSize = if (compact) 38.dp else 48.dp

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Channel A EQ & Filter Column
        ChannelStripKnobs(
            deck = state.deckA,
            accentColor = AuraColors.DeckACyan,
            knobSize = knobSize,
            viewModel = viewModel,
            modifier = Modifier.weight(1f)
        )

        // Center Dual VU Meters (Deck A | Master | Deck B)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.width(if (compact) 42.dp else 56.dp)
        ) {
            Text("VU", color = AuraColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (compact) 140.dp else 180.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                VuMeterBar(level = state.deckA.vuLeft, modifier = Modifier.weight(1f).fillMaxHeight())
                VuMeterBar(level = state.masterVuLeft, modifier = Modifier.weight(1f).fillMaxHeight())
                VuMeterBar(level = state.masterVuRight, modifier = Modifier.weight(1f).fillMaxHeight())
                VuMeterBar(level = state.deckB.vuRight, modifier = Modifier.weight(1f).fillMaxHeight())
            }
            Text(
                text = "MST ${(state.masterVolume * 100).toInt()}%",
                color = AuraColors.TextSecondary,
                fontSize = 8.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        // Channel B EQ & Filter Column
        ChannelStripKnobs(
            deck = state.deckB,
            accentColor = AuraColors.DeckBCoral,
            knobSize = knobSize,
            viewModel = viewModel,
            modifier = Modifier.weight(1f)
        )
    }

    if (!compact) {
        Spacer(Modifier.height(6.dp))
        Text("VOLUMEN MAESTRO", color = AuraColors.TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Slider(
            value = state.masterVolume,
            onValueChange = { viewModel.setMasterVolume(it) },
            valueRange = 0f..1.1f,
            colors = SliderDefaults.colors(
                thumbColor = AuraColors.AiViolet,
                activeTrackColor = AuraColors.AiViolet
            )
        )
    }
}

@Composable
private fun ChannelStripKnobs(
    deck: DeckUiState,
    accentColor: Color,
    knobSize: androidx.compose.ui.unit.Dp,
    viewModel: DjViewModel,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
    ) {
        Text(
            text = "CH ${deck.deckId.name}",
            color = accentColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Black
        )
        RotaryDjKnob(
            label = "HIGH",
            value = deck.eqHigh,
            accentColor = accentColor,
            isKilled = deck.killHigh,
            onValueChange = { viewModel.setEqHigh(deck.deckId, it) },
            onToggleKill = { viewModel.toggleKillHigh(deck.deckId) },
            knobSize = knobSize
        )
        RotaryDjKnob(
            label = "MID",
            value = deck.eqMid,
            accentColor = accentColor,
            isKilled = deck.killMid,
            onValueChange = { viewModel.setEqMid(deck.deckId, it) },
            onToggleKill = { viewModel.toggleKillMid(deck.deckId) },
            knobSize = knobSize
        )
        RotaryDjKnob(
            label = "LOW",
            value = deck.eqLow,
            accentColor = accentColor,
            isKilled = deck.killLow,
            onValueChange = { viewModel.setEqLow(deck.deckId, it) },
            onToggleKill = { viewModel.toggleKillLow(deck.deckId) },
            knobSize = knobSize
        )
        RotaryDjKnob(
            label = "FILTER",
            value = deck.filterValue,
            minVal = -1f,
            maxVal = 1f,
            defaultVal = 0f,
            accentColor = AuraColors.AiViolet,
            onValueChange = { viewModel.setFilter(deck.deckId, it) },
            knobSize = knobSize
        )
        Text("VOL ${(deck.channelVolume * 100).toInt()}%", color = AuraColors.TextMuted, fontSize = 8.sp)
        Slider(
            value = deck.channelVolume,
            onValueChange = { viewModel.setChannelVolume(deck.deckId, it) },
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor
            ),
            modifier = Modifier
                .fillMaxWidth(0.85f)
                .height(22.dp)
        )
    }
}

@Composable
private fun DeckFxAndPadsCard(
    deck: DeckUiState,
    accentColor: Color,
    viewModel: DjViewModel
) {
    val fxList = listOf(
        BeatFxType.ECHO,
        BeatFxType.REVERB,
        BeatFxType.FLANGER,
        BeatFxType.ROLL_1_4,
        BeatFxType.ROLL_1_8,
        BeatFxType.ROLL_1_16,
        BeatFxType.VINYL_BRAKE
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "BEAT FX RACK • DECK ${deck.deckId.name}",
                color = accentColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "WET ${(deck.fxWet * 100).toInt()}%",
                color = AuraColors.AiViolet,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            fxList.forEach { fx ->
                val active = deck.activeFx == fx
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) AuraColors.AiViolet else AuraColors.SurfaceElevated)
                        .border(1.dp, if (active) Color.White.copy(alpha = 0.5f) else AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
                        .clickable { viewModel.setBeatFx(deck.deckId, fx) }
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    Text(
                        text = fx.label,
                        color = if (active) Color.White else AuraColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Slider(
            value = deck.fxWet,
            onValueChange = { viewModel.setFxWet(deck.deckId, it) },
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = AuraColors.AiViolet,
                activeTrackColor = AuraColors.AiViolet
            )
        )
    }
}
