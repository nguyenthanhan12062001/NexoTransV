package com.nexo.transvideo.core.speech.vieneu

import kotlin.math.abs
import kotlin.math.ceil

enum class VieNeuGapType(val silenceSec: Float) {
  PARA(0.70f),
  SENTENCE(0.50f),
  MINOR(0.30f),
}

data class VieNeuChunkPlan(
  val chunks: List<String>,
  val gaps: List<VieNeuGapType>,
)

/**
 * Text preprocessing, quote-aware sentence splitting, balanced Vietnamese connective-aware
 * chunk packing, and punctuation normalization matching `vieneu_utils/core_utils.py`
 * and `phonemize_text.py` (`normalize_to_chunks_v3_with_gaps`).
 */
object VieNeuChunker {
  private const val CHUNK_TAIL_SLACK = 15

  private val reNewlineSplit = Regex("""[\r\n]+""")
  private val reMinorPunct = Regex("""(?<=[,;:\-–—])\s+""")
  private val reTokenKeepEn = Regex("""<en>.*?</en>|\S+""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
  private val reEmotionSplit = Regex("""(\[[^\]]+\]|<\|emotion_\d+\|>)""")
  private val reEmotionToken = Regex("""<\|emotion_\d+\|>""")

  private val emotionTagToK = mapOf(
    "chuckle" to 1, "cười" to 1, "cuoi" to 1,
    "sigh" to 2, "thở dài" to 2, "tho dai" to 2,
    "clear throat" to 3, "hắng giọng" to 3, "hang giong" to 3,
  )

  private val openToClose = mapOf(
    '(' to ')', '[' to ']', '{' to '}',
    '“' to '”', '‘' to '’', '«' to '»', '‹' to '›', '「' to '」', '『' to '』',
  )
  private val openers = openToClose.keys
  private val closers = openToClose.values.toSet()
  private val sentEndChars = setOf('.', '!', '?', '…')
  private val trailingClose = closers + setOf('"', '\'', '’', '”')

  private val connWords = setOf(
    "và", "nhưng", "hoặc", "song", "rồi", "nên", "vì", "nếu", "khi", "để", "do", "bởi",
  )
  private val connPairs = setOf(
    "sau" to "khi", "trước" to "khi", "trong" to "khi", "mỗi" to "khi",
    "đến" to "khi", "tới" to "khi", "cho" to "nên", "cho" to "đến",
    "bởi" to "vì", "nếu" to "như", "tuy" to "nhiên", "thế" to "nhưng",
    "vì" to "vậy", "vì" to "thế", "do" to "đó", "sau" to "đó",
  )
  private val connStripChars = charArrayOf('"', '\'', '“', '”', '‘', '’', '(', ')', '[', ']', '«', '»', '…')

  private val numberWords = setOf(
    "không", "một", "mốt", "hai", "ba", "bốn", "tư", "năm", "lăm", "sáu", "bảy", "tám", "chín",
    "mười", "mươi", "trăm", "nghìn", "ngàn", "triệu", "tỷ", "tỉ", "linh", "lẻ", "phẩy", "chấm",
  )

  fun normalizeToChunksWithGaps(
    rawText: String,
    maxChars: Int = 140,
    minChunkChars: Int = 20,
  ): VieNeuChunkPlan {
    val trimmed = rawText.trim()
    if (trimmed.isEmpty()) return VieNeuChunkPlan(emptyList(), emptyList())

    val paragraphs = reNewlineSplit.split(trimmed).map { it.trim() }.filter { it.isNotEmpty() }
    if (paragraphs.isEmpty()) return VieNeuChunkPlan(emptyList(), emptyList())

    val chunks = ArrayList<String>()
    val gaps = ArrayList<VieNeuGapType>()
    val keepCues = trimmed.contains('[') || trimmed.contains("<|emotion_")

    for (para in paragraphs) {
      val rawSentences = splitIntoSentences(para)
      if (rawSentences.isEmpty()) continue
      val normalizedSentences = rawSentences.mapNotNull { sent ->
        val norm = if (keepCues) normalizeSentenceKeepCues(sent) else normalizeSentenceClean(sent)
        norm.trim().takeIf { it.isNotEmpty() }
      }
      val paraChunks = packSentencesIntoChunks(normalizedSentences, maxChars = maxChars)
      if (paraChunks.isEmpty()) continue
      if (chunks.isNotEmpty()) {
        gaps.add(VieNeuGapType.PARA)
      }
      for (j in paraChunks.indices) {
        if (j > 0) {
          gaps.add(VieNeuGapType.SENTENCE)
        }
        chunks.add(paraChunks[j])
      }
    }

    if (chunks.isEmpty()) return VieNeuChunkPlan(emptyList(), emptyList())

    val finalizedChunks = chunks.map { puncNorm(it) }.toMutableList()
    val refinedGaps = MutableList(gaps.size) { i ->
      if (gaps[i] == VieNeuGapType.PARA) VieNeuGapType.PARA else classifyGap(finalizedChunks[i])
    }

    mergeShortChunks(finalizedChunks, refinedGaps, minChunkChars)
    return VieNeuChunkPlan(finalizedChunks, refinedGaps)
  }

  fun emotionTagToken(rawTag: String): String? {
    val t = rawTag.trim()
    if (t.startsWith("<|")) return t
    if (t.length < 2 || !t.startsWith("[") || !t.endsWith("]")) return null
    val inner = t.substring(1, t.length - 1).trim().lowercase()
    val k = emotionTagToK[inner] ?: return null
    return "<|emotion_$k|>"
  }

  private fun normalizeSentenceClean(sentence: String): String {
    return SeaViNormalizer.normalize(sentence, puncNorm = false)
  }

  private fun normalizeSentenceKeepCues(sentence: String): String {
    if (!sentence.contains('[') && !sentence.contains("<|emotion_")) {
      return normalizeSentenceClean(sentence)
    }
    val parts = ArrayList<String>()
    var lastIdx = 0
    for (m in reEmotionSplit.findAll(sentence)) {
      if (m.range.first > lastIdx) {
        val plain = sentence.substring(lastIdx, m.range.first)
        if (plain.isNotBlank()) {
          val norm = normalizeSentenceClean(plain)
          if (norm.isNotBlank()) parts.add(norm)
        }
      }
      val tok = emotionTagToken(m.value)
      if (tok != null) {
        parts.add(tok)
      } else {
        val norm = normalizeSentenceClean(m.value)
        if (norm.isNotBlank()) parts.add(norm)
      }
      lastIdx = m.range.last + 1
    }
    if (lastIdx < sentence.length) {
      val tail = sentence.substring(lastIdx)
      if (tail.isNotBlank()) {
        val norm = normalizeSentenceClean(tail)
        if (norm.isNotBlank()) parts.add(norm)
      }
    }
    return parts.joinToString(" ")
  }

  fun puncNorm(text: String): String {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return ""
    val collapsed = SeaG2pPuncNorm.collapsePunctRuns(trimmed)
    return SeaG2pPuncNorm.applyPuncNorm(collapsed)
  }

  fun splitIntoSentences(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val (sents, balanced) = scanSentences(text, quoteAware = true)
    if (!balanced) {
      return scanSentences(text, quoteAware = false).first
    }
    return sents
  }

  private fun scanSentences(text: String, quoteAware: Boolean): Pair<List<String>, Boolean> {
    val sentences = ArrayList<String>()
    val n = text.length
    var start = 0
    var i = 0
    var depth = 0
    var inQuote = false

    while (i < n) {
      val ch = text[i]
      if (quoteAware && ch == '"') {
        inQuote = !inQuote
      } else if (quoteAware && ch in openers) {
        depth++
      } else if (quoteAware && ch in closers) {
        if (depth > 0) depth--
      } else if (ch in sentEndChars && depth == 0 && !inQuote) {
        var j = i + 1
        while (j < n && text[j] in sentEndChars) j++
        while (j < n && text[j] in trailingClose) j++
        if (j >= n || text[j].isWhitespace()) {
          sentences.add(text.substring(start, j))
          start = j
          i = j
          continue
        }
        i = j
        continue
      }
      i++
    }

    if (start < n) {
      sentences.add(text.substring(start))
    }

    val cleaned = sentences.map { it.trim() }.filter { it.isNotEmpty() }
    return cleaned to (depth == 0 && !inQuote)
  }

  fun packSentencesIntoChunks(sentences: List<String>, maxChars: Int = 256): List<String> {
    val finalChunks = ArrayList<String>()
    var buffer = ""

    for (raw in sentences) {
      val sentence = raw.trim()
      if (sentence.isEmpty()) continue

      if (sentence.length > maxChars) {
        if (buffer.isNotEmpty()) {
          finalChunks.add(buffer)
          buffer = ""
        }
        val subParts = reMinorPunct.split(sentence)
        for (rawPart in subParts) {
          val part = rawPart.trim()
          if (part.isEmpty()) continue
          if (fits(buffer.length, part.length, maxChars)) {
            buffer = if (buffer.isNotEmpty()) "$buffer $part" else part
          } else {
            if (buffer.isNotEmpty()) finalChunks.add(buffer)
            buffer = part
            if (buffer.length > maxChars) {
              val pieces = splitLongPart(buffer, maxChars)
              if (pieces.isNotEmpty()) {
                for (k in 0 until pieces.size - 1) finalChunks.add(pieces[k])
                buffer = pieces.last()
              }
            }
          }
        }
      } else {
        if (buffer.isNotEmpty() && !fits(buffer.length, sentence.length, maxChars)) {
          finalChunks.add(buffer)
          buffer = sentence
        } else {
          buffer = if (buffer.isNotEmpty()) "$buffer $sentence" else sentence
        }
      }
    }

    if (buffer.isNotEmpty()) {
      finalChunks.add(buffer)
    }
    return finalChunks.map { it.trim() }.filter { it.isNotEmpty() }
  }

  private fun tailSlack(maxChars: Int): Int = minOf(CHUNK_TAIL_SLACK, maxChars / 8)

  private fun fits(curLen: Int, addLen: Int, maxChars: Int): Boolean {
    val total = if (curLen > 0) curLen + 1 + addLen else addLen
    val slack = tailSlack(maxChars)
    return total <= maxChars || (addLen <= slack && total <= maxChars + slack)
  }

  private fun connKey(token: String): String = token.trim(*connStripChars).lowercase()

  private fun isNumberWord(token: String): Boolean {
    val key = connKey(token)
    return key in numberWords || (key.isNotEmpty() && key.all { it.isDigit() })
  }

  private fun spanLen(words: List<String>, start: Int, end: Int): Int {
    if (end <= start) return 0
    var sum = 0
    for (i in start until end) sum += words[i].length
    return sum + (end - start - 1)
  }

  private fun balancedCut(words: List<String>, start: Int, target: Double, maxChars: Int, minLeft: Int): Int {
    var bestNatDist = Double.POSITIVE_INFINITY
    var bestNatIdx = -1
    var bestPlainDist = Double.POSITIVE_INFINITY
    var bestPlainIdx = -1
    var endCap = start + 1

    for (j in start + 1 until words.size) {
      val left = spanLen(words, start, j)
      if (left > maxChars) break
      endCap = j
      val key = connKey(words[j])
      val prev = connKey(words[j - 1])
      val nxt = if (j + 1 < words.size) connKey(words[j + 1]) else ""
      val d = abs(left.toDouble() - target)
      val insidePair = (prev to key) in connPairs
      val natural = (key in connWords || (key to nxt) in connPairs) && prev !in connWords
      if (natural && !insidePair && left >= minLeft && d < bestNatDist) {
        bestNatDist = d
        bestNatIdx = j
      }
      val plainOk = !insidePair && !(isNumberWord(words[j - 1]) && isNumberWord(words[j]))
      if (plainOk && d < bestPlainDist) {
        bestPlainDist = d
        bestPlainIdx = j
      }
    }

    if (bestNatIdx >= 0) return bestNatIdx
    if (bestPlainIdx >= 0) return bestPlainIdx

    var end = endCap
    while (end > start + 1 && end < words.size && (connKey(words[end - 1]) to connKey(words[end])) in connPairs) {
      end--
    }
    return end
  }

  private fun splitLongPart(part: String, maxChars: Int): List<String> {
    val words = reTokenKeepEn.findAll(part).map { it.value }.toList()
    if (words.isEmpty()) return emptyList()
    val minLeft = maxChars / 3
    val pieces = ArrayList<String>()
    var start = 0
    while (start < words.size) {
      val rest = spanLen(words, start, words.size)
      if (rest <= maxChars) {
        pieces.add(words.subList(start, words.size).joinToString(" "))
        break
      }
      var full = start + 1
      while (full < words.size && spanLen(words, start, full + 1) <= maxChars) {
        full++
      }
      if (fits(spanLen(words, start, full), spanLen(words, full, words.size), maxChars)) {
        pieces.add(words.subList(start, words.size).joinToString(" "))
        break
      }
      val nPieces = ceil(rest.toDouble() / maxChars.toDouble()).toInt().coerceAtLeast(1)
      val end = balancedCut(words, start, rest.toDouble() / nPieces.toDouble(), maxChars, minLeft)
      pieces.add(words.subList(start, end).joinToString(" "))
      start = end
    }
    return pieces
  }

  private fun classifyGap(chunk: String): VieNeuGapType {
    val c = chunk.trimEnd()
    return if (c.isNotEmpty() && c.last() in ".!?") VieNeuGapType.SENTENCE else VieNeuGapType.MINOR
  }

  private fun effectiveLen(chunk: String): Int =
    reEmotionToken.replace(chunk, "").trim().length

  private fun mergeShortChunks(chunks: MutableList<String>, gaps: MutableList<VieNeuGapType>, minChars: Int) {
    while (chunks.size > 1) {
      var minIdx = -1
      var minEff = Int.MAX_VALUE
      for (k in chunks.indices) {
        val eff = effectiveLen(chunks[k])
        if (eff < minChars && eff < minEff) {
          minEff = eff
          minIdx = k
        }
      }
      if (minIdx < 0) break

      val canRight = minIdx < chunks.size - 1
      val canLeft = minIdx > 0
      val chooseRight = when {
        canRight && !canLeft -> true
        !canRight && canLeft -> false
        else -> {
          val rightNonPara = gaps[minIdx] != VieNeuGapType.PARA
          val leftNonPara = gaps[minIdx - 1] != VieNeuGapType.PARA
          when {
            rightNonPara != leftNonPara -> rightNonPara
            chunks[minIdx + 1].length != chunks[minIdx - 1].length -> chunks[minIdx + 1].length < chunks[minIdx - 1].length
            else -> true
          }
        }
      }

      if (chooseRight) {
        val next = chunks.removeAt(minIdx + 1)
        chunks[minIdx] = "${chunks[minIdx]} $next"
        gaps.removeAt(minIdx)
      } else {
        val cur = chunks.removeAt(minIdx)
        chunks[minIdx - 1] = "${chunks[minIdx - 1]} $cur"
        gaps.removeAt(minIdx - 1)
      }
    }
  }
}
