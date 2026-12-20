package com.nexo.transvideo.core.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class SpleeterStftProcessorTest {

    @Test
    fun `stft and istft round-trip reconstructs sine wave accurately`() {
        val sampleRate = SpleeterStftProcessor.TARGET_SAMPLE_RATE
        val numSamples = 16_384
        val freq = 440.0
        val input = FloatArray(numSamples) { i ->
            (0.6 * sin(2.0 * PI * freq * i / sampleRate)).toFloat()
        }

        val spec = SpleeterStftProcessor.stft(input)
        val reconstructed = SpleeterStftProcessor.istft(spec.real, spec.imag, spec.numFrames, numSamples)

        assertEquals(numSamples, reconstructed.size)
        var maxErr = 0f
        for (i in 2048 until numSamples - 2048) {
            val err = abs(reconstructed[i] - input[i])
            if (err > maxErr) maxErr = err
        }
        assertTrue("Expected low round-trip error (< 0.01), got $maxErr", maxErr < 0.01f)
    }

    @Test
    fun `computeWienerMasks keeps values bounded and sums to approximately 1`() {
        val vocals = floatArrayOf(0f, 3f, 10f, 0f)
        val accomp = floatArrayOf(0f, 4f, 0f, 5f)
        val (vMask, aMask) = SpleeterStftProcessor.computeWienerMasks(vocals, accomp)

        assertEquals(4, vMask.size)
        assertEquals(4, aMask.size)
        for (i in vMask.indices) {
            assertTrue(vMask[i] in 0f..1f)
            assertTrue(aMask[i] in 0f..1f)
        }
        assertEquals(0f, vMask[0], 1e-5f)
        assertEquals(0f, aMask[0], 1e-5f)
        assertEquals(9f / 25f, vMask[1], 1e-4f)
        assertEquals(16f / 25f, aMask[1], 1e-4f)
        assertEquals(1f, vMask[1] + aMask[1], 1e-4f)
        assertEquals(1f, vMask[2], 1e-4f)
        assertEquals(1f, aMask[3], 1e-4f)
    }

    @Test
    fun `resampleLinear scales output length and preserves identity rate`() {
        val input = FloatArray(1000) { it / 1000f }
        val same = SpleeterStftProcessor.resampleLinear(input, 44_100, 44_100)
        assertEquals(1000, same.size)

        val up = SpleeterStftProcessor.resampleLinear(input, 16_000, 44_100)
        assertEquals((1000 * 44_100.0 / 16_000.0).toInt(), up.size)
        assertEquals(input.first(), up.first(), 1e-4f)
        assertTrue(abs(up.last() - input.last()) < 0.01f)
    }
}
