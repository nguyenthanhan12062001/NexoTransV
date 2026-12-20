package com.nexo.transvideo.core.common

/**
 * Deterministic multi-line translation metadata encoder/decoder shared between
 * Kotlin translation requests and native llama.cpp prompt construction (keeps JNI ABI unchanged).
 */
object TranslationContextCodec {
    const val CONCISE_PREFIX = "__CONCISE__:"
    const val CONTEXT_MARKER = "__CTX_META__:"

    data class LineContext(
        val maxSyllables: Int? = null,
        val prevContext: String? = null,
        val nextContext: String? = null,
        val glossary: List<Pair<String, String>> = emptyList(),
        val speakerPronouns: String? = null,
        val speakerLabel: String? = null,
    )

    fun encodeLineWithContext(sourceText: String, context: LineContext?): String {
        if (context == null) return sourceText
        val parts = ArrayList<String>(5)
        if (context.maxSyllables != null && context.maxSyllables > 0) {
            parts.add("MAX_SYL=${context.maxSyllables}")
        }
        context.prevContext?.trim()?.takeIf { it.isNotEmpty() }?.let {
            parts.add("PREV=${it.replace('\n', ' ').replace('|', ' ').take(120)}")
        }
        context.nextContext?.trim()?.takeIf { it.isNotEmpty() }?.let {
            parts.add("NEXT=${it.replace('\n', ' ').replace('|', ' ').take(120)}")
        }
        context.speakerPronouns?.trim()?.takeIf { it.isNotEmpty() }?.let {
            parts.add("PRON=${it.replace('\n', ' ').replace('|', ' ').take(48)}")
        }
        if (context.glossary.isNotEmpty()) {
            val g = context.glossary
                .filter { it.first.isNotBlank() && it.second.isNotBlank() }
                .take(8)
                .joinToString(";") { "${it.first.trim()}=>${it.second.trim()}" }
            if (g.isNotEmpty()) parts.add("GLOSS=$g")
        }
        if (parts.isEmpty()) return sourceText
        return "$CONTEXT_MARKER${parts.joinToString("|")}\n$sourceText"
    }

    fun stripContextPrefix(encoded: String): String {
        if (!encoded.startsWith(CONTEXT_MARKER)) return encoded
        val nl = encoded.indexOf('\n')
        return if (nl >= 0 && nl + 1 < encoded.length) encoded.substring(nl + 1) else encoded
    }
}
