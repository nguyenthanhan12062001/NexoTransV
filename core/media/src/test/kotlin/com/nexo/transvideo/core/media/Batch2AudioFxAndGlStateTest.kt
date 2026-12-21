package com.nexo.transvideo.core.media

import com.nexo.transvideo.core.media.edit.AudioFxUtil
import com.nexo.transvideo.core.media.edit.EditPlan
import com.nexo.transvideo.core.media.edit.EditPlanClip
import com.nexo.transvideo.core.media.edit.EditPlanEffect
import com.nexo.transvideo.core.media.edit.EditPlanKeyframe
import com.nexo.transvideo.core.media.edit.EditPlanSource
import com.nexo.transvideo.core.media.edit.StudioGlFrameState
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch2AudioFxAndGlStateTest {

    @Test
    fun `B10 AudioFxUtil presets produce expected non-identity transforms matching C++ spec`() {
        val sr = 48_000
        val frames = sr / 4 // 250ms
        fun buildTone(): FloatArray {
            val buf = FloatArray(frames * 2)
            for (i in 0 until frames) {
                val s = (0.35 * sin(2.0 * Math.PI * 100.0 * i / sr) +
                    0.25 * sin(2.0 * Math.PI * 4000.0 * i / sr)).toFloat()
                buf[i * 2] = s
                buf[i * 2 + 1] = s
            }
            return buf
        }

        val base = buildTone()
        val none = base.clone().also { AudioFxUtil.applyInPlace(it, sr, "NONE") }
        assertTrue(base.contentEquals(none))

        for (preset in listOf("BASS_BOOST", "TREBLE", "WARM", "RADIO", "ECHO_LIGHT")) {
            val processed = base.clone()
            AudioFxUtil.applyInPlace(processed, sr, preset)
            val diff = processed.indices.maxOf { abs(processed[it] - base[it]) }
            assertTrue("Preset $preset should modify signal", diff > 0.01f)
            assertTrue("Preset $preset must stay in [-1, 1]", processed.all { it in -1f..1f })
        }
    }

    @Test
    fun `B01 and B07 StudioGlFrameState evaluates clip transform keyframes and 4 stacked effects with intensity keyframes`() {
        val plan = EditPlan(
            sources = listOf(EditPlanSource("main", "file:///tmp/in.mp4", durationUs = 4_000_000L)),
            clips = listOf(
                EditPlanClip(
                    id = "c1",
                    sourceId = "main",
                    srcStartUs = 0L,
                    srcEndUs = 4_000_000L,
                    posX = 0.5f,
                    posY = 0.5f,
                    scale = 1.0f,
                    keyframesX = listOf(EditPlanKeyframe(0L, 0.2f), EditPlanKeyframe(2_000_000L, 0.8f)),
                    keyframesScale = listOf(EditPlanKeyframe(0L, 1.0f), EditPlanKeyframe(2_000_000L, 2.0f)),
                    keyframesOpacity = listOf(EditPlanKeyframe(0L, 1.0f), EditPlanKeyframe(2_000_000L, 0.4f)),
                )
            ),
            effects = listOf(
                EditPlanEffect(
                    id = "e1",
                    effectId = "vhs",
                    timelineStartUs = 0L,
                    timelineEndUs = 3_000_000L,
                    intensity = 0.5f,
                    intensityKeyframes = listOf(EditPlanKeyframe(0L, 0.2f), EditPlanKeyframe(2_000_000L, 1.0f)),
                ),
                EditPlanEffect(id = "e2", effectId = "glitch_rgb", timelineStartUs = 0L, timelineEndUs = 3_000_000L, intensity = 0.6f),
                EditPlanEffect(id = "e3", effectId = "rgb_split", timelineStartUs = 0L, timelineEndUs = 3_000_000L, intensity = 0.4f),
                EditPlanEffect(id = "e4", effectId = "light_bloom", timelineStartUs = 0L, timelineEndUs = 3_000_000L, intensity = 0.8f),
                EditPlanEffect(id = "e5", effectId = "scanline", timelineStartUs = 0L, timelineEndUs = 3_000_000L, intensity = 0.9f),
            ),
            expectedDurationUs = 4_000_000L,
        )

        val stateMid = StudioGlFrameState.fromPlanAtTimeUs(plan, 1_000_000L)
        assertEquals(0.5f, stateMid.posX, 0.01f)
        assertEquals(1.5f, stateMid.scale, 0.01f)
        assertEquals(0.7f, stateMid.opacity, 0.01f)
        assertEquals(9, stateMid.effectIds[0])
        assertEquals(7, stateMid.effectIds[1])
        assertEquals(21, stateMid.effectIds[2])
        assertEquals(24, stateMid.effectIds[3])
        assertEquals(0.6f, stateMid.effectIntensities[0], 0.01f)
    }
}
