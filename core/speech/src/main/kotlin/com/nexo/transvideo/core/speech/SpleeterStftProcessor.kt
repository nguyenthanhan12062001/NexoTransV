package com.nexo.transvideo.core.speech

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Pure-Kotlin STFT / iSTFT (n_fft = 4096, hop = 1024, Hann window), Wiener ratio masking,
 * and linear resampling helpers for Spleeter 2-stems ONNX inference.
 * Zero Android or ONNX Runtime dependencies so DSP math is fast and JVM-testable.
 */
object SpleeterStftProcessor {

    const val TARGET_SAMPLE_RATE = 44_100
    const val N_FFT = 4_096
    const val HOP_LENGTH = 1_024
    const val FREQ_BINS = N_FFT / 2 + 1 // 2049
    const val MODEL_FREQ_BINS = 1_024
    const val CHUNK_FRAMES = 512

    private val hannWindow: FloatArray by lazy {
        FloatArray(N_FFT) { i ->
            (0.5 * (1.0 - cos((2.0 * PI * i) / N_FFT))).toFloat()
        }
    }

    private val bitReverseTable: IntArray by lazy {
        val bits = Integer.numberOfTrailingZeros(N_FFT)
        IntArray(N_FFT) { i ->
            var x = i
            var rev = 0
            for (b in 0 until bits) {
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            rev
        }
    }

    class StftResult(
        val real: FloatArray, // [numFrames * FREQ_BINS]
        val imag: FloatArray, // [numFrames * FREQ_BINS]
        val numFrames: Int,
    ) {
        fun magnitude(frame: Int, bin: Int): Float {
            val idx = frame * FREQ_BINS + bin
            val re = real[idx]
            val im = imag[idx]
            return kotlin.math.sqrt(re * re + im * im)
        }
    }

    /**
     * Computes centered STFT matching Deezer Spleeter framing (`pad = N_FFT / 2`, `hop = 1024`).
     */
    fun stft(samples: FloatArray, numFramesOverride: Int? = null): StftResult {
        val pad = N_FFT / 2
        val paddedLen = samples.size + 2 * pad
        val computedFrames = max(1, (paddedLen - N_FFT) / HOP_LENGTH + 1)
        val numFrames = numFramesOverride ?: computedFrames

        val realOut = FloatArray(numFrames * FREQ_BINS)
        val imagOut = FloatArray(numFrames * FREQ_BINS)
        val fftRe = DoubleArray(N_FFT)
        val fftIm = DoubleArray(N_FFT)
        val win = hannWindow

        for (frame in 0 until numFrames) {
            val start = frame * HOP_LENGTH - pad
            for (i in 0 until N_FFT) {
                val srcIdx = start + i
                val s = if (srcIdx in samples.indices) samples[srcIdx] else 0f
                fftRe[i] = (s * win[i]).toDouble()
                fftIm[i] = 0.0
            }
            fftInPlace(fftRe, fftIm, inverse = false)
            val base = frame * FREQ_BINS
            for (k in 0 until FREQ_BINS) {
                realOut[base + k] = fftRe[k].toFloat()
                imagOut[base + k] = fftIm[k].toFloat()
            }
        }
        return StftResult(realOut, imagOut, numFrames)
    }

    /**
     * Computes overlap-add inverse STFT with Hann window normalization for exact reconstruction.
     */
    fun istft(
        real: FloatArray,
        imag: FloatArray,
        numFrames: Int,
        outLength: Int,
    ): FloatArray {
        val pad = N_FFT / 2
        val paddedLen = outLength + 2 * pad
        val outBuf = DoubleArray(paddedLen)
        val winSum = DoubleArray(paddedLen)
        val fftRe = DoubleArray(N_FFT)
        val fftIm = DoubleArray(N_FFT)
        val win = hannWindow

        for (frame in 0 until numFrames) {
            val base = frame * FREQ_BINS
            for (k in 0 until FREQ_BINS) {
                fftRe[k] = real[base + k].toDouble()
                fftIm[k] = imag[base + k].toDouble()
            }
            // Hermitian symmetry for real-valued output signal
            for (k in 1 until N_FFT / 2) {
                fftRe[N_FFT - k] = fftRe[k]
                fftIm[N_FFT - k] = -fftIm[k]
            }
            fftInPlace(fftRe, fftIm, inverse = true)
            val start = frame * HOP_LENGTH
            for (i in 0 until N_FFT) {
                val dst = start + i
                if (dst in 0 until paddedLen) {
                    val w = win[i].toDouble()
                    outBuf[dst] += fftRe[i] * w
                    winSum[dst] += w * w
                }
            }
        }

        val result = FloatArray(outLength)
        for (i in 0 until outLength) {
            val norm = winSum[i + pad]
            result[i] = if (norm > 1e-8) {
                (outBuf[i + pad] / norm).toFloat().coerceIn(-1f, 1f)
            } else {
                0f
            }
        }
        return result
    }

    /**
     * Soft Wiener ratio masks:
     * `vRatio = v^2 / (v^2 + a^2 + eps)`, `aRatio = a^2 / (v^2 + a^2 + eps)`.
     */
    fun computeWienerMasks(
        vocalsMag: FloatArray,
        accompanimentMag: FloatArray,
        epsilon: Float = 1e-10f,
    ): Pair<FloatArray, FloatArray> {
        val len = minOf(vocalsMag.size, accompanimentMag.size)
        val vOut = FloatArray(len)
        val aOut = FloatArray(len)
        for (i in 0 until len) {
            val v = max(0f, vocalsMag[i])
            val a = max(0f, accompanimentMag[i])
            val v2 = v * v
            val a2 = a * a
            val denom = v2 + a2 + epsilon
            vOut[i] = (v2 / denom).coerceIn(0f, 1f)
            aOut[i] = (a2 / denom).coerceIn(0f, 1f)
        }
        return vOut to aOut
    }

    fun resampleLinear(samples: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (samples.isEmpty() || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) {
            return samples
        }
        val ratio = dstRate.toDouble() / srcRate.toDouble()
        val outLen = max(1, (samples.size * ratio).toInt())
        val out = FloatArray(outLen)
        val maxIdx = samples.lastIndex
        for (i in 0 until outLen) {
            val pos = i.toDouble() / ratio
            val i0 = pos.toInt().coerceIn(0, maxIdx)
            val i1 = (i0 + 1).coerceAtMost(maxIdx)
            val frac = (pos - i0).toFloat()
            out[i] = samples[i0] + (samples[i1] - samples[i0]) * frac
        }
        return out
    }

    internal fun fftInPlace(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        require(n == N_FFT && im.size == N_FFT) { "FFT buffer must have length $N_FFT" }
        val br = bitReverseTable
        for (i in 0 until n) {
            val j = br[i]
            if (j > i) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }

        val angleSign = if (inverse) 2.0 * PI else -2.0 * PI
        var size = 2
        while (size <= n) {
            val half = size ushr 1
            val step = angleSign / size
            val wStepRe = cos(step)
            val wStepIm = sin(step)
            var start = 0
            while (start < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until half) {
                    val i0 = start + k
                    val i1 = i0 + half
                    val tRe = wRe * re[i1] - wIm * im[i1]
                    val tIm = wRe * im[i1] + wIm * re[i1]
                    re[i1] = re[i0] - tRe
                    im[i1] = im[i0] - tIm
                    re[i0] += tRe
                    im[i0] += tIm
                    val nextWRe = wRe * wStepRe - wIm * wStepIm
                    wIm = wRe * wStepIm + wIm * wStepRe
                    wRe = nextWRe
                }
                start += size
            }
            size = size shl 1
        }

        if (inverse) {
            val invN = 1.0 / n.toDouble()
            for (i in 0 until n) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }
}
