package com.nexo.transvideo.feature.dubbing.impl.studio.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.ColorWheelValue
import com.nexo.transvideo.core.model.ToneCurves
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal enum class ToneCurveChannel(val labelRes: Int, val color: Color) {
    LUMA(R.string.dubbing_grade_curve_luma, Color(0xFFE5E7EB)),
    RED(R.string.dubbing_grade_curve_red, Color(0xFFEF4444)),
    GREEN(R.string.dubbing_grade_curve_green, Color(0xFF22C55E)),
    BLUE(R.string.dubbing_grade_curve_blue, Color(0xFF3B82F6)),
}

@Composable
internal fun ColorWheelsSection(
    adj: ColorAdjustments,
    enabled: Boolean,
    onUpdate: (ColorAdjustments) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SingleColorWheelCard(
            label = stringResource(R.string.dubbing_grade_wheel_shadows),
            value = adj.wheels.shadows,
            enabled = enabled,
            tagSuffix = "shadows",
            onChange = { next ->
                onUpdate(adj.copy(wheels = adj.wheels.copy(shadows = next)))
            },
        )
        SingleColorWheelCard(
            label = stringResource(R.string.dubbing_grade_wheel_midtones),
            value = adj.wheels.midtones,
            enabled = enabled,
            tagSuffix = "midtones",
            onChange = { next ->
                onUpdate(adj.copy(wheels = adj.wheels.copy(midtones = next)))
            },
        )
        SingleColorWheelCard(
            label = stringResource(R.string.dubbing_grade_wheel_highlights),
            value = adj.wheels.highlights,
            enabled = enabled,
            tagSuffix = "highlights",
            onChange = { next ->
                onUpdate(adj.copy(wheels = adj.wheels.copy(highlights = next)))
            },
        )
    }
}

@Composable
private fun SingleColorWheelCard(
    label: String,
    value: ColorWheelValue,
    enabled: Boolean,
    tagSuffix: String,
    onChange: (ColorWheelValue) -> Unit,
) {
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    val bgColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val isDefault = value == ColorWheelValue()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = String.format(Locale.US, "R%+.2f G%+.2f B%+.2f", value.r, value.g, value.b),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!isDefault && enabled) {
                    TextButton(
                        onClick = { onChange(ColorWheelValue()) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("grade_wheel_reset_$tagSuffix"),
                    ) {
                        Text(stringResource(R.string.dubbing_grade_wheel_reset))
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ColorWheelDisc(
                value = value,
                enabled = enabled,
                onRgbChange = { r, g, b -> onChange(value.copy(r = r, g = g, b = b)) },
                modifier = Modifier
                    .size(92.dp)
                    .testTag("grade_wheel_$tagSuffix"),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.dubbing_grade_wheel_luma, value.luminance),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary,
                )
                Slider(
                    value = value.luminance.coerceIn(-1f, 1f),
                    onValueChange = { onChange(value.copy(luminance = it)) },
                    valueRange = -1f..1f,
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("grade_wheel_luma_$tagSuffix"),
                )
            }
        }
    }
}

@Composable
private fun ColorWheelDisc(
    value: ColorWheelValue,
    enabled: Boolean,
    onRgbChange: (Float, Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val ringColor = MaterialTheme.colorScheme.outlineVariant

    fun applyTouch(pos: Offset) {
        if (!enabled || boxSize.width <= 0 || boxSize.height <= 0) return
        val cx = boxSize.width / 2f
        val cy = boxSize.height / 2f
        val radius = (minOf(boxSize.width, boxSize.height) / 2f - 6f).coerceAtLeast(1f)
        val dx = pos.x - cx
        val dy = pos.y - cy
        val dist = hypot(dx, dy).coerceAtMost(radius) / radius
        val angle = atan2(dy, dx)
        // Map wheel angle onto zero-sum RGB tint vector matching GLSL shader (-1..1 range).
        val r = (cos(angle) * dist).coerceIn(-1f, 1f)
        val g = (cos(angle - (2.0 * PI / 3.0).toFloat()) * dist).coerceIn(-1f, 1f)
        val b = (cos(angle + (2.0 * PI / 3.0).toFloat()) * dist).coerceIn(-1f, 1f)
        onRgbChange(r, g, b)
    }

    // Reconstruct puck XY from stored RGB vector.
    val puckXNorm = ((value.r - 0.5f * (value.g + value.b)) * (2f / 3f)).coerceIn(-1f, 1f)
    val puckYNorm = (((value.g - value.b) * (0.8660254f)) * (2f / 3f)).coerceIn(-1f, 1f)

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .onSizeChanged { boxSize = it }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset -> applyTouch(offset) }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectDragGestures { change, _ ->
                    change.consume()
                    applyTouch(change.position)
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.minDimension / 2f - 3f
            val center = Offset(size.width / 2f, size.height / 2f)
            val sweepColors = listOf(
                Color(0xFFFF4D4D),
                Color(0xFFFFE04D),
                Color(0xFF4DFF88),
                Color(0xFF2DD4BF),
                Color(0xFF4D88FF),
                Color(0xFF9D4DFF),
                Color(0xFFFF4D4D),
            )
            drawCircle(
                brush = Brush.sweepGradient(sweepColors, center = center),
                radius = radius,
                center = center,
                alpha = if (enabled) 0.9f else 0.45f,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF2A3142), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
            drawCircle(
                color = ringColor,
                radius = radius,
                center = center,
                style = Stroke(width = 2f),
            )
            val puck = Offset(
                center.x + puckXNorm * (radius - 6f),
                center.y + puckYNorm * (radius - 6f),
            )
            drawCircle(color = Color.White, radius = 8f, center = puck)
            drawCircle(color = Color(0xFF0D1017), radius = 8f, center = puck, style = Stroke(width = 2f))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToneCurvesSection(
    adj: ColorAdjustments,
    enabled: Boolean,
    onUpdate: (ColorAdjustments) -> Unit,
) {
    var activeChannel by remember { mutableStateOf(ToneCurveChannel.LUMA) }
    val rawPoints = when (activeChannel) {
        ToneCurveChannel.LUMA -> adj.curves.lumaPoints
        ToneCurveChannel.RED -> adj.curves.redPoints
        ToneCurveChannel.GREEN -> adj.curves.greenPoints
        ToneCurveChannel.BLUE -> adj.curves.bluePoints
    }
    val points = remember(rawPoints) { parseCurvePairs(rawPoints) }
    var activeDragIndex by remember { mutableStateOf(-1) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val surfaceBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val strokeColor = if (activeChannel == ToneCurveChannel.LUMA) {
        MaterialTheme.colorScheme.onSurface
    } else {
        activeChannel.color
    }

    fun writeChannelPoints(pairs: List<Pair<Float, Float>>) {
        val flat = pairs.sortedBy { it.first }.flatMap { listOf(it.first.coerceIn(0f, 1f), it.second.coerceIn(0f, 1f)) }
        val nextCurves = when (activeChannel) {
            ToneCurveChannel.LUMA -> adj.curves.copy(lumaPoints = flat)
            ToneCurveChannel.RED -> adj.curves.copy(redPoints = flat)
            ToneCurveChannel.GREEN -> adj.curves.copy(greenPoints = flat)
            ToneCurveChannel.BLUE -> adj.curves.copy(bluePoints = flat)
        }
        onUpdate(adj.copy(curves = nextCurves))
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ToneCurveChannel.entries.forEach { ch ->
                FilterChip(
                    selected = activeChannel == ch,
                    enabled = enabled,
                    onClick = { activeChannel = ch },
                    label = { Text(stringResource(ch.labelRes), maxLines = 1) },
                    shape = NexoShapes.Control,
                    modifier = Modifier.testTag("grade_curve_ch_${ch.name}"),
                )
            }
        }
        Text(
            text = stringResource(R.string.dubbing_grade_curve_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(surfaceBg)
                .border(1.dp, gridColor, RoundedCornerShape(16.dp))
                .onSizeChanged { canvasSize = it }
                .pointerInput(enabled, activeChannel, points) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        if (canvasSize.width <= 0 || canvasSize.height <= 0) return@detectTapGestures
                        if (points.size >= 7) return@detectTapGestures
                        val nx = (offset.x / canvasSize.width).coerceIn(0.02f, 0.98f)
                        val ny = (1f - offset.y / canvasSize.height).coerceIn(0f, 1f)
                        val tooClose = points.any { hypot(it.first - nx, it.second - ny) < 0.08f }
                        if (!tooClose) {
                            writeChannelPoints(points + (nx to ny))
                        }
                    }
                }
                .pointerInput(enabled, activeChannel, points) {
                    if (!enabled) return@pointerInput
                    detectDragGestures(
                        onDragStart = { start ->
                            if (canvasSize.width <= 0 || canvasSize.height <= 0) return@detectDragGestures
                            val nx = start.x / canvasSize.width
                            val ny = 1f - start.y / canvasSize.height
                            var bestIdx = -1
                            var bestDist = 0.14f
                            points.forEachIndexed { i, p ->
                                val d = hypot(p.first - nx, p.second - ny)
                                if (d < bestDist) {
                                    bestDist = d
                                    bestIdx = i
                                }
                            }
                            activeDragIndex = bestIdx
                        },
                        onDragEnd = { activeDragIndex = -1 },
                        onDragCancel = { activeDragIndex = -1 },
                        onDrag = { change, _ ->
                            val idx = activeDragIndex
                            if (idx !in points.indices || canvasSize.width <= 0 || canvasSize.height <= 0) return@detectDragGestures
                            change.consume()
                            val nx = (change.position.x / canvasSize.width).coerceIn(0f, 1f)
                            val ny = (1f - change.position.y / canvasSize.height).coerceIn(0f, 1f)
                            val updated = points.toMutableList()
                            // Keep first/last X pinned to 0/1 while allowing free Y movement.
                            val clampedX = when (idx) {
                                0 -> 0f
                                points.lastIndex -> 1f
                                else -> nx.coerceIn(updated[idx - 1].first + 0.03f, updated[idx + 1].first - 0.03f)
                            }
                            updated[idx] = clampedX to ny
                            writeChannelPoints(updated)
                        },
                    )
                }
                .testTag("grade_curve_canvas"),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                for (i in 1..3) {
                    val fx = size.width * (i / 4f)
                    val fy = size.height * (i / 4f)
                    drawLine(gridColor.copy(alpha = 0.45f), Offset(fx, 0f), Offset(fx, size.height), strokeWidth = 1f)
                    drawLine(gridColor.copy(alpha = 0.45f), Offset(0f, fy), Offset(size.width, fy), strokeWidth = 1f)
                }
                drawLine(
                    color = gridColor,
                    start = Offset(0f, size.height),
                    end = Offset(size.width, 0f),
                    strokeWidth = 1.5f,
                )
                if (points.size >= 2) {
                    val path = Path()
                    points.forEachIndexed { idx, p ->
                        val px = p.first * size.width
                        val py = (1f - p.second) * size.height
                        if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    drawPath(path, color = strokeColor, style = Stroke(width = 3.5f))
                }
                points.forEach { p ->
                    val px = p.first * size.width
                    val py = (1f - p.second) * size.height
                    drawCircle(color = strokeColor, radius = 8f, center = Offset(px, py))
                    drawCircle(color = Color(0xFF0D1017), radius = 8f, center = Offset(px, py), style = Stroke(width = 2f))
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(
                onClick = {
                    val defaultPts = if (activeChannel == ToneCurveChannel.LUMA) {
                        listOf(0f to 0f, 0.5f to 0.5f, 1f to 1f)
                    } else {
                        listOf(0f to 0f, 1f to 1f)
                    }
                    writeChannelPoints(defaultPts)
                },
                enabled = enabled,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("grade_curve_reset_channel"),
            ) {
                Text(stringResource(R.string.dubbing_grade_curve_reset_channel))
            }
            TextButton(
                onClick = { onUpdate(adj.copy(curves = ToneCurves())) },
                enabled = enabled && adj.curves != ToneCurves(),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("grade_curve_reset_all"),
            ) {
                Text(stringResource(R.string.dubbing_grade_curve_reset_all))
            }
        }
    }
}

private fun parseCurvePairs(flat: List<Float>): List<Pair<Float, Float>> {
    if (flat.size < 4 || flat.size % 2 != 0) return listOf(0f to 0f, 1f to 1f)
    return (0 until flat.size / 2).map { i ->
        flat[i * 2].coerceIn(0f, 1f) to flat[i * 2 + 1].coerceIn(0f, 1f)
    }.sortedBy { it.first }
}
