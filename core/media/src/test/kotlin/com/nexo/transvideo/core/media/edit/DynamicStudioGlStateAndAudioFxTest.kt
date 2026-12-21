package com.nexo.transvideo.core.media.edit

import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EasingSpec
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.VideoClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DynamicStudioGlStateAndAudioFxTest {

    @Test
    fun all25EffectsHaveUniqueNonZeroShaderIndices() {
        val ids = listOf(
            "blur_gaussian", "blur_radial", "vignette", "sharpen", "zoom_pulse",
            "camera_shake", "glitch_rgb", "scanline", "vhs", "film_grain",
            "sepia_old", "duotone", "light_leak", "flash_white", "neon_glow",
            "pixelate", "mirror_split", "kaleidoscope", "wave_distort", "chromatic",
            "rgb_split", "motion_blur", "noise_static", "light_bloom", "fisheye_distort",
        )
        val indices = ids.map { StudioGlFrameState.effectIdToIndex(it) }
        assertTrue(indices.all { it in 1..25 })
        assertEquals(25, indices.toSet().size)
    }

    @Test
    fun stackedEffectsExcludeDisabledCapAtFourAndRespectHoldKeyframes() {
        val clip = VideoClip(
            id = "c1",
            originId = "orig_c1",
            sourceId = MAIN_SOURCE_ID,
            srcStartMs = 0L,
            srcEndMs = 10_000L,
        )
        val effects = listOf(
            EffectInstance(id = "e0", effectId = "vhs", startMs = 0L, endMs = 10_000L, intensity = 0.9f, enabled = false),
            EffectInstance(
                id = "e1",
                effectId = "rgb_split",
                startMs = 0L,
                endMs = 10_000L,
                intensity = 0.5f,
                intensityKeyframes = listOf(
                    FloatKeyframe(0L, 0.2f, EasingSpec(EasingKind.HOLD)),
                    FloatKeyframe(2_000L, 0.9f, EasingSpec(EasingKind.HOLD)),
                ),
            ),
            EffectInstance(id = "e2", effectId = "motion_blur", startMs = 0L, endMs = 10_000L, intensity = 0.4f),
            EffectInstance(id = "e3", effectId = "noise_static", startMs = 0L, endMs = 10_000L, intensity = 0.3f),
            EffectInstance(id = "e4", effectId = "light_bloom", startMs = 0L, endMs = 10_000L, intensity = 0.6f),
            EffectInstance(id = "e5", effectId = "fisheye_distort", startMs = 0L, endMs = 10_000L, intensity = 0.8f),
        )
        val stateAt1s = StudioGlFrameState.fromClipAndEffects(clip, 0L, effects, timelineMs = 1_000L)
        assertEquals(21, stateAt1s.effectIds[0]) // rgb_split (disabled e0 skipped)
        assertEquals(0.2f, stateAt1s.effectIntensities[0], 0.001f) // HOLD before 2s
        assertEquals(22, stateAt1s.effectIds[1]) // motion_blur
        assertEquals(23, stateAt1s.effectIds[2]) // noise_static
        assertEquals(24, stateAt1s.effectIds[3]) // light_bloom (5th active dropped cleanly at slot cap 4)

        val stateAt2s = StudioGlFrameState.fromClipAndEffects(clip, 0L, effects, timelineMs = 2_000L)
        assertEquals(0.9f, stateAt2s.effectIntensities[0], 0.001f) // HOLD jumps at 2s
    }

    @Test
    fun fromPlanAtTimeUsEvaluatesKeyframedTransformAndStackedEffects() {
        val plan = EditPlan(
            canvas = EditPlanCanvas(width = 1080, height = 1920),
            clips = listOf(
                EditPlanClip(
                    id = "c1",
                    sourceId = "main",
                    srcStartUs = 0L,
                    srcEndUs = 5_000_000L,
                    keyframesScale = listOf(
                        EditPlanKeyframe(tUs = 0L, value = 1.0f, easing = "LINEAR"),
                        EditPlanKeyframe(tUs = 2_000_000L, value = 2.0f, easing = "LINEAR"),
                    ),
                ),
            ),
            effects = listOf(
                EditPlanEffect(
                    id = "fx1",
                    effectId = "fisheye_distort",
                    timelineStartUs = 0L,
                    timelineEndUs = 5_000_000L,
                    intensity = 0.7f,
                    enabled = true,
                ),
            ),
        )
        val st = StudioGlFrameState.fromPlanAtTimeUs(plan, timelineUs = 1_000_000L)
        assertEquals(1.5f, st.scale, 0.01f)
        assertEquals(25, st.effectIds[0])
        assertEquals(0.7f, st.effectIntensities[0], 0.001f)
    }

    @Test
    fun audioFxPresetsModifySignalAndStayClamped() {
        val orig = FloatArray(16_000) { i -> kotlin.math.sin(i * 0.1).toFloat() * 0.5f }
        for ((preset, _) in AudioFxUtil.PRESETS) {
            val buf = orig.copyOf()
            AudioFxUtil.applyInPlace(buf, sampleRate = 16_000, preset = preset)
            assertTrue("Preset $preset out of range", buf.all { it in -1f..1f && !it.isNaN() })
            if (preset != "NONE") {
                val diff = buf.indices.maxOf { abs(buf[it] - orig[it]) }
                assertTrue("Preset $preset had no effect", diff > 0.01f)
            }
        }
    }
}
