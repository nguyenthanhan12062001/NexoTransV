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
        if (hasRepeatedNgramLoop(dst)) {
            issues.add("Lặp từ liên tiếp")
            score -= 0.5f
        }
        if (src.isNotEmpty() && src.length >= 2) {
            val ratioLimit = when (sourceLanguage) {
                SourceLanguage.CHINESE, SourceLanguage.CANTONESE, SourceLanguage.JAPANESE -> maxOf(70, src.length * 10)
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
}
