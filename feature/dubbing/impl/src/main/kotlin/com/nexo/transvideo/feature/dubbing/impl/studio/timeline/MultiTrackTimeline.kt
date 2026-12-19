package com.nexo.transvideo.feature.dubbing.impl.studio.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.core.ui.theme.resolveSegmentVisualStyle
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.decodeBitmapFile
import com.nexo.transvideo.feature.dubbing.impl.formatTimeCompact
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
internal fun MultiTrackTimeline(
    durationMs: Long,
    playheadMs: Long,
    pxPerSec: Float,
    waveform: List<Float>,
    segments: List<DubSegment>,
    selectedSegmentId: String?,
    thumbnails: Map<Long, String>,
    showSubtitleLane: Boolean,
    laneHeight: Dp,
    onRequestThumbnail: (Long) -> Unit,
    onScrubTo: (Long) -> Unit,
    onSelectSegment: (DubSegment) -> Unit,
    onZoomChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeDurationMs = durationMs.coerceAtLeast(1_000L)
    val palette = NexoTheme.colors
    val density = LocalDensity.current
    val textMeasurer: TextMeasurer = rememberTextMeasurer()

    val rulerHeight = 18.dp
    val totalHeight = rulerHeight + laneHeight * (if (showSubtitleLane) 4 else 3)

    val bgColor = MaterialTheme.colorScheme.surfaceContainerLow
    val dividerColor = MaterialTheme.colorScheme.outline.copy(alpha = if (palette.isDark) 0.42f else 0.50f)
    val tickTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    val videoAccent = if (palette.isDark) Color(0xFF8EA0C8) else Color(0xFF475B8A)
    val origAccent = palette.waveOriginal.copy(alpha = 1f)
    val dubAccent = MaterialTheme.colorScheme.primary
    val subAccent = palette.tight
    val videoLaneBg = videoAccent.copy(alpha = if (palette.isDark) 0.08f else 0.07f)
    val origLaneBg = origAccent.copy(alpha = if (palette.isDark) 0.07f else 0.07f)
    val dubLaneBg = dubAccent.copy(alpha = if (palette.isDark) 0.09f else 0.08f)
    val subLaneBg = subAccent.copy(alpha = if (palette.isDark) 0.08f else 0.09f)
    val subClipColor = subAccent.copy(alpha = if (palette.isDark) 0.24f else 0.28f)
    val subTextColor = MaterialTheme.colorScheme.onSurface
    val waveColor = palette.waveOriginal
    val playheadColor = palette.playhead
    val reviewDotColor = palette.reviewDot

    var viewportWidthPx by remember { mutableFloatStateOf(900f) }
    val latestPlayheadMs by rememberUpdatedState(playheadMs)
    val latestSegments by rememberUpdatedState(segments)
    val latestOnRequestThumb by rememberUpdatedState(onRequestThumbnail)

    // In-memory decoded bitmap cache bounded to ~24 tiles for smooth scrolling
    val decodedThumbs = remember { mutableStateMapOf<Long, ImageBitmap>() }
    LaunchedEffect(thumbnails) {
        for ((bucketMs, path) in thumbnails) {
            if (!decodedThumbs.containsKey(bucketMs)) {
                val bmp = decodeBitmapFile(path, maxSampleSize = 1)
                if (bmp != null) {
                    if (decodedThumbs.size > 32) {
                        val oldest = decodedThumbs.keys.minByOrNull { kotlin.math.abs(it - latestPlayheadMs) }
                        if (oldest != null && oldest != bucketMs) decodedThumbs.remove(oldest)
                    }
                    decodedThumbs[bucketMs] = bmp.asImageBitmap()
                }
            }
        }
    }

    // Request thumbnails for currently visible 2-second buckets
    val visibleLeftMs = remember(playheadMs, pxPerSec, viewportWidthPx) {
        (playheadMs - ((viewportWidthPx * 0.5f) / pxPerSec * 1000f)).toLong().coerceAtLeast(0L)
    }
    val visibleRightMs = remember(playheadMs, pxPerSec, viewportWidthPx, safeDurationMs) {
        (playheadMs + ((viewportWidthPx * 0.5f) / pxPerSec * 1000f)).toLong().coerceAtMost(safeDurationMs)
    }
    LaunchedEffect(visibleLeftMs / 2_000L, visibleRightMs / 2_000L) {
        val startBucket = (visibleLeftMs / 2_000L) * 2_000L
        val endBucket = ((visibleRightMs / 2_000L) + 1L) * 2_000L
        var b = startBucket
        while (b <= endBucket.coerceAtMost(safeDurationMs)) {
            latestOnRequestThumb(b)
            b += 2_000L
        }
    }

    val rulerPx = with(density) { rulerHeight.toPx() }
    val lanePx = with(density) { laneHeight.toPx() }
    val clipPadPx = with(density) { 4.dp.toPx() }
    val clipCornerPx = with(density) { 5.dp.toPx() }
    val minHitWidthPx = with(density) { 48.dp.toPx() }
    val hasSelectedDub = selectedSegmentId != null && segments.any { it.id == selectedSegmentId }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(bgColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(dividerColor),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(totalHeight),
        ) {
            // Fixed left track headers column (84dp) with distinct colored stripe & icon badge
            Column(
                modifier = Modifier
                    .width(84.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(rulerHeight)
                        .background(bgColor),
                )
                TrackLabelCell(
                    icon = Icons.Default.Movie,
                    label = stringResource(R.string.dubbing_timeline_track_video),
                    accentColor = videoAccent,
                    laneBg = videoLaneBg,
                    dividerColor = dividerColor,
                    highlighted = false,
                    height = laneHeight,
                )
                TrackLabelCell(
                    icon = Icons.Default.GraphicEq,
                    label = stringResource(R.string.dubbing_timeline_track_orig),
                    accentColor = origAccent,
                    laneBg = origLaneBg,
                    dividerColor = dividerColor,
                    highlighted = false,
                    height = laneHeight,
                )
                TrackLabelCell(
                    icon = Icons.Default.RecordVoiceOver,
                    label = stringResource(R.string.dubbing_timeline_track_dub),
                    accentColor = dubAccent,
                    laneBg = dubLaneBg,
                    dividerColor = dividerColor,
                    highlighted = hasSelectedDub,
                    height = laneHeight,
                )
                if (showSubtitleLane) {
                    TrackLabelCell(
                        icon = Icons.Default.Subtitles,
                        label = stringResource(R.string.dubbing_timeline_track_sub),
                        accentColor = subAccent,
                        laneBg = subLaneBg,
                        dividerColor = dividerColor,
                        highlighted = false,
                        height = laneHeight,
                    )
                }
            }

            // Right multi-track gesture canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clipToBounds()
                    .pointerInput(safeDurationMs, pxPerSec) {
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
                            onScrubTo((latestPlayheadMs + deltaMs).coerceIn(0L, safeDurationMs))
                        }
                    }
                    .pointerInput(safeDurationMs, pxPerSec, showSubtitleLane, lanePx, rulerPx) {
                        detectTapGestures { offset ->
                            val centerX = size.width * 0.5f
                            val tappedMs = (latestPlayheadMs + ((offset.x - centerX) / pxPerSec) * 1000f)
                                .roundToLong()
                                .coerceIn(0L, safeDurationMs)
                            val dubTop = rulerPx + lanePx * 2f
                            val subBottom = rulerPx + lanePx * (if (showSubtitleLane) 4f else 3f)
                            val hitSegment = if (offset.y in dubTop..subBottom) {
                                findTappedSegment(
                                    tapX = offset.x,
                                    centerX = centerX,
                                    playheadMs = latestPlayheadMs,
                                    pxPerSec = pxPerSec,
                                    segments = latestSegments,
                                    minHitWidthPx = minHitWidthPx,
                                )
                            } else {
                                null
                            }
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
                    val videoTop = rulerPx
                    val waveTop = rulerPx + lanePx
                    val dubTop = rulerPx + lanePx * 2f
                    val subTop = rulerPx + lanePx * 3f

                    fun msToX(ms: Long): Float =
                        centerX + ((ms - playheadMs).toFloat() / 1000f) * pxPerSec

                    val visLeft = (playheadMs - (centerX / pxPerSec * 1000f)).toLong().coerceAtLeast(0L)
                    val visRight = (playheadMs + ((size.width - centerX) / pxPerSec * 1000f)).toLong()
                        .coerceAtMost(safeDurationMs)

                    // Distinct tinted lane backgrounds for clear track hierarchy
                    drawRect(videoLaneBg, Offset(0f, videoTop), Size(size.width, lanePx))
                    drawRect(origLaneBg, Offset(0f, waveTop), Size(size.width, lanePx))
                    drawRect(dubLaneBg, Offset(0f, dubTop), Size(size.width, lanePx))
                    if (showSubtitleLane) {
                        drawRect(subLaneBg, Offset(0f, subTop), Size(size.width, lanePx))
                    }

                    // Stronger horizontal lane dividers
                    drawLine(dividerColor, Offset(0f, videoTop), Offset(size.width, videoTop), 1.5f)
                    drawLine(dividerColor, Offset(0f, waveTop), Offset(size.width, waveTop), 1.5f)
                    drawLine(dividerColor, Offset(0f, dubTop), Offset(size.width, dubTop), 1.5f)
                    if (showSubtitleLane) {
                        drawLine(dividerColor, Offset(0f, subTop), Offset(size.width, subTop), 1.5f)
                    }

                    // 1. Time Ruler
                    val stepMs = when {
                        pxPerSec >= 110f -> 1_000L
                        pxPerSec >= 50f -> 2_000L
                        pxPerSec >= 25f -> 5_000L
                        else -> 10_000L
                    }
                    var tickMs = (visLeft / stepMs) * stepMs
                    while (tickMs <= visRight + stepMs) {
                        val x = msToX(tickMs)
                        if (x in -30f..(size.width + 30f)) {
                            val label = formatTimeCompact(tickMs)
                            drawText(
                                textMeasurer = textMeasurer,
                                text = label,
                                topLeft = Offset(x + 2f, 2f),
                                style = TextStyle(
                                    color = tickTextColor,
                                    fontSize = 10.sp,
                                ),
                            )
                            drawLine(
                                color = dividerColor,
                                start = Offset(x, rulerPx - 4f),
                                end = Offset(x, rulerPx),
                                strokeWidth = 1f,
                            )
                        }
                        tickMs += stepMs
                    }

                    // 2. Video Filmstrip Lane (2s tiles, real JPEG or subtle alternating fallback)
                    val tileH = (lanePx - clipPadPx * 2f).coerceAtLeast(10f)
                    val startTileMs = (visLeft / 2_000L) * 2_000L
                    val tileEndMs = ((visRight / 2_000L) + 1L) * 2_000L
                    val tilePlaceholderA = if (palette.isDark) Color(0xFF282D42) else Color(0xFFC8CFD9)
                    val tilePlaceholderB = if (palette.isDark) Color(0xFF332D48) else Color(0xFFBAC3D1)
                    var tMs = startTileMs
                    while (tMs < tileEndMs && tMs < safeDurationMs) {
                        val x0 = msToX(tMs)
                        val x1 = msToX((tMs + 2_000L).coerceAtMost(safeDurationMs))
                        val w = (x1 - x0).coerceAtLeast(2f)
                        if (x1 >= 0f && x0 <= size.width) {
                            val bmp = decodedThumbs[tMs]
                            if (bmp != null) {
                                drawImage(
                                    image = bmp,
                                    dstOffset = IntOffset(x0.roundToInt(), (videoTop + clipPadPx).roundToInt()),
                                    dstSize = IntSize(w.roundToInt().coerceAtLeast(1), tileH.roundToInt().coerceAtLeast(1)),
                                )
                            } else {
                                val tileIdx = (tMs / 2_000L).toInt()
                                drawRect(
                                    color = if (tileIdx % 2 == 0) tilePlaceholderA else tilePlaceholderB,
                                    topLeft = Offset(x0, videoTop + clipPadPx),
                                    size = Size(w, tileH),
                                )
                            }
                        }
                        tMs += 2_000L
                    }

                    // 3. Original Audio Waveform Lane (sampled to avoid overdraw)
                    val waveMidY = waveTop + lanePx * 0.5f
                    if (waveform.isNotEmpty()) {
                        val barStepPx = 5f
                        var x = 0f
                        while (x <= size.width) {
                            val msAtX = (playheadMs + ((x - centerX) / pxPerSec) * 1000f)
                            if (msAtX in 0f..safeDurationMs.toFloat()) {
                                val idx = ((msAtX / safeDurationMs.toFloat()) * waveform.size)
                                    .toInt()
                                    .coerceIn(0, waveform.lastIndex)
                                val amp = waveform[idx].coerceIn(0.08f, 1f)
                                val halfBar = (lanePx * 0.34f) * amp
                                drawLine(
                                    color = waveColor,
                                    start = Offset(x, waveMidY - halfBar),
                                    end = Offset(x, waveMidY + halfBar),
                                    strokeWidth = 2.2f,
                                )
                            }
                            x += barStepPx
                        }
                    }

                    // 4. Dubbing Clips Lane & 5. Subtitle Lane
                    val clipH = (lanePx - clipPadPx * 2f).coerceAtLeast(14f)
                    for (seg in segments) {
                        val xStart = msToX(seg.startMs)
                        val xEnd = msToX(seg.endMs)
                        if (xEnd < -20f || xStart > size.width + 20f) continue

                        val blockLeft = xStart
                        val blockWidth = (xEnd - xStart).coerceAtLeast(6f)
                        val visual = resolveSegmentVisualStyle(seg, palette)
                        val isSelected = seg.id == selectedSegmentId

                        // Dubbing clip block
                        drawRoundRect(
                            color = visual.clipColor,
                            topLeft = Offset(blockLeft, dubTop + clipPadPx),
                            size = Size(blockWidth, clipH),
                            cornerRadius = CornerRadius(clipCornerPx, clipCornerPx),
                        )

                        if (isSelected) {
                            drawRoundRect(
                                color = playheadColor,
                                topLeft = Offset(blockLeft - 1.5f, dubTop + clipPadPx - 1.5f),
                                size = Size(blockWidth + 3f, clipH + 3f),
                                cornerRadius = CornerRadius(clipCornerPx + 1.5f, clipCornerPx + 1.5f),
                                style = Stroke(width = 3.5f),
                            )
                        }

                        if (visual.showReviewDot && blockWidth > 14f) {
                            drawCircle(
                                color = reviewDotColor,
                                radius = 4f,
                                center = Offset(blockLeft + blockWidth - 7f, dubTop + clipPadPx + 7f),
                            )
                        }

                        if (blockWidth > 28f) {
                            val maxChars = (blockWidth / 12f).toInt().coerceIn(3, 30)
                            val rawText = seg.translatedText.ifBlank { seg.sourceText }.replace('\n', ' ')
                            val snippet = if (rawText.length > maxChars) rawText.take(maxChars - 1) + "…" else rawText
                            drawText(
                                textMeasurer = textMeasurer,
                                text = snippet,
                                topLeft = Offset(blockLeft + 8f, dubTop + clipPadPx + (clipH - 18f).coerceAtLeast(0f) * 0.3f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                size = Size((blockWidth - 16f).coerceAtLeast(10f), clipH),
                                style = TextStyle(
                                    color = visual.clipTextColor,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    textDecoration = if (seg.isMuted) TextDecoration.LineThrough else TextDecoration.None,
                                ),
                            )
                        }

                        // Subtitle clip block (toggleable)
                        if (showSubtitleLane) {
                            drawRoundRect(
                                color = subClipColor,
                                topLeft = Offset(blockLeft, subTop + clipPadPx),
                                size = Size(blockWidth, clipH),
                                cornerRadius = CornerRadius(clipCornerPx, clipCornerPx),
                            )
                            if (blockWidth > 28f) {
                                val maxChars = (blockWidth / 12f).toInt().coerceIn(3, 28)
                                val rawText = seg.translatedText.ifBlank { seg.sourceText }.replace('\n', ' ')
                                val snippet = if (rawText.length > maxChars) rawText.take(maxChars - 1) + "…" else rawText
                                drawText(
                                    textMeasurer = textMeasurer,
                                    text = snippet,
                                    topLeft = Offset(blockLeft + 8f, subTop + clipPadPx + (clipH - 18f).coerceAtLeast(0f) * 0.3f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    size = Size((blockWidth - 16f).coerceAtLeast(10f), clipH),
                                    style = TextStyle(
                                        color = subTextColor,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                )
                            }
                        }
                    }

                    // 6. Fixed center Playhead line + top handle circle
                    drawLine(
                        color = playheadColor,
                        start = Offset(centerX, rulerPx * 0.5f),
                        end = Offset(centerX, size.height),
                        strokeWidth = 3f,
                    )
                    drawCircle(
                        color = playheadColor,
                        radius = 8f,
                        center = Offset(centerX, rulerPx * 0.5f),
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackLabelCell(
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
            .fillMaxWidth()
            .height(height)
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

private fun findTappedSegment(
    tapX: Float,
    centerX: Float,
    playheadMs: Long,
    pxPerSec: Float,
    segments: List<DubSegment>,
    minHitWidthPx: Float,
): DubSegment? {
    // Prefer exact hit first
    val tappedMs = (playheadMs + ((tapX - centerX) / pxPerSec) * 1000f).roundToLong()
    segments.firstOrNull { tappedMs in it.startMs..it.endMs }?.let { return it }
    // Otherwise widen hit target around short blocks up to minHitWidthPx
    var bestSeg: DubSegment? = null
    var bestDist = Float.MAX_VALUE
    for (seg in segments) {
        val x0 = centerX + ((seg.startMs - playheadMs).toFloat() / 1000f) * pxPerSec
        val x1 = centerX + ((seg.endMs - playheadMs).toFloat() / 1000f) * pxPerSec
        val mid = (x0 + x1) * 0.5f
        val half = maxOf((x1 - x0) * 0.5f, minHitWidthPx * 0.5f)
        if (tapX in (mid - half)..(mid + half)) {
            val d = kotlin.math.abs(tapX - mid)
            if (d < bestDist) {
                bestDist = d
                bestSeg = seg
            }
        }
    }
    return bestSeg
}
