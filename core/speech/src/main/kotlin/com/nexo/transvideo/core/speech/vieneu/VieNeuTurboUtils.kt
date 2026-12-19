package com.nexo.transvideo.core.speech.vieneu

import java.util.Random
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Sliding-window repetition-penalty history (`rep_history.py`), frame caps & babble guard
 * (`core_utils.py`), speaker anchor math, and sampling helpers for VieNeu-TTS v3 Turbo ONNX.
 */
class RepetitionHistory(
  val nChannels: Int,
  val window: Int = DEFAULT_REP_WINDOW,
) {
  companion object {
    const val DEFAULT_REP_WINDOW = 64
  }

  class ChannelWindow(private val window: Int) {
    private val seen = LinkedHashMap<Int, Int>()
    private val order = ArrayDeque<Int>()

    fun add(code: Int) {
      seen[code] = (seen[code] ?: 0) + 1
      if (window > 0) {
        order.addLast(code)
        if (order.size > window) {
          val old = order.removeFirst()
          val count = seen[old] ?: 0
          if (count <= 1) {
            seen.remove(old)
          } else {
            seen[old] = count - 1
          }
        }
      }
    }

    fun uniqueCodes(): Set<Int> = seen.keys

    val size: Int get() = seen.size

    fun isNotEmpty(): Boolean = seen.isNotEmpty()
  }

  private val channels = Array(nChannels) { ChannelWindow(window) }

  operator fun get(ch: Int): ChannelWindow = channels[ch]
}

data class BabbleEvaluation(
  val suspect: Boolean,
  val syllables: Int,
  val bursts: Int,
  val nFrames: Int,
)

object VieNeuTurboUtils {
  const val SAMPLE_RATE = 48_000
  const val CODEC_SAMPLES_PER_FRAME = 3840
  const val ENCODER_PAD_CODE = 455

  const val MAX_FRAMES_PER_PHONE = 2.0
  const val FRAME_CAP_SLACK = 24
  const val SINGLE_WORD_MAX_FRAMES = 13
  const val SYLLABLE_CAP_PER_EXTRA = 5
  const val SYLLABLE_CAP_MAX_SYL = 4
  const val SINGLE_WORD_MAX_PHONES = 24

  const val BABBLE_MAX_SYLLABLES = 3
  const val BABBLE_MAX_RETRIES = 2
  private const val BURST_THRESH_DB = -18.0
  private const val BURST_MIN_GAP_MS = 60
  private const val BURST_MIN_MS = 30

  private val frameMarkupRegex = Regex("""<\|emotion_\d+\|>|</?en>""")
  private val ipaVowels = setOf(
    'a', 'e', 'i', 'o', 'u', 'y',
    'æ', 'ɐ', 'ɑ', 'ɒ', 'ɔ', 'ə', 'ɘ', 'ɛ', 'ɜ', 'ɤ', 'ɯ', 'ɵ', 'ø', 'œ',
    'ʉ', 'ʊ', 'ʌ', 'ɪ', 'ɨ', 'ɚ', 'ɝ', 'ᵻ', 'ᵿ',
  )

  fun padToCodecFrame(wav: FloatArray, sr: Int = SAMPLE_RATE): FloatArray {
    if (sr != SAMPLE_RATE || wav.size % CODEC_SAMPLES_PER_FRAME == 0) {
      return wav
    }
    val rem = wav.size % CODEC_SAMPLES_PER_FRAME
    val out = FloatArray(wav.size + (CODEC_SAMPLES_PER_FRAME - rem))
    wav.copyInto(out)
    return out
  }

  fun stripEncoderPadFrame(codes: List<IntArray>?): List<IntArray>? {
    if (codes == null) return null
    if (codes.size > 1 && codes.last().isNotEmpty() && codes.last()[0] == ENCODER_PAD_CODE) {
      return codes.subList(0, codes.size - 1)
    }
    return codes
  }

  fun isCueOnly(phonemes: String): Boolean {
    if (!phonemes.contains("<|emotion_")) return false
    val stripped = frameMarkupRegex.replace(phonemes, "")
    return stripped.none { it.isLetter() }
  }

  fun syllableCount(phonemes: String): Int {
    val stripped = frameMarkupRegex.replace(phonemes, "")
    if (stripped.isBlank()) return 0
    var total = 0
    for (tok in stripped.trim().split(Regex("""\s+"""))) {
      if (tok.isEmpty()) continue
      var groups = 0
      var inV = false
      var consonantSeen = true
      var hasLetter = false
      for (ch in tok) {
        if (ch.isLetter()) hasLetter = true
        when {
          ch in ipaVowels -> {
            if (!inV && consonantSeen) {
              groups++
            }
            inV = true
            consonantSeen = false
          }
          ch == 'ː' || ch == 'ˈ' || ch == 'ˌ' || ch.isDigit() -> {
            if ((ch == 'ˈ' || ch == 'ˌ') && groups > 0) {
              inV = false
              consonantSeen = true
            } else {
              inV = false
            }
          }
          else -> {
            inV = false
            consonantSeen = true
          }
        }
      }
      if (hasLetter) {
        total += maxOf(1, groups)
      }
    }
    return total
  }

  fun maxExpectedFrames(phonemes: String): Int {
    val stripped = frameMarkupRegex.replace(phonemes, "")
    val effLen = stripped.length
    var cap = FRAME_CAP_SLACK + ceil(MAX_FRAMES_PER_PHONE * effLen).toInt()
    if (isCueOnly(phonemes)) {
      return minOf(cap, SINGLE_WORD_MAX_FRAMES)
    }
    if (!phonemes.contains("<|emotion_")) {
      val syl = maxOf(1, syllableCount(phonemes))
      if (syl <= SYLLABLE_CAP_MAX_SYL && effLen <= SINGLE_WORD_MAX_PHONES * syl) {
        cap = minOf(cap, SINGLE_WORD_MAX_FRAMES + SYLLABLE_CAP_PER_EXTRA * (syl - 1))
      }
    }
    return cap
  }

  fun countSpeechBursts(wav: FloatArray, sr: Int): Int {
    val hop = maxOf(1, (sr * 0.010).toInt())
    val n = wav.size / hop
    if (n == 0) return 0
    val env = DoubleArray(n)
    var peak = 0.0
    for (w in 0 until n) {
      val base = w * hop
      var sqSum = 0.0
      for (i in 0 until hop) {
        val v = wav[base + i].toDouble()
        sqSum += v * v
      }
      val rms = sqrt(sqSum / hop)
      env[w] = rms
      if (rms > peak) peak = rms
    }
    if (peak <= 1e-6) return 0

    val thresh = peak * 10.0.pow(BURST_THRESH_DB / 20.0)
    val minGap = maxOf(1, BURST_MIN_GAP_MS / 10)
    val minLen = maxOf(1, BURST_MIN_MS / 10)

    var bursts = 0
    var start = -1
    var lastOn = -1
    for (i in 0 until n) {
      if (env[i] > thresh) {
        if (start < 0) {
          start = i
        } else if (i - lastOn > minGap) {
          if (lastOn - start + 1 >= minLen) bursts++
          start = i
        }
        lastOn = i
      }
    }
    if (start >= 0 && (lastOn - start + 1) >= minLen) {
      bursts++
    }
    return bursts
  }

  fun babbleSuspect(
    wav: FloatArray,
    sr: Int,
    phonemes: String,
    capFrames: Int,
    nFrames: Int? = null,
    framesPerSec: Double = 12.5,
  ): BabbleEvaluation {
    val frames = nFrames ?: ((wav.size / (sr / framesPerSec)).roundToInt())
    if (isCueOnly(phonemes)) {
      return BabbleEvaluation(
        suspect = frames >= capFrames - 1,
        syllables = 0,
        bursts = 0,
        nFrames = frames,
      )
    }
    val syl = syllableCount(phonemes)
    if (syl == 0 || syl > BABBLE_MAX_SYLLABLES || phonemes.contains("<|emotion_")) {
      return BabbleEvaluation(suspect = false, syllables = syl, bursts = 0, nFrames = 0)
    }
    val bursts = countSpeechBursts(wav, sr)
    val hitCap = syl <= 2 && frames >= capFrames - 1
    return BabbleEvaluation(
      suspect = (bursts > syl) || hitCap,
      syllables = syl,
      bursts = bursts,
      nFrames = frames,
    )
  }

  fun babblePrefer(newEval: BabbleEvaluation, oldEval: BabbleEvaluation): Boolean {
    if (newEval.suspect != oldEval.suspect) return !newEval.suspect
    return newEval.bursts < oldEval.bursts ||
      (newEval.bursts == oldEval.bursts && newEval.nFrames < oldEval.nFrames)
  }

  /**
   * Projects 192-d `speaker_emb` to hidden dim `H` via `xvec_w (H x spkDim) + xvec_b`, followed
   * by LayerNorm matching NumPy (`ddof = 0`): `(v - mean) / sqrt(var + eps) * lnW + lnB`.
   */
  fun speakerAnchor(
    speakerEmb: FloatArray,
    xvecW: FloatArray,
    xvecB: FloatArray,
    lnW: FloatArray,
    lnB: FloatArray,
    lnEps: Float,
    hiddenSize: Int,
    spkDim: Int,
  ): FloatArray {
    require(speakerEmb.size == spkDim) { "Expected speaker_emb dim=$spkDim, got ${speakerEmb.size}" }
    require(speakerEmb.any { it != 0f }) { "speaker_emb is all-zero — not a valid speaker anchor." }
    require(xvecW.size == hiddenSize * spkDim) { "Invalid xvec_w size: ${xvecW.size}" }

    val proj = FloatArray(hiddenSize)
    var sum = 0.0
    for (h in 0 until hiddenSize) {
      val rowOff = h * spkDim
      var dot = xvecB[h].toDouble()
      for (j in 0 until spkDim) {
        dot += speakerEmb[j].toDouble() * xvecW[rowOff + j].toDouble()
      }
      val fv = dot.toFloat()
      proj[h] = fv
      sum += dot
    }
    val mean = sum / hiddenSize
    var varSum = 0.0
    for (h in 0 until hiddenSize) {
      val d = proj[h] - mean
      varSum += d * d
    }
    val invStd = 1.0 / sqrt(varSum / hiddenSize + lnEps.toDouble())
    val out = FloatArray(hiddenSize)
    for (h in 0 until hiddenSize) {
      val norm = (proj[h] - mean) * invStd
      out[h] = (norm * lnW[h] + lnB[h]).toFloat()
    }
    return out
  }

  /**
   * Sampling over a single logit vector (`[vocabSize]`):
   * repetition penalty -> temperature -> top_k -> sort descending -> softmax -> top_p nucleus -> draw.
   */
  fun sampleLogits(
    rawLogits: FloatArray,
    temperature: Float,
    topK: Int,
    topP: Float,
    repPen: Float,
    prevCodes: Set<Int>?,
    rng: Random,
  ): Int {
    val vSize = rawLogits.size
    val logits = if (abs(repPen - 1.0f) > 1e-6f && !prevCodes.isNullOrEmpty()) {
      rawLogits.copyOf().also { arr ->
        for (idx in prevCodes) {
          if (idx in 0 until vSize) {
            val s = arr[idx]
            arr[idx] = if (s < 0f) s * repPen else s / repPen
          }
        }
      }
    } else {
      rawLogits
    }

    if (temperature <= 0f) {
      var bestIdx = 0
      var bestVal = logits[0]
      for (i in 1 until vSize) {
        if (logits[i] > bestVal) {
          bestVal = logits[i]
          bestIdx = i
        }
      }
      return bestIdx
    }

    val invTemp = 1.0f / temperature
    val k = if (topK in 1 until vSize) topK else vSize

    // Select top-k candidate indices without sorting full vocab when k < vSize
    val candIdx = IntArray(k)
    val candVal = FloatArray(k)
    if (k == vSize) {
      for (i in 0 until vSize) {
        candIdx[i] = i
        candVal[i] = logits[i] * invTemp
      }
    } else {
      // Maintain a simple min-heap of size k
      for (i in 0 until k) {
        candIdx[i] = i
        candVal[i] = logits[i] * invTemp
      }
      for (i in k / 2 - 1 downTo 0) {
        siftDownMin(candIdx, candVal, i, k)
      }
      for (i in k until vSize) {
        val v = logits[i] * invTemp
        if (v > candVal[0]) {
          candIdx[0] = i
          candVal[0] = v
          siftDownMin(candIdx, candVal, 0, k)
        }
      }
    }

    // Sort the k candidates descending by value
    val order = Array(k) { it }
    order.sortWith { a, b -> candVal[b].compareTo(candVal[a]) }

    val maxLogit = candVal[order[0]].toDouble()
    val probs = DoubleArray(k)
    var probSum = 0.0
    for (i in 0 until k) {
      val e = exp(candVal[order[i]].toDouble() - maxLogit)
      probs[i] = e
      probSum += e
    }
    if (probSum <= 0.0 || !probSum.isFinite()) {
      return candIdx[order[0]]
    }
    for (i in 0 until k) {
      probs[i] /= probSum
    }

    var activeCount = k
    if (topP > 0f && topP < 1.0f) {
      var cum = 0.0
      var keepSum = 0.0
      var kept = 0
      for (i in 0 until k) {
        val p = probs[i]
        if (cum < topP.toDouble()) {
          kept = i + 1
          keepSum += p
          cum += p
        } else {
          break
        }
      }
      activeCount = maxOf(1, kept)
      if (keepSum > 0.0) {
        for (i in 0 until activeCount) {
          probs[i] /= keepSum
        }
      }
    }

    var draw = rng.nextDouble()
    for (i in 0 until activeCount) {
      draw -= probs[i]
      if (draw <= 0.0) {
        return candIdx[order[i]]
      }
    }
    return candIdx[order[activeCount - 1]]
  }

  private fun siftDownMin(idxHeap: IntArray, valHeap: FloatArray, start: Int, size: Int) {
    var root = start
    while (true) {
      val left = root * 2 + 1
      if (left >= size) break
      val right = left + 1
      val smallest = if (right < size && valHeap[right] < valHeap[left]) right else left
      if (valHeap[smallest] < valHeap[root]) {
        val tmpV = valHeap[root]
        valHeap[root] = valHeap[smallest]
        valHeap[smallest] = tmpV
        val tmpI = idxHeap[root]
        idxHeap[root] = idxHeap[smallest]
        idxHeap[smallest] = tmpI
        root = smallest
      } else {
        break
      }
    }
  }
}
