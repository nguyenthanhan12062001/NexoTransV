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
}
