package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.FilterPreset
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.TransitionKind
import com.nexo.transvideo.core.model.VideoClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineMapperAndEditOpsTest {

    private fun baseClip(
        id: String = "c1",
        originId: String = "o1",
        sourceId: String = MAIN_SOURCE_ID,
        srcStartMs: Long = 0L,
        srcEndMs: Long = 10_000L,
        speed: Float = 1f,
    ) = VideoClip(
        id = id,
        originId = originId,
        sourceId = sourceId,
        srcStartMs = srcStartMs,
        srcEndMs = srcEndMs,
        speed = speed,
    )

    private fun seg(
        id: String,
        index: Int,
        startMs: Long,
        endMs: Long,
        audioPath: String? = "/tmp/$id.wav",
    ) = DubSegment(
        id = id,
        index = index,
        startMs = startMs,
        endMs = endMs,
        sourceText = "src-$id",
        translatedText = "vi-$id",
        synthesizedAudioPath = audioPath,
    )

    @Test
    fun `empty clip list uses identity mapping and reports no video edits`() {
        assertEquals(12_000L, TimelineMapper.totalDurationMs(emptyList(), 12_000L))
        assertEquals(3_500L, TimelineMapper.sourceToTimeline(emptyList(), 3_500L))
        val pos = TimelineMapper.timelineToSource(emptyList(), 4_200L)
        assertEquals(MAIN_SOURCE_ID, pos.sourceId)
        assertEquals(4_200L, pos.srcMs)
        assertFalse(TimelineMapper.hasVideoEdits(emptyList(), 12_000L))
        assertFalse(TimelineMapper.hasVideoEdits(listOf(baseClip()), 10_000L))
    }

    @Test
    fun `split across a segment merges contiguous spans without flagging review or clearing TTS`() {
        val clips = listOf(baseClip())
        val segments = listOf(seg("s1", 0, 2_000L, 6_000L))

        val splitRes = EditOps.split(clips, segments, emptyList(), atTimelineMs = 4_000L, leftId = "L", rightId = "R")
        assertEquals(listOf("L", "R"), splitRes.clips.map { it.id })
        assertEquals(1, splitRes.segments.size)
        val mapped = splitRes.segments.first()
        assertEquals(2_000L, mapped.startMs)
        assertEquals(6_000L, mapped.endMs)
        assertFalse(mapped.needsReview)
        assertEquals("/tmp/s1.wav", mapped.synthesizedAudioPath)
    }

    @Test
    fun `delete middle clip removes cut segments and shifts later segments cleanly`() {
        val clips = listOf(
            baseClip(id = "a", srcStartMs = 0L, srcEndMs = 3_000L),
            baseClip(id = "b", srcStartMs = 3_000L, srcEndMs = 6_000L),
            baseClip(id = "c", srcStartMs = 6_000L, srcEndMs = 10_000L),
        )
        val segments = listOf(
            seg("s0", 0, 500L, 2_500L),
            seg("s1", 1, 3_500L, 5_500L),
            seg("s2", 2, 7_000L, 9_000L),
        )

        val deleted = EditOps.deleteClip(clips, segments, emptyList(), clipId = "b")
        assertEquals(listOf("a", "c"), deleted.clips.map { it.id })
        assertEquals(7_000L, TimelineMapper.totalDurationMs(deleted.clips))
        assertEquals(listOf("s0", "s2"), deleted.segments.map { it.id })
        assertEquals(500L, deleted.segments[0].startMs)
        assertEquals(4_000L, deleted.segments[1].startMs)
        assertEquals(6_000L, deleted.segments[1].endMs)
        assertEquals(listOf(0, 1), deleted.segments.map { it.index })
    }

    @Test
    fun `setSpeed rescales segment timing and clears stale synthesized audio`() {
        val clips = listOf(baseClip(srcStartMs = 0L, srcEndMs = 4_000L))
        val segments = listOf(seg("s1", 0, 1_000L, 3_000L))

        val res = EditOps.setSpeed(clips, segments, emptyList(), clipId = "c1", speed = 2.0f)
        assertEquals(2_000L, TimelineMapper.totalDurationMs(res.clips))
        assertEquals(500L, res.segments[0].startMs)
        assertEquals(1_500L, res.segments[0].endMs)
        assertNull(res.segments[0].synthesizedAudioPath)
    }

    @Test
    fun `moveClip and duplicateClip keep segments aligned with distinct originIds`() {
        val clips = listOf(
            baseClip(id = "a", originId = "oa", srcStartMs = 0L, srcEndMs = 4_000L),
            baseClip(id = "b", originId = "ob", srcStartMs = 4_000L, srcEndMs = 10_000L),
        )
        val segments = listOf(
            seg("sA", 0, 1_000L, 2_000L),
            seg("sB", 1, 5_000L, 7_000L),
        )

        val moved = EditOps.moveClip(clips, segments, emptyList(), fromIndex = 0, toIndex = 1)
        assertEquals(listOf("b", "a"), moved.clips.map { it.id })
        assertEquals(listOf("sB", "sA"), moved.segments.map { it.id })
        assertEquals(1_000L, moved.segments[0].startMs)
        assertEquals(7_000L, moved.segments[1].startMs)

        val dup = EditOps.duplicateClip(clips, segments, emptyList(), clipId = "a", newClipId = "a2", newOriginId = "oa2")
        assertEquals(listOf("a", "a2", "b"), dup.clips.map { it.id })
        assertEquals(3, dup.segments.size)
        assertEquals(1_000L, dup.segments[0].startMs)
        assertEquals(5_000L, dup.segments[1].startMs)
        assertEquals(9_000L, dup.segments[2].startMs)
    }

    @Test
    fun `addClip with secondary source preserves existing segments and total duration`() {
        val clips = listOf(baseClip(id = "main1", originId = "om", srcStartMs = 0L, srcEndMs = 5_000L))
        val segments = listOf(seg("s1", 0, 1_000L, 3_000L))
        val extra = baseClip(id = "ext1", originId = "oe", sourceId = "extra_1", srcStartMs = 0L, srcEndMs = 4_000L)

        val added = EditOps.addClip(clips, segments, emptyList(), extra)
        assertEquals(2, added.clips.size)
        assertEquals(9_000L, TimelineMapper.totalDurationMs(added.clips))
        assertEquals(1, added.segments.size)
        assertEquals(1_000L, added.segments[0].startMs)
        assertEquals(3_000L, added.segments[0].endMs)
        assertTrue(TimelineMapper.hasVideoEdits(added.clips, 5_000L))
    }

    @Test
    fun `trimStart and trimEnd enforce minimum clip duration and remap bounds`() {
        val clips = listOf(baseClip(srcStartMs = 0L, srcEndMs = 5_000L))
        val segments = listOf(seg("s1", 0, 2_000L, 4_000L))

        val trimmedStart = EditOps.trimStart(clips, segments, emptyList(), "c1", 1_000L)
        assertEquals(1_000L, trimmedStart.segments[0].startMs)
        assertEquals(3_000L, trimmedStart.segments[0].endMs)

        val overTrim = EditOps.trimEnd(trimmedStart.clips, trimmedStart.segments, emptyList(), "c1", 1_010L, 5_000L)
        assertEquals(1_100L, overTrim.clips[0].srcEndMs)
    }

    @Test
    fun `setFilter, setTransitionIn, and overlay CRUD clamp ranges and preserve sorting`() {
        val clips = listOf(baseClip(srcStartMs = 0L, srcEndMs = 1_200L))
        val filtered = EditOps.setFilter(
            clips = clips,
            segments = emptyList(),
            importedSegments = emptyList(),
            clipId = "c1",
            filter = ClipFilter(FilterPreset.WARM, brightness = 0.9f, contrast = 0.1f, saturation = 5f),
        )
        assertEquals(0.5f, filtered.clips[0].filter.brightness, 0.001f)
        assertEquals(0.5f, filtered.clips[0].filter.contrast, 0.001f)
        assertEquals(2.0f, filtered.clips[0].filter.saturation, 0.001f)

        val transitioned = EditOps.setTransitionIn(
            clips = filtered.clips,
            segments = emptyList(),
            importedSegments = emptyList(),
            clipId = "c1",
            transition = ClipTransition(TransitionKind.SLIDE_LEFT, durationMs = 1_800L),
        )
        // Clamped to half the 1200ms clip duration = 600ms
        assertEquals(600L, transitioned.clips[0].transitionIn.durationMs)
        assertEquals(TransitionKind.SLIDE_LEFT, transitioned.clips[0].transitionIn.kind)

        val ovLater = OverlayItem(id = "ov2", kind = OverlayKind.TEXT, text = "Two", startMs = 2_000L, endMs = 4_000L)
        val ovEarlier = OverlayItem(id = "ov1", kind = OverlayKind.TEXT, text = "One", startMs = 500L, endMs = 1_500L)
        val added = EditOps.addOverlay(EditOps.addOverlay(emptyList(), ovLater), ovEarlier)
        assertEquals(listOf("ov1", "ov2"), added.map { it.id })

        val updated = EditOps.updateOverlay(added, ovEarlier.copy(text = "One edited", startMs = 3_000L, endMs = 5_000L))
        assertEquals(listOf("ov2", "ov1"), updated.map { it.id })
        assertEquals("One edited", updated[1].text)

        val remaining = EditOps.deleteOverlay(updated, "ov2")
        assertEquals(listOf("ov1"), remaining.map { it.id })
    }
}
