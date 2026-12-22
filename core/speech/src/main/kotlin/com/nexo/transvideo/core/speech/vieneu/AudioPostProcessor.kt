package com.nexo.transvideo.core.speech.vieneu

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class SampleQualityGrade {
  GOOD,
  FAIR,
  POOR,
}

data class AudioSampleQualityReport(
  val durationSec: Float,
  val activeSpeechSec: Float,
  val peakDb: Float,
  val rmsDb: Float,
  val estimatedSnrDb: Float,
  val clippedRatio: Float,
  val grade: SampleQualityGrade,
  val warnings: List<String>,
)

object AudioPostProcessor {
  /**
   * Normalizes speech chunk loudness toward a consistent RMS (~-17 dBFS) while respecting
   * a peak ceiling (~-0.7 dBFS) with soft limiting so multi-chunk and multi-speaker outputs
   * maintain even loudness without clipping.
   */
  fun normalizeLoudness(
    samples: FloatArray,
    targetRms: Float = 0.14f,
    peakCeiling: Float = 0.92f,
    maxGain: Float = 4.5f,
  ): FloatArray {
    if (samples.isEmpty()) return samples
    var sumSq = 0.0
    var activeCount = 0
    var peak = 0f
    for (s in samples) {
      val a = abs(s)
      if (a > peak) peak = a
      if (a >= 0.004f) {
        sumSq += s * s
        activeCount++
      }
    }
    if (peak < 1e-4f || activeCount == 0) return samples

    val activeRms = sqrt(sumSq / activeCount).toFloat()
    if (activeRms < 1e-4f) return samples

    val desiredGain = (targetRms / activeRms).coerceIn(0.25f, maxGain)
    val safeGain = min(desiredGain, peakCeiling / peak)
    if (abs(safeGain - 1.0f) < 0.02f) return samples

    return FloatArray(samples.size) { i ->
      (samples[i] * safeGain).coerceIn(-peakCeiling, peakCeiling)
    }
  }

  /**
   * In-place variant of [normalizeLoudness] to avoid allocating a duplicate PCM buffer.
   */
  fun normalizeLoudnessInPlace(
    samples: FloatArray,
    targetRms: Float = 0.14f,
    peakCeiling: Float = 0.92f,
    maxGain: Float = 4.5f,
  ) {
    if (samples.isEmpty()) return
    var sumSq = 0.0
    var activeCount = 0
    var peak = 0f
    for (s in samples) {
      val a = abs(s)
      if (a > peak) peak = a
      if (a >= 0.004f) {
        sumSq += s * s
        activeCount++
      }
    }
    if (peak < 1e-4f || activeCount == 0) return

    val activeRms = sqrt(sumSq / activeCount).toFloat()
    if (activeRms < 1e-4f) return

    val desiredGain = (targetRms / activeRms).coerceIn(0.25f, maxGain)
    val safeGain = min(desiredGain, peakCeiling / peak)
    if (abs(safeGain - 1.0f) < 0.02f) return

    for (i in samples.indices) {
      samples[i] = (samples[i] * safeGain).coerceIn(-peakCeiling, peakCeiling)
    }
  }

  /**
   * Linear resampling used when combining audio turns from different offline engines
   * (e.g. Piper 16kHz / 22.05kHz, VieNeu Nano 24kHz, VieNeu Turbo 48kHz) into one file.
   */
  fun resampleLinear(samples: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
    if (samples.isEmpty() || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) return samples
    val ratio = dstRate.toDouble() / srcRate.toDouble()
    val outLen = max(1, (samples.size * ratio).toInt())
    val out = FloatArray(outLen)
    val lastIdx = samples.lastIndex
    for (i in 0 until outLen) {
      val srcPos = i / ratio
      val idx = srcPos.toInt().coerceIn(0, lastIdx)
      val frac = (srcPos - idx).toFloat()
      val s0 = samples[idx]
      val s1 = if (idx < lastIdx) samples[idx + 1] else s0
      out[i] = s0 + (s1 - s0) * frac
    }
    return out
  }

  /**
   * Evaluates voice cloning sample quality (duration, active speech, loudness, clipping, SNR)
   * purely offline on decoded mono PCM.
   */
  fun analyzeSampleQuality(audio: DecodedMonoAudio): AudioSampleQualityReport {
    val samples = audio.samples
    val sr = audio.sampleRate.coerceAtLeast(1)
    if (samples.isEmpty()) {
      return AudioSampleQualityReport(
        durationSec = 0f,
        activeSpeechSec = 0f,
        peakDb = -96f,
        rmsDb = -96f,
        estimatedSnrDb = 0f,
        clippedRatio = 0f,
        grade = SampleQualityGrade.POOR,
        warnings = listOf("Tệp âm thanh trống hoặc không giải mã được."),
      )
    }

    val durationSec = samples.size.toFloat() / sr.toFloat()
    var peak = 0f
    var sumSq = 0.0
    var clippedCount = 0
    for (s in samples) {
      val a = abs(s)
      if (a > peak) peak = a
      if (a >= 0.985f) clippedCount++
      sumSq += s * s
    }
    val rms = sqrt(sumSq / samples.size).toFloat()
    val clippedRatio = clippedCount.toFloat() / samples.size.toFloat()

    // Compute 25 ms frame RMS distribution to estimate active speech & SNR
    val frameLen = max(1, (sr * 0.025f).toInt())
    val frameCount = max(1, samples.size / frameLen)
    val frameRms = FloatArray(frameCount)
    for (f in 0 until frameCount) {
      val start = f * frameLen
      val end = min(samples.size, start + frameLen)
      var fSum = 0.0
      for (i in start until end) {
        fSum += samples[i] * samples[i]
      }
      frameRms[f] = sqrt(fSum / max(1, end - start)).toFloat()
    }

    val sortedRms = frameRms.sorted()
    val noiseFloor = sortedRms[(sortedRms.size * 0.05f).toInt().coerceIn(0, sortedRms.lastIndex)]
    val speechLevel = sortedRms[(sortedRms.size * 0.90f).toInt().coerceIn(0, sortedRms.lastIndex)]
    val activeThreshold = max(0.012f, speechLevel * 0.18f)
    val activeFrames = frameRms.count { it >= activeThreshold }
    val activeSpeechSec = (activeFrames * frameLen).toFloat() / sr.toFloat()
    val hasPauseFrames = (frameCount - activeFrames) >= max(2, (frameCount * 0.05f).toInt())

    val peakDb = toDb(peak)
    val rmsDb = toDb(rms)
    val snrDb = if (hasPauseFrames) {
      (toDb(max(speechLevel, 1e-5f)) - toDb(max(noiseFloor, 1e-5f))).coerceIn(0f, 60f)
    } else {
      // Pre-trimmed continuous speech with virtually no silence frames
      24f
    }

    val warnings = mutableListOf<String>()
    if (activeSpeechSec < 2.2f) {
      warnings += "Đoạn giọng nói hơi ngắn (${String.format("%.1f", activeSpeechSec)}s). Khuyên dùng 4–12s."
    } else if (durationSec > 18f) {
      warnings += "Đoạn mẫu khá dài (${String.format("%.1f", durationSec)}s). Hãy cắt còn 5–12s sạch nhất."
    }
    if (clippedRatio >= 0.005f) {
      warnings += "Âm thanh có dấu hiệu bị rè/clip (${String.format("%.1f", clippedRatio * 100f)}%)."
    }
    if (rmsDb < -34f || peakDb < -18f) {
      warnings += "Âm lượng mẫu hơi nhỏ (${String.format("%.0f", rmsDb)} dBFS)."
    }
    if (hasPauseFrames && snrDb < 12f && activeSpeechSec >= 1.5f) {
      warnings += "Nền khá ồn (SNR ~${String.format("%.0f", snrDb)} dB) — nên bật lọc nhiễu Denoiser."
    }

    val grade = when {
      activeSpeechSec < 1.5f || clippedRatio >= 0.02f || (snrDb < 8f && rmsDb < -28f) -> SampleQualityGrade.POOR
      warnings.isNotEmpty() -> SampleQualityGrade.FAIR
      else -> SampleQualityGrade.GOOD
    }

    return AudioSampleQualityReport(
      durationSec = durationSec,
      activeSpeechSec = activeSpeechSec,
      peakDb = peakDb,
      rmsDb = rmsDb,
      estimatedSnrDb = snrDb,
      clippedRatio = clippedRatio,
      grade = grade,
      warnings = warnings,
    )
  }

  private fun toDb(amplitude: Float): Float =
    (20.0 * log10(max(amplitude, 1e-5f).toDouble())).toFloat()
}
