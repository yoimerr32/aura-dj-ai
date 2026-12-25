package com.auradj.ai.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.auradj.ai.model.DeckUiState
import com.auradj.ai.ui.theme.AuraColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

fun formatTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60
    val s = totalSec % 60
    return "%d:%02d".format(m, s)
}

/**
 * Pioneer/Rekordbox-inspired 3-band RGB waveform with:
 * - Colored song anatomy strip along the top (INTRO / VOCAL / DROP / CALMITA / GROOVE / OUTRO)
 * - Glowing AI Planned Mix-Point marker showing exact point chosen by AURA AI
 * - Touch-to-seek, active loop region, and Hot Cue pins
 */
@Composable
fun RgbWaveformView(
    deck: DeckUiState,
    accentColor: Color,
    onSeekFraction: (Float) -> Unit,
    plannedMixMs: Long? = null,
    modifier: Modifier = Modifier
) {
    val track = deck.track
    val waveform = track?.waveform.orEmpty()
    val progress = if (deck.durationMs > 0L) (deck.positionMs.toFloat() / deck.durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF0A0D16))
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(8.dp))
            .pointerInput(deck.deckId, deck.durationMs) {
                detectTapGestures { offset ->
                    if (size.width > 0) {
                        onSeekFraction((offset.x / size.width).coerceIn(0f, 1f))
                    }
                }
            }
            .pointerInput(deck.deckId, deck.durationMs) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    if (size.width > 0) {
                        onSeekFraction((change.position.x / size.width).coerceIn(0f, 1f))
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val sectionStripH = 4.dp.toPx()
            val centerY = sectionStripH + (h - sectionStripH) * 0.5f

            // Top song anatomy section color bar (Intro / Vocal / Drop / Calmita / Groove / Outro)
            if (track != null && deck.durationMs > 0L) {
                for (sec in track.sections) {
                    val sx = (sec.startMs.toFloat() / deck.durationMs) * w
                    val ex = (sec.endMs.toFloat() / deck.durationMs) * w
                    drawRect(
                        color = Color(sec.type.colorHex).copy(alpha = 0.85f),
                        topLeft = Offset(sx, 0f),
                        size = Size((ex - sx - 1f).coerceAtLeast(1f), sectionStripH)
                    )
                }
            }

            // Center axis
            drawLine(
                color = Color(0xFF1F283D),
                start = Offset(0f, centerY),
                end = Offset(w, centerY),
                strokeWidth = 1f
            )

            // Active loop highlight
            if (deck.loopActive && deck.durationMs > 0L) {
                val loopStartX = (deck.loopStartMs.toFloat() / deck.durationMs) * w
                val loopEndX = (deck.loopEndMs.toFloat() / deck.durationMs) * w
                drawRect(
                    color = AuraColors.SyncEmerald.copy(alpha = 0.24f),
                    topLeft = Offset(loopStartX, sectionStripH),
                    size = Size((loopEndX - loopStartX).coerceAtLeast(2f), h - sectionStripH)
                )
            }

            // 3-Band RGB Waveform Columns
            if (waveform.isNotEmpty()) {
                val n = waveform.size
                val colW = w / n.toFloat()
                val barW = (colW * 0.78f).coerceAtLeast(1.2f)
                val maxAmp = (h - sectionStripH) * 0.46f

                for (i in 0 until n) {
                    val col = waveform[i]
                    val x = i * colW
                    val frac = i.toFloat() / n.toFloat()
                    val playedAlpha = if (frac <= progress) 0.38f else 0.96f

                    val lowH = col.low * maxAmp
                    drawLine(
                        color = Color(0xFFFF4D4F).copy(alpha = playedAlpha * 0.86f),
                        start = Offset(x, centerY - lowH),
                        end = Offset(x, centerY + lowH),
                        strokeWidth = barW
                    )
                    val midH = col.mid * maxAmp * 0.78f
                    drawLine(
                        color = accentColor.copy(alpha = playedAlpha * 0.90f),
                        start = Offset(x, centerY - midH),
                        end = Offset(x, centerY + midH),
                        strokeWidth = barW * 0.82f
                    )
                    val highH = col.high * maxAmp * 0.48f
                    drawLine(
                        color = Color(0xFFE0F2FE).copy(alpha = playedAlpha * 0.80f),
                        start = Offset(x, centerY - highH),
                        end = Offset(x, centerY + highH),
                        strokeWidth = barW * 0.55f
                    )
                }
            }

            // AI Planned Mix-Point Glowing Laser Line
            if (plannedMixMs != null && deck.durationMs > 0L && plannedMixMs > 0L) {
                val mixX = (plannedMixMs.toFloat() / deck.durationMs).coerceIn(0f, 1f) * w
                drawLine(
                    color = AuraColors.AiViolet,
                    start = Offset(mixX, 0f),
                    end = Offset(mixX, h),
                    strokeWidth = 2.6f
                )
                drawCircle(
                    color = AuraColors.AiViolet,
                    radius = 4.5f,
                    center = Offset(mixX, h - 5f)
                )
            }

            // Playhead
            val playX = progress * w
            drawLine(
                color = Color.White,
                start = Offset(playX, 0f),
                end = Offset(playX, h),
                strokeWidth = 2.4f
            )
            drawCircle(
                color = accentColor,
                radius = 4f,
                center = Offset(playX, sectionStripH + 2f)
            )
        }
    }
}

/**
 * Live 3-Stem Isolation Pads (VOCAL / INST / BEAT) reflecting both manual taps and real-time AI stem moves!
 */
@Composable
fun StemControlRow(
    deck: DeckUiState,
    onToggleVocal: () -> Unit,
    onToggleMelody: () -> Unit,
    onToggleBeat: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        StemPill(
            label = if (compact) "VOZ" else "VOCAL",
            level = deck.stemVocal,
            activeColor = AuraColors.AiViolet,
            onClick = onToggleVocal,
            modifier = Modifier.weight(1f)
        )
        StemPill(
            label = if (compact) "INST" else "MELODY",
            level = deck.stemMelody,
            activeColor = AuraColors.DeckACyan,
            onClick = onToggleMelody,
            modifier = Modifier.weight(1f)
        )
        StemPill(
            label = "BEAT",
            level = deck.stemBeat,
            activeColor = AuraColors.DeckBCoral,
            onClick = onToggleBeat,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun StemPill(
    label: String,
    level: Float,
    activeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val active = level > 0.25f
    val pct = (level * 100f).toInt().coerceIn(0, 100)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(24.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) activeColor.copy(alpha = 0.22f + level * 0.25f) else Color(0xFF0E1320))
            .border(
                width = 1.dp,
                color = if (active) activeColor.copy(alpha = 0.85f) else AuraColors.BorderSubtle,
                shape = RoundedCornerShape(6.dp)
            )
            .clickable(onClick = onClick)
    ) {
        Text(
            text = if (active) "$label" else "$label ✕",
            color = if (active) Color.White else AuraColors.TextMuted,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

@Composable
fun JogWheelPlatter(
    deck: DeckUiState,
    accentColor: Color,
    sizeDp: Dp = 120.dp,
    onNudge: (Float) -> Unit,
    onTogglePlay: () -> Unit,
    modifier: Modifier = Modifier
) {
    val beatGlow = if (deck.isPlaying) (1f - deck.beatPhase).coerceIn(0.15f, 1f) else 0.12f

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(sizeDp)
            .clip(CircleShape)
            .pointerInput(deck.deckId) {
                detectTapGestures(onDoubleTap = { onTogglePlay() })
            }
            .pointerInput(deck.deckId) {
                detectDragGestures(
                    onDragEnd = { onNudge(0f) },
                    onDragCancel = { onNudge(0f) },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val nudge = ((dragAmount.x - dragAmount.y * 0.5f) / 38f).coerceIn(-0.30f, 0.30f)
                        onNudge(nudge)
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val r = size.minDimension * 0.5f
            val center = Offset(size.width * 0.5f, size.height * 0.5f)

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        (if (deck.isBackspinning) AuraColors.AiViolet else accentColor).copy(alpha = 0.28f * beatGlow),
                        Color.Transparent
                    ),
                    center = center,
                    radius = r
                ),
                radius = r,
                center = center
            )

            drawCircle(color = Color(0xFF141926), radius = r * 0.94f, center = center)
            drawCircle(
                color = (if (deck.isBackspinning) AuraColors.AiViolet else accentColor).copy(alpha = if (deck.isPlaying) 0.88f else 0.32f),
                radius = r * 0.93f,
                center = center,
                style = Stroke(width = 3.2f)
            )

            rotate(degrees = deck.platterAngleDeg, pivot = center) {
                for (ring in listOf(0.84f, 0.76f, 0.68f, 0.60f)) {
                    drawCircle(
                        color = Color(0xFF232C42),
                        radius = r * ring,
                        center = center,
                        style = Stroke(width = 1.2f)
                    )
                }
                drawLine(
                    color = if (deck.isBackspinning) AuraColors.AiViolet else accentColor,
                    start = Offset(center.x, center.y - r * 0.54f),
                    end = Offset(center.x, center.y - r * 0.89f),
                    strokeWidth = 4.2f,
                    cap = StrokeCap.Round
                )
            }

            val progress = if (deck.durationMs > 0L) (deck.positionMs.toFloat() / deck.durationMs).coerceIn(0f, 1f) else 0f
            drawArc(
                color = accentColor,
                startAngle = -90f,
                sweepAngle = 360f * progress,
                useCenter = false,
                topLeft = Offset(center.x - r * 0.51f, center.y - r * 0.51f),
                size = Size(r * 1.02f, r * 1.02f),
                style = Stroke(width = 3.5f, cap = StrokeCap.Round)
            )

            drawCircle(color = Color(0xFF0A0D16), radius = r * 0.47f, center = center)
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "%.1f".format(deck.effectiveBpm),
                color = if (deck.syncEnabled) AuraColors.SyncEmerald else Color.White,
                fontSize = (sizeDp.value * 0.13f).coerceIn(10f, 16f).sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = deck.currentSection.label,
                color = Color(deck.currentSection.colorHex),
                fontSize = (sizeDp.value * 0.08f).coerceIn(7.5f, 10.5f).sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = formatTimeMs(deck.positionMs),
                color = AuraColors.TextSecondary,
                fontSize = (sizeDp.value * 0.075f).coerceIn(8f, 10.5f).sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
fun RotaryDjKnob(
    label: String,
    value: Float,
    minVal: Float = 0f,
    maxVal: Float = 1f,
    defaultVal: Float = 0.5f,
    accentColor: Color,
    isKilled: Boolean = false,
    onValueChange: (Float) -> Unit,
    onToggleKill: (() -> Unit)? = null,
    knobSize: Dp = 44.dp,
    modifier: Modifier = Modifier
) {
    val norm = ((value - minVal) / (maxVal - minVal)).coerceIn(0f, 1f)
    val defaultNorm = ((defaultVal - minVal) / (maxVal - minVal)).coerceIn(0f, 1f)
    var dragAccum by remember(value) { mutableFloatStateOf(norm) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(knobSize)
                .pointerInput(minVal, maxVal, defaultVal) {
                    detectTapGestures(onDoubleTap = { onValueChange(defaultVal) })
                }
                .pointerInput(minVal, maxVal) {
                    detectDragGestures(
                        onDragStart = { dragAccum = ((value - minVal) / (maxVal - minVal)).coerceIn(0f, 1f) },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragAccum = (dragAccum - dragAmount.y / 120f).coerceIn(0f, 1f)
                            onValueChange(minVal + dragAccum * (maxVal - minVal))
                        }
                    )
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pad = 4.dp.toPx()
                val arcSize = Size(size.width - pad * 2, size.height - pad * 2)
                val topLeft = Offset(pad, pad)

                drawArc(
                    color = Color(0xFF232C42),
                    startAngle = 135f,
                    sweepAngle = 270f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                )

                val activeColor = if (isKilled) AuraColors.PeakRed else accentColor
                val startAng = 135f + defaultNorm * 270f
                val sweep = (norm - defaultNorm) * 270f
                if (abs(sweep) > 1f) {
                    drawArc(
                        color = activeColor,
                        startAngle = startAng,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                val r = size.minDimension * 0.34f
                drawCircle(color = Color(0xFF1A2234), radius = r, center = center)
                drawCircle(
                    color = if (isKilled) AuraColors.PeakRed else Color(0xFF334155),
                    radius = r,
                    center = center,
                    style = Stroke(width = 1.5f)
                )

                val angleRad = ((135f + norm * 270f) * PI / 180.0)
                val tipX = center.x + (cos(angleRad) * r * 0.85f).toFloat()
                val tipY = center.y + (sin(angleRad) * r * 0.85f).toFloat()
                drawLine(
                    color = if (isKilled) AuraColors.PeakRed else Color.White,
                    start = center,
                    end = Offset(tipX, tipY),
                    strokeWidth = 2.4f,
                    cap = StrokeCap.Round
                )
            }
        }

        if (onToggleKill != null) {
            Text(
                text = if (isKilled) "KILL" else label,
                color = if (isKilled) AuraColors.PeakRed else AuraColors.TextSecondary,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (isKilled) AuraColors.PeakRed.copy(alpha = 0.2f) else Color.Transparent)
                    .clickable { onToggleKill() }
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
        } else {
            Text(text = label, color = AuraColors.TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun VuMeterBar(level: Float, modifier: Modifier = Modifier, segments: Int = 10) {
    val active = (level.coerceIn(0f, 1f) * segments).toInt()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = modifier) {
        for (i in segments - 1 downTo 0) {
            val lit = i < active
            val segColor = when {
                i >= segments - 2 -> AuraColors.PeakRed
                i >= segments - 4 -> AuraColors.WarnAmber
                else -> AuraColors.SyncEmerald
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(if (lit) segColor else Color(0xFF1A2233))
            )
        }
    }
}

@Composable
fun BeatPhaseLeds(barBeat: Int, isPlaying: Boolean, accentColor: Color, modifier: Modifier = Modifier) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        for (b in 0 until 4) {
            val active = isPlaying && barBeat == b
            val color = when {
                active && b == 0 -> Color.White
                active -> accentColor
                else -> Color(0xFF232C42)
            }
            Box(
                modifier = Modifier
                    .size(width = if (b == 0) 10.dp else 7.dp, height = 5.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(color)
            )
        }
    }
}

@Composable
fun ProCrossfader(
    value: Float,
    isAiDriven: Boolean,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val norm = ((value + 1f) * 0.5f).coerceIn(0f, 1f)

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("A", color = AuraColors.DeckACyan, fontSize = 11.sp, fontWeight = FontWeight.Black)
            Text(
                text = if (isAiDriven) "⚡ CROSSFADER IA EN VIVO" else "CROSSFADER",
                color = if (isAiDriven) AuraColors.AiViolet else AuraColors.TextMuted,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            Text("B", color = AuraColors.DeckBCoral, fontSize = 11.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF0B0F1A))
                .border(
                    width = if (isAiDriven) 1.5.dp else 1.dp,
                    color = if (isAiDriven) AuraColors.AiViolet else AuraColors.BorderSubtle,
                    shape = RoundedCornerShape(10.dp)
                )
                .pointerInput(Unit) {
                    detectTapGestures { pos ->
                        if (size.width > 0) onValueChange(((pos.x / size.width) * 2f - 1f).coerceIn(-1f, 1f))
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        if (size.width > 0) onValueChange(((change.position.x / size.width) * 2f - 1f).coerceIn(-1f, 1f))
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val padX = 22.dp.toPx()
                val usableW = (size.width - padX * 2).coerceAtLeast(1f)
                val centerY = size.height * 0.5f

                for (t in 0..8) {
                    val tx = padX + (usableW * t / 8f)
                    val tickH = if (t == 4) 10.dp.toPx() else 5.dp.toPx()
                    drawLine(
                        color = if (t == 4) Color.White.copy(alpha = 0.45f) else Color(0xFF2B3652),
                        start = Offset(tx, centerY - tickH),
                        end = Offset(tx, centerY + tickH),
                        strokeWidth = 1.5f
                    )
                }

                drawRoundRect(
                    color = Color(0xFF172033),
                    topLeft = Offset(padX, centerY - 3.dp.toPx()),
                    size = Size(usableW, 6.dp.toPx()),
                    cornerRadius = CornerRadius(4f, 4f)
                )

                val thumbX = padX + norm * usableW
                drawRoundRect(
                    color = AuraColors.DeckACyan.copy(alpha = 0.55f),
                    topLeft = Offset(padX, centerY - 2.dp.toPx()),
                    size = Size((thumbX - padX).coerceAtLeast(0f), 4.dp.toPx()),
                    cornerRadius = CornerRadius(3f, 3f)
                )
                drawRoundRect(
                    color = AuraColors.DeckBCoral.copy(alpha = 0.55f),
                    topLeft = Offset(thumbX, centerY - 2.dp.toPx()),
                    size = Size((padX + usableW - thumbX).coerceAtLeast(0f), 4.dp.toPx()),
                    cornerRadius = CornerRadius(3f, 3f)
                )

                val capW = 28.dp.toPx()
                val capH = 24.dp.toPx()
                drawRoundRect(
                    color = if (isAiDriven) AuraColors.AiViolet else Color(0xFFE2E8F0),
                    topLeft = Offset(thumbX - capW / 2f, centerY - capH / 2f),
                    size = Size(capW, capH),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                )
                drawLine(
                    color = Color(0xFF0A0D16),
                    start = Offset(thumbX, centerY - capH * 0.36f),
                    end = Offset(thumbX, centerY + capH * 0.36f),
                    strokeWidth = 2.6f,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
