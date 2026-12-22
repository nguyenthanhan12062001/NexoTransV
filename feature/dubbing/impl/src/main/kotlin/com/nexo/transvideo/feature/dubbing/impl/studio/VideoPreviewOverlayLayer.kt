package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.common.AnimationEval
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val CENTER_SNAP_THRESHOLD = 0.025f

/**
 * Interactive WYSIWYG overlay canvas layer inside [VideoPreviewPane]:
 * - Evaluates live [AnimationEval] presets (`animIn`, `animOut`, `animLoop`, `TYPEWRITER`)
 *   and property keyframes (`keyframesX/Y/Scale/Rotation/Opacity`).
 * - Supports tap-to-select, 1-finger drag, 2-finger pinch-scale & twist-rotate directly on canvas.
 * - Shows dashed selection frame, `48.dp` delete badge, and cyan center-snap guidelines + haptics.
 */
@Composable
internal fun InteractivePreviewOverlayLayer(
    visibleOverlays: List<OverlayItem>,
    playheadMs: Long,
    selectedOverlayId: String?,
    onSelectOverlay: (String?) -> Unit,
    onUpdateOverlay: (OverlayItem) -> Unit,
    onDeleteOverlay: (String) -> Unit,
    modifier: Modifier = Modifier,
    project: DubbingProject? = null,
    isPlaying: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val latestOnSelect by rememberUpdatedState(onSelectOverlay)
    val latestOnUpdate by rememberUpdatedState(onUpdateOverlay)

    var snapGuideX by remember { mutableStateOf(false) }
    var snapGuideY by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val containerMaxWidth = maxWidth
        val containerMaxHeight = maxHeight
        val wPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val hPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val deleteBtnPx = with(density) { 48.dp.toPx() }
        val snapStrokePx = with(density) { 1.25.dp.toPx() }
        val selectionColor = Color(0xFF00E5FF)

        val activePipIds = remember(visibleOverlays) {
            visibleOverlays.filter { it.kind == OverlayKind.PIP_VIDEO }.take(2).map { it.id }.toSet()
        }

        visibleOverlays.forEach { ov ->
            if (ov.kind == OverlayKind.ADJUSTMENT && ov.id != selectedOverlayId) {
                return@forEach
            }
            val localMs = (playheadMs - ov.startMs).coerceAtLeast(0L)
            val durationMs = (ov.endMs - ov.startMs).coerceAtLeast(1L)
            val anim = AnimationEval.evalPresetAnimation(
                localMs = localMs,
                durationMs = durationMs,
                animIn = ov.animIn,
                animOut = ov.animOut,
                animLoop = ov.animLoop,
            )
            val kfX = AnimationEval.evalFloat(ov.x, ov.keyframesX, localMs)
            val kfY = AnimationEval.evalFloat(ov.y, ov.keyframesY, localMs)
            val kfScale = AnimationEval.evalFloat(ov.scale, ov.keyframesScale, localMs)
            val kfRot = AnimationEval.evalFloat(ov.rotationDegrees, ov.keyframesRotation, localMs)
            val kfOpacity = AnimationEval.evalFloat(ov.opacity, ov.keyframesOpacity, localMs)

            var liveDraft by remember(ov.id, ov.x, ov.y, ov.scale, ov.rotationDegrees) {
                mutableStateOf<OverlayItem?>(null)
            }
            val currentOv by rememberUpdatedState(ov)
            var boxSize by remember(ov.id) { mutableStateOf(IntSize.Zero) }

            val effX = ((liveDraft?.x ?: kfX) + anim.offsetX).coerceIn(0.02f, 0.98f)
            val effY = ((liveDraft?.y ?: kfY) + anim.offsetY).coerceIn(0.02f, 0.98f)
            val effScale = ((liveDraft?.scale ?: kfScale) * anim.scale).coerceIn(0.2f, 4f)
            val effRot = (liveDraft?.rotationDegrees ?: kfRot) + anim.rotationDeg
            val effOpacity = (kfOpacity * anim.opacity).coerceIn(0f, 1f)
            val isSelected = ov.id == selectedOverlayId

            val displayText = remember(ov.text, anim.visibleCharsFraction) {
                if (anim.visibleCharsFraction < 0.999f && ov.text.isNotEmpty()) {
                    val count = (ov.text.length * anim.visibleCharsFraction.coerceIn(0f, 1f))
                        .toInt()
                        .coerceIn(1, ov.text.length)
                    ov.text.substring(0, count)
                } else {
                    ov.text
                }
            }

            val centerPxX = effX * wPx
            val centerPxY = effY * hPx
            val offsetX = (centerPxX - boxSize.width * 0.5f)
                .roundToInt()
                .coerceIn((-boxSize.width * 0.5f).roundToInt(), (wPx - boxSize.width * 0.5f).roundToInt())
            val offsetY = (centerPxY - boxSize.height * 0.5f)
                .roundToInt()
                .coerceIn((-boxSize.height * 0.5f).roundToInt(), (hPx - boxSize.height * 0.5f).roundToInt())

            Box(
                modifier = Modifier
                    .offset { IntOffset(offsetX, offsetY) }
                    .onSizeChanged { boxSize = it }
                    .graphicsLayer {
                        scaleX = effScale
                        scaleY = effScale
                        rotationZ = effRot
                        alpha = effOpacity
                    }
                    .pointerInput(ov.id, wPx, hPx) {
                        val slop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var curX = liveDraft?.x ?: currentOv.x
                            var curY = liveDraft?.y ?: currentOv.y
                            var curScale = liveDraft?.scale ?: currentOv.scale
                            var curRot = liveDraft?.rotationDegrees ?: currentOv.rotationDegrees
                            var moved = false
                            var totalPanPx = 0f
                            var prevSnapX = false
                            var prevSnapY = false

                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.count { it.pressed }
                                if (pressed == 0) break

                                val pan = event.calculatePan()
                                val zoom = event.calculateZoom()
                                val rot = event.calculateRotation()
                                totalPanPx += hypot(pan.x, pan.y)

                                if (pressed >= 2 || totalPanPx > slop || abs(zoom - 1f) > 0.01f || abs(rot) > 0.5f) {
                                    moved = true
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }

                                    var nextX = (curX + pan.x / wPx).coerceIn(0.02f, 0.98f)
                                    var nextY = (curY + pan.y / hPx).coerceIn(0.02f, 0.98f)
                                    val snappedX = abs(nextX - 0.5f) < CENTER_SNAP_THRESHOLD
                                    val snappedY = abs(nextY - 0.5f) < CENTER_SNAP_THRESHOLD
                                    if (snappedX) nextX = 0.5f
                                    if (snappedY) nextY = 0.5f

                                    if ((snappedX && !prevSnapX) || (snappedY && !prevSnapY)) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    prevSnapX = snappedX
                                    prevSnapY = snappedY
                                    snapGuideX = snappedX
                                    snapGuideY = snappedY

                                    curX = nextX
                                    curY = nextY
                                    curScale = (curScale * zoom).coerceIn(0.2f, 4f)
                                    curRot = (((curRot + rot + 180f) % 360f) + 360f) % 360f - 180f

                                    liveDraft = currentOv.copy(
                                        x = curX,
                                        y = curY,
                                        scale = curScale,
                                        rotationDegrees = curRot,
                                    )
                                }
                            }

                            snapGuideX = false
                            snapGuideY = false
                            if (moved) {
                                val committed = currentOv.copy(
                                    x = curX,
                                    y = curY,
                                    scale = curScale,
                                    rotationDegrees = curRot,
                                )
                                liveDraft = null
                                latestOnSelect(currentOv.id)
                                latestOnUpdate(committed)
                            } else {
                                latestOnSelect(currentOv.id)
                            }
                        }
                    }
                    .then(
                        if (isSelected) {
                            Modifier.drawBehind {
                                drawRoundRect(
                                    color = selectionColor,
                                    cornerRadius = CornerRadius(10.dp.toPx()),
                                    style = Stroke(
                                        width = 2.dp.toPx(),
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f),
                                    ),
                                )
                            }
                        } else {
                            Modifier
                        }
                    )
                    .clip(NexoShapes.Control)
                    .background(
                        when (ov.kind) {
                            OverlayKind.BITMAP, OverlayKind.PIP_VIDEO, OverlayKind.ADJUSTMENT -> Color.Transparent
                            else -> Color(ov.bgColorArgb)
                        }
                    )
                    .then(
                        when (ov.kind) {
                            OverlayKind.BITMAP, OverlayKind.PIP_VIDEO, OverlayKind.ADJUSTMENT -> Modifier
                            else -> Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        }
                    )
                    .testTag("preview_overlay_item_${ov.id}"),
            ) {
                when (ov.kind) {
                    OverlayKind.BITMAP -> {
                        BitmapOverlayPreviewContent(
                            imagePath = ov.imagePath,
                            contentDescription = ov.text.ifBlank { stringResource(R.string.overlay_kind_image) },
                            maxWidthDp = (containerMaxWidth * 0.65f).coerceAtLeast(64.dp),
                            maxHeightDp = (containerMaxHeight * 0.65f).coerceAtLeast(64.dp),
                        )
                    }
                    OverlayKind.PIP_VIDEO -> {
                        val srcUri = if (ov.id in activePipIds) {
                            ov.sourceId?.let { project?.resolveSourceUri(it) }
                        } else {
                            null
                        }
                        PipVideoOverlayPreviewContent(
                            overlay = ov,
                            sourceUriString = srcUri,
                            playheadMs = playheadMs,
                            isPlaying = isPlaying,
                            boxWidthDp = containerMaxWidth.coerceAtLeast(96.dp),
                            boxHeightDp = containerMaxHeight.coerceAtLeast(72.dp),
                        )
                    }
                    OverlayKind.ADJUSTMENT -> {
                        AdjustmentOverlaySelectedBadge(opacity = effOpacity)
                    }
                    else -> {
                        Text(
                            text = displayText,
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

            if (isSelected && boxSize.width > 0) {
                val badgeX = (centerPxX + (boxSize.width * effScale) * 0.5f - deleteBtnPx * 0.45f)
                    .roundToInt()
                    .coerceIn(0, (wPx - deleteBtnPx).coerceAtLeast(0f).roundToInt())
                val badgeY = (centerPxY - (boxSize.height * effScale) * 0.5f - deleteBtnPx * 0.55f)
                    .roundToInt()
                    .coerceIn(0, (hPx - deleteBtnPx).coerceAtLeast(0f).roundToInt())

                IconButton(
                    onClick = { onDeleteOverlay(ov.id) },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = Color(0xE6D32F2F),
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .offset { IntOffset(badgeX, badgeY) }
                        .testTag("preview_overlay_delete_button"),
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.dubbing_preview_overlay_delete),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        if (snapGuideX || snapGuideY) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                if (snapGuideX) {
                    drawLine(
                        color = selectionColor.copy(alpha = 0.85f),
                        start = Offset(size.width * 0.5f, 0f),
                        end = Offset(size.width * 0.5f, size.height),
                        strokeWidth = snapStrokePx,
                        pathEffect = dash,
                    )
                }
                if (snapGuideY) {
                    drawLine(
                        color = selectionColor.copy(alpha = 0.85f),
                        start = Offset(0f, size.height * 0.5f),
                        end = Offset(size.width, size.height * 0.5f),
                        strokeWidth = snapStrokePx,
                        pathEffect = dash,
                    )
                }
            }
        }
    }
}
