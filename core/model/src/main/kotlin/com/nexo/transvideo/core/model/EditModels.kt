package com.nexo.transvideo.core.model

import kotlinx.serialization.Serializable

const val MAIN_SOURCE_ID = "main"

@Serializable
data class NormalizedRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    fun isValid(): Boolean =
        left in 0f..1f && top in 0f..1f && right in 0f..1f && bottom in 0f..1f &&
            right > left && bottom > top
}

@Serializable
enum class CanvasAspect {
    ORIGINAL,
    RATIO_9_16,
    RATIO_16_9,
    RATIO_1_1,
    RATIO_4_5,
}

@Serializable
enum class CanvasFit {
    CONTAIN,
    COVER,
}

@Serializable
data class CanvasSpec(
    val aspect: CanvasAspect = CanvasAspect.ORIGINAL,
    val fit: CanvasFit = CanvasFit.CONTAIN,
    val backgroundArgb: Int = 0xFF000000.toInt(),
)

@Serializable
enum class VideoExportMode {
    AUTO,
    FAST_REMUX,
    REENCODE,
}

@Serializable
enum class ExportCodec {
    H264,
    HEVC,
}

@Serializable
enum class ExportContainer {
    MP4,
    MOV,
}

@Serializable
data class VideoExportConfig(
    val mode: VideoExportMode = VideoExportMode.AUTO,
    val maxHeight: Int = 0,
    val fps: Int = 0,
    val videoBitrateKbps: Int = 0,
    val codec: ExportCodec = ExportCodec.H264,
    val container: ExportContainer = ExportContainer.MP4,
    val burnInSubtitles: Boolean = false,
    val burnInBilingual: Boolean = false,
)

@Serializable
enum class FilterPreset {
    NONE,
    WARM,
    COOL,
    BW,
    VIVID,
    CINEMA,
    VINTAGE,
    TEAL_ORANGE,
    FILM_FADE,
    NOIR,
    PASTEL,
    GOLDEN_HOUR,
    CYBERPUNK,
    FOREST,
    SUNSET,
    MONO_SOFT,
    CRISP_HD,
}

@Serializable
data class ClipFilter(
    val preset: FilterPreset = FilterPreset.NONE,
    val intensity: Float = 1f,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
) {
    fun isIdentity(): Boolean =
        (preset == FilterPreset.NONE || intensity <= 0.005f) &&
            kotlin.math.abs(brightness) < 0.005f &&
            kotlin.math.abs(contrast - 1f) < 0.005f &&
            kotlin.math.abs(saturation - 1f) < 0.005f
}

@Serializable
enum class TransitionKind(val categoryVi: String = "Cơ bản") {
    NONE("Cơ bản"),
    CROSSFADE("Cơ bản"),
    DIP_BLACK("Cơ bản"),
    DIP_WHITE("Cơ bản"),
    SLIDE_LEFT("Trượt"),
    SLIDE_RIGHT("Trượt"),
    SLIDE_UP("Trượt"),
    SLIDE_DOWN("Trượt"),
    WIPE_LEFT("Gạt"),
    WIPE_RIGHT("Gạt"),
    WIPE_UP("Gạt"),
    WIPE_DOWN("Gạt"),
    CIRCLE_REVEAL("Mặt nạ"),
    HEART_REVEAL("Mặt nạ"),
    ZOOM_IN("Camera"),
    ZOOM_OUT("Camera"),
    SPIN("Camera"),
    WHIP_PAN("Camera"),
    BLUR_DISSOLVE("Mờ"),
    GLITCH_FLASH("Glitch"),
    LIGHT_FLASH("Ánh sáng"),
    SPLIT_OPEN("Chia khung"),
    SPLIT_CLOSE("Chia khung"),
    PUSH_LEFT("Trượt"),
}

@Serializable
data class ClipTransition(
    val kind: TransitionKind = TransitionKind.NONE,
    val durationMs: Long = 500L,
) {
    fun isEnabled(): Boolean = kind != TransitionKind.NONE && durationMs >= 100L
}

@Serializable
data class AudioOverlayTrack(
    val id: String,
    val uriString: String,
    val displayName: String = "",
    val startMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 0.6f,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val anchor: TimelineAnchor? = null,
    val sourceClipId: String? = null,
    val muted: Boolean = false,
    val keyframesVolume: List<FloatKeyframe> = emptyList(),
    val audioEffect: String = "NONE",
    val trimOffsetMs: Long = 0L,
    val sourceDurationMs: Long = 0L,
)

@Serializable
enum class MediaSourceKind {
    VIDEO,
    IMAGE,
}

@Serializable
data class MediaSource(
    val id: String,
    val uriString: String,
    val displayName: String = "",
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val hasAudio: Boolean = true,
    val kind: MediaSourceKind = MediaSourceKind.VIDEO,
    val mimeType: String = "video/mp4",
) {
    val isImage: Boolean
        get() = kind == MediaSourceKind.IMAGE || mimeType.startsWith("image/", ignoreCase = true)
}

@Serializable
data class VideoClip(
    val id: String,
    val originId: String,
    val sourceId: String = MAIN_SOURCE_ID,
    val srcStartMs: Long,
    val srcEndMs: Long,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val rotationDegrees: Int = 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val crop: NormalizedRect? = null,
    val freezeFrame: Boolean = false,
    val freezeHoldMs: Long = 0L,
    val filter: ClipFilter = ClipFilter(),
    val transitionIn: ClipTransition = ClipTransition(),
    val speedCurve: SpeedCurve? = null,
    val reversed: Boolean = false,
    val smoothSlowMo: Boolean = false,
    val blendMode: BlendModeKind = BlendModeKind.NORMAL,
    val opacity: Float = 1f,
    val mask: LayerMask? = null,
    val chromaKey: ChromaKeySpec? = null,
    val adjustments: ColorAdjustments? = null,
    val volumeKeyframes: List<FloatKeyframe> = emptyList(),
    val animIn: AnimSpec? = null,
    val animOut: AnimSpec? = null,
    val animLoop: AnimSpec? = null,
    val posX: Float = 0.5f,
    val posY: Float = 0.5f,
    val scale: Float = 1f,
    val transformRotationDeg: Float = 0f,
    val keyframesX: List<FloatKeyframe> = emptyList(),
    val keyframesY: List<FloatKeyframe> = emptyList(),
    val keyframesScale: List<FloatKeyframe> = emptyList(),
    val keyframesRotation: List<FloatKeyframe> = emptyList(),
    val keyframesOpacity: List<FloatKeyframe> = emptyList(),
) {
    val safeSpeed: Float
        get() = speed.coerceIn(MIN_SPEED, MAX_SPEED)

    val sourceDurationMs: Long
        get() = (srcEndMs - srcStartMs).coerceAtLeast(0L)

    val timelineDurationMs: Long
        get() {
            if (freezeFrame && freezeHoldMs > 0L) {
                return freezeHoldMs.coerceAtLeast(MIN_CLIP_DURATION_MS)
            }
            val curve = speedCurve
            if (curve != null && curve.isActive() && sourceDurationMs > 0L) {
                val sorted = curve.points.sortedBy { it.tNorm }
                val samples = 256
                val dSrc = sourceDurationMs.toDouble() / samples.toDouble()
                var totalTime = 0.0
                for (i in 1..samples) {
                    val u = (i - 0.5f) / samples.toFloat()
                    var spd = when {
                        u <= sorted.first().tNorm -> sorted.first().speed
                        u >= sorted.last().tNorm -> sorted.last().speed
                        else -> sorted.last().speed
                    }
                    if (u > sorted.first().tNorm && u < sorted.last().tNorm) {
                        for (j in 0 until sorted.lastIndex) {
                            val a = sorted[j]
                            val b = sorted[j + 1]
                            if (u in a.tNorm..b.tNorm) {
                                val span = (b.tNorm - a.tNorm).coerceAtLeast(1e-6f)
                                val f = ((u - a.tNorm) / span).coerceIn(0f, 1f)
                                val smooth = if (curve.smoothSlowMo) (f * f * (3f - 2f * f)) else f
                                spd = a.speed + (b.speed - a.speed) * smooth
                                break
                            }
                        }
                    }
                    totalTime += dSrc / spd.coerceIn(MIN_SPEED, MAX_SPEED).toDouble()
                }
                return kotlin.math.round(totalTime).toLong().coerceAtLeast(0L)
            }
            return (sourceDurationMs / safeSpeed.toDouble()).toLong().coerceAtLeast(0L)
        }

    companion object {
        const val MIN_SPEED = 0.1f
        const val MAX_SPEED = 10.0f
        const val MIN_CLIP_DURATION_MS = 100L
        const val DEFAULT_IMAGE_DURATION_MS = 3_000L
        const val MAX_IMAGE_CLIP_DURATION_MS = 300_000L
        const val MAX_TIMELINE_DURATION_MS = Long.MAX_VALUE
    }
}

@Serializable
enum class OverlayKind {
    BITMAP,
    TEXT,
    STICKER,
    SUBTITLE,
    PIP_VIDEO,
    ADJUSTMENT,
}

@Serializable
data class OverlayItem(
    val id: String,
    val kind: OverlayKind = OverlayKind.TEXT,
    val text: String = "",
    val imagePath: String? = null,
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val x: Float = 0.5f,
    val y: Float = 0.85f,
    val scale: Float = 1f,
    val scaleY: Float? = null,
    val rotationDegrees: Float = 0f,
    val opacity: Float = 1f,
    val colorArgb: Int = 0xFFFFFFFF.toInt(),
    val bgColorArgb: Int = 0x80000000.toInt(),
    val fontSizeSp: Float = 20f,
    val trackId: String = "",
    val sourceId: String? = null,
    val srcStartMs: Long = 0L,
    val srcEndMs: Long = 0L,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val blendMode: BlendModeKind = BlendModeKind.NORMAL,
    val mask: LayerMask? = null,
    val chromaKey: ChromaKeySpec? = null,
    val textStyle: TextStyleSpec? = null,
    val animIn: AnimSpec? = null,
    val animOut: AnimSpec? = null,
    val animLoop: AnimSpec? = null,
    val keyframesX: List<FloatKeyframe> = emptyList(),
    val keyframesY: List<FloatKeyframe> = emptyList(),
    val keyframesScale: List<FloatKeyframe> = emptyList(),
    val keyframesRotation: List<FloatKeyframe> = emptyList(),
    val keyframesOpacity: List<FloatKeyframe> = emptyList(),
    val anchor: TimelineAnchor? = null,
    val adjustments: ColorAdjustments? = null,
    val zIndex: Int = 0,
    val muted: Boolean = false,
)
