package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TargetLanguage

data class TranslationQualityReport(
    val issues: List<String>,
    val confidence: Float,
) {
    val needsReview: Boolean get() = issues.isNotEmpty()
    val summary: String? get() = issues.takeIf { it.isNotEmpty() }?.joinToString(" • ")
}

/**
 * Deterministic rule-based post-translation verifier (covers B3, B6, and degenerate output guards).
 */
object TranslationQualityGuard {

    private val numberRegex = Regex("""\d+(?:[.,]\d+)?""")
    private val whitespaceRegex = Regex("""\s+""")

    fun evaluate(
        sourceText: String,
        translatedText: String,
        sourceLanguage: SourceLanguage = SourceLanguage.CHINESE,
        targetLanguage: TargetLanguage = TargetLanguage.VIETNAMESE,
    ): TranslationQualityReport {
        val src = sourceText.trim()
        val dst = translatedText.trim()
        val issues = ArrayList<String>(4)
        var score = 1.0f

        if (dst.isEmpty()) {
            return TranslationQualityReport(listOf("Bản dịch trống"), 0.0f)
        }
        if (dst.none { it.isLetterOrDigit() }) {
            return TranslationQualityReport(listOf("Chỉ chứa dấu câu"), 0.1f)
        }
        if (dst.contains(TranslationContextCodec.CONTEXT_MARKER)) {
            issues.add("Rò rỉ thẻ ngữ cảnh")
            score -= 0.6f
        }
        if (targetLanguage == TargetLanguage.VIETNAMESE && containsCjk(dst)) {
            issues.add("Còn ký tự Hán")
            score -= 0.45f
        }
        if (targetLanguage == TargetLanguage.VIETNAMESE && sourceLanguage == SourceLanguage.JAPANESE && containsJapaneseKana(dst)) {
            issues.add("Còn ký tự tiếng Nhật")
            score -= 0.45f
        }
        if (targetLanguage == TargetLanguage.VIETNAMESE && sourceLanguage == SourceLanguage.KOREAN && containsHangul(dst)) {
            issues.add("Còn ký tự tiếng Hàn")
            score -= 0.45f
        }
        if (targetLanguage == TargetLanguage.VIETNAMESE && sourceLanguage == SourceLanguage.THAI && containsThai(dst)) {
            issues.add("Còn ký tự tiếng Thái")
            score -= 0.45f
        }
        if (targetLanguage == TargetLanguage.VIETNAMESE && looksLikeUntranslatedEnglish(src, dst, sourceLanguage)) {
            issues.add("Nghi còn tiếng Anh chưa dịch")
            score -= 0.5f
        }
        if (hasRepeatedNgramLoop(dst)) {
            issues.add("Lặp từ liên tiếp")
            score -= 0.5f
        }
        if (src.isNotEmpty() && src.length >= 2) {
            val ratioLimit = when (sourceLanguage) {
                SourceLanguage.CHINESE, SourceLanguage.CANTONESE, SourceLanguage.JAPANESE -> maxOf(70, src.length * 10)
                SourceLanguage.KOREAN, SourceLanguage.THAI -> maxOf(75, src.length * 6)
                else -> maxOf(80, src.length * 4)
            }
            if (dst.length > ratioLimit) {
                issues.add("Bản dịch dài bất thường")
                score -= 0.3f
            }
        }
        if (src.isNotEmpty() && hasMissingDigits(src, dst)) {
            issues.add("Thiếu chữ số từ câu gốc")
            score -= 0.25f
        }
        if (dst.any { it.code < 0x20 && it != '\t' && it != ' ' }) {
            issues.add("Chứa ký tự điều khiển lỗi")
            score -= 0.4f
        }

        return TranslationQualityReport(
            issues = issues,
            confidence = score.coerceIn(0.05f, 1.0f),
        )
    }

    fun containsCjk(text: String): Boolean {
        return text.any { ch ->
            val code = ch.code
            code in 0x4E00..0x9FFF ||
                code in 0x3400..0x4DBF ||
                code in 0xF900..0xFAFF
        }
    }

    fun containsJapaneseKana(text: String): Boolean {
        return text.any { ch ->
            val code = ch.code
            code in 0x3040..0x309F || code in 0x30A0..0x30FF
        }
    }

    fun containsHangul(text: String): Boolean {
        return text.any { ch ->
            val code = ch.code
            code in 0xAC00..0xD7AF ||
                code in 0x1100..0x11FF ||
                code in 0x3130..0x318F
        }
    }

    fun containsThai(text: String): Boolean {
        return text.any { ch -> ch.code in 0x0E00..0x0E7F }
    }

    fun hasVietnameseDiacritics(text: String): Boolean {
        return text.any { ch ->
            val code = ch.code
            code in 0x00C0..0x024F || code in 0x1EA0..0x1EF9
        }
    }

    fun looksLikeUntranslatedEnglish(
        source: String,
        translated: String,
        sourceLanguage: SourceLanguage = SourceLanguage.CHINESE,
    ): Boolean {
        val dst = translated.trim()
        if (dst.isEmpty()) return false
        if (sourceLanguage == SourceLanguage.ENGLISH &&
            dst.equals(source.trim(), ignoreCase = true) &&
            dst.count { it.isLetter() } >= 2
        ) {
            return true
        }
        if (hasVietnameseDiacritics(dst)) return false
        val tokens = wordTokenRegex.findAll(dst.lowercase())
            .map { it.value }
            .filter { it.any { ch -> ch in 'a'..'z' } }
            .toList()
        if (tokens.size < 2) return false
        val viHits = tokens.count { it in asciiVietnameseWords }
        if (viHits >= 2) return false
        val enHits = tokens.count { it in englishStopwords }
        return when {
            tokens.size >= 4 -> enHits >= 2 && enHits > viHits
            tokens.size == 3 -> enHits >= 2 && viHits == 0
            else -> tokens.all { it in englishStopwords } && viHits == 0
        }
    }

    fun hasRepeatedNgramLoop(text: String): Boolean {
        val words = text.lowercase().split(whitespaceRegex).filter { it.isNotEmpty() }
        if (words.size < 6) return false
        for (n in 1..4) {
            if (words.size < n * 3) continue
            for (start in 0..(words.size - n * 3)) {
                var same = true
                for (k in 0 until n) {
                    if (words[start + k] != words[start + n + k] ||
                        words[start + k] != words[start + 2 * n + k]
                    ) {
                        same = false
                        break
                    }
                }
                if (same) return true
            }
        }
        return false
    }

    private fun hasMissingDigits(source: String, translated: String): Boolean {
        val srcNumbers = numberRegex.findAll(source).map { it.value.replace(",", "") }.toSet()
        if (srcNumbers.isEmpty()) return false
        val dstNumbers = numberRegex.findAll(translated).map { it.value.replace(",", "") }.toSet()
        return srcNumbers.any { it !in dstNumbers }
    }

    private val wordTokenRegex = Regex("""[a-z']+""")

    private val englishStopwords = setOf(
        "the", "is", "are", "am", "was", "were", "be", "been", "being",
        "to", "of", "and", "or", "in", "on", "at", "for", "with", "from",
        "that", "this", "these", "those", "it", "you", "we", "they", "he", "she",
        "my", "your", "his", "her", "our", "their", "me", "him", "us", "them",
        "not", "no", "yes", "okay", "ok", "don't", "doesn't", "didn't", "can't",
        "won't", "i'm", "you're", "it's", "that's", "we're", "they're", "he's",
        "what", "why", "how", "when", "where", "who", "which",
        "have", "has", "had", "do", "does", "did", "will", "would", "can", "could",
        "should", "may", "might", "must", "shall",
        "just", "very", "too", "so", "but", "if", "because", "about", "into", "out",
        "here", "there", "now", "then", "still", "already", "really", "actually",
        "please", "sorry", "thank", "thanks", "hello", "hey", "wait", "stop", "come",
        "go", "going", "want", "know", "think", "feel", "need", "like", "make", "take",
        "let", "let's", "never", "always", "right", "good", "bad", "time", "day", "today",
    )

    private val asciiVietnameseWords = setOf(
        "anh", "em", "toi", "ban", "minh", "cau", "ong", "ba", "chu", "co",
        "khong", "chua", "roi", "duoc", "cho", "cua", "nay", "kia", "day", "sao",
        "dau", "nao", "lam", "muon", "biet", "xem", "di", "ve", "noi", "nghe",
        "an", "uong", "nha", "tien", "thoi", "nhe", "nha", "nhi", "ma", "chu",
    )
}
