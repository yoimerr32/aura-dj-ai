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
 * Precision 3-Band Studio Waveform with subtle song-section strip and AI mix-point line.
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
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF0C0E14))
            .border(1.dp, AuraColors.BorderSubtle, RoundedCornerShape(6.dp))
            .pointerInput(deck.deckId, deck.durationMs) {
                detectTapGestures { offset ->
                    if (size.width > 0) onSeekFraction((offset.x / size.width).coerceIn(0f, 1f))
                }
            }
            .pointerInput(deck.deckId, deck.durationMs) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    if (size.width > 0) onSeekFraction((change.position.x / size.width).coerceIn(0f, 1f))
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val stripH = 2.5.dp.toPx()
            val centerY = stripH + (h - stripH) * 0.5f

            // Subtle section structure hairline at top
            if (track != null && deck.durationMs > 0L) {
                for (sec in track.sections) {
                    val sx = (sec.startMs.toFloat() / deck.durationMs) * w
                    val ex = (sec.endMs.toFloat() / deck.durationMs) * w
                    drawRect(
                        color = Color(sec.type.colorHex).copy(alpha = 0.65f),
                        topLeft = Offset(sx, 0f),
                        size = Size((ex - sx - 1.5f).coerceAtLeast(1f), stripH)
                    )
                }
            }

            // Center line
            drawLine(
                color = Color(0xFF1D2230),
                start = Offset(0f, centerY),
                end = Offset(w, centerY),
                strokeWidth = 1f
            )

            // Active loop window
            if (deck.loopActive && deck.durationMs > 0L) {
                val loopStartX = (deck.loopStartMs.toFloat() / deck.durationMs) * w
                val loopEndX = (deck.loopEndMs.toFloat() / deck.durationMs) * w
                drawRect(
                    color = AuraColors.SyncEmerald.copy(alpha = 0.18f),
                    topLeft = Offset(loopStartX, stripH),
                    size = Size((loopEndX - loopStartX).coerceAtLeast(2f), h - stripH)
                )
            }

            // Waveform bars (clean high-resolution frequency coloring)
            if (waveform.isNotEmpty()) {
                val n = waveform.size
                val colW = w / n.toFloat()
                val barW = (colW * 0.72f).coerceAtLeast(1.1f)
                val maxAmp = (h - stripH) * 0.44f

                for (i in 0 until n) {
                    val col = waveform[i]
                    val x = i * colW
                    val frac = i.toFloat() / n.toFloat()
                    val alpha = if (frac <= progress) 0.34f else 0.92f

                    val lowH = col.low * maxAmp
                    drawLine(
                        color = accentColor.copy(alpha = alpha * 0.55f),
                        start = Offset(x, centerY - lowH),
                        end = Offset(x, centerY + lowH),
                        strokeWidth = barW
                    )
                    val midH = col.mid * maxAmp * 0.78f
                    drawLine(
                        color = accentColor.copy(alpha = alpha * 0.92f),
                        start = Offset(x, centerY - midH),
                        end = Offset(x, centerY + midH),
                        strokeWidth = barW * 0.76f
                    )
                    val hiH = col.high * maxAmp * 0.44f
                    drawLine(
                        color = Color(0xFFE2E8F0).copy(alpha = alpha * 0.65f),
                        start = Offset(x, centerY - hiH),
                        end = Offset(x, centerY + hiH),
                        strokeWidth = barW * 0.45f
                    )
                }
            }

            // AI planned transition cue marker
            if (plannedMixMs != null && deck.durationMs > 0L && plannedMixMs > 0L) {
                val mixX = (plannedMixMs.toFloat() / deck.durationMs).coerceIn(0f, 1f) * w
                drawLine(
                    color = AuraColors.AiViolet.copy(alpha = 0.85f),
                    start = Offset(mixX, 0f),
                    end = Offset(mixX, h),
                    strokeWidth = 1.8f
                )
            }

            // Crisp playhead needle
            val playX = progress * w
            drawLine(
                color = Color.White,
                start = Offset(playX, 0f),
                end = Offset(playX, h),
                strokeWidth = 2f
            )
        }
    }
}

/**
 * Refined hardware-style Stem Isolation toggles (VOCAL / INST / BEAT).
 */
@Composable
fun StemControlRow(
    deck: DeckUiState,
    onToggleVocal: () -> Unit,
    onToggleMelody: () -> Unit,
    onToggleBeat: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        StemHardwareButton("VOCAL", deck.stemVocal, AuraColors.AiViolet, onToggleVocal, Modifier.weight(1f))
        StemHardwareButton("INST", deck.stemMelody, AuraColors.DeckACyan, onToggleMelody, Modifier.weight(1f))
        StemHardwareButton("BEAT", deck.stemBeat, AuraColors.DeckBCoral, onToggleBeat, Modifier.weight(1f))
    }
}

@Composable
private fun StemHardwareButton(
    label: String,
    level: Float,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val active = level > 0.25f
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(26.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(if (active) AuraColors.SurfaceElevated else Color(0xFF0C0E14))
            .border(
                width = 1.dp,
                color = if (active) accent.copy(alpha = 0.55f) else AuraColors.BorderSubtle,
                shape = RoundedCornerShape(5.dp)
            )
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(if (active) accent else AuraColors.TextMuted.copy(alpha = 0.4f))
            )
            Text(
                text = label,
                color = if (active) AuraColors.TextPrimary else AuraColors.TextMuted,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.5.sp
            )
        }
    }
}

/**
 * Machined Brushed-Metal CDJ-3000 Style Jog Wheel with precision OLED center readout.
 */
@Composable
fun JogWheelPlatter(
    deck: DeckUiState,
    accentColor: Color,
    sizeDp: Dp = 112.dp,
    onNudge: (Float) -> Unit,
    onTogglePlay: () -> Unit,
    modifier: Modifier = Modifier
) {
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

            // Outer machined aluminum rim
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF1F2430), Color(0xFF10131A)),
                    center = center,
                    radius = r
                ),
                radius = r * 0.96f,
                center = center
            )
            drawCircle(
                color = if (deck.isPlaying) accentColor.copy(alpha = 0.72f) else AuraColors.BorderActive,
                radius = r * 0.95f,
                center = center,
                style = Stroke(width = 1.8.dp.toPx())
            )

            // Brushed concentric vinyl grooves + precision strobe needle
            rotate(degrees = deck.platterAngleDeg, pivot = center) {
                for (ring in listOf(0.86f, 0.79f, 0.72f, 0.65f)) {
                    drawCircle(
                        color = Color(0xFF232836),
                        radius = r * ring,
                        center = center,
                        style = Stroke(width = 1f)
                    )
                }
                drawLine(
                    color = if (deck.isBackspinning) AuraColors.AiViolet else Color.White,
                    start = Offset(center.x, center.y - r * 0.57f),
                    end = Offset(center.x, center.y - r * 0.90f),
                    strokeWidth = 2.6.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Progress ring around center OLED
            val progress = if (deck.durationMs > 0L) (deck.positionMs.toFloat() / deck.durationMs).coerceIn(0f, 1f) else 0f
            drawCircle(
                color = Color(0xFF1C202B),
                radius = r * 0.54f,
                center = center,
                style = Stroke(width = 2.5.dp.toPx())
            )
            drawArc(
                color = accentColor,
                startAngle = -90f,
                sweepAngle = 360f * progress,
                useCenter = false,
                topLeft = Offset(center.x - r * 0.54f, center.y - r * 0.54f),
                size = Size(r * 1.08f, r * 1.08f),
                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
            )

            // Matte OLED screen
            drawCircle(color = Color(0xFF0A0C11), radius = r * 0.49f, center = center)
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "%.1f".format(deck.effectiveBpm),
                color = if (deck.syncEnabled) AuraColors.SyncEmerald else AuraColors.TextPrimary,
                fontSize = (sizeDp.value * 0.13f).coerceIn(10f, 15f).sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = deck.track?.camelotKey ?: "--",
                color = accentColor,
                fontSize = (sizeDp.value * 0.085f).coerceIn(8f, 10.5f).sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = formatTimeMs(deck.positionMs),
                color = AuraColors.TextMuted,
                fontSize = (sizeDp.value * 0.078f).coerceIn(8f, 10f).sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

/**
 * Machined Studio Rotary Knob (vertical drag to turn, double-tap to snap to 12 o'clock).
 */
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

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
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

                // Track arc
                drawArc(
                    color = Color(0xFF232836),
                    startAngle = 135f,
                    sweepAngle = 270f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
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
                        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                // Machined knob cap
                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                val r = size.minDimension * 0.34f
                drawCircle(color = Color(0xFF1A1E28), radius = r, center = center)
                drawCircle(
                    color = if (isKilled) AuraColors.PeakRed else Color(0xFF343B4E),
                    radius = r,
                    center = center,
                    style = Stroke(width = 1.2f)
                )

                val angleRad = ((135f + norm * 270f) * PI / 180.0)
                val tipX = center.x + (cos(angleRad) * r * 0.82f).toFloat()
                val tipY = center.y + (sin(angleRad) * r * 0.82f).toFloat()
                drawLine(
                    color = if (isKilled) AuraColors.PeakRed else Color.White,
                    start = center,
                    end = Offset(tipX, tipY),
                    strokeWidth = 2f,
                    cap = StrokeCap.Round
                )
            }
        }

        if (onToggleKill != null) {
            Text(
                text = if (isKilled) "KILL" else label,
                color = if (isKilled) AuraColors.PeakRed else AuraColors.TextSecondary,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.5.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (isKilled) AuraColors.PeakRed.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable { onToggleKill() }
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
        } else {
            Text(label, color = AuraColors.TextSecondary, fontSize = 8.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
        }
    }
}

@Composable
fun VuMeterBar(level: Float, modifier: Modifier = Modifier, segments: Int = 12) {
    val active = (level.coerceIn(0f, 1f) * segments).toInt()
    Column(verticalArrangement = Arrangement.spacedBy(1.5.dp), modifier = modifier) {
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
                    .clip(RoundedCornerShape(1.dp))
                    .background(if (lit) segColor else Color(0xFF1A1E29))
            )
        }
    }
}

@Composable
fun BeatPhaseLeds(barBeat: Int, isPlaying: Boolean, accentColor: Color, modifier: Modifier = Modifier) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        for (b in 0 until 4) {
            val active = isPlaying && barBeat == b
            val color = when {
                active && b == 0 -> Color.White
                active -> accentColor
                else -> Color(0xFF232836)
            }
            Box(
                modifier = Modifier
                    .size(width = if (b == 0) 9.dp else 6.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
        }
    }
}

/**
 * Precision Machined Crossfader with subtle motorized AI indicator.
 */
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
            Text("A", color = AuraColors.DeckACyan, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text(
                text = if (isAiDriven) "CROSSFADER • AUTO" else "CROSSFADER",
                color = if (isAiDriven) AuraColors.AiViolet else AuraColors.TextMuted,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp
            )
            Text("B", color = AuraColors.DeckBCoral, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF0B0D13))
                .border(
                    width = 1.dp,
                    color = if (isAiDriven) AuraColors.AiViolet.copy(alpha = 0.65f) else AuraColors.BorderSubtle,
                    shape = RoundedCornerShape(8.dp)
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
                val padX = 20.dp.toPx()
                val usableW = (size.width - padX * 2).coerceAtLeast(1f)
                val centerY = size.height * 0.5f

                for (t in 0..8) {
                    val tx = padX + (usableW * t / 8f)
                    val tickH = if (t == 4) 8.dp.toPx() else 4.dp.toPx()
                    drawLine(
                        color = if (t == 4) Color(0xFF525B73) else Color(0xFF252A38),
                        start = Offset(tx, centerY - tickH),
                        end = Offset(tx, centerY + tickH),
                        strokeWidth = 1.2f
                    )
                }

                drawRoundRect(
                    color = Color(0xFF161A24),
                    topLeft = Offset(padX, centerY - 2.dp.toPx()),
                    size = Size(usableW, 4.dp.toPx()),
                    cornerRadius = CornerRadius(3f, 3f)
                )

                val thumbX = padX + norm * usableW
                val capW = 26.dp.toPx()
                val capH = 22.dp.toPx()
                drawRoundRect(
                    color = Color(0xFF2A3040),
                    topLeft = Offset(thumbX - capW / 2f, centerY - capH / 2f),
                    size = Size(capW, capH),
                    cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
                )
                drawRoundRect(
                    color = if (isAiDriven) AuraColors.AiViolet else Color(0xFF64748B),
                    topLeft = Offset(thumbX - capW / 2f, centerY - capH / 2f),
                    size = Size(capW, capH),
                    cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
                    style = Stroke(width = 1.2f)
                )
                drawLine(
                    color = Color.White,
                    start = Offset(thumbX, centerY - capH * 0.34f),
                    end = Offset(thumbX, centerY + capH * 0.34f),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
