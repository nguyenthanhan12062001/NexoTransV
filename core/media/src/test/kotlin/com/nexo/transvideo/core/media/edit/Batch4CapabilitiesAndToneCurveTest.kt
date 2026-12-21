package com.nexo.transvideo.core.media.edit

import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.ColorWheelValue
import com.nexo.transvideo.core.model.ColorWheels
import com.nexo.transvideo.core.model.ToneCurves
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch4CapabilitiesAndToneCurveTest {

    private fun basePlan(
        isHdr: Boolean = false,
        container: String = "MP4",
        clips: List<EditPlanClip> = listOf(
            EditPlanClip(id = "c1", sourceId = "s1", srcStartUs = 0L, srcEndUs = 2_000_000L),
        ),
        overlays: List<EditPlanOverlay> = emptyList(),
    ): EditPlan = EditPlan(
        sources = listOf(EditPlanSource(id = "s1", uriString = "file:///tmp/a.mp4", durationUs = 2_000_000L, isHdr = isHdr)),
        clips = clips,
        overlays = overlays,
        video = EditPlanVideo(outputMp4Path = "/tmp/out.mp4", container = container),
    )

    @Test
    fun `simple plan on native route reports no warnings`() {
        val report = EditEngineCapabilities.assess(plan = basePlan(), sdkInt = 34, nativeAvailable = true)
        assertEquals(EditEngineKind.NATIVE, report.engine)
        assertTrue(report.supportsNativeTransitions)
        assertTrue(report.supportsReverse)
        assertTrue(report.supportsCubeLut3d)
        assertTrue(report.supportsMovContainer)
        assertTrue(report.supportsAdjustmentLayer)
        assertTrue(report.supportsPipVideoLayer)
        assertFalse(report.supportsOpticalFlowSlowMo)
        assertFalse(report.hasWarnings)
    }

    @Test
    fun `media3 fallback warns on transitions reverse lut and mov container`() {
        val plan = basePlan(
            container = "MOV",
            clips = listOf(
                EditPlanClip(
                    id = "c1",
                    sourceId = "s1",
                    srcStartUs = 0L,
                    srcEndUs = 2_000_000L,
                    reversed = true,
                    transitionIn = EditPlanTransition(kind = "CROSS_DISSOLVE", durationUs = 500_000L),
                    adjustments = EditPlanColorAdjustments(lutPath = "/tmp/film.cube", lutSize = 32),
                ),
            ),
        )
        val report = EditEngineCapabilities.assess(plan = plan, sdkInt = 34, nativeAvailable = false)
        val codes = report.warnings.map { it.code }.toSet()
        assertEquals(EditEngineKind.MEDIA3_FALLBACK, report.engine)
        assertTrue(CapabilityWarningCode.MEDIA3_FALLBACK_NO_TRANSITIONS in codes)
        assertTrue(CapabilityWarningCode.MEDIA3_FALLBACK_NO_REVERSE in codes)
        assertTrue(CapabilityWarningCode.MEDIA3_FALLBACK_NO_LUT_3D in codes)
        assertTrue(CapabilityWarningCode.MEDIA3_FALLBACK_NO_MOV_CONTAINER in codes)
    }

    @Test
    fun `hdr plan selects media3 fallback even when native library is loaded`() {
        val plan = basePlan(
            isHdr = true,
            clips = listOf(
                EditPlanClip(id = "c1", sourceId = "s1", srcStartUs = 0L, srcEndUs = 2_000_000L, reversed = true),
            ),
        )
        val report = EditEngineCapabilities.assess(plan = plan, sdkInt = 34, nativeAvailable = true)
        assertEquals(EditEngineKind.MEDIA3_FALLBACK, report.engine)
        assertTrue(report.warnings.any { it.code == CapabilityWarningCode.MEDIA3_FALLBACK_NO_REVERSE })
    }

    @Test
    fun `native engine handles adjustment and pip overlays while warning on optical flow slowmo and fallback`() {
        val plan = basePlan(
            clips = listOf(
                EditPlanClip(id = "c1", sourceId = "s1", srcStartUs = 0L, srcEndUs = 2_000_000L, smoothSlowMo = true),
            ),
            overlays = listOf(
                EditPlanOverlay(id = "o1", kind = "ADJUSTMENT", content = "", timelineStartUs = 0L, timelineEndUs = 1_000_000L),
                EditPlanOverlay(id = "o2", kind = "PIP_VIDEO", content = "", timelineStartUs = 0L, timelineEndUs = 1_000_000L),
            ),
        )
        val nativeReport = EditEngineCapabilities.assess(plan = plan, sdkInt = 34, nativeAvailable = true)
        val nativeCodes = nativeReport.warnings.map { it.code }.toSet()
        assertEquals(EditEngineKind.NATIVE, nativeReport.engine)
        assertFalse(CapabilityWarningCode.UNSUPPORTED_ADJUSTMENT_LAYER in nativeCodes)
        assertFalse(CapabilityWarningCode.UNSUPPORTED_PIP_VIDEO_LAYER in nativeCodes)
        assertTrue(CapabilityWarningCode.UNSUPPORTED_OPTICAL_FLOW_SLOWMO in nativeCodes)

        val fallbackReport = EditEngineCapabilities.assess(plan = plan, sdkInt = 34, nativeAvailable = false)
        val fallbackCodes = fallbackReport.warnings.map { it.code }.toSet()
        assertTrue(CapabilityWarningCode.UNSUPPORTED_ADJUSTMENT_LAYER in fallbackCodes)
        assertTrue(CapabilityWarningCode.UNSUPPORTED_PIP_VIDEO_LAYER in fallbackCodes)
    }

    @Test
    fun `tone curve lut detects identity and bakes expected rgba ramp`() {
        val identity = EditPlanToneCurves()
        assertTrue(ToneCurveLut.isIdentity(null))
        assertTrue(ToneCurveLut.isIdentity(identity))

        val idBytes = ToneCurveLut.buildRgbaBytes(identity)
        assertEquals(ToneCurveLut.RGBA_BYTES, idBytes.size)
        assertEquals(0, idBytes[0].toInt() and 0xFF)
        assertEquals(128, idBytes[128 * 4].toInt() and 0xFF)
        assertEquals(255, idBytes[255 * 4].toInt() and 0xFF)
        assertEquals(255, idBytes[128 * 4 + 3].toInt() and 0xFF)

        val custom = EditPlanToneCurves(
            redPoints = listOf(1f, 1f, 0.5f, 0.8f, 0f, 0f), // intentionally unsorted
        )
        assertFalse(ToneCurveLut.isIdentity(custom))
        val bytes = ToneCurveLut.buildRgbaBytes(custom)
        val midR = bytes[128 * 4].toInt() and 0xFF
        val midG = bytes[128 * 4 + 1].toInt() and 0xFF
        val midB = bytes[128 * 4 + 2].toInt() and 0xFF
        assertTrue("Expected boosted red around 204, got $midR", midR in 200..208)
        assertEquals(128, midG)
        assertEquals(128, midB)
    }

    @Test
    fun `tone curve eval clamps out of range input and forwards wheels and curves into dynamic shader check`() {
        assertEquals(0.2f, ToneCurveLut.evalChannel(listOf(0f, 0.2f, 1f, 0.9f), -0.5f), 1e-4f)
        assertEquals(0.9f, ToneCurveLut.evalChannel(listOf(0f, 0.2f, 1f, 0.9f), 1.5f), 1e-4f)

        val modelAdj = ColorAdjustments(
            wheels = ColorWheels(shadows = ColorWheelValue(r = 0.3f, g = -0.1f, b = -0.2f, luminance = 0.1f)),
            curves = ToneCurves(lumaPoints = listOf(0f, 0f, 0.5f, 0.7f, 1f, 1f)),
        )
        val previewClip = com.nexo.transvideo.core.model.VideoClip(
            id = "c_prev",
            sourceId = "s1",
            originId = "c_prev",
            srcStartMs = 0L,
            srcEndMs = 2_000L,
            adjustments = modelAdj,
        )
        val previewState = StudioGlFrameState.fromClipAndEffects(previewClip, 0L, emptyList(), 500L)
        assertEquals(0.3f, previewState.wheelShadow[0], 1e-4f)
        assertEquals(0.1f, previewState.wheelShadow[3], 1e-4f)
        assertTrue("Expected baked curve LUT bytes on StudioGlFrameState", previewState.curveLutRgba?.size == ToneCurveLut.RGBA_BYTES)

        val wheelPlan = basePlan(
            clips = listOf(
                EditPlanClip(
                    id = "c1",
                    sourceId = "s1",
                    srcStartUs = 0L,
                    srcEndUs = 2_000_000L,
                    adjustments = EditPlanColorAdjustments(
                        wheels = EditPlanColorWheels(midtones = EditPlanColorWheel(r = 0.25f)),
                    ),
                ),
            ),
        )
        assertTrue(Media3EffectFactory.planUsesDynamicShader(wheelPlan))

        val curvePlan = basePlan(
            clips = listOf(
                EditPlanClip(
                    id = "c1",
                    sourceId = "s1",
                    srcStartUs = 0L,
                    srcEndUs = 2_000_000L,
                    adjustments = EditPlanColorAdjustments(
                        curves = EditPlanToneCurves(lumaPoints = listOf(0f, 0f, 0.5f, 0.75f, 1f, 1f)),
                    ),
                ),
            ),
        )
        assertTrue(Media3EffectFactory.planUsesDynamicShader(curvePlan))
    }
}
