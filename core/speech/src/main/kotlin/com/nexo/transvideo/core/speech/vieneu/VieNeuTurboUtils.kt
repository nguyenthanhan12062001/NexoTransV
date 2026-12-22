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

  class ChannelWindow(
    private val window: Int,
    initialCapacity: Int = DEFAULT_MAX_CODE_CAPACITY,
  ) {
    private var counts = IntArray(initialCapacity.coerceAtLeast(64))
    private var activePos = IntArray(counts.size) { -1 }
    private var activeList = IntArray(if (window > 0) window else 64)
    private var activeCount = 0
    private val ring = if (window > 0) IntArray(window) else IntArray(0)
    private var ringHead = 0
    private var ringSize = 0
    // Rare fallback if a token code ever falls outside [0, counts.size) after negative code
    private var overflowSeen: LinkedHashMap<Int, Int>? = null
    private var overflowOrder: ArrayDeque<Int>? = null

    fun add(code: Int) {
      if (code < 0) {
        addOverflow(code)
        return
      }
      if (code >= counts.size) {
        growCounts(code + 1)
      }
      val prev = counts[code]
      counts[code] = prev + 1
      if (prev == 0) {
        if (activeCount == activeList.size) {
          activeList = activeList.copyOf(activeList.size * 2)
        }
        activePos[code] = activeCount
        activeList[activeCount] = code
        activeCount++
      }
      if (window > 0) {
        if (ringSize == window) {
          val old = ring[ringHead]
          decrement(old)
          ring[ringHead] = code
          ringHead = (ringHead + 1) % window
        } else {
          val tail = (ringHead + ringSize) % window
          ring[tail] = code
          ringSize++
        }
      }
    }

    fun applyPenalty(logits: FloatArray, repPen: Float) {
      if (abs(repPen - 1.0f) <= 1e-6f) return
      val vSize = logits.size
      for (i in 0 until activeCount) {
        val idx = activeList[i]
        if (idx in 0 until vSize) {
          val s = logits[idx]
          logits[idx] = if (s < 0f) s * repPen else s / repPen
        }
      }
      val ov = overflowSeen
      if (ov != null && ov.isNotEmpty()) {
        for (idx in ov.keys) {
          if (idx in 0 until vSize) {
            val s = logits[idx]
            logits[idx] = if (s < 0f) s * repPen else s / repPen
          }
        }
      }
    }

    fun uniqueCodes(): Set<Int> {
      val ov = overflowSeen
      if (activeCount == 0 && (ov == null || ov.isEmpty())) return emptySet()
      val out = LinkedHashSet<Int>(activeCount + (ov?.size ?: 0))
      for (i in 0 until activeCount) {
        out.add(activeList[i])
      }
      if (ov != null) out.addAll(ov.keys)
      return out
    }

    val size: Int get() = activeCount + (overflowSeen?.size ?: 0)

    fun isNotEmpty(): Boolean = size > 0

    private fun decrement(old: Int) {
      if (old < 0) {
        val ov = overflowSeen ?: return
        val c = ov[old] ?: return
        if (c <= 1) ov.remove(old) else ov[old] = c - 1
        return
      }
      val c = counts[old]
      if (c <= 1) {
        counts[old] = 0
        val pos = activePos[old]
        if (pos >= 0) {
          val lastIdx = activeCount - 1
          val lastCode = activeList[lastIdx]
          activeList[pos] = lastCode
          activePos[lastCode] = pos
          activePos[old] = -1
          activeCount = lastIdx
        }
      } else {
        counts[old] = c - 1
      }
    }

    private fun growCounts(minSize: Int) {
      var newSize = counts.size
      while (newSize < minSize) newSize *= 2
      counts = counts.copyOf(newSize)
      val oldPosSize = activePos.size
      activePos = activePos.copyOf(newSize)
      for (i in oldPosSize until newSize) activePos[i] = -1
    }

    private fun addOverflow(code: Int) {
      val ov = overflowSeen ?: LinkedHashMap<Int, Int>().also { overflowSeen = it }
      ov[code] = (ov[code] ?: 0) + 1
      if (window > 0) {
        val ord = overflowOrder ?: ArrayDeque<Int>().also { overflowOrder = it }
        ord.addLast(code)
        if (ord.size > window) {
          val old = ord.removeFirst()
          val c = ov[old] ?: 0
          if (c <= 1) ov.remove(old) else ov[old] = c - 1
        }
      }
    }

    companion object {
      private const val DEFAULT_MAX_CODE_CAPACITY = 4096
    }
  }

  private val channels = Array(nChannels) { ChannelWindow(window) }

  operator fun get(ch: Int): ChannelWindow = channels[ch]
}

/**
 * Reusable primitive scratch buffers for zero-allocation AR token sampling.
 */
class SamplingScratch(maxVocab: Int = 4096, maxTopK: Int = 256) {
  var logits: FloatArray = FloatArray(maxVocab.coerceAtLeast(1))
  var candIdx: IntArray = IntArray(maxTopK.coerceAtLeast(1))
  var candVal: FloatArray = FloatArray(maxTopK.coerceAtLeast(1))
  var order: IntArray = IntArray(maxTopK.coerceAtLeast(1))
  var probs: DoubleArray = DoubleArray(maxTopK.coerceAtLeast(1))

  fun ensureVocab(vSize: Int): FloatArray {
    if (logits.size < vSize) logits = FloatArray(vSize)
    return logits
  }

  fun ensureTopK(k: Int) {
    if (candIdx.size < k) {
      candIdx = IntArray(k)
      candVal = FloatArray(k)
      order = IntArray(k)
      probs = DoubleArray(k)
    }
  }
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

  /**
   * Fast pre-MOSS babble guard: catches obvious frame-cap hits before spending CPU on MOSS decode.
   * Returns `null` when acoustic burst inspection on decoded audio is still required.
   */
  fun babbleSuspectFromCodes(
    phonemes: String,
    capFrames: Int,
    nFrames: Int,
  ): BabbleEvaluation? {
    if (isCueOnly(phonemes)) {
      return BabbleEvaluation(
        suspect = nFrames >= capFrames - 1,
        syllables = 0,
        bursts = 0,
        nFrames = nFrames,
      )
    }
    val syl = syllableCount(phonemes)
    if (syl == 0 || syl > BABBLE_MAX_SYLLABLES || phonemes.contains("<|emotion_")) {
      return null
    }
    if (syl <= 2 && nFrames >= capFrames - 1) {
      return BabbleEvaluation(
        suspect = true,
        syllables = syl,
        bursts = syl + 1,
        nFrames = nFrames,
      )
    }
    return null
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
    scratch: SamplingScratch? = null,
  ): Int {
    val vSize = rawLogits.size
    val hasPenalty = abs(repPen - 1.0f) > 1e-6f && !prevCodes.isNullOrEmpty()
    val logits = if (hasPenalty) {
      val buf = if (scratch != null) {
        scratch.ensureVocab(vSize).also { rawLogits.copyInto(it, 0, 0, vSize) }
      } else {
        rawLogits.copyOf()
      }
      for (idx in prevCodes!!) {
        if (idx in 0 until vSize) {
          val s = buf[idx]
          buf[idx] = if (s < 0f) s * repPen else s / repPen
        }
      }
      buf
    } else {
      rawLogits
    }
    return samplePreparedLogits(logits, vSize, temperature, topK, topP, rng, scratch)
  }

  /**
   * Zero-allocation variant taking [RepetitionHistory.ChannelWindow] and reusable [SamplingScratch].
   */
  fun sampleLogitsWithHistory(
    rawLogits: FloatArray,
    temperature: Float,
    topK: Int,
    topP: Float,
    repPen: Float,
    history: RepetitionHistory.ChannelWindow?,
    rng: Random,
    scratch: SamplingScratch,
  ): Int {
    val vSize = rawLogits.size
    val logits = if (history != null && history.isNotEmpty() && abs(repPen - 1.0f) > 1e-6f) {
      val buf = scratch.ensureVocab(vSize)
      rawLogits.copyInto(buf, 0, 0, vSize)
      history.applyPenalty(buf, repPen)
      buf
    } else {
      rawLogits
    }
    return samplePreparedLogits(logits, vSize, temperature, topK, topP, rng, scratch)
  }

  private fun samplePreparedLogits(
    logits: FloatArray,
    vSize: Int,
    temperature: Float,
    topK: Int,
    topP: Float,
    rng: Random,
    scratch: SamplingScratch?,
  ): Int {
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

    val candIdx: IntArray
    val candVal: FloatArray
    val order: IntArray
    val probs: DoubleArray
    if (scratch != null) {
      scratch.ensureTopK(k)
      candIdx = scratch.candIdx
      candVal = scratch.candVal
      order = scratch.order
      probs = scratch.probs
    } else {
      candIdx = IntArray(k)
      candVal = FloatArray(k)
      order = IntArray(k)
      probs = DoubleArray(k)
    }

    if (k == vSize) {
      for (i in 0 until vSize) {
        candIdx[i] = i
        candVal[i] = logits[i] * invTemp
      }
    } else {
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

    // Insertion sort candidate indices descending (zero boxing, optimal for small top-K <= 128).
    for (i in 0 until k) order[i] = i
    for (i in 1 until k) {
      val key = order[i]
      val keyVal = candVal[key]
      var j = i - 1
      while (j >= 0 && candVal[order[j]] < keyVal) {
        order[j + 1] = order[j]
        j--
      }
      order[j + 1] = key
    }

    val maxLogit = candVal[order[0]].toDouble()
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
