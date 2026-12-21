package com.nexo.transvideo.feature.dubbing.impl.studio.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.feature.dubbing.impl.R
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal val LaneTrimHandleTouchWidth = 40.dp
internal val LaneTrimHandleVisualWidth = 12.dp

/**
 * Finds the closest magnetic snap timestamp within [snapThresholdMs], or null when disabled/out of range.
 */
internal fun computeLaneSnapMs(
    candidateMs: Long,
    snapThresholdMs: Long,
    enabled: Boolean,
    playheadMs: Long,
    clips: List<VideoClip>,
    segments: List<DubSegment>,
    markers: List<TimelineMarker>,
    extraTargetsMs: List<Long> = emptyList(),
): Long? {
    if (!enabled) return null
    val targets = buildList {
        add(0L)
        add(playheadMs)
        if (clips.isNotEmpty()) {
            val offsets = TimelineMapper.clipStartOffsetsMs(clips)
            clips.forEachIndexed { idx, clip ->
                add(offsets[idx])
                add(offsets[idx] + clip.timelineDurationMs)
            }
        }
        segments.forEach { seg ->
            add(seg.startMs)
            add(seg.endMs)
        }
        markers.forEach { mk ->
            add(mk.tMs)
        }
        addAll(extraTargetsMs)
    }
    return targets
        .mapNotNull { target ->
            val dist = abs(target - candidateMs)
            if (dist <= snapThresholdMs) target to dist else null
        }
        .minByOrNull { it.second }
        ?.first
}

/**
 * Reusable CapCut-style direct-manipulation overlay for a selected timeline block
 * (Text Overlay, Music Audio, or Effects VFX):
 * - Drag left/right rounded handles (`40.dp` touch zone) to trim start/end with magnetic snap.
 * - Drag the block body horizontally to slip/move it along the timeline with magnetic snap.
 * - Shows a crisp vertical snap guide line while snapped and emits haptic pulses.
 */
@Composable
internal fun SelectedLaneBlockControls(
    itemId: String,
    startMs: Long,
    endMs: Long,
    minDurationMs: Long,
    maxTimelineMs: Long,
    playheadMs: Long,
    pxPerSec: Float,
    viewportWidthPx: Float,
    accentColor: Color,
    snapLineColor: Color,
    tagPrefix: String,
    clips: List<VideoClip>,
    segments: List<DubSegment>,
    markers: List<TimelineMarker>,
    mainTrackMagnet: Boolean,
    onPreviewMove: (newStartMs: Long) -> Unit,
    onPreviewTrim: (newStartMs: Long, newEndMs: Long, isLeftEdge: Boolean) -> Unit,
    onCommit: () -> Unit,
    canExtendStart: Boolean = true,
    maxEndMs: Long = maxTimelineMs,
) {
    if (viewportWidthPx <= 0f) return
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val leftCd = stringResource(R.string.dubbing_timeline_trim_left_cd)
    val rightCd = stringResource(R.string.dubbing_timeline_trim_right_cd)

    val centerX = viewportWidthPx * 0.5f
    val leftX = centerX + ((startMs - playheadMs).toFloat() / 1000f) * pxPerSec
    val rightX = centerX + ((endMs - playheadMs).toFloat() / 1000f) * pxPerSec
    val blockWidthPx = (rightX - leftX).coerceAtLeast(0f)
    val touchWidthPx = with(density) { LaneTrimHandleTouchWidth.toPx() }
    val touchHalfPx = touchWidthPx * 0.5f
    val snapThresholdMs = remember(pxPerSec, density) {
        val eightDpPx = with(density) { 8.dp.toPx() }
        ((eightDpPx / pxPerSec.coerceAtLeast(1f)) * 1000f).roundToLong().coerceIn(40L, 400L)
    }

    var snapLineMs by remember(itemId) { mutableStateOf<Long?>(null) }
    var lastSnappedMs by remember(itemId) { mutableStateOf<Long?>(null) }
    var isDraggingBody by remember(itemId) { mutableStateOf(false) }
    var isDraggingLeft by remember(itemId) { mutableStateOf(false) }
    var isDraggingRight by remember(itemId) { mutableStateOf(false) }

    val latestStart by rememberUpdatedState(startMs)
    val latestEnd by rememberUpdatedState(endMs)
    val latestPlayhead by rememberUpdatedState(playheadMs)
    val latestPxPerSec by rememberUpdatedState(pxPerSec)
    val latestClips by rememberUpdatedState(clips)
    val latestSegments by rememberUpdatedState(segments)
    val latestMarkers by rememberUpdatedState(markers)
    val latestMagnet by rememberUpdatedState(mainTrackMagnet)
    val latestMaxTimeline by rememberUpdatedState(maxTimelineMs)
    val latestMaxEnd by rememberUpdatedState(maxEndMs)
    val latestCanExtendStart by rememberUpdatedState(canExtendStart)
    val latestOnMove by rememberUpdatedState(onPreviewMove)
    val latestOnTrim by rememberUpdatedState(onPreviewTrim)
    val latestOnCommit by rememberUpdatedState(onCommit)

    fun maybeSnap(candidateMs: Long): Long? {
        val snapped = computeLaneSnapMs(
            candidateMs = candidateMs,
            snapThresholdMs = snapThresholdMs,
            enabled = latestMagnet,
            playheadMs = latestPlayhead,
            clips = latestClips,
            segments = latestSegments,
            markers = latestMarkers,
        )
        snapLineMs = snapped
        if (snapped != null && snapped != lastSnappedMs) {
            lastSnappedMs = snapped
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        } else if (snapped == null) {
            lastSnappedMs = null
        }
        return snapped
    }

    // Vertical snap guide line while dragging
    snapLineMs?.let { sMs ->
        Canvas(modifier = Modifier.fillMaxSize()) {
            val sx = size.width * 0.5f + ((sMs - playheadMs).toFloat() / 1000f) * pxPerSec
            if (sx in 0f..size.width) {
                drawLine(
                    color = snapLineColor,
                    start = Offset(sx, 0f),
                    end = Offset(sx, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
            }
        }
    }

    // Drag-to-move body zone (between the two handles when visible)
    val bodyLeftX = leftX + touchHalfPx
    val bodyRightX = rightX - touchHalfPx
    val bodyWidthPx = bodyRightX - bodyLeftX
    if (isDraggingBody || (bodyWidthPx > 12f && bodyRightX > 0f && bodyLeftX < viewportWidthPx)) {
        var originStart by remember(itemId) { mutableStateOf(startMs) }
        var originDur by remember(itemId) { mutableStateOf((endMs - startMs).coerceAtLeast(minDurationMs)) }
        var dragAccumPx by remember(itemId) { mutableFloatStateOf(0f) }

        val clampedLeft = bodyLeftX.coerceAtLeast(0f)
        val clampedW = (bodyRightX.coerceAtMost(viewportWidthPx) - clampedLeft).coerceAtLeast(0f)
        if (clampedW > 0f || isDraggingBody) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(clampedLeft.roundToInt(), 0) }
                    .width(with(density) { clampedW.coerceAtLeast(1f).toDp() })
                    .fillMaxHeight()
                    .pointerInput(itemId) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                isDraggingBody = true
                                originStart = latestStart
                                originDur = (latestEnd - latestStart).coerceAtLeast(minDurationMs)
                                dragAccumPx = 0f
                            },
                            onDragEnd = {
                                isDraggingBody = false
                                snapLineMs = null
                                lastSnappedMs = null
                                latestOnCommit()
                            },
                            onDragCancel = {
                                isDraggingBody = false
                                snapLineMs = null
                                lastSnappedMs = null
                                latestOnCommit()
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                dragAccumPx += dragAmount
                                val pps = latestPxPerSec.coerceAtLeast(1f)
                                val deltaMs = ((dragAccumPx / pps) * 1000f).roundToLong()
                                val upperStart = (latestMaxTimeline - originDur).coerceAtLeast(0L)
                                val rawStart = (originStart + deltaMs).coerceIn(0L, upperStart)
                                val snappedStart = maybeSnap(rawStart)
                                val snappedEnd = if (snappedStart == null) maybeSnap(rawStart + originDur) else null
                                val finalStart = when {
                                    snappedStart != null -> snappedStart.coerceIn(0L, upperStart)
                                    snappedEnd != null -> (snappedEnd - originDur).coerceIn(0L, upperStart)
                                    else -> rawStart
                                }
                                latestOnMove(finalStart)
                            },
                        )
                    }
                    .testTag("${tagPrefix}_drag_body"),
            )
        }
    }

    // Left trim handle
    if (isDraggingLeft || leftX in -touchHalfPx..(viewportWidthPx + touchHalfPx)) {
        var originStart by remember(itemId) { mutableStateOf(startMs) }
        var originEnd by remember(itemId) { mutableStateOf(endMs) }
        var dragAccumPx by remember(itemId) { mutableFloatStateOf(0f) }

        val minHandleOffset = if (blockWidthPx < touchWidthPx) -touchHalfPx else -touchHalfPx
        val offsetX = (leftX - touchHalfPx).roundToInt()
            .coerceIn(minHandleOffset.roundToInt(), (viewportWidthPx - touchHalfPx).roundToInt())

        LaneTrimHandle(
            isLeft = true,
            stateDesc = leftCd,
            accentColor = accentColor,
            offsetX = offsetX,
            testTag = "${tagPrefix}_trim_left_handle",
            onDragStart = {
                isDraggingLeft = true
                originStart = latestStart
                originEnd = latestEnd
                dragAccumPx = 0f
            },
            onDragDelta = { dx ->
                dragAccumPx += dx
                val pps = latestPxPerSec.coerceAtLeast(1f)
                val deltaMs = ((dragAccumPx / pps) * 1000f).roundToLong()
                val rawStart = originStart + deltaMs
                val minStart = if (latestCanExtendStart) 0L else originStart.coerceAtLeast(0L)
                val maxStart = (originEnd - minDurationMs).coerceAtLeast(minStart)
                val candidate = rawStart.coerceIn(minStart, maxStart)
                val snapped = maybeSnap(candidate)?.coerceIn(minStart, maxStart)
                latestOnTrim(snapped ?: candidate, originEnd, true)
            },
            onDragEnd = {
                isDraggingLeft = false
                snapLineMs = null
                lastSnappedMs = null
                latestOnCommit()
            },
        )
    }

    // Right trim handle
    if (isDraggingRight || rightX in -touchHalfPx..(viewportWidthPx + touchHalfPx)) {
        var originStart by remember(itemId) { mutableStateOf(startMs) }
        var originEnd by remember(itemId) { mutableStateOf(endMs) }
        var dragAccumPx by remember(itemId) { mutableFloatStateOf(0f) }

        val offsetX = (rightX - touchHalfPx).roundToInt()
            .coerceIn(-touchHalfPx.roundToInt(), (viewportWidthPx - touchHalfPx).roundToInt())

        LaneTrimHandle(
            isLeft = false,
            stateDesc = rightCd,
            accentColor = accentColor,
            offsetX = offsetX,
            testTag = "${tagPrefix}_trim_right_handle",
            onDragStart = {
                isDraggingRight = true
                originStart = latestStart
                originEnd = latestEnd
                dragAccumPx = 0f
            },
            onDragDelta = { dx ->
                dragAccumPx += dx
                val pps = latestPxPerSec.coerceAtLeast(1f)
                val deltaMs = ((dragAccumPx / pps) * 1000f).roundToLong()
                val rawEnd = originEnd + deltaMs
                val minEnd = originStart + minDurationMs
                val upperEnd = latestMaxEnd.coerceAtLeast(minEnd)
                val candidate = rawEnd.coerceIn(minEnd, upperEnd)
                val snapped = maybeSnap(candidate)?.coerceIn(minEnd, upperEnd)
                latestOnTrim(originStart, snapped ?: candidate, false)
            },
            onDragEnd = {
                isDraggingRight = false
                snapLineMs = null
                lastSnappedMs = null
                latestOnCommit()
            },
        )
    }
}

@Composable
private fun LaneTrimHandle(
    isLeft: Boolean,
    stateDesc: String,
    accentColor: Color,
    offsetX: Int,
    testTag: String,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val latestOnStart by rememberUpdatedState(onDragStart)
    val latestOnDelta by rememberUpdatedState(onDragDelta)
    val latestOnEnd by rememberUpdatedState(onDragEnd)
    val barShape = if (isLeft) {
        RoundedCornerShape(topStart = 5.dp, bottomStart = 5.dp)
    } else {
        RoundedCornerShape(topEnd = 5.dp, bottomEnd = 5.dp)
    }
    Box(
        modifier = Modifier
            .offset { IntOffset(offsetX, 0) }
            .width(LaneTrimHandleTouchWidth)
            .fillMaxHeight()
            .pointerInput(testTag) {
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
                .width(LaneTrimHandleVisualWidth)
                .fillMaxHeight()
                .padding(vertical = 4.dp)
                .clip(barShape)
                .background(accentColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isLeft) Icons.Default.ChevronLeft else Icons.Default.ChevronRight,
                contentDescription = null,
                tint = Color(0xFF0D1017),
                modifier = Modifier.size(11.dp),
            )
        }
    }
}
