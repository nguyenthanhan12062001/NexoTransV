package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DurationFitStatus
import kotlin.math.roundToLong

data class SegmentFitEvaluation(
    val availableSlotMs: Long,
    val estimatedTtsMs: Long,
    val recommendedSpeed: Float,
    val fitStatus: DurationFitStatus,
)

data class AlignedAudioPlacement(
    val anchorStartMs: Long,
    val availableSlotMs: Long,
    val timeStretchSpeed: Float,
    val maxOutputDurationMs: Long,
)

object AnchorTimeAligner {

    private const val DEFAULT_TAIL_BREATH_MS = 400L
    private const val INTER_SEGMENT_GAP_MS = 40L
    const val MS_PER_SYLLABLE_NORMAL = 225.0
    private const val MIN_CALIBRATED_MS_PER_SYLLABLE = 120.0
    private const val MAX_CALIBRATED_MS_PER_SYLLABLE = 400.0
    private const val PUNCTUATION_PAUSE_MS = 160L
    private const val BASE_CLIP_OVERHEAD_MS = 120L

    fun estimateVietnameseTtsDurationMs(
        text: String,
        msPerSyllable: Double = MS_PER_SYLLABLE_NORMAL,
    ): Long {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0L
        val words = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val pauseCount = trimmed.count { it == ',' || it == '.' || it == '!' || it == '?' || it == ';' }
        val rate = msPerSyllable.coerceIn(MIN_CALIBRATED_MS_PER_SYLLABLE, MAX_CALIBRATED_MS_PER_SYLLABLE)
        val speechMs = (words.size * rate).roundToLong()
        val pausesMs = pauseCount * PUNCTUATION_PAUSE_MS
        return (speechMs + pausesMs + BASE_CLIP_OVERHEAD_MS).coerceAtLeast(350L)
    }

    /**
     * Calibrates actual speaking rate (ms per Vietnamese syllable) from synthesized
     * `(text, normalSpeedDurationMs)` pairs. Ignores blank/tiny clips and clamps outliers.
     * Falls back to [MS_PER_SYLLABLE_NORMAL] when fewer than [minSamples] valid clips exist.
     */
    fun computeCalibratedMsPerSyllable(
        samples: List<Pair<String, Long>>,
        minSamples: Int = 3,
    ): Double {
        val rates = ArrayList<Double>(samples.size)
        for ((text, durationMs) in samples) {
            val trimmed = text.trim()
            if (trimmed.isEmpty() || durationMs < 400L) continue
            val syllableCount = trimmed.split(Regex("\\s+")).count { it.isNotEmpty() }
            if (syllableCount < 3) continue
            val pauseCount = trimmed.count { it == ',' || it == '.' || it == '!' || it == '?' || it == ';' }
            val pureSpeechMs = (durationMs - pauseCount * PUNCTUATION_PAUSE_MS - BASE_CLIP_OVERHEAD_MS)
            if (pureSpeechMs <= 150L) continue
            val rawRate = pureSpeechMs.toDouble() / syllableCount.toDouble()
            rates.add(rawRate.coerceIn(MIN_CALIBRATED_MS_PER_SYLLABLE, MAX_CALIBRATED_MS_PER_SYLLABLE))
        }
        if (rates.size < minSamples) return MS_PER_SYLLABLE_NORMAL
        val sorted = rates.sorted()
        val median = if (sorted.size % 2 == 1) {
            sorted[sorted.size / 2]
        } else {
            (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        }
        return median.coerceIn(MIN_CALIBRATED_MS_PER_SYLLABLE, MAX_CALIBRATED_MS_PER_SYLLABLE)
    }

    /**
     * Computes target Vietnamese syllable budget so the LLM translates concisely enough
     * to fit within [slotMs] at up to [maxSpeedCap]x speaking speed.
     */
    fun computeSyllableBudget(
        slotMs: Long,
        msPerSyllable: Double = MS_PER_SYLLABLE_NORMAL,
        maxSpeedCap: Float = 1.15f,
    ): Int {
        val safeSlot = slotMs.coerceAtLeast(250L)
        val rate = msPerSyllable.coerceIn(MIN_CALIBRATED_MS_PER_SYLLABLE, MAX_CALIBRATED_MS_PER_SYLLABLE)
        val effectiveWindowMs = (safeSlot.toDouble() * maxSpeedCap.coerceIn(1.0f, 1.4f).toDouble()) - BASE_CLIP_OVERHEAD_MS.toDouble()
        val rawBudget = (effectiveWindowMs.coerceAtLeast(rate) / rate).toInt()
        return rawBudget.coerceIn(2, 60)
    }

    fun computeAvailableSlotMs(
        segmentStartMs: Long,
        segmentEndMs: Long,
        nextActiveSegmentStartMs: Long?,
        totalVideoDurationMs: Long? = null,
    ): Long {
        val baseDuration = (segmentEndMs - segmentStartMs).coerceAtLeast(250L)
        val rawSlot = if (nextActiveSegmentStartMs != null && nextActiveSegmentStartMs > segmentStartMs) {
            (nextActiveSegmentStartMs - segmentStartMs - INTER_SEGMENT_GAP_MS).coerceAtLeast(baseDuration)
        } else {
            val tail = baseDuration + DEFAULT_TAIL_BREATH_MS
            if (totalVideoDurationMs != null && totalVideoDurationMs > segmentStartMs) {
                minOf(tail, totalVideoDurationMs - segmentStartMs).coerceAtLeast(baseDuration)
            } else {
                tail
            }
        }
        return rawSlot.coerceAtLeast(250L)
    }

    fun evaluateSegment(
        segment: DubSegment,
        nextActiveSegmentStartMs: Long?,
        maxSpeedCap: Float,
        totalVideoDurationMs: Long? = null,
        msPerSyllable: Double = MS_PER_SYLLABLE_NORMAL,
    ): SegmentFitEvaluation {
        val slotMs = computeAvailableSlotMs(
            segmentStartMs = segment.startMs,
            segmentEndMs = segment.endMs,
            nextActiveSegmentStartMs = nextActiveSegmentStartMs,
            totalVideoDurationMs = totalVideoDurationMs,
        )
        val estMs = estimateVietnameseTtsDurationMs(segment.translatedText, msPerSyllable)
        if (estMs <= 0L) {
            return SegmentFitEvaluation(slotMs, 0L, 1.0f, DurationFitStatus.FITS)
        }

        val cappedMax = maxSpeedCap.coerceIn(1.0f, 1.6f)
        val neededSpeed = (estMs.toFloat() / slotMs.toFloat()).coerceAtLeast(1.0f)
        val recommendedSpeed = (segment.speedOverride ?: neededSpeed).coerceIn(1.0f, cappedMax)

        val status = when {
            estMs <= slotMs -> DurationFitStatus.FITS
            neededSpeed <= cappedMax -> DurationFitStatus.TIGHT
            else -> DurationFitStatus.OVERFLOW
        }
        return SegmentFitEvaluation(
            availableSlotMs = slotMs,
            estimatedTtsMs = estMs,
            recommendedSpeed = recommendedSpeed,
            fitStatus = status,
        )
    }

    fun evaluateAll(
        segments: List<DubSegment>,
        maxSpeedCap: Float,
        totalVideoDurationMs: Long? = null,
        msPerSyllable: Double = MS_PER_SYLLABLE_NORMAL,
    ): List<DubSegment> {
        val activeStarts = segments.filterNot { it.isMuted }.map { it.startMs }
        return segments.map { seg ->
            val nextStart = activeStarts.firstOrNull { it > seg.startMs }
            val eval = evaluateSegment(seg, nextStart, maxSpeedCap, totalVideoDurationMs, msPerSyllable)
            seg.copy(
                estimatedTtsMs = eval.estimatedTtsMs,
                fitStatus = eval.fitStatus,
            )
        }
    }

    /**
     * Computes final anchor placement after TTS synthesis.
     * Always anchors at [segmentStartMs] unless [prevActiveSegmentEndMs] leaves safe leading silence
     * and [synthesizedAudioMs] exceeds the trailing slot, avoiding excessive time-stretching.
     */
    fun planFinalPlacement(
        segmentStartMs: Long,
        segmentEndMs: Long,
        nextActiveSegmentStartMs: Long?,
        synthesizedAudioMs: Long,
        speedOverride: Float?,
        maxSpeedCap: Float,
        totalVideoDurationMs: Long? = null,
        prevActiveSegmentEndMs: Long? = null,
        maxLeadBorrowMs: Long = 250L,
    ): AlignedAudioPlacement {
        val baseSlotMs = computeAvailableSlotMs(
            segmentStartMs = segmentStartMs,
            segmentEndMs = segmentEndMs,
            nextActiveSegmentStartMs = nextActiveSegmentStartMs,
            totalVideoDurationMs = totalVideoDurationMs,
        )
        var effectiveStartMs = segmentStartMs
        var slotMs = baseSlotMs
        if (speedOverride == null && prevActiveSegmentEndMs != null && synthesizedAudioMs > baseSlotMs) {
            val availLead = (segmentStartMs - prevActiveSegmentEndMs - INTER_SEGMENT_GAP_MS).coerceAtLeast(0L)
            val neededExtra = synthesizedAudioMs - baseSlotMs
            val borrowedLead = minOf(neededExtra, availLead, maxLeadBorrowMs.coerceAtLeast(0L))
            if (borrowedLead > 0L) {
                effectiveStartMs = (segmentStartMs - borrowedLead).coerceAtLeast(0L)
                slotMs = baseSlotMs + borrowedLead
            }
        }
        val cappedMax = maxSpeedCap.coerceIn(1.0f, 1.6f)
        val requiredStretch = if (synthesizedAudioMs > slotMs && slotMs > 0L) {
            (synthesizedAudioMs.toFloat() / slotMs.toFloat()).coerceIn(1.0f, cappedMax)
        } else {
            1.0f
        }
        val finalStretch = (speedOverride ?: requiredStretch).coerceIn(1.0f, cappedMax)
        return AlignedAudioPlacement(
            anchorStartMs = effectiveStartMs,
            availableSlotMs = slotMs,
            timeStretchSpeed = finalStretch,
            maxOutputDurationMs = slotMs,
        )
    }
}
