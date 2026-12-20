package com.nexo.transvideo.core.common

import kotlin.math.sqrt

/**
 * Pure-Kotlin energy-flux beat/onset detector for generating snap-able timeline markers
 * from 16kHz mono PCM audio samples without external DSP dependencies.
 */
object BeatDetector {

    fun detectBeatMarkersMs(
        samples: FloatArray,
        sampleRate: Int = 16_000,
        minGapMs: Long = 280L,
        sensitivityMultiplier: Float = 1.65f,
    ): List<Long> {
        if (samples.isEmpty() || sampleRate <= 0) return emptyList()
        val windowSize = (sampleRate * 0.03f).toInt().coerceAtLeast(128) // 30ms frames
        val frameCount = samples.size / windowSize
        if (frameCount < 4) return emptyList()

        val energies = FloatArray(frameCount)
        for (f in 0 until frameCount) {
            val base = f * windowSize
            var sumSq = 0.0
            for (i in 0 until windowSize) {
                val s = samples[base + i].toDouble()
                sumSq += s * s
            }
            energies[f] = sqrt(sumSq / windowSize).toFloat()
        }

        val flux = FloatArray(frameCount)
        for (f in 1 until frameCount) {
            flux[f] = (energies[f] - energies[f - 1]).coerceAtLeast(0f)
        }

        val markers = mutableListOf<Long>()
        val radius = 8 // ~240ms local adaptive window
        var lastMarkerMs = -minGapMs
        for (f in 1 until frameCount - 1) {
            val cur = flux[f]
            if (cur <= 0.015f || cur < flux[f - 1] || cur < flux[f + 1]) continue
            val lo = (f - radius).coerceAtLeast(0)
            val hi = (f + radius).coerceAtMost(frameCount - 1)
            var sum = 0f
            for (k in lo..hi) sum += flux[k]
            val mean = sum / (hi - lo + 1).toFloat()
            if (cur > mean * sensitivityMultiplier) {
                val tMs = ((f.toLong() * windowSize.toLong()) * 1000L) / sampleRate.toLong()
                if (tMs - lastMarkerMs >= minGapMs) {
                    markers.add(tMs)
                    lastMarkerMs = tMs
                }
            }
        }
        return markers
    }
}
