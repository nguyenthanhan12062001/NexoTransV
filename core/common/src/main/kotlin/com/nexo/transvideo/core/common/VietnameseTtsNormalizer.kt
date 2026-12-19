package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.PronunciationDictEntry

/**
 * Normalizes Vietnamese subtitle text before TTS synthesis (B1 + B2):
 * - Applies custom user pronunciation dictionary rules (longest-match first, Unicode boundaries).
 * - Expands common abbreviations, currency symbols, percentages, units, and integer/decimal numbers.
 * - Tidies punctuation spacing so Piper/VieNeu preserve natural spoken pauses.
 */
object VietnameseTtsNormalizer {

    private val ones = arrayOf(
        "không", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín",
    )

    private val abbreviationRules: List<Pair<Regex, String>> = listOf(
        Regex("""\bTP\.\s*HCM\b""", RegexOption.IGNORE_CASE) to "thành phố Hồ Chí Minh",
        Regex("""\bHCM\b""") to "Hồ Chí Minh",
        Regex("""\bVN\b""") to "Việt Nam",
        Regex("""\bĐH\b""") to "đại học",
        Regex("""\bGS\.\s*""") to "giáo sư ",
        Regex("""\bTS\.\s*""") to "tiến sĩ ",
        Regex("""\bVD:\s*""", RegexOption.IGNORE_CASE) to "ví dụ ",
        Regex("""\bv\.v\.""", RegexOption.IGNORE_CASE) to "vân vân",
    )

    private val percentRegex = Regex("""(\d+(?:[.,]\d+)?)\s*%""")
    private val dollarRegex = Regex("""\$\s*(\d+(?:[.,]\d+)?)""")
    private val unitRegex = Regex("""(\d+(?:[.,]\d+)?)\s*(km/h|km|kg|cm|mm|USD|VND|₫|m)\b""")
    private val numberRegex = Regex("""\b(\d+)(?:([.,])(\d+))?\b""")
    private val multiSpaceRegex = Regex("""\s+""")
    private val spaceBeforePunctRegex = Regex("""\s+([,.;:!?])""")
    private val ellipsisRegex = Regex("""\.{3,}|…""")

    private val protectedSpanRegex = Regex(
        """(<en>.*?</en>|<\|emotion_\d+\|>)""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /**
     * Applies only user pronunciation dictionary rules (longest-match first, Unicode word boundaries)
     * without rewriting numbers, dates, units, abbreviations, or stripping quotes.
     * Used for engines that ship their own full normalizer (e.g., VieNeu-TTS + SeaViNormalizer).
     */
    fun applyPronunciationRulesOnly(
        raw: String,
        pronunciationRules: List<PronunciationDictEntry> = emptyList(),
    ): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || pronunciationRules.isEmpty()) return trimmed

        val sortedRules = pronunciationRules
            .filter { it.source.isNotBlank() && it.replacement.isNotBlank() }
            .sortedByDescending { it.source.trim().length }
        if (sortedRules.isEmpty()) return trimmed

        val compiled = sortedRules.map { rule ->
            val src = rule.source.trim()
            val escaped = Regex.escape(src)
            val prefix = if (src.first().isLetterOrDigit()) """(?<![\p{L}\p{N}_])""" else ""
            val suffix = if (src.last().isLetterOrDigit()) """(?![\p{L}\p{N}_])""" else ""
            val options = if (rule.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
            Regex("$prefix$escaped$suffix", options) to rule.replacement.trim()
        }

        fun replacePlainSpan(span: String): String {
            var current = span
            for ((pattern, replacement) in compiled) {
                current = pattern.replace(current) { replacement }
            }
            return current
        }

        if (!trimmed.contains('<')) {
            return replacePlainSpan(trimmed)
        }

        val sb = StringBuilder(trimmed.length)
        var cursor = 0
        for (match in protectedSpanRegex.findAll(trimmed)) {
            if (match.range.first > cursor) {
                sb.append(replacePlainSpan(trimmed.substring(cursor, match.range.first)))
            }
            sb.append(match.value)
            cursor = match.range.last + 1
        }
        if (cursor < trimmed.length) {
            sb.append(replacePlainSpan(trimmed.substring(cursor)))
        }
        return sb.toString()
    }

    fun normalize(
        raw: String,
        pronunciationRules: List<PronunciationDictEntry> = emptyList(),
    ): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""

        var text = trimmed
            .replace("“", "")
            .replace("”", "")
            .replace("\"", "")
            .replace("–", ", ")
            .replace("—", ", ")
            .replace(ellipsisRegex, "... ")

        text = applyPronunciationRulesOnly(text, pronunciationRules)

        for ((pattern, replacement) in abbreviationRules) {
            text = pattern.replace(text, replacement)
        }

        text = dollarRegex.replace(text) { m ->
            "${readDecimalOrInt(m.groupValues[1])} đô la Mỹ"
        }
        text = percentRegex.replace(text) { m ->
            "${readDecimalOrInt(m.groupValues[1])} phần trăm"
        }
        text = unitRegex.replace(text) { m ->
            val num = readDecimalOrInt(m.groupValues[1])
            val unit = when (m.groupValues[2]) {
                "km/h" -> "ki lô mét trên giờ"
                "km" -> "ki lô mét"
                "kg" -> "ki lô gam"
                "cm" -> "xăng ti mét"
                "mm" -> "mi li mét"
                "m" -> "mét"
                "USD" -> "đô la Mỹ"
                "VND", "₫" -> "đồng"
                else -> m.groupValues[2]
            }
            "$num $unit"
        }
        text = numberRegex.replace(text) { m ->
            val intPart = m.groupValues[1]
            val sep = m.groupValues[2]
            val fracPart = m.groupValues[3]
            if (sep.isNotEmpty() && fracPart.isNotEmpty()) {
                readDecimalOrInt("$intPart$sep$fracPart")
            } else {
                readIntegerToken(intPart)
            }
        }

        text = spaceBeforePunctRegex.replace(text, "$1")
        text = multiSpaceRegex.replace(text, " ").trim()
        return text
    }

    private fun readDecimalOrInt(token: String): String {
        val normalized = token.trim()
        val sepIdx = normalized.indexOfFirst { it == ',' || it == '.' }
        return if (sepIdx > 0 && sepIdx < normalized.length - 1) {
            val left = readIntegerToken(normalized.substring(0, sepIdx))
            val rightDigits = normalized.substring(sepIdx + 1)
                .filter { it.isDigit() }
                .map { ones[it - '0'] }
                .joinToString(" ")
            if (rightDigits.isNotEmpty()) "$left phẩy $rightDigits" else left
        } else {
            readIntegerToken(normalized.filter { it.isDigit() })
        }
    }

    private fun readIntegerToken(digits: String): String {
        if (digits.isEmpty()) return ""
        if (digits.length > 9 || (digits.length > 1 && digits.startsWith('0'))) {
            return digits.map { ones[it - '0'] }.joinToString(" ")
        }
        val value = digits.toLongOrNull() ?: return digits
        return readNumberVi(value)
    }

    fun readNumberVi(value: Long): String {
        if (value == 0L) return "không"
        if (value < 0L) return "âm ${readNumberVi(-value)}"
        val millions = value / 1_000_000L
        val thousands = (value % 1_000_000L) / 1_000L
        val remainder = (value % 1_000L).toInt()

        val parts = ArrayList<String>(3)
        if (millions > 0L) {
            parts.add("${readThreeDigits(millions.toInt(), forceFull = false)} triệu")
        }
        if (thousands > 0L) {
            parts.add("${readThreeDigits(thousands.toInt(), forceFull = millions > 0L)} nghìn")
        }
        if (remainder > 0) {
            parts.add(readThreeDigits(remainder, forceFull = millions > 0L || thousands > 0L))
        }
        return parts.joinToString(" ").trim()
    }

    private fun readThreeDigits(n: Int, forceFull: Boolean): String {
        val hundreds = n / 100
        val tens = (n % 100) / 10
        val units = n % 10
        val sb = StringBuilder()

        if (hundreds > 0 || forceFull) {
            sb.append(ones[hundreds]).append(" trăm")
        }
        if (tens > 1) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(ones[tens]).append(" mươi")
            when (units) {
                1 -> sb.append(" mốt")
                4 -> sb.append(" tư")
                5 -> sb.append(" lăm")
                in 2..9 -> sb.append(' ').append(ones[units])
            }
        } else if (tens == 1) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append("mười")
            when (units) {
                5 -> sb.append(" lăm")
                in 1..9 -> sb.append(' ').append(ones[units])
            }
        } else if (units > 0) {
            if (sb.isNotEmpty()) {
                sb.append(" lẻ ").append(ones[units])
            } else {
                sb.append(ones[units])
            }
        }
        return sb.toString()
    }
}
