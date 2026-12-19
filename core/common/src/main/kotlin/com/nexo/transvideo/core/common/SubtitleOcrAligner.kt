package com.nexo.transvideo.core.common

import kotlin.math.max
import kotlin.math.min

data class OcrSubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val confidence: Float = 1.0f,
)

data class TimedSpeechCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/**
 * Reconciles ASR segments with hardcoded (burned-in) subtitle OCR cues.
 * When temporal overlap between an ASR cue and an OCR cue is high, prefers the OCR text
 * (which is much more accurate for proper nouns and noisy backgrounds) and refines boundaries.
 */
object SubtitleOcrAligner {

    fun alignAsrWithOcr(
        asrCues: List<TimedSpeechCue>,
        ocrCues: List<OcrSubtitleCue>,
        minOverlapRatio: Float = 0.45f,
        minOcrConfidence: Float = 0.6f,
    ): List<TimedSpeechCue> {
        if (ocrCues.isEmpty()) return asrCues
        val cleanOcr = ocrCues
            .filter { it.text.isNotBlank() && it.endMs > it.startMs && it.confidence >= minOcrConfidence }
            .sortedBy { it.startMs }
        if (cleanOcr.isEmpty()) return asrCues

        val usedOcrIndices = mutableSetOf<Int>()
        val result = ArrayList<TimedSpeechCue>(asrCues.size + cleanOcr.size / 2)

        for (asr in asrCues) {
            val asrDur = (asr.endMs - asr.startMs).coerceAtLeast(1L)
            var bestIdx = -1
            var bestScore = 0f

            for (i in cleanOcr.indices) {
                val ocr = cleanOcr[i]
                val overlap = (min(asr.endMs, ocr.endMs) - max(asr.startMs, ocr.startMs)).coerceAtLeast(0L)
                if (overlap <= 0L) continue
                val ocrDur = (ocr.endMs - ocr.startMs).coerceAtLeast(1L)
                val union = max(asr.endMs, ocr.endMs) - min(asr.startMs, ocr.startMs)
                val overlapRatio = max(overlap.toFloat() / asrDur.toFloat(), overlap.toFloat() / ocrDur.toFloat())
                val iou = overlap.toFloat() / union.coerceAtLeast(1L).toFloat()
                val score = 0.7f * overlapRatio + 0.3f * iou
                if (overlapRatio >= minOverlapRatio && score > bestScore) {
                    bestScore = score
                    bestIdx = i
                }
            }

            if (bestIdx >= 0) {
                usedOcrIndices.add(bestIdx)
                val matched = cleanOcr[bestIdx]
                result.add(
                    TimedSpeechCue(
                        startMs = min(asr.startMs, matched.startMs),
                        endMs = max(asr.endMs, matched.endMs),
                        text = matched.text.trim(),
                    )
                )
            } else {
                result.add(asr)
            }
        }

        // Add high-confidence OCR cues missed entirely by ASR
        for (i in cleanOcr.indices) {
            if (i !in usedOcrIndices) {
                val ocr = cleanOcr[i]
                if (ocr.confidence >= 0.8f && (ocr.endMs - ocr.startMs) >= 350L) {
                    result.add(TimedSpeechCue(ocr.startMs, ocr.endMs, ocr.text.trim()))
                }
            }
        }
        return result.sortedBy { it.startMs }
    }
}
