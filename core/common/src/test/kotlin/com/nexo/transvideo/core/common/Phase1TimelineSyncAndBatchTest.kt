package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.TimelineAnchor
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.TransitionKind
import com.nexo.transvideo.core.model.VideoClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1TimelineSyncAndBatchTest {

    private fun clip(
        id: String,
        originId: String = "orig_$id",
        startMs: Long = 0L,
        endMs: Long = 4_000L,
    ) = VideoClip(
        id = id,
        originId = originId,
        sourceId = MAIN_SOURCE_ID,
        srcStartMs = startMs,
        srcEndMs = endMs,
    )

    @Test
    fun `syncDependents keeps anchored overlay and music attached after first clip is deleted`() {
        val c1 = clip("c1", startMs = 0L, endMs = 3_000L)
        val c2 = clip("c2", startMs = 3_000L, endMs = 8_000L).copy(
            transitionIn = ClipTransition(TransitionKind.CROSSFADE, durationMs = 2_000L)
        )
        val overlay = OverlayItem(
            id = "ov1",
            kind = OverlayKind.TEXT,
            text = "Anchored",
            startMs = 4_000L,
            endMs = 6_000L,
            anchor = TimelineAnchor(clipId = "c2", offsetMs = 1_000L),
        )
        val track = AudioOverlayTrack(
            id = "mus1",
            uriString = "/tmp/clip_audio.wav",
            displayName = "Clip2 Audio",
            startMs = 3_000L,
            durationMs = 5_000L,
            anchor = TimelineAnchor(clipId = "c2", offsetMs = 0L),
            sourceClipId = "c2",
        )
        val marker = TimelineMarker(id = "m1", tMs = 7_500L, label = "Late")
        val eff = EffectInstance(id = "fx1", effectId = "shake", startMs = 2_000L, endMs = 7_800L)

        val deleted = EditOps.deleteClip(listOf(c1, c2), emptyList(), emptyList(), "c1")
        val synced = TimelineSyncOps.syncDependents(
            oldClips = listOf(c1, c2),
            newClips = deleted.clips,
            overlays = listOf(overlay),
            musicTracks = listOf(track),
            markers = listOf(marker),
            effectClips = listOf(eff),
        )

        assertEquals(1_000L, synced.overlays.single().startMs)
        assertEquals(3_000L, synced.overlays.single().endMs)
        assertEquals(0L, synced.musicTracks.single().startMs)
        assertEquals(5_000L, synced.markers.single().tMs)
        assertEquals(5_000L, synced.effectClips.single().endMs)
    }

    @Test
    fun `extractAudioFromClip mutes clip and creates anchored AudioOverlayTrack`() {
        val c1 = clip("c1", startMs = 0L, endMs = 2_000L)
        val c2 = clip("c2", startMs = 2_000L, endMs = 5_000L)

        val res = EditOps.extractAudioFromClip(
            listOf(c1, c2),
            emptyList(),
            "c2",
            "/tmp/c2.wav",
            "ext_1",
            true,
            true,
        )

        assertEquals(0f, res.clips[1].volume, 0.001f)
        val track = res.extractedTrack!!
        assertEquals(2_000L, track.startMs)
        assertEquals(3_000L, track.durationMs)
        assertEquals("c2", track.sourceClipId)
        assertEquals(TimelineAnchor(clipId = "c2", offsetMs = 0L), track.anchor)
    }

    @Test
    fun `batch ops mutate selected subset, protect last remaining clip, and update freezeHoldMs and keyframes`() {
        val c1 = clip("c1", startMs = 0L, endMs = 2_000L)
        val c2 = clip("c2", startMs = 2_000L, endMs = 5_000L)
        val c3 = clip("c3", startMs = 5_000L, endMs = 8_000L)
        val segs = listOf(
            DubSegment(id = "s1", index = 0, startMs = 2_500L, endMs = 4_500L, sourceText = "a", translatedText = "b")
        )

        val muted = EditOps.batchSetVolume(listOf(c1, c2, c3), segs, emptyList(), setOf("c1", "c3"), 0f)
        assertEquals(0f, muted.clips[0].volume, 0.001f)
        assertEquals(1f, muted.clips[1].volume, 0.001f)
        assertEquals(0f, muted.clips[2].volume, 0.001f)

        val sped = EditOps.batchSetSpeed(muted.clips, muted.segments, emptyList(), setOf("c1", "c3"), 2.0f)
        assertEquals(1_000L, sped.clips[0].timelineDurationMs)
        assertEquals(3_000L, sped.clips[1].timelineDurationMs)
        assertEquals(1_500L, sped.clips[2].timelineDurationMs)

        val noOpDeleteAll = EditOps.batchDeleteClips(sped.clips, sped.segments, emptyList(), setOf("c1", "c2", "c3"))
        assertEquals(1, noOpDeleteAll.clips.size)

        val delSubset = EditOps.batchDeleteClips(sped.clips, sped.segments, emptyList(), setOf("c1", "c3"))
        assertEquals(listOf("c2"), delSubset.clips.map { it.id })

        val frozen = EditOps.setFreezeHoldMs(delSubset.clips, emptyList(), emptyList(), "c2", 2_500L)
        assertEquals(2_500L, frozen.clips.single().timelineDurationMs)
        val unfrozen = EditOps.setFreezeFrame(frozen.clips, emptyList(), emptyList(), "c2", freeze = false)
        assertEquals(0L, unfrozen.clips.single().freezeHoldMs)
        assertEquals(3_000L, unfrozen.clips.single().timelineDurationMs)

        val kfs = listOf(FloatKeyframe(0L, 1.0f), FloatKeyframe(1_000L, 0.25f))
        val withKf = EditOps.setClipVolumeKeyframes(unfrozen.clips, emptyList(), emptyList(), "c2", kfs)
        assertEquals(kfs, withKf.clips.single().volumeKeyframes)
        assertNull(withKf.clips.single().speedCurve)
        assertTrue(withKf.clips.single().volumeKeyframes.size == 2)
    }
}
