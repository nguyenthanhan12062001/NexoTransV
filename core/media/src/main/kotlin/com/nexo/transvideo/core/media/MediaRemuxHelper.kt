package com.nexo.transvideo.core.media

import kotlin.math.abs

/**
 * Pure-Kotlin helpers for zero-reencode MP4 remuxing (MediaMuxer + AAC MediaCodec).
 */
object MediaRemuxHelper {

    val SUPPORTED_AAC_SAMPLE_RATES: IntArray = intArrayOf(
        8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000
    )

    private val SUPPORTED_MP4_VIDEO_MIMES: Set<String> = setOf(
        "video/avc",
        "video/hevc",
        "video/mp4v-es",
        "video/3gpp",
    )

    fun isPassthroughVideoMimeSupported(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return false
        return mime.lowercase() in SUPPORTED_MP4_VIDEO_MIMES
    }

    fun resolveAacSampleRate(inputSampleRate: Int): Int {
        if (inputSampleRate <= 0) return 44_100
        if (inputSampleRate in SUPPORTED_AAC_SAMPLE_RATES) return inputSampleRate
        return SUPPORTED_AAC_SAMPLE_RATES.minByOrNull { abs(it - inputSampleRate) } ?: 44_100
    }

    fun normalizeRotationDegrees(rawRotation: Int): Int {
        val mod = ((rawRotation % 360) + 360) % 360
        return when (mod) {
            90, 180, 270 -> mod
            else -> 0
        }
    }

    /**
     * Returns signed drift in milliseconds (`audioDurationMs - videoDurationMs`).
     * Positive means audio is longer than video; negative means audio ends early.
     */
    fun computeAvDriftMs(videoDurationMs: Long, audioDurationMs: Long): Long =
        audioDurationMs - videoDurationMs

    fun isSignificantAvDrift(
        videoDurationMs: Long,
        audioDurationMs: Long,
        thresholdMs: Long = 100L,
    ): Boolean {
        if (videoDurationMs <= 0L || audioDurationMs <= 0L) return false
        return abs(computeAvDriftMs(videoDurationMs, audioDurationMs)) > thresholdMs
    }

    /**
     * Computes exact output frame count to match [targetDurationUs] at [dstSampleRate],
     * or returns `null` when video duration metadata is unavailable.
     */
    fun computeTargetAudioFrames(targetDurationUs: Long, dstSampleRate: Int): Long? {
        if (targetDurationUs <= 0L || dstSampleRate <= 0) return null
        return (targetDurationUs * dstSampleRate.toLong()) / 1_000_000L
    }

    /**
     * Simple linear resampler for mono/stereo 16-bit PCM frames when WAV sample rate
     * differs from the chosen AAC encoder sample rate.
     */
    class PcmLinearResampler(
        private val srcRate: Int,
        private val dstRate: Int,
        private val channels: Int,
    ) {
        private val step = if (dstRate > 0) srcRate.toDouble() / dstRate.toDouble() else 1.0
        private var phase = 0.0
        private var hasPrev = false
        private val prev = FloatArray(channels.coerceAtLeast(1))

        fun resampleChunk(inputSamples: ShortArray, inputFrames: Int): ShortArray {
            if (inputFrames <= 0) return ShortArray(0)
            val ch = channels.coerceAtLeast(1)
            if (srcRate == dstRate || srcRate <= 0 || dstRate <= 0) {
                val exactSize = inputFrames * ch
                return if (exactSize == inputSamples.size) inputSamples else inputSamples.copyOf(exactSize)
            }
            val estimatedOutFrames = ((inputFrames.toDouble() * dstRate.toDouble()) / srcRate.toDouble()).toInt() + 8
            val out = ArrayList<Short>(estimatedOutFrames * ch)
            for (f in 0 until inputFrames) {
                val base = f * ch
                while (phase < 1.0) {
                    for (c in 0 until ch) {
                        val curr = inputSamples[base + c].toFloat()
                        val interp = if (hasPrev) {
                            prev[c] + (curr - prev[c]) * phase.toFloat()
                        } else {
                            curr
                        }
                        out.add(interp.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                    }
                    phase += step
                }
                phase -= 1.0
                for (c in 0 until ch) {
                    prev[c] = inputSamples[base + c].toFloat()
                }
                hasPrev = true
            }
            return out.toShortArray()
        }
    }
}
