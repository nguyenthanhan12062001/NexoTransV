package com.nexo.transvideo.feature.dubbing.impl.studio.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.feature.dubbing.impl.R
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val KeyframeGold = Color(0xFFFFD54F)
private val KeyframeHoldCyan = Color(0xFF2DD4BF)

internal data class KeyframeMarkerSummary(
    val relMs: Long,
    val easing: EasingKind,
)

internal fun collectClipKeyframes(clip: VideoClip): List<KeyframeMarkerSummary> {
    val all = buildList {
        addAll(clip.keyframesX)
        addAll(clip.keyframesY)
        addAll(clip.keyframesScale)
        addAll(clip.keyframesRotation)
        addAll(clip.keyframesOpacity)
        addAll(clip.volumeKeyframes)
    }.sortedBy { it.tMs }
    val out = mutableListOf<KeyframeMarkerSummary>()
    for (kf in all) {
        if (out.isEmpty() || abs(kf.tMs - out.last().relMs) > 40L) {
            out += KeyframeMarkerSummary(relMs = kf.tMs, easing = kf.easing.kind)
        }
    }
    return out
}

/**
 * Interactive CapCut-style keyframe diamond bar displayed when a clip is selected on Timeline.
 * Supports:
 * - Add/remove keyframe at playhead (with selected easing, including HOLD/stepped)
 * - Tap diamond to seek to it
 * - Drag diamond horizontally to retime keyframe
 * - Switch easing mode (`LINEAR`, `EASE_IN`, `EASE_OUT`, `EASE_IN_OUT`, `HOLD`)
 */
@Composable
internal fun ClipKeyframeStrip(
    clip: VideoClip,
    clipStartTlMs: Long,
    playheadMs: Long,
    pxPerSec: Float,
    onScrubTo: (Long) -> Unit,
    onToggleKeyframeAtPlayhead: (EasingKind) -> Unit,
    onMoveKeyframe: (oldRelMs: Long, newRelMs: Long) -> Unit,
    onSetKeyframeEasing: (relMs: Long, easing: EasingKind) -> Unit,
    onDeleteKeyframe: (relMs: Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val markers = remember(clip) { collectClipKeyframes(clip) }
    val density = LocalDensity.current
    var viewportWidthPx by remember { mutableFloatStateOf(0f) }
    var selectedRelMs by remember(clip.id) { mutableStateOf<Long?>(null) }
    var defaultEasing by remember { mutableStateOf(EasingKind.EASE_IN_OUT) }

    val relPlayhead = (playheadMs - clipStartTlMs).coerceIn(0L, clip.timelineDurationMs)
    val nearestAtPlayhead = markers.firstOrNull { abs(it.relMs - relPlayhead) <= 50L }
    val activeKf = selectedRelMs?.let { sel -> markers.firstOrNull { abs(it.relMs - sel) <= 50L } } ?: nearestAtPlayhead

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF141824))
            .border(width = 1.dp, color = Color(0xFF283145))
            .testTag("clip_keyframe_strip"),
    ) {
        // Controls row: Add/Remove keyframe + Easing chips (incl. HOLD/stepped)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = { onToggleKeyframeAtPlayhead(activeKf?.easing ?: defaultEasing) },
                shape = RoundedCornerShape(8.dp),
                color = if (nearestAtPlayhead != null) Color(0xFF3E3114) else Color(0xFF1D2433),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .border(
                        width = 1.dp,
                        color = if (nearestAtPlayhead != null) KeyframeGold else Color(0xFF283145),
                        shape = RoundedCornerShape(8.dp),
                    )
                    .testTag("kf_strip_toggle_btn"),
            ) {
                Text(
                    text = if (nearestAtPlayhead != null) "◆ Xóa KF" else "◇ + KF",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                    ),
                    color = if (nearestAtPlayhead != null) KeyframeGold else Color(0xFFE2E8F0),
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }

            val currentEasing = activeKf?.easing ?: defaultEasing
            listOf(
                EasingKind.LINEAR to "Tuyến tính",
                EasingKind.EASE_IN_OUT to "Mượt",
                EasingKind.EASE_IN to "Vào chậm",
                EasingKind.EASE_OUT to "Ra chậm",
                EasingKind.HOLD to "Bậc thang",
            ).forEach { (kind, label) ->
                val isSelected = currentEasing == kind
                Surface(
                    onClick = {
                        defaultEasing = kind
                        if (activeKf != null) {
                            onSetKeyframeEasing(activeKf.relMs, kind)
                        }
                    },
                    shape = RoundedCornerShape(8.dp),
                    color = when {
                        isSelected && kind == EasingKind.HOLD -> Color(0xFF113537)
                        isSelected -> Color(0xFF2A2448)
                        else -> Color(0xFF1D2433)
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .border(
                            width = 1.dp,
                            color = when {
                                isSelected && kind == EasingKind.HOLD -> KeyframeHoldCyan
                                isSelected -> Color(0xFF7C5CFF)
                                else -> Color(0xFF283145)
                            },
                            shape = RoundedCornerShape(8.dp),
                        )
                        .testTag("kf_easing_${kind.name}"),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        ),
                        color = when {
                            isSelected && kind == EasingKind.HOLD -> KeyframeHoldCyan
                            isSelected -> Color(0xFFD9CFFF)
                            else -> Color(0xFF94A3B8)
                        },
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                    )
                }
            }

            if (activeKf != null) {
                Surface(
                    onClick = {
                        onDeleteKeyframe(activeKf.relMs)
                        selectedRelMs = null
                    },
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF331B22),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("kf_strip_delete_selected"),
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_edit_kf_delete_short),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                        color = Color(0xFFFF8A8A),
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // Draggable diamond timeline track
        if (markers.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .onSizeChanged { viewportWidthPx = it.width.toFloat() },
            ) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val centerX = size.width * 0.5f
                    val startX = centerX + ((clipStartTlMs - playheadMs).toFloat() / 1000f) * pxPerSec
                    val endX = centerX + ((clipStartTlMs + clip.timelineDurationMs - playheadMs).toFloat() / 1000f) * pxPerSec
                    drawLine(
                        color = Color(0xFF283145),
                        start = Offset(startX.coerceAtLeast(0f), size.height * 0.5f),
                        end = Offset(endX.coerceAtMost(size.width), size.height * 0.5f),
                        strokeWidth = 2f,
                    )
                }

                val centerX = viewportWidthPx * 0.5f
                val hitHalfPx = with(density) { 16.dp.toPx() }
                val latestPps by rememberUpdatedState(pxPerSec.coerceAtLeast(1f))
                val latestDur by rememberUpdatedState(clip.timelineDurationMs)
                val latestMove by rememberUpdatedState(onMoveKeyframe)

                markers.forEach { mk ->
                    val x = centerX + ((clipStartTlMs + mk.relMs - playheadMs).toFloat() / 1000f) * pxPerSec
                    if (viewportWidthPx > 0f && x in -hitHalfPx..(viewportWidthPx + hitHalfPx)) {
                        var dragDeltaMs by remember(mk.relMs) { mutableFloatStateOf(0f) }
                        val isSelected = activeKf?.relMs == mk.relMs
                        val diamondColor = if (mk.easing == EasingKind.HOLD) KeyframeHoldCyan else KeyframeGold
                        Box(
                            modifier = Modifier
                                .offset { IntOffset((x - hitHalfPx).roundToInt(), 0) }
                                .width(32.dp)
                                .height(26.dp)
                                .clickable {
                                    selectedRelMs = mk.relMs
                                    onScrubTo(clipStartTlMs + mk.relMs)
                                }
                                .pointerInput(mk.relMs, clip.id) {
                                    detectHorizontalDragGestures(
                                        onDragStart = {
                                            selectedRelMs = mk.relMs
                                            dragDeltaMs = 0f
                                        },
                                        onDragEnd = {
                                            val newMs = (mk.relMs + dragDeltaMs.roundToLong()).coerceIn(0L, latestDur)
                                            if (abs(newMs - mk.relMs) >= 15L) {
                                                selectedRelMs = newMs
                                                latestMove(mk.relMs, newMs)
                                            }
                                            dragDeltaMs = 0f
                                        },
                                        onHorizontalDrag = { change, amount ->
                                            change.consume()
                                            dragDeltaMs += (amount / latestPps) * 1000f
                                        },
                                    )
                                }
                                .testTag("kf_diamond_${mk.relMs}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Canvas(modifier = Modifier.size(14.dp)) {
                                val r = size.minDimension * 0.45f
                                val cx = size.width * 0.5f
                                val cy = size.height * 0.5f
                                val path = Path().apply {
                                    moveTo(cx, cy - r)
                                    lineTo(cx + r, cy)
                                    lineTo(cx, cy + r)
                                    lineTo(cx - r, cy)
                                    close()
                                }
                                drawPath(path, color = diamondColor)
                                if (isSelected) {
                                    drawPath(path, color = Color.White, style = Stroke(width = 2.5f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
