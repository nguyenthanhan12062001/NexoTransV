package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.NormalizedRect
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.VideoClip
import java.util.concurrent.atomic.AtomicInteger

data class EditResult(
    val clips: List<VideoClip>,
    val segments: List<DubSegment>,
    val importedSegments: List<DubSegment>,
)

/**
 * Pure-Kotlin magnetic timeline edit operations returning updated clips and remapped segments.
 * Never mutates input lists.
 */
object EditOps {

    private val idCounter = AtomicInteger(1)

    private fun nextId(prefix: String): String = "${prefix}_${idCounter.getAndIncrement()}"

    fun split(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        atTimelineMs: Long,
        minClipMs: Long = VideoClip.MIN_CLIP_DURATION_MS,
        leftId: String = nextId("clip"),
        rightId: String = nextId("clip"),
    ): EditResult {
        if (clips.isEmpty()) return EditResult(clips, segments, importedSegments)
        val total = TimelineMapper.totalDurationMs(clips)
        if (atTimelineMs <= 0L || atTimelineMs >= total) {
            return EditResult(clips, segments, importedSegments)
        }
        val pos = TimelineMapper.timelineToSource(clips, atTimelineMs)
        val target = clips[pos.clipIndex]
        val leftTlDur = ((pos.srcMs - target.srcStartMs) / target.safeSpeed.toDouble()).toLong()
        val rightTlDur = ((target.srcEndMs - pos.srcMs) / target.safeSpeed.toDouble()).toLong()
        if (leftTlDur < minClipMs || rightTlDur < minClipMs) {
            return EditResult(clips, segments, importedSegments)
        }

        val left = target.copy(id = leftId, srcEndMs = pos.srcMs)
        val right = target.copy(id = rightId, srcStartMs = pos.srcMs)
        val newClips = buildList(clips.size + 1) {
            addAll(clips.subList(0, pos.clipIndex))
            add(left)
            add(right)
            addAll(clips.subList(pos.clipIndex + 1, clips.size))
        }
        return finish(clips, newClips, segments, importedSegments)
    }

    fun trimStart(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        newSrcStartMs: Long,
        minClipMs: Long = VideoClip.MIN_CLIP_DURATION_MS,
    ): EditResult {
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0) return EditResult(clips, segments, importedSegments)
        val target = clips[idx]
        val minSrcSpan = (minClipMs * target.safeSpeed.toDouble()).toLong().coerceAtLeast(1L)
        val clamped = newSrcStartMs.coerceIn(0L, (target.srcEndMs - minSrcSpan).coerceAtLeast(0L))
        if (clamped == target.srcStartMs) return EditResult(clips, segments, importedSegments)
        val newClips = clips.toMutableList().apply { set(idx, target.copy(srcStartMs = clamped)) }
        return finish(clips, newClips, segments, importedSegments)
    }

    fun trimEnd(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        newSrcEndMs: Long,
        maxSourceDurationMs: Long,
        minClipMs: Long = VideoClip.MIN_CLIP_DURATION_MS,
    ): EditResult {
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0) return EditResult(clips, segments, importedSegments)
        val target = clips[idx]
        val minSrcSpan = (minClipMs * target.safeSpeed.toDouble()).toLong().coerceAtLeast(1L)
        val upperBound = if (maxSourceDurationMs > 0L) maxSourceDurationMs else Long.MAX_VALUE
        val clamped = newSrcEndMs.coerceIn((target.srcStartMs + minSrcSpan).coerceAtMost(upperBound), upperBound)
        if (clamped == target.srcEndMs) return EditResult(clips, segments, importedSegments)
        val newClips = clips.toMutableList().apply { set(idx, target.copy(srcEndMs = clamped)) }
        return finish(clips, newClips, segments, importedSegments)
    }

    fun deleteClip(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
    ): EditResult {
        if (clips.size <= 1) return EditResult(clips, segments, importedSegments)
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0) return EditResult(clips, segments, importedSegments)
        val newClips = clips.filterIndexed { i, _ -> i != idx }
        return finish(clips, newClips, segments, importedSegments)
    }

    fun moveClip(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        fromIndex: Int,
        toIndex: Int,
    ): EditResult {
        if (fromIndex !in clips.indices || toIndex !in clips.indices || fromIndex == toIndex) {
            return EditResult(clips, segments, importedSegments)
        }
        val newClips = clips.toMutableList()
        val moved = newClips.removeAt(fromIndex)
        newClips.add(toIndex, moved)
        return finish(clips, newClips, segments, importedSegments)
    }

    fun duplicateClip(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        newClipId: String = nextId("clip"),
        newOriginId: String = nextId("orig"),
    ): EditResult {
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0) return EditResult(clips, segments, importedSegments)
        val target = clips[idx]
        val dup = target.copy(id = newClipId, originId = newOriginId)
        val newClips = clips.toMutableList().apply { add(idx + 1, dup) }
        return finish(
            oldClips = clips,
            newClips = newClips,
            segments = segments,
            importedSegments = importedSegments,
            dupSrcOrigin = target.originId,
            dupNewOrigin = newOriginId,
        )
    }

    fun addClip(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        newClip: VideoClip,
        insertAtIndex: Int = clips.size,
    ): EditResult {
        val idx = insertAtIndex.coerceIn(0, clips.size)
        val newClips = clips.toMutableList().apply { add(idx, newClip) }
        return finish(clips, newClips, segments, importedSegments)
    }

    fun setSpeed(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        speed: Float,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(speed = speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED))
    }

    fun setVolume(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        volume: Float,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(volume = volume.coerceIn(0f, 2f))
    }

    fun setFades(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        fadeInMs: Long,
        fadeOutMs: Long,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        val maxFade = it.timelineDurationMs
        it.copy(
            fadeInMs = fadeInMs.coerceIn(0L, maxFade),
            fadeOutMs = fadeOutMs.coerceIn(0L, maxFade),
        )
    }

    fun setRotation(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        rotationDegrees: Int,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        val norm = ((rotationDegrees % 360) + 360) % 360
        val snapped = ((norm + 45) / 90 * 90) % 360
        it.copy(rotationDegrees = snapped)
    }

    fun setFlip(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        flipH: Boolean = clips.firstOrNull { it.id == clipId }?.flipH ?: false,
        flipV: Boolean = clips.firstOrNull { it.id == clipId }?.flipV ?: false,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(flipH = flipH, flipV = flipV)
    }

    fun setCrop(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        crop: NormalizedRect?,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(crop = crop?.takeIf { r -> r.isValid() })
    }

    fun setFreezeFrame(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        freeze: Boolean,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(freezeFrame = freeze)
    }

    fun setFilter(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        filter: ClipFilter,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(
            filter = filter.copy(
                brightness = filter.brightness.coerceIn(-0.5f, 0.5f),
                contrast = filter.contrast.coerceIn(0.5f, 1.5f),
                saturation = filter.saturation.coerceIn(0f, 2f),
            )
        )
    }

    fun setTransitionIn(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        transition: ClipTransition,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        val maxDur = (it.timelineDurationMs / 2L).coerceIn(100L, 2_000L)
        it.copy(
            transitionIn = transition.copy(
                durationMs = transition.durationMs.coerceIn(100L, maxDur),
            )
        )
    }

    fun addOverlay(
        overlays: List<OverlayItem>,
        item: OverlayItem,
    ): List<OverlayItem> = (overlays + item).sortedBy { it.startMs }

    fun updateOverlay(
        overlays: List<OverlayItem>,
        item: OverlayItem,
    ): List<OverlayItem> = overlays.map { if (it.id == item.id) item else it }.sortedBy { it.startMs }

    fun deleteOverlay(
        overlays: List<OverlayItem>,
        overlayId: String,
    ): List<OverlayItem> = overlays.filterNot { it.id == overlayId }

    private fun updateClip(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        transform: (VideoClip) -> VideoClip,
    ): EditResult {
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0) return EditResult(clips, segments, importedSegments)
        val old = clips[idx]
        val updated = transform(old)
        if (updated == old) return EditResult(clips, segments, importedSegments)
        val newClips = clips.toMutableList().apply { set(idx, updated) }
        return finish(clips, newClips, segments, importedSegments)
    }

    private fun finish(
        oldClips: List<VideoClip>,
        newClips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        dupSrcOrigin: String? = null,
        dupNewOrigin: String? = null,
    ): EditResult {
        val remappedPrimary = RemapSegments.remapSegments(oldClips, newClips, segments, dupSrcOrigin, dupNewOrigin)
        val remappedImported = RemapSegments.remapSegments(oldClips, newClips, importedSegments, dupSrcOrigin, dupNewOrigin)
        return EditResult(newClips, remappedPrimary, remappedImported)
    }
}
