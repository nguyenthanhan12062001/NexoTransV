package com.nexo.transvideo.core.media

import android.media.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PcmAudioResamplerTest {

    @Test
    fun `readNormalizedSample decodes 16bit 8bit float 24bit and 32bit accurately`() {
        // 16-bit signed
        val b16 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        b16.putShort(16_384).putShort(-16_384).flip()
        assertEquals(0.5f, PcmAudioResampler.readNormalizedSample(b16, AudioFormat.ENCODING_PCM_16BIT), 0.001f)
        assertEquals(-0.5f, PcmAudioResampler.readNormalizedSample(b16, AudioFormat.ENCODING_PCM_16BIT), 0.001f)

        // 32-bit IEEE float (would decode as garbage/double frames if misread as 16-bit short)
        val bFloat = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        bFloat.putFloat(0.75f).putFloat(-0.25f).flip()
        assertEquals(4, PcmAudioResampler.bytesPerSample(AudioFormat.ENCODING_PCM_FLOAT))
        assertEquals(0.75f, PcmAudioResampler.readNormalizedSample(bFloat, AudioFormat.ENCODING_PCM_FLOAT), 0.001f)
        assertEquals(-0.25f, PcmAudioResampler.readNormalizedSample(bFloat, AudioFormat.ENCODING_PCM_FLOAT), 0.001f)

        // 8-bit unsigned
        val b8 = ByteBuffer.wrap(byteArrayOf(128.toByte(), 255.toByte(), 0.toByte()))
        assertEquals(0.0f, PcmAudioResampler.readNormalizedSample(b8, AudioFormat.ENCODING_PCM_8BIT), 0.01f)
        assertEquals(0.992f, PcmAudioResampler.readNormalizedSample(b8, AudioFormat.ENCODING_PCM_8BIT), 0.02f)
        assertEquals(-1.0f, PcmAudioResampler.readNormalizedSample(b8, AudioFormat.ENCODING_PCM_8BIT), 0.01f)

        // 24-bit packed signed little-endian (+0.5 = 0x400000, -0.5 = 0xC00000)
        val b24 = ByteBuffer.wrap(
            byteArrayOf(
                0x00, 0x00, 0x40,
                0x00, 0x00, 0xC0.toByte(),
            )
        ).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.5f, PcmAudioResampler.readNormalizedSample(b24, PcmAudioResampler.ENCODING_PCM_24BIT_PACKED_COMPAT), 0.001f)
        assertEquals(-0.5f, PcmAudioResampler.readNormalizedSample(b24, PcmAudioResampler.ENCODING_PCM_24BIT_PACKED_COMPAT), 0.001f)

        // 32-bit signed int
        val b32 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(Int.MAX_VALUE / 2).apply { flip() }
        assertEquals(0.5f, PcmAudioResampler.readNormalizedSample(b32, PcmAudioResampler.ENCODING_PCM_32BIT_COMPAT), 0.001f)
    }

    @Test
    fun `mono resampler produces accurate 16kHz sample counts from 48kHz and 44_1kHz`() {
        val r48 = PcmAudioResampler.MonoResampler(16_000)
        var out48 = 0
        repeat(48_000) { idx ->
            val s = sin(2.0 * PI * 440.0 * idx / 48_000.0).toFloat()
            r48.pushSample(48_000, s) { out48++ }
        }
        assertEquals(16_000, out48)

        val r44 = PcmAudioResampler.MonoResampler(16_000)
        var out44 = 0
        repeat(44_100) { idx ->
            val s = sin(2.0 * PI * 440.0 * idx / 44_100.0).toFloat()
            r44.pushSample(44_100, s) { out44++ }
        }
        assertTrue("Expected ~16000 samples from 44.1kHz, got $out44", out44 in 15_990..16_010)
    }

    @Test
    fun `anti-aliased downsampler strongly attenuates ultrasonic 16kHz tone at 48kHz input`() {
        val r = PcmAudioResampler.MonoResampler(16_000)
        var maxOut = 0
        repeat(48_000) { idx ->
            // 16kHz tone would alias directly onto DC/strong signal under naive decimation
            val s = sin(2.0 * PI * 16_000.0 * idx / 48_000.0).toFloat()
            r.pushSample(48_000, s) { pcm ->
                maxOut = maxOf(maxOut, abs(pcm.toInt()))
            }
        }
        assertTrue("Boxcar filter should cancel 16kHz tone (got max=$maxOut)", maxOut < 250)
    }
}
