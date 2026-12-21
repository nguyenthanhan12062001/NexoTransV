package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.model.AnimPresetKind
import com.nexo.transvideo.core.model.AnimSpec
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.MediaSource
import com.nexo.transvideo.core.model.TransitionKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.feature.dubbing.impl.repository.EditPlanBuilder
import org.junit.Assert.assertEquals
import org.junit.Test

class Batch2EditPlanBuilderTest {

    @Test
    fun `B01 B06 B07 B10 EditPlanBuilder serializes clip transforms, stacked effects, music trim and transition overlap duration`() {
        val c1 = VideoClip(
            id = "c1",
            originId = "o1",
            sourceId = MAIN_SOURCE_ID,
            srcStartMs = 0L,
            srcEndMs = 3_000L,
            posX = 0.35f,
            posY = 0.65f,
            scale = 1.4f,
            transformRotationDeg = 18f,
            opacity = 0.85f,
            animIn = AnimSpec(AnimPresetKind.FADE, 400L),
            animOut = AnimSpec(AnimPresetKind.ZOOM_OUT, 300L),
            animLoop = AnimSpec(AnimPresetKind.PULSE, 1_000L),
            keyframesX = listOf(FloatKeyframe(0L, 0.2f), FloatKeyframe(2_000L, 0.8f)),
            keyframesScale = listOf(FloatKeyframe(0L, 1.0f), FloatKeyframe(2_000L, 1.6f)),
        )
        val c2 = VideoClip(
            id = "c2",
            originId = "o2",
            sourceId = MAIN_SOURCE_ID,
            srcStartMs = 3_000L,
            srcEndMs = 6_000L,
            transitionIn = ClipTransition(TransitionKind.CROSSFADE, durationMs = 600L),
        )
        val project = DubbingProject(
            id = "p_b2",
            title = "Batch 2",
            sourceUriString = "file:///tmp/main.mp4",
            durationMs = 6_000L,
            width = 1280,
            height = 720,
            mediaSources = listOf(MediaSource(MAIN_SOURCE_ID, "file:///tmp/main.mp4", durationMs = 6_000L)),
            videoClips = listOf(c1, c2),
            effectClips = listOf(
                EffectInstance(
                    id = "fx1",
                    effectId = "vhs",
                    startMs = 0L,
                    endMs = 2_000L,
                    intensity = 0.5f,
                    intensityKeyframes = listOf(FloatKeyframe(0L, 0.2f), FloatKeyframe(1_000L, 0.9f)),
                ),
                EffectInstance(id = "fx2", effectId = "glitch_rgb", startMs = 0L, endMs = 2_000L, intensity = 0.8f),
                EffectInstance(id = "fx3", effectId = "rgb_split", startMs = 0L, endMs = 2_000L, intensity = 0.6f),
                EffectInstance(id = "fx4", effectId = "light_bloom", startMs = 0L, endMs = 2_000L, intensity = 0.4f),
            ),
            musicTracks = listOf(
                AudioOverlayTrack(
                    id = "mus1",
                    uriString = "file:///tmp/bgm.mp3",
                    startMs = 500L,
                    durationMs = 3_000L,
                    trimOffsetMs = 12_000L,
                    audioEffect = "ECHO_LIGHT",
                )
            ),
        )

        val plan = EditPlanBuilder.build(project, "/tmp/out.mp4")

        // B06: 3000 + 3000 - 600 crossfade overlap = 5400ms
        assertEquals(5_400_000L, plan.expectedDurationUs)

        // B01
        val planClip1 = plan.clips[0]
        assertEquals(0.35f, planClip1.posX, 0.001f)
        assertEquals(0.65f, planClip1.posY, 0.001f)
        assertEquals(1.4f, planClip1.scale, 0.001f)
        assertEquals(18f, planClip1.transformRotationDeg, 0.001f)
        assertEquals("FADE", planClip1.animIn?.kind)
        assertEquals("ZOOM_OUT", planClip1.animOut?.kind)
        assertEquals("PULSE", planClip1.animLoop?.kind)
        assertEquals(2, planClip1.keyframesX.size)
        assertEquals(2, planClip1.keyframesScale.size)

        // B07
        assertEquals(4, plan.effects.size)
        assertEquals(2, plan.effects[0].intensityKeyframes.size)

        // B10
        assertEquals(12_000_000L, plan.musicTracks.single().trimOffsetUs)
        assertEquals("ECHO_LIGHT", plan.musicTracks.single().audioEffect)
    }
}
