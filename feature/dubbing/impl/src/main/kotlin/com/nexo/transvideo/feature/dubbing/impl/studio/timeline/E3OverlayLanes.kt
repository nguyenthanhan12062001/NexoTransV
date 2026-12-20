package com.nexo.transvideo.feature.dubbing.impl.studio.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.OverlayItem

@Composable
internal fun TextOverlayLaneCanvas(
    overlays: List<OverlayItem>,
    selectedOverlayId: String?,
    playheadMs: Long,
    pxPerSec: Float,
    safeDurationMs: Long,
    textMeasurer: TextMeasurer,
    blockColor: Color,
    selectionStrokeColor: Color,
    textColor: Color,
    horizontalScrubModifier: Modifier,
    onSelectOverlay: (String) -> Unit,
    onScrubTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .then(horizontalScrubModifier)
            .pointerInput(overlays, playheadMs, pxPerSec, safeDurationMs) {
                detectTapGestures { offset ->
                    val centerX = size.width * 0.5f
                    val tappedMs = (playheadMs + ((offset.x - centerX) / pxPerSec) * 1000f)
                        .toLong()
                        .coerceIn(0L, safeDurationMs)
                    val hit = overlays.firstOrNull { tappedMs in it.startMs..it.endMs }
                    if (hit != null) {
                        onSelectOverlay(hit.id)
                    } else {
                        onScrubTo(tappedMs)
                    }
                }
            }
            .testTag("timeline_lane_text"),
    ) {
        val centerX = size.width * 0.5f
        fun msToX(ms: Long): Float = centerX + ((ms - playheadMs).toFloat() / 1000f) * pxPerSec
        val padPx = 4.dp.toPx()
        val cornerPx = 5.dp.toPx()
        val blockH = (size.height - padPx * 2f).coerceAtLeast(14f)

        for (ov in overlays) {
            val x0 = msToX(ov.startMs)
            val x1 = msToX(ov.endMs.coerceAtLeast(ov.startMs + 250L))
            if (x1 < -20f || x0 > size.width + 20f) continue
            val blockW = (x1 - x0).coerceAtLeast(8f)
            val isSelected = ov.id == selectedOverlayId
            drawRoundRect(
                color = if (isSelected) blockColor.copy(alpha = 0.55f) else blockColor,
                topLeft = Offset(x0, padPx),
                size = Size(blockW, blockH),
                cornerRadius = CornerRadius(cornerPx, cornerPx),
            )
            if (isSelected) {
                drawRoundRect(
                    color = selectionStrokeColor,
                    topLeft = Offset(x0 - 1.5f, padPx - 1.5f),
                    size = Size(blockW + 3f, blockH + 3f),
                    cornerRadius = CornerRadius(cornerPx + 1.5f, cornerPx + 1.5f),
                    style = Stroke(width = 3.5f),
                )
            }
            if (blockW > 26f) {
                val label = ov.text.trim().ifBlank { "T" }.replace('\n', ' ')
                val maxChars = (blockW / 11f).toInt().coerceIn(3, 24)
                val snippet = if (label.length > maxChars) label.take(maxChars - 1) + "…" else label
                drawText(
                    textMeasurer = textMeasurer,
                    text = snippet,
                    topLeft = Offset(x0 + 6f, padPx + (blockH - 16f).coerceAtLeast(0f) * 0.3f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    size = Size((blockW - 12f).coerceAtLeast(8f), blockH),
                    style = TextStyle(
                        color = textColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
        }
    }
}

@Composable
internal fun MusicLaneCanvas(
    musicTracks: List<AudioOverlayTrack>,
    selectedTrackId: String?,
    playheadMs: Long,
    pxPerSec: Float,
    safeDurationMs: Long,
    textMeasurer: TextMeasurer,
    blockColor: Color,
    selectionStrokeColor: Color,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    horizontalScrubModifier: Modifier,
    onSelectTrack: (String) -> Unit,
    onScrubTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .then(horizontalScrubModifier)
            .pointerInput(musicTracks, playheadMs, pxPerSec, safeDurationMs) {
                detectTapGestures { offset ->
                    val centerX = size.width * 0.5f
                    val tappedMs = (playheadMs + ((offset.x - centerX) / pxPerSec) * 1000f)
                        .toLong()
                        .coerceIn(0L, safeDurationMs)
                    val hit = musicTracks.firstOrNull { tr ->
                        val end = if (tr.durationMs > 0L) tr.startMs + tr.durationMs else safeDurationMs
                        tappedMs in tr.startMs..end
                    }
                    if (hit != null) {
                        onSelectTrack(hit.id)
                    } else {
                        onScrubTo(tappedMs)
                    }
                }
            }
            .testTag("timeline_lane_music"),
    ) {
        val centerX = size.width * 0.5f
        fun msToX(ms: Long): Float = centerX + ((ms - playheadMs).toFloat() / 1000f) * pxPerSec
        val padPx = 4.dp.toPx()
        val cornerPx = 5.dp.toPx()
        val blockH = (size.height - padPx * 2f).coerceAtLeast(14f)

        for ((idx, tr) in musicTracks.withIndex()) {
            val endMs = if (tr.durationMs > 0L) tr.startMs + tr.durationMs else safeDurationMs
            val x0 = msToX(tr.startMs)
            val x1 = msToX(endMs.coerceAtLeast(tr.startMs + 500L))
            if (x1 < -20f || x0 > size.width + 20f) continue
            val blockW = (x1 - x0).coerceAtLeast(8f)
            val isSelected = tr.id == selectedTrackId
            drawRoundRect(
                color = if (isSelected) blockColor.copy(alpha = 0.55f) else blockColor,
                topLeft = Offset(x0, padPx),
                size = Size(blockW, blockH),
                cornerRadius = CornerRadius(cornerPx, cornerPx),
            )
            if (isSelected) {
                drawRoundRect(
                    color = selectionStrokeColor,
                    topLeft = Offset(x0 - 1.5f, padPx - 1.5f),
                    size = Size(blockW + 3f, blockH + 3f),
                    cornerRadius = CornerRadius(cornerPx + 1.5f, cornerPx + 1.5f),
                    style = Stroke(width = 3.5f),
                )
            }
            if (blockW > 28f) {
                val label = tr.displayName.ifBlank { "♪ ${idx + 1}" }
                val maxChars = (blockW / 11f).toInt().coerceIn(3, 24)
                val snippet = if (label.length > maxChars) label.take(maxChars - 1) + "…" else label
                drawText(
                    textMeasurer = textMeasurer,
                    text = snippet,
                    topLeft = Offset(x0 + 6f, padPx + (blockH - 16f).coerceAtLeast(0f) * 0.3f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    size = Size((blockW - 12f).coerceAtLeast(8f), blockH),
                    style = TextStyle(
                        color = textColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
        }
    }
}
