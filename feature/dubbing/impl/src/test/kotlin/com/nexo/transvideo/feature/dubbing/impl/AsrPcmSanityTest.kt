package com.nexo.transvideo.feature.dubbing.impl

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrPcmSanityTest {

    @Test
    fun `isCachedAsrPcmPlausible accepts normal 56s pcm16 and rejects float double-length or truncated`() {
        val durationMs = 56_000L
        val expectedBytes = durationMs * 32L // 1,792,000 bytes @ 16kHz mono PCM16

        assertTrue(DefaultDubbingRepository.isCachedAsrPcmPlausible(expectedBytes, durationMs))
        assertTrue(DefaultDubbingRepository.isCachedAsrPcmPlausible(expectedBytes - 100_000L, durationMs))
        assertFalse(
            "Double-length float-misread-as-short PCM must be rejected",
            DefaultDubbingRepository.isCachedAsrPcmPlausible(expectedBytes * 2L, durationMs),
        )
        assertFalse(
            "Severely truncated PCM must be rejected",
            DefaultDubbingRepository.isCachedAsrPcmPlausible(200_000L, durationMs),
        )
        assertFalse(
            "Empty/tiny PCM must be rejected",
            DefaultDubbingRepository.isCachedAsrPcmPlausible(1_024L, 500L),
        )
    }
}
