package com.nexo.transvideo.feature.dubbing.impl.studio

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
                        .graphicsLayer {
                            rotationZ = clipRot
                            scaleX = flipH
                            scaleY = flipV
                        },
                )
            }

            // Preview filter tint overlay (non-Surface-blocking approximation for live preview)
            val activeFilter = activeClip?.filter
            if (activeFilter != null && !activeFilter.isIdentity()) {
                val tintColor = previewFilterTintColor(activeFilter)
                if (tintColor != Color.Transparent) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(tintColor),
                    )
                }
            }

            // Text / Sticker overlays active at current playhead
            val visibleOverlays = remember(overlays, playheadMs) {
                overlays.filter { ov ->
                    ov.kind != OverlayKind.SUBTITLE &&
                        ov.text.isNotBlank() &&
                        playheadMs in ov.startMs..ov.endMs.coerceAtLeast(ov.startMs + 1L)
                }
            }
            if (visibleOverlays.isNotEmpty()) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val density = LocalDensity.current
                    val wPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                    val hPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                    visibleOverlays.forEach { ov ->
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        ((ov.x.coerceIn(0.05f, 0.95f) * wPx) - (wPx * 0.25f)).roundToInt()
                                            .coerceIn(0, (wPx * 0.5f).roundToInt()),
                                        ((ov.y.coerceIn(0.05f, 0.95f) * hPx) - 24).roundToInt()
                                            .coerceIn(0, (hPx - 32f).coerceAtLeast(0f).roundToInt()),
                                    )
                                }
                                .graphicsLayer {
                                    scaleX = ov.scale.coerceIn(0.5f, 3f)
                                    scaleY = ov.scale.coerceIn(0.5f, 3f)
                                    rotationZ = ov.rotationDegrees
                                    alpha = ov.opacity.coerceIn(0f, 1f)
                                }
                                .clip(NexoShapes.Control)
                                .background(Color(ov.bgColorArgb))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                .testTag("preview_overlay_item_${ov.id}"),
                        ) {
                            Text(
                                text = ov.text,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = ov.fontSizeSp.coerceIn(10f, 34f).sp,
                                ),
                                color = Color(ov.colorArgb),
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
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
