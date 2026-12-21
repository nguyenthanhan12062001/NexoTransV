package com.nexo.transvideo.feature.dubbing.impl.studio.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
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
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.SubtitleLane
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.core.ui.theme.resolveSegmentVisualStyle
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.decodeBitmapFile
import com.nexo.transvideo.feature.dubbing.impl.formatTimeCompact
import kotlin.math.abs
import kotlin.math.roundToLong

private val TrackHeaderWidth = 84.dp
private val PinnedActionWidth = 48.dp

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
    importedSegments: List<DubSegment> = emptyList(),
    showImportedSubtitleLane: Boolean = importedSegments.isNotEmpty(),
    maxViewportHeight: Dp = Dp.Unspecified,
    onClearSubtitleLane: ((SubtitleLane) -> Unit)? = null,
    selectedSegmentIds: Set<String> = emptySet(),
    onLongPressSegment: ((DubSegment) -> Unit)? = null,
    videoClips: List<VideoClip> = emptyList(),
    selectedClipId: String? = null,
    isEditMode: Boolean = false,
    isReorderMode: Boolean = false,
    sourceThumbnails: Map<String, String> = emptyMap(),
    onRequestSourceThumbnail: (sourceId: String, bucketMs: Long) -> Unit = { _, _ -> },
    onSelectClip: (String) -> Unit = {},
    onEnterReorderMode: () -> Unit = {},
    onExitReorderMode: () -> Unit = {},
    onMoveClip: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> },
    onPreviewTrimStart: (clipId: String, newSrcStartMs: Long) -> Unit = { _, _ -> },
    onPreviewTrimEnd: (clipId: String, newSrcEndMs: Long) -> Unit = { _, _ -> },
    onCommitTrim: () -> Unit = {},
    onAddClipClick: (() -> Unit)? = null,
    overlays: List<OverlayItem> = emptyList(),
    selectedOverlayId: String? = null,
    musicTracks: List<AudioOverlayTrack> = emptyList(),
    selectedMusicTrackId: String? = null,
    onSelectOverlay: (String) -> Unit = {},
    onSelectMusicTrack: (String) -> Unit = {},
    markers: List<TimelineMarker> = emptyList(),
    mainTrackMagnet: Boolean = true,
    selectedClipIds: Set<String> = emptySet(),
    onToggleClipTransformKeyframe: ((clipId: String, easing: EasingKind) -> Unit)? = null,
    onMoveClipKeyframe: ((clipId: String, oldRelMs: Long, newRelMs: Long) -> Unit)? = null,
    onSetClipKeyframeEasing: ((clipId: String, relMs: Long, easing: EasingKind) -> Unit)? = null,
    onDeleteClipKeyframe: ((clipId: String, relMs: Long) -> Unit)? = null,
) {
    val safeDurationMs = durationMs.coerceAtLeast(1_000L)
    val palette = NexoTheme.colors
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val textMeasurer: TextMeasurer = rememberTextMeasurer()

    val rulerHeight = 20.dp
    val mediaLaneHeight = maxOf(laneHeight, if (isEditMode) 44.dp else 36.dp)
    val dubLaneHeight = maxOf(laneHeight, 38.dp)
    val subLaneHeight = maxOf(laneHeight, 48.dp)
    val showImportedRow = showSubtitleLane && (showImportedSubtitleLane || importedSegments.isNotEmpty())

    val bgColor = MaterialTheme.colorScheme.surfaceContainerLow
    val dividerColor = MaterialTheme.colorScheme.outline.copy(alpha = if (palette.isDark) 0.42f else 0.50f)
    val tickTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    val videoAccent = palette.videoClipFill
    val origAccent = palette.waveOriginal.copy(alpha = 1f)
    val dubAccent = MaterialTheme.colorScheme.primary
    val textAccent = MaterialTheme.colorScheme.secondary
    val musicAccent = MaterialTheme.colorScheme.tertiary
    val subAccent = palette.tight
    val importedAccent = palette.fits
    val videoLaneBg = videoAccent.copy(alpha = if (palette.isDark) 0.08f else 0.07f)
    val origLaneBg = origAccent.copy(alpha = if (palette.isDark) 0.07f else 0.07f)
    val dubLaneBg = dubAccent.copy(alpha = if (palette.isDark) 0.09f else 0.08f)
    val textLaneBg = textAccent.copy(alpha = if (palette.isDark) 0.08f else 0.08f)
    val musicLaneBg = musicAccent.copy(alpha = if (palette.isDark) 0.08f else 0.08f)
    val subLaneBg = subAccent.copy(alpha = if (palette.isDark) 0.08f else 0.09f)
    val importedLaneBg = importedAccent.copy(alpha = if (palette.isDark) 0.09f else 0.10f)
    val subClipColor = subAccent.copy(alpha = if (palette.isDark) 0.24f else 0.28f)
    val importedClipColor = importedAccent.copy(alpha = if (palette.isDark) 0.26f else 0.30f)
    val textBlockColor = textAccent.copy(alpha = if (palette.isDark) 0.28f else 0.26f)
    val musicBlockColor = musicAccent.copy(alpha = if (palette.isDark) 0.28f else 0.26f)
    val subTextColor = MaterialTheme.colorScheme.onSurface
    val waveColor = palette.waveOriginal
    val playheadColor = palette.playhead
    val reviewDotColor = palette.reviewDot

    var viewportWidthPx by remember { mutableFloatStateOf(900f) }
    val latestPlayheadMs by rememberUpdatedState(playheadMs)
    val latestSegments by rememberUpdatedState(segments)
    val latestOnRequestThumb by rememberUpdatedState(onRequestThumbnail)
    val latestOnScrubTo by rememberUpdatedState(onScrubTo)
    val latestOnSelectSegment by rememberUpdatedState(onSelectSegment)
    val latestOnZoomChange by rememberUpdatedState(onZoomChange)
    val latestSelectedSegmentIds by rememberUpdatedState(selectedSegmentIds)
    val latestOnLongPressSegment by rememberUpdatedState(onLongPressSegment)

    val decodedThumbs = remember { mutableStateMapOf<Long, ImageBitmap>() }
    LaunchedEffect(thumbnails) {
        for ((bucketMs, path) in thumbnails) {
            if (!decodedThumbs.containsKey(bucketMs)) {
                val bmp = decodeBitmapFile(path, maxSampleSize = 1)
                if (bmp != null) {
                    if (decodedThumbs.size > 32) {
                        val oldest = decodedThumbs.keys.minByOrNull { abs(it - latestPlayheadMs) }
                        if (oldest != null && oldest != bucketMs) decodedThumbs.remove(oldest)
                    }
                    decodedThumbs[bucketMs] = bmp.asImageBitmap()
                }
            }
        }
    }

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

    val clipPadPx = with(density) { 4.dp.toPx() }
    val clipCornerPx = with(density) { 5.dp.toPx() }
    val minHitWidthPx = with(density) { 48.dp.toPx() }
    val hasSelectedDub = selectedSegmentId != null && segments.any { it.id == selectedSegmentId }
    val scrollState = rememberScrollState()

    val horizontalScrubModifier = Modifier
        .pointerInput(safeDurationMs, pxPerSec) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent()
                    val pressedCount = event.changes.count { it.pressed }
                    if (pressedCount >= 2) {
                        val zoomChange = event.calculateZoom()
                        if (abs(zoomChange - 1f) > 0.01f) {
                            latestOnZoomChange(zoomChange)
                        }
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
        .pointerInput(safeDurationMs, pxPerSec) {
            detectHorizontalDragGestures { change, dragAmount ->
                change.consume()
                val deltaMs = (-(dragAmount / pxPerSec) * 1000f).roundToLong()
                latestOnScrubTo((latestPlayheadMs + deltaMs).coerceIn(0L, safeDurationMs))
            }
        }

    fun Modifier.tapForPlayheadOrSegment(allowSegmentHit: Boolean): Modifier =
        this.pointerInput(safeDurationMs, pxPerSec, allowSegmentHit) {
            detectTapGestures(
                onLongPress = { offset ->
                    val longPressCb = latestOnLongPressSegment ?: return@detectTapGestures
                    if (!allowSegmentHit) return@detectTapGestures
                    val centerX = size.width * 0.5f
                    val hitSegment = findTappedSegment(
                        tapX = offset.x,
                        centerX = centerX,
                        playheadMs = latestPlayheadMs,
                        pxPerSec = pxPerSec,
                        segments = latestSegments,
                        minHitWidthPx = minHitWidthPx,
                    )
                    if (hitSegment != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        longPressCb(hitSegment)
                    }
                },
                onTap = { offset ->
                    val centerX = size.width * 0.5f
                    val tappedMs = (latestPlayheadMs + ((offset.x - centerX) / pxPerSec) * 1000f)
                        .roundToLong()
                        .coerceIn(0L, safeDurationMs)
                    val hitSegment = if (allowSegmentHit) {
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
                        val longPressCb = latestOnLongPressSegment
                        if (latestSelectedSegmentIds.isNotEmpty() && longPressCb != null) {
                            longPressCb(hitSegment)
                        } else {
                            latestOnSelectSegment(hitSegment)
                        }
                    } else {
                        latestOnScrubTo(tappedMs)
                    }
                },
            )
        }

    val scrollAreaModifier = if (maxViewportHeight != Dp.Unspecified) {
        Modifier
            .fillMaxWidth()
            .heightIn(max = (maxViewportHeight - rulerHeight).coerceAtLeast(48.dp))
    } else {
        Modifier.fillMaxWidth()
    }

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

        // Pinned time ruler row (never scrolls vertically)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(rulerHeight),
        ) {
            Spacer(
                modifier = Modifier
                    .width(TrackHeaderWidth)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceContainer),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clipToBounds()
                    .then(horizontalScrubModifier)
                    .tapForPlayheadOrSegment(allowSegmentHit = false)
                    .testTag("timeline_ruler"),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    viewportWidthPx = size.width
                    val centerX = size.width * 0.5f
                    fun msToX(ms: Long): Float =
                        centerX + ((ms - playheadMs).toFloat() / 1000f) * pxPerSec

                    val visLeft = (playheadMs - (centerX / pxPerSec * 1000f)).toLong().coerceAtLeast(0L)
                    val visRight = (playheadMs + ((size.width - centerX) / pxPerSec * 1000f)).toLong()
                        .coerceAtMost(safeDurationMs)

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
                                style = TextStyle(color = tickTextColor, fontSize = 10.sp),
                            )
                            drawLine(
                                color = dividerColor,
                                start = Offset(x, size.height - 4f),
                                end = Offset(x, size.height),
                                strokeWidth = 1f,
                            )
                        }
                        tickMs += stepMs
                    }

                    // Beat & manual timeline markers along ruler
                    markers.forEach { mk ->
                        val mx = msToX(mk.tMs)
                        if (mx in -12f..(size.width + 12f)) {
                            val mkColor = Color(mk.colorArgb)
                            val tipY = size.height - 1f
                            val topY = size.height * 0.45f
                            val midY = (topY + tipY) * 0.5f
                            val halfW = 4.5f
                            val diamond = Path().apply {
                                moveTo(mx, topY)
                                lineTo(mx + halfW, midY)
                                lineTo(mx, tipY)
                                lineTo(mx - halfW, midY)
                                close()
                            }
                            drawPath(path = diamond, color = mkColor)
                        }
                    }

                    // Top playhead handle
                    drawLine(
                        color = playheadColor,
                        start = Offset(centerX, size.height * 0.5f),
                        end = Offset(centerX, size.height),
                        strokeWidth = 3f,
                    )
                    drawCircle(
                        color = playheadColor,
                        radius = 7f,
                        center = Offset(centerX, size.height * 0.5f),
                    )
                }
            }
        }

        // Vertically scrollable track list (CapCut-style)
        Box(
            modifier = scrollAreaModifier
                .testTag("timeline_canvas"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .testTag("timeline_vertical_scroll"),
            ) {
                // Track 0: Text & Sticker Overlays
                if (overlays.isNotEmpty() || isEditMode) {
                    TimelineTrackRow(
                        icon = Icons.Default.Title,
                        label = stringResource(R.string.dubbing_timeline_track_text),
                        accentColor = textAccent,
                        laneBg = textLaneBg,
                        dividerColor = dividerColor,
                        highlighted = selectedOverlayId != null,
                        height = laneHeight,
                    ) {
                        TextOverlayLaneCanvas(
                            overlays = overlays,
                            selectedOverlayId = selectedOverlayId,
                            playheadMs = playheadMs,
                            pxPerSec = pxPerSec,
                            safeDurationMs = safeDurationMs,
                            textMeasurer = textMeasurer,
                            blockColor = textBlockColor,
                            selectionStrokeColor = textAccent,
                            textColor = subTextColor,
                            horizontalScrubModifier = horizontalScrubModifier,
                            onSelectOverlay = onSelectOverlay,
                            onScrubTo = onScrubTo,
                        )
                    }
                }

                // Track 1: Video Filmstrip / Interactive Clip Lane
                val effectiveClips = remember(videoClips, safeDurationMs) {
                    videoClips.ifEmpty {
                        listOf(
                            VideoClip(
                                id = "main_1",
                                originId = "orig_main_1",
                                sourceId = MAIN_SOURCE_ID,
                                srcStartMs = 0L,
                                srcEndMs = safeDurationMs,
                            ),
                        )
                    }
                }
                TimelineTrackRow(
                    icon = Icons.Default.Movie,
                    label = stringResource(R.string.dubbing_timeline_track_video),
                    accentColor = videoAccent,
                    laneBg = videoLaneBg,
                    dividerColor = dividerColor,
                    highlighted = isEditMode || selectedClipId != null,
                    height = mediaLaneHeight,
                    pinnedEndAction = if (isEditMode && onAddClipClick != null && !isReorderMode) {
                        {
                            PinnedAddClipButton(
                                dividerColor = dividerColor,
                                onClick = onAddClipClick,
                            )
                        }
                    } else null,
                ) {
                    VideoClipLaneContent(
                        clips = effectiveClips,
                        selectedClipId = selectedClipId,
                        isEditMode = isEditMode,
                        isReorderMode = isReorderMode,
                        playheadMs = playheadMs,
                        safeDurationMs = safeDurationMs,
                        pxPerSec = pxPerSec,
                        viewportWidthPx = viewportWidthPx,
                        segments = segments,
                        decodedMainThumbs = decodedThumbs,
                        sourceThumbnails = sourceThumbnails,
                        onRequestSourceThumbnail = onRequestSourceThumbnail,
                        onViewportMeasured = { viewportWidthPx = it },
                        onSelectClip = onSelectClip,
                        onEnterReorderMode = onEnterReorderMode,
                        onExitReorderMode = onExitReorderMode,
                        onMoveClip = onMoveClip,
                        onPreviewTrimStart = onPreviewTrimStart,
                        onPreviewTrimEnd = onPreviewTrimEnd,
                        onCommitTrim = onCommitTrim,
                        onScrubTo = onScrubTo,
                        horizontalScrubModifier = horizontalScrubModifier,
                        markers = markers,
                        mainTrackMagnet = mainTrackMagnet,
                        selectedClipIds = selectedClipIds,
                    )
                }

                // Track 1b: CapCut-style draggable Keyframe diamond bar for selected clip
                if (isEditMode && selectedClipId != null && onToggleClipTransformKeyframe != null) {
                    val selIdx = effectiveClips.indexOfFirst { it.id == selectedClipId }
                    if (selIdx >= 0) {
                        val selClip = effectiveClips[selIdx]
                        val selStartMs = TimelineMapper.clipStartMs(effectiveClips, selIdx)
                        ClipKeyframeStrip(
                            clip = selClip,
                            clipStartTlMs = selStartMs,
                            playheadMs = playheadMs,
                            pxPerSec = pxPerSec,
                            onScrubTo = onScrubTo,
                            onToggleKeyframeAtPlayhead = { easing ->
                                onToggleClipTransformKeyframe(selClip.id, easing)
                            },
                            onMoveKeyframe = { oldMs, newMs ->
                                onMoveClipKeyframe?.invoke(selClip.id, oldMs, newMs)
                            },
                            onSetKeyframeEasing = { relMs, easing ->
                                onSetClipKeyframeEasing?.invoke(selClip.id, relMs, easing)
                            },
                            onDeleteKeyframe = { relMs ->
                                onDeleteClipKeyframe?.invoke(selClip.id, relMs)
                            },
                        )
                    }
                }

                // Track 2: Original Audio Waveform
                TimelineTrackRow(
                    icon = Icons.Default.GraphicEq,
                    label = stringResource(R.string.dubbing_timeline_track_orig),
                    accentColor = origAccent,
                    laneBg = origLaneBg,
                    dividerColor = dividerColor,
                    highlighted = false,
                    height = mediaLaneHeight,
                    canvasModifier = Modifier
                        .then(horizontalScrubModifier)
                        .tapForPlayheadOrSegment(allowSegmentHit = false),
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val centerX = size.width * 0.5f
                        val waveMidY = size.height * 0.5f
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
                                    val halfBar = (size.height * 0.34f) * amp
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
                    }
                }

                // Track 3: Dubbing Clips
                TimelineTrackRow(
                    icon = Icons.Default.RecordVoiceOver,
                    label = stringResource(R.string.dubbing_timeline_track_dub),
                    accentColor = dubAccent,
                    laneBg = dubLaneBg,
                    dividerColor = dividerColor,
                    highlighted = hasSelectedDub,
                    height = dubLaneHeight,
                    canvasModifier = Modifier
                        .then(horizontalScrubModifier)
                        .tapForPlayheadOrSegment(allowSegmentHit = true),
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val centerX = size.width * 0.5f
                        fun msToX(ms: Long): Float =
                            centerX + ((ms - playheadMs).toFloat() / 1000f) * pxPerSec
                        val clipH = (size.height - clipPadPx * 2f).coerceAtLeast(14f)

                        for (seg in segments) {
                            val xStart = msToX(seg.startMs)
                            val xEnd = msToX(seg.endMs)
                            if (xEnd < -20f || xStart > size.width + 20f) continue
                            val blockWidth = (xEnd - xStart).coerceAtLeast(6f)
                            val visual = resolveSegmentVisualStyle(seg, palette)
                            val isSelected = seg.id == selectedSegmentId

                            drawRoundRect(
                                color = visual.clipColor,
                                topLeft = Offset(xStart, clipPadPx),
                                size = Size(blockWidth, clipH),
                                cornerRadius = CornerRadius(clipCornerPx, clipCornerPx),
                            )
                            val isMultiSelected = seg.id in selectedSegmentIds
                            if (isMultiSelected) {
                                drawRoundRect(
                                    color = dubAccent,
                                    topLeft = Offset(xStart - 2f, clipPadPx - 2f),
                                    size = Size(blockWidth + 4f, clipH + 4f),
                                    cornerRadius = CornerRadius(clipCornerPx + 2f, clipCornerPx + 2f),
                                    style = Stroke(width = 4.5f),
                                )
                            } else if (isSelected) {
                                drawRoundRect(
                                    color = playheadColor,
                                    topLeft = Offset(xStart - 1.5f, clipPadPx - 1.5f),
                                    size = Size(blockWidth + 3f, clipH + 3f),
                                    cornerRadius = CornerRadius(clipCornerPx + 1.5f, clipCornerPx + 1.5f),
                                    style = Stroke(width = 3.5f),
                                )
                            }
                            if (visual.showReviewDot && blockWidth > 14f) {
                                drawCircle(
                                    color = reviewDotColor,
                                    radius = 4f,
                                    center = Offset(xStart + blockWidth - 7f, clipPadPx + 7f),
                                )
                            }
                            if (blockWidth > 28f) {
                                val maxChars = (blockWidth / 12f).toInt().coerceIn(3, 30)
                                val rawText = seg.translatedText.ifBlank { seg.sourceText }.replace('\n', ' ')
                                val snippet = if (rawText.length > maxChars) rawText.take(maxChars - 1) + "…" else rawText
                                drawText(
                                    textMeasurer = textMeasurer,
                                    text = snippet,
                                    topLeft = Offset(xStart + 8f, clipPadPx + (clipH - 18f).coerceAtLeast(0f) * 0.3f),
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
                        }
                    }
                }

                // Track 3b: Background Music Overlays
                if (musicTracks.isNotEmpty() || isEditMode) {
                    TimelineTrackRow(
                        icon = Icons.Default.MusicNote,
                        label = stringResource(R.string.dubbing_timeline_track_music),
                        accentColor = musicAccent,
                        laneBg = musicLaneBg,
                        dividerColor = dividerColor,
                        highlighted = selectedMusicTrackId != null,
                        height = laneHeight,
                    ) {
                        MusicLaneCanvas(
                            musicTracks = musicTracks,
                            selectedTrackId = selectedMusicTrackId,
                            playheadMs = playheadMs,
                            pxPerSec = pxPerSec,
                            safeDurationMs = safeDurationMs,
                            textMeasurer = textMeasurer,
                            blockColor = musicBlockColor,
                            selectionStrokeColor = musicAccent,
                            textColor = subTextColor,
                            horizontalScrubModifier = horizontalScrubModifier,
                            onSelectTrack = onSelectMusicTrack,
                            onScrubTo = onScrubTo,
                        )
                    }
                }

                // Track 4: Original Subtitles (with pinned far-right Delete-All button)
                if (showSubtitleLane) {
                    TimelineTrackRow(
                        icon = Icons.Default.Subtitles,
                        label = stringResource(R.string.dubbing_timeline_track_sub_orig),
                        accentColor = subAccent,
                        laneBg = subLaneBg,
                        dividerColor = dividerColor,
                        highlighted = false,
                        height = subLaneHeight,
                        canvasModifier = Modifier
                            .then(horizontalScrubModifier)
                            .tapForPlayheadOrSegment(allowSegmentHit = true),
                        pinnedEndAction = if (onClearSubtitleLane != null) {
                            {
                                PinnedDeleteLaneButton(
                                    enabled = segments.isNotEmpty(),
                                    contentDescription = stringResource(R.string.dubbing_timeline_clear_orig_cd),
                                    dividerColor = dividerColor,
                                    testTag = "timeline_clear_orig_sub_button",
                                    onClick = { onClearSubtitleLane(SubtitleLane.ORIGINAL) },
                                )
                            }
                        } else null,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawSubtitleClips(
                                segments = segments,
                                playheadMs = playheadMs,
                                pxPerSec = pxPerSec,
                                clipPadPx = clipPadPx,
                                clipCornerPx = clipCornerPx,
                                clipColor = subClipColor,
                                textColor = subTextColor,
                                preferSourceText = true,
                                textMeasurer = textMeasurer,
                                selectedSegmentIds = selectedSegmentIds,
                                selectionStrokeColor = dubAccent,
                            )
                        }
                    }
                }

                // Track 5: User-Imported Subtitles (with pinned far-right Delete-All button)
                if (showImportedRow) {
                    TimelineTrackRow(
                        icon = Icons.Default.UploadFile,
                        label = stringResource(R.string.dubbing_timeline_track_sub_imported),
                        accentColor = importedAccent,
                        laneBg = importedLaneBg,
                        dividerColor = dividerColor,
                        highlighted = importedSegments.isNotEmpty(),
                        height = subLaneHeight,
                        canvasModifier = Modifier
                            .then(horizontalScrubModifier)
                            .tapForPlayheadOrSegment(allowSegmentHit = false),
                        pinnedEndAction = if (onClearSubtitleLane != null) {
                            {
                                PinnedDeleteLaneButton(
                                    enabled = importedSegments.isNotEmpty(),
                                    contentDescription = stringResource(R.string.dubbing_timeline_clear_imported_cd),
                                    dividerColor = dividerColor,
                                    testTag = "timeline_clear_imported_sub_button",
                                    onClick = { onClearSubtitleLane(SubtitleLane.IMPORTED) },
                                )
                            }
                        } else null,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawSubtitleClips(
                                segments = importedSegments,
                                playheadMs = playheadMs,
                                pxPerSec = pxPerSec,
                                clipPadPx = clipPadPx,
                                clipCornerPx = clipCornerPx,
                                clipColor = importedClipColor,
                                textColor = subTextColor,
                                preferSourceText = false,
                                textMeasurer = textMeasurer,
                            )
                        }
                    }
                }
            }

            // Continuous center playhead line aligned across the visible scrollable tracks
            Row(modifier = Modifier.matchParentSize()) {
                Spacer(modifier = Modifier.width(TrackHeaderWidth))
                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    val centerX = size.width * 0.5f
                    drawLine(
                        color = playheadColor,
                        start = Offset(centerX, 0f),
                        end = Offset(centerX, size.height),
                        strokeWidth = 3f,
                    )
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSubtitleClips(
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
private fun TimelineTrackRow(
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
private fun PinnedDeleteLaneButton(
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

private fun findTappedSegment(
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
