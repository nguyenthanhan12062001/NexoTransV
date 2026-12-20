package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.AnimPresetKind
import com.nexo.transvideo.core.model.AnimSpec
import com.nexo.transvideo.core.model.AnimatedColor
import com.nexo.transvideo.core.model.AnimatedFloat
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EasingSpec
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.SpeedCurve
import com.nexo.transvideo.core.model.VideoClip
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Pure-Kotlin keyframe, easing, preset animation, and speed-curve integral mapper.
 * Zero `android.*` imports; shared across preview, plan baking, and JVM tests.
 */
object AnimationEval {

    fun evalEasing(rawT: Float, spec: EasingSpec): Float {
        val t = rawT.coerceIn(0f, 1f)
        return when (spec.kind) {
            EasingKind.LINEAR -> t
            EasingKind.EASE_IN -> t * t * t
            EasingKind.EASE_OUT -> 1f - (1f - t).pow(3)
            EasingKind.EASE_IN_OUT -> if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).pow(3) / 2f
            EasingKind.HOLD -> if (t < 1f) 0f else 1f
            EasingKind.BEZIER -> solveCubicBezierY(
                t = t,
                p1x = spec.cp1x.coerceIn(0f, 1f),
                p1y = spec.cp1y,
                p2x = spec.cp2x.coerceIn(0f, 1f),
                p2y = spec.cp2y,
            )
        }
    }

    fun evalFloat(base: Float, keyframes: List<FloatKeyframe>, localMs: Long): Float {
        if (keyframes.isEmpty()) return base
        val sorted = keyframes.sortedBy { it.tMs }
        if (localMs <= sorted.first().tMs) return sorted.first().value
        if (localMs >= sorted.last().tMs) return sorted.last().value
        for (i in 0 until sorted.lastIndex) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (localMs in a.tMs..b.tMs) {
                val span = (b.tMs - a.tMs).coerceAtLeast(1L).toFloat()
                val raw = ((localMs - a.tMs).toFloat() / span).coerceIn(0f, 1f)
                val eased = evalEasing(raw, a.easing)
                return a.value + (b.value - a.value) * eased
            }
        }
        return base
    }

    fun evalAnimatedFloat(animated: AnimatedFloat, localMs: Long): Float =
        evalFloat(animated.base, animated.keyframes, localMs)

    fun evalColor(color: AnimatedColor, localMs: Long): Int {
        if (color.keyframes.isEmpty()) return color.baseArgb
        val sorted = color.keyframes.sortedBy { it.tMs }
        if (localMs <= sorted.first().tMs) return sorted.first().argb
        if (localMs >= sorted.last().tMs) return sorted.last().argb
        for (i in 0 until sorted.lastIndex) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (localMs in a.tMs..b.tMs) {
                val span = (b.tMs - a.tMs).coerceAtLeast(1L).toFloat()
                val eased = evalEasing(((localMs - a.tMs).toFloat() / span).coerceIn(0f, 1f), a.easing)
                return lerpArgb(a.argb, b.argb, eased)
            }
        }
        return color.baseArgb
    }

    data class AnimTransformSample(
        val offsetX: Float = 0f,
        val offsetY: Float = 0f,
        val scale: Float = 1f,
        val rotationDeg: Float = 0f,
        val opacity: Float = 1f,
        val visibleCharsFraction: Float = 1f,
    )

    fun evalPresetAnimation(
        localMs: Long,
        durationMs: Long,
        animIn: AnimSpec?,
        animOut: AnimSpec?,
        animLoop: AnimSpec?,
    ): AnimTransformSample {
        var ox = 0f
        var oy = 0f
        var scale = 1f
        var rot = 0f
        var alpha = 1f
        var chars = 1f

        if (animIn != null && animIn.kind != AnimPresetKind.NONE && animIn.durationMs > 0L) {
            val p = (localMs.toFloat() / animIn.durationMs.toFloat()).coerceIn(0f, 1f)
            if (p < 1f) {
                val eased = evalEasing(p, EasingSpec(EasingKind.EASE_OUT))
                when (animIn.kind) {
                    AnimPresetKind.FADE, AnimPresetKind.BLUR_IN -> alpha *= eased
                    AnimPresetKind.SLIDE_LEFT -> { ox += (1f - eased) * 0.35f; alpha *= eased }
                    AnimPresetKind.SLIDE_RIGHT -> { ox -= (1f - eased) * 0.35f; alpha *= eased }
                    AnimPresetKind.SLIDE_UP -> { oy += (1f - eased) * 0.25f; alpha *= eased }
                    AnimPresetKind.SLIDE_DOWN -> { oy -= (1f - eased) * 0.25f; alpha *= eased }
                    AnimPresetKind.ZOOM_IN -> { scale *= 0.4f + 0.6f * eased; alpha *= eased }
                    AnimPresetKind.ZOOM_OUT -> { scale *= 1.6f - 0.6f * eased; alpha *= eased }
                    AnimPresetKind.POP -> {
                        val overshoot = 1f + sin(p * PI.toFloat()) * 0.22f
                        scale *= (0.5f + 0.5f * eased) * overshoot
                        alpha *= (p * 2f).coerceIn(0f, 1f)
                    }
                    AnimPresetKind.BOUNCE -> {
                        oy -= abs(sin(p * PI.toFloat() * 2f)) * (1f - p) * 0.14f
                        alpha *= (p * 2f).coerceIn(0f, 1f)
                    }
                    AnimPresetKind.TYPEWRITER -> chars = p
                    AnimPresetKind.SHAKE -> rot += sin(p * PI.toFloat() * 6f) * (1f - p) * 8f
                    else -> Unit
                }
            }
        }

        if (animOut != null && animOut.kind != AnimPresetKind.NONE && animOut.durationMs > 0L) {
            val remaining = (durationMs - localMs).coerceAtLeast(0L)
            if (remaining < animOut.durationMs) {
                val p = (remaining.toFloat() / animOut.durationMs.toFloat()).coerceIn(0f, 1f)
                val eased = evalEasing(p, EasingSpec(EasingKind.EASE_IN))
                when (animOut.kind) {
                    AnimPresetKind.FADE, AnimPresetKind.BLUR_IN -> alpha *= eased
                    AnimPresetKind.SLIDE_LEFT -> { ox -= (1f - eased) * 0.35f; alpha *= eased }
                    AnimPresetKind.SLIDE_RIGHT -> { ox += (1f - eased) * 0.35f; alpha *= eased }
                    AnimPresetKind.SLIDE_UP -> { oy -= (1f - eased) * 0.25f; alpha *= eased }
                    AnimPresetKind.SLIDE_DOWN -> { oy += (1f - eased) * 0.25f; alpha *= eased }
                    AnimPresetKind.ZOOM_IN -> { scale *= 1.4f - 0.4f * eased; alpha *= eased }
                    AnimPresetKind.ZOOM_OUT -> { scale *= 0.4f + 0.6f * eased; alpha *= eased }
                    else -> alpha *= eased
                }
            }
        }

        if (animLoop != null && animLoop.kind != AnimPresetKind.NONE && animLoop.durationMs > 0L) {
            val phase = ((localMs % animLoop.durationMs).toFloat() / animLoop.durationMs.toFloat()) * 2f * PI.toFloat()
            when (animLoop.kind) {
                AnimPresetKind.PULSE -> scale *= 1f + sin(phase) * 0.08f
                AnimPresetKind.SHAKE -> rot += sin(phase * 2f) * 3.5f
                AnimPresetKind.FLOAT -> oy += sin(phase) * 0.03f
                else -> Unit
            }
        }

        return AnimTransformSample(
            offsetX = ox,
            offsetY = oy,
            scale = scale.coerceIn(0.1f, 4f),
            rotationDeg = rot,
            opacity = alpha.coerceIn(0f, 1f),
            visibleCharsFraction = chars.coerceIn(0f, 1f),
        )
    }

    fun lerpArgb(a: Int, b: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val aa = (a ushr 24) and 0xFF
        val ar = (a ushr 16) and 0xFF
        val ag = (a ushr 8) and 0xFF
        val ab = a and 0xFF
        val ba = (b ushr 24) and 0xFF
        val br = (b ushr 16) and 0xFF
        val bg = (b ushr 8) and 0xFF
        val bb = b and 0xFF
        val oa = (aa + (ba - aa) * f).toInt().coerceIn(0, 255)
        val or_ = (ar + (br - ar) * f).toInt().coerceIn(0, 255)
        val og = (ag + (bg - ag) * f).toInt().coerceIn(0, 255)
        val ob = (ab + (bb - ab) * f).toInt().coerceIn(0, 255)
        return (oa shl 24) or (or_ shl 16) or (og shl 8) or ob
    }

    private fun solveCubicBezierY(t: Float, p1x: Float, p1y: Float, p2x: Float, p2y: Float): Float {
        var u = t
        repeat(8) {
            val x = cubicBezier(u, p1x, p2x) - t
            val dx = cubicBezierDerivative(u, p1x, p2x)
            if (abs(x) < 1e-4f || abs(dx) < 1e-5f) return@repeat
            u = (u - x / dx).coerceIn(0f, 1f)
        }
        return cubicBezier(u, p1y, p2y).coerceIn(-0.5f, 1.5f)
    }

    private fun cubicBezier(u: Float, p1: Float, p2: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * u * p1 + 3f * inv * u * u * p2 + u * u * u
    }

    private fun cubicBezierDerivative(u: Float, p1: Float, p2: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * p1 + 6f * inv * u * (p2 - p1) + 3f * u * u * (1f - p2)
    }
}

/**
 * Bidirectional integral LUT mapper for variable speed curves.
 * Guarantees round-trip `timelineToSource(sourceToTimeline(x))` within ±1 ms.
 */
object SpeedCurveMapper {
    private const val LUT_SAMPLES = 256

    data class LutTable(
        val srcDurationMs: Long,
        val timelineDurationMs: Long,
        val timelineAtSample: DoubleArray,
    )

    fun sampleSpeedAt(curve: SpeedCurve, tNorm: Float): Float {
        val sorted = curve.points.sortedBy { it.tNorm }
        if (sorted.isEmpty()) return 1f
        val u = tNorm.coerceIn(0f, 1f)
        if (u <= sorted.first().tNorm) return sorted.first().speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED)
        if (u >= sorted.last().tNorm) return sorted.last().speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED)
        for (i in 0 until sorted.lastIndex) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (u in a.tNorm..b.tNorm) {
                val span = (b.tNorm - a.tNorm).coerceAtLeast(1e-6f)
                val f = ((u - a.tNorm) / span).coerceIn(0f, 1f)
                val smooth = if (curve.smoothSlowMo) (f * f * (3f - 2f * f)) else f
                return (a.speed + (b.speed - a.speed) * smooth)
                    .coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED)
            }
        }
        return sorted.last().speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED)
    }

    fun buildLut(srcDurationMs: Long, curve: SpeedCurve): LutTable {
        val safeSrc = srcDurationMs.coerceAtLeast(0L)
        val table = DoubleArray(LUT_SAMPLES + 1)
        if (safeSrc == 0L || !curve.isActive()) {
            return LutTable(safeSrc, safeSrc, table)
        }
        val dSrc = safeSrc.toDouble() / LUT_SAMPLES.toDouble()
        var acc = 0.0
        for (i in 1..LUT_SAMPLES) {
            val uMid = (i - 0.5f) / LUT_SAMPLES.toFloat()
            val spd = sampleSpeedAt(curve, uMid).toDouble()
            acc += dSrc / spd
            table[i] = acc
        }
        return LutTable(safeSrc, acc.roundToLong().coerceAtLeast(0L), table)
    }

    fun sourceOffsetToTimelineOffset(srcOffsetMs: Long, srcDurationMs: Long, curve: SpeedCurve?): Long {
        if (curve == null || !curve.isActive() || srcDurationMs <= 0L) return srcOffsetMs.coerceAtLeast(0L)
        if (srcOffsetMs <= 0L) return 0L
        val lut = buildLut(srcDurationMs, curve)
        if (srcOffsetMs >= srcDurationMs) return lut.timelineDurationMs
        val clamped = srcOffsetMs.coerceIn(0L, srcDurationMs)
        val pos = (clamped.toDouble() / srcDurationMs.toDouble()) * LUT_SAMPLES
        val idx = pos.toInt().coerceIn(0, LUT_SAMPLES - 1)
        val frac = pos - idx
        val tl = lut.timelineAtSample[idx] + (lut.timelineAtSample[idx + 1] - lut.timelineAtSample[idx]) * frac
        return tl.roundToLong().coerceIn(0L, lut.timelineDurationMs)
    }

    fun timelineOffsetToSourceOffset(tlOffsetMs: Long, srcDurationMs: Long, curve: SpeedCurve?): Long {
        if (curve == null || !curve.isActive() || srcDurationMs <= 0L) return tlOffsetMs.coerceAtLeast(0L)
        if (tlOffsetMs <= 0L) return 0L
        val lut = buildLut(srcDurationMs, curve)
        if (tlOffsetMs >= lut.timelineDurationMs) return srcDurationMs
        val target = tlOffsetMs.coerceIn(0L, lut.timelineDurationMs).toDouble()
        var lo = 0
        var hi = LUT_SAMPLES
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (lut.timelineAtSample[mid] <= target) lo = mid else hi = mid
        }
        val t0 = lut.timelineAtSample[lo]
        val t1 = lut.timelineAtSample[hi]
        val frac = if (t1 > t0) ((target - t0) / (t1 - t0)).coerceIn(0.0, 1.0) else 0.0
        val u = (lo + frac) / LUT_SAMPLES.toDouble()
        return (u * srcDurationMs.toDouble()).roundToLong().coerceIn(0L, srcDurationMs)
    }

    /**
     * Bakes a clip's [SpeedCurve] into evenly spaced speed samples for C++ evaluation.
     */
    fun bakeSpeedSamples(curve: SpeedCurve, count: Int = 32): List<Float> {
        val n = count.coerceIn(2, 128)
        return List(n) { i -> sampleSpeedAt(curve, i.toFloat() / (n - 1).toFloat()) }
    }
}
