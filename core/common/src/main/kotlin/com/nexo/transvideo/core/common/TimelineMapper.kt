package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.VideoClip
import kotlin.math.abs

/**
 * Pure-Kotlin coordinate mapper between per-clip source time and the magnetic edit timeline.
 * Empty [clips] represents the untouched original video (identity mapping).
 */
object TimelineMapper {

    data class SourcePosition(
        val clipIndex: Int,
        val clipId: String,
        val sourceId: String,
        val srcMs: Long,
    )

    fun transitionOverlapMs(clips: List<VideoClip>, clipIndex: Int): Long {
        if (clipIndex <= 0 || clipIndex >= clips.size) return 0L
        val tr = clips[clipIndex].transitionIn
        if (!tr.isEnabled()) return 0L
        val prevDur = clips[clipIndex - 1].timelineDurationMs
        val curDur = clips[clipIndex].timelineDurationMs
        val maxAllow = minOf(prevDur / 2L, curDur / 2L, 2_000L)
        if (maxAllow < 100L) return 0L
        return tr.durationMs.coerceIn(100L, maxAllow)
    }

    fun clipStartOffsetsMs(clips: List<VideoClip>): LongArray {
        val offsets = LongArray(clips.size)
        var cursor = 0L
        for (i in clips.indices) {
            if (i > 0) {
                cursor = (cursor - transitionOverlapMs(clips, i)).coerceAtLeast(offsets[i - 1])
            }
            offsets[i] = cursor
            cursor += clips[i].timelineDurationMs
        }
        return offsets
    }

    fun clipStartMs(clips: List<VideoClip>, clipIndex: Int): Long {
        if (clipIndex <= 0 || clips.isEmpty()) return 0L
        val offsets = clipStartOffsetsMs(clips)
        return if (clipIndex < offsets.size) offsets[clipIndex] else totalDurationMs(clips)
    }

    fun totalDurationMs(clips: List<VideoClip>, fallbackDurationMs: Long = 0L): Long {
        if (clips.isEmpty()) return fallbackDurationMs.coerceAtLeast(0L)
        val offsets = clipStartOffsetsMs(clips)
        return offsets.last() + clips.last().timelineDurationMs
    }

    /**
     * Maps a source timestamp (optionally scoped to [sourceId]) onto the first matching clip
     * on the magnetic timeline. Returns null if the source range was cut out completely.
     */
    fun sourceToTimeline(
        clips: List<VideoClip>,
        srcMs: Long,
        sourceId: String = MAIN_SOURCE_ID,
    ): Long? {
        if (clips.isEmpty()) return srcMs.coerceAtLeast(0L)
        val offsets = clipStartOffsetsMs(clips)
        for (i in clips.indices) {
            val clip = clips[i]
            val dur = clip.timelineDurationMs
            if (clip.sourceId == sourceId && srcMs in clip.srcStartMs..clip.srcEndMs) {
                val srcOffset = (srcMs - clip.srcStartMs).coerceIn(0L, clip.sourceDurationMs)
                val effectiveOffset = if (clip.reversed) clip.sourceDurationMs - srcOffset else srcOffset
                val offset = if (clip.speedCurve?.isActive() == true) {
                    SpeedCurveMapper.sourceOffsetToTimelineOffset(effectiveOffset, clip.sourceDurationMs, clip.speedCurve)
                } else {
                    (effectiveOffset / clip.safeSpeed.toDouble()).toLong()
                }
                return offsets[i] + offset.coerceIn(0L, dur)
            }
        }
        return null
    }

    /**
     * Maps a timeline timestamp to its owning clip index and source timestamp.
     * When [clips] is empty, returns identity on [MAIN_SOURCE_ID].
     */
    fun timelineToSource(
        clips: List<VideoClip>,
        timelineMs: Long,
    ): SourcePosition {
        if (clips.isEmpty()) {
            return SourcePosition(
                clipIndex = 0,
                clipId = "",
                sourceId = MAIN_SOURCE_ID,
                srcMs = timelineMs.coerceAtLeast(0L),
            )
        }
        val clamped = timelineMs.coerceAtLeast(0L)
        val offsets = clipStartOffsetsMs(clips)
        for (i in clips.indices) {
            val clip = clips[i]
            val dur = clip.timelineDurationMs
            val isLast = i == clips.lastIndex
            val clipEnd = if (isLast) offsets[i] + dur else offsets[i + 1]
            if (clamped < clipEnd || isLast) {
                val localTl = (clamped - offsets[i]).coerceIn(0L, dur)
                val rawSrcOffset = if (clip.speedCurve?.isActive() == true) {
                    SpeedCurveMapper.timelineOffsetToSourceOffset(localTl, clip.sourceDurationMs, clip.speedCurve)
                } else {
                    (localTl * clip.safeSpeed.toDouble()).toLong()
                }
                val srcOffset = if (clip.reversed) clip.sourceDurationMs - rawSrcOffset else rawSrcOffset
                val srcPos = (clip.srcStartMs + srcOffset).coerceIn(clip.srcStartMs, clip.srcEndMs)
                return SourcePosition(
                    clipIndex = i,
                    clipId = clip.id,
                    sourceId = clip.sourceId,
                    srcMs = srcPos,
                )
            }
        }
        val last = clips.last()
        return SourcePosition(clips.lastIndex, last.id, last.sourceId, last.srcEndMs)
    }

    /**
     * Returns true when [clips] differs from a single untouched full-length clip on `"main"`.
     */
    fun hasVideoEdits(clips: List<VideoClip>, mainSourceDurationMs: Long): Boolean {
        if (clips.isEmpty()) return false
        if (clips.size != 1) return true
        val c = clips[0]
        if (c.sourceId != MAIN_SOURCE_ID) return true
        if (c.srcStartMs != 0L) return true
        if (mainSourceDurationMs > 0L && abs(c.srcEndMs - mainSourceDurationMs) > 50L) return true
        if (abs(c.speed - 1f) > 0.001f) return true
        if (abs(c.volume - 1f) > 0.001f) return true
        if (c.fadeInMs > 0L || c.fadeOutMs > 0L) return true
        if (c.rotationDegrees % 360 != 0) return true
        if (c.flipH || c.flipV) return true
        if (c.crop != null) return true
        if (c.freezeFrame) return true
        if (c.speedCurve?.isActive() == true) return true
        if (c.reversed) return true
        if (c.blendMode != com.nexo.transvideo.core.model.BlendModeKind.NORMAL) return true
        if (abs(c.opacity - 1f) > 0.005f) return true
        if (c.mask?.isActive() == true) return true
        if (c.chromaKey?.enabled == true) return true
        if (c.adjustments?.isIdentity() == false) return true
        if (c.volumeKeyframes.isNotEmpty()) return true
        return false
    }

    const val ABSOLUTE_MIN_PX_PER_SEC = 2f
    const val DEFAULT_MIN_PX_PER_SEC = 18f
    const val MAX_PX_PER_SEC = 480f

    /**
     * Computes dynamic minimum zoom so long videos can zoom out cleanly to fit the viewport,
     * while short clips still feel responsive.
     */
    fun minPxPerSec(durationMs: Long, viewportWidthPx: Float = 900f): Float {
        if (durationMs <= 0L || viewportWidthPx <= 0f) return DEFAULT_MIN_PX_PER_SEC
        val fitWholePxPerSec = (viewportWidthPx * 0.85f) / (durationMs / 1000f).coerceAtLeast(1f)
        return fitWholePxPerSec.coerceIn(ABSOLUTE_MIN_PX_PER_SEC, DEFAULT_MIN_PX_PER_SEC)
    }

    fun clampZoomPxPerSec(
        pxPerSec: Float,
        durationMs: Long,
        viewportWidthPx: Float = 900f,
    ): Float = pxPerSec.coerceIn(minPxPerSec(durationMs, viewportWidthPx), MAX_PX_PER_SEC)

    /**
     * Chooses clean ruler tick spacing across the full CapCut zoom range (2..480 px/sec).
     */
    fun rulerStepMs(pxPerSec: Float): Long = when {
        pxPerSec >= 320f -> 200L
        pxPerSec >= 180f -> 500L
        pxPerSec >= 90f -> 1_000L
        pxPerSec >= 45f -> 2_000L
        pxPerSec >= 20f -> 5_000L
        pxPerSec >= 10f -> 10_000L
        pxPerSec >= 4f -> 30_000L
        else -> 60_000L
    }
}
