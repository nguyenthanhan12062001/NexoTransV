package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.WordTiming

/**
 * Pure-Kotlin helper that produces word-level karaoke timings either from native ASR
 * token+timestamp arrays or via weighted character/syllable estimation when native timestamps
 * are absent or mismatched.
 */
object KaraokeTimingEstimator {

    fun estimateForSegment(
        text: String,
        startMs: Long,
        endMs: Long,
    ): List<WordTiming> {
        val clean = text.trim()
        if (clean.isEmpty() || endMs <= startMs) return emptyList()
        val words = splitDisplayWords(clean)
        if (words.isEmpty()) return emptyList()

        val totalDur = (endMs - startMs).coerceAtLeast(1L)
        val weights = words.map { w ->
            val base = w.count { it.isLetterOrDigit() }.coerceAtLeast(1)
            val punctPause = if (w.endsWith(',') || w.endsWith('.') || w.endsWith(';') || w.endsWith('!') || w.endsWith('?')) 1.5f else 0f
            base.toFloat() + punctPause
        }
        val weightSum = weights.sum().coerceAtLeast(1f)
        var cursor = startMs
        return words.mapIndexed { idx, w ->
            val dur = if (idx == words.lastIndex) {
                (endMs - cursor).coerceAtLeast(1L)
            } else {
                ((weights[idx] / weightSum) * totalDur).toLong().coerceAtLeast(1L)
            }
            val wEnd = (cursor + dur).coerceAtMost(endMs)
            val item = WordTiming(text = w, startMs = cursor, endMs = wEnd)
            cursor = wEnd
            item
        }
    }

    /**
     * Groups sherpa-onnx token pieces and per-token timestamps (in seconds relative to segment start)
     * into readable word-level timings anchored inside `[segStartMs, segEndMs]`.
     */
    fun fromNativeTokens(
        tokens: List<String>,
        timestampsSec: List<Float>,
        segStartMs: Long,
        segEndMs: Long,
        fallbackText: String,
    ): List<WordTiming> {
        if (tokens.isEmpty() || tokens.size != timestampsSec.size || segEndMs <= segStartMs) {
            return estimateForSegment(fallbackText, segStartMs, segEndMs)
        }
        val grouped = mutableListOf<WordTiming>()
        val buf = StringBuilder()
        var wordStart = segStartMs
        var hasWord = false

        for (i in tokens.indices) {
            val raw = tokens[i]
            if (raw.startsWith("<|") && raw.endsWith("|>")) continue
            val tMs = (segStartMs + (timestampsSec[i].toDouble() * 1000.0).toLong())
                .coerceIn(segStartMs, segEndMs)
            val startsNewWord = raw.startsWith(" ") || raw.startsWith("▁") || isCjkToken(raw)
            val cleaned = raw.trimStart(' ', '▁')
            if (cleaned.isEmpty()) continue

            if (startsNewWord && hasWord) {
                grouped.add(WordTiming(buf.toString(), wordStart, maxOf(wordStart + 1L, tMs).coerceAtMost(segEndMs)))
                buf.clear()
                hasWord = false
            }
            if (!hasWord) {
                wordStart = tMs
                hasWord = true
            }
            buf.append(cleaned)
        }
        if (hasWord && buf.isNotEmpty()) {
            grouped.add(WordTiming(buf.toString(), wordStart, segEndMs))
        }
        return if (grouped.isEmpty()) estimateForSegment(fallbackText, segStartMs, segEndMs) else grouped
    }

    fun activeWordIndex(timings: List<WordTiming>, playheadMs: Long): Int {
        if (timings.isEmpty()) return -1
        for (i in timings.indices) {
            val w = timings[i]
            if (playheadMs >= w.startMs && playheadMs < w.endMs) return i
        }
        return if (playheadMs >= timings.last().endMs) timings.lastIndex else -1
    }

    private fun splitDisplayWords(text: String): List<String> {
        val whitespaceParts = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (whitespaceParts.size > 1) return whitespaceParts
        // Compact CJK/Japanese fallback: split per char cluster so karaoke highlights progress smoothly
        if (text.any { isCjkChar(it) }) {
            return text.map { it.toString() }.filter { it.isNotBlank() }
        }
        return whitespaceParts
    }

    private fun isCjkToken(tok: String): Boolean = tok.length == 1 && isCjkChar(tok[0])

    private fun isCjkChar(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3040..0x30FF || code in 0xAC00..0xD7AF
    }
}
