package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.DubSegment
import java.util.Locale

object TimeFormatUtils {
    fun formatTimelineTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalSeconds = safe / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        val tenths = (safe % 1000L) / 100L
        return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
    }

    fun formatDurationShort(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalSeconds = safe / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatSrtTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }
}

object SrtExporter {
    fun toSrt(segments: List<DubSegment>, includeSourceBilingual: Boolean = false): String {
        val active = segments.filter { !it.isMuted && it.translatedText.isNotBlank() }
        if (active.isEmpty()) return ""
        val sb = StringBuilder()
        active.forEachIndexed { idx, seg ->
            sb.appendLine(idx + 1)
            sb.append(TimeFormatUtils.formatSrtTimestamp(seg.startMs))
            sb.append(" --> ")
            sb.appendLine(TimeFormatUtils.formatSrtTimestamp(seg.endMs))
            sb.appendLine(seg.translatedText.trim())
            if (includeSourceBilingual && seg.sourceText.isNotBlank()) {
                sb.appendLine(seg.sourceText.trim())
            }
            sb.appendLine()
        }
        return sb.toString()
    }

    fun toSourceSrt(segments: List<DubSegment>): String {
        val active = segments
            .filter { !it.isMuted && (it.sourceText.isNotBlank() || it.translatedText.isNotBlank()) }
            .sortedBy { it.startMs }
        if (active.isEmpty()) return ""
        val sb = StringBuilder()
        active.forEachIndexed { idx, seg ->
            val text = seg.sourceText.ifBlank { seg.translatedText }.trim()
            sb.appendLine(idx + 1)
            sb.append(TimeFormatUtils.formatSrtTimestamp(seg.startMs))
            sb.append(" --> ")
            sb.appendLine(TimeFormatUtils.formatSrtTimestamp(seg.endMs))
            sb.appendLine(text)
            sb.appendLine()
        }
        return sb.toString()
    }
}

object SrtCodec {
    private val timestampLineRegex = Regex(
        """^\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})(?:\s+.*)?$"""
    )

    fun parseTimestampMs(raw: String): Long? {
        val match = Regex("""^\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*$""").matchEntire(raw) ?: return null
        val hours = match.groupValues[1].toLongOrNull() ?: return null
        val minutes = match.groupValues[2].toLongOrNull() ?: return null
        val seconds = match.groupValues[3].toLongOrNull() ?: return null
        val millisRaw = match.groupValues[4].padEnd(3, '0').take(3).toLongOrNull() ?: return null
        if (minutes >= 60 || seconds >= 60) return null
        return hours * 3_600_000L + minutes * 60_000L + seconds * 1_000L + millisRaw
    }

    fun parseSrt(content: String, projectId: String = ""): List<DubSegment> {
        val cleaned = content
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
        if (cleaned.isEmpty()) return emptyList()

        val blocks = cleaned.split(Regex("""\n{2,}"""))
        val parsed = mutableListOf<DubSegment>()
        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            val tsLineIdx = lines.indexOfFirst { timestampLineRegex.matches(it) }
            if (tsLineIdx < 0) continue
            val match = timestampLineRegex.matchEntire(lines[tsLineIdx]) ?: continue
            val startMs = toMillis(
                match.groupValues[1],
                match.groupValues[2],
                match.groupValues[3],
                match.groupValues[4],
            ) ?: continue
            val endMs = toMillis(
                match.groupValues[5],
                match.groupValues[6],
                match.groupValues[7],
                match.groupValues[8],
            ) ?: continue
            if (endMs <= startMs) continue
            val cueText = lines.drop(tsLineIdx + 1)
                .joinToString("\n") { it.trim() }
                .trim()
            if (cueText.isEmpty()) continue
            parsed.add(
                DubSegment(
                    id = "${projectId}_imp_${parsed.size}_${startMs}",
                    index = parsed.size,
                    startMs = startMs,
                    endMs = endMs,
                    sourceText = "",
                    translatedText = cueText,
                    needsReview = false,
                )
            )
        }
        return parsed
            .sortedWith(compareBy<DubSegment> { it.startMs }.thenBy { it.endMs })
            .mapIndexed { idx, seg ->
                seg.copy(
                    id = if (projectId.isNotBlank()) "${projectId}_imp_${idx}_${seg.startMs}" else "imp_${idx}_${seg.startMs}",
                    index = idx,
                )
            }
    }

    private fun toMillis(h: String, m: String, s: String, ms: String): Long? {
        val hours = h.toLongOrNull() ?: return null
        val minutes = m.toLongOrNull() ?: return null
        val seconds = s.toLongOrNull() ?: return null
        val millis = ms.padEnd(3, '0').take(3).toLongOrNull() ?: return null
        if (minutes >= 60 || seconds >= 60) return null
        return hours * 3_600_000L + minutes * 60_000L + seconds * 1_000L + millis
    }
}

