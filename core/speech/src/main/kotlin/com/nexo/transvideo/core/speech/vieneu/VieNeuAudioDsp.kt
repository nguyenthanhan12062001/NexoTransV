package com.nexo.transvideo.core.speech.vieneu

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class DecodedMonoAudio(
  val samples: FloatArray,
  val sampleRate: Int,
)

object VieNeuAudioDsp {
  private const val EDGE_THRESH_DB = -45f
  private const val EDGE_KEEP_S = 0.04f
  private const val EDGE_FADE_S = 0.015f

  fun edgeSilence(
    wav: FloatArray,
    sampleRate: Int,
    threshDb: Float = EDGE_THRESH_DB,
    winS: Float = 0.01f,
  ): Pair<Int, Int> {
    val nSamp = wav.size
    val win = max(1, (winS * sampleRate).toInt())
    val nWin = nSamp / win
    if (nWin == 0) return nSamp to 0

    val threshLin = 10.0.pow((threshDb / 20.0)).toFloat()
    var firstAbove = -1
    var lastAbove = -1
    for (w in 0 until nWin) {
      val base = w * win
      var sumAbs = 0f
      for (k in 0 until win) {
        sumAbs += abs(wav[base + k])
      }
      if (sumAbs / win > threshLin) {
        if (firstAbove < 0) firstAbove = w
        lastAbove = w
      }
    }
    if (firstAbove < 0) return nSamp to 0
    return (firstAbove * win) to (nSamp - (lastAbove + 1) * win)
  }

  fun trimAndFade(
    wav: FloatArray,
    sampleRate: Int,
    threshDb: Float = EDGE_THRESH_DB,
    keepS: Float = EDGE_KEEP_S,
    fadeS: Float = EDGE_FADE_S,
  ): FloatArray {
    if (wav.isEmpty()) return wav
    val (lead, tail) = edgeSilence(wav, sampleRate, threshDb)
    val keep = (keepS * sampleRate).toInt()
    val a = max(0, lead - keep)
    val b = max(a, wav.size - max(0, tail - keep))
    val out = wav.copyOfRange(a, b)
    val n = min((fadeS * sampleRate).toInt(), out.size / 2)
    if (n > 1) {
      for (i in 0 until n) {
        val ramp = (0.5 - 0.5 * cos(PI * i.toDouble() / (n - 1).toDouble())).toFloat()
        out[i] *= ramp
        out[out.size - 1 - i] *= ramp
      }
    } else if (n == 1 && out.size >= 2) {
      out[0] = 0f
      out[out.size - 1] = 0f
    }
    return out
  }

  fun pausePadSamples(
    prevWav: FloatArray,
    nextWav: FloatArray,
    sampleRate: Int,
    pauseSec: Float,
  ): Int {
    val (leadPrev, rawTail) = edgeSilence(prevWav, sampleRate)
    val tail = if (leadPrev == prevWav.size) prevWav.size else rawTail
    val (lead, _) = edgeSilence(nextWav, sampleRate)
    return max(0, (pauseSec * sampleRate).toInt() - tail - lead)
  }

  /**
   * Matches VieNeu-TTS `_preclean_reference_audio` (`top_db = 30`).
   */
  fun trimEdgeSilence(wav: FloatArray, sampleRate: Int, topDb: Float = 30f): FloatArray {
    if (wav.isEmpty() || sampleRate <= 0) return wav
    val frameLen = 2048
    val hopLen = 512
    if (wav.size >= frameLen) {
      val numFrames = 1 + (wav.size - frameLen) / hopLen
      val rms = FloatArray(numFrames)
      var peakRms = 0f
      for (f in 0 until numFrames) {
        val off = f * hopLen
        var sumSq = 0.0
        for (i in 0 until frameLen) {
          val v = wav[off + i].toDouble()
          sumSq += v * v
        }
        val r = sqrt(sumSq / frameLen).toFloat()
        rms[f] = r
        if (r > peakRms) peakRms = r
      }
      if (peakRms > 1e-7f) {
        val thresh = peakRms * 10.0.pow((-topDb / 20.0)).toFloat()
        var first = -1
        var last = -1
        for (f in rms.indices) {
          if (rms[f] > thresh) {
            if (first < 0) first = f
            last = f
          }
        }
        if (first >= 0) {
          val start = max(0, first * hopLen)
          val end = min(wav.size, last * hopLen + frameLen)
          if (end > start) return wav.copyOfRange(start, end)
        }
      }
    }
    var firstNz = -1
    var lastNz = -1
    for (i in wav.indices) {
      if (abs(wav[i]) > 1e-5f) {
        if (firstNz < 0) firstNz = i
        lastNz = i
      }
    }
    if (firstNz < 0) return wav
    val margin = (0.01f * sampleRate).toInt()
    val start = max(0, firstNz - margin)
    val end = min(wav.size, lastNz + 1 + margin)
    return wav.copyOfRange(start, end)
  }

  /**
   * Windowed-sinc resampler with Blackman-windowed low-pass kernel (16 zero-crossings).
   */
  fun resample(input: FloatArray, origSr: Int, targetSr: Int): FloatArray {
    if (origSr == targetSr || input.isEmpty()) return input.copyOf()
    val ratio = targetSr.toDouble() / origSr.toDouble()
    val outLen = max(1, ceil(input.size * ratio).toInt())
    val out = FloatArray(outLen)
    val cutoff = min(1.0, ratio)
    val halfWidth = if (ratio < 1.0) 16.0 / cutoff else 16.0
    val step = origSr.toDouble() / targetSr.toDouble()

    for (i in 0 until outLen) {
      val center = i * step
      val left = max(0, ceil(center - halfWidth).toInt())
      val right = min(input.size - 1, floor(center + halfWidth).toInt())
      var acc = 0.0
      var wSum = 0.0
      for (j in left..right) {
        val d = j - center
        val x = d * cutoff
        val sinc = if (abs(x) < 1e-7) 1.0 else sin(PI * x) / (PI * x)
        val u = d / halfWidth
        val win = if (abs(u) >= 1.0) {
          0.0
        } else {
          0.42 + 0.5 * cos(PI * u) + 0.08 * cos(2.0 * PI * u)
        }
        val k = cutoff * sinc * win
        acc += input[j] * k
        wSum += k
      }
      out[i] = if (wSum > 1e-8) (acc / wSum).toFloat() else 0f
    }
    return out
  }

  /**
   * Pitch-preserving WSOLA time-stretching for waveforms synthesized without native duration control.
   * Uses a periodic Hann window (`w[i] + w[i + half] == 1`) with normalized cross-correlation
   * alignment over a +/-10 ms search window so speech pitch and timbre remain natural.
   */
  fun timeStretch(wav: FloatArray, sampleRate: Int, speed: Float): FloatArray {
    if (wav.isEmpty() || sampleRate <= 0) return wav
    val rate = speed.coerceIn(0.5f, 2.0f)
    if (abs(rate - 1.0f) < 0.02f) return wav

    val rawWin = ((sampleRate * 40) / 1000).coerceAtLeast(64)
    val win = if (rawWin % 2 == 0) rawWin else rawWin + 1
    val hs = win / 2
    if (wav.size < win + hs) {
      val outLen = max(1, (wav.size / rate).toInt())
      val out = FloatArray(outLen)
      for (i in 0 until outLen) {
        val pos = i * rate.toDouble()
        val idx = floor(pos).toInt().coerceIn(0, wav.size - 1)
        val frac = (pos - idx).toFloat()
        val next = wav[min(wav.size - 1, idx + 1)]
        out[i] = (wav[idx] * (1f - frac) + next * frac).coerceIn(-1f, 1f)
      }
      return out
    }

    val hann = FloatArray(win) { i ->
      (0.5 - 0.5 * cos(2.0 * PI * i.toDouble() / win.toDouble())).toFloat()
    }

    val expectedOutLen = max(win, ceil(wav.size.toDouble() / rate.toDouble()).toInt())
    val out = FloatArray(expectedOutLen + win)

    // Copy initial synthesis window
    for (i in 0 until win) {
      out[i] = wav[i] * hann[i]
    }

    val ha = rate.toDouble() * hs.toDouble()
    val searchMax = ((sampleRate * 10) / 1000).coerceAtLeast(16)
    val coarseStep = if (sampleRate >= 32_000) 4 else 2

    var frameIdx = 1
    var outPos = hs
    var maxWritten = win

    while (true) {
      val nominalIn = (frameIdx * ha).toInt()
      if (nominalIn + hs >= wav.size) break

      val minDelta = max(-searchMax, -nominalIn)
      val maxDelta = min(searchMax, wav.size - win - nominalIn)
      var bestDelta = 0

      if (maxDelta > minDelta) {
        fun corrAt(delta: Int): Double {
          val candStart = nominalIn + delta
          var num = 0.0
          var normOut = 0.0
          var normIn = 0.0
          var k = 0
          while (k < hs) {
            val ov = out[outPos + k].toDouble()
            val iv = wav[candStart + k].toDouble()
            num += ov * iv
            normOut += ov * ov
            normIn += iv * iv
            k += 2
          }
          val denom = sqrt(normOut * normIn)
          return if (denom > 1e-9) num / denom else 0.0
        }

        var bestScore = Double.NEGATIVE_INFINITY
        var bestCoarse = minDelta
        var d = minDelta
        while (d <= maxDelta) {
          val s = corrAt(d)
          if (s > bestScore) {
            bestScore = s
            bestCoarse = d
          }
          d += coarseStep
        }
        val fineLo = max(minDelta, bestCoarse - coarseStep)
        val fineHi = min(maxDelta, bestCoarse + coarseStep)
        bestDelta = bestCoarse
        for (fd in fineLo..fineHi) {
          val s = corrAt(fd)
          if (s > bestScore) {
            bestScore = s
            bestDelta = fd
          }
        }
      }

      val srcStart = (nominalIn + bestDelta).coerceIn(0, max(0, wav.size - win))
      val avail = min(win, wav.size - srcStart)
      for (i in 0 until avail) {
        out[outPos + i] += wav[srcStart + i] * hann[i]
      }
      maxWritten = max(maxWritten, outPos + avail)
      outPos += hs
      frameIdx++
      if (outPos + win >= out.size) break
    }

    val finalLen = min(expectedOutLen, maxWritten).coerceAtLeast(1)
    val result = FloatArray(finalLen)
    for (i in 0 until finalLen) {
      val s = out[i]
      result[i] = if (s.isFinite()) s.coerceIn(-1f, 1f) else 0f
    }
    return result
  }

  /**
   * Duration-preserving pitch shift by [semitones] (e.g. -6..+6) using windowed-sinc resampling
   * followed by WSOLA [timeStretch].
   */
  fun pitchShift(wav: FloatArray, sampleRate: Int, semitones: Float): FloatArray {
    if (wav.isEmpty() || sampleRate <= 0) return wav
    val clamped = semitones.coerceIn(-6f, 6f)
    if (abs(clamped) < 0.05f) return wav
    val factor = 2.0.pow(clamped.toDouble() / 12.0)
    val resampledSr = max(8_000, (sampleRate / factor).toInt())
    val shifted = resample(wav, sampleRate, resampledSr)
    return timeStretch(shifted, sampleRate, (1.0 / factor).toFloat())
  }
}

/**
 * In-place radix-2 Cooley-Tukey FFT (`n` must be a power of two).
 */
internal object Radix2Fft {
  fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
    val n = re.size
    var j = 0
    for (i in 1 until n) {
      var bit = n shr 1
      while ((j and bit) != 0) {
        j = j xor bit
        bit = bit shr 1
      }
      j = j xor bit
      if (i < j) {
        val tr = re[i]; re[i] = re[j]; re[j] = tr
        val ti = im[i]; im[i] = im[j]; im[j] = ti
      }
    }
    var len = 2
    val sign = if (inverse) 1.0 else -1.0
    while (len <= n) {
      val ang = sign * 2.0 * PI / len
      val wLenRe = cos(ang)
      val wLenIm = sin(ang)
      val half = len shr 1
      var i = 0
      while (i < n) {
        var wRe = 1.0
        var wIm = 0.0
        for (k in 0 until half) {
          val uIdx = i + k
          val vIdx = uIdx + half
          val vRe = re[vIdx] * wRe - im[vIdx] * wIm
          val vIm = re[vIdx] * wIm + im[vIdx] * wRe
          re[vIdx] = re[uIdx] - vRe
          im[vIdx] = im[uIdx] - vIm
          re[uIdx] += vRe
          im[uIdx] += vIm
          val nextRe = wRe * wLenRe - wIm * wLenIm
          wIm = wRe * wLenIm + wIm * wLenRe
          wRe = nextRe
        }
        i += len
      }
      len = len shl 1
    }
    if (inverse) {
      val invN = 1.0 / n
      for (i in 0 until n) {
        re[i] *= invN
        im[i] *= invN
      }
    }
  }
}

/**
 * Exact real-to-complex FFT & complex-to-real iFFT for arbitrary length `n` (e.g. `1680`) via Bluestein's algorithm.
 */
class BluesteinFft(val n: Int) {
  val halfBins: Int = n / 2 + 1
  private val m: Int = run {
    var p = 1
    while (p < 2 * n - 1) p = p shl 1
    p
  }
  private val wRe = DoubleArray(n)
  private val wIm = DoubleArray(n)
  private val bFftRe = DoubleArray(m)
  private val bFftIm = DoubleArray(m)
  private val aRe = DoubleArray(m)
  private val aIm = DoubleArray(m)

  init {
    for (k in 0 until n) {
      val angle = PI * ((k.toLong() * k.toLong()) % (2L * n)).toDouble() / n.toDouble()
      wRe[k] = cos(-angle)
      wIm[k] = sin(-angle)
    }
    bFftRe[0] = 1.0
    bFftIm[0] = 0.0
    for (k in 1 until n) {
      bFftRe[k] = wRe[k]
      bFftIm[k] = -wIm[k]
      bFftRe[m - k] = wRe[k]
      bFftIm[m - k] = -wIm[k]
    }
    Radix2Fft.fft(bFftRe, bFftIm, inverse = false)
  }

  /**
   * Computes `rfft(realInput)` (`n` samples -> `halfBins` complex bins written to `outRe`, `outIm`).
   */
  fun rfft(realInput: DoubleArray, outRe: DoubleArray, outIm: DoubleArray) {
    aRe.fill(0.0)
    aIm.fill(0.0)
    for (k in 0 until n) {
      val x = realInput[k]
      aRe[k] = x * wRe[k]
      aIm[k] = x * wIm[k]
    }
    Radix2Fft.fft(aRe, aIm, inverse = false)
    for (i in 0 until m) {
      val ar = aRe[i]
      val ai = aIm[i]
      val br = bFftRe[i]
      val bi = bFftIm[i]
      aRe[i] = ar * br - ai * bi
      aIm[i] = ar * bi + ai * br
    }
    Radix2Fft.fft(aRe, aIm, inverse = true)
    for (k in 0 until halfBins) {
      val cr = aRe[k]
      val ci = aIm[k]
      outRe[k] = cr * wRe[k] - ci * wIm[k]
      outIm[k] = cr * wIm[k] + ci * wRe[k]
    }
  }

  /**
   * Computes `irfft` from `halfBins` Hermitian spectrum -> `n` real samples.
   */
  fun irfft(specRe: DoubleArray, specIm: DoubleArray, outReal: DoubleArray) {
    aRe.fill(0.0)
    aIm.fill(0.0)
    for (k in 0 until n) {
      val (sr, si) = if (k < halfBins) {
        specRe[k] to -specIm[k]
      } else {
        val sym = n - k
        specRe[sym] to specIm[sym]
      }
      aRe[k] = sr * wRe[k] - si * wIm[k]
      aIm[k] = sr * wIm[k] + si * wRe[k]
    }
    Radix2Fft.fft(aRe, aIm, inverse = false)
    for (i in 0 until m) {
      val ar = aRe[i]
      val ai = aIm[i]
      val br = bFftRe[i]
      val bi = bFftIm[i]
      aRe[i] = ar * br - ai * bi
      aIm[i] = ar * bi + ai * br
    }
    Radix2Fft.fft(aRe, aIm, inverse = true)
    val invN = 1.0 / n.toDouble()
    for (k in 0 until n) {
      val cr = aRe[k]
      val ci = aIm[k]
      outReal[k] = (cr * wRe[k] - ci * wIm[k]) * invN
    }
  }
}

/**
 * Kaldi 80-mel log-filterbank extractor matching `kaldi_native_fbank` / `torchaudio.compliance.kaldi.fbank`:
 * 16 kHz, 25 ms frame length (400), 10 ms shift (160), 512 FFT, povey window, preemphasis 0.97,
 * remove DC offset, snip_edges=true, mean-normalized per mel bin.
 */
object KaldiFbank {
  const val SAMPLE_RATE = 16_000
  const val NUM_MELS = 80
  private const val WIN_SIZE = 400
  private const val WIN_SHIFT = 160
  private const val FFT_SIZE = 512
  private const val NUM_FFT_BINS = FFT_SIZE / 2 + 1 // 257
  private const val PREEMPH = 0.97f
  private const val LOW_FREQ = 20.0
  private const val HIGH_FREQ = 8000.0
  private const val LOG_FLOOR = 1.1920929e-7

  private val poveyWindow = FloatArray(WIN_SIZE) { n ->
    (0.5 - 0.5 * cos(2.0 * PI * n / (WIN_SIZE - 1).toDouble())).pow(0.85).toFloat()
  }

  private val melWeights: Array<FloatArray> by lazy {
    val melLow = 1127.0 * ln(1.0 + LOW_FREQ / 700.0)
    val melHigh = 1127.0 * ln(1.0 + HIGH_FREQ / 700.0)
    val melDelta = (melHigh - melLow) / (NUM_MELS + 1)
    val fftBinWidth = SAMPLE_RATE.toDouble() / FFT_SIZE.toDouble()

    Array(NUM_MELS) { m ->
      val leftMel = melLow + m * melDelta
      val centerMel = melLow + (m + 1) * melDelta
      val rightMel = melLow + (m + 2) * melDelta
      FloatArray(NUM_FFT_BINS) { k ->
        val freq = k * fftBinWidth
        val mel = 1127.0 * ln(1.0 + freq / 700.0)
        val upSlope = (mel - leftMel) / (centerMel - leftMel)
        val downSlope = (rightMel - mel) / (rightMel - centerMel)
        max(0.0, min(upSlope, downSlope)).toFloat()
      }
    }
  }

  fun extractSpeakerFbank(waveform: FloatArray, sampleRate: Int, meanNorm: Boolean = true): Pair<FloatArray, Int> {
    val wav16 = if (sampleRate == SAMPLE_RATE) waveform else VieNeuAudioDsp.resample(waveform, sampleRate, SAMPLE_RATE)
    require(wav16.size >= WIN_SIZE) {
      "Audio too short for speaker fbank (${wav16.size} samples @ $SAMPLE_RATE Hz < $WIN_SIZE)."
    }
    val numFrames = 1 + (wav16.size - WIN_SIZE) / WIN_SHIFT
    val out = FloatArray(numFrames * NUM_MELS)

    val frame = FloatArray(WIN_SIZE)
    val re = DoubleArray(FFT_SIZE)
    val im = DoubleArray(FFT_SIZE)
    val power = FloatArray(NUM_FFT_BINS)
    val weights = melWeights

    for (f in 0 until numFrames) {
      val off = f * WIN_SHIFT
      var mean = 0.0
      for (i in 0 until WIN_SIZE) {
        val v = wav16[off + i]
        frame[i] = v
        mean += v
      }
      val dc = (mean / WIN_SIZE).toFloat()
      for (i in 0 until WIN_SIZE) {
        frame[i] -= dc
      }
      for (i in WIN_SIZE - 1 downTo 1) {
        frame[i] -= PREEMPH * frame[i - 1]
      }
      frame[0] *= (1f - PREEMPH)

      re.fill(0.0)
      im.fill(0.0)
      for (i in 0 until WIN_SIZE) {
        re[i] = (frame[i] * poveyWindow[i]).toDouble()
      }
      Radix2Fft.fft(re, im, inverse = false)
      for (k in 0 until NUM_FFT_BINS) {
        power[k] = (re[k] * re[k] + im[k] * im[k]).toFloat()
      }

      val rowBase = f * NUM_MELS
      for (m in 0 until NUM_MELS) {
        val w = weights[m]
        var energy = 0.0
        for (k in 0 until NUM_FFT_BINS) {
          if (w[k] > 0f) energy += w[k] * power[k]
        }
        out[rowBase + m] = ln(max(energy, LOG_FLOOR)).toFloat()
      }
    }

    if (meanNorm && numFrames > 0) {
      val colMean = DoubleArray(NUM_MELS)
      for (f in 0 until numFrames) {
        val rowBase = f * NUM_MELS
        for (m in 0 until NUM_MELS) {
          colMean[m] += out[rowBase + m]
        }
      }
      for (m in 0 until NUM_MELS) {
        colMean[m] /= numFrames.toDouble()
      }
      for (f in 0 until numFrames) {
        val rowBase = f * NUM_MELS
        for (m in 0 until NUM_MELS) {
          out[rowBase + m] = (out[rowBase + m] - colMean[m]).toFloat()
        }
      }
    }

    return out to numFrames
  }
}
