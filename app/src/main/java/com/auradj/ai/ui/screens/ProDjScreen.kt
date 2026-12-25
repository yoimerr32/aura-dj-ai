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
import androidx.compose.material.icons.rounded.Layers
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
import com.auradj.ai.ui.components.BeatPhaseLeds
import com.auradj.ai.ui.components.JogWheelPlatter
import com.auradj.ai.ui.components.ProCrossfader
import com.auradj.ai.ui.components.RgbWaveformView
import com.auradj.ai.ui.components.RotaryDjKnob
import com.auradj.ai.ui.components.StemControlRow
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

@Composable
private fun LandscapeProConsole(
    state: DjConsoleState,
    viewModel: DjViewModel,
    onOpenLibrary: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        StudioAiCoPilotBar(state, viewModel)

        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ProDeckModule(
                deck = state.deckA,
                accentColor = AuraColors.DeckACyan,
                viewModel = viewModel,
                onOpenLibrary = onOpenLibrary,
                compact = true,
                modifier = Modifier.weight(1.1f).fillMaxHeight()
            )

            Column(
                modifier = Modifier
                    .weight(0.95f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(10.dp))
                    .background(AuraColors.SurfaceCard)
                    .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(9.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                PrecisionMixerModule(state, viewModel, compact = true)
                Spacer(Modifier.height(6.dp))
                ProCrossfader(
                    value = state.crossfader,
                    isAiDriven = state.autoDj.phase == AutoDjPhase.MIXING,
                    onValueChange = { viewModel.setCrossfader(it) }
                )
            }

            ProDeckModule(
                deck = state.deckB,
                accentColor = AuraColors.DeckBCoral,
                viewModel = viewModel,
                onOpenLibrary = onOpenLibrary,
                compact = true,
                modifier = Modifier.weight(1.1f).fillMaxHeight()
            )
        }
    }
}

@Composable
private fun PortraitProConsole(
    state: DjConsoleState,
    viewModel: DjViewModel,
    onOpenLibrary: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val plan = state.autoDj.currentPlan

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Dual Precision Waveforms
        RgbWaveformView(
            deck = state.deckA,
            accentColor = AuraColors.DeckACyan,
            plannedMixMs = if (plan?.outgoingDeck == DeckId.A) plan.triggerAtMs else null,
            onSeekFraction = { viewModel.seekDeckFraction(DeckId.A, it) },
            modifier = Modifier.fillMaxWidth().height(38.dp)
        )
        RgbWaveformView(
            deck = state.deckB,
            accentColor = AuraColors.DeckBCoral,
            plannedMixMs = if (plan?.outgoingDeck == DeckId.B) plan.triggerAtMs else null,
            onSeekFraction = { viewModel.seekDeckFraction(DeckId.B, it) },
            modifier = Modifier.fillMaxWidth().height(38.dp)
        )

        StudioAiCoPilotBar(state, viewModel)

        // Clean 4-Section Studio Tab Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF0C0E14))
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            listOf("DECKS", "MIXER", "FX RACK", "AUX C").forEachIndexed { idx, label ->
                val sel = selectedTab == idx
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (sel) AuraColors.SurfaceElevated else Color.Transparent)
                        .clickable { selectedTab = idx }
                        .padding(vertical = 7.dp)
                ) {
                    Text(
                        text = label,
                        color = if (sel) AuraColors.TextPrimary else AuraColors.TextMuted,
                        fontSize = 10.sp,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        letterSpacing = 0.6.sp
                    )
                }
            }
        }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when (selectedTab) {
                0 -> {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ProDeckModule(state.deckA, AuraColors.DeckACyan, viewModel, onOpenLibrary, compact = false)
                        ProDeckModule(state.deckB, AuraColors.DeckBCoral, viewModel, onOpenLibrary, compact = false)
                    }
                }
                1 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AuraColors.SurfaceCard)
                            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(14.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PrecisionMixerModule(state, viewModel, compact = false)
                    }
                }
                2 -> {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StudioFxRackCard(state.deckA, AuraColors.DeckACyan, viewModel)
                        StudioFxRackCard(state.deckB, AuraColors.DeckBCoral, viewModel)
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AuxDeckCModule(state, viewModel, onOpenLibrary)
                    }
                }
            }
        }

        ProCrossfader(
            value = state.crossfader,
            isAiDriven = state.autoDj.phase == AutoDjPhase.MIXING,
            onValueChange = { viewModel.setCrossfader(it) },
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(AuraColors.SurfaceCard)
                .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun StudioAiCoPilotBar(state: DjConsoleState, viewModel: DjViewModel) {
    val auto = state.autoDj
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f)
        ) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = AuraColors.AiViolet, modifier = Modifier.size(14.dp))
            Text(
                text = auto.aiCoachTip,
                color = AuraColors.TextSecondary,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (auto.recommendedMatchScore > 0) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(AuraColors.SurfaceElevated)
                        .border(1.dp, AuraColors.SyncEmerald.copy(alpha = 0.5f), RoundedCornerShape(5.dp))
                        .clickable { viewModel.loadRecommendedToInactiveDeck() }
                        .padding(horizontal = 7.dp, vertical = 4.dp)
                ) {
                    Text("${auto.recommendedMatchScore}%", color = AuraColors.SyncEmerald, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(AuraColors.AiVioletDim)
                    .border(1.dp, AuraColors.AiViolet.copy(alpha = 0.55f), RoundedCornerShape(5.dp))
                    .clickable { viewModel.triggerMixNow() }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Mezclar IA", color = AuraColors.TextPrimary, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ProDeckModule(
    deck: DeckUiState,
    accentColor: Color,
    viewModel: DjViewModel,
    onOpenLibrary: () -> Unit,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(AuraColors.SurfaceCard)
            .border(
                width = 1.dp,
                color = if (deck.isPlaying) accentColor.copy(alpha = 0.5f) else AuraColors.BorderSubtle,
                shape = RoundedCornerShape(10.dp)
            )
            .padding(if (compact) 9.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Track OLED Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("DECK ${deck.deckId.name}", color = accentColor, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    BeatPhaseLeds(barBeat = deck.barBeat, isPlaying = deck.isPlaying, accentColor = accentColor)
                    Text(
                        text = "${deck.track?.displayKey ?: "--"}  •  ${deck.currentSection?.label ?: deck.track?.analysisState?.label ?: "--"}",
                        color = AuraColors.TextMuted,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Text(
                    text = deck.track?.title ?: "Sin pista cargada",
                    color = AuraColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(AuraColors.SurfaceElevated)
                    .clickable(onClick = onOpenLibrary)
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = accentColor, modifier = Modifier.size(13.dp))
                    Text("Cargar", color = AuraColors.TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (compact) {
            RgbWaveformView(
                deck = deck,
                accentColor = accentColor,
                onSeekFraction = { viewModel.seekDeckFraction(deck.deckId, it) },
                modifier = Modifier.fillMaxWidth().height(34.dp)
            )
        }

        StemControlRow(
            deck = deck,
            onToggleVocal = { viewModel.toggleStemVocal(deck.deckId) },
            onToggleMelody = { viewModel.toggleStemMelody(deck.deckId) },
            onToggleBeat = { viewModel.toggleStemBeat(deck.deckId) }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            JogWheelPlatter(
                deck = deck,
                accentColor = accentColor,
                sizeDp = if (compact) 94.dp else 108.dp,
                onNudge = { viewModel.setJogNudge(deck.deckId, it) },
                onTogglePlay = { viewModel.togglePlay(deck.deckId) }
            )

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1.2f)
                            .height(36.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (deck.isPlaying) AuraColors.SyncEmerald else AuraColors.SurfaceElevated)
                            .border(1.dp, if (deck.isPlaying) AuraColors.SyncEmerald else accentColor.copy(alpha = 0.6f), RoundedCornerShape(7.dp))
                            .clickable { viewModel.togglePlay(deck.deckId) }
                    ) {
                        Icon(
                            if (deck.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play",
                            tint = if (deck.isPlaying) Color.Black else accentColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(AuraColors.SurfaceElevated)
                            .border(1.dp, AuraColors.BorderActive, RoundedCornerShape(7.dp))
                            .clickable { viewModel.triggerCue(deck.deckId) }
                    ) {
                        Text("CUE", color = AuraColors.WarnAmber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (deck.syncEnabled) AuraColors.SyncEmerald else AuraColors.SurfaceElevated)
                            .border(1.dp, if (deck.syncEnabled) AuraColors.SyncEmerald else AuraColors.BorderActive, RoundedCornerShape(7.dp))
                            .clickable { viewModel.toggleSync(deck.deckId) }
                    ) {
                        Text("SYNC", color = if (deck.syncEnabled) Color.Black else AuraColors.TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val pct = (deck.playbackRate - 1f) * 100f
                    Text("PITCH ${if (pct >= 0) "+" else ""}${"%.1f".format(pct)}%", color = AuraColors.TextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                    Text("0%", color = accentColor, fontSize = 9.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable { viewModel.setPlaybackRate(deck.deckId, 1.0f) })
                }
                Slider(
                    value = deck.playbackRate,
                    onValueChange = { viewModel.setPlaybackRate(deck.deckId, it) },
                    valueRange = 0.84f..1.16f,
                    colors = SliderDefaults.colors(thumbColor = AuraColors.TextPrimary, activeTrackColor = accentColor, inactiveTrackColor = AuraColors.SurfaceElevated),
                    modifier = Modifier.height(20.dp)
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(1, 2, 4, 8).forEach { beats ->
                        val active = deck.loopActive && deck.loopBeats == beats
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(25.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(if (active) AuraColors.SyncEmerald else Color(0xFF0C0E14))
                                .border(1.dp, if (active) AuraColors.SyncEmerald else AuraColors.BorderSubtle, RoundedCornerShape(5.dp))
                                .clickable { viewModel.toggleLoop(deck.deckId, beats) }
                        ) {
                            Text("${beats}B", color = if (active) Color.Black else AuraColors.TextSecondary, fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        val cues = deck.track?.hotCues.orEmpty()
        if (cues.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                cues.take(4).forEach { cue ->
                    val cCol = Color(cue.colorHex)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(26.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color(0xFF0C0E14))
                            .border(1.dp, cCol.copy(alpha = 0.55f), RoundedCornerShape(5.dp))
                            .clickable { viewModel.jumpToHotCue(deck.deckId, cue.positionMs) }
                    ) {
                        Text("${cue.label} ${formatTimeMs(cue.positionMs)}", color = AuraColors.TextPrimary, fontSize = 8.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun PrecisionMixerModule(
    state: DjConsoleState,
    viewModel: DjViewModel,
    compact: Boolean
) {
    val knobSize = if (compact) 36.dp else 46.dp
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChannelStrip(state.deckA, AuraColors.DeckACyan, knobSize, viewModel, Modifier.weight(1f))

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.width(if (compact) 40.dp else 52.dp)
        ) {
            Text("LEVEL", color = AuraColors.TextMuted, fontSize = 8.sp, letterSpacing = 0.8.sp)
            Row(
                modifier = Modifier.fillMaxWidth().height(if (compact) 136.dp else 180.dp),
                horizontalArrangement = Arrangement.spacedBy(2.5.dp)
            ) {
                VuMeterBar(level = state.deckA.vuLeft, modifier = Modifier.weight(1f).fillMaxHeight())
                VuMeterBar(level = state.masterVuLeft, modifier = Modifier.weight(1f).fillMaxHeight())
                VuMeterBar(level = state.masterVuRight, modifier = Modifier.weight(1f).fillMaxHeight())
                VuMeterBar(level = state.deckB.vuRight, modifier = Modifier.weight(1f).fillMaxHeight())
            }
            Text("${(state.masterVolume * 100).toInt()}%", color = AuraColors.TextSecondary, fontSize = 8.5.sp, fontFamily = FontFamily.Monospace)
        }

        ChannelStrip(state.deckB, AuraColors.DeckBCoral, knobSize, viewModel, Modifier.weight(1f))
    }

    if (!compact) {
        Spacer(Modifier.height(6.dp))
        Text("MASTER OUTPUT", color = AuraColors.TextMuted, fontSize = 9.sp, letterSpacing = 1.sp)
        Slider(
            value = state.masterVolume,
            onValueChange = { viewModel.setMasterVolume(it) },
            valueRange = 0f..1.1f,
            colors = SliderDefaults.colors(thumbColor = AuraColors.TextPrimary, activeTrackColor = AuraColors.AiViolet)
        )
    }
}

@Composable
private fun ChannelStrip(
    deck: DeckUiState,
    accentColor: Color,
    knobSize: androidx.compose.ui.unit.Dp,
    viewModel: DjViewModel,
    modifier: Modifier = Modifier
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier) {
        Text("CH ${deck.deckId.name}", color = accentColor, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
        RotaryDjKnob("HIGH", deck.eqHigh, accentColor = accentColor, isKilled = deck.killHigh, onValueChange = { viewModel.setEqHigh(deck.deckId, it) }, onToggleKill = { viewModel.toggleKillHigh(deck.deckId) }, knobSize = knobSize)
        RotaryDjKnob("MID", deck.eqMid, accentColor = accentColor, isKilled = deck.killMid, onValueChange = { viewModel.setEqMid(deck.deckId, it) }, onToggleKill = { viewModel.toggleKillMid(deck.deckId) }, knobSize = knobSize)
        RotaryDjKnob("LOW", deck.eqLow, accentColor = accentColor, isKilled = deck.killLow, onValueChange = { viewModel.setEqLow(deck.deckId, it) }, onToggleKill = { viewModel.toggleKillLow(deck.deckId) }, knobSize = knobSize)
        RotaryDjKnob("COLOR", deck.filterValue, minVal = -1f, maxVal = 1f, defaultVal = 0f, accentColor = AuraColors.AiViolet, onValueChange = { viewModel.setFilter(deck.deckId, it) }, knobSize = knobSize)
        Slider(
            value = deck.channelVolume,
            onValueChange = { viewModel.setChannelVolume(deck.deckId, it) },
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(thumbColor = AuraColors.TextPrimary, activeTrackColor = accentColor),
            modifier = Modifier.fillMaxWidth(0.85f).height(20.dp)
        )
    }
}

@Composable
private fun StudioFxRackCard(deck: DeckUiState, accentColor: Color, viewModel: DjViewModel) {
    val allFx = BeatFxType.entries.filter { it != BeatFxType.NONE }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("FX RACK  •  DECK ${deck.deckId.name}", color = accentColor, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
            Text(
                text = if (deck.activeFx != BeatFxType.NONE) "${deck.activeFx.label} (${(deck.fxWet * 100).toInt()}%)" else "BYPASS",
                color = if (deck.activeFx != BeatFxType.NONE) AuraColors.AiViolet else AuraColors.TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        // Clean 2-row studio grid of all 14+ effects
        val row1 = allFx.take(8)
        val row2 = allFx.drop(8)
        listOf(row1, row2).forEach { rowFx ->
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                rowFx.forEach { fx ->
                    val active = deck.activeFx == fx
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (active) AuraColors.AiVioletDim else Color(0xFF0C0E14))
                            .border(1.dp, if (active) AuraColors.AiViolet else AuraColors.BorderSubtle, RoundedCornerShape(6.dp))
                            .clickable { viewModel.setBeatFx(deck.deckId, fx) }
                            .padding(horizontal = 11.dp, vertical = 8.dp)
                    ) {
                        Text(fx.label, color = if (active) AuraColors.TextPrimary else AuraColors.TextSecondary, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        Slider(
            value = deck.fxWet,
            onValueChange = { viewModel.setFxWet(deck.deckId, it) },
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(thumbColor = AuraColors.TextPrimary, activeTrackColor = AuraColors.AiViolet)
        )
    }
}

@Composable
private fun AuxDeckCModule(
    state: DjConsoleState,
    viewModel: DjViewModel,
    onOpenLibrary: () -> Unit
) {
    val c = state.deckC
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AuraColors.SurfaceCard)
            .border(1.dp, AuraColors.AuxTeal.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.Layers, contentDescription = null, tint = AuraColors.AuxTeal, modifier = Modifier.size(16.dp))
                Column {
                    Text("DECK C • CANAL AUXILIAR", color = AuraColors.AuxTeal, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    Text(c.track?.title ?: "Sin pista auxiliar", color = AuraColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(AuraColors.SurfaceElevated)
                    .clickable(onClick = onOpenLibrary)
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Text("Cargar C", color = AuraColors.AuxTeal, fontSize = 10.sp, fontWeight = FontWeight.Medium)
            }
        }

        Text(
            text = "Úsalo como puente rítmico en loop, acapella sobre otro beat o capa de tensión. En modo Auto-DJ la IA lo activa solo cuando aporta a la mezcla.",
            color = AuraColors.TextMuted,
            fontSize = 11.sp
        )

        StemControlRow(
            deck = c,
            onToggleVocal = { viewModel.toggleStemVocal(DeckId.C) },
            onToggleMelody = { viewModel.toggleStemMelody(DeckId.C) },
            onToggleBeat = { viewModel.toggleStemBeat(DeckId.C) }
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (c.isPlaying) AuraColors.AuxTeal else AuraColors.SurfaceElevated)
                    .clickable { viewModel.togglePlay(DeckId.C) }
            ) {
                Text(if (c.isPlaying) "PAUSE C" else "PLAY C", color = if (c.isPlaying) Color.Black else AuraColors.TextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (c.syncEnabled) AuraColors.SyncEmerald else AuraColors.SurfaceElevated)
                    .clickable { viewModel.toggleSync(DeckId.C) }
            ) {
                Text("SYNC", color = if (c.syncEnabled) Color.Black else AuraColors.TextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (c.loopActive) AuraColors.WarnAmber else AuraColors.SurfaceElevated)
                    .clickable { viewModel.toggleLoop(DeckId.C, 8) }
            ) {
                Text("LOOP 8B", color = if (c.loopActive) Color.Black else AuraColors.TextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("NIVEL C  ${(state.deckCVolume * 100).toInt()}%", color = AuraColors.AuxTeal, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            Slider(
                value = state.deckCVolume,
                onValueChange = { viewModel.setDeckCMixLevel(it) },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(thumbColor = AuraColors.TextPrimary, activeTrackColor = AuraColors.AuxTeal),
                modifier = Modifier.weight(1f)
            )
        }
    }
}
