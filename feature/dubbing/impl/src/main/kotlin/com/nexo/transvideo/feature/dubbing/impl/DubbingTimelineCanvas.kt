package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DurationFitStatus
import java.util.Locale
import kotlin.math.roundToLong

@Composable
fun DubbingTimelineCanvas(
    durationMs: Long,
    playheadMs: Long,
    pxPerSec: Float,
    waveform: List<Float>,
    segments: List<DubSegment>,
    selectedSegmentId: String?,
    onScrubTo: (Long) -> Unit,
    onSelectSegment: (DubSegment) -> Unit,
    onZoomChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeDurationMs = durationMs.coerceAtLeast(1_000L)
    val textMeasurer: TextMeasurer = rememberTextMeasurer()

    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerLowest
    val rulerBgColor = MaterialTheme.colorScheme.surfaceContainer
    val dividerColor = MaterialTheme.colorScheme.outlineVariant
    val tickTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    val playheadColor = MaterialTheme.colorScheme.primary
    val waveColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.72f)
    val fitsColor = MaterialTheme.colorScheme.primary
    val tightColor = MaterialTheme.colorScheme.tertiary
    val overflowColor = MaterialTheme.colorScheme.error
    val mutedColor = MaterialTheme.colorScheme.outline

    var viewportWidthPx by remember { mutableFloatStateOf(900f) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, dividerColor, RoundedCornerShape(12.dp)),
        shape = RoundedCornerShape(12.dp),
        color = surfaceColor,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Timeline header strip: playhead readout + zoom controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(rulerBgColor)
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "${formatTimeMs(playheadMs)} / ${formatTimeMs(safeDurationMs)}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = playheadColor,
                        modifier = Modifier.testTag("timeline_playhead_label"),
                    )
                    Text(
                        text = "Kéo để tua • Chụm để thu phóng • Chạm khối thoại để chọn",
                        style = MaterialTheme.typography.labelSmall,
                        color = tickTextColor,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onZoomChange(0.8f) },
                        modifier = Modifier.testTag("timeline_zoom_out"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ZoomOut,
                            contentDescription = "Thu nhỏ Timeline",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = "${pxPerSec.toInt()}px/s",
                        style = MaterialTheme.typography.labelSmall,
                        color = tickTextColor,
                    )
                    IconButton(
                        onClick = { onZoomChange(1.25f) },
                        modifier = Modifier.testTag("timeline_zoom_in"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ZoomIn,
                            contentDescription = "Phóng to Timeline",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // Multi-track canvas anchored around centered playhead
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
                    .pointerInput(safeDurationMs, pxPerSec, segments) {
                        detectTransformGestures { _, _, zoom, _ ->
                            if (zoom != 1f) {
                                onZoomChange(zoom)
                            }
                        }
                    }
                    .pointerInput(safeDurationMs, pxPerSec) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val deltaMs = (-(dragAmount.x / pxPerSec) * 1000f).roundToLong()
                            onScrubTo((playheadMs + deltaMs).coerceIn(0L, safeDurationMs))
                        }
                    }
                    .pointerInput(safeDurationMs, pxPerSec, segments) {
                        detectTapGestures { offset ->
                            val centerX = size.width * 0.5f
                            val tappedMs = (playheadMs + ((offset.x - centerX) / pxPerSec) * 1000f)
                                .roundToLong()
                                .coerceIn(0L, safeDurationMs)
                            val hitSegment = segments.firstOrNull { tappedMs in it.startMs..it.endMs }
                            if (hitSegment != null) {
                                onSelectSegment(hitSegment)
                            } else {
                                onScrubTo(tappedMs)
                            }
                        }
                    }
                    .testTag("timeline_canvas"),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    viewportWidthPx = size.width
                    val centerX = size.width * 0.5f
                    val rulerH = size.height * 0.24f
                    val waveTop = rulerH + 4f
                    val waveH = size.height * 0.28f
                    val dubTop = waveTop + waveH + 6f
                    val dubH = (size.height - dubTop - 6f).coerceAtLeast(24f)

                    // Ruler background
                    drawRect(
                        color = rulerBgColor,
                        topLeft = Offset.Zero,
                        size = Size(size.width, rulerH),
                    )
                    drawLine(
                        color = dividerColor,
                        start = Offset(0f, rulerH),
                        end = Offset(size.width, rulerH),
                        strokeWidth = 1.5f,
                    )

                    fun msToX(ms: Long): Float =
                        centerX + ((ms - playheadMs).toFloat() / 1000f) * pxPerSec

                    val visibleLeftMs = (playheadMs - (centerX / pxPerSec * 1000f)).toLong().coerceAtLeast(0L)
                    val visibleRightMs = (playheadMs + ((size.width - centerX) / pxPerSec * 1000f)).toLong()
                        .coerceAtMost(safeDurationMs)

                    // Dynamic ruler step so labels never collide
                    val stepMs = when {
                        pxPerSec >= 110f -> 1_000L
                        pxPerSec >= 50f -> 2_000L
                        pxPerSec >= 25f -> 5_000L
                        else -> 10_000L
                    }
                    var tickMs = (visibleLeftMs / stepMs) * stepMs
                    while (tickMs <= visibleRightMs + stepMs) {
                        val x = msToX(tickMs)
                        if (x in -20f..(size.width + 20f)) {
                            drawLine(
                                color = dividerColor,
                                start = Offset(x, rulerH * 0.55f),
                                end = Offset(x, rulerH),
                                strokeWidth = 1.5f,
                            )
                            val label = formatRulerShort(tickMs)
                            drawText(
                                textMeasurer = textMeasurer,
                                text = label,
                                topLeft = Offset(x + 4f, 4f),
                                style = TextStyle(color = tickTextColor, fontSize = 10.sp),
                            )
                        }
                        tickMs += stepMs
                    }

                    // Track 1: Original Audio Waveform
                    drawRect(
                        color = dividerColor.copy(alpha = 0.14f),
                        topLeft = Offset(0f, waveTop),
                        size = Size(size.width, waveH),
                    )
                    if (waveform.isNotEmpty()) {
                        val waveMidY = waveTop + waveH * 0.5f
                        val count = waveform.size
                        for (i in 0 until count) {
                            val peakMs = (i.toFloat() / count.toFloat() * safeDurationMs).toLong()
                            val x = msToX(peakMs)
                            if (x < -4f || x > size.width + 4f) continue
                            val amp = waveform[i].coerceIn(0.05f, 1f)
                            val halfBar = (waveH * 0.44f) * amp
                            drawLine(
                                color = waveColor,
                                start = Offset(x, waveMidY - halfBar),
                                end = Offset(x, waveMidY + halfBar),
                                strokeWidth = 2.5f,
                            )
                        }
                    }

                    // Track 2: Dubbing Blocks
                    drawRect(
                        color = dividerColor.copy(alpha = 0.10f),
                        topLeft = Offset(0f, dubTop),
                        size = Size(size.width, dubH),
                    )
                    for (seg in segments) {
                        val xStart = msToX(seg.startMs)
                        val xEnd = msToX(seg.endMs)
                        if (xEnd < 0f || xStart > size.width) continue

                        val blockLeft = xStart.coerceAtLeast(-20f)
                        val blockWidth = (xEnd - blockLeft).coerceAtLeast(8f).coerceAtMost(size.width + 40f)
                        val baseColor: Color = when {
                            seg.isMuted -> mutedColor
                            seg.fitStatus == DurationFitStatus.FITS -> fitsColor
                            seg.fitStatus == DurationFitStatus.TIGHT -> tightColor
                            else -> overflowColor
                        }
                        val isSelected = seg.id == selectedSegmentId
                        val fillAlpha = if (isSelected) 0.42f else 0.25f

                        drawRoundRect(
                            color = baseColor.copy(alpha = fillAlpha),
                            topLeft = Offset(blockLeft, dubTop + 3f),
                            size = Size(blockWidth, (dubH - 6f).coerceAtLeast(16f)),
                            cornerRadius = CornerRadius(8f, 8f),
                        )
                        drawRoundRect(
                            color = baseColor,
                            topLeft = Offset(blockLeft, dubTop + 3f),
                            size = Size(blockWidth, (dubH - 6f).coerceAtLeast(16f)),
                            cornerRadius = CornerRadius(8f, 8f),
                            style = Stroke(width = if (isSelected) 3.5f else 1.5f),
                        )

                        if (blockWidth > 36f) {
                            val previewText = seg.translatedText.ifBlank { seg.sourceText }
                                .replace('\n', ' ')
                                .take((blockWidth / 9f).toInt().coerceIn(3, 28))
                            drawText(
                                textMeasurer = textMeasurer,
                                text = "#${seg.index + 1} $previewText",
                                topLeft = Offset(blockLeft + 6f, dubTop + 8f),
                                style = TextStyle(
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                ),
                            )
                        }
                    }

                    // Center Playhead Needle
                    drawLine(
                        color = playheadColor,
                        start = Offset(centerX, 0f),
                        end = Offset(centerX, size.height),
                        strokeWidth = 3f,
                    )
                    drawCircle(
                        color = playheadColor,
                        radius = 7f,
                        center = Offset(centerX, rulerH * 0.5f),
                    )
                }
            }
        }
    }
}

private fun formatTimeMs(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSec = safe / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    val tenths = (safe % 1000L) / 100L
    return String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths)
}

private fun formatRulerShort(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
