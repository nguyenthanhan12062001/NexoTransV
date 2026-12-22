package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.AnimSpec
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.BlendModeKind
import com.nexo.transvideo.core.model.ChromaKeySpec
import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EasingSpec
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.LayerMask
import com.nexo.transvideo.core.model.NormalizedRect
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.SpeedCurve
import com.nexo.transvideo.core.model.SpeedCurvePoint
import com.nexo.transvideo.core.model.SpeedCurvePreset
import com.nexo.transvideo.core.model.TimelineAnchor
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.Track
import com.nexo.transvideo.core.model.VideoClip
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong

data class OverlayTrackMoveResult(
    val edit: EditResult,
    val overlays: List<OverlayItem>,
    val createdId: String? = null,
)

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
        val clipStartTl = TimelineMapper.clipStartMs(clips, pos.clipIndex)
        val totalClipTl = target.timelineDurationMs
        val leftTlDur = (atTimelineMs - clipStartTl).coerceAtLeast(0L)
        val rightTlDur = (totalClipTl - leftTlDur).coerceAtLeast(0L)
        if (leftTlDur < minClipMs || rightTlDur < minClipMs) {
            return EditResult(clips, segments, importedSegments)
        }

        val leftSrcStart: Long
        val leftSrcEnd: Long
        val rightSrcStart: Long
        val rightSrcEnd: Long
        if (target.reversed) {
            // Reversed playback runs srcEndMs -> srcStartMs on timeline.
            leftSrcStart = pos.srcMs
            leftSrcEnd = target.srcEndMs
            rightSrcStart = target.srcStartMs
            rightSrcEnd = pos.srcMs
        } else {
            leftSrcStart = target.srcStartMs
            leftSrcEnd = pos.srcMs
            rightSrcStart = pos.srcMs
            rightSrcEnd = target.srcEndMs
        }
        if (leftSrcEnd - leftSrcStart < 1L || rightSrcEnd - rightSrcStart < 1L) {
            return EditResult(clips, segments, importedSegments)
        }

        val (kfXLeft, kfXRight) = splitKeyframes(target.keyframesX, leftTlDur, target.posX)
        val (kfYLeft, kfYRight) = splitKeyframes(target.keyframesY, leftTlDur, target.posY)
        val (kfScaleLeft, kfScaleRight) = splitKeyframes(target.keyframesScale, leftTlDur, target.scale)
        val (kfRotLeft, kfRotRight) = splitKeyframes(target.keyframesRotation, leftTlDur, target.transformRotationDeg)
        val (kfOpLeft, kfOpRight) = splitKeyframes(target.keyframesOpacity, leftTlDur, target.opacity)
        val (kfVolLeft, kfVolRight) = splitKeyframes(target.volumeKeyframes, leftTlDur, target.volume)

        val leftFadeIn = target.fadeInMs.coerceIn(0L, leftTlDur)
        val leftFadeOut = (target.fadeOutMs - rightTlDur).coerceIn(0L, leftTlDur)
        val rightFadeIn = (target.fadeInMs - leftTlDur).coerceIn(0L, rightTlDur)
        val rightFadeOut = target.fadeOutMs.coerceIn(0L, rightTlDur)

        val leftAnimIn = clampAnimDuration(target.animIn, leftTlDur)
        val rightAnimOut = clampAnimDuration(target.animOut, rightTlDur)

        val activeCurve = target.speedCurve?.takeIf { it.isActive() }
        val leftCurve: SpeedCurve?
        val rightCurve: SpeedCurve?
        if (activeCurve != null && target.sourceDurationMs > 0L) {
            val effectiveLeftSrc = if (target.reversed) {
                (target.srcEndMs - pos.srcMs)
            } else {
                (pos.srcMs - target.srcStartMs)
            }.coerceIn(0L, target.sourceDurationMs)
            val uSplit = (effectiveLeftSrc.toDouble() / target.sourceDurationMs.toDouble()).toFloat().coerceIn(0.001f, 0.999f)
            leftCurve = sliceSpeedCurve(activeCurve, 0f, uSplit)
            rightCurve = sliceSpeedCurve(activeCurve, uSplit, 1f)
        } else {
            leftCurve = target.speedCurve
            rightCurve = target.speedCurve
        }

        val keptLeft = target.copy(
            id = leftId,
            srcStartMs = leftSrcStart,
            srcEndMs = leftSrcEnd,
            fadeInMs = leftFadeIn,
            fadeOutMs = leftFadeOut,
            animIn = leftAnimIn,
            animOut = null,
            transitionIn = target.transitionIn,
            speedCurve = leftCurve,
            keyframesX = kfXLeft,
            keyframesY = kfYLeft,
            keyframesScale = kfScaleLeft,
            keyframesRotation = kfRotLeft,
            keyframesOpacity = kfOpLeft,
            volumeKeyframes = kfVolLeft,
        )
        val keptRight = target.copy(
            id = rightId,
            srcStartMs = rightSrcStart,
            srcEndMs = rightSrcEnd,
            fadeInMs = rightFadeIn,
            fadeOutMs = rightFadeOut,
            animIn = null,
            animOut = rightAnimOut,
            transitionIn = ClipTransition(),
            speedCurve = rightCurve,
            keyframesX = kfXRight,
            keyframesY = kfYRight,
            keyframesScale = kfScaleRight,
            keyframesRotation = kfRotRight,
            keyframesOpacity = kfOpRight,
            volumeKeyframes = kfVolRight,
        )
        val newClips = buildList(clips.size + 1) {
            addAll(clips.subList(0, pos.clipIndex))
            add(keptLeft)
            add(keptRight)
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
        val trimmed = applyTrimProperties(
            target = target,
            newSrcStartMs = clamped,
            newSrcEndMs = target.srcEndMs,
            trimmedStartEdgeOnTimeline = !target.reversed,
        )
        val newClips = clips.toMutableList().apply { set(idx, trimmed) }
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
        val trimmed = applyTrimProperties(
            target = target,
            newSrcStartMs = target.srcStartMs,
            newSrcEndMs = clamped,
            trimmedStartEdgeOnTimeline = target.reversed,
        )
        val newClips = clips.toMutableList().apply { set(idx, trimmed) }
        return finish(clips, newClips, segments, importedSegments)
    }

    private fun applyTrimProperties(
        target: VideoClip,
        newSrcStartMs: Long,
        newSrcEndMs: Long,
        trimmedStartEdgeOnTimeline: Boolean,
    ): VideoClip {
        val oldSrcDur = target.sourceDurationMs.coerceAtLeast(1L)
        val oldTlDur = target.timelineDurationMs
        val activeCurve = target.speedCurve?.takeIf { it.isActive() }
        val newCurve = if (activeCurve != null) {
            val newSrcDur = (newSrcEndMs - newSrcStartMs).coerceAtLeast(1L)
            if (newSrcDur < oldSrcDur) {
                val u0: Float
                val u1: Float
                if (trimmedStartEdgeOnTimeline) {
                    val cutSrc = if (target.reversed) target.srcEndMs - newSrcEndMs else newSrcStartMs - target.srcStartMs
                    u0 = (cutSrc.toDouble() / oldSrcDur.toDouble()).toFloat().coerceIn(0f, 0.999f)
                    u1 = 1f
                } else {
                    val keptSrc = newSrcDur
                    u0 = 0f
                    u1 = (keptSrc.toDouble() / oldSrcDur.toDouble()).toFloat().coerceIn(0.001f, 1f)
                }
                sliceSpeedCurve(activeCurve, u0, u1)
            } else {
                activeCurve
            }
        } else {
            target.speedCurve
        }

        val updated = target.copy(
            srcStartMs = newSrcStartMs,
            srcEndMs = newSrcEndMs,
            speedCurve = newCurve,
        )
        val newTlDur = updated.timelineDurationMs
        val startShiftMs = if (trimmedStartEdgeOnTimeline) oldTlDur - newTlDur else 0L
        val endTlMs = if (trimmedStartEdgeOnTimeline) oldTlDur else newTlDur
        return updated.copy(
            fadeInMs = target.fadeInMs.coerceIn(0L, newTlDur),
            fadeOutMs = target.fadeOutMs.coerceIn(0L, newTlDur),
            animIn = clampAnimDuration(target.animIn, newTlDur),
            animOut = clampAnimDuration(target.animOut, newTlDur),
            keyframesX = sliceKeyframes(target.keyframesX, startShiftMs, endTlMs, target.posX),
            keyframesY = sliceKeyframes(target.keyframesY, startShiftMs, endTlMs, target.posY),
            keyframesScale = sliceKeyframes(target.keyframesScale, startShiftMs, endTlMs, target.scale),
            keyframesRotation = sliceKeyframes(target.keyframesRotation, startShiftMs, endTlMs, target.transformRotationDeg),
            keyframesOpacity = sliceKeyframes(target.keyframesOpacity, startShiftMs, endTlMs, target.opacity),
            volumeKeyframes = sliceKeyframes(target.volumeKeyframes, startShiftMs, endTlMs, target.volume),
        )
    }

    private fun clampAnimDuration(anim: AnimSpec?, maxDurationMs: Long): AnimSpec? {
        if (anim == null) return null
        if (maxDurationMs <= 0L) return null
        return if (anim.durationMs > maxDurationMs) anim.copy(durationMs = maxDurationMs) else anim
    }

    private fun easingBeforeCut(sorted: List<FloatKeyframe>, cutMs: Long): EasingSpec {
        val active = sorted.lastOrNull { it.tMs < cutMs }
        return active?.easing ?: EasingSpec(EasingKind.LINEAR)
    }

    private fun splitKeyframes(
        kfs: List<FloatKeyframe>,
        splitMs: Long,
        base: Float,
    ): Pair<List<FloatKeyframe>, List<FloatKeyframe>> {
        if (kfs.isEmpty()) return emptyList<FloatKeyframe>() to emptyList()
        val sorted = kfs.sortedBy { it.tMs }
        val valAtSplit = AnimationEval.evalFloat(base, sorted, splitMs)
        val exact = sorted.firstOrNull { it.tMs == splitMs }
        val cutEasing = exact?.easing ?: easingBeforeCut(sorted, splitMs)

        val left = buildList {
            for (kf in sorted) {
                if (kf.tMs < splitMs) add(kf)
            }
            if (exact != null) {
                add(exact)
            } else if (sorted.first().tMs < splitMs && sorted.last().tMs > splitMs) {
                add(FloatKeyframe(splitMs, valAtSplit, cutEasing))
            } else if (sorted.first().tMs > splitMs) {
                add(FloatKeyframe(0L, sorted.first().value, EasingSpec(EasingKind.LINEAR)))
            }
        }
        val right = buildList {
            if (exact != null) {
                add(exact.copy(tMs = 0L))
            } else if (sorted.first().tMs < splitMs && sorted.last().tMs > splitMs) {
                add(FloatKeyframe(0L, valAtSplit, cutEasing))
            } else if (sorted.last().tMs < splitMs) {
                add(FloatKeyframe(0L, sorted.last().value, EasingSpec(EasingKind.LINEAR)))
            }
            for (kf in sorted) {
                if (kf.tMs > splitMs) add(kf.copy(tMs = kf.tMs - splitMs))
            }
        }
        return left to right
    }

    private fun sliceKeyframes(
        kfs: List<FloatKeyframe>,
        startTlMs: Long,
        endTlMs: Long,
        base: Float,
    ): List<FloatKeyframe> {
        if (kfs.isEmpty()) return emptyList()
        var current = kfs.sortedBy { it.tMs }
        if (startTlMs > 0L) {
            current = splitKeyframes(current, startTlMs, base).second
        } else if (startTlMs < 0L) {
            val shift = -startTlMs
            current = current.map { it.copy(tMs = it.tMs + shift) }
        }
        val localEnd = (endTlMs - startTlMs).coerceAtLeast(0L)
        if (current.isNotEmpty() && current.last().tMs > localEnd) {
            current = splitKeyframes(current, localEnd, base).first
        }
        return current
    }

    private fun sliceSpeedCurve(
        curve: SpeedCurve,
        uStart: Float,
        uEnd: Float,
    ): SpeedCurve {
        val lo = uStart.coerceIn(0f, 0.999f)
        val hi = uEnd.coerceIn(lo + 0.001f, 1f)
        val span = hi - lo
        val points = if (curve.smoothSlowMo) {
            val samples = 16
            List(samples + 1) { i ->
                val f = i.toFloat() / samples.toFloat()
                val u = lo + f * span
                SpeedCurvePoint(f, SpeedCurveMapper.sampleSpeedAt(curve, u))
            }
        } else {
            buildList {
                add(SpeedCurvePoint(0f, SpeedCurveMapper.sampleSpeedAt(curve, lo)))
                curve.points.sortedBy { it.tNorm }.forEach { pt ->
                    if (pt.tNorm > lo + 1e-4f && pt.tNorm < hi - 1e-4f) {
                        add(SpeedCurvePoint(((pt.tNorm - lo) / span).coerceIn(0f, 1f), pt.speed))
                    }
                }
                add(SpeedCurvePoint(1f, SpeedCurveMapper.sampleSpeedAt(curve, hi)))
            }
        }
        return curve.copy(
            preset = SpeedCurvePreset.CUSTOM,
            points = points,
        )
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
        freezeHoldMs: Long = 0L,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(
            freezeFrame = freeze,
            freezeHoldMs = if (!freeze) 0L else if (freezeHoldMs > 0L) freezeHoldMs.coerceIn(VideoClip.MIN_CLIP_DURATION_MS, 30_000L) else it.freezeHoldMs,
        )
    }

    fun setFreezeHoldMs(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        holdMs: Long,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        val clamped = holdMs.coerceIn(VideoClip.MIN_CLIP_DURATION_MS, 30_000L)
        it.copy(freezeFrame = true, freezeHoldMs = clamped)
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
                intensity = filter.intensity.coerceIn(0f, 1f),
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
    ): EditResult {
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0) return EditResult(clips, segments, importedSegments)
        val cur = clips[idx]
        val maxHalf = if (idx > 0) {
            minOf(clips[idx - 1].timelineDurationMs / 2L, cur.timelineDurationMs / 2L, 2_000L)
        } else {
            (cur.timelineDurationMs / 2L).coerceAtMost(2_000L)
        }
        val clampedDur = if (maxHalf >= 100L) transition.durationMs.coerceIn(100L, maxHalf) else 0L
        val updated = cur.copy(transitionIn = transition.copy(durationMs = clampedDur))
        val newClips = clips.toMutableList().apply { set(idx, updated) }
        return finish(clips, newClips, segments, importedSegments)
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

    fun moveOverlay(
        overlays: List<OverlayItem>,
        overlayId: String,
        newStartMs: Long,
        maxTimelineMs: Long = Long.MAX_VALUE,
    ): List<OverlayItem> = overlays.map { item ->
        if (item.id != overlayId) return@map item
        val dur = (item.endMs - item.startMs).coerceAtLeast(100L)
        val upperStart = if (maxTimelineMs < Long.MAX_VALUE) (maxTimelineMs - dur).coerceAtLeast(0L) else Long.MAX_VALUE
        val safeStart = newStartMs.coerceIn(0L, upperStart)
        item.copy(startMs = safeStart, endMs = safeStart + dur, anchor = null)
    }.sortedBy { it.startMs }

    fun trimOverlay(
        overlays: List<OverlayItem>,
        overlayId: String,
        newStartMs: Long,
        newEndMs: Long,
        maxTimelineMs: Long = Long.MAX_VALUE,
        minDurationMs: Long = 200L,
        maxSourceDurationMs: Long = Long.MAX_VALUE,
    ): List<OverlayItem> = overlays.map { item ->
        if (item.id != overlayId) return@map item
        val upperBound = if (maxTimelineMs < Long.MAX_VALUE) maxTimelineMs.coerceAtLeast(minDurationMs) else Long.MAX_VALUE
        var safeStart = newStartMs.coerceIn(0L, (newEndMs - minDurationMs).coerceAtLeast(0L)).coerceAtMost(
            (upperBound - minDurationMs).coerceAtLeast(0L)
        )
        var safeEnd = newEndMs.coerceIn((safeStart + minDurationMs).coerceAtMost(upperBound), upperBound)
        if (safeStart == item.startMs && safeEnd == item.endMs) return@map item
        val safeSpeed = item.speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED)
        var nextSrcStart = item.srcStartMs
        var nextSrcEnd = item.srcEndMs
        if (item.kind == OverlayKind.PIP_VIDEO && item.srcEndMs > item.srcStartMs) {
            val origDeltaStart = safeStart - item.startMs
            val proposedSrcStart = (item.srcStartMs + (origDeltaStart * safeSpeed).roundToLong())
                .coerceAtLeast(0L)
            if (proposedSrcStart == 0L && origDeltaStart < 0L) {
                val maxLeadTl = (item.srcStartMs / safeSpeed).roundToLong()
                safeStart = (item.startMs - maxLeadTl).coerceAtLeast(0L)
            }
            nextSrcStart = (item.srcStartMs + ((safeStart - item.startMs) * safeSpeed).roundToLong())
                .coerceAtLeast(0L)
            val rawSrcEnd = nextSrcStart + (((safeEnd - safeStart).coerceAtLeast(minDurationMs)) * safeSpeed).roundToLong()
            if (maxSourceDurationMs < Long.MAX_VALUE && rawSrcEnd > maxSourceDurationMs) {
                nextSrcEnd = maxSourceDurationMs
                val maxTlDur = ((nextSrcEnd - nextSrcStart).coerceAtLeast(1L) / safeSpeed).roundToLong()
                    .coerceAtLeast(minDurationMs)
                safeEnd = (safeStart + maxTlDur).coerceAtMost(upperBound)
            } else {
                nextSrcEnd = rawSrcEnd.coerceAtLeast(nextSrcStart + 100L)
            }
        }
        val deltaStart = safeStart - item.startMs
        val newDur = (safeEnd - safeStart).coerceAtLeast(minDurationMs)
        item.copy(
            startMs = safeStart,
            endMs = safeEnd,
            srcStartMs = nextSrcStart,
            srcEndMs = nextSrcEnd,
            anchor = null,
            keyframesX = shiftOrSliceKeyframes(item.keyframesX, deltaStart, newDur, item.x),
            keyframesY = shiftOrSliceKeyframes(item.keyframesY, deltaStart, newDur, item.y),
            keyframesScale = shiftOrSliceKeyframes(item.keyframesScale, deltaStart, newDur, item.scale),
            keyframesRotation = shiftOrSliceKeyframes(item.keyframesRotation, deltaStart, newDur, item.rotationDegrees),
            keyframesOpacity = shiftOrSliceKeyframes(item.keyframesOpacity, deltaStart, newDur, item.opacity),
        )
    }.sortedBy { it.startMs }

    fun normalizeOverlayLayers(overlays: List<OverlayItem>): List<OverlayItem> {
        val ordered = overlays.withIndex()
            .sortedWith(compareBy<IndexedValue<OverlayItem>> { it.value.zIndex }.thenBy { it.index })
            .mapIndexed { newZ, indexed -> indexed.value.id to newZ }
            .toMap()
        return overlays.map { it.copy(zIndex = ordered[it.id] ?: it.zIndex) }
    }

    fun bringOverlayForward(overlays: List<OverlayItem>, overlayId: String): List<OverlayItem> {
        val ordered = overlays.withIndex()
            .sortedWith(compareBy<IndexedValue<OverlayItem>> { it.value.zIndex }.thenBy { it.index })
            .map { it.value }
            .toMutableList()
        val idx = ordered.indexOfFirst { it.id == overlayId }
        if (idx < 0 || idx >= ordered.lastIndex) return normalizeOverlayLayers(overlays)
        val tmp = ordered[idx]
        ordered[idx] = ordered[idx + 1]
        ordered[idx + 1] = tmp
        return ordered.mapIndexed { z, item -> item.copy(zIndex = z) }.sortedBy { it.startMs }
    }

    fun sendOverlayBackward(overlays: List<OverlayItem>, overlayId: String): List<OverlayItem> {
        val ordered = overlays.withIndex()
            .sortedWith(compareBy<IndexedValue<OverlayItem>> { it.value.zIndex }.thenBy { it.index })
            .map { it.value }
            .toMutableList()
        val idx = ordered.indexOfFirst { it.id == overlayId }
        if (idx <= 0) return normalizeOverlayLayers(overlays)
        val tmp = ordered[idx]
        ordered[idx] = ordered[idx - 1]
        ordered[idx - 1] = tmp
        return ordered.mapIndexed { z, item -> item.copy(zIndex = z) }.sortedBy { it.startMs }
    }

    fun demoteClipToOverlay(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        overlays: List<OverlayItem>,
        clipId: String,
        isImageSource: Boolean,
        imagePath: String? = null,
        newOverlayId: String = nextId("ov"),
    ): OverlayTrackMoveResult {
        if (clips.size <= 1) {
            return OverlayTrackMoveResult(EditResult(clips, segments, importedSegments), overlays, null)
        }
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0) {
            return OverlayTrackMoveResult(EditResult(clips, segments, importedSegments), overlays, null)
        }
        val target = clips[idx]
        val startMs = TimelineMapper.clipStartMs(clips, idx)
        val durMs = target.timelineDurationMs.coerceAtLeast(200L)
        val nextZ = (overlays.maxOfOrNull { it.zIndex } ?: -1) + 1
        val kind = if (isImageSource) OverlayKind.BITMAP else OverlayKind.PIP_VIDEO
        val ov = OverlayItem(
            id = newOverlayId,
            kind = kind,
            imagePath = if (isImageSource) imagePath else null,
            sourceId = target.sourceId,
            srcStartMs = target.srcStartMs,
            srcEndMs = target.srcEndMs,
            startMs = startMs,
            endMs = startMs + durMs,
            x = target.posX.coerceIn(0.05f, 0.95f),
            y = target.posY.coerceIn(0.05f, 0.95f),
            scale = (target.scale * 0.5f).coerceIn(0.2f, 2f),
            rotationDegrees = target.transformRotationDeg,
            opacity = target.opacity,
            speed = target.safeSpeed,
            volume = target.volume,
            muted = target.volume <= 0.001f,
            blendMode = target.blendMode,
            mask = target.mask,
            chromaKey = target.chromaKey,
            adjustments = target.adjustments,
            animIn = target.animIn,
            animOut = target.animOut,
            animLoop = target.animLoop,
            keyframesX = target.keyframesX,
            keyframesY = target.keyframesY,
            keyframesScale = target.keyframesScale,
            keyframesRotation = target.keyframesRotation,
            keyframesOpacity = target.keyframesOpacity,
            zIndex = nextZ,
        )
        val editRes = deleteClip(clips, segments, importedSegments, clipId)
        val totalAfter = TimelineMapper.totalDurationMs(editRes.clips).coerceAtLeast(durMs)
        val clampedStart = ov.startMs.coerceIn(0L, (totalAfter - durMs).coerceAtLeast(0L))
        val clampedOv = ov.copy(startMs = clampedStart, endMs = clampedStart + durMs)
        return OverlayTrackMoveResult(
            edit = editRes,
            overlays = addOverlay(overlays, clampedOv),
            createdId = clampedOv.id,
        )
    }

    fun promoteOverlayToMainTrack(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        overlays: List<OverlayItem>,
        overlayId: String,
        newClipId: String = nextId("clip"),
        newOriginId: String = nextId("orig"),
    ): OverlayTrackMoveResult {
        val ov = overlays.firstOrNull { it.id == overlayId }
            ?: return OverlayTrackMoveResult(EditResult(clips, segments, importedSegments), overlays, null)
        val srcId = ov.sourceId?.takeIf { it.isNotBlank() }
            ?: return OverlayTrackMoveResult(EditResult(clips, segments, importedSegments), overlays, null)
        if (ov.kind != OverlayKind.PIP_VIDEO && ov.kind != OverlayKind.BITMAP) {
            return OverlayTrackMoveResult(EditResult(clips, segments, importedSegments), overlays, null)
        }
        val safeSrcStart = ov.srcStartMs.coerceAtLeast(0L)
        val minDur = VideoClip.MIN_CLIP_DURATION_MS
        val ovDur = (ov.endMs - ov.startMs).coerceAtLeast(minDur)
        val safeSrcEnd = if (ov.srcEndMs > safeSrcStart) ov.srcEndMs else safeSrcStart + ovDur
        val clip = VideoClip(
            id = newClipId,
            originId = newOriginId,
            sourceId = srcId,
            srcStartMs = safeSrcStart,
            srcEndMs = safeSrcEnd.coerceAtLeast(safeSrcStart + minDur),
            speed = if (ov.kind == OverlayKind.PIP_VIDEO) ov.speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED) else 1f,
            volume = if (ov.kind == OverlayKind.BITMAP || ov.muted) 0f else ov.volume.coerceIn(0f, 2f),
            blendMode = ov.blendMode,
            opacity = ov.opacity.coerceIn(0f, 1f),
            mask = ov.mask,
            chromaKey = ov.chromaKey,
            adjustments = ov.adjustments,
            animIn = ov.animIn,
            animOut = ov.animOut,
            animLoop = ov.animLoop,
            posX = ov.x,
            posY = ov.y,
            scale = 1f,
            transformRotationDeg = ov.rotationDegrees,
            keyframesX = ov.keyframesX,
            keyframesY = ov.keyframesY,
            keyframesScale = ov.keyframesScale,
            keyframesRotation = ov.keyframesRotation,
            keyframesOpacity = ov.keyframesOpacity,
        )
        val pos = TimelineMapper.timelineToSource(clips, ov.startMs)
        val insertIndex = (pos.clipIndex + 1).coerceIn(0, clips.size)
        val editRes = addClip(clips, segments, importedSegments, clip, insertIndex)
        val nextOverlays = deleteOverlay(overlays, overlayId)
        return OverlayTrackMoveResult(
            edit = editRes,
            overlays = nextOverlays,
            createdId = clip.id,
        )
    }

    fun duplicateClipAsOverlay(
        clips: List<VideoClip>,
        overlays: List<OverlayItem>,
        clipId: String,
        isImageSource: Boolean,
        imagePath: String? = null,
        newOverlayId: String = nextId("ov"),
    ): Pair<List<OverlayItem>, String?> {
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0) return overlays to null
        val target = clips[idx]
        val startMs = TimelineMapper.clipStartMs(clips, idx)
        val durMs = target.timelineDurationMs.coerceAtLeast(200L)
        val nextZ = (overlays.maxOfOrNull { it.zIndex } ?: -1) + 1
        val kind = if (isImageSource) OverlayKind.BITMAP else OverlayKind.PIP_VIDEO
        val ov = OverlayItem(
            id = newOverlayId,
            kind = kind,
            imagePath = if (isImageSource) imagePath else null,
            sourceId = target.sourceId,
            srcStartMs = target.srcStartMs,
            srcEndMs = target.srcEndMs,
            startMs = startMs,
            endMs = startMs + durMs,
            x = target.posX.coerceIn(0.05f, 0.95f),
            y = target.posY.coerceIn(0.05f, 0.95f),
            scale = target.scale.coerceIn(0.2f, 4f),
            rotationDegrees = target.transformRotationDeg,
            opacity = target.opacity,
            speed = target.safeSpeed,
            volume = target.volume,
            muted = isImageSource || target.volume <= 0.001f,
            blendMode = target.blendMode,
            mask = target.mask,
            chromaKey = target.chromaKey,
            adjustments = target.adjustments,
            animIn = target.animIn,
            animOut = target.animOut,
            animLoop = target.animLoop,
            keyframesX = target.keyframesX,
            keyframesY = target.keyframesY,
            keyframesScale = target.keyframesScale,
            keyframesRotation = target.keyframesRotation,
            keyframesOpacity = target.keyframesOpacity,
            anchor = TimelineAnchor(clipId = target.id, offsetMs = 0L),
            zIndex = nextZ,
        )
        return addOverlay(overlays, ov) to ov.id
    }

    fun autoAlignOverlayToMainClip(
        clips: List<VideoClip>,
        overlays: List<OverlayItem>,
        overlayId: String,
        targetClipId: String? = null,
        playheadMs: Long? = null,
        maxSourceDurationMs: Long = Long.MAX_VALUE,
        matchCanvasFrame: Boolean = true,
    ): List<OverlayItem> {
        if (clips.isEmpty()) return overlays
        val ov = overlays.firstOrNull { it.id == overlayId } ?: return overlays
        val starts = TimelineMapper.clipStartOffsetsMs(clips)
        val explicitIdx = targetClipId?.let { tid -> clips.indexOfFirst { it.id == tid } }?.takeIf { it >= 0 }
        val targetIdx = explicitIdx ?: run {
            val ovStart = ov.startMs
            val ovEnd = ov.endMs.coerceAtLeast(ov.startMs + 1L)
            var bestOverlapIdx = -1
            var bestOverlapMs = 0L
            for (i in clips.indices) {
                val cStart = starts[i]
                val cEnd = cStart + clips[i].timelineDurationMs.coerceAtLeast(1L)
                val overlap = minOf(ovEnd, cEnd) - maxOf(ovStart, cStart)
                if (overlap > bestOverlapMs) {
                    bestOverlapMs = overlap
                    bestOverlapIdx = i
                }
            }
            if (bestOverlapIdx >= 0) {
                bestOverlapIdx
            } else if (playheadMs != null) {
                val phIdx = clips.indices.firstOrNull { i ->
                    val cStart = starts[i]
                    val cEnd = cStart + clips[i].timelineDurationMs.coerceAtLeast(1L)
                    playheadMs in cStart..cEnd
                }
                phIdx ?: 0
            } else {
                0
            }
        }

        val targetClip = clips[targetIdx]
        val clipStart = starts[targetIdx]
        val clipDur = targetClip.timelineDurationMs.coerceAtLeast(200L)
        val alignedStart = clipStart
        var alignedEnd = clipStart + clipDur
        var nextSrcStart = ov.srcStartMs
        var nextSrcEnd = ov.srcEndMs

        if (ov.kind == OverlayKind.PIP_VIDEO) {
            val safeSpeed = ov.speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED)
            val desiredSrcSpan = (clipDur * safeSpeed).roundToLong().coerceAtLeast(100L)
            val availMax = if (maxSourceDurationMs in 1L until Long.MAX_VALUE) maxSourceDurationMs else Long.MAX_VALUE
            if (availMax < Long.MAX_VALUE) {
                val baseStart = ov.srcStartMs.coerceAtLeast(0L)
                if (baseStart + desiredSrcSpan <= availMax) {
                    nextSrcStart = baseStart
                    nextSrcEnd = baseStart + desiredSrcSpan
                } else if (desiredSrcSpan <= availMax) {
                    nextSrcStart = (availMax - desiredSrcSpan).coerceAtLeast(0L)
                    nextSrcEnd = availMax
                } else {
                    nextSrcStart = 0L
                    nextSrcEnd = availMax
                    val maxTlDur = (availMax / safeSpeed.toDouble()).roundToLong()
                        .coerceIn(200L, clipDur)
                    alignedEnd = clipStart + maxTlDur
                }
            } else {
                nextSrcStart = ov.srcStartMs.coerceAtLeast(0L)
                nextSrcEnd = nextSrcStart + desiredSrcSpan
            }
        }

        val newDur = (alignedEnd - alignedStart).coerceAtLeast(200L)
        val alignSpatial = matchCanvasFrame &&
            (ov.kind == OverlayKind.PIP_VIDEO || ov.kind == OverlayKind.BITMAP)

        return overlays.map { item ->
            if (item.id != overlayId) return@map item
            item.copy(
                startMs = alignedStart,
                endMs = alignedEnd,
                srcStartMs = nextSrcStart,
                srcEndMs = nextSrcEnd,
                anchor = TimelineAnchor(clipId = targetClip.id, offsetMs = 0L),
                x = if (alignSpatial) targetClip.posX.coerceIn(0.05f, 0.95f) else item.x,
                y = if (alignSpatial) targetClip.posY.coerceIn(0.05f, 0.95f) else item.y,
                scale = if (alignSpatial) targetClip.scale.coerceIn(0.2f, 4f) else item.scale,
                rotationDegrees = if (alignSpatial) targetClip.transformRotationDeg else item.rotationDegrees,
                keyframesX = shiftOrSliceKeyframes(item.keyframesX, 0L, newDur, item.x),
                keyframesY = shiftOrSliceKeyframes(item.keyframesY, 0L, newDur, item.y),
                keyframesScale = shiftOrSliceKeyframes(item.keyframesScale, 0L, newDur, item.scale),
                keyframesRotation = shiftOrSliceKeyframes(item.keyframesRotation, 0L, newDur, item.rotationDegrees),
                keyframesOpacity = shiftOrSliceKeyframes(item.keyframesOpacity, 0L, newDur, item.opacity),
            )
        }.sortedBy { it.startMs }
    }

    fun setSpeedCurve(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        speedCurve: SpeedCurve?,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(speedCurve = speedCurve?.takeIf { c -> c.isActive() })
    }

    fun setReversed(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        reversed: Boolean,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(reversed = reversed)
    }

    fun setSmoothSlowMo(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        enabled: Boolean,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        val updatedCurve = it.speedCurve?.copy(smoothSlowMo = enabled)
        it.copy(smoothSlowMo = enabled, speedCurve = updatedCurve)
    }

    fun setFilterIntensity(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        intensity: Float,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(filter = it.filter.copy(intensity = intensity.coerceIn(0f, 1f)))
    }

    fun setBlendMode(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        blendMode: BlendModeKind,
        opacity: Float = clips.firstOrNull { it.id == clipId }?.opacity ?: 1f,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(blendMode = blendMode, opacity = opacity.coerceIn(0f, 1f))
    }

    fun setMask(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        mask: LayerMask?,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(mask = mask?.takeIf { m -> m.isActive() })
    }

    fun setChromaKey(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        chromaKey: ChromaKeySpec?,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(chromaKey = chromaKey?.takeIf { c -> c.enabled })
    }

    fun setColorAdjustments(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        adjustments: ColorAdjustments?,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(adjustments = adjustments?.takeUnless { a -> a.isIdentity() })
    }

    fun applyTransitionToAll(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        transition: ClipTransition,
    ): EditResult {
        if (clips.size <= 1) return EditResult(clips, segments, importedSegments)
        val newClips = clips.mapIndexed { idx, clip ->
            if (idx == 0) {
                clip
            } else {
                val maxDur = minOf(clips[idx - 1].timelineDurationMs / 2L, clip.timelineDurationMs / 2L, 2_000L)
                val clampedDur = if (maxDur >= 100L) transition.durationMs.coerceIn(100L, maxDur) else 0L
                clip.copy(transitionIn = transition.copy(durationMs = clampedDur))
            }
        }
        return finish(clips, newClips, segments, importedSegments)
    }

    fun replaceClipSource(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        newSourceId: String,
        newSourceDurationMs: Long,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) { clip ->
        val keepSpan = clip.sourceDurationMs.coerceAtMost(newSourceDurationMs.coerceAtLeast(VideoClip.MIN_CLIP_DURATION_MS))
        clip.copy(
            sourceId = newSourceId,
            srcStartMs = 0L,
            srcEndMs = keepSpan,
        )
    }

    fun addOrUpdateFloatKeyframe(
        keyframes: List<FloatKeyframe>,
        kf: FloatKeyframe,
        toleranceMs: Long = 40L,
    ): List<FloatKeyframe> {
        val filtered = keyframes.filterNot { kotlin.math.abs(it.tMs - kf.tMs) <= toleranceMs }
        return (filtered + kf).sortedBy { it.tMs }
    }

    fun deleteFloatKeyframe(
        keyframes: List<FloatKeyframe>,
        atMs: Long,
        toleranceMs: Long = 40L,
    ): List<FloatKeyframe> = keyframes.filterNot { kotlin.math.abs(it.tMs - atMs) <= toleranceMs }

    fun addMarker(
        markers: List<TimelineMarker>,
        marker: TimelineMarker,
        toleranceMs: Long = 60L,
    ): List<TimelineMarker> {
        val filtered = markers.filterNot { kotlin.math.abs(it.tMs - marker.tMs) <= toleranceMs }
        return (filtered + marker).sortedBy { it.tMs }
    }

    fun deleteMarker(
        markers: List<TimelineMarker>,
        markerId: String,
    ): List<TimelineMarker> = markers.filterNot { it.id == markerId }

    fun toggleTrackFlag(
        tracks: List<Track>,
        trackId: String,
        hidden: Boolean? = null,
        muted: Boolean? = null,
        locked: Boolean? = null,
    ): List<Track> = tracks.map { t ->
        if (t.id == trackId) {
            t.copy(
                hidden = hidden ?: t.hidden,
                muted = muted ?: t.muted,
                locked = locked ?: t.locked,
            )
        } else {
            t
        }
    }

    fun addEffectClip(
        effects: List<EffectInstance>,
        effect: EffectInstance,
    ): List<EffectInstance> = (effects + effect).sortedBy { it.startMs }

    fun deleteEffectClip(
        effects: List<EffectInstance>,
        effectId: String,
    ): List<EffectInstance> = effects.filterNot { it.id == effectId }

    fun moveEffectClip(
        effects: List<EffectInstance>,
        effectId: String,
        newStartMs: Long,
        maxTimelineMs: Long = Long.MAX_VALUE,
    ): List<EffectInstance> = effects.map { eff ->
        if (eff.id != effectId) return@map eff
        val dur = (eff.endMs - eff.startMs).coerceAtLeast(100L)
        val upperStart = if (maxTimelineMs < Long.MAX_VALUE) (maxTimelineMs - dur).coerceAtLeast(0L) else Long.MAX_VALUE
        val safeStart = newStartMs.coerceIn(0L, upperStart)
        eff.copy(startMs = safeStart, endMs = safeStart + dur)
    }.sortedBy { it.startMs }

    fun trimEffectClip(
        effects: List<EffectInstance>,
        effectId: String,
        newStartMs: Long,
        newEndMs: Long,
        maxTimelineMs: Long = Long.MAX_VALUE,
        minDurationMs: Long = 200L,
    ): List<EffectInstance> = effects.map { eff ->
        if (eff.id != effectId) return@map eff
        val upperBound = if (maxTimelineMs < Long.MAX_VALUE) maxTimelineMs.coerceAtLeast(minDurationMs) else Long.MAX_VALUE
        val safeStart = newStartMs.coerceIn(0L, (newEndMs - minDurationMs).coerceAtLeast(0L)).coerceAtMost(
            (upperBound - minDurationMs).coerceAtLeast(0L)
        )
        val safeEnd = newEndMs.coerceIn((safeStart + minDurationMs).coerceAtMost(upperBound), upperBound)
        if (safeStart == eff.startMs && safeEnd == eff.endMs) return@map eff
        val deltaStart = safeStart - eff.startMs
        val newDur = (safeEnd - safeStart).coerceAtLeast(minDurationMs)
        eff.copy(
            startMs = safeStart,
            endMs = safeEnd,
            intensityKeyframes = shiftOrSliceKeyframes(eff.intensityKeyframes, deltaStart, newDur, eff.intensity),
        )
    }.sortedBy { it.startMs }

    fun splitOverlay(
        overlays: List<OverlayItem>,
        overlayId: String,
        atTimelineMs: Long,
        minDurationMs: Long = 100L,
        rightId: String = nextId("ov"),
    ): List<OverlayItem> {
        val out = mutableListOf<OverlayItem>()
        for (item in overlays) {
            if (item.id == overlayId &&
                atTimelineMs - item.startMs >= minDurationMs &&
                item.endMs - atTimelineMs >= minDurationMs
            ) {
                val (left, right) = splitSingleOverlay(item, atTimelineMs, rightId)
                out.add(left)
                out.add(right)
            } else {
                out.add(item)
            }
        }
        return out.sortedBy { it.startMs }
    }

    fun splitAllOverlays(
        overlays: List<OverlayItem>,
        atTimelineMs: Long,
        minDurationMs: Long = 100L,
    ): List<OverlayItem> {
        val out = mutableListOf<OverlayItem>()
        for (item in overlays) {
            if (atTimelineMs - item.startMs >= minDurationMs && item.endMs - atTimelineMs >= minDurationMs) {
                val (left, right) = splitSingleOverlay(item, atTimelineMs, nextId("ov"))
                out.add(left)
                out.add(right)
            } else {
                out.add(item)
            }
        }
        return out.sortedBy { it.startMs }
    }

    private fun splitSingleOverlay(
        item: OverlayItem,
        atTimelineMs: Long,
        rightId: String,
    ): Pair<OverlayItem, OverlayItem> {
        val leftDur = (atTimelineMs - item.startMs).coerceAtLeast(1L)
        val rightDur = (item.endMs - atTimelineMs).coerceAtLeast(1L)
        val safeSpeed = item.speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED)
        val isPip = item.kind == OverlayKind.PIP_VIDEO && item.srcEndMs > item.srcStartMs
        val splitSrcMs = if (isPip) {
            (item.srcStartMs + (leftDur * safeSpeed).roundToLong()).coerceIn(item.srcStartMs, item.srcEndMs)
        } else {
            item.srcEndMs
        }
        val left = item.copy(
            endMs = atTimelineMs,
            srcEndMs = if (isPip) splitSrcMs else item.srcEndMs,
            keyframesX = shiftOrSliceKeyframes(item.keyframesX, 0L, leftDur, item.x),
            keyframesY = shiftOrSliceKeyframes(item.keyframesY, 0L, leftDur, item.y),
            keyframesScale = shiftOrSliceKeyframes(item.keyframesScale, 0L, leftDur, item.scale),
            keyframesRotation = shiftOrSliceKeyframes(item.keyframesRotation, 0L, leftDur, item.rotationDegrees),
            keyframesOpacity = shiftOrSliceKeyframes(item.keyframesOpacity, 0L, leftDur, item.opacity),
        )
        val right = item.copy(
            id = rightId,
            startMs = atTimelineMs,
            srcStartMs = if (isPip) splitSrcMs else item.srcStartMs,
            anchor = null,
            keyframesX = shiftOrSliceKeyframes(item.keyframesX, leftDur, rightDur, item.x),
            keyframesY = shiftOrSliceKeyframes(item.keyframesY, leftDur, rightDur, item.y),
            keyframesScale = shiftOrSliceKeyframes(item.keyframesScale, leftDur, rightDur, item.scale),
            keyframesRotation = shiftOrSliceKeyframes(item.keyframesRotation, leftDur, rightDur, item.rotationDegrees),
            keyframesOpacity = shiftOrSliceKeyframes(item.keyframesOpacity, leftDur, rightDur, item.opacity),
        )
        return left to right
    }

    fun shiftLinkedOverlays(
        overlays: List<OverlayItem>,
        pivotMs: Long,
        deltaMs: Long,
    ): List<OverlayItem> {
        if (deltaMs == 0L) return overlays
        return overlays.map { item ->
            val anchorMs = item.anchor?.offsetMs ?: item.startMs
            if (item.startMs >= pivotMs || anchorMs >= pivotMs) {
                val newStart = (item.startMs + deltaMs).coerceAtLeast(0L)
                val dur = (item.endMs - item.startMs).coerceAtLeast(100L)
                item.copy(startMs = newStart, endMs = newStart + dur)
            } else {
                item
            }
        }.sortedBy { it.startMs }
    }

    fun setClipVolumeKeyframes(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        keyframes: List<FloatKeyframe>,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(volumeKeyframes = keyframes.sortedBy { kf -> kf.tMs })
    }

    fun batchDeleteClips(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipIds: Set<String>,
    ): EditResult {
        if (clipIds.isEmpty() || clips.size <= 1) return EditResult(clips, segments, importedSegments)
        val remaining = clips.filterNot { it.id in clipIds }
        val safeRemaining = if (remaining.isEmpty()) listOf(clips.first()) else remaining
        return finish(clips, safeRemaining, segments, importedSegments)
    }

    fun batchSetSpeed(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipIds: Set<String>,
        speed: Float,
    ): EditResult {
        if (clipIds.isEmpty()) return EditResult(clips, segments, importedSegments)
        val clamped = speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED)
        val newClips = clips.map { c -> if (c.id in clipIds) c.copy(speed = clamped) else c }
        return finish(clips, newClips, segments, importedSegments)
    }

    fun batchSetVolume(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipIds: Set<String>,
        volume: Float,
    ): EditResult {
        if (clipIds.isEmpty()) return EditResult(clips, segments, importedSegments)
        val clamped = volume.coerceIn(0f, 2f)
        val newClips = clips.map { c -> if (c.id in clipIds) c.copy(volume = clamped) else c }
        return finish(clips, newClips, segments, importedSegments)
    }

    fun extractAudioFromClip(
        clips: List<VideoClip>,
        musicTracks: List<AudioOverlayTrack>,
        clipId: String,
        wavPathOrUri: String,
        trackId: String = nextId("ext_aud"),
        linkToClip: Boolean = true,
        muteSourceClip: Boolean = true,
    ): ExtractClipAudioResult {
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0 || wavPathOrUri.isBlank()) {
            return ExtractClipAudioResult(clips, musicTracks, null)
        }
        val clip = clips[idx]
        val clipStartMs = TimelineMapper.clipStartMs(clips, idx)
        val clipDurMs = clip.timelineDurationMs.coerceAtLeast(VideoClip.MIN_CLIP_DURATION_MS)
        val newTrack = AudioOverlayTrack(
            id = trackId,
            uriString = wavPathOrUri,
            displayName = "Tách âm (${idx + 1})",
            startMs = clipStartMs,
            durationMs = clipDurMs,
            volume = clip.volume.coerceIn(0f, 2f).let { if (it <= 0.01f) 1f else it },
            fadeInMs = clip.fadeInMs,
            fadeOutMs = clip.fadeOutMs,
            anchor = if (linkToClip) TimelineAnchor(clipId = clip.id, offsetMs = 0L) else null,
            sourceClipId = clip.id,
            sourceDurationMs = clipDurMs,
        )
        val updatedClips = if (muteSourceClip) {
            clips.toMutableList().apply { set(idx, clip.copy(volume = 0f)) }
        } else {
            clips
        }
        return ExtractClipAudioResult(
            clips = updatedClips,
            musicTracks = (musicTracks + newTrack).sortedBy { it.startMs },
            extractedTrack = newTrack,
        )
    }

    fun setClipTransform(
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        importedSegments: List<DubSegment>,
        clipId: String,
        posX: Float,
        posY: Float,
        scale: Float,
        transformRotationDeg: Float,
    ): EditResult = updateClip(clips, segments, importedSegments, clipId) {
        it.copy(
            posX = posX.coerceIn(-0.5f, 1.5f),
            posY = posY.coerceIn(-0.5f, 1.5f),
            scale = scale.coerceIn(0.25f, 5f),
            transformRotationDeg = ((transformRotationDeg % 360f) + 360f) % 360f,
        )
    }

    fun moveFloatKeyframe(
        keyframes: List<FloatKeyframe>,
        oldMs: Long,
        newMs: Long,
        maxMs: Long,
        toleranceMs: Long = 50L,
    ): List<FloatKeyframe> {
        val idx = keyframes.indexOfFirst { kotlin.math.abs(it.tMs - oldMs) <= toleranceMs }
        if (idx < 0) return keyframes
        val safeNew = newMs.coerceIn(0L, maxMs.coerceAtLeast(0L))
        val target = keyframes[idx].copy(tMs = safeNew)
        val without = keyframes.filterIndexed { i, _ -> i != idx && kotlin.math.abs(keyframes[i].tMs - safeNew) > 25L }
        return (without + target).sortedBy { it.tMs }
    }

    fun setFloatKeyframeEasing(
        keyframes: List<FloatKeyframe>,
        atMs: Long,
        easing: EasingSpec,
        toleranceMs: Long = 50L,
    ): List<FloatKeyframe> = keyframes.map { kf ->
        if (kotlin.math.abs(kf.tMs - atMs) <= toleranceMs) kf.copy(easing = easing) else kf
    }

    fun updateEffectClip(
        effects: List<EffectInstance>,
        effect: EffectInstance,
    ): List<EffectInstance> = effects.map { if (it.id == effect.id) effect else it }.sortedBy { it.startMs }

    fun toggleEffectEnabled(
        effects: List<EffectInstance>,
        effectId: String,
    ): List<EffectInstance> = effects.map { if (it.id == effectId) it.copy(enabled = !it.enabled) else it }

    fun replaceEffectClip(
        effects: List<EffectInstance>,
        effectId: String,
        newEffectTypeId: String,
    ): List<EffectInstance> = effects.map {
        if (it.id == effectId) it.copy(effectId = newEffectTypeId) else it
    }

    fun toggleEffectIntensityKeyframe(
        effects: List<EffectInstance>,
        effectId: String,
        playheadMs: Long,
        easing: EasingSpec = EasingSpec(EasingKind.LINEAR),
        toleranceMs: Long = 50L,
    ): List<EffectInstance> = effects.map { eff ->
        if (eff.id != effectId) return@map eff
        val relMs = (playheadMs - eff.startMs).coerceIn(0L, (eff.endMs - eff.startMs).coerceAtLeast(0L))
        val exists = eff.intensityKeyframes.any { kotlin.math.abs(it.tMs - relMs) <= toleranceMs }
        val nextKfs = if (exists) {
            deleteFloatKeyframe(eff.intensityKeyframes, relMs, toleranceMs)
        } else {
            addOrUpdateFloatKeyframe(
                eff.intensityKeyframes,
                FloatKeyframe(tMs = relMs, value = eff.intensity.coerceIn(0f, 1f), easing = easing),
                toleranceMs,
            )
        }
        eff.copy(intensityKeyframes = nextKfs)
    }

    fun splitAudioTrack(
        tracks: List<AudioOverlayTrack>,
        trackId: String,
        atTimelineMs: Long,
        rightId: String = nextId("aud"),
        minDurationMs: Long = 100L,
    ): List<AudioOverlayTrack> {
        val out = mutableListOf<AudioOverlayTrack>()
        for (tr in tracks) {
            if (tr.id == trackId && tr.durationMs > 0L) {
                val endMs = tr.startMs + tr.durationMs
                if (atTimelineMs - tr.startMs >= minDurationMs && endMs - atTimelineMs >= minDurationMs) {
                    val leftDur = atTimelineMs - tr.startMs
                    val rightDur = endMs - atTimelineMs
                    val leftKfs = tr.keyframesVolume.filter { it.tMs <= leftDur }
                    val rightKfs = tr.keyframesVolume.filter { it.tMs >= leftDur }.map { it.copy(tMs = it.tMs - leftDur) }
                    out.add(tr.copy(durationMs = leftDur, fadeOutMs = 0L, keyframesVolume = leftKfs))
                    out.add(
                        tr.copy(
                            id = rightId,
                            startMs = atTimelineMs,
                            durationMs = rightDur,
                            trimOffsetMs = tr.trimOffsetMs + leftDur,
                            fadeInMs = 0L,
                            anchor = null,
                            sourceClipId = tr.sourceClipId,
                            keyframesVolume = rightKfs,
                        )
                    )
                } else {
                    out.add(tr)
                }
            } else {
                out.add(tr)
            }
        }
        return out.sortedBy { it.startMs }
    }

    fun moveAudioTrack(
        tracks: List<AudioOverlayTrack>,
        trackId: String,
        newStartMs: Long,
    ): List<AudioOverlayTrack> = tracks.map { tr ->
        if (tr.id == trackId) tr.copy(startMs = newStartMs.coerceAtLeast(0L), anchor = null) else tr
    }.sortedBy { it.startMs }

    fun trimAudioTrackStart(
        tracks: List<AudioOverlayTrack>,
        trackId: String,
        newStartMs: Long,
        minDurationMs: Long = 100L,
    ): List<AudioOverlayTrack> = tracks.map { tr ->
        if (tr.id != trackId) return@map tr
        val currentEnd = tr.startMs + tr.durationMs.coerceAtLeast(minDurationMs)
        val minStartBySource = if (tr.sourceDurationMs > 0L) {
            (tr.startMs - tr.trimOffsetMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val maxStart = (currentEnd - minDurationMs).coerceAtLeast(minStartBySource)
        val safeStart = newStartMs.coerceIn(minStartBySource, maxStart)
        val delta = safeStart - tr.startMs
        if (delta == 0L) return@map tr
        val nextTrimOffset = (tr.trimOffsetMs + delta).coerceAtLeast(0L)
        val nextDur = (currentEnd - safeStart).coerceAtLeast(minDurationMs)
        tr.copy(
            startMs = safeStart,
            durationMs = nextDur,
            trimOffsetMs = nextTrimOffset,
            fadeInMs = tr.fadeInMs.coerceIn(0L, nextDur),
            fadeOutMs = tr.fadeOutMs.coerceIn(0L, nextDur),
            anchor = null,
            keyframesVolume = shiftOrSliceKeyframes(tr.keyframesVolume, delta, nextDur, tr.volume),
        )
    }.sortedBy { it.startMs }

    fun trimAudioTrackEnd(
        tracks: List<AudioOverlayTrack>,
        trackId: String,
        newDurationMs: Long,
        minDurationMs: Long = 100L,
    ): List<AudioOverlayTrack> = tracks.map { tr ->
        if (tr.id == trackId) {
            val maxDur = if (tr.sourceDurationMs > 0L) {
                (tr.sourceDurationMs - tr.trimOffsetMs).coerceAtLeast(minDurationMs)
            } else {
                Long.MAX_VALUE
            }
            val safeDur = newDurationMs.coerceIn(minDurationMs, maxDur)
            tr.copy(
                durationMs = safeDur,
                fadeInMs = tr.fadeInMs.coerceIn(0L, safeDur),
                fadeOutMs = tr.fadeOutMs.coerceIn(0L, safeDur),
                keyframesVolume = sliceKeyframes(tr.keyframesVolume, 0L, safeDur, tr.volume),
            )
        } else {
            tr
        }
    }

    fun syncDependents(
        oldClips: List<VideoClip>,
        newClips: List<VideoClip>,
        overlays: List<OverlayItem>,
        musicTracks: List<AudioOverlayTrack>,
        markers: List<TimelineMarker>,
        effectClips: List<EffectInstance>,
    ): TimelineSyncResult = TimelineSyncOps.syncDependents(
        oldClips = oldClips,
        newClips = newClips,
        overlays = overlays,
        musicTracks = musicTracks,
        markers = markers,
        effectClips = effectClips,
    )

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

    private fun shiftOrSliceKeyframes(
        kfs: List<FloatKeyframe>,
        deltaStartMs: Long,
        newDurationMs: Long,
        base: Float,
    ): List<FloatKeyframe> {
        if (kfs.isEmpty()) return emptyList()
        return if (deltaStartMs >= 0L) {
            sliceKeyframes(kfs, deltaStartMs, deltaStartMs + newDurationMs.coerceAtLeast(0L), base)
        } else {
            val shiftRight = -deltaStartMs
            kfs.sortedBy { it.tMs }
                .map { it.copy(tMs = it.tMs + shiftRight) }
                .filter { it.tMs in 0L..newDurationMs.coerceAtLeast(0L) }
        }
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
