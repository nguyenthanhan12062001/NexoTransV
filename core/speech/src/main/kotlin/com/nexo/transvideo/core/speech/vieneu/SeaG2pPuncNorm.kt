package com.nexo.transvideo.core.speech.vieneu

/**
 * Pure Kotlin port of `sea-g2p/src/punc.rs`:
 * - `collapsePunctRuns`: collapses consecutive punctuation marks separated by spaces/tabs
 *   to the single strongest prosodic mark (`?` > `!` > `.` > `,;:`), first winning on tie.
 * - `applyPuncNorm`: softens short non-final `.` fragments (1–2 words -> `,`) and enforces
 *   predictable trailing punctuation.
 */
object SeaG2pPuncNorm {
  private const val SHORT_SENTENCE_MAX_WORDS = 4
  private const val SUPER_SHORT_MAX_WORDS = 2

  private val rePunctRun = Regex("""[.,!?;:](?:[ \t]*[.,!?;:])+""")
  private val reSentenceDot = Regex("""\.(\s+|$)""")
  private val reWhitespace = Regex("""\s+""")
  private val reEmotionTag = Regex("""<\|emotion_\d+\|>""")

  private fun punctRank(c: Char): Int = when (c) {
    '?' -> 3
    '!' -> 2
    '.' -> 1
    else -> 0
  }

  private fun isTrailingPunct(c: Char): Boolean =
    c == ',' || c == '.' || c == '!' || c == '?' || c == ';' || c == ':' ||
      c == '\u2026' || c == '\u2025' || c == '\u2024'

  private fun isSentenceEnd(c: Char): Boolean =
    c == ',' || c == '.' || c == '!' || c == '?'

  private fun wordCount(text: String): Int {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return 0
    return reWhitespace.split(trimmed).count { tok ->
      !reEmotionTag.matches(tok) && tok.any { it.isLetterOrDigit() }
    }
  }

  fun collapsePunctRuns(text: String): String {
    return rePunctRun.replace(text) { m ->
      var best: Char? = null
      for (c in m.value) {
        if (c.isWhitespace()) continue
        if (best == null || punctRank(c) > punctRank(best)) {
          best = c
        }
      }
      best?.toString().orEmpty()
    }
  }

  private fun softenShortSegments(text: String): String {
    val dots = reSentenceDot.findAll(text).toList()
    if (dots.isEmpty()) return text

    val result = StringBuilder(text.length)
    var last = 0
    for (m in dots) {
      val dotPos = m.range.first
      val afterEnd = m.range.last + 1
      val segment = text.substring(last, dotPos)
      val ws = text.substring(dotPos + 1, afterEnd)
      val hasMore = reEmotionTag.replace(text.substring(afterEnd), "").any { it.isLetterOrDigit() }

      result.append(segment)
      val wc = wordCount(segment)
      if (hasMore && wc in 1..SUPER_SHORT_MAX_WORDS) {
        result.append(',')
      } else {
        result.append('.')
      }
      result.append(ws)
      last = afterEnd
    }
    if (last < text.length) {
      result.append(text, last, text.length)
    }
    return result.toString()
  }

  fun applyPuncNorm(text: String): String {
    val initialTrimmed = text.trimEnd()
    if (initialTrimmed.isEmpty()) return initialTrimmed

    val softened = softenShortSegments(initialTrimmed).trimEnd()
    if (softened.isEmpty()) return "."

    return if (wordCount(softened) <= SHORT_SENTENCE_MAX_WORDS) {
      val stripped = softened.trimEnd { c -> isTrailingPunct(c) || c.isWhitespace() }
      if (stripped.isEmpty()) "." else "$stripped."
    } else {
      val lastChar = softened.last()
      if (isSentenceEnd(lastChar)) softened else "$softened."
    }
  }
}
