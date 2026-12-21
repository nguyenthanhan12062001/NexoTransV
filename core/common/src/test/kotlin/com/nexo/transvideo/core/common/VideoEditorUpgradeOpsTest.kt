package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.BuiltInEditCatalog
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EasingSpec
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.VideoClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoEditorUpgradeOpsTest {

    private fun sampleClip(
        id: String = "c1",
        startMs: Long = 0L,
        endMs: Long = 5_000L,
    ) = VideoClip(
        id = id,
        originId = "orig_$id",
        sourceId = MAIN_SOURCE_ID,
        srcStartMs = startMs,
        srcEndMs = endMs,
    )

    @Test
    fun duplicateClip_autoSeekPointsToNewCopyStart() {
        val clips = listOf(sampleClip("c1", 0L, 4_000L), sampleClip("c2", 4_000L, 7_000L))
        val after = EditOps.duplicateClip(clips, emptyList(), emptyList(), "c1", newClipId = "c1_dup").clips
        assertEquals(3, after.size)
        val dupIndex = after.indexOfFirst { it.id == "c1_dup" }
        assertEquals(1, dupIndex)
        assertEquals(4_000L, TimelineMapper.clipStartMs(after, dupIndex))
    }

    @Test
    fun animationEval_holdEasingIsSteppedDiscrete() {
        val kfs = listOf(
            FloatKeyframe(tMs = 0L, value = 1.0f, easing = EasingSpec(EasingKind.HOLD)),
            FloatKeyframe(tMs = 1_000L, value = 2.0f, easing = EasingSpec(EasingKind.HOLD)),
        )
        assertEquals(1.0f, AnimationEval.evalFloat(0f, kfs, 0L), 0.001f)
        assertEquals(1.0f, AnimationEval.evalFloat(0f, kfs, 999L), 0.001f)
        assertEquals(2.0f, AnimationEval.evalFloat(0f, kfs, 1_000L), 0.001f)
    }

    @Test
    fun keyframeMoveAndEasingUpdateWorkCleanly() {
        val kfs = listOf(
            FloatKeyframe(tMs = 0L, value = 0.2f),
            FloatKeyframe(tMs = 1_000L, value = 0.8f),
        )
        val moved = EditOps.moveFloatKeyframe(kfs, oldMs = 1_000L, newMs = 2_400L, maxMs = 5_000L)
        assertEquals(2_400L, moved.last().tMs)

        val stepped = EditOps.setFloatKeyframeEasing(moved, atMs = 0L, easing = EasingSpec(EasingKind.HOLD))
        assertEquals(EasingKind.HOLD, stepped.first().easing.kind)
    }

    @Test
    fun clipTransformClampsBoundsProperly() {
        val updated = EditOps.setClipTransform(
            listOf(sampleClip()),
            emptyList(),
            emptyList(),
            "c1",
            posX = 9f,
            posY = -3f,
            scale = 12f,
            transformRotationDeg = 370f,
        ).clips
        val clip = updated.first()
        assertEquals(1.5f, clip.posX, 0.001f)
        assertEquals(-0.5f, clip.posY, 0.001f)
        assertEquals(5f, clip.scale, 0.001f)
        assertEquals(10f, clip.transformRotationDeg, 0.001f)
    }

    @Test
    fun effectCatalogHas25EffectsAndCrudOpsWork() {
        assertEquals(25, BuiltInEditCatalog.videoEffects.size)
        val ids = BuiltInEditCatalog.videoEffects.map { it.first }.toSet()
        assertTrue(ids.containsAll(listOf("rgb_split", "motion_blur", "noise_static", "light_bloom", "fisheye_distort")))

        val initial = listOf(
            EffectInstance(id = "fx1", effectId = "vhs", startMs = 0L, endMs = 4_000L, intensity = 0.7f, speed = 1f),
        )
        val toggled = EditOps.toggleEffectEnabled(initial, "fx1")
        assertFalse(toggled.first().enabled)

        val replaced = EditOps.replaceEffectClip(toggled, "fx1", "rgb_split")
        assertEquals("rgb_split", replaced.first().effectId)

        val keyed = EditOps.toggleEffectIntensityKeyframe(replaced, "fx1", playheadMs = 1_500L, easing = EasingSpec(EasingKind.HOLD))
        assertEquals(1, keyed.first().intensityKeyframes.size)
        assertEquals(EasingKind.HOLD, keyed.first().intensityKeyframes.first().easing.kind)
    }

    @Test
    fun splitMoveAndTrimAudioTrackPreserveOffsets() {
        val tracks = listOf(
            AudioOverlayTrack(
                id = "a1",
                uriString = "content://audio/1",
                displayName = "Extracted",
                startMs = 1_000L,
                durationMs = 4_000L,
                sourceDurationMs = 5_000L,
                trimOffsetMs = 0L,
            ),
        )
        val split = EditOps.splitAudioTrack(tracks, "a1", atTimelineMs = 2_500L, rightId = "a2")
        assertEquals(2, split.size)
        assertEquals(1_500L, split[0].durationMs)
        assertEquals(2_500L, split[1].startMs)
        assertEquals(2_500L, split[1].durationMs)
        assertEquals(1_500L, split[1].trimOffsetMs)

        val moved = EditOps.moveAudioTrack(split, "a2", newStartMs = 3_200L)
        assertEquals(3_200L, moved[1].startMs)

        val trimmed = EditOps.trimAudioTrackEnd(moved, "a2", newDurationMs = 10_000L)
        assertEquals(3_500L, trimmed[1].durationMs) // clamped to sourceDurationMs - trimOffsetMs
    }
}
