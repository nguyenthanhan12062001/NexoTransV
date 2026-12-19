package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.PronunciationDictEntry
import java.util.UUID

sealed interface ImportedDictionary {
    data class Pronunciation(val entries: List<PronunciationDictEntry>) : ImportedDictionary
    data class Glossary(val entries: List<DubbingGlossaryEntry>) : ImportedDictionary
}

/**
 * Pure-Kotlin JSON codec for importing/exporting:
 * 1. TTS pronunciation dictionaries matching `nexotts_pronunciation_dict.json`:
 *    `[{ "id": "...", "source": "...", "replacement": "...", "caseSensitive"?: true }]`
 * 2. Translation glossaries:
 *    `[{ "sourceTerm": "...", "targetTerm": "..." }]`
 */
object DictionaryJsonCodec {

    fun encodePronunciationDict(entries: List<PronunciationDictEntry>): String {
        val sb = StringBuilder()
        sb.append("[\n")
        entries.forEachIndexed { idx, entry ->
            sb.append("    {\n")
            sb.append("        \"id\": ").append(quoteJson(entry.id)).append(",\n")
            sb.append("        \"source\": ").append(quoteJson(entry.source)).append(",\n")
            sb.append("        \"replacement\": ").append(quoteJson(entry.replacement))
            if (entry.caseSensitive) {
                sb.append(",\n        \"caseSensitive\": true")
            }
            sb.append("\n    }")
            if (idx < entries.lastIndex) sb.append(',')
            sb.append('\n')
        }
        sb.append(']')
        return sb.toString()
    }

    fun encodeGlossary(entries: List<DubbingGlossaryEntry>): String {
        val sb = StringBuilder()
        sb.append("[\n")
        entries.forEachIndexed { idx, entry ->
            sb.append("    {\n")
            sb.append("        \"sourceTerm\": ").append(quoteJson(entry.sourceTerm)).append(",\n")
            sb.append("        \"targetTerm\": ").append(quoteJson(entry.targetTerm)).append('\n')
            sb.append("    }")
            if (idx < entries.lastIndex) sb.append(',')
            sb.append('\n')
        }
        sb.append(']')
        return sb.toString()
    }

    fun decodePronunciationDict(rawJson: String): Result<List<PronunciationDictEntry>> = runCatching {
        val items = parseObjectArray(rawJson)
        items.mapNotNull { obj ->
            val source = (obj["source"] as? String)?.trim().orEmpty()
            val replacement = (obj["replacement"] as? String)?.trim().orEmpty()
            if (source.isEmpty() || replacement.isEmpty()) return@mapNotNull null
            val rawId = (obj["id"] as? String)?.trim().orEmpty()
            val id = rawId.ifEmpty { "dict_${UUID.randomUUID().toString().replace("-", "").take(10)}" }
            val caseSensitive = (obj["caseSensitive"] as? Boolean) ?: false
            PronunciationDictEntry(
                id = id,
                source = source,
                replacement = replacement,
                caseSensitive = caseSensitive,
            )
        }
    }

    fun decodeGlossary(rawJson: String): Result<List<DubbingGlossaryEntry>> = runCatching {
        val items = parseObjectArray(rawJson)
        items.mapNotNull { obj ->
            val sourceTerm = (obj["sourceTerm"] as? String)?.trim().orEmpty()
            val targetTerm = (obj["targetTerm"] as? String)?.trim().orEmpty()
            if (sourceTerm.isEmpty() || targetTerm.isEmpty()) return@mapNotNull null
            DubbingGlossaryEntry(sourceTerm = sourceTerm, targetTerm = targetTerm)
        }
    }

    /**
     * Auto-detects whether [rawJson] is a pronunciation dictionary (`replacement`)
     * or a translation glossary (`targetTerm`).
     */
    fun decodeAuto(rawJson: String): Result<ImportedDictionary> = runCatching {
        val items = parseObjectArray(rawJson)
        if (items.isEmpty()) {
            return@runCatching ImportedDictionary.Pronunciation(emptyList())
        }
        val isPronunciation = items.any { it.containsKey("replacement") || it.containsKey("source") }
        val isGlossary = items.any { it.containsKey("targetTerm") || it.containsKey("sourceTerm") }
        when {
            isPronunciation && !isGlossary -> {
                ImportedDictionary.Pronunciation(decodePronunciationDict(rawJson).getOrThrow())
            }
            isGlossary -> {
                ImportedDictionary.Glossary(decodeGlossary(rawJson).getOrThrow())
            }
            else -> {
                error("File JSON không khớp định dạng từ điển phát âm hoặc bảng thuật ngữ dịch.")
            }
        }
    }

    fun mergePronunciationDict(
        existing: List<PronunciationDictEntry>,
        incoming: List<PronunciationDictEntry>,
    ): List<PronunciationDictEntry> {
        val out = LinkedHashMap<String, PronunciationDictEntry>()
        for (item in existing) {
            val key = ruleDedupKey(item.source, item.caseSensitive)
            out[key] = item
        }
        for (item in incoming) {
            if (item.source.isBlank() || item.replacement.isBlank()) continue
            val key = ruleDedupKey(item.source, item.caseSensitive)
            out[key] = item
        }
        return out.values.toList()
    }

    fun mergeGlossary(
        existing: List<DubbingGlossaryEntry>,
        incoming: List<DubbingGlossaryEntry>,
    ): List<DubbingGlossaryEntry> {
        val out = LinkedHashMap<String, DubbingGlossaryEntry>()
        for (item in existing) {
            out[item.sourceTerm.trim().lowercase()] = item
        }
        for (item in incoming) {
            val cleanSrc = item.sourceTerm.trim()
            val cleanDst = item.targetTerm.trim()
            if (cleanSrc.isEmpty() || cleanDst.isEmpty()) continue
            out[cleanSrc.lowercase()] = DubbingGlossaryEntry(cleanSrc, cleanDst)
        }
        return out.values.toList()
    }

    private fun ruleDedupKey(source: String, caseSensitive: Boolean): String {
        val trimmed = source.trim()
        return if (caseSensitive) "CS:$trimmed" else "CI:${trimmed.lowercase()}"
    }

    private fun quoteJson(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun parseObjectArray(rawJson: String): List<Map<String, Any?>> {
        val cleaned = rawJson.removePrefix("\uFEFF").trim()
        require(cleaned.isNotEmpty()) { "File JSON trống." }
        val parser = MiniJsonParser(cleaned)
        val root = parser.parseValue()
        parser.skipWhitespace()
        require(parser.isAtEnd()) { "File JSON có ký tự dư thừa sau phần dữ liệu." }
        @Suppress("UNCHECKED_CAST")
        return when (root) {
            is List<*> -> root.map { item ->
                item as? Map<String, Any?>
                    ?: error("Mỗi phần tử trong file JSON phải là một đối tượng {...}.")
            }
            else -> error("File JSON từ điển phải là một mảng [...].")
        }
    }

    private class MiniJsonParser(private val src: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) error("Kết thúc JSON bất ngờ.")
            return when (val ch = src[pos]) {
                '[' -> parseArray()
                '{' -> parseObject()
                '"' -> parseString()
                't' -> { consumeLiteral("true"); true }
                'f' -> { consumeLiteral("false"); false }
                'n' -> { consumeLiteral("null"); null }
                '-', in '0'..'9' -> parseNumber()
                else -> error("Ký tự JSON không hợp lệ '$ch' tại vị trí $pos.")
            }
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                if (pos >= src.length) error("Thiếu dấu ']' đóng mảng JSON.")
                when (src[pos]) {
                    ',' -> {
                        pos++
                        skipWhitespace()
                    }
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> error("Mong đợi ',' hoặc ']' trong mảng JSON tại vị trí $pos.")
                }
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (pos >= src.length || src[pos] != '"') {
                    error("Mong đợi tên trường JSON trong dấu ngoặc kép tại vị trí $pos.")
                }
                val key = parseString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') {
                    error("Thiếu dấu ':' sau tên trường '$key'.")
                }
                pos++
                map[key] = parseValue()
                skipWhitespace()
                if (pos >= src.length) error("Thiếu dấu '}' đóng đối tượng JSON.")
                when (src[pos]) {
                    ',' -> {
                        pos++
                        skipWhitespace()
                    }
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> error("Mong đợi ',' hoặc '}' trong đối tượng JSON tại vị trí $pos.")
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) error("Chuỗi escape JSON không hoàn chỉnh.")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) error("Mã unicode \\u không hợp lệ.")
                                val hex = src.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> error("Ký tự escape không hợp lệ '\\$esc'.")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            error("Thiếu dấu ngoặc kép đóng chuỗi JSON.")
        }

        private fun parseNumber(): Double {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            if (pos < src.length && src[pos] == '.') {
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            return src.substring(start, pos).toDoubleOrNull()
                ?: error("Số JSON không hợp lệ tại vị trí $start.")
        }

        private fun consumeLiteral(literal: String) {
            if (!src.startsWith(literal, startIndex = pos)) {
                error("Mong đợi '$literal' tại vị trí $pos.")
            }
            pos += literal.length
        }
    }
}
