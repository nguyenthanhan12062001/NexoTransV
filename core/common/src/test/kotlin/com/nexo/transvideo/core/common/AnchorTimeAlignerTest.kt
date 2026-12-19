package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DurationFitStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchorTimeAlignerTest {

    @Test
    fun `short Vietnamese sentence fits within segment slot`() {
        val segment = DubSegment(
            id = "1",
            index = 0,
            startMs = 1_000L,
            endMs = 4_000L,
            sourceText = "你好世界",
            translatedText = "Xin chào bạn",
        )
        val eval = AnchorTimeAligner.evaluateSegment(
            segment = segment,
            nextActiveSegmentStartMs = 5_000L,
            maxSpeedCap = 1.35f,
        )
        assertEquals(DurationFitStatus.FITS, eval.fitStatus)
        assertEquals(1.0f, eval.recommendedSpeed, 0.01f)
    }

    @Test
    fun `long Vietnamese sentence reports overflow when exceeding maxSpeedCap`() {
        val segment = DubSegment(
            id = "2",
            index = 1,
            startMs = 1_000L,
            endMs = 2_000L,
            sourceText = "快走",
            translatedText = "Chúng ta phải nhanh chóng rời khỏi khu vực này ngay lập tức trước khi trời tối hẳn",
        )
        val eval = AnchorTimeAligner.evaluateSegment(
            segment = segment,
            nextActiveSegmentStartMs = 2_100L,
            maxSpeedCap = 1.35f,
        )
        assertEquals(DurationFitStatus.OVERFLOW, eval.fitStatus)
        assertEquals(1.35f, eval.recommendedSpeed, 0.01f)
    }

    @Test
    fun `final placement anchors startMs without drift and caps stretch`() {
        val placement = AnchorTimeAligner.planFinalPlacement(
            segmentStartMs = 12_500L,
            segmentEndMs = 14_500L,
            nextActiveSegmentStartMs = 15_000L,
            synthesizedAudioMs = 3_000L,
            speedOverride = null,
            maxSpeedCap = 1.35f,
        )
        assertEquals(12_500L, placement.anchorStartMs)
        assertEquals(2_460L, placement.availableSlotMs)
        assertTrue(placement.timeStretchSpeed in 1.2f..1.35f)
    }

    @Test
    fun `srt exporter formats non-muted segments cleanly`() {
        val segments = listOf(
            DubSegment("1", 0, 1000, 3200, "你好", "Xin chào"),
            DubSegment("2", 1, 4000, 5000, "音乐", "Nhạc nền", isMuted = true),
        )
        val srt = SrtExporter.toSrt(segments)
        assertTrue(srt.contains("00:00:01,000 --> 00:00:03,200"))
        assertTrue(srt.contains("Xin chào"))
        assertTrue(!srt.contains("Nhạc nền"))
    }

    @Test
    fun `computeCalibratedMsPerSyllable uses median of valid clips and falls back when insufficient`() {
        val fallback = AnchorTimeAligner.computeCalibratedMsPerSyllable(
            listOf("Xin chào bạn" to 900L, "Hôm nay đẹp" to 900L),
            minSamples = 3,
        )
        assertEquals(AnchorTimeAligner.MS_PER_SYLLABLE_NORMAL, fallback, 0.01)

        // Each sample has 5 syllables, 0 punctuation, overhead 120ms:
        // 1620ms -> 300ms/syl, 1670ms -> 310ms/syl, 3500ms (outlier clamped to 400ms/syl)
        val calibrated = AnchorTimeAligner.computeCalibratedMsPerSyllable(
            listOf(
                "Một hai ba bốn năm" to 1_620L,
                "Một hai ba bốn năm" to 1_670L,
                "Một hai ba bốn năm" to 3_500L,
            ),
            minSamples = 3,
        )
        assertEquals(310.0, calibrated, 1.0)
    }

    @Test
    fun `custom msPerSyllable adjusts estimated duration and overflow status`() {
        val seg = DubSegment("1", 0, 0L, 1_500L, "测试", "Một hai ba bốn năm sáu")
        val fastEval = AnchorTimeAligner.evaluateSegment(seg, nextActiveSegmentStartMs = 1_600L, maxSpeedCap = 1.25f, msPerSyllable = 150.0)
        val slowEval = AnchorTimeAligner.evaluateSegment(seg, nextActiveSegmentStartMs = 1_600L, maxSpeedCap = 1.25f, msPerSyllable = 350.0)
        assertEquals(DurationFitStatus.FITS, fastEval.fitStatus)
        assertEquals(DurationFitStatus.OVERFLOW, slowEval.fitStatus)
    }

    @Test
    fun `planFinalPlacement borrows safe leading silence before time stretching`() {
        val placement = AnchorTimeAligner.planFinalPlacement(
            segmentStartMs = 2_000L,
            segmentEndMs = 3_000L,
            nextActiveSegmentStartMs = 3_040L,
            synthesizedAudioMs = 1_200L,
            speedOverride = null,
            maxSpeedCap = 1.25f,
            prevActiveSegmentEndMs = 1_500L,
        )
        assertEquals(1_800L, placement.anchorStartMs)
        assertEquals(1_200L, placement.availableSlotMs)
        assertEquals(1.0f, placement.timeStretchSpeed, 0.01f)
    }
}
