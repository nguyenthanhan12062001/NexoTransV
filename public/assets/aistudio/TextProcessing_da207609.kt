package com.nexo.tts.core.model

import kotlin.math.ceil

object VietnameseTextNormalizer {
  private val linkPattern = Regex("""\[([^\]]+)\]\([^)]+\)""")
  private val abbrevReplacements: List<Pair<Regex, String>> = listOf(
    Regex("""\bTP\.\s*HCM\b""", RegexOption.IGNORE_CASE) to "thành phố Hồ Chí Minh",
    Regex("""\bPGS\.\s*TS\.?""", RegexOption.IGNORE_CASE) to "phó giáo sư tiến sĩ",
    Regex("""\bGS\.\s*TS\.?""", RegexOption.IGNORE_CASE) to "giáo sư tiến sĩ",
    Regex("""\bThS\.\s*""", RegexOption.IGNORE_CASE) to "thạc sĩ ",
    Regex("""\bTS\.\s*""", RegexOption.IGNORE_CASE) to "tiến sĩ ",
    Regex("""\bBS\.\s*""", RegexOption.IGNORE_CASE) to "bác sĩ ",
    Regex("""\bVNĐ\b|\bVND\b""", RegexOption.IGNORE_CASE) to "đồng",
    Regex("""\bUSD\b""") to "đô la Mỹ",
  )

  private val fullDateRegex = Regex("""(?<!\d)(\d{1,2})/(\d{1,2})/(\d{4})(?!\d)""")
  private val dayMonthPrefixRegex = Regex("""\b(ngày|mùng|mồng)\s+(\d{1,2})/(\d{1,2})(?!\d)""", RegexOption.IGNORE_CASE)
  private val timeHRegex = Regex("""\b(\d{1,2})h(\d{2})?\b""", RegexOption.IGNORE_CASE)
  private val tempRegex = Regex("""(-?\d+(?:[.,]\d+)?)\s*°\s*C\b""", RegexOption.IGNORE_CASE)
  private val percentRegex = Regex("""(-?\d+(?:[.,]\d+)?)\s*%""")
  private val unitRegex = Regex(
    """(?<!\w)(\d+(?:[.,]\d+)?)\s*(km|kg|cm|mm|ml|gb|mb|kb|m|g|l)(?=\s|$|[.,;!?):])""",
    RegexOption.IGNORE_CASE,
  )
  private val thousandGroupedRegex = Regex("""(?<!\d)(\d{1,3}(?:\.\d{3})+)(?!\d)""")
  private val decimalCommaRegex = Regex("""(?<!\d)(-?\d+),(\d+)(?!\d)""")
  private val integerRegex = Regex("""(?<!\d)(\d{1,12})(?!\d)""")

  fun stripMarkdown(rawText: String): String {
    return rawText
      .replace("\r\n", "\n")
      .replace('\r', '\n')
      .replace(linkPattern, "$1")
      .replace(Regex("""[*`~#>]+"""), " ")
      .replace(Regex("""(?<!\p{L})_|_(?!\p{L})"""), " ")
      .replace(Regex("""[\[\]]"""), " ")
  }

  fun normalize(text: String): String {
    var s = text
    for ((pattern, replacement) in abbrevReplacements) {
      s = s.replace(pattern, replacement)
    }
    s = fullDateRegex.replace(s) { m ->
      val d = m.groupValues[1].toIntOrNull()
      val mo = m.groupValues[2].toIntOrNull()
      val y = m.groupValues[3].toIntOrNull()
      if (d != null && d in 1..31 && mo != null && mo in 1..12 && y != null) {
        "ngày ${readNumber(d.toLong())} tháng ${readNumber(mo.toLong())} năm ${readNumber(y.toLong())}"
      } else {
        m.value
      }
    }
    s = dayMonthPrefixRegex.replace(s) { m ->
      val prefix = m.groupValues[1]
      val d = m.groupValues[2].toIntOrNull()
      val mo = m.groupValues[3].toIntOrNull()
      if (d != null && d in 1..31 && mo != null && mo in 1..12) {
        "$prefix ${readNumber(d.toLong())} tháng ${readNumber(mo.toLong())}"
      } else {
        m.value
      }
    }
    s = timeHRegex.replace(s) { m ->
      val h = m.groupValues[1].toIntOrNull()
      val minStr = m.groupValues[2]
      val min = minStr.toIntOrNull()
      if (h != null && h in 0..24 && (minStr.isEmpty() || (min != null && min in 0..59))) {
        if (min == null || min == 0) "${readNumber(h.toLong())} giờ"
        else "${readNumber(h.toLong())} giờ ${readNumber(min.toLong())} phút"
      } else {
        m.value
      }
    }
    s = tempRegex.replace(s) { m -> "${m.groupValues[1]} độ xê" }
    s = percentRegex.replace(s) { m -> "${m.groupValues[1]} phần trăm" }
    s = unitRegex.replace(s) { m ->
      val unitSpoken = when (m.groupValues[2].lowercase()) {
        "km" -> "ki lô mét"
        "kg" -> "ki lô gam"
        "cm" -> "xăng ti mét"
        "mm" -> "mi li mét"
        "ml" -> "mi li lít"
        "gb" -> "ghi ga bai"
        "mb" -> "mê ga bai"
        "kb" -> "ki lô bai"
        "m" -> "mét"
        "g" -> "gam"
        "l" -> "lít"
        else -> m.groupValues[2]
      }
      "${m.groupValues[1]} $unitSpoken"
    }
    // Strip Vietnamese thousands dots (e.g. 1.500.000 -> 1500000) before reading numbers
    s = thousandGroupedRegex.replace(s) { m ->
      val plain = m.groupValues[1].replace(".", "").toLongOrNull()
      if (plain != null) readNumber(plain) else m.value
    }
    s = decimalCommaRegex.replace(s) { m ->
      val intPart = m.groupValues[1].toLongOrNull()
      val fracRaw = m.groupValues[2]
      if (intPart != null) {
        val sign = if (intPart < 0 || m.groupValues[1].startsWith("-")) "âm " else ""
        val fracSpoken = fracRaw.map { digit -> readDigit(digit) }.joinToString(" ")
        "$sign${readNumber(kotlin.math.abs(intPart))} phẩy $fracSpoken"
      } else {
        m.value
      }
    }
    s = integerRegex.replace(s) { m ->
      val n = m.groupValues[1].toLongOrNull() ?: return@replace m.value
      readNumber(n)
    }
    return s
  }

  private fun readDigit(ch: Char): String = when (ch) {
    '0' -> "không"
    '1' -> "một"
    '2' -> "hai"
    '3' -> "ba"
    '4' -> "bốn"
    '5' -> "năm"
    '6' -> "sáu"
    '7' -> "bảy"
    '8' -> "tám"
    '9' -> "chín"
    else -> ch.toString()
  }

  fun readNumber(number: Long): String {
    if (number == 0L) return "không"
    if (number < 0L) return "âm ${readNumber(-number)}"

    val scales = arrayOf("", "nghìn", "triệu", "tỷ")
    val groups = mutableListOf<Int>()
    var n = number
    while (n > 0L) {
      groups.add((n % 1000L).toInt())
      n /= 1000L
    }

    val parts = mutableListOf<String>()
    for (i in groups.lastIndex downTo 0) {
      val group = groups[i]
      if (group == 0) continue
      val showLeadingZeroHundreds = i < groups.lastIndex
      val groupWords = readThreeDigits(group, showLeadingZeroHundreds)
      val scale = scales.getOrElse(i) { "" }
      if (scale.isNotEmpty()) parts.add("$groupWords $scale") else parts.add(groupWords)
    }
    return parts.joinToString(" ").trim()
  }

  private fun readThreeDigits(value: Int, showZeroHundreds: Boolean): String {
    val digits = arrayOf("không", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín")
    val h = value / 100
    val t = (value % 100) / 10
    val u = value % 10
    val sb = StringBuilder()

    if (h > 0 || showZeroHundreds) {
      sb.append(digits[h]).append(" trăm")
    }
    if (t > 1) {
      if (sb.isNotEmpty()) sb.append(' ')
      sb.append(digits[t]).append(" mươi")
      if (u == 1) sb.append(" mốt")
      else if (u == 4) sb.append(" tư")
      else if (u == 5) sb.append(" lăm")
      else if (u > 0) sb.append(' ').append(digits[u])
    } else if (t == 1) {
      if (sb.isNotEmpty()) sb.append(' ')
      sb.append("mười")
      if (u == 5) sb.append(" lăm")
      else if (u > 0) sb.append(' ').append(digits[u])
    } else if (u > 0) {
      if (sb.isNotEmpty()) sb.append(" linh ")
      sb.append(digits[u])
    }
    return sb.toString()
  }
}

object TextChunker {
  private val horizontalSpaces = Regex("""[ \t\u00A0]+""")
  private val multiNewlines = Regex("""\n{2,}""")
  private val protectedDotToken = "\uE000"

  // Protect decimals (3.5, 3. 5), acronyms (TP.HCM, U.S.), and titles (GS. TS., Dr., Mr.) before splitting sentences
  private val decimalDotRegex = Regex("""(\d)\.\s*(\d)""")
  private val titleDotRegex = Regex("""\b(TP|PGS|GS|ThS|TS|BS|Mr|Mrs|Ms|Dr|St|No|vs)\.(?=\s*\p{L}|\s*$)""", RegexOption.IGNORE_CASE)
  private val initialDotRegex = Regex("""\b(\p{Lu})\.(?=\s+\p{Lu}\b)""")

  fun cleanForSpeech(rawText: String): String {
    return VietnameseTextNormalizer.stripMarkdown(rawText)
      .replace(horizontalSpaces, " ")
      .replace(Regex(""" *\n *"""), "\n")
      .replace(multiNewlines, "\n")
      .trim()
  }

  fun splitIntoChunks(
    rawText: String,
    maxCharsPerChunk: Int = 220,
    languageCode: String = "vi",
  ): List<TextChunk> {
    val cleaned = cleanForSpeech(rawText)
    if (cleaned.isEmpty()) return emptyList()

    val paragraphs = cleaned.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    val result = mutableListOf<TextChunk>()
    var idx = 0

    for (paragraph in paragraphs) {
      val normalizedPara = if (languageCode.startsWith("vi", ignoreCase = true)) {
        VietnameseTextNormalizer.normalize(paragraph)
      } else {
        paragraph
      }

      val protected = normalizedPara
        .replace(decimalDotRegex, "$1$protectedDotToken$2")
        .replace(titleDotRegex, "$1$protectedDotToken")
        .replace(initialDotRegex, "$1$protectedDotToken")

      val sentenceRegex = Regex("""(?<=[.!?…;])\s+""")
      val rawSentences = protected
        .split(sentenceRegex)
        .map { it.replace(protectedDotToken, ".").trim() }
        .filter { it.isNotEmpty() }

      for (sentence in rawSentences) {
        if (sentence.length <= maxCharsPerChunk) {
          result += TextChunk(idx++, sentence, estimateTextTokens(sentence))
        } else {
          // Split long sentence on commas or spaces without breaking words
          val clauses = sentence.split(Regex("""(?<=,)\s+"""))
          val buffer = StringBuilder()
          for (clause in clauses) {
            if (buffer.isNotEmpty() && buffer.length + clause.length + 1 > maxCharsPerChunk) {
              val part = buffer.toString().trim()
              if (part.isNotEmpty()) result += TextChunk(idx++, part, estimateTextTokens(part))
              buffer.clear()
            }
            if (clause.length > maxCharsPerChunk) {
              for (word in clause.split(' ')) {
                if (buffer.isNotEmpty() && buffer.length + word.length + 1 > maxCharsPerChunk) {
                  val part = buffer.toString().trim()
                  if (part.isNotEmpty()) result += TextChunk(idx++, part, estimateTextTokens(part))
                  buffer.clear()
                }
                if (buffer.isNotEmpty()) buffer.append(' ')
                buffer.append(word)
              }
            } else {
              if (buffer.isNotEmpty()) buffer.append(' ')
              buffer.append(clause)
            }
          }
          val tail = buffer.toString().trim()
          if (tail.isNotEmpty()) result += TextChunk(idx++, tail, estimateTextTokens(tail))
        }
      }
    }
    return result
  }

  fun estimateTextTokens(text: String): Int {
    if (text.isBlank()) return 0
    val words = text.trim().split(Regex("""\s+""")).size
    // Vietnamese/Latin phoneme + subword approximation (~1.35 tokens per word)
    return maxOf(1, ceil(words * 1.35).toInt())
  }
}

object TokenEstimator {
  fun estimate(rawText: String, engine: EngineType, languageCode: String = "vi"): TokenEstimate {
    val trimmed = rawText.trim()
    if (trimmed.isEmpty()) {
      return TokenEstimate(0, 0, 0, 0, unitLabelFor(engine))
    }
    val words = trimmed.split(Regex("""\s+""")).size
    val chunks = TextChunker.splitIntoChunks(trimmed, languageCode = languageCode)
    val tokens = when (engine) {
      EngineType.PIPER, EngineType.KOKORO -> {
        // Phoneme-level unit approximation (~3.2 phoneme tokens per word or ~0.78 chars)
        maxOf(words, ceil(trimmed.length * 0.78).toInt())
      }
      EngineType.VIENEU_NANO -> maxOf(words, ceil(words * 1.4).toInt())
      EngineType.VIENEU_TURBO, EngineType.VIENEU_TURBO_ONNX -> {
        // Autoregressive LLM text tokens + generated acoustic codec steps (~12 frames/word)
        maxOf(words, ceil(words * 1.45).toInt())
      }
      EngineType.ONLINE -> maxOf(1, ceil(trimmed.length / 4.0).toInt())
    }
    return TokenEstimate(
      characters = trimmed.length,
      words = words,
      estimatedTokens = tokens,
      chunkCount = chunks.size,
      billingUnitLabel = unitLabelFor(engine),
    )
  }

  private fun unitLabelFor(engine: EngineType): String = when (engine) {
    EngineType.PIPER, EngineType.KOKORO -> "phoneme tokens"
    EngineType.VIENEU_NANO, EngineType.VIENEU_TURBO, EngineType.VIENEU_TURBO_ONNX -> "tokens"
    EngineType.ONLINE -> "API tokens"
  }
}
