package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DurationFitStatus
import kotlin.math.roundToLong

data class SegmentFitEvaluation(
    val availableSlotMs: Long,
    val estimatedTtsMs: Long,
    val recommendedSpeed: Float,
    val fitStatus: DurationFitStatus,
)

data class AlignedAudioPlacement(
    val anchorStartMs: Long,
    val availableSlotMs: Long,
    val timeStretchSpeed: Float,
    val maxOutputDurationMs: Long,
)

object AnchorTimeAligner {

    private const val DEFAULT_TAIL_BREATH_MS = 400L
    private const val INTER_SEGMENT_GAP_MS = 40L
    private const val MS_PER_SYLLABLE_NORMAL = 225.0
    private const val PUNCTUATION_PAUSE_MS = 160L

    fun estimateVietnameseTtsDurationMs(text: String): Long {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0L
        val words = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val pauseCount = trimmed.count { it == ',' || it == '.' || it == '!' || it == '?' || it == ';' }
        val speechMs = (words.size * MS_PER_SYLLABLE_NORMAL).roundToLong()
        val pausesMs = pauseCount * PUNCTUATION_PAUSE_MS
        return (speechMs + pausesMs + 120L).coerceAtLeast(350L)
    }

    fun computeAvailableSlotMs(
        segmentStartMs: Long,
        segmentEndMs: Long,
        nextActiveSegmentStartMs: Long?,
        totalVideoDurationMs: Long? = null,
    ): Long {
        val baseDuration = (segmentEndMs - segmentStartMs).coerceAtLeast(250L)
        val rawSlot = if (nextActiveSegmentStartMs != null && nextActiveSegmentStartMs > segmentStartMs) {
            (nextActiveSegmentStartMs - segmentStartMs - INTER_SEGMENT_GAP_MS).coerceAtLeast(baseDuration)
        } else {
            val tail = baseDuration + DEFAULT_TAIL_BREATH_MS
            if (totalVideoDurationMs != null && totalVideoDurationMs > segmentStartMs) {
                minOf(tail, totalVideoDurationMs - segmentStartMs).coerceAtLeast(baseDuration)
            } else {
                tail
            }
        }
        return rawSlot.coerceAtLeast(250L)
    }

    fun evaluateSegment(
        segment: DubSegment,
        nextActiveSegmentStartMs: Long?,
        maxSpeedCap: Float,
        totalVideoDurationMs: Long? = null,
    ): SegmentFitEvaluation {
        val slotMs = computeAvailableSlotMs(
            segmentStartMs = segment.startMs,
            segmentEndMs = segment.endMs,
            nextActiveSegmentStartMs = nextActiveSegmentStartMs,
            totalVideoDurationMs = totalVideoDurationMs,
        )
        val estMs = estimateVietnameseTtsDurationMs(segment.translatedText)
        if (estMs <= 0L) {
            return SegmentFitEvaluation(slotMs, 0L, 1.0f, DurationFitStatus.FITS)
        }

        val cappedMax = maxSpeedCap.coerceIn(1.0f, 1.6f)
        val neededSpeed = (estMs.toFloat() / slotMs.toFloat()).coerceAtLeast(1.0f)
        val recommendedSpeed = (segment.speedOverride ?: neededSpeed).coerceIn(1.0f, cappedMax)

        val status = when {
            estMs <= slotMs -> DurationFitStatus.FITS
            neededSpeed <= cappedMax -> DurationFitStatus.TIGHT
            else -> DurationFitStatus.OVERFLOW
        }
        return SegmentFitEvaluation(
            availableSlotMs = slotMs,
            estimatedTtsMs = estMs,
            recommendedSpeed = recommendedSpeed,
            fitStatus = status,
        )
    }

    fun evaluateAll(
        segments: List<DubSegment>,
        maxSpeedCap: Float,
        totalVideoDurationMs: Long? = null,
    ): List<DubSegment> {
        val activeStarts = segments.filterNot { it.isMuted }.map { it.startMs }
        return segments.map { seg ->
            val nextStart = activeStarts.firstOrNull { it > seg.startMs }
            val eval = evaluateSegment(seg, nextStart, maxSpeedCap, totalVideoDurationMs)
            seg.copy(
                estimatedTtsMs = eval.estimatedTtsMs,
                fitStatus = eval.fitStatus,
            )
        }
    }

    /**
     * Computes final anchor placement after TTS synthesis.
     * Always anchors at [segmentStartMs] so delays never accumulate across the video.
     */
    fun planFinalPlacement(
        segmentStartMs: Long,
        segmentEndMs: Long,
        nextActiveSegmentStartMs: Long?,
        synthesizedAudioMs: Long,
        speedOverride: Float?,
        maxSpeedCap: Float,
        totalVideoDurationMs: Long? = null,
    ): AlignedAudioPlacement {
        val slotMs = computeAvailableSlotMs(
            segmentStartMs = segmentStartMs,
            segmentEndMs = segmentEndMs,
            nextActiveSegmentStartMs = nextActiveSegmentStartMs,
            totalVideoDurationMs = totalVideoDurationMs,
        )
        val cappedMax = maxSpeedCap.coerceIn(1.0f, 1.6f)
        val requiredStretch = if (synthesizedAudioMs > slotMs && slotMs > 0L) {
            (synthesizedAudioMs.toFloat() / slotMs.toFloat()).coerceIn(1.0f, cappedMax)
        } else {
            1.0f
        }
        val finalStretch = (speedOverride ?: requiredStretch).coerceIn(1.0f, cappedMax)
        return AlignedAudioPlacement(
            anchorStartMs = segmentStartMs,
            availableSlotMs = slotMs,
            timeStretchSpeed = finalStretch,
            maxOutputDurationMs = slotMs,
        )
    }
}
