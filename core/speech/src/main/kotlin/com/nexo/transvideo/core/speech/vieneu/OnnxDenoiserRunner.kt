package com.nexo.transvideo.core.speech.vieneu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin + ONNX Runtime port of `onnx_denoiser.py` (resemble-enhance denoise core).
 * Processes audio at 44,100 Hz with STFT (`N_FFT=1680, HOP=420`, periodic Hann window, center reflect pad).
 */
class OnnxDenoiserRunner(
  denoiserModelFile: File,
  private val env: OrtEnvironment,
  sessionOptions: OrtSession.SessionOptions,
) : AutoCloseable {
  companion object {
    const val N_FFT = 1680
    const val HOP = 420
    const val WAV_RATE = 44_100
    const val FREQ_BINS = N_FFT / 2 + 1 // 841
    private const val NPAD = 441
  }

  private val session: OrtSession = env.createSession(denoiserModelFile.absolutePath, sessionOptions)
  private val fft = BluesteinFft(N_FFT)
  private val hann = FloatArray(N_FFT) { n ->
    (0.5 - 0.5 * cos(2.0 * PI * n / N_FFT.toDouble())).toFloat()
  }
  private val hannSq = FloatArray(N_FFT) { n -> hann[n] * hann[n] }

  fun denoise(wav: FloatArray, sampleRate: Int): FloatArray {
    if (wav.isEmpty()) return wav
    val wav44 = if (sampleRate == WAV_RATE) wav.copyOf() else VieNeuAudioDsp.resample(wav, sampleRate, WAV_RATE)
    val origLen = wav44.size

    var absMax = 1e-7f
    for (s in wav44) {
      val a = abs(s)
      if (a > absMax) absMax = a
    }

    val padded = FloatArray(origLen + NPAD)
    for (i in 0 until origLen) {
      padded[i] = wav44[i] / absMax
    }

    val outNormalized = forward(padded)
    return FloatArray(origLen) { i -> outNormalized[i] * absMax }
  }

  private fun forward(x: FloatArray): FloatArray {
    var peak = 1e-7f
    for (s in x) {
      val a = abs(s)
      if (a > peak) peak = a
    }
    val normX = FloatArray(x.size) { x[it] / peak }

    // Center reflect pad + STFT
    val pad = N_FFT / 2 // 840
    val xp = reflectPad(normX, pad)
    val totalFrames = 1 + (xp.size - N_FFT) / HOP
    val tFrames = max(1, totalFrames - 1) // drop last frame (matches python _stft)

    val mag = FloatArray(FREQ_BINS * tFrames)
    val cosArr = FloatArray(FREQ_BINS * tFrames)
    val sinArr = FloatArray(FREQ_BINS * tFrames)

    val frameDouble = DoubleArray(N_FFT)
    val specRe = DoubleArray(FREQ_BINS)
    val specIm = DoubleArray(FREQ_BINS)

    for (t in 0 until tFrames) {
      val off = t * HOP
      for (n in 0 until N_FFT) {
        frameDouble[n] = (xp[off + n] * hann[n]).toDouble()
      }
      fft.rfft(frameDouble, specRe, specIm)
      for (f in 0 until FREQ_BINS) {
        val idx = f * tFrames + t
        val re = specRe[f]
        val im = specIm[f]
        val m = sqrt(re * re + im * im).toFloat()
        val phi = atan2(im, re)
        mag[idx] = m
        cosArr[idx] = cos(phi).toFloat()
        sinArr[idx] = sin(phi).toFloat()
      }
    }

    val shape = longArrayOf(1L, FREQ_BINS.toLong(), tFrames.toLong())
    val magTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(mag), shape)
    val cosTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(cosArr), shape)
    val sinTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(sinArr), shape)

    val sepMag: FloatArray
    val sepCos: FloatArray
    val sepSin: FloatArray
    try {
      val inputs = mapOf("mag" to magTensor, "cos" to cosTensor, "sin" to sinTensor)
      session.run(inputs).use { res ->
        val t0 = res[0] as OnnxTensor
        val t1 = res[1] as OnnxTensor
        val t2 = res[2] as OnnxTensor
        sepMag = FloatArray(t0.floatBuffer.remaining()).also { t0.floatBuffer.get(it) }
        sepCos = FloatArray(t1.floatBuffer.remaining()).also { t1.floatBuffer.get(it) }
        sepSin = FloatArray(t2.floatBuffer.remaining()).also { t2.floatBuffer.get(it) }
      }
    } finally {
      magTensor.close()
      cosTensor.close()
      sinTensor.close()
    }

    return istft(sepMag, sepCos, sepSin, tFrames, normX.size)
  }

  private fun istft(
    sepMag: FloatArray,
    sepCos: FloatArray,
    sepSin: FloatArray,
    tFrames: Int,
    outLen: Int,
  ): FloatArray {
    // Replicate-pad last frame -> T = tFrames + 1
    val tOut = tFrames + 1
    val sigLen = N_FFT + HOP * (tOut - 1)
    val out = FloatArray(sigLen)
    val wsum = FloatArray(sigLen)

    val frameTime = DoubleArray(N_FFT)
    val specRe = DoubleArray(FREQ_BINS)
    val specIm = DoubleArray(FREQ_BINS)

    for (t in 0 until tOut) {
      val srcT = min(t, tFrames - 1)
      for (f in 0 until FREQ_BINS) {
        val idx = f * tFrames + srcT
        val m = sepMag[idx].toDouble()
        specRe[f] = m * sepCos[idx].toDouble()
        specIm[f] = m * sepSin[idx].toDouble()
      }
      fft.irfft(specRe, specIm, frameTime)
      val off = t * HOP
      for (n in 0 until N_FFT) {
        out[off + n] += (frameTime[n] * hann[n]).toFloat()
        wsum[off + n] += hannSq[n]
      }
    }

    val pad = N_FFT / 2
    val validLen = max(0, sigLen - 2 * pad)
    val result = FloatArray(outLen)
    val copyLen = min(outLen, validLen)
    for (i in 0 until copyLen) {
      val idx = pad + i
      result[i] = out[idx] / max(wsum[idx], 1e-11f)
    }
    return result
  }

  private fun reflectPad(x: FloatArray, pad: Int): FloatArray {
    val n = x.size
    val out = FloatArray(n + 2 * pad)
    for (i in 0 until n) out[pad + i] = x[i]
    for (i in 1..pad) {
      val leftSrc = if (n > 1) i % (2 * (n - 1)) else 0
      val mappedLeft = if (leftSrc < n) leftSrc else 2 * (n - 1) - leftSrc
      out[pad - i] = x[mappedLeft]

      val rightSrc = if (n > 1) (n - 1 - (i % (2 * (n - 1)))) else 0
      val mappedRight = if (rightSrc >= 0) rightSrc else -rightSrc
      out[pad + n - 1 + i] = x[min(n - 1, mappedRight)]
    }
    return out
  }

  override fun close() {
    runCatching { session.close() }
  }
}
