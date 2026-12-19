package com.nexo.transvideo.core.ui.theme

import androidx.compose.ui.graphics.Color
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DurationFitStatus
import kotlin.math.roundToInt

enum class SegmentVisualStatus {
    FITS,
    TIGHT,
    OVERFLOW,
    MUTED,
}

data class SegmentVisualStyle(
    val status: SegmentVisualStatus,
    val clipColor: Color,
    val clipTextColor: Color,
    val chipColors: ChipColors,
    val showReviewDot: Boolean,
)

fun resolveSegmentVisualStatus(segment: DubSegment): SegmentVisualStatus = when {
    segment.isMuted -> SegmentVisualStatus.MUTED
    segment.fitStatus == DurationFitStatus.FITS -> SegmentVisualStatus.FITS
    segment.fitStatus == DurationFitStatus.TIGHT -> SegmentVisualStatus.TIGHT
    else -> SegmentVisualStatus.OVERFLOW
}

fun resolveSegmentVisualStyle(
    segment: DubSegment,
    palette: NexoExtendedColors,
): SegmentVisualStyle {
    val status = resolveSegmentVisualStatus(segment)
    return when (status) {
        SegmentVisualStatus.MUTED -> SegmentVisualStyle(
            status = status,
            clipColor = palette.muted,
            clipTextColor = palette.mutedClipText,
            chipColors = palette.mutedChip,
            showReviewDot = false,
        )
        SegmentVisualStatus.FITS -> SegmentVisualStyle(
            status = status,
            clipColor = palette.fits,
            clipTextColor = palette.clipText,
            chipColors = palette.fitsChip,
            showReviewDot = segment.needsReview,
        )
        SegmentVisualStatus.TIGHT -> SegmentVisualStyle(
            status = status,
            clipColor = palette.tight,
            clipTextColor = palette.clipText,
            chipColors = palette.tightChip,
            showReviewDot = segment.needsReview,
        )
        SegmentVisualStatus.OVERFLOW -> SegmentVisualStyle(
            status = status,
            clipColor = palette.overflow,
            clipTextColor = palette.clipText,
            chipColors = palette.overflowChip,
            showReviewDot = segment.needsReview,
        )
    }
}

fun computeFitRatio(segment: DubSegment): Float {
    val slotMs = segment.durationMs.coerceAtLeast(1L)
    if (segment.estimatedTtsMs <= 0L) return 0f
    return (segment.estimatedTtsMs.toFloat() / slotMs.toFloat()).coerceAtLeast(0f)
}

fun computeFitPercent(segment: DubSegment): Int = (computeFitRatio(segment) * 100f).roundToInt()
