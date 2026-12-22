package com.nexo.transvideo.feature.dubbing.impl.studio.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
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
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.VideoClip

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
    isEditMode: Boolean = false,
    viewportWidthPx: Float = 0f,
    clips: List<VideoClip> = emptyList(),
    segments: List<DubSegment> = emptyList(),
    markers: List<TimelineMarker> = emptyList(),
    mainTrackMagnet: Boolean = true,
    snapLineColor: Color = Color(0xFF2DD4BF),
    onPreviewMove: (overlayId: String, newStartMs: Long) -> Unit = { _, _ -> },
    onPreviewTrim: (overlayId: String, newStartMs: Long, newEndMs: Long) -> Unit = { _, _, _ -> },
    onCommitEdit: () -> Unit = {},
) = OverlayLaneCanvasImpl(
    overlays = overlays,
    selectedOverlayId = selectedOverlayId,
    playheadMs = playheadMs,
    pxPerSec = pxPerSec,
    safeDurationMs = safeDurationMs,
    textMeasurer = textMeasurer,
    blockColor = blockColor,
    selectionStrokeColor = selectionStrokeColor,
    textColor = textColor,
    horizontalScrubModifier = horizontalScrubModifier,
    onSelectOverlay = onSelectOverlay,
    onScrubTo = onScrubTo,
    canvasTestTag = "timeline_lane_text",
    modifier = modifier,
    isEditMode = isEditMode,
    viewportWidthPx = viewportWidthPx,
    clips = clips,
    segments = segments,
    markers = markers,
    mainTrackMagnet = mainTrackMagnet,
    snapLineColor = snapLineColor,
    onPreviewMove = onPreviewMove,
    onPreviewTrim = onPreviewTrim,
    onCommitEdit = onCommitEdit,
)

@Composable
internal fun MediaOverlayLaneCanvas(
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
    isEditMode: Boolean = false,
    viewportWidthPx: Float = 0f,
    clips: List<VideoClip> = emptyList(),
    segments: List<DubSegment> = emptyList(),
    markers: List<TimelineMarker> = emptyList(),
    mainTrackMagnet: Boolean = true,
    snapLineColor: Color = Color(0xFF2DD4BF),
    onPreviewMove: (overlayId: String, newStartMs: Long) -> Unit = { _, _ -> },
    onPreviewTrim: (overlayId: String, newStartMs: Long, newEndMs: Long) -> Unit = { _, _, _ -> },
    onCommitEdit: () -> Unit = {},
) = OverlayLaneCanvasImpl(
    overlays = overlays,
    selectedOverlayId = selectedOverlayId,
    playheadMs = playheadMs,
    pxPerSec = pxPerSec,
    safeDurationMs = safeDurationMs,
    textMeasurer = textMeasurer,
    blockColor = blockColor,
    selectionStrokeColor = selectionStrokeColor,
    textColor = textColor,
    horizontalScrubModifier = horizontalScrubModifier,
    onSelectOverlay = onSelectOverlay,
    onScrubTo = onScrubTo,
    canvasTestTag = "timeline_lane_overlay",
    modifier = modifier,
    isEditMode = isEditMode,
    viewportWidthPx = viewportWidthPx,
    clips = clips,
    segments = segments,
    markers = markers,
    mainTrackMagnet = mainTrackMagnet,
    snapLineColor = snapLineColor,
    onPreviewMove = onPreviewMove,
    onPreviewTrim = onPreviewTrim,
    onCommitEdit = onCommitEdit,
)

@Composable
private fun OverlayLaneCanvasImpl(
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
    canvasTestTag: String,
    modifier: Modifier = Modifier,
    isEditMode: Boolean = false,
    viewportWidthPx: Float = 0f,
    clips: List<VideoClip> = emptyList(),
    segments: List<DubSegment> = emptyList(),
    markers: List<TimelineMarker> = emptyList(),
    mainTrackMagnet: Boolean = true,
    snapLineColor: Color = Color(0xFF2DD4BF),
    onPreviewMove: (overlayId: String, newStartMs: Long) -> Unit = { _, _ -> },
    onPreviewTrim: (overlayId: String, newStartMs: Long, newEndMs: Long) -> Unit = { _, _, _ -> },
    onCommitEdit: () -> Unit = {},
) {
    val latestPlayheadMs by rememberUpdatedState(playheadMs)
    val latestOverlays by rememberUpdatedState(overlays)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val effectiveWidthPx = constraints.maxWidth.toFloat().takeIf { it > 0f } ?: viewportWidthPx
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(horizontalScrubModifier)
                .pointerInput(pxPerSec, safeDurationMs) {
                    detectTapGestures { offset ->
                        val centerX = size.width * 0.5f
                        val tappedMs = (latestPlayheadMs + ((offset.x - centerX) / pxPerSec) * 1000f)
                            .toLong()
                            .coerceIn(0L, safeDurationMs)
                        val hit = latestOverlays
                            .sortedByDescending { it.zIndex }
                            .firstOrNull { tappedMs in it.startMs..it.endMs }
                        if (hit != null) {
                            onSelectOverlay(hit.id)
                        } else {
                            onScrubTo(tappedMs)
                        }
                    }
                }
                .testTag(canvasTestTag),
        ) {
            val centerX = size.width * 0.5f
            fun msToX(ms: Long): Float = centerX + ((ms - playheadMs).toFloat() / 1000f) * pxPerSec
            val padPx = 4.dp.toPx()
            val cornerPx = 5.dp.toPx()
            val blockH = (size.height - padPx * 2f).coerceAtLeast(14f)

            for (ov in overlays.sortedBy { it.zIndex }) {
                val x0 = msToX(ov.startMs)
                val x1 = msToX(ov.endMs.coerceAtLeast(ov.startMs + 250L))
                if (x1 < -20f || x0 > size.width + 20f) continue
                val blockW = (x1 - x0).coerceAtLeast(8f)
                val isSelected = ov.id == selectedOverlayId
                val kindFill = when (ov.kind) {
                    OverlayKind.BITMAP -> Color(0xFF2DD4BF)
                    OverlayKind.PIP_VIDEO -> Color(0xFF7C5CFF)
                    OverlayKind.ADJUSTMENT -> Color(0xFFF59E0B)
                    OverlayKind.TEXT, OverlayKind.STICKER, OverlayKind.SUBTITLE -> blockColor
                }
                val kindTextColor = when (ov.kind) {
                    OverlayKind.BITMAP, OverlayKind.ADJUSTMENT -> Color(0xFF0D1017)
                    OverlayKind.PIP_VIDEO -> Color.White
                    OverlayKind.TEXT, OverlayKind.STICKER, OverlayKind.SUBTITLE -> textColor
                }
                drawRoundRect(
                    color = if (isSelected) kindFill.copy(alpha = 0.72f) else kindFill,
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
                    val kindTag = when (ov.kind) {
                        OverlayKind.BITMAP -> "Ảnh "
                        OverlayKind.PIP_VIDEO -> "PIP "
                        OverlayKind.ADJUSTMENT -> "Màu "
                        OverlayKind.TEXT, OverlayKind.STICKER, OverlayKind.SUBTITLE -> ""
                    }
                    val fallbackTitle = when (ov.kind) {
                        OverlayKind.BITMAP -> "Ảnh"
                        OverlayKind.PIP_VIDEO -> "PIP"
                        OverlayKind.ADJUSTMENT -> "Chỉnh màu"
                        OverlayKind.TEXT, OverlayKind.STICKER, OverlayKind.SUBTITLE -> "T"
                    }
                    val baseTitle = ov.text.trim().ifBlank { fallbackTitle }.replace('\n', ' ')
                    val anchorPrefix = if (ov.anchor != null) "⚓ " else ""
                    val label = "$anchorPrefix[L${ov.zIndex + 1}] $kindTag$baseTitle"
                    val maxChars = (blockW / 11f).toInt().coerceIn(3, 28)
                    val snippet = if (label.length > maxChars) label.take(maxChars - 1) + "…" else label
                    drawText(
                        textMeasurer = textMeasurer,
                        text = snippet,
                        topLeft = Offset(x0 + 6f, padPx + (blockH - 16f).coerceAtLeast(0f) * 0.3f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        size = Size((blockW - 12f).coerceAtLeast(8f), blockH),
                        style = TextStyle(
                            color = kindTextColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }
                val rawKfTimes = (ov.keyframesX + ov.keyframesY + ov.keyframesScale + ov.keyframesRotation + ov.keyframesOpacity)
                    .map { it.tMs }
                    .sorted()
                val distinctKfTimes = mutableListOf<Long>()
                for (t in rawKfTimes) {
                    if (distinctKfTimes.isEmpty() || t - distinctKfTimes.last() >= 40L) {
                        distinctKfTimes.add(t)
                    }
                }
                val diamondR = 4.5f
                val midY = padPx + blockH - 6.5f
                val diamondColor = Color(0xFFFFD54F)
                for (relMs in distinctKfTimes) {
                    val kx = msToX(ov.startMs + relMs)
                    if (kx in x0..x1) {
                        val path = Path().apply {
                            moveTo(kx, midY - diamondR)
                            lineTo(kx + diamondR, midY)
                            lineTo(kx, midY + diamondR)
                            lineTo(kx - diamondR, midY)
                            close()
                        }
                        drawPath(path = path, color = diamondColor)
                    }
                }
            }
        }

        if (isEditMode && selectedOverlayId != null) {
            val sel = overlays.firstOrNull { it.id == selectedOverlayId }
            if (sel != null) {
                SelectedLaneBlockControls(
                    itemId = sel.id,
                    startMs = sel.startMs,
                    endMs = sel.endMs.coerceAtLeast(sel.startMs + 200L),
                    minDurationMs = 200L,
                    maxTimelineMs = safeDurationMs,
                    playheadMs = playheadMs,
                    pxPerSec = pxPerSec,
                    viewportWidthPx = effectiveWidthPx,
                    accentColor = selectionStrokeColor,
                    snapLineColor = snapLineColor,
                    tagPrefix = "overlay",
                    clips = clips,
                    segments = segments,
                    markers = markers,
                    mainTrackMagnet = mainTrackMagnet,
                    onPreviewMove = { newStart -> onPreviewMove(sel.id, newStart) },
                    onPreviewTrim = { newStart, newEnd, _ -> onPreviewTrim(sel.id, newStart, newEnd) },
                    onCommit = onCommitEdit,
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
    isEditMode: Boolean = false,
    viewportWidthPx: Float = 0f,
    clips: List<VideoClip> = emptyList(),
    segments: List<DubSegment> = emptyList(),
    markers: List<TimelineMarker> = emptyList(),
    mainTrackMagnet: Boolean = true,
    snapLineColor: Color = Color(0xFF2DD4BF),
    onPreviewMove: (trackId: String, newStartMs: Long) -> Unit = { _, _ -> },
    onPreviewTrimStart: (trackId: String, newStartMs: Long) -> Unit = { _, _ -> },
    onPreviewTrimEnd: (trackId: String, newDurationMs: Long) -> Unit = { _, _ -> },
    onCommitEdit: () -> Unit = {},
) {
    val latestPlayheadMs by rememberUpdatedState(playheadMs)
    val latestTracks by rememberUpdatedState(musicTracks)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val effectiveWidthPx = constraints.maxWidth.toFloat().takeIf { it > 0f } ?: viewportWidthPx
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(horizontalScrubModifier)
                .pointerInput(pxPerSec, safeDurationMs) {
                    detectTapGestures { offset ->
                        val centerX = size.width * 0.5f
                        val tappedMs = (latestPlayheadMs + ((offset.x - centerX) / pxPerSec) * 1000f)
                            .toLong()
                            .coerceIn(0L, safeDurationMs)
                        val hit = latestTracks.firstOrNull { tr ->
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
                val blockAlpha = when {
                    tr.muted -> 0.25f
                    isSelected -> 0.55f
                    else -> 1f
                }
                drawRoundRect(
                    color = if (blockAlpha < 1f) blockColor.copy(alpha = blockAlpha) else blockColor,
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
                    val prefix = when {
                        tr.muted -> "🔇 "
                        tr.anchor != null -> "⚓ "
                        else -> ""
                    }
                    val label = prefix + tr.displayName.ifBlank { "♪ ${idx + 1}" }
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
                val fadeShade = selectionStrokeColor.copy(alpha = 0.28f)
                if (tr.fadeInMs > 0L) {
                    val fiW = ((tr.fadeInMs.toFloat() / 1000f) * pxPerSec).coerceAtMost(blockW * 0.45f)
                    if (fiW > 2f) {
                        val fiPath = Path().apply {
                            moveTo(x0, padPx)
                            lineTo(x0 + fiW, padPx)
                            lineTo(x0, padPx + blockH)
                            close()
                        }
                        drawPath(path = fiPath, color = fadeShade)
                    }
                }
                if (tr.fadeOutMs > 0L) {
                    val foW = ((tr.fadeOutMs.toFloat() / 1000f) * pxPerSec).coerceAtMost(blockW * 0.45f)
                    if (foW > 2f) {
                        val foPath = Path().apply {
                            moveTo(x0 + blockW - foW, padPx)
                            lineTo(x0 + blockW, padPx)
                            lineTo(x0 + blockW, padPx + blockH)
                            close()
                        }
                        drawPath(path = foPath, color = fadeShade)
                    }
                }
                val kfDiamondColor = Color(0xFFFFD54F)
                val r = 4.dp.toPx()
                val cy = padPx + blockH - r - 2f
                for (kf in tr.keyframesVolume) {
                    val kx = msToX(tr.startMs + kf.tMs)
                    if (kx in x0..x1) {
                        val diamond = Path().apply {
                            moveTo(kx, cy - r)
                            lineTo(kx + r, cy)
                            lineTo(kx, cy + r)
                            lineTo(kx - r, cy)
                            close()
                        }
                        drawPath(path = diamond, color = kfDiamondColor)
                    }
                }
            }
        }

        if (isEditMode && selectedTrackId != null) {
            val sel = musicTracks.firstOrNull { it.id == selectedTrackId }
            if (sel != null) {
                val selEndMs = if (sel.durationMs > 0L) sel.startMs + sel.durationMs else safeDurationMs
                val maxEndBySource = if (sel.sourceDurationMs > 0L) {
                    val remainingFromTrim = (sel.sourceDurationMs - sel.trimOffsetMs).coerceAtLeast(100L)
                    (sel.startMs + remainingFromTrim).coerceAtMost(safeDurationMs)
                } else {
                    safeDurationMs
                }
                SelectedLaneBlockControls(
                    itemId = sel.id,
                    startMs = sel.startMs,
                    endMs = selEndMs.coerceAtLeast(sel.startMs + 100L),
                    minDurationMs = 100L,
                    maxTimelineMs = safeDurationMs,
                    playheadMs = playheadMs,
                    pxPerSec = pxPerSec,
                    viewportWidthPx = effectiveWidthPx,
                    accentColor = selectionStrokeColor,
                    snapLineColor = snapLineColor,
                    tagPrefix = "music",
                    clips = clips,
                    segments = segments,
                    markers = markers,
                    mainTrackMagnet = mainTrackMagnet,
                    canExtendStart = sel.trimOffsetMs > 0L || sel.sourceDurationMs <= 0L,
                    maxEndMs = maxEndBySource,
                    onPreviewMove = { newStart -> onPreviewMove(sel.id, newStart) },
                    onPreviewTrim = { newStart, newEnd, isLeftEdge ->
                        if (isLeftEdge) {
                            onPreviewTrimStart(sel.id, newStart)
                        } else {
                            onPreviewTrimEnd(sel.id, (newEnd - sel.startMs).coerceAtLeast(100L))
                        }
                    },
                    onCommit = onCommitEdit,
                )
            }
        }
    }
}

@Composable
internal fun EffectsLaneCanvas(
    effects: List<EffectInstance>,
    selectedEffectId: String?,
    playheadMs: Long,
    pxPerSec: Float,
    safeDurationMs: Long,
    textMeasurer: TextMeasurer,
    blockColor: Color,
    selectionStrokeColor: Color,
    textColor: Color,
    horizontalScrubModifier: Modifier,
    onSelectEffect: (String) -> Unit,
    onScrubTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    isEditMode: Boolean = false,
    viewportWidthPx: Float = 0f,
    clips: List<VideoClip> = emptyList(),
    segments: List<DubSegment> = emptyList(),
    markers: List<TimelineMarker> = emptyList(),
    mainTrackMagnet: Boolean = true,
    snapLineColor: Color = Color(0xFF2DD4BF),
    onPreviewMove: (effectId: String, newStartMs: Long) -> Unit = { _, _ -> },
    onPreviewTrim: (effectId: String, newStartMs: Long, newEndMs: Long) -> Unit = { _, _, _ -> },
    onCommitEdit: () -> Unit = {},
) {
    val latestPlayheadMs by rememberUpdatedState(playheadMs)
    val latestEffects by rememberUpdatedState(effects)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val effectiveWidthPx = constraints.maxWidth.toFloat().takeIf { it > 0f } ?: viewportWidthPx
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(horizontalScrubModifier)
                .pointerInput(pxPerSec, safeDurationMs) {
                    detectTapGestures { offset ->
                        val centerX = size.width * 0.5f
                        val tappedMs = (latestPlayheadMs + ((offset.x - centerX) / pxPerSec) * 1000f)
                            .toLong()
                            .coerceIn(0L, safeDurationMs)
                        val hit = latestEffects.firstOrNull { tappedMs in it.startMs..it.endMs }
                        if (hit != null) {
                            onSelectEffect(hit.id)
                        } else {
                            onScrubTo(tappedMs)
                        }
                    }
                }
                .testTag("timeline_lane_effects"),
        ) {
            val centerX = size.width * 0.5f
            fun msToX(ms: Long): Float = centerX + ((ms - playheadMs).toFloat() / 1000f) * pxPerSec
            val padPx = 4.dp.toPx()
            val cornerPx = 5.dp.toPx()
            val blockH = (size.height - padPx * 2f).coerceAtLeast(14f)

            for (fx in effects) {
                val x0 = msToX(fx.startMs)
                val x1 = msToX(fx.endMs.coerceAtLeast(fx.startMs + 200L))
                if (x1 < -20f || x0 > size.width + 20f) continue
                val blockW = (x1 - x0).coerceAtLeast(8f)
                val isSelected = fx.id == selectedEffectId
                val alpha = when {
                    !fx.enabled -> 0.28f
                    isSelected -> 0.60f
                    else -> 1f
                }
                drawRoundRect(
                    color = if (alpha < 1f) blockColor.copy(alpha = alpha) else blockColor,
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
                    val label = fx.effectId.replace('_', ' ').replaceFirstChar { it.uppercase() }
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
                val diamondR = 4.dp.toPx()
                val cy = padPx + blockH - diamondR - 2f
                val diamondColor = Color(0xFFFFD54F)
                for (kf in fx.intensityKeyframes) {
                    val kx = msToX(fx.startMs + kf.tMs)
                    if (kx in x0..x1) {
                        val diamond = Path().apply {
                            moveTo(kx, cy - diamondR)
                            lineTo(kx + diamondR, cy)
                            lineTo(kx, cy + diamondR)
                            lineTo(kx - diamondR, cy)
                            close()
                        }
                        drawPath(path = diamond, color = diamondColor)
                    }
                }
            }
        }

        if (isEditMode && selectedEffectId != null) {
            val sel = effects.firstOrNull { it.id == selectedEffectId }
            if (sel != null) {
                SelectedLaneBlockControls(
                    itemId = sel.id,
                    startMs = sel.startMs,
                    endMs = sel.endMs.coerceAtLeast(sel.startMs + 200L),
                    minDurationMs = 200L,
                    maxTimelineMs = safeDurationMs,
                    playheadMs = playheadMs,
                    pxPerSec = pxPerSec,
                    viewportWidthPx = effectiveWidthPx,
                    accentColor = selectionStrokeColor,
                    snapLineColor = snapLineColor,
                    tagPrefix = "effect",
                    clips = clips,
                    segments = segments,
                    markers = markers,
                    mainTrackMagnet = mainTrackMagnet,
                    onPreviewMove = { newStart -> onPreviewMove(sel.id, newStart) },
                    onPreviewTrim = { newStart, newEnd, _ -> onPreviewTrim(sel.id, newStart, newEnd) },
                    onCommit = onCommitEdit,
                )
            }
        }
    }
}
