package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.TimelineAnchor
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.VideoClip

/**
 * Result of synchronizing timeline dependents (anchored overlays, anchored music tracks,
 * markers, effects, and transition duration clamping) across main-track clip edits.
 */
data class TimelineSyncResult(
    val clips: List<VideoClip>,
    val overlays: List<OverlayItem>,
    val musicTracks: List<AudioOverlayTrack>,
    val markers: List<TimelineMarker>,
    val effectClips: List<EffectInstance>,
)

data class ExtractClipAudioResult(
    val clips: List<VideoClip>,
    val musicTracks: List<AudioOverlayTrack>,
    val extractedTrack: AudioOverlayTrack?,
)

/**
 * Pure-Kotlin dependency & anchor synchronization across magnetic main-track edits.
 */
object TimelineSyncOps {

    /**
     * Synchronizes [overlays], [musicTracks], [markers], [effectClips], and [newClips] transitions
     * after a structural edit from [oldClips] to [newClips].
     *
     * Rules:
     * 1. Clamp `ClipTransition.durationMs` on every clip to `[100, clip.timelineDurationMs / 2]` (first clip ignored).
     * 2. Items with `TimelineAnchor(clipId, offsetMs)`:
     *    - If `clipId` still exists in `newClips`, keep anchored to its new timeline start + `offsetMs` (clamped to clip end).
     *    - If `clipId` was removed (deleted or split away):
     *      - If split left/right replacement can be matched by same `sourceId` + overlapping `srcStartMs..srcEndMs`, re-anchor cleanly.
     *      - Otherwise clear stale anchor and shift monotonically if needed, or clamp to timeline end.
     * 3. Unanchored global markers/effectClips stay sorted and clamped to `[0, newTotalDurationMs]` when timeline shrinks.
     */
    fun syncDependents(
        oldClips: List<VideoClip>,
        newClips: List<VideoClip>,
        overlays: List<OverlayItem>,
        musicTracks: List<AudioOverlayTrack>,
        markers: List<TimelineMarker>,
        effectClips: List<EffectInstance>,
    ): TimelineSyncResult {
        val clampedClips = clampClipTransitions(newClips)
        if (clampedClips.isEmpty()) {
            return TimelineSyncResult(clampedClips, overlays, musicTracks, markers, effectClips)
        }
        val oldStarts = TimelineMapper.clipStartOffsetsMs(oldClips)
        val newStarts = TimelineMapper.clipStartOffsetsMs(clampedClips)
        val newTotalMs = TimelineMapper.totalDurationMs(clampedClips)

        val oldClipById = oldClips.withIndex().associate { it.value.id to it }
        val newClipById = clampedClips.withIndex().associate { it.value.id to it }

        fun resolveAnchorStart(anchor: TimelineAnchor): Pair<TimelineAnchor?, Long?> {
            val direct = newClipById[anchor.clipId]
            if (direct != null) {
                val clipStart = newStarts[direct.index]
                val clampedOffset = anchor.offsetMs.coerceIn(0L, direct.value.timelineDurationMs)
                return anchor.copy(offsetMs = clampedOffset) to (clipStart + clampedOffset)
            }
            val oldEntry = oldClipById[anchor.clipId] ?: return null to null
            val oldClip = oldEntry.value
            val oldLocalRatio = if (oldClip.timelineDurationMs > 0L) {
                anchor.offsetMs.toDouble() / oldClip.timelineDurationMs.toDouble()
            } else {
                0.0
            }
            val oldSrcApprox = (oldClip.srcStartMs + oldLocalRatio * oldClip.sourceDurationMs).toLong()
            val splitMatch = clampedClips.withIndex().firstOrNull { (_, c) ->
                c.originId == oldClip.originId &&
                    c.sourceId == oldClip.sourceId &&
                    oldSrcApprox in c.srcStartMs..c.srcEndMs
            }
            if (splitMatch != null) {
                val matchedClip = splitMatch.value
                val newOffset = if (matchedClip.speedCurve?.isActive() == true) {
                    SpeedCurveMapper.sourceOffsetToTimelineOffset(
                        (oldSrcApprox - matchedClip.srcStartMs).coerceIn(0L, matchedClip.sourceDurationMs),
                        matchedClip.sourceDurationMs,
                        matchedClip.speedCurve,
                    )
                } else {
                    ((oldSrcApprox - matchedClip.srcStartMs).coerceAtLeast(0L) / matchedClip.safeSpeed.toDouble()).toLong()
                }.coerceIn(0L, matchedClip.timelineDurationMs)
                return TimelineAnchor(matchedClip.id, newOffset) to (newStarts[splitMatch.index] + newOffset)
            }
            // Deleted clip: fallback monotonic shift by old index or start position
            val oldAnchorTl = oldStarts[oldEntry.index] + anchor.offsetMs
            return null to oldAnchorTl.coerceIn(0L, newTotalMs)
        }

        val updatedOverlays = overlays.map { item ->
            val anchor = item.anchor
            if (anchor == null) {
                item
            } else {
                val (nextAnchor, nextStart) = resolveAnchorStart(anchor)
                if (nextStart == null) {
                    item
                } else {
                    val dur = (item.endMs - item.startMs).coerceAtLeast(100L)
                    item.copy(
                        startMs = nextStart,
                        endMs = (nextStart + dur).coerceAtMost(newTotalMs.coerceAtLeast(nextStart + dur)),
                        anchor = nextAnchor,
                    )
                }
            }
        }.sortedBy { it.startMs }

        val updatedTracks = musicTracks.map { track ->
            val anchor = track.anchor
            if (anchor == null) {
                track
            } else {
                val (nextAnchor, nextStart) = resolveAnchorStart(anchor)
                if (nextStart == null) {
                    track
                } else {
                    val matchedClip = nextAnchor?.let { a -> clampedClips.firstOrNull { it.id == a.clipId } }
                    val maxDur = matchedClip?.timelineDurationMs ?: track.durationMs
                    val clampedDur = if (track.sourceClipId != null && matchedClip != null) {
                        track.durationMs.coerceIn(VideoClip.MIN_CLIP_DURATION_MS, maxDur.coerceAtLeast(VideoClip.MIN_CLIP_DURATION_MS))
                    } else {
                        track.durationMs
                    }
                    track.copy(
                        startMs = nextStart,
                        durationMs = clampedDur,
                        anchor = nextAnchor,
                    )
                }
            }
        }.sortedBy { it.startMs }

        val updatedMarkers = markers.map { marker ->
            marker.copy(tMs = marker.tMs.coerceIn(0L, newTotalMs.coerceAtLeast(0L)))
        }.sortedBy { it.tMs }

        val updatedEffects = effectClips.map { eff ->
            if (newTotalMs <= 0L) {
                eff
            } else {
                val clampedStart = eff.startMs.coerceIn(0L, (newTotalMs - 100L).coerceAtLeast(0L))
                val clampedEnd = eff.endMs.coerceIn(clampedStart + 100L, maxOf(clampedStart + 100L, newTotalMs))
                eff.copy(startMs = clampedStart, endMs = clampedEnd)
            }
        }.sortedBy { it.startMs }

        return TimelineSyncResult(
            clips = clampedClips,
            overlays = updatedOverlays,
            musicTracks = updatedTracks,
            markers = updatedMarkers,
            effectClips = updatedEffects,
        )
    }

    fun clampClipTransitions(clips: List<VideoClip>): List<VideoClip> =
        clips.mapIndexed { idx, clip ->
            if (idx == 0 || !clip.transitionIn.isEnabled()) {
                clip
            } else {
                val maxDur = minOf(clips[idx - 1].timelineDurationMs / 2L, clip.timelineDurationMs / 2L, 2_000L)
                val clamped = if (maxDur >= 100L) clip.transitionIn.durationMs.coerceIn(100L, maxDur) else 0L
                if (clamped == clip.transitionIn.durationMs) clip
                else clip.copy(transitionIn = clip.transitionIn.copy(durationMs = clamped))
            }
        }
}
