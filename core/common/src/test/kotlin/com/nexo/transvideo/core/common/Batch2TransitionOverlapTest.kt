package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.TimelineAnchor
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.TransitionKind
import com.nexo.transvideo.core.model.VideoClip
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class Batch2TransitionOverlapTest {

    private fun clip(
        id: String,
        originId: String = "orig_$id",
        startMs: Long = 0L,
        endMs: Long = 3_000L,
        transitionIn: ClipTransition = ClipTransition(),
    ) = VideoClip(
        id = id,
        originId = originId,
        sourceId = MAIN_SOURCE_ID,
        srcStartMs = startMs,
        srcEndMs = endMs,
        transitionIn = transitionIn,
    )

    @Test
    fun `B06 TimelineMapper subtracts valid transition overlap from start offsets and total duration`() {
        val c1 = clip("c1", startMs = 0L, endMs = 3_000L)
        val c2 = clip(
            "c2",
            startMs = 3_000L,
            endMs = 6_000L,
            transitionIn = ClipTransition(TransitionKind.CROSSFADE, durationMs = 600L),
        )
        val c3 = clip(
            "c3",
            startMs = 6_000L,
            endMs = 9_000L,
            transitionIn = ClipTransition(TransitionKind.SLIDE_LEFT, durationMs = 500L),
        )

        val offsets = TimelineMapper.clipStartOffsetsMs(listOf(c1, c2, c3))
        assertArrayEquals(longArrayOf(0L, 2_400L, 4_900L), offsets)
        assertEquals(7_900L, TimelineMapper.totalDurationMs(listOf(c1, c2, c3)))

        // First clip transitionIn has no preceding clip to overlap with.
        val firstHasTr = c1.copy(transitionIn = ClipTransition(TransitionKind.CROSSFADE, 500L))
        assertArrayEquals(longArrayOf(0L, 2_400L), TimelineMapper.clipStartOffsetsMs(listOf(firstHasTr, c2)))
        assertEquals(5_400L, TimelineMapper.totalDurationMs(listOf(firstHasTr, c2)))
    }

    @Test
    fun `B06 TimelineMapper caps overlap to half of shorter adjacent clip so transitions never double-overlap`() {
        val shortPrev = clip("c1", startMs = 0L, endMs = 800L)
        val longNext = clip(
            "c2",
            startMs = 800L,
            endMs = 5_800L,
            transitionIn = ClipTransition(TransitionKind.CROSSFADE, durationMs = 1_500L),
        )
        // Outgoing clip is 800ms -> max half = 400ms overlap.
        val offsets = TimelineMapper.clipStartOffsetsMs(listOf(shortPrev, longNext))
        assertArrayEquals(longArrayOf(0L, 400L), offsets)
        assertEquals(5_400L, TimelineMapper.totalDurationMs(listOf(shortPrev, longNext)))
    }

    @Test
    fun `B06 RemapSegments and TimelineSyncOps shift subtitles, overlays, and music when transition overlap is added`() {
        val oldClips = listOf(
            clip("c1", originId = "o1", startMs = 0L, endMs = 3_000L),
            clip("c2", originId = "o2", startMs = 3_000L, endMs = 6_000L),
        )
        val newClips = listOf(
            oldClips[0],
            oldClips[1].copy(transitionIn = ClipTransition(TransitionKind.CROSSFADE, durationMs = 600L)),
        )
        val subInClip2 = DubSegment(
            id = "s2",
            index = 0,
            startMs = 3_500L,
            endMs = 4_500L,
            sourceText = "Hello",
            translatedText = "Xin chao",
        )
        val remapped = RemapSegments.remapSegments(oldClips, newClips, listOf(subInClip2))
        assertEquals(1, remapped.size)
        assertEquals(2_900L, remapped[0].startMs)
        assertEquals(3_900L, remapped[0].endMs)

        val ov = OverlayItem(
            id = "ov2",
            kind = OverlayKind.TEXT,
            text = "Title",
            startMs = 3_200L,
            endMs = 4_200L,
            anchor = TimelineAnchor("c2", 200L),
        )
        val mus = AudioOverlayTrack(
            id = "m2",
            uriString = "/tmp/m.wav",
            startMs = 3_000L,
            durationMs = 2_000L,
            anchor = TimelineAnchor("c2", 0L),
        )
        val synced = TimelineSyncOps.syncDependents(
            oldClips = oldClips,
            newClips = newClips,
            overlays = listOf(ov),
            musicTracks = listOf(mus),
            markers = listOf(TimelineMarker("mk", 5_800L, "End")),
            effectClips = listOf(EffectInstance("fx", "glitch_rgb", 2_000L, 6_000L)),
        )
        assertEquals(2_600L, synced.overlays.single().startMs)
        assertEquals(2_400L, synced.musicTracks.single().startMs)
        assertEquals(5_400L, synced.markers.single().tMs)
        assertEquals(5_400L, synced.effectClips.single().endMs)
    }

    @Test
    fun `B06 TimelineMapper timelineToSource and sourceToTimeline remain consistent across overlap`() {
        val c1 = clip("c1", originId = "o1", startMs = 0L, endMs = 3_000L)
        val c2 = clip(
            "c2",
            originId = "o2",
            startMs = 3_000L,
            endMs = 6_000L,
            transitionIn = ClipTransition(TransitionKind.CROSSFADE, durationMs = 600L),
        )
        val clips = listOf(c1, c2)

        assertEquals(2_900L, TimelineMapper.sourceToTimeline(clips, 3_500L))
        val mapped = TimelineMapper.timelineToSource(clips, 2_900L)
        assertEquals("c2", mapped.clipId)
        assertEquals(3_500L, mapped.srcMs)
    }
}
