package com.nexo.transvideo.feature.dubbing.impl.studio

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.nexo.transvideo.core.model.CanvasAspect
import com.nexo.transvideo.core.model.CanvasFit
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.FilterPreset
import com.nexo.transvideo.core.model.NormalizedRect
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.PreviewAudioMode
import com.nexo.transvideo.feature.dubbing.impl.R
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
@Composable
internal fun VideoPreviewPane(
    project: DubbingProject,
    exoPlayer: ExoPlayer?,
    previewMode: PreviewAudioMode,
    hasSynthesizedClips: Boolean,
    liveDubOverlayEnabled: Boolean,
    subtitleText: String?,
    onToggleAudioMode: () -> Unit,
    onToggleLiveOverlay: () -> Unit,
    modifier: Modifier = Modifier,
    canvas: CanvasSpec = project.canvas,
    activeClip: VideoClip? = null,
    isCropActive: Boolean = false,
    onPreviewCrop: (NormalizedRect) -> Unit = {},
    onCommitCrop: () -> Unit = {},
    playheadMs: Long = 0L,
    overlays: List<OverlayItem> = emptyList(),
    selectedOverlayId: String? = null,
    onSelectOverlay: (String?) -> Unit = {},
    onUpdateOverlay: (OverlayItem) -> Unit = {},
    onDeleteOverlay: (String) -> Unit = {},
    useGlPreviewEffects: Boolean = false,
    onPreviewClipTransform: ((clipId: String, posX: Float, posY: Float, scale: Float, rotationDeg: Float) -> Unit)? = null,
    onCommitClipTransform: ((clipId: String, posX: Float, posY: Float, scale: Float, rotationDeg: Float) -> Unit)? = null,
    onToggleClipTransformKeyframe: ((clipId: String) -> Unit)? = null,
    isPlaying: Boolean = false,
) {
    val palette = NexoTheme.colors
    val sourceAspect = remember(project.width, project.height) {
        if (project.width > 0 && project.height > 0) {
            (project.width.toFloat() / project.height.toFloat()).coerceIn(0.45f, 2.4f)
        } else {
            16f / 9f
        }
    }
    val canvasAspect = remember(canvas.aspect, sourceAspect) {
        when (canvas.aspect) {
            CanvasAspect.ORIGINAL -> sourceAspect
            CanvasAspect.RATIO_9_16 -> 9f / 16f
            CanvasAspect.RATIO_16_9 -> 16f / 9f
            CanvasAspect.RATIO_1_1 -> 1f
            CanvasAspect.RATIO_4_5 -> 4f / 5f
        }
    }
    val canvasBgColor = remember(canvas.backgroundArgb, palette.previewBackground) {
        if (canvas.aspect == CanvasAspect.ORIGINAL && canvas.backgroundArgb == 0xFF000000.toInt()) {
            palette.previewBackground
        } else {
            Color(canvas.backgroundArgb)
        }
    }
    val resizeMode = if (canvas.fit == CanvasFit.COVER) {
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    } else {
        AspectRatioFrameLayout.RESIZE_MODE_FIT
    }
    val hasFinalOutput = !project.outputVideoPath.isNullOrBlank()
    val dubbedSelected = previewMode == PreviewAudioMode.DUBBED_IF_AVAILABLE && (hasFinalOutput || hasSynthesizedClips)

    Box(
        modifier = modifier
            .clip(NexoShapes.Preview)
            .background(palette.previewBackground),
    ) {
        // Canvas container reflecting aspect ratio and background color
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxHeight()
                .aspectRatio(canvasAspect, matchHeightConstraintsFirst = true)
                .clip(NexoShapes.Preview)
                .background(canvasBgColor)
                .pointerInput(selectedOverlayId) {
                    detectTapGestures(onTap = { onSelectOverlay(null) })
                }
                .testTag("preview_canvas_frame"),
            contentAlignment = Alignment.Center,
        ) {
            if (exoPlayer != null) {
                val clipRot = (activeClip?.rotationDegrees ?: 0).toFloat()
                val flipH = if (activeClip?.flipH == true) -1f else 1f
                val flipV = if (activeClip?.flipV == true) -1f else 1f
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            setKeepContentOnPlayerReset(true)
                            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                            player = exoPlayer
                            this.resizeMode = resizeMode
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                        }
                    },
                    update = { view ->
                        if (view.player !== exoPlayer) {
                            view.player = exoPlayer
                        }
                        if (view.resizeMode != resizeMode) {
                            view.resizeMode = resizeMode
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (!useGlPreviewEffects && activeClip != null) {
                                Modifier.graphicsLayer {
                                    rotationZ = clipRot + activeClip.transformRotationDeg
                                    scaleX = flipH * activeClip.scale
                                    scaleY = flipV * activeClip.scale
                                    translationX = (activeClip.posX - 0.5f) * size.width
                                    translationY = (activeClip.posY - 0.5f) * size.height
                                }
                            } else {
                                Modifier
                            }
                        ),
                )
            }

            // Direct 2-finger pinch/rotate + 1-finger drag transform gesture layer for the active video clip
            val allowDirectTransform = activeClip != null &&
                !isCropActive &&
                selectedOverlayId == null &&
                onPreviewClipTransform != null
            if (allowDirectTransform && activeClip != null) {
                val curClip by rememberUpdatedState(activeClip)
                val curPreviewCb by rememberUpdatedState(onPreviewClipTransform)
                val curCommitCb by rememberUpdatedState(onCommitClipTransform)
                var isTransforming by remember { mutableStateOf(false) }
                var snapX by remember { mutableStateOf(false) }
                var snapY by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(activeClip.id) {
                            detectTapGestures(
                                onTap = { onSelectOverlay(null) },
                                onDoubleTap = {
                                    val c = curClip
                                    curCommitCb?.invoke(c.id, 0.5f, 0.5f, 1f, 0f)
                                },
                            )
                        }
                        .pointerInput(activeClip.id) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var localX = curClip.posX
                                var localY = curClip.posY
                                var localScale = curClip.scale
                                var localRot = curClip.transformRotationDeg
                                var moved = false
                                do {
                                    val event = awaitPointerEvent()
                                    val pan = event.calculatePan()
                                    val zoom = event.calculateZoom()
                                    val rot = event.calculateRotation()
                                    val hasDelta = pan != Offset.Zero || abs(zoom - 1f) > 0.001f || abs(rot) > 0.05f
                                    if (hasDelta) {
                                        val w = size.width.toFloat().coerceAtLeast(1f)
                                        val h = size.height.toFloat().coerceAtLeast(1f)
                                        localX = (localX + pan.x / w).coerceIn(-0.5f, 1.5f)
                                        localY = (localY + pan.y / h).coerceIn(-0.5f, 1.5f)
                                        localScale = (localScale * zoom).coerceIn(0.25f, 5f)
                                        localRot = ((localRot + rot) % 360f + 360f) % 360f
                                        val sx = abs(localX - 0.5f) < 0.025f
                                        val sy = abs(localY - 0.5f) < 0.025f
                                        snapX = sx
                                        snapY = sy
                                        val sendX = if (sx) 0.5f else localX
                                        val sendY = if (sy) 0.5f else localY
                                        moved = true
                                        isTransforming = true
                                        curPreviewCb?.invoke(curClip.id, sendX, sendY, localScale, localRot)
                                        event.changes.forEach { it.consume() }
                                    }
                                } while (event.changes.any { it.pressed })
                                if (moved) {
                                    val finalX = if (snapX) 0.5f else localX
                                    val finalY = if (snapY) 0.5f else localY
                                    isTransforming = false
                                    snapX = false
                                    snapY = false
                                    curCommitCb?.invoke(curClip.id, finalX, finalY, localScale, localRot)
                                }
                            }
                        }
                        .testTag("preview_video_transform_surface"),
                ) {
                    if (isTransforming && snapX) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .fillMaxHeight()
                                .width(1.dp)
                                .background(Color(0xFF2DD4BF)),
                        )
                    }
                    if (isTransforming && snapY) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(Color(0xFF2DD4BF)),
                        )
                    }
                    val hasCustomTransform = abs(activeClip.posX - 0.5f) > 0.01f ||
                        abs(activeClip.posY - 0.5f) > 0.01f ||
                        abs(activeClip.scale - 1f) > 0.02f ||
                        abs(activeClip.transformRotationDeg) > 0.5f
                    if (hasCustomTransform || isTransforming) {
                        Surface(
                            shape = NexoShapes.Pill,
                            color = Color(0xCC0D1017),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 10.dp)
                                .testTag("preview_transform_hud"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "${String.format(java.util.Locale.US, "%.2fx", activeClip.scale)} • ${activeClip.transformRotationDeg.roundToInt()}°",
                                    color = Color(0xFF2DD4BF),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (onToggleClipTransformKeyframe != null) {
                                    Text(
                                        text = "◇ KF",
                                        color = Color(0xFFFFD54F),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .clickable {
                                                curCommitCb?.invoke(activeClip.id, activeClip.posX, activeClip.posY, activeClip.scale, activeClip.transformRotationDeg)
                                                onToggleClipTransformKeyframe(activeClip.id)
                                            }
                                            .testTag("preview_transform_kf_btn"),
                                    )
                                }
                                Text(
                                    text = "Đặt lại",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clickable {
                                            isTransforming = false
                                            snapX = false
                                            snapY = false
                                            curCommitCb?.invoke(activeClip.id, 0.5f, 0.5f, 1f, 0f)
                                        }
                                        .testTag("preview_transform_reset_btn"),
                                )
                            }
                        }
                    }
                }
            }

            // Fallback filter tint overlay when Media3 GL effects are unavailable (e.g., Robolectric/legacy)
            val activeFilter = activeClip?.filter
            if (!useGlPreviewEffects && activeFilter != null && !activeFilter.isIdentity()) {
                val tintColor = previewFilterTintColor(activeFilter)
                if (tintColor != Color.Transparent) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(tintColor),
                    )
                }
            }

            // Interactive overlays active at current playhead (sorted bottom-to-top by zIndex)
            val visibleOverlays = remember(overlays, playheadMs) {
                overlays.filter { ov ->
                    ov.kind != OverlayKind.SUBTITLE &&
                        playheadMs in ov.startMs..ov.endMs.coerceAtLeast(ov.startMs + 1L) &&
                        when (ov.kind) {
                            OverlayKind.BITMAP -> !ov.imagePath.isNullOrBlank()
                            OverlayKind.PIP_VIDEO -> !ov.sourceId.isNullOrBlank()
                            OverlayKind.ADJUSTMENT -> true
                            else -> ov.text.isNotBlank()
                        }
                }.sortedBy { it.zIndex }
            }
            if (visibleOverlays.isNotEmpty()) {
                InteractivePreviewOverlayLayer(
                    visibleOverlays = visibleOverlays,
                    playheadMs = playheadMs,
                    selectedOverlayId = selectedOverlayId,
                    onSelectOverlay = onSelectOverlay,
                    onUpdateOverlay = onUpdateOverlay,
                    onDeleteOverlay = onDeleteOverlay,
                    project = project,
                    isPlaying = isPlaying,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Interactive crop overlay drawn directly over the preview when Crop tool is open
            if (isCropActive && activeClip != null) {
                CropFrameOverlay(
                    crop = activeClip.crop ?: NormalizedRect(),
                    onPreviewCrop = onPreviewCrop,
                    onCommitCrop = onCommitCrop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // Top-left active filter indicator pill
        val badgeFilter = activeClip?.filter
        if (badgeFilter != null && !badgeFilter.isIdentity()) {
            Surface(
                shape = NexoShapes.Pill,
                color = Color(0xCC121318),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .testTag("preview_filter_indicator"),
            ) {
                Text(
                    text = "${stringResource(R.string.dubbing_edit_filter)}: ${badgeFilter.preset.name}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        // Top-right 2-segment audio switch (Dubbed | Original)
        Surface(
            shape = NexoShapes.Pill,
            color = Color(0xCC121318),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .testTag("preview_audio_mode_toggle"),
        ) {
            Row(
                modifier = Modifier.padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val canSwitchToDub = hasFinalOutput || hasSynthesizedClips
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(NexoShapes.Pill)
                        .background(if (dubbedSelected) palette.primaryFill else Color.Transparent)
                        .alpha(if (canSwitchToDub) 1f else 0.45f)
                        .clickable(enabled = canSwitchToDub && !dubbedSelected) { onToggleAudioMode() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_preview_seg_dubbed),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = if (dubbedSelected) palette.onPrimaryFill else Color(0xFFC9CEDA),
                        maxLines = 1,
                    )
                }
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(NexoShapes.Pill)
                        .background(if (!dubbedSelected) palette.primaryFill else Color.Transparent)
                        .clickable(enabled = dubbedSelected) { onToggleAudioMode() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_preview_seg_original),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = if (!dubbedSelected) palette.onPrimaryFill else Color(0xFFC9CEDA),
                        maxLines = 1,
                    )
                }
            }
        }

        // Bottom-left Live Dub Overlay chip (only before final mix exists)
        if (!hasFinalOutput && hasSynthesizedClips) {
            Surface(
                onClick = onToggleLiveOverlay,
                shape = NexoShapes.Pill,
                color = if (liveDubOverlayEnabled) palette.primaryFill else Color(0xCC1C1E26),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("preview_live_overlay_toggle"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Headphones,
                        contentDescription = stringResource(R.string.dubbing_preview_live_overlay),
                        tint = if (liveDubOverlayEnabled) palette.onPrimaryFill else Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.dubbing_preview_live_overlay),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = if (liveDubOverlayEnabled) palette.onPrimaryFill else Color.White,
                        maxLines = 1,
                    )
                }
            }
        }

        // Bottom-center subtitle overlay
        if (!subtitleText.isNullOrBlank()) {
            Surface(
                shape = NexoShapes.Control,
                color = palette.subtitleOverlayBg,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = palette.subtitleOverlayFg,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@Composable
private fun CropFrameOverlay(
    crop: NormalizedRect,
    onPreviewCrop: (NormalizedRect) -> Unit,
    onCommitCrop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = MaterialTheme.colorScheme.onSurface
    val scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f)
    val latestCrop by rememberUpdatedState(crop)
    val latestOnPreview by rememberUpdatedState(onPreviewCrop)
    val latestOnCommit by rememberUpdatedState(onCommitCrop)
    val minSpan = 0.15f

    BoxWithConstraints(modifier = modifier.testTag("preview_crop_overlay")) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val hPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val handleTouchPx = with(density) { 48.dp.toPx() }
        val halfHandle = (handleTouchPx * 0.5f).roundToInt()

        Canvas(modifier = Modifier.fillMaxSize()) {
            val l = latestCrop.left * size.width
            val t = latestCrop.top * size.height
            val r = latestCrop.right * size.width
            val b = latestCrop.bottom * size.height
            // Dim outside crop region
            if (t > 0f) drawRect(scrimColor, Offset.Zero, Size(size.width, t))
            if (b < size.height) drawRect(scrimColor, Offset(0f, b), Size(size.width, size.height - b))
            if (l > 0f) drawRect(scrimColor, Offset(0f, t), Size(l, b - t))
            if (r < size.width) drawRect(scrimColor, Offset(r, t), Size(size.width - r, b - t))
            // Thin crop border
            drawRect(
                color = borderColor,
                topLeft = Offset(l, t),
                size = Size((r - l).coerceAtLeast(1f), (b - t).coerceAtLeast(1f)),
                style = Stroke(width = 1.5.dp.toPx()),
            )
            // Corner L-markers
            val arm = 12.dp.toPx()
            val sw = 3.dp.toPx()
            drawLine(borderColor, Offset(l, t), Offset(l + arm, t), sw)
            drawLine(borderColor, Offset(l, t), Offset(l, t + arm), sw)
            drawLine(borderColor, Offset(r, t), Offset(r - arm, t), sw)
            drawLine(borderColor, Offset(r, t), Offset(r, t + arm), sw)
            drawLine(borderColor, Offset(l, b), Offset(l + arm, b), sw)
            drawLine(borderColor, Offset(l, b), Offset(l, b - arm), sw)
            drawLine(borderColor, Offset(r, b), Offset(r - arm, b), sw)
            drawLine(borderColor, Offset(r, b), Offset(r, b - arm), sw)
        }

        @Composable
        fun CornerHandle(
            xFrac: Float,
            yFrac: Float,
            tag: String,
            onDelta: (Float, Float) -> Unit,
        ) {
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (xFrac * wPx).roundToInt() - halfHandle,
                            (yFrac * hPx).roundToInt() - halfHandle,
                        )
                    }
                    .size(48.dp)
                    .pointerInput(tag) {
                        detectDragGestures(
                            onDragEnd = { latestOnCommit() },
                            onDragCancel = { latestOnCommit() },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                onDelta(dragAmount.x / wPx, dragAmount.y / hPx)
                            },
                        )
                    }
                    .testTag(tag),
            )
        }

        CornerHandle(crop.left, crop.top, "crop_handle_tl") { dx, dy ->
            val c = latestCrop
            latestOnPreview(
                c.copy(
                    left = (c.left + dx).coerceIn(0f, c.right - minSpan),
                    top = (c.top + dy).coerceIn(0f, c.bottom - minSpan),
                )
            )
        }
        CornerHandle(crop.right, crop.top, "crop_handle_tr") { dx, dy ->
            val c = latestCrop
            latestOnPreview(
                c.copy(
                    right = (c.right + dx).coerceIn(c.left + minSpan, 1f),
                    top = (c.top + dy).coerceIn(0f, c.bottom - minSpan),
                )
            )
        }
        CornerHandle(crop.left, crop.bottom, "crop_handle_bl") { dx, dy ->
            val c = latestCrop
            latestOnPreview(
                c.copy(
                    left = (c.left + dx).coerceIn(0f, c.right - minSpan),
                    bottom = (c.bottom + dy).coerceIn(c.top + minSpan, 1f),
                )
            )
        }
        CornerHandle(crop.right, crop.bottom, "crop_handle_br") { dx, dy ->
            val c = latestCrop
            latestOnPreview(
                c.copy(
                    right = (c.right + dx).coerceIn(c.left + minSpan, 1f),
                    bottom = (c.bottom + dy).coerceIn(c.top + minSpan, 1f),
                )
            )
        }
    }
}

private fun previewFilterTintColor(filter: ClipFilter): Color {
    val base = when (filter.preset) {
        FilterPreset.WARM -> Color(0x28FF9E44)
        FilterPreset.COOL -> Color(0x284DA6FF)
        FilterPreset.BW -> Color(0x38808080)
        FilterPreset.VIVID -> Color(0x1CFF4081)
        FilterPreset.CINEMA -> Color(0x281B4D5C)
        FilterPreset.VINTAGE -> Color(0x30A67B5B)
        FilterPreset.TEAL_ORANGE -> Color(0x2800897B)
        FilterPreset.FILM_FADE -> Color(0x26D7CCC8)
        FilterPreset.NOIR -> Color(0x40212121)
        FilterPreset.PASTEL -> Color(0x22F8BBD0)
        FilterPreset.GOLDEN_HOUR -> Color(0x2EFFB74D)
        FilterPreset.CYBERPUNK -> Color(0x28D500F9)
        FilterPreset.FOREST -> Color(0x282E7D32)
        FilterPreset.SUNSET -> Color(0x2EFF7043)
        FilterPreset.MONO_SOFT -> Color(0x2C9E9E9E)
        FilterPreset.CRISP_HD -> Color(0x12FFFFFF)
        FilterPreset.NONE -> return when {
            filter.brightness > 0.04f -> Color.White.copy(alpha = (filter.brightness * 0.35f).coerceIn(0f, 0.25f))
            filter.brightness < -0.04f -> Color.Black.copy(alpha = (-filter.brightness * 0.4f).coerceIn(0f, 0.3f))
            else -> Color(0x14000000)
        }
    }
    return base.copy(alpha = (base.alpha * filter.intensity.coerceIn(0f, 1f)))
}
