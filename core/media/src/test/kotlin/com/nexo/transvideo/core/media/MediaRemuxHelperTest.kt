package com.nexo.transvideo.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRemuxHelperTest {

    @Test
    fun `isPassthroughVideoMimeSupported accepts MP4 codecs and rejects VP9 or AV1`() {
        assertTrue(MediaRemuxHelper.isPassthroughVideoMimeSupported("video/avc"))
        assertTrue(MediaRemuxHelper.isPassthroughVideoMimeSupported("video/hevc"))
        assertFalse(MediaRemuxHelper.isPassthroughVideoMimeSupported("video/x-vnd.on2.vp9"))
        assertFalse(MediaRemuxHelper.isPassthroughVideoMimeSupported("video/av01"))
        assertFalse(MediaRemuxHelper.isPassthroughVideoMimeSupported(null))
    }

    @Test
    fun `resolveAacSampleRate keeps valid rates and snaps unsupported rates`() {
        assertEquals(22_050, MediaRemuxHelper.resolveAacSampleRate(22_050))
        assertEquals(48_000, MediaRemuxHelper.resolveAacSampleRate(48_000))
        assertEquals(44_100, MediaRemuxHelper.resolveAacSampleRate(44_000))
        assertEquals(44_100, MediaRemuxHelper.resolveAacSampleRate(0))
    }

    @Test
    fun `normalizeRotationDegrees handles standard and arbitrary angles`() {
        assertEquals(0, MediaRemuxHelper.normalizeRotationDegrees(0))
        assertEquals(90, MediaRemuxHelper.normalizeRotationDegrees(90))
        assertEquals(270, MediaRemuxHelper.normalizeRotationDegrees(-90))
        assertEquals(0, MediaRemuxHelper.normalizeRotationDegrees(45))
    }

    @Test
    fun `computeAvDriftMs and threshold detection catch significant drift`() {
        assertEquals(250L, MediaRemuxHelper.computeAvDriftMs(10_000L, 10_250L))
        assertEquals(-40L, MediaRemuxHelper.computeAvDriftMs(10_000L, 9_960L))
        assertTrue(MediaRemuxHelper.isSignificantAvDrift(10_000L, 10_250L))
        assertFalse(MediaRemuxHelper.isSignificantAvDrift(10_000L, 9_960L))
        assertFalse(MediaRemuxHelper.isSignificantAvDrift(0L, 10_000L))
    }

    @Test
    fun `computeTargetAudioFrames matches video duration and returns null when unknown`() {
        assertEquals(480_000L, MediaRemuxHelper.computeTargetAudioFrames(10_000_000L, 48_000))
        assertNull(MediaRemuxHelper.computeTargetAudioFrames(0L, 48_000))
    }

    @Test
    fun `PcmLinearResampler resamples 24kHz mono to 48kHz with expected length`() {
        val resampler = MediaRemuxHelper.PcmLinearResampler(srcRate = 24_000, dstRate = 48_000, channels = 1)
        val input = ShortArray(1_000) { (it * 10).toShort() }
        val output = resampler.resampleChunk(input, input.size)
        assertTrue("Expected ~2000 samples, got ${output.size}", output.size in 1_995..2_005)
    }
}
