package com.nexo.transvideo.core.media.edit

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure JVM helper that bakes [EditPlanToneCurves] into a 256×1 RGBA8 lookup table (1024 bytes)
 * matching C++ `buildToneCurveRgba` in `plan/lut_loader.cpp`.
 *
 * Each texel `i in 0..255` maps input channel value `x = i / 255f` through:
 * - R = red(luma(x))
 * - G = green(luma(x))
 * - B = blue(luma(x))
 * - A = 255
 */
object ToneCurveLut {
    const val LUT_WIDTH = 256
    const val RGBA_BYTES = LUT_WIDTH * 4

    fun isIdentity(curves: EditPlanToneCurves?): Boolean {
        if (curves == null) return true
        return isChannelIdentity(curves.lumaPoints) &&
            isChannelIdentity(curves.redPoints) &&
            isChannelIdentity(curves.greenPoints) &&
            isChannelIdentity(curves.bluePoints)
    }

    fun isChannelIdentity(flatPoints: List<Float>): Boolean {
        if (flatPoints.size < 4 || flatPoints.size % 2 != 0) return true
        var i = 0
        while (i + 1 < flatPoints.size) {
            if (abs(flatPoints[i] - flatPoints[i + 1]) > 1e-3f) return false
            i += 2
        }
        return true
    }

    fun evalChannel(flatPoints: List<Float>, x: Float): Float {
        val clampedX = x.coerceIn(0f, 1f)
        val count = flatPoints.size / 2
        if (count < 2) return clampedX
        val xs = FloatArray(count)
        val ys = FloatArray(count)
        for (i in 0 until count) {
            xs[i] = flatPoints[i * 2].coerceIn(0f, 1f)
            ys[i] = flatPoints[i * 2 + 1].coerceIn(0f, 1f)
        }
        // Ensure points are sorted by X (simple insertion sort; typically <= 7 points)
        for (i in 1 until count) {
            val kx = xs[i]
            val ky = ys[i]
            var j = i - 1
            while (j >= 0 && xs[j] > kx) {
                xs[j + 1] = xs[j]
                ys[j + 1] = ys[j]
                j--
            }
            xs[j + 1] = kx
            ys[j + 1] = ky
        }
        if (clampedX <= xs[0]) return ys[0]
        if (clampedX >= xs[count - 1]) return ys[count - 1]
        for (i in 0 until count - 1) {
            val x0 = xs[i]
            val x1 = xs[i + 1]
            if (clampedX <= x1) {
                val span = x1 - x0
                if (span <= 1e-6f) return ys[i + 1]
                val t = ((clampedX - x0) / span).coerceIn(0f, 1f)
                return (ys[i] + (ys[i + 1] - ys[i]) * t).coerceIn(0f, 1f)
            }
        }
        return ys[count - 1]
    }

    fun buildRgbaBytes(curves: EditPlanToneCurves): ByteArray {
        val out = ByteArray(RGBA_BYTES)
        for (i in 0 until LUT_WIDTH) {
            val x = i / 255f
            val lumaY = evalChannel(curves.lumaPoints, x)
            val r = evalChannel(curves.redPoints, lumaY)
            val g = evalChannel(curves.greenPoints, lumaY)
            val b = evalChannel(curves.bluePoints, lumaY)
            val base = i * 4
            out[base] = (r.coerceIn(0f, 1f) * 255f).roundToInt().toByte()
            out[base + 1] = (g.coerceIn(0f, 1f) * 255f).roundToInt().toByte()
            out[base + 2] = (b.coerceIn(0f, 1f) * 255f).roundToInt().toByte()
            out[base + 3] = 0xFF.toByte()
        }
        return out
    }
}
