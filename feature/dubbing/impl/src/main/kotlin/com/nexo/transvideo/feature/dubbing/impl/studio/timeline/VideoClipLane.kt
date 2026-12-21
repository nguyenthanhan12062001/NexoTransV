package com.nexo.transvideo.feature.dubbing.impl.studio.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.common.SpeedCurveMapper
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.decodeBitmapFile
import com.nexo.transvideo.feature.dubbing.impl.studio.formatSpeedBadge
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val TrimHandleTouchWidth = 40.dp
private val TrimHandleVisualWidth = 14.dp

@Composable
internal fun VideoClipLaneContent(
    clips: List<VideoClip>,
    selectedClipId: String?,
    isEditMode: Boolean,
    isReorderMode: Boolean,
    playheadMs: Long,
    safeDurationMs: Long,
    pxPerSec: Float,
    viewportWidthPx: Float,
    segments: List<DubSegment>,
    decodedMainThumbs: Map<Long, ImageBitmap>,
    sourceThumbnails: Map<String, String>,
    onRequestSourceThumbnail: (sourceId: String, bucketMs: Long) -> Unit,
    onViewportMeasured: (Float) -> Unit,
    onSelectClip: (String) -> Unit,
    onEnterReorderMode: () -> Unit,
    onExitReorderMode: () -> Unit,
    onMoveClip: (fromIndex: Int, toIndex: Int) -> Unit,
    onPreviewTrimStart: (clipId: String, newSrcStartMs: Long) -> Unit,
    onPreviewTrimEnd: (clipId: String, newSrcEndMs: Long) -> Unit,
    onCommitTrim: () -> Unit,
    onScrubTo: (Long) -> Unit,
    horizontalScrubModifier: Modifier,
    markers: List<TimelineMarker> = emptyList(),
    mainTrackMagnet: Boolean = true,
    selectedClipIds: Set<String> = emptySet(),
) {
    val palette = NexoTheme.colors
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val latestPlayheadMs by rememberUpdatedState(playheadMs)
    val latestClips by rememberUpdatedState(clips)
    val latestSegments by rememberUpdatedState(segments)
    val latestMarkers by rememberUpdatedState(markers)
    val latestMagnet by rememberUpdatedState(mainTrackMagnet)
    val latestOnRequestSourceThumb by rememberUpdatedState(onRequestSourceThumbnail)
    val latestOnSelectClip by rememberUpdatedState(onSelectClip)
    val latestOnEnterReorder by rememberUpdatedState(onEnterReorderMode)
    val latestOnScrubTo by rememberUpdatedState(onScrubTo)
    val latestOnPreviewStart by rememberUpdatedState(onPreviewTrimStart)
    val latestOnPreviewEnd by rememberUpdatedState(onPreviewTrimEnd)
    val latestOnCommitTrim by rememberUpdatedState(onCommitTrim)

    val decodedSourceThumbs = remember { mutableStateMapOf<String, ImageBitmap>() }
    LaunchedEffect(sourceThumbnails) {
        for ((key, path) in sourceThumbnails) {
            if (!decodedSourceThumbs.containsKey(key)) {
                val bmp = decodeBitmapFile(path, maxSampleSize = 1)
                if (bmp != null) {
                    if (decodedSourceThumbs.size > 36) {
                        val first = decodedSourceThumbs.keys.firstOrNull()
                        if (first != null && first != key) decodedSourceThumbs.remove(first)
                    }
                    decodedSourceThumbs[key] = bmp.asImageBitmap()
                }
            }
        }
    }

    // Request thumbnails for visible secondary clip ranges
    LaunchedEffect(clips, playheadMs, pxPerSec, viewportWidthPx) {
        val halfSpanMs = ((viewportWidthPx * 0.5f) / pxPerSec * 1000f).toLong().coerceAtLeast(1_000L)
        val visLeft = (playheadMs - halfSpanMs).coerceAtLeast(0L)
        val visRight = (playheadMs + halfSpanMs).coerceAtMost(safeDurationMs)
        var cursor = 0L
        for (clip in clips) {
            val dur = clip.timelineDurationMs
            val clipEnd = cursor + dur
            if (clip.sourceId != MAIN_SOURCE_ID && clipEnd >= visLeft && cursor <= visRight) {
                val bucket = ((clip.srcStartMs / 2_000L) * 2_000L)
                latestOnRequestSourceThumb(clip.sourceId, bucket)
            }
            cursor = clipEnd
        }
    }

    if (isReorderMode) {
        ClipReorderStrip(
            clips = clips,
            selectedClipId = selectedClipId,
            decodedMainThumbs = decodedMainThumbs,
            decodedSourceThumbs = decodedSourceThumbs,
            onMoveClip = onMoveClip,
            onExitReorderMode = onExitReorderMode,
        )
        return
    }

    var snapLineMs by remember { mutableStateOf<Long?>(null) }
    var lastSnappedMs by remember { mutableStateOf<Long?>(null) }
    val snapThresholdMs = remember(pxPerSec, density) {
        val eightDpPx = with(density) { 8.dp.toPx() }
        ((eightDpPx / pxPerSec) * 1000f).roundToLong().coerceIn(40L, 400L)
    }

    val clipOffsets = remember(clips) { TimelineMapper.clipStartOffsetsMs(clips) }
    val clipPadPx = with(density) { 4.dp.toPx() }
    val clipCornerPx = with(density) { 5.dp.toPx() }
    val selectionColor = MaterialTheme.colorScheme.onSurface
    val snapColor = palette.playhead
    val textMeasurer = rememberTextMeasurer()
    val freezeBadgeLabel = stringResource(R.string.dubbing_edit_freeze_badge)
    val badgeBg = Color(0xBF0E1117)
    val badgeFg = Color.White
    val badgeTextStyle = remember {
        TextStyle(fontSize = 9.sp, fontWeight = FontWeight.Bold, color = badgeFg)
    }
    val tilePlaceholderA = if (palette.isDark) Color(0xFF282D42) else Color(0xFFC8CFD9)
    val tilePlaceholderB = if (palette.isDark) Color(0xFF332D48) else Color(0xFFBAC3D1)

    fun computeSnap(candidateMs: Long, excludeClipId: String): Long? {
        if (!latestMagnet) return null
        val targets = buildList {
            add(latestPlayheadMs)
            add(0L)
            val offsets = TimelineMapper.clipStartOffsetsMs(latestClips)
            latestClips.forEachIndexed { idx, c ->
                if (c.id != excludeClipId) {
                    add(offsets[idx])
                    add(offsets[idx] + c.timelineDurationMs)
                }
            }
            latestSegments.forEach { seg ->
                add(seg.startMs)
                add(seg.endMs)
            }
            latestMarkers.forEach { mk ->
                add(mk.tMs)
            }
        }
        return targets
            .mapNotNull { t ->
                val d = abs(t - candidateMs)
                if (d <= snapThresholdMs) t to d else null
            }
            .minByOrNull { it.second }
            ?.first
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(horizontalScrubModifier)
                .pointerInput(clips, safeDurationMs, pxPerSec) {
                    detectTapGestures(
                        onLongPress = { offset ->
                            val centerX = size.width * 0.5f
                            val tappedMs = (latestPlayheadMs + ((offset.x - centerX) / pxPerSec) * 1000f)
                                .roundToLong()
                                .coerceIn(0L, safeDurationMs)
                            val hit = findClipAtTimelineMs(latestClips, tappedMs)
                            if (hit != null) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                latestOnSelectClip(hit.id)
                                latestOnEnterReorder()
                            }
                        },
                        onTap = { offset ->
                            val centerX = size.width * 0.5f
                            val tappedMs = (latestPlayheadMs + ((offset.x - centerX) / pxPerSec) * 1000f)
                                .roundToLong()
                                .coerceIn(0L, safeDurationMs)
                            val hit = findClipAtTimelineMs(latestClips, tappedMs)
                            if (hit != null) {
                                latestOnSelectClip(hit.id)
                            } else {
                                latestOnScrubTo(tappedMs)
                            }
                        },
                    )
                }
                .testTag("video_clip_lane"),
        ) {
            onViewportMeasured(size.width)
            val centerX = size.width * 0.5f
            fun msToX(ms: Long): Float =
                centerX + ((ms - playheadMs).toFloat() / 1000f) * pxPerSec

            val tileH = (size.height - clipPadPx * 2f).coerceAtLeast(10f)
            clips.forEachIndexed { idx, clip ->
                val clipStartTl = clipOffsets[idx]
                val clipDurTl = clip.timelineDurationMs
                val clipEndTl = clipStartTl + clipDurTl
                val cX0 = msToX(clipStartTl)
                val cX1 = msToX(clipEndTl)
                if (cX1 < -20f || cX0 > size.width + 20f) return@forEachIndexed

                // Clip background tint
                drawRoundRect(
                    color = palette.videoClipFill.copy(alpha = if (palette.isDark) 0.20f else 0.16f),
                    topLeft = Offset(cX0, clipPadPx),
                    size = Size((cX1 - cX0).coerceAtLeast(2f), tileH),
                    cornerRadius = CornerRadius(clipCornerPx, clipCornerPx),
                )

                // Filmstrip tiles mapped to clip's source window
                val stepMs = 2_000L
                val srcSpan = clip.sourceDurationMs.coerceAtLeast(1L)
                var localTl = 0L
                while (localTl < clipDurTl) {
                    val segEndTl = (localTl + stepMs).coerceAtMost(clipDurTl)
                    val tx0 = msToX(clipStartTl + localTl).coerceAtLeast(cX0)
                    val tx1 = msToX(clipStartTl + segEndTl).coerceAtMost(cX1)
                    val w = (tx1 - tx0).coerceAtLeast(1f)
                    if (tx1 >= 0f && tx0 <= size.width) {
                        val rawSrcOffset = if (clip.speedCurve?.isActive() == true) {
                            SpeedCurveMapper.timelineOffsetToSourceOffset(localTl, srcSpan, clip.speedCurve)
                        } else {
                            (localTl * clip.safeSpeed.toDouble()).toLong()
                        }
                        val mappedOffset = if (clip.reversed) srcSpan - rawSrcOffset else rawSrcOffset
                        val srcMs = (clip.srcStartMs + mappedOffset)
                            .coerceIn(clip.srcStartMs, clip.srcStartMs + srcSpan)
                        val bucket = (srcMs / 2_000L) * 2_000L
                        val bmp = if (clip.sourceId == MAIN_SOURCE_ID) {
                            decodedMainThumbs[bucket]
                        } else {
                            decodedSourceThumbs["${clip.sourceId}:$bucket"]
                        }
                        if (bmp != null) {
                            drawImage(
                                image = bmp,
                                dstOffset = IntOffset(tx0.roundToInt(), clipPadPx.roundToInt()),
                                dstSize = IntSize(w.roundToInt().coerceAtLeast(1), tileH.roundToInt().coerceAtLeast(1)),
                            )
                        } else {
                            val tileIdx = ((bucket / 2_000L) + idx).toInt()
                            drawRect(
                                color = if (tileIdx % 2 == 0) tilePlaceholderA else tilePlaceholderB,
                                topLeft = Offset(tx0, clipPadPx),
                                size = Size(w, tileH),
                            )
                        }
                    }
                    localTl += stepMs
                }

                // Clip separator cut line
                if (idx > 0 && cX0 in 0f..size.width) {
                    drawLine(
                        color = selectionColor.copy(alpha = 0.65f),
                        start = Offset(cX0, clipPadPx),
                        end = Offset(cX0, size.height - clipPadPx),
                        strokeWidth = 2f,
                    )
                }

                // Speed & freeze badges inside clip
                val clipVisLeft = cX0.coerceAtLeast(0f) + with(density) { 4.dp.toPx() }
                val clipVisRight = cX1.coerceAtMost(size.width)
                var badgeX = clipVisLeft
                val badgeY = clipPadPx + with(density) { 3.dp.toPx() }
                val badgePadH = with(density) { 4.dp.toPx() }
                val badgePadV = with(density) { 1.dp.toPx() }
                if (abs(clip.safeSpeed - 1f) > 0.01f && clipVisRight - badgeX > with(density) { 26.dp.toPx() }) {
                    val speedText = formatSpeedBadge(clip.safeSpeed)
                    val measured = textMeasurer.measure(speedText, badgeTextStyle)
                    val pillW = measured.size.width + badgePadH * 2f
                    val pillH = measured.size.height + badgePadV * 2f
                    if (badgeX + pillW <= clipVisRight - 2f) {
                        drawRoundRect(
                            color = badgeBg,
                            topLeft = Offset(badgeX, badgeY),
                            size = Size(pillW, pillH),
                            cornerRadius = CornerRadius(4f, 4f),
                        )
                        drawText(measured, topLeft = Offset(badgeX + badgePadH, badgeY + badgePadV))
                        badgeX += pillW + with(density) { 3.dp.toPx() }
                    }
                }
                if (clip.freezeFrame && clipVisRight - badgeX > with(density) { 26.dp.toPx() }) {
                    val measured = textMeasurer.measure(freezeBadgeLabel, badgeTextStyle)
                    val pillW = measured.size.width + badgePadH * 2f
                    val pillH = measured.size.height + badgePadV * 2f
                    if (badgeX + pillW <= clipVisRight - 2f) {
                        drawRoundRect(
                            color = palette.primaryFill.copy(alpha = 0.85f),
                            topLeft = Offset(badgeX, badgeY),
                            size = Size(pillW, pillH),
                            cornerRadius = CornerRadius(4f, 4f),
                        )
                        drawText(measured, topLeft = Offset(badgeX + badgePadH, badgeY + badgePadV))
                    }
                }

                // Multi-select highlight + check indicator
                if (isEditMode && clip.id in selectedClipIds) {
                    drawRoundRect(
                        color = palette.primaryFill,
                        topLeft = Offset(cX0 + 1f, clipPadPx),
                        size = Size((cX1 - cX0 - 2f).coerceAtLeast(4f), tileH),
                        cornerRadius = CornerRadius(clipCornerPx, clipCornerPx),
                        style = Stroke(width = with(density) { 2.5.dp.toPx() }),
                    )
                    val r = with(density) { 7.dp.toPx() }
                    val cx = (cX1 - r - 4f).coerceAtLeast(cX0 + r + 2f)
                    val cy = clipPadPx + r + 4f
                    if (cx in 0f..size.width) {
                        drawCircle(color = palette.primaryFill, radius = r, center = Offset(cx, cy))
                    }
                } else if (isEditMode && clip.id == selectedClipId) {
                    drawRoundRect(
                        color = selectionColor,
                        topLeft = Offset(cX0 + 1f, clipPadPx),
                        size = Size((cX1 - cX0 - 2f).coerceAtLeast(4f), tileH),
                        cornerRadius = CornerRadius(clipCornerPx, clipCornerPx),
                        style = Stroke(width = with(density) { 2.dp.toPx() }),
                    )
                }
            }

            // Snap line overlay during trim drag
            snapLineMs?.let { sMs ->
                val sx = msToX(sMs)
                if (sx in 0f..size.width) {
                    drawLine(
                        color = snapColor,
                        start = Offset(sx, 0f),
                        end = Offset(sx, size.height),
                        strokeWidth = with(density) { 1.dp.toPx() },
                    )
                }
            }
        }

        // Trim handles overlay for selected clip in EDIT mode (40dp touch zone, 14dp visual bar)
        if (isEditMode && selectedClipId != null) {
            val selIdx = clips.indexOfFirst { it.id == selectedClipId }
            if (selIdx >= 0 && viewportWidthPx > 0f) {
                val clip = clips[selIdx]
                val clipStartTl = clipOffsets[selIdx]
                val clipEndTl = clipStartTl + clip.timelineDurationMs
                val centerX = viewportWidthPx * 0.5f
                val leftX = centerX + ((clipStartTl - playheadMs).toFloat() / 1000f) * pxPerSec
                val rightX = centerX + ((clipEndTl - playheadMs).toFloat() / 1000f) * pxPerSec
                val touchHalfPx = with(density) { (TrimHandleTouchWidth * 0.5f).toPx() }
                val startCd = stringResource(R.string.dubbing_edit_trim_start_cd)
                val endCd = stringResource(R.string.dubbing_edit_trim_end_cd)

                val startDragSrc = rememberUpdatedState(clip.srcStartMs)
                val endDragSrc = rememberUpdatedState(clip.srcEndMs)
                val curClip = rememberUpdatedState(clip)
                val curPxPerSec = rememberUpdatedState(pxPerSec)
                val curStartTl = rememberUpdatedState(clipStartTl)
                val curEndTl = rememberUpdatedState(clipEndTl)
                var isDraggingStart by remember(clip.id) { mutableStateOf(false) }
                var isDraggingEnd by remember(clip.id) { mutableStateOf(false) }

                if (isDraggingStart || leftX in -touchHalfPx..(viewportWidthPx + touchHalfPx)) {
                    var dragDeltaPx by remember(clip.id) { mutableFloatStateOf(0f) }
                    var originStartTl by remember(clip.id) { mutableStateOf(clipStartTl) }
                    var originTlDur by remember(clip.id) { mutableStateOf(clip.timelineDurationMs) }
                    var originSrcStart by remember(clip.id) { mutableStateOf(clip.srcStartMs) }
                    var originSrcEnd by remember(clip.id) { mutableStateOf(clip.srcEndMs) }
                    TrimHandleOverlay(
                        isStart = true,
                        stateDesc = startCd,
                        color = selectionColor,
                        offsetX = (leftX - touchHalfPx).roundToInt().coerceIn(-touchHalfPx.roundToInt(), (viewportWidthPx - touchHalfPx).roundToInt()),
                        testTag = "clip_trim_start_handle",
                        onDragStart = {
                            isDraggingStart = true
                            val c = curClip.value
                            originSrcStart = startDragSrc.value
                            originSrcEnd = endDragSrc.value
                            originStartTl = curStartTl.value
                            originTlDur = c.timelineDurationMs
                            dragDeltaPx = 0f
                        },
                        onDragDelta = { dx ->
                            val c = curClip.value
                            val pps = curPxPerSec.value.coerceAtLeast(1f)
                            dragDeltaPx += dx
                            val rawDeltaTl = ((dragDeltaPx / pps) * 1000f).roundToLong()
                            val snappedTl = computeSnap(originStartTl + rawDeltaTl, c.id)
                            snapLineMs = snappedTl
                            if (snappedTl != null && snappedTl != lastSnappedMs) {
                                lastSnappedMs = snappedTl
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            } else if (snappedTl == null) {
                                lastSnappedMs = null
                            }
                            val effectiveDeltaTl = (snappedTl ?: (originStartTl + rawDeltaTl)) - originStartTl
                            val targetSrc = mapEdgeDeltaToSourceMs(
                                clip = c,
                                isLeftVisualEdge = true,
                                deltaTlMs = effectiveDeltaTl,
                                originSrcStart = originSrcStart,
                                originSrcEnd = originSrcEnd,
                                originTlDur = originTlDur,
                            )
                            if (c.reversed) {
                                latestOnPreviewEnd(c.id, targetSrc)
                            } else {
                                latestOnPreviewStart(c.id, targetSrc)
                            }
                        },
                        onDragEnd = {
                            isDraggingStart = false
                            snapLineMs = null
                            lastSnappedMs = null
                            latestOnCommitTrim()
                        },
                    )
                }

                if (isDraggingEnd || rightX in -touchHalfPx..(viewportWidthPx + touchHalfPx)) {
                    var dragDeltaPx by remember(clip.id) { mutableFloatStateOf(0f) }
                    var originEndTl by remember(clip.id) { mutableStateOf(clipEndTl) }
                    var originTlDur by remember(clip.id) { mutableStateOf(clip.timelineDurationMs) }
                    var originSrcStart by remember(clip.id) { mutableStateOf(clip.srcStartMs) }
                    var originSrcEnd by remember(clip.id) { mutableStateOf(clip.srcEndMs) }
                    TrimHandleOverlay(
                        isStart = false,
                        stateDesc = endCd,
                        color = selectionColor,
                        offsetX = (rightX - touchHalfPx).roundToInt().coerceIn(-touchHalfPx.roundToInt(), (viewportWidthPx - touchHalfPx).roundToInt()),
                        testTag = "clip_trim_end_handle",
                        onDragStart = {
                            isDraggingEnd = true
                            val c = curClip.value
                            originSrcStart = startDragSrc.value
                            originSrcEnd = endDragSrc.value
                            originEndTl = curEndTl.value
                            originTlDur = c.timelineDurationMs
                            dragDeltaPx = 0f
                        },
                        onDragDelta = { dx ->
                            val c = curClip.value
                            val pps = curPxPerSec.value.coerceAtLeast(1f)
                            dragDeltaPx += dx
                            val rawDeltaTl = ((dragDeltaPx / pps) * 1000f).roundToLong()
                            val snappedTl = computeSnap(originEndTl + rawDeltaTl, c.id)
                            snapLineMs = snappedTl
                            if (snappedTl != null && snappedTl != lastSnappedMs) {
                                lastSnappedMs = snappedTl
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            } else if (snappedTl == null) {
                                lastSnappedMs = null
                            }
                            val effectiveDeltaTl = (snappedTl ?: (originEndTl + rawDeltaTl)) - originEndTl
                            val targetSrc = mapEdgeDeltaToSourceMs(
                                clip = c,
                                isLeftVisualEdge = false,
                                deltaTlMs = effectiveDeltaTl,
                                originSrcStart = originSrcStart,
                                originSrcEnd = originSrcEnd,
                                originTlDur = originTlDur,
                            )
                            if (c.reversed) {
                                latestOnPreviewStart(c.id, targetSrc)
                            } else {
                                latestOnPreviewEnd(c.id, targetSrc)
                            }
                        },
                        onDragEnd = {
                            isDraggingEnd = false
                            snapLineMs = null
                            lastSnappedMs = null
                            latestOnCommitTrim()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TrimHandleOverlay(
    isStart: Boolean,
    stateDesc: String,
    color: Color,
    offsetX: Int,
    testTag: String,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val latestOnStart by rememberUpdatedState(onDragStart)
    val latestOnDelta by rememberUpdatedState(onDragDelta)
    val latestOnEnd by rememberUpdatedState(onDragEnd)
    val barShape = if (isStart) {
        RoundedCornerShape(topStart = 5.dp, bottomStart = 5.dp)
    } else {
        RoundedCornerShape(topEnd = 5.dp, bottomEnd = 5.dp)
    }
    Box(
        modifier = Modifier
            .offset { IntOffset(offsetX, 0) }
            .width(TrimHandleTouchWidth)
            .fillMaxHeight()
            .pointerInput(isStart) {
                detectHorizontalDragGestures(
                    onDragStart = { latestOnStart() },
                    onDragEnd = { latestOnEnd() },
                    onDragCancel = { latestOnEnd() },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        latestOnDelta(dragAmount)
                    },
                )
            }
            .semantics { stateDescription = stateDesc }
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(TrimHandleVisualWidth)
                .fillMaxHeight()
                .padding(vertical = 4.dp)
                .clip(barShape)
                .background(color),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isStart) Icons.Default.ChevronLeft else Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.background,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

@Composable
private fun ClipReorderStrip(
    clips: List<VideoClip>,
    selectedClipId: String?,
    decodedMainThumbs: Map<Long, ImageBitmap>,
    decodedSourceThumbs: Map<String, ImageBitmap>,
    onMoveClip: (Int, Int) -> Unit,
    onExitReorderMode: () -> Unit,
) {
    val palette = NexoTheme.colors
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val tilePx = with(density) { 44.dp.toPx() }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            clips.forEachIndexed { idx, clip ->
                val bucket = (clip.srcStartMs / 2_000L) * 2_000L
                val bmp = if (clip.sourceId == MAIN_SOURCE_ID) {
                    decodedMainThumbs[bucket]
                } else {
                    decodedSourceThumbs["${clip.sourceId}:$bucket"]
                }
                var dragAccum by remember(clip.id) { mutableFloatStateOf(0f) }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(palette.videoClipFill.copy(alpha = 0.25f))
                        .border(
                            width = if (clip.id == selectedClipId) 2.dp else 1.dp,
                            color = if (clip.id == selectedClipId) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                            shape = RoundedCornerShape(6.dp),
                        )
                        .pointerInput(idx, clips.size) {
                            detectHorizontalDragGestures(
                                onDragEnd = { dragAccum = 0f },
                                onDragCancel = { dragAccum = 0f },
                                onHorizontalDrag = { change, amount ->
                                    change.consume()
                                    dragAccum += amount
                                    if (dragAccum > tilePx * 0.6f && idx < clips.lastIndex) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onMoveClip(idx, idx + 1)
                                        dragAccum = 0f
                                    } else if (dragAccum < -tilePx * 0.6f && idx > 0) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onMoveClip(idx, idx - 1)
                                        dragAccum = 0f
                                    }
                                },
                            )
                        }
                        .testTag("reorder_clip_$idx"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Movie,
                            contentDescription = null,
                            tint = palette.videoClipFill,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = "${idx + 1}",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(topStart = 3.dp))
                            .padding(horizontal = 2.dp),
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(6.dp))
                .background(palette.activeChip.container)
                .clickable(onClick = onExitReorderMode)
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .testTag("reorder_done_button"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(Icons.Default.Check, contentDescription = null, tint = palette.activeChip.content, modifier = Modifier.size(14.dp))
            Text(
                text = stringResource(R.string.dubbing_edit_reorder_done),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                color = palette.activeChip.content,
            )
        }
    }
}

@Composable
internal fun PinnedAddClipButton(
    dividerColor: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .width(48.dp)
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
            modifier = Modifier
                .fillMaxSize()
                .testTag("edit_add_clip_button"),
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = stringResource(R.string.dubbing_edit_add_clip_cd),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private fun mapEdgeDeltaToSourceMs(
    clip: VideoClip,
    isLeftVisualEdge: Boolean,
    deltaTlMs: Long,
    originSrcStart: Long,
    originSrcEnd: Long,
    originTlDur: Long,
): Long {
    val srcSpan = (originSrcEnd - originSrcStart).coerceAtLeast(1L)
    val curve = clip.speedCurve?.takeIf { it.isActive() }
    val localTl = if (isLeftVisualEdge) deltaTlMs else originTlDur + deltaTlMs
    val rawSrcOffset = when {
        localTl < 0L -> {
            val startSpeed = if (curve != null) SpeedCurveMapper.sampleSpeedAt(curve, 0f) else clip.safeSpeed
            (localTl * startSpeed.toDouble()).roundToLong()
        }
        localTl > originTlDur -> {
            val endSpeed = if (curve != null) SpeedCurveMapper.sampleSpeedAt(curve, 1f) else clip.safeSpeed
            srcSpan + ((localTl - originTlDur) * endSpeed.toDouble()).roundToLong()
        }
        curve != null -> {
            SpeedCurveMapper.timelineOffsetToSourceOffset(localTl, srcSpan, curve)
        }
        else -> {
            (localTl * clip.safeSpeed.toDouble()).roundToLong()
        }
    }
    val mappedOffset = if (clip.reversed) srcSpan - rawSrcOffset else rawSrcOffset
    return originSrcStart + mappedOffset
}

private fun findClipAtTimelineMs(clips: List<VideoClip>, timelineMs: Long): VideoClip? {
    var cursor = 0L
    for (clip in clips) {
        val end = cursor + clip.timelineDurationMs
        if (timelineMs in cursor..end) return clip
        cursor = end
    }
    return null
}
