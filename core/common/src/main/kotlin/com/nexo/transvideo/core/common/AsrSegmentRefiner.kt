package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.SourceLanguage

/**
 * Refines raw VAD/ASR segments before translation (P2):
 * - Merges consecutive short cues when silence gap is tiny and previous cue lacks terminal punctuation.
 * - Splits overly long cues at sentence-ending punctuation proportionally by character position.
 */
object AsrSegmentRefiner {

    private val terminalPunctuation = setOf('。', '！', '？', '.', '!', '?', '；', ';')
    private val clauseContinuationPunctuation = setOf('，', ',', '、', '：', ':')
    private val splitPunctuation = setOf('。', '！', '？', '.', '!', '?', '；', ';', '，', ',')

    fun refine(
        cues: List<TimedSpeechCue>,
        mergeGapMs: Long = 380L,
        maxMergedDurationMs: Long = 9_000L,
        splitDurationThresholdMs: Long = 10_000L,
        splitCharThreshold: Int = 42,
        sourceLanguage: SourceLanguage = SourceLanguage.CHINESE,
    ): List<TimedSpeechCue> {
        if (cues.isEmpty()) return emptyList()
        val effectiveSplitChars = when {
            splitCharThreshold != 42 -> splitCharThreshold
            sourceLanguage.isCompactScript -> 42
            sourceLanguage == SourceLanguage.KOREAN || sourceLanguage == SourceLanguage.THAI -> 64
            else -> 96
        }
        val sorted = cues
            .filter { it.text.isNotBlank() && it.endMs > it.startMs }
            .sortedBy { it.startMs }
        if (sorted.isEmpty()) return emptyList()

        // Pass 1: Merge fragmented mid-sentence cues without collapsing distinct short utterances
        val merged = ArrayList<TimedSpeechCue>(sorted.size)
        for (cue in sorted) {
            val prev = merged.lastOrNull()
            if (prev != null) {
                val gap = cue.startMs - prev.endMs
                val combinedDuration = cue.endMs - prev.startMs
                val prevText = prev.text.trim()
                val prevLast = prevText.lastOrNull()
                val hasContinuationPunct = prevLast != null && prevLast in clauseContinuationPunctuation
                val missingTerminalShortPause = prevLast != null &&
                    prevLast !in terminalPunctuation &&
                    prevText.length >= 4 &&
                    gap <= minOf(mergeGapMs, 280L)
                if ((hasContinuationPunct && gap in 0L..mergeGapMs || (missingTerminalShortPause && gap >= 0L)) &&
                    combinedDuration <= maxMergedDurationMs
                ) {
                    val separator = if (isCjkBoundary(prevText, cue.text.trim())) "" else " "
                    merged[merged.lastIndex] = TimedSpeechCue(
                        startMs = prev.startMs,
                        endMs = cue.endMs,
                        text = "$prevText$separator${cue.text.trim()}".trim(),
                    )
                    continue
                }
            }
            merged.add(cue.copy(text = cue.text.trim()))
        }

        // Pass 2: Split overly long cues at natural punctuation
        val output = ArrayList<TimedSpeechCue>(merged.size)
        for (cue in merged) {
            val duration = cue.endMs - cue.startMs
            if (duration > splitDurationThresholdMs || cue.text.length > effectiveSplitChars) {
                output.addAll(splitByPunctuation(cue, effectiveSplitChars))
            } else {
                output.add(cue)
            }
        }
        return output
    }

    private fun splitByPunctuation(cue: TimedSpeechCue, targetChars: Int): List<TimedSpeechCue> {
        val text = cue.text.trim()
        val pieces = ArrayList<String>()
        val current = StringBuilder()

        for (i in text.indices) {
            val ch = text[i]
            current.append(ch)
            val atHardPunct = ch in terminalPunctuation && current.length >= 6
            val atSoftPunct = ch in splitPunctuation && current.length >= targetChars
            if ((atHardPunct || atSoftPunct) && i < text.lastIndex) {
                val piece = current.toString().trim()
                if (piece.isNotEmpty()) {
                    pieces.add(piece)
                }
                current.setLength(0)
            }
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) {
            pieces.add(tail)
        }
        if (pieces.size <= 1) return listOf(cue)

        val totalChars = pieces.sumOf { it.length }.coerceAtLeast(1)
        val totalDuration = (cue.endMs - cue.startMs).coerceAtLeast(pieces.size * 200L)
        var cursorMs = cue.startMs
        return pieces.mapIndexed { idx, piece ->
            val endMs = if (idx == pieces.lastIndex) {
                cue.endMs
            } else {
                val share = (totalDuration * piece.length) / totalChars
                (cursorMs + share.coerceAtLeast(250L)).coerceAtMost(cue.endMs - (pieces.size - 1 - idx) * 150L)
            }
            val seg = TimedSpeechCue(cursorMs, endMs.coerceAtLeast(cursorMs + 100L), piece)
            cursorMs = seg.endMs
            seg
        }
    }

    private fun isCjkBoundary(left: String, right: String): Boolean {
        val a = left.lastOrNull()?.toString() ?: return false
        val b = right.firstOrNull()?.toString() ?: return false
        val aCompact = TranslationQualityGuard.containsCjk(a) || TranslationQualityGuard.containsJapaneseKana(a)
        val bCompact = TranslationQualityGuard.containsCjk(b) || TranslationQualityGuard.containsJapaneseKana(b)
        return aCompact && bCompact
    }
}
