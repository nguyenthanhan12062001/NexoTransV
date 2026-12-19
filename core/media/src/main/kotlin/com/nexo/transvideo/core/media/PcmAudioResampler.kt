package com.nexo.transvideo.core.media

import android.media.AudioFormat
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Pure PCM decoding and anti-aliased mono downsampling helpers for MediaCodec audio extraction.
 * Supports 8-bit unsigned, 16-bit signed, 24-bit packed signed, 32-bit signed int, and 32-bit IEEE float.
 */
object PcmAudioResampler {

    const val TARGET_ASR_SAMPLE_RATE = 16_000

    // Android API 31+ constants mirrored as literals for full compatibility with minSdk 24.
    const val ENCODING_PCM_24BIT_PACKED_COMPAT = 21
    const val ENCODING_PCM_32BIT_COMPAT = 22

    fun bytesPerSample(pcmEncoding: Int): Int = when (pcmEncoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 1
        AudioFormat.ENCODING_PCM_FLOAT -> 4
        ENCODING_PCM_24BIT_PACKED_COMPAT -> 3
        ENCODING_PCM_32BIT_COMPAT -> 4
        else -> 2 // ENCODING_PCM_16BIT default
    }

    fun readNormalizedSample(buffer: ByteBuffer, pcmEncoding: Int): Float = when (pcmEncoding) {
        AudioFormat.ENCODING_PCM_8BIT -> {
            val unsigned = buffer.get().toInt() and 0xFF
            ((unsigned - 128) / 128f).coerceIn(-1f, 1f)
        }
        AudioFormat.ENCODING_PCM_FLOAT -> {
            val v = buffer.float
            if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
        }
        ENCODING_PCM_24BIT_PACKED_COMPAT -> {
            val b0 = buffer.get().toInt() and 0xFF
            val b1 = buffer.get().toInt() and 0xFF
            val b2 = buffer.get().toInt() // signed high byte for sign extension
            val int24 = (b2 shl 16) or (b1 shl 8) or b0
            (int24 / 8_388_608f).coerceIn(-1f, 1f)
        }
        ENCODING_PCM_32BIT_COMPAT -> {
            (buffer.int / 2_147_483_648f).coerceIn(-1f, 1f)
        }
        else -> {
            (buffer.short / 32_768f).coerceIn(-1f, 1f)
        }
    }

    /**
     * Stateful anti-aliased mono resampler converting arbitrary PCM sample rates to 16kHz.
     * - When downsampling (inputRate > targetRate): uses fractional boxcar averaging over each
     *   output window to suppress high-frequency aliasing before decimation.
     * - When upsampling or equal rate (inputRate <= targetRate): uses linear interpolation.
     */
    class MonoResampler(private val targetRate: Int = TARGET_ASR_SAMPLE_RATE) {
        private var phase = 0.0
        private var accum = 0.0
        private var accumWeight = 0.0
        private var prevSample = 0f

        fun reset() {
            phase = 0.0
            accum = 0.0
            accumWeight = 0.0
            prevSample = 0f
        }

        fun pushSample(inputRate: Int, sample: Float, onOutputSample: (Short) -> Unit) {
            val safeRate = inputRate.coerceAtLeast(1_000)
            if (safeRate == targetRate) {
                onOutputSample(floatToPcm16(sample))
                prevSample = sample
                return
            }

            if (safeRate > targetRate) {
                val ratio = safeRate.toDouble() / targetRate.toDouble()
                var remaining = 1.0
                val clamped = sample.coerceIn(-1f, 1f).toDouble()
                while (remaining > 0.0) {
                    val needed = ratio - accumWeight
                    if (remaining < needed) {
                        accum += clamped * remaining
                        accumWeight += remaining
                        remaining = 0.0
                    } else {
                        accum += clamped * needed
                        val avg = (accum / ratio).toFloat()
                        onOutputSample(floatToPcm16(avg))
                        accum = 0.0
                        accumWeight = 0.0
                        remaining -= needed
                    }
                }
                prevSample = sample
            } else {
                // Upsampling (e.g., 8kHz -> 16kHz): linear interpolation
                val step = safeRate.toDouble() / targetRate.toDouble()
                while (phase < 1.0) {
                    val interp = prevSample + (sample - prevSample) * phase.toFloat()
                    onOutputSample(floatToPcm16(interp))
                    phase += step
                }
                phase -= 1.0
                prevSample = sample
            }
        }
    }

    fun floatToPcm16(sample: Float): Short =
        (sample.coerceIn(-1f, 1f) * 32_767f).roundToInt().toShort()

    fun encodingName(pcmEncoding: Int): String = when (pcmEncoding) {
        AudioFormat.ENCODING_PCM_8BIT -> "PCM_8BIT"
        AudioFormat.ENCODING_PCM_16BIT -> "PCM_16BIT"
        AudioFormat.ENCODING_PCM_FLOAT -> "PCM_FLOAT"
        ENCODING_PCM_24BIT_PACKED_COMPAT -> "PCM_24BIT"
        ENCODING_PCM_32BIT_COMPAT -> "PCM_32BIT"
        else -> "PCM_UNKNOWN($pcmEncoding)"
    }
}
