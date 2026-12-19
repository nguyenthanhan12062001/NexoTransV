package com.nexo.transvideo.core.ui.theme

import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DurationFitStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentVisualStateTest {

    private fun segment(
        startMs: Long = 0L,
        endMs: Long = 2_000L,
        estimatedTtsMs: Long = 1_800L,
        fitStatus: DurationFitStatus = DurationFitStatus.FITS,
        isMuted: Boolean = false,
        needsReview: Boolean = false,
    ) = DubSegment(
        id = "seg_test",
        index = 0,
        startMs = startMs,
        endMs = endMs,
        sourceText = "你好",
        translatedText = "Xin chào",
        estimatedTtsMs = estimatedTtsMs,
        fitStatus = fitStatus,
        isMuted = isMuted,
        needsReview = needsReview,
    )

    @Test
    fun `resolveSegmentVisualStatus maps each state and muted overrides fit status`() {
        assertEquals(SegmentVisualStatus.FITS, resolveSegmentVisualStatus(segment(fitStatus = DurationFitStatus.FITS)))
        assertEquals(SegmentVisualStatus.TIGHT, resolveSegmentVisualStatus(segment(fitStatus = DurationFitStatus.TIGHT)))
        assertEquals(SegmentVisualStatus.OVERFLOW, resolveSegmentVisualStatus(segment(fitStatus = DurationFitStatus.OVERFLOW)))
        assertEquals(
            SegmentVisualStatus.MUTED,
            resolveSegmentVisualStatus(segment(fitStatus = DurationFitStatus.OVERFLOW, isMuted = true)),
        )
    }

    @Test
    fun `resolveSegmentVisualStyle returns expected dark and light colors and suppresses review dot when muted`() {
        val fitsDark = resolveSegmentVisualStyle(segment(fitStatus = DurationFitStatus.FITS, needsReview = true), NexoDarkExtendedColors)
        assertEquals(NexoDarkExtendedColors.fits, fitsDark.clipColor)
        assertEquals(NexoDarkExtendedColors.fitsChip, fitsDark.chipColors)
        assertTrue(fitsDark.showReviewDot)

        val tightLight = resolveSegmentVisualStyle(segment(fitStatus = DurationFitStatus.TIGHT, needsReview = true), NexoLightExtendedColors)
        assertEquals(NexoLightExtendedColors.tight, tightLight.clipColor)
        assertEquals(NexoLightExtendedColors.tightChip, tightLight.chipColors)
        assertTrue(tightLight.showReviewDot)

        val overflowDark = resolveSegmentVisualStyle(segment(fitStatus = DurationFitStatus.OVERFLOW), NexoDarkExtendedColors)
        assertEquals(NexoDarkExtendedColors.overflow, overflowDark.clipColor)
        assertEquals(NexoDarkExtendedColors.overflowChip, overflowDark.chipColors)
        assertFalse(overflowDark.showReviewDot)

        val mutedLight = resolveSegmentVisualStyle(
            segment(fitStatus = DurationFitStatus.OVERFLOW, isMuted = true, needsReview = true),
            NexoLightExtendedColors,
        )
        assertEquals(NexoLightExtendedColors.muted, mutedLight.clipColor)
        assertEquals(NexoLightExtendedColors.mutedChip, mutedLight.chipColors)
        assertFalse(mutedLight.showReviewDot)
    }

    @Test
    fun `computeFitRatio and computeFitPercent handle normal overflow and zero estimates`() {
        val seg92 = segment(startMs = 1_000L, endMs = 3_500L, estimatedTtsMs = 2_300L)
        assertEquals(0.92f, computeFitRatio(seg92), 0.001f)
        assertEquals(92, computeFitPercent(seg92))

        val segOverflow = segment(startMs = 0L, endMs = 1_000L, estimatedTtsMs = 1_400L)
        assertEquals(1.4f, computeFitRatio(segOverflow), 0.001f)
        assertEquals(140, computeFitPercent(segOverflow))

        val segZero = segment(startMs = 0L, endMs = 2_000L, estimatedTtsMs = 0L)
        assertEquals(0f, computeFitRatio(segZero), 0.001f)
        assertEquals(0, computeFitPercent(segZero))
    }
}
