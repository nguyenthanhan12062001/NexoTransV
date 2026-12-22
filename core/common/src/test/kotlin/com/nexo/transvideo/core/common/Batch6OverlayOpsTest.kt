package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.BlendModeKind
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.VideoClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch6OverlayOpsTest {

    @Test
    fun `trimOverlay scales PIP_VIDEO source bounds by speed and respects maxSourceDurationMs`() {
        val pip = OverlayItem(
            id = "pip1",
            kind = OverlayKind.PIP_VIDEO,
            sourceId = "src_pip",
            srcStartMs = 1_000L,
            srcEndMs = 5_000L,
            startMs = 2_000L,
            endMs = 4_000L,
            speed = 2.0f,
        )

        // Trim start right by 500ms and extend end to 4500ms -> srcStart=2000, rawSrcEnd=6000 clamped to maxSourceDurationMs=5500 -> end=4250
        val trimmed = EditOps.trimOverlay(
            overlays = listOf(pip),
            overlayId = "pip1",
            newStartMs = 2_500L,
            newEndMs = 4_500L,
            maxTimelineMs = 20_000L,
            maxSourceDurationMs = 5_500L,
        ).single()
        assertEquals(2_500L, trimmed.startMs)
        assertEquals(2_000L, trimmed.srcStartMs)
        assertEquals(5_500L, trimmed.srcEndMs)
        assertEquals(2_500L + 1_750L, trimmed.endMs)

        // Extending start left past srcStartMs=1000ms (@ 2.0x speed = max 500ms timeline lead) is clamped at 1500ms
        val extended = EditOps.trimOverlay(
            overlays = listOf(pip),
            overlayId = "pip1",
            newStartMs = 0L,
            newEndMs = 4_000L,
            maxTimelineMs = 20_000L,
            maxSourceDurationMs = 10_000L,
        ).single()
        assertEquals(1_500L, extended.startMs)
        assertEquals(0L, extended.srcStartMs)
    }

    @Test
    fun `splitOverlay slices timeline, PIP source range, and keyframes cleanly`() {
        val pip = OverlayItem(
            id = "pip1",
            kind = OverlayKind.PIP_VIDEO,
            sourceId = "src_pip",
            srcStartMs = 1_000L,
            srcEndMs = 7_000L,
            startMs = 1_000L,
            endMs = 5_000L,
            speed = 1.5f,
            keyframesOpacity = listOf(FloatKeyframe(tMs = 500L, value = 0.4f), FloatKeyframe(tMs = 3_500L, value = 1.0f)),
        )
        val split = EditOps.splitOverlay(listOf(pip), "pip1", atTimelineMs = 3_000L, rightId = "pip_r")
        assertEquals(2, split.size)
        val left = split[0]
        val right = split[1]
        assertEquals("pip1", left.id)
        assertEquals("pip_r", right.id)
        assertEquals(1_000L, left.startMs)
        assertEquals(3_000L, left.endMs)
        assertEquals(3_000L, right.startMs)
        assertEquals(5_000L, right.endMs)
        assertEquals(1_000L, left.srcStartMs)
        assertEquals(4_000L, left.srcEndMs)
        assertEquals(4_000L, right.srcStartMs)
        assertEquals(7_000L, right.srcEndMs)
        assertTrue(left.keyframesOpacity.all { it.tMs in 0L..2_000L })
        assertTrue(right.keyframesOpacity.all { it.tMs in 0L..2_000L })
    }

    @Test
    fun `bringOverlayForward and sendOverlayBackward swap and normalize zIndex`() {
        val a = OverlayItem(id = "a", kind = OverlayKind.BITMAP, startMs = 0L, endMs = 3_000L, zIndex = 0)
        val b = OverlayItem(id = "b", kind = OverlayKind.PIP_VIDEO, startMs = 500L, endMs = 4_000L, zIndex = 5)
        val c = OverlayItem(id = "c", kind = OverlayKind.ADJUSTMENT, startMs = 0L, endMs = 5_000L, zIndex = 9)

        val forwarded = EditOps.bringOverlayForward(listOf(a, b, c), "a")
        val byId1 = forwarded.associateBy { it.id }
        assertEquals(0, byId1.getValue("b").zIndex)
        assertEquals(1, byId1.getValue("a").zIndex)
        assertEquals(2, byId1.getValue("c").zIndex)

        val backwarded = EditOps.sendOverlayBackward(forwarded, "c")
        val byId2 = backwarded.associateBy { it.id }
        assertEquals(0, byId2.getValue("b").zIndex)
        assertEquals(1, byId2.getValue("c").zIndex)
        assertEquals(2, byId2.getValue("a").zIndex)
    }

    @Test
    fun `demoteClipToOverlay and promoteOverlayToMainTrack convert cleanly with min-2-clip guard`() {
        val c1 = VideoClip(id = "c1", originId = "o1", sourceId = "main", srcStartMs = 0L, srcEndMs = 4_000L)
        val c2 = VideoClip(
            id = "c2",
            originId = "o2",
            sourceId = "sec",
            srcStartMs = 1_000L,
            srcEndMs = 5_000L,
            speed = 2.0f,
            volume = 0.7f,
            blendMode = BlendModeKind.SCREEN,
            adjustments = ColorAdjustments(contrast = 0.25f),
        )
        val segs = listOf(DubSegment(id = "s1", index = 0, startMs = 0L, endMs = 2_000L, sourceText = "Hi", translatedText = "Xin chào"))

        // Guard: refuses when only 1 clip exists
        val blocked = EditOps.demoteClipToOverlay(listOf(c1), segs, emptyList(), emptyList(), "c1", isImageSource = false)
        assertNull(blocked.createdId)
        assertEquals(1, blocked.edit.clips.size)

        // Demote c2 -> PIP_VIDEO overlay at 4000..6000ms
        val demoted = EditOps.demoteClipToOverlay(
            clips = listOf(c1, c2),
            segments = segs,
            importedSegments = emptyList(),
            overlays = emptyList(),
            clipId = "c2",
            isImageSource = false,
            newOverlayId = "ov_demoted",
        )
        assertEquals("ov_demoted", demoted.createdId)
        assertEquals(1, demoted.edit.clips.size)
        val pip = demoted.overlays.single()
        assertEquals(OverlayKind.PIP_VIDEO, pip.kind)
        assertEquals("sec", pip.sourceId)
        assertEquals(2.0f, pip.speed, 0.001f)
        assertEquals(BlendModeKind.SCREEN, pip.blendMode)
        assertNotNull(pip.adjustments)

        // Promote back -> new main clip
        val promoted = EditOps.promoteOverlayToMainTrack(
            clips = demoted.edit.clips,
            segments = demoted.edit.segments,
            importedSegments = emptyList(),
            overlays = demoted.overlays,
            overlayId = "ov_demoted",
            newClipId = "c2_back",
            newOriginId = "o2_back",
        )
        assertEquals("c2_back", promoted.createdId)
        assertTrue(promoted.overlays.isEmpty())
        assertEquals(2, promoted.edit.clips.size)
        val restored = promoted.edit.clips.first { it.id == "c2_back" }
        assertEquals("sec", restored.sourceId)
        assertEquals(2.0f, restored.speed, 0.001f)
        assertEquals(0.7f, restored.volume, 0.001f)
        assertEquals(BlendModeKind.SCREEN, restored.blendMode)
        assertEquals(0.25f, restored.adjustments?.contrast ?: 0f, 0.001f)
    }

    @Test
    fun `duplicateClipAsOverlay works on single-clip project and anchors PIP below main track`() {
        val c1 = VideoClip(
            id = "c1",
            originId = "o1",
            sourceId = "main",
            srcStartMs = 500L,
            srcEndMs = 4_500L,
            speed = 2.0f,
            volume = 0.8f,
            posX = 0.45f,
            posY = 0.55f,
            scale = 1.2f,
            transformRotationDeg = 15f,
        )
        val (overlays, createdId) = EditOps.duplicateClipAsOverlay(
            clips = listOf(c1),
            overlays = emptyList(),
            clipId = "c1",
            isImageSource = false,
            newOverlayId = "ov_dup",
        )
        assertEquals("ov_dup", createdId)
        val pip = overlays.single()
        assertEquals(OverlayKind.PIP_VIDEO, pip.kind)
        assertEquals(0L, pip.startMs)
        assertEquals(2_000L, pip.endMs)
        assertEquals(500L, pip.srcStartMs)
        assertEquals(4_500L, pip.srcEndMs)
        assertEquals(2.0f, pip.speed, 0.001f)
        assertEquals(0.45f, pip.x, 0.001f)
        assertEquals(0.55f, pip.y, 0.001f)
        assertEquals(1.2f, pip.scale, 0.001f)
        assertEquals(15f, pip.rotationDegrees, 0.001f)
        assertEquals("c1", pip.anchor?.clipId)
        assertEquals(0L, pip.anchor?.offsetMs)
    }

    @Test
    fun `autoAlignOverlayToMainClip aligns timeline bounds, spatial frame, source bounds, and keeps anchor synced`() {
        val c1 = VideoClip(id = "c1", originId = "o1", sourceId = "main", srcStartMs = 0L, srcEndMs = 2_000L)
        val c2 = VideoClip(
            id = "c2",
            originId = "o2",
            sourceId = "main2",
            srcStartMs = 0L,
            srcEndMs = 4_000L,
            posX = 0.6f,
            posY = 0.4f,
            scale = 1.0f,
            transformRotationDeg = 10f,
        )
        val unalignedPip = OverlayItem(
            id = "pip_a",
            kind = OverlayKind.PIP_VIDEO,
            sourceId = "pip_src",
            srcStartMs = 500L,
            srcEndMs = 2_500L,
            startMs = 2_400L,
            endMs = 3_600L,
            x = 0.25f,
            y = 0.75f,
            scale = 0.5f,
            rotationDegrees = 45f,
            speed = 1.0f,
        )

        // Align when source video has plenty of duration (10s) -> matches c2 [2000..6000ms] & transform
        val aligned = EditOps.autoAlignOverlayToMainClip(
            clips = listOf(c1, c2),
            overlays = listOf(unalignedPip),
            overlayId = "pip_a",
            maxSourceDurationMs = 10_000L,
        ).single()
        assertEquals(2_000L, aligned.startMs)
        assertEquals(6_000L, aligned.endMs)
        assertEquals(500L, aligned.srcStartMs)
        assertEquals(4_500L, aligned.srcEndMs)
        assertEquals(0.6f, aligned.x, 0.001f)
        assertEquals(0.4f, aligned.y, 0.001f)
        assertEquals(1.0f, aligned.scale, 0.001f)
        assertEquals(10f, aligned.rotationDegrees, 0.001f)
        assertEquals("c2", aligned.anchor?.clipId)

        // When c1 expands by 1s, TimelineSyncOps keeps aligned PIP anchored cleanly to c2's new start (3000ms)
        val expandedC1 = c1.copy(srcEndMs = 3_000L)
        val synced = TimelineSyncOps.syncDependents(
            oldClips = listOf(c1, c2),
            newClips = listOf(expandedC1, c2),
            overlays = listOf(aligned),
            musicTracks = emptyList(),
            markers = emptyList(),
            effectClips = emptyList(),
        )
        assertEquals(3_000L, synced.overlays.single().startMs)
        assertEquals(7_000L, synced.overlays.single().endMs)

        // If source video max duration is only 2.5s (shorter than 4s clip), align caps duration to 2.5s
        val capped = EditOps.autoAlignOverlayToMainClip(
            clips = listOf(c1, c2),
            overlays = listOf(unalignedPip),
            overlayId = "pip_a",
            maxSourceDurationMs = 2_500L,
        ).single()
        assertEquals(2_000L, capped.startMs)
        assertEquals(4_500L, capped.endMs)
        assertEquals(0L, capped.srcStartMs)
        assertEquals(2_500L, capped.srcEndMs)
    }
}
