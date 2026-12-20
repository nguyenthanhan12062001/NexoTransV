package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.VideoClip
import kotlin.math.abs

/**
 * Projects timeline-relative [DubSegment]s from [oldClips] onto [newClips] using shared
 * `(originId, sourceId, srcStartMs..srcEndMs)` spans.
 */
object RemapSegments {

    const val CUT_QUALITY_NOTE = "Bị cắt bởi chỉnh sửa video"

    private data class SourceSlice(
        val originId: String,
        val sourceId: String,
        val srcStartMs: Long,
        val srcEndMs: Long,
    )

    private data class TimelineSpan(
        val startMs: Long,
        val endMs: Long,
        val isDuplicatedClip: Boolean,
    )

    fun remapSegments(
        oldClips: List<VideoClip>,
        newClips: List<VideoClip>,
        segments: List<DubSegment>,
        duplicatedSourceOriginId: String? = null,
        duplicatedNewOriginId: String? = null,
    ): List<DubSegment> {
        if (segments.isEmpty()) return emptyList()
        if (oldClips.isEmpty() || newClips.isEmpty()) {
            return if (oldClips == newClips) {
                segments
            } else if (newClips.isEmpty()) {
                segments
            } else {
                // Initial transition from empty (identity) -> explicit clips: treat oldClips as virtual single main clip
                val virtualOld = if (oldClips.isEmpty()) {
                    val maxEnd = maxOf(
                        newClips.maxOfOrNull { it.srcEndMs } ?: 0L,
                        segments.maxOfOrNull { it.endMs } ?: 0L,
                    )
                    listOf(
                        VideoClip(
                            id = "virtual_main",
                            originId = newClips.firstOrNull { it.sourceId == com.nexo.transvideo.core.model.MAIN_SOURCE_ID }?.originId
                                ?: return emptyList(),
                            srcStartMs = 0L,
                            srcEndMs = maxEnd,
                        )
                    )
                } else oldClips
                remapSegments(virtualOld, newClips, segments, duplicatedSourceOriginId, duplicatedNewOriginId)
            }
        }

        val oldOffsets = TimelineMapper.clipStartOffsetsMs(oldClips)
        val newOffsets = TimelineMapper.clipStartOffsetsMs(newClips)
        val totalNewDur = TimelineMapper.totalDurationMs(newClips)

        val result = mutableListOf<DubSegment>()

        for (seg in segments) {
            val origDur = (seg.endMs - seg.startMs).coerceAtLeast(0L)
            if (origDur <= 0L) continue

            // 1. Collect source slices across old clips overlapping [seg.startMs, seg.endMs]
            val slices = mutableListOf<SourceSlice>()
            for (i in oldClips.indices) {
                val clip = oldClips[i]
                val clipTlStart = oldOffsets[i]
                val clipTlEnd = clipTlStart + clip.timelineDurationMs
                val ovStart = maxOf(seg.startMs, clipTlStart)
                val ovEnd = minOf(seg.endMs, clipTlEnd)
                if (ovEnd <= ovStart) continue

                val rawSrcStart = localTlToSrcOffset(clip, ovStart - clipTlStart)
                val rawSrcEnd = localTlToSrcOffset(clip, ovEnd - clipTlStart)
                val srcStart = (clip.srcStartMs + minOf(rawSrcStart, rawSrcEnd))
                    .coerceIn(clip.srcStartMs, clip.srcEndMs)
                val srcEnd = (clip.srcStartMs + maxOf(rawSrcStart, rawSrcEnd))
                    .coerceIn(srcStart, clip.srcEndMs)
                if (srcEnd > srcStart) {
                    slices.add(SourceSlice(clip.originId, clip.sourceId, srcStart, srcEnd))
                }
            }
            if (slices.isEmpty()) continue

            // 2. Project each source slice onto matching new clips (including duplicated clip origin when requested)
            val projected = mutableListOf<TimelineSpan>()
            for (slice in slices) {
                for (j in newClips.indices) {
                    val clip = newClips[j]
                    val matchesPrimary = clip.originId == slice.originId && clip.sourceId == slice.sourceId
                    val matchesDuplicate = duplicatedSourceOriginId != null &&
                        duplicatedNewOriginId != null &&
                        slice.originId == duplicatedSourceOriginId &&
                        clip.originId == duplicatedNewOriginId &&
                        clip.sourceId == slice.sourceId
                    if (!matchesPrimary && !matchesDuplicate) continue

                    val ovSrcStart = maxOf(slice.srcStartMs, clip.srcStartMs)
                    val ovSrcEnd = minOf(slice.srcEndMs, clip.srcEndMs)
                    if (ovSrcEnd <= ovSrcStart) continue

                    val rawTlStart = srcToLocalTlOffset(clip, ovSrcStart - clip.srcStartMs)
                    val rawTlEnd = srcToLocalTlOffset(clip, ovSrcEnd - clip.srcStartMs)
                    val tlStart = (newOffsets[j] + minOf(rawTlStart, rawTlEnd))
                        .coerceIn(0L, totalNewDur)
                    val tlEnd = (newOffsets[j] + maxOf(rawTlStart, rawTlEnd))
                        .coerceIn(tlStart, totalNewDur)
                    if (tlEnd > tlStart) {
                        projected.add(TimelineSpan(tlStart, tlEnd, isDuplicatedClip = matchesDuplicate))
                    }
                }
            }
            if (projected.isEmpty()) continue

            // 3. Separate primary vs duplicated projections and merge contiguous spans (<= 2ms tolerance)
            val primaryMerged = mergeContiguous(projected.filterNot { it.isDuplicatedClip })
            val dupMerged = mergeContiguous(projected.filter { it.isDuplicatedClip })

            if (primaryMerged.isNotEmpty()) {
                val chosen = primaryMerged.first()
                val wasSplitAcrossGap = primaryMerged.size > 1
                val newDur = chosen.endMs - chosen.startMs
                val durationChanged = abs(newDur - origDur) > 5L
                result.add(
                    seg.copy(
                        startMs = chosen.startMs,
                        endMs = chosen.endMs,
                        needsReview = seg.needsReview || wasSplitAcrossGap,
                        qualityNote = when {
                            wasSplitAcrossGap -> CUT_QUALITY_NOTE
                            else -> seg.qualityNote
                        },
                        synthesizedAudioPath = if (durationChanged) null else seg.synthesizedAudioPath,
                    )
                )
            }

            if (dupMerged.isNotEmpty()) {
                val chosen = dupMerged.first()
                val wasSplitAcrossGap = dupMerged.size > 1
                val newDur = chosen.endMs - chosen.startMs
                val durationChanged = abs(newDur - origDur) > 5L
                result.add(
                    seg.copy(
                        id = "${seg.id}_dup_${chosen.startMs}",
                        startMs = chosen.startMs,
                        endMs = chosen.endMs,
                        needsReview = seg.needsReview || wasSplitAcrossGap,
                        qualityNote = if (wasSplitAcrossGap) CUT_QUALITY_NOTE else seg.qualityNote,
                        synthesizedAudioPath = if (durationChanged) null else seg.synthesizedAudioPath,
                    )
                )
            }
        }

        // 4. Sort and re-index cleanly
        return result
            .filter { it.startMs >= 0L && it.endMs > it.startMs && it.endMs <= totalNewDur }
            .sortedWith(compareBy<DubSegment> { it.startMs }.thenBy { it.index })
            .mapIndexed { idx, s -> s.copy(index = idx) }
    }

    private fun mergeContiguous(spans: List<TimelineSpan>): List<TimelineSpan> {
        if (spans.size <= 1) return spans
        val sorted = spans.sortedBy { it.startMs }
        val merged = mutableListOf<TimelineSpan>()
        var current = sorted.first()
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            if (next.startMs <= current.endMs + 2L) {
                current = current.copy(endMs = maxOf(current.endMs, next.endMs))
            } else {
                merged.add(current)
                current = next
            }
        }
        merged.add(current)
        return merged
    }

    private fun localTlToSrcOffset(clip: VideoClip, localTlMs: Long): Long {
        val raw = if (clip.speedCurve?.isActive() == true) {
            SpeedCurveMapper.timelineOffsetToSourceOffset(localTlMs, clip.sourceDurationMs, clip.speedCurve)
        } else {
            (localTlMs * clip.safeSpeed.toDouble()).toLong()
        }
        return (if (clip.reversed) clip.sourceDurationMs - raw else raw)
            .coerceIn(0L, clip.sourceDurationMs)
    }

    private fun srcToLocalTlOffset(clip: VideoClip, srcOffsetMs: Long): Long {
        val effective = (if (clip.reversed) clip.sourceDurationMs - srcOffsetMs else srcOffsetMs)
            .coerceIn(0L, clip.sourceDurationMs)
        return if (clip.speedCurve?.isActive() == true) {
            SpeedCurveMapper.sourceOffsetToTimelineOffset(effective, clip.sourceDurationMs, clip.speedCurve)
        } else {
            (effective / clip.safeSpeed.toDouble()).toLong()
        }.coerceIn(0L, clip.timelineDurationMs)
    }
}
