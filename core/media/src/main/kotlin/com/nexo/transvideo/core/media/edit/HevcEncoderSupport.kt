package com.nexo.transvideo.core.media.edit

import android.media.MediaCodecList
import android.os.Build

/**
 * Checks whether the device exposes a hardware HEVC (H.265) video encoder via [MediaCodecList].
 * Used to gate the Beta HEVC export option in `SubtitlesExportSheet`.
 */
object HevcEncoderSupport {

    private const val MIME_HEVC = "video/hevc"
    private const val MIME_AVC = "video/avc"

    fun hasHardwareHevcEncoder(): Boolean = runCatching {
        findPreferredEncoderName(MIME_HEVC, requireHardware = true) != null
    }.getOrDefault(false)

    fun findPreferredEncoderName(
        mime: String,
        requireHardware: Boolean = false,
    ): String? = runCatching {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        var fallbackName: String? = null
        for (info in list.codecInfos) {
            if (!info.isEncoder) continue
            if (!info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) continue
            val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isHardwareAccelerated
            } else {
                val lower = info.name.lowercase()
                !lower.startsWith("omx.google.") && !lower.startsWith("c2.android.")
            }
            if (isHw) return info.name
            if (!requireHardware && fallbackName == null) {
                fallbackName = info.name
            }
        }
        fallbackName
    }.getOrNull()

    fun resolveVideoMime(codec: String): String =
        if (codec.equals("HEVC", ignoreCase = true)) MIME_HEVC else MIME_AVC
}
