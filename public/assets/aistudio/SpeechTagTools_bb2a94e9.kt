package com.nexo.tts.core.model

import java.util.Locale

data class QuickTagSpec(
  val id: String,
  val insertToken: String,
  val closingToken: String? = null,
  val isWrapping: Boolean = false,
)

data class TextInsertResult(
  val text: String,
  val selectionStart: Int,
  val selectionEnd: Int,
)

/**
 * Pure cursor-aware quick-tag insertion logic (S1.1):
 * - Single tags: if a selection is active, insert immediately AFTER selection; otherwise at cursor.
 * - Wrapping tags (e.g. `<en>…</en>`, `[đọc từng số]…[/đọc từng số]`): wrap active selection and
 *   place cursor after closing tag; if selection is empty, insert pair and place cursor inside.
 * - Smart spacing around whitespace & adjacent punctuation; respects `maxLength`.
 */
object SpeechTagEditor {
  private val attachLeftPunct = setOf('.', ',', '!', '?', ';', ':', ')', ']', '}', '…', '”', '"')
  private val attachRightOpen = setOf('(', '[', '{', '“', '"', '\n')

  fun insertTag(
    text: String,
    selectionStart: Int,
    selectionEnd: Int,
    tag: QuickTagSpec,
    maxLength: Int = 20_000,
  ): TextInsertResult {
    val rawStart = selectionStart.coerceIn(0, text.length)
    val rawEnd = selectionEnd.coerceIn(0, text.length)
    val start = minOf(rawStart, rawEnd)
    val end = maxOf(rawStart, rawEnd)

    if (tag.isWrapping && !tag.closingToken.isNullOrEmpty()) {
      val open = tag.insertToken
      val close = tag.closingToken
      val selected = text.substring(start, end)
      val prefix = text.substring(0, start)
      val suffix = text.substring(end)

      val leadSpace = if (prefix.isNotEmpty() && !prefix.last().isWhitespace() && prefix.last() !in attachRightOpen) " " else ""
      val trailSpace = if (suffix.isNotEmpty() && !suffix.first().isWhitespace() && suffix.first() !in attachLeftPunct) " " else ""

      val wrapped = "$leadSpace$open$selected$close$trailSpace"
      if (prefix.length + wrapped.length + suffix.length > maxLength) {
        return TextInsertResult(text, start, end)
      }
      val newText = prefix + wrapped + suffix
      val cursor = if (selected.isEmpty()) {
        prefix.length + leadSpace.length + open.length
      } else {
        prefix.length + leadSpace.length + open.length + selected.length + close.length
      }
      return TextInsertResult(newText, cursor, cursor)
    }

    // Single tag: insert immediately AFTER selection (or at cursor if no selection).
    val insertPos = end
    val prefix = text.substring(0, insertPos)
    val suffix = text.substring(insertPos)
    val token = tag.insertToken.trim()

    val leadSpace = if (prefix.isNotEmpty() && !prefix.last().isWhitespace() && prefix.last() !in attachRightOpen) " " else ""
    val trailSpace = when {
      suffix.isEmpty() -> " "
      suffix.first().isWhitespace() -> ""
      suffix.first() in attachLeftPunct -> ""
      else -> " "
    }

    val payload = "$leadSpace$token$trailSpace"
    if (prefix.length + payload.length + suffix.length > maxLength) {
      return TextInsertResult(text, start, end)
    }
    val newText = prefix + payload + suffix
    val cursor = (prefix.length + payload.length).coerceAtMost(newText.length)
    return TextInsertResult(newText, cursor, cursor)
  }
}

data class SpeechDirectiveSegment(
  val text: String,
  val pauseAfterMs: Int = 0,
  val speedMultiplier: Float = 1.0f,
)

data class TagHighlightSpan(
  val start: Int,
  val endExclusive: Int,
  val isValid: Boolean,
  val kind: TagKind,
)

enum class TagKind {
  PAUSE,
  EMOTION,
  LANGUAGE_EN,
  SPEECH_MODE,
  SPEED_MODIFIER,
  INVALID,
}

/**
 * Bilingual VI + EN speech tag processor (S1.2, S1.3, S1.4, S1.5):
 * - Pause tags: `[nghỉ 0.5s]`, `[pause 0.5s]`, `[pause=500ms]`, `[ngắt 1s]` (clamped 50ms..10s)
 * - VieNeu emotion tags (experimental, slots 1..3 only): `[cười]`/`[chuckle]`, `[thở dài]`/`[sigh]`, `[hắng giọng]`/`[clear throat]`
 * - VieNeu English span: `<en>…</en>`
 * - App-processed mode tags (all engines):
 *   - `[đọc từng số]…[/đọc từng số]` / `[digits]…[/digits]`
 *   - `[đánh vần]…[/đánh vần]` / `[spell]…[/spell]`
 *   - `[chậm]…[/chậm]` / `[slow]…[/slow]` (speedMultiplier = 0.78f via WSOLA)
 *   - `[nhanh]…[/nhanh]` / `[fast]…[/fast]` (speedMultiplier = 1.25f via WSOLA)
 */
object SpeechTagProcessor {
  const val SLOW_SPEED_FACTOR = 0.78f
  const val FAST_SPEED_FACTOR = 1.25f

  private val reEmotionTag = Regex(
    """\[\s*(?:cười|cuoi|chuckle|laugh|thở\s*dài|tho\s*dai|sigh|hắng\s*giọng|hang\s*giong|clear\s*throat|throat)\s*]""",
    RegexOption.IGNORE_CASE,
  )
  private val reEnOpenClose = Regex("""</?\s*en\s*>""", RegexOption.IGNORE_CASE)
  private val rePauseTag = Regex(
    """\[\s*(?:pause|break|nghỉ|nghi|ngắt|ngat)\s*(?:=|\s)\s*(\d+(?:[.,]\d+)?)\s*(ms|s|giây|giay)?\s*]""",
    RegexOption.IGNORE_CASE,
  )
  private val reDigitsBlock = Regex(
    """\[\s*(?:đọc\s*từng\s*số|doc\s*tung\s*so|digits)\s*](.*?)\[\s*/\s*(?:đọc\s*từng\s*số|doc\s*tung\s*so|digits)\s*]""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
  )
  private val reSpellBlock = Regex(
    """\[\s*(?:đánh\s*vần|danh\s*van|spell)\s*](.*?)\[\s*/\s*(?:đánh\s*vần|danh\s*van|spell)\s*]""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
  )
  private val reOrphanModeTags = Regex(
    """\[\s*/?\s*(?:đọc\s*từng\s*số|doc\s*tung\s*so|digits|đánh\s*vần|danh\s*van|spell)\s*]""",
    RegexOption.IGNORE_CASE,
  )
  private val reSpeedTag = Regex(
    """\[\s*(/?)\s*(chậm|cham|slow|nhanh|fast)\s*]""",
    RegexOption.IGNORE_CASE,
  )
  private val reAnyBracketOrEn = Regex("""\[[^\[\]\r\n]{1,40}]|</?\s*[a-zA-Z]{1,12}\s*>""")

  fun isVieNeuEngine(engine: EngineType): Boolean =
    engine == EngineType.VIENEU_NANO || engine == EngineType.VIENEU_TURBO || engine == EngineType.VIENEU_TURBO_ONNX

  fun stripUnsupportedTagsForEngine(text: String, engine: EngineType): String {
    if (text.isBlank()) return text
    var result = text
    if (!isVieNeuEngine(engine)) {
      result = reEmotionTag.replace(result, " ")
      result = reEnOpenClose.replace(result, "")
    }
    if (engine == EngineType.ONLINE) {
      result = SpeechPauseParser.stripPauseTags(result)
      result = reSpeedTag.replace(result, "")
    }
    return result.replace(Regex("""[ \t]{2,}"""), " ").trim()
  }

  fun preprocessAppTags(text: String, languageCode: String = "vi"): String {
    if (text.isBlank()) return text
    val isVi = languageCode.startsWith("vi", ignoreCase = true)
    var current = text

    // Expand [đọc từng số]...[/đọc từng số] and [digits]...[/digits]
    var guard = 0
    while (guard++ < 4 && reDigitsBlock.containsMatchIn(current)) {
      current = reDigitsBlock.replace(current) { m ->
        expandDigitsText(m.groupValues[1], isVi)
      }
    }

    // Expand [đánh vần]...[/đánh vần] and [spell]...[/spell]
    guard = 0
    while (guard++ < 4 && reSpellBlock.containsMatchIn(current)) {
      current = reSpellBlock.replace(current) { m ->
        expandSpellText(m.groupValues[1], isVi)
      }
    }

    // Clean any unclosed/mismatched mode tags safely so they are never read aloud
    current = reOrphanModeTags.replace(current, "")
    return current.replace(Regex("""[ \t]{2,}"""), " ").trim()
  }

  fun parseSpeechSegments(text: String): List<SpeechDirectiveSegment> {
    if (text.isBlank()) return emptyList()

    // First split by pause tags, then split each pause segment by [chậm]/[nhanh] ([slow]/[fast]) blocks.
    val pauseSegs = SpeechPauseParser.parse(text)
    val result = mutableListOf<SpeechDirectiveSegment>()

    for (pSeg in pauseSegs) {
      if (pSeg.text.isBlank()) {
        if (result.isNotEmpty() && pSeg.pauseAfterMs > 0) {
          val last = result.removeAt(result.lastIndex)
          result += last.copy(pauseAfterMs = (last.pauseAfterMs + pSeg.pauseAfterMs).coerceAtMost(10_000))
        } else if (pSeg.pauseAfterMs > 0) {
          result += SpeechDirectiveSegment(text = "", pauseAfterMs = pSeg.pauseAfterMs, speedMultiplier = 1.0f)
        }
        continue
      }

      val speedSubSegments = splitBySpeedTags(pSeg.text)
      if (speedSubSegments.isEmpty()) {
        if (result.isNotEmpty() && pSeg.pauseAfterMs > 0) {
          val last = result.removeAt(result.lastIndex)
          result += last.copy(pauseAfterMs = (last.pauseAfterMs + pSeg.pauseAfterMs).coerceAtMost(10_000))
        }
        continue
      }
      speedSubSegments.forEachIndexed { idx, (subText, mult) ->
        val pauseMs = if (idx == speedSubSegments.lastIndex) pSeg.pauseAfterMs else 0
        result += SpeechDirectiveSegment(text = subText, pauseAfterMs = pauseMs, speedMultiplier = mult)
      }
    }
    return result
  }

  private fun splitBySpeedTags(text: String): List<Pair<String, Float>> {
    val matches = reSpeedTag.findAll(text).toList()
    if (matches.isEmpty()) {
      val clean = text.trim()
      return if (clean.isEmpty()) emptyList() else listOf(clean to 1.0f)
    }

    val out = mutableListOf<Pair<String, Float>>()
    var cursor = 0
    val stack = ArrayDeque<Float>()

    for (match in matches) {
      val chunk = text.substring(cursor, match.range.first).trim()
      val activeMult = stack.lastOrNull() ?: 1.0f
      if (chunk.isNotEmpty()) {
        out += chunk to activeMult
      }
      val isClose = match.groupValues[1] == "/"
      val kw = match.groupValues[2].lowercase(Locale.ROOT)
      val factor = if (kw == "chậm" || kw == "cham" || kw == "slow") SLOW_SPEED_FACTOR else FAST_SPEED_FACTOR
      if (isClose) {
        if (stack.isNotEmpty()) stack.removeLast()
      } else {
        stack.addLast(factor)
      }
      cursor = match.range.last + 1
    }

    val tail = text.substring(cursor).trim()
    if (tail.isNotEmpty()) {
      out += tail to (stack.lastOrNull() ?: 1.0f)
    }
    return out
  }

  /**
   * Locates all recognized and malformed tags in `text` for live editor syntax highlighting (S1.5).
   */
  fun findTagSpans(text: String, engine: EngineType): List<TagHighlightSpan> {
    if (text.isEmpty()) return emptyList()
    val spans = mutableListOf<TagHighlightSpan>()
    val isVieNeu = isVieNeuEngine(engine)

    for (match in reAnyBracketOrEn.findAll(text)) {
      val token = match.value
      val start = match.range.first
      val end = match.range.last + 1

      // Skip dialogue speaker prefixes like `[Minh Quân]:`
      if (token.startsWith("[") && end < text.length && (text[end] == ':' || text[end] == '：')) {
        continue
      }

      val (kind, valid) = when {
        rePauseTag.matches(token) -> TagKind.PAUSE to (engine != EngineType.ONLINE)
        reEmotionTag.matches(token) -> TagKind.EMOTION to isVieNeu
        reEnOpenClose.matches(token) -> TagKind.LANGUAGE_EN to isVieNeu
        reOrphanModeTags.matches(token) -> TagKind.SPEECH_MODE to true
        reSpeedTag.matches(token) -> TagKind.SPEED_MODIFIER to (engine != EngineType.ONLINE)
        token.startsWith("[") && looksLikeTagAttempt(token) -> TagKind.INVALID to false
        token.startsWith("<") -> TagKind.INVALID to false
        else -> continue
      }

      spans += TagHighlightSpan(start = start, endExclusive = end, isValid = valid, kind = kind)
    }
    return spans
  }

  private fun looksLikeTagAttempt(token: String): Boolean {
    val inner = token.removePrefix("[").removeSuffix("]").trim().lowercase(Locale.ROOT)
    return inner.startsWith("pause") ||
      inner.startsWith("nghỉ") ||
      inner.startsWith("nghi") ||
      inner.startsWith("ngắt") ||
      inner.startsWith("ngat") ||
      inner.startsWith("break") ||
      inner.startsWith("/") ||
      inner.startsWith("emotion") ||
      inner.startsWith("cười") ||
      inner.startsWith("thở") ||
      inner.startsWith("hắng") ||
      inner.startsWith("chậm") ||
      inner.startsWith("nhanh") ||
      inner.startsWith("slow") ||
      inner.startsWith("fast") ||
      inner.startsWith("digits") ||
      inner.startsWith("spell") ||
      inner.startsWith("đọc") ||
      inner.startsWith("đánh")
  }

  private fun expandDigitsText(raw: String, isVietnamese: Boolean): String {
    val cleaned = reOrphanModeTags.replace(raw, "").trim()
    if (cleaned.isEmpty()) return ""
    val tokens = mutableListOf<String>()
    for (ch in cleaned) {
      when {
        ch.isDigit() -> tokens += spokenDigit(ch, isVietnamese)
        ch.isLetter() -> tokens += ch.toString()
        ch == '-' || ch == '.' || ch == '/' || ch == ' ' -> Unit
        else -> Unit
      }
    }
    return tokens.joinToString(if (isVietnamese) " " else ", ")
  }

  private fun expandSpellText(raw: String, isVietnamese: Boolean): String {
    val cleaned = reOrphanModeTags.replace(raw, "").trim()
    if (cleaned.isEmpty()) return ""
    val tokens = mutableListOf<String>()
    for (ch in cleaned) {
      when {
        ch.isDigit() -> tokens += spokenDigit(ch, isVietnamese)
        ch.isLetter() -> tokens += spokenLetter(ch, isVietnamese)
        else -> Unit
      }
    }
    return tokens.joinToString(", ")
  }

  private fun spokenDigit(ch: Char, isVi: Boolean): String = if (isVi) {
    when (ch) {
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
  } else {
    when (ch) {
      '0' -> "zero"
      '1' -> "one"
      '2' -> "two"
      '3' -> "three"
      '4' -> "four"
      '5' -> "five"
      '6' -> "six"
      '7' -> "seven"
      '8' -> "eight"
      '9' -> "nine"
      else -> ch.toString()
    }
  }

  private fun spokenLetter(ch: Char, isVi: Boolean): String {
    val lower = ch.lowercaseChar()
    if (!isVi) return ch.uppercaseChar().toString()
    return when (lower) {
      'a' -> "a"
      'ă' -> "á"
      'â' -> "ớ"
      'b' -> "bê"
      'c' -> "xê"
      'd' -> "dê"
      'đ' -> "đê"
      'e' -> "e"
      'ê' -> "ê"
      'f' -> "ép"
      'g' -> "giê"
      'h' -> "hát"
      'i' -> "i"
      'j' -> "di"
      'k' -> "ca"
      'l' -> "e lờ"
      'm' -> "em mờ"
      'n' -> "en nờ"
      'o' -> "o"
      'ô' -> "ô"
      'ơ' -> "ơ"
      'p' -> "pê"
      'q' -> "quy"
      'r' -> "e rờ"
      's' -> "ét xì"
      't' -> "tê"
      'u' -> "u"
      'ư' -> "ư"
      'v' -> "vê"
      'w' -> "vê kép"
      'x' -> "ích xì"
      'y' -> "i dài"
      'z' -> "dét"
      else -> ch.uppercaseChar().toString()
    }
  }
}

/**
 * Selects a short opening snippet (or the user's current selection) for Studio quick preview (S2).
 */
object StudioPreviewSelector {
  private val sentenceEndRegex = Regex("""(?<=[.!?…\n])\s+""")

  fun selectPreviewText(
    fullText: String,
    selectionStart: Int = 0,
    selectionEnd: Int = 0,
    maxChars: Int = 200,
    maxSentences: Int = 3,
  ): String {
    if (fullText.isBlank()) return ""
    val start = minOf(selectionStart, selectionEnd).coerceIn(0, fullText.length)
    val end = maxOf(selectionStart, selectionEnd).coerceIn(0, fullText.length)

    if (end > start) {
      val selected = fullText.substring(start, end).trim()
      if (selected.isNotEmpty()) {
        return clipAtBoundary(selected, maxChars)
      }
    }

    val trimmed = fullText.trim()
    if (trimmed.length <= maxChars) return trimmed

    val sentences = trimmed.split(sentenceEndRegex).map { it.trim() }.filter { it.isNotEmpty() }
    if (sentences.isEmpty()) return clipAtBoundary(trimmed, maxChars)

    val sb = StringBuilder()
    var count = 0
    for (sentence in sentences) {
      if (count >= maxSentences) break
      if (sb.isEmpty()) {
        if (sentence.length > maxChars) {
          return clipAtBoundary(sentence, maxChars)
        }
        sb.append(sentence)
        count++
      } else {
        if (sb.length + 1 + sentence.length > maxChars) break
        sb.append(' ').append(sentence)
        count++
      }
    }
    return sb.toString().trim().ifEmpty { clipAtBoundary(trimmed, maxChars) }
  }

  private fun clipAtBoundary(text: String, maxChars: Int): String {
    if (text.length <= maxChars) return text
    val slice = text.substring(0, maxChars)
    val lastPunct = slice.lastIndexOfAny(charArrayOf('.', '!', '?', '…', ';', ','))
    if (lastPunct >= maxChars / 2) {
      return slice.substring(0, lastPunct + 1).trim()
    }
    val lastSpace = slice.lastIndexOf(' ')
    return if (lastSpace >= maxChars / 2) {
      slice.substring(0, lastSpace).trim()
    } else {
      slice.trim()
    }
  }
}
