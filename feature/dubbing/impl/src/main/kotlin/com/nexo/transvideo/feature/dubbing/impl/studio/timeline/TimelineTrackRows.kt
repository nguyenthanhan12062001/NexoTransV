package com.nexo.transvideo.feature.dubbing.impl.studio.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.DubSegment
import kotlin.math.abs
import kotlin.math.roundToLong

internal val TrackHeaderWidth = 84.dp
internal val PinnedActionWidth = 48.dp

internal fun DrawScope.drawSubtitleClips(
    segments: List<DubSegment>,
    playheadMs: Long,
    pxPerSec: Float,
    clipPadPx: Float,
    clipCornerPx: Float,
    clipColor: Color,
    textColor: Color,
    preferSourceText: Boolean,
    textMeasurer: TextMeasurer,
    selectedSegmentIds: Set<String> = emptySet(),
    selectionStrokeColor: Color = Color.Unspecified,
) {
    val centerX = size.width * 0.5f
    fun msToX(ms: Long): Float =
        centerX + ((ms - playheadMs).toFloat() / 1000f) * pxPerSec
    val clipH = (size.height - clipPadPx * 2f).coerceAtLeast(16f)

    for (seg in segments) {
        val xStart = msToX(seg.startMs)
        val xEnd = msToX(seg.endMs)
        if (xEnd < -20f || xStart > size.width + 20f) continue
        val blockWidth = (xEnd - xStart).coerceAtLeast(6f)
        val isMultiSelected = seg.id in selectedSegmentIds
        drawRoundRect(
            color = if (isMultiSelected && selectionStrokeColor != Color.Unspecified) {
                selectionStrokeColor.copy(alpha = 0.34f)
            } else {
                clipColor
            },
            topLeft = Offset(xStart, clipPadPx),
            size = Size(blockWidth, clipH),
            cornerRadius = CornerRadius(clipCornerPx, clipCornerPx),
        )
        if (isMultiSelected && selectionStrokeColor != Color.Unspecified) {
            drawRoundRect(
                color = selectionStrokeColor,
                topLeft = Offset(xStart - 1.5f, clipPadPx - 1.5f),
                size = Size(blockWidth + 3f, clipH + 3f),
                cornerRadius = CornerRadius(clipCornerPx + 1.5f, clipCornerPx + 1.5f),
                style = Stroke(width = 4f),
            )
        }
        if (blockWidth > 28f) {
            val maxChars = (blockWidth / 12f).toInt().coerceIn(3, 28)
            val rawText = if (preferSourceText) {
                seg.sourceText.ifBlank { seg.translatedText }
            } else {
                seg.translatedText.ifBlank { seg.sourceText }
            }.replace('\n', ' ')
            val snippet = if (rawText.length > maxChars) rawText.take(maxChars - 1) + "…" else rawText
            drawText(
                textMeasurer = textMeasurer,
                text = snippet,
                topLeft = Offset(xStart + 8f, clipPadPx + (clipH - 18f).coerceAtLeast(0f) * 0.3f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                size = Size((blockWidth - 16f).coerceAtLeast(10f), clipH),
                style = TextStyle(
                    color = textColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }
}

@Composable
internal fun TimelineTrackRow(
    icon: ImageVector,
    label: String,
    accentColor: Color,
    laneBg: Color,
    dividerColor: Color,
    highlighted: Boolean,
    height: Dp,
    canvasModifier: Modifier = Modifier,
    pinnedEndAction: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(height),
    ) {
        TrackLabelCell(
            icon = icon,
            label = label,
            accentColor = accentColor,
            laneBg = laneBg,
            dividerColor = dividerColor,
            highlighted = highlighted,
            height = height,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(laneBg),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .then(canvasModifier),
            ) {
                content()
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .align(Alignment.TopStart)
                    .background(dividerColor),
            )
            if (pinnedEndAction != null) {
                Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                    pinnedEndAction()
                }
            }
        }
    }
}

@Composable
internal fun PinnedDeleteLaneButton(
    enabled: Boolean,
    contentDescription: String,
    dividerColor: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .width(PinnedActionWidth)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(dividerColor),
        )
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .fillMaxSize()
                .testTag(testTag),
        ) {
            Icon(
                imageVector = Icons.Default.DeleteSweep,
                contentDescription = contentDescription,
                tint = if (enabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun TrackLabelCell(
    icon: ImageVector,
    label: String,
    accentColor: Color,
    laneBg: Color,
    dividerColor: Color,
    highlighted: Boolean,
    height: Dp,
) {
    Column(
        modifier = Modifier
            .width(TrackHeaderWidth)
            .height(height)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .background(laneBg),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(dividerColor),
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(accentColor.copy(alpha = if (highlighted) 1f else 0.78f)),
            )
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    fontWeight = if (highlighted) FontWeight.Bold else FontWeight.SemiBold,
                ),
                color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun findTappedSegment(
    tapX: Float,
    centerX: Float,
    playheadMs: Long,
    pxPerSec: Float,
    segments: List<DubSegment>,
    minHitWidthPx: Float,
): DubSegment? {
    val tappedMs = (playheadMs + ((tapX - centerX) / pxPerSec) * 1000f).roundToLong()
    segments.firstOrNull { tappedMs in it.startMs..it.endMs }?.let { return it }
    var bestSeg: DubSegment? = null
    var bestDist = Float.MAX_VALUE
    for (seg in segments) {
        val x0 = centerX + ((seg.startMs - playheadMs).toFloat() / 1000f) * pxPerSec
        val x1 = centerX + ((seg.endMs - playheadMs).toFloat() / 1000f) * pxPerSec
        val mid = (x0 + x1) * 0.5f
        val half = maxOf((x1 - x0) * 0.5f, minHitWidthPx * 0.5f)
        if (tapX in (mid - half)..(mid + half)) {
            val d = abs(tapX - mid)
            if (d < bestDist) {
                bestDist = d
                bestSeg = seg
            }
        }
    }
    return bestSeg
}
