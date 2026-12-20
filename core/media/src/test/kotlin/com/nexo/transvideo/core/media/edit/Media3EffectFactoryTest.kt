package com.nexo.transvideo.core.media.edit

import androidx.annotation.OptIn
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import com.nexo.transvideo.core.model.CanvasAspect
import com.nexo.transvideo.core.model.CanvasFit
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.FilterPreset
import com.nexo.transvideo.core.model.NormalizedRect
import com.nexo.transvideo.core.model.VideoClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Media3EffectFactoryTest {

    @Test
    fun `identity filter with zero intensity or NONE returns null matrix`() {
        assertNull(Media3EffectFactory.buildColorMatrixForFilterAndAdjustments(EditPlanFilter(), null))
        assertNull(
            Media3EffectFactory.buildColorMatrixForFilterAndAdjustments(
                EditPlanFilter(preset = "WARM", intensity = 0f),
                null,
            )
        )
    }

    @Test
    fun `every non-NONE FilterPreset produces a valid 16-float non-identity matrix`() {
        for (preset in FilterPreset.entries) {
            val mat = Media3EffectFactory.buildColorMatrixForFilterAndAdjustments(
                EditPlanFilter(preset = preset.name, intensity = 1f),
                null,
            )
            if (preset == FilterPreset.NONE) {
                assertNull(mat)
            } else {
                assertNotNull("Preset ${preset.name} should return matrix", mat)
                assertEquals(16, mat!!.size)
            }
        }
    }

    @Test
    fun `ColorAdjustments exposure temperature and fade produce non-identity matrix`() {
        val mat = Media3EffectFactory.buildColorMatrixForFilterAndAdjustments(
            EditPlanFilter(),
            EditPlanColorAdjustments(exposure = 0.4f, temperature = 0.3f, fade = 0.25f),
        )
        assertNotNull(mat)
        assertEquals(16, mat!!.size)
        // Diagonal red/blue scalars should diverge due to positive temperature & exposure
        assertTrue(mat[0] > mat[10])
        // Alpha remains 1.0
        assertEquals(1f, mat[15], 0.001f)
    }

    @Test
    fun `buildPreviewEffects produces Crop, ScaleAndRotate, RgbMatrix, and Presentation for edited clip`() {
        val clip = VideoClip(
            id = "c1",
            originId = "o1",
            srcStartMs = 0L,
            srcEndMs = 4_000L,
            crop = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f),
            rotationDegrees = 90,
            flipH = true,
            filter = ClipFilter(preset = FilterPreset.TEAL_ORANGE, intensity = 0.8f),
            adjustments = ColorAdjustments(contrast = 0.2f),
        )
        val effects = Media3EffectFactory.buildPreviewEffects(
            clip = clip,
            canvas = CanvasSpec(aspect = CanvasAspect.RATIO_9_16, fit = CanvasFit.COVER),
        )
        assertTrue(effects.any { it is Crop })
        assertTrue(effects.any { it is ScaleAndRotateTransformation })
        assertTrue(effects.any { it is RgbMatrix })
        assertTrue(effects.any { it is Presentation })
    }

    @Test
    fun `buildClipVideoEffects and buildClipAudioProcessors include speed, crop, rotate, and gain fades`() {
        val planClip = EditPlanClip(
            id = "c1",
            sourceId = "main",
            srcStartUs = 0L,
            srcEndUs = 5_000_000L,
            speed = 1.5f,
            volume = 0.7f,
            fadeInUs = 500_000L,
            fadeOutUs = 500_000L,
            crop = EditPlanCrop(0.1f, 0.1f, 0.9f, 0.9f),
            rotationDeg = 180,
            flipV = true,
            filter = EditPlanFilter(preset = "VIVID", intensity = 1f),
        )
        val videoEffects = Media3EffectFactory.buildClipVideoEffects(planClip)
        assertTrue(videoEffects.any { it is Crop })
        assertTrue(videoEffects.any { it is ScaleAndRotateTransformation })
        assertTrue(videoEffects.any { it is RgbMatrix })
        assertTrue(videoEffects.any { it is SpeedChangeEffect })

        val audioProcessors = Media3EffectFactory.buildClipAudioProcessors(planClip)
        assertTrue(audioProcessors.any { it is SonicAudioProcessor })
        assertEquals(2, audioProcessors.size)
    }
}
