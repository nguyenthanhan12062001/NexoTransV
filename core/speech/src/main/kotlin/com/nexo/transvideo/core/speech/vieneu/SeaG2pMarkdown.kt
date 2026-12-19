package com.nexo.transvideo.core.speech.vieneu

/**
 * Pure Kotlin port of `sea-g2p/src/core/markdown.rs`:
 * strips CommonMark headings, bullets, links, horizontal rules, quotes (when followed by a letter),
 * and nested emphasis markers while keeping arithmetic (`5 * 3`), comparisons (`> 5 triệu`),
 * and snake_case (`a_b_c`) untouched.
 */
object SeaG2pMarkdown {
  private val reLink = Regex("""!?\[([^\]\n]+)\]\([^)\s]+(?:\s+"[^"]*")?\)""")
  private val reRule = Regex("""(?m)^[ \t]*(?:-(?:[ \t]*-){2,}|\*(?:[ \t]*\*){2,}|_(?:[ \t]*_){2,})[ \t]*$""")
  private val reHeading = Regex("""(?m)^[ \t]{0,3}#{1,6}[ \t]+""")
  private val reQuote = Regex("""(?m)^[ \t]*>[ \t]*(\p{L})""")
  private val reBullet = Regex("""(?m)^[ \t]*[-*+][ \t]+""")

  private val emphasisMarkers: List<Pair<Regex, Boolean>> = listOf(
    "***", "**", "*", "~~", "___", "__", "_"
  ).map { m ->
    val intraword = m.startsWith('*')
    val body = if (m.startsWith('_')) {
      """[^\s_](?:[^_\n]*?[^\s_])?"""
    } else {
      """\S(?:[^\n]*?\S)?"""
    }
    val esc = Regex.escape(m)
    Regex("""(^|[^\p{L}\p{N}*_~])$esc($body)$esc""") to intraword
  }

  private fun isMarker(c: Char): Boolean = c == '*' || c == '_' || c == '~'

  private val triggerChars = charArrayOf('*', '_', '~', '#', '[', '>', '-', '+')

  fun stripMarkdown(text: String): String {
    if (text.indexOfAny(triggerChars) < 0) return text

    var out = reLink.replace(text) { m -> m.groupValues[1] }
    out = reRule.replace(out, "")
    out = reHeading.replace(out, "")
    out = reQuote.replace(out) { m -> m.groupValues[1] }
    out = reBullet.replace(out, "")

    repeat(3) {
      val before = out
      for ((re, intraword) in emphasisMarkers) {
        val src = out
        out = re.replace(src) { m ->
          val afterIdx = m.range.last + 1
          val next = if (afterIdx < src.length) src[afterIdx] else null
          if (next != null && (isMarker(next) || (!intraword && next.isLetterOrDigit()))) {
            m.value
          } else {
            val gap = if (next != null && next.isLetterOrDigit()) " " else ""
            "${m.groupValues[1]}${m.groupValues[2]}$gap"
          }
        }
      }
      if (out == before) return out
    }
    return out
  }
}
