package com.nexo.transvideo.core.media.edit

import kotlinx.serialization.Serializable

/**
 * Status codes mirroring `nexo::edit::Status` in `include/nexo_edit/status.h`.
 */
@Serializable
enum class EditStatus(val code: Int) {
    OK(0),
    CANCELLED(1),
    UNSUPPORTED(2),
    IO_ERROR(3),
    CODEC_ERROR(4),
    GL_ERROR(5),
    INVALID_PLAN(6),
    ;

    companion object {
        fun fromCode(code: Int): EditStatus =
            entries.firstOrNull { it.code == code } ?: CODEC_ERROR
    }
}

class VideoEditException(
    val status: EditStatus,
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

@Serializable
data class EditPlanSource(
    val id: String,
    val uriString: String,
    val mimeType: String = "video/mp4",
    val durationUs: Long = 0L,
    val isHdr: Boolean = false,
)

@Serializable
data class EditPlanCanvas(
    val width: Int,
    val height: Int,
    val fit: String = "FIT",
    val bgColorArgb: Long = 0xFF000000L,
)

@Serializable
data class EditPlanCrop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
)

@Serializable
data class EditPlanFilter(
    val preset: String = "NONE",
    val intensity: Float = 1f,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
)

@Serializable
data class EditPlanTransition(
    val kind: String = "NONE",
    val durationUs: Long = 0L,
)

@Serializable
data class EditPlanKeyframe(
    val tUs: Long,
    val value: Float,
    val easing: String = "LINEAR",
)

@Serializable
data class EditPlanMask(
    val shape: String = "NONE",
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val width: Float = 0.6f,
    val height: Float = 0.6f,
    val cornerRadius: Float = 0.08f,
    val rotationDeg: Float = 0f,
    val feather: Float = 0.05f,
    val invert: Boolean = false,
)

@Serializable
data class EditPlanChromaKey(
    val enabled: Boolean = false,
    val keyColorArgb: Long = 0xFF00FF00L,
    val strength: Float = 0.35f,
    val shadow: Float = 0.15f,
    val edgeSpill: Float = 0.2f,
)

@Serializable
data class EditPlanHslBand(
    val hueShift: Float = 0f,
    val saturation: Float = 0f,
    val lightness: Float = 0f,
)

@Serializable
data class EditPlanColorWheel(
    val r: Float = 0f,
    val g: Float = 0f,
    val b: Float = 0f,
    val luminance: Float = 0f,
)

@Serializable
data class EditPlanColorWheels(
    val shadows: EditPlanColorWheel = EditPlanColorWheel(),
    val midtones: EditPlanColorWheel = EditPlanColorWheel(),
    val highlights: EditPlanColorWheel = EditPlanColorWheel(),
)

@Serializable
data class EditPlanToneCurves(
    val lumaPoints: List<Float> = listOf(0f, 0f, 0.5f, 0.5f, 1f, 1f),
    val redPoints: List<Float> = listOf(0f, 0f, 1f, 1f),
    val greenPoints: List<Float> = listOf(0f, 0f, 1f, 1f),
    val bluePoints: List<Float> = listOf(0f, 0f, 1f, 1f),
)

@Serializable
data class EditPlanColorAdjustments(
    val exposure: Float = 0f,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val vibrance: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val whites: Float = 0f,
    val blacks: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val fade: Float = 0f,
    val sharpen: Float = 0f,
    val vignette: Float = 0f,
    val grain: Float = 0f,
    val hslBands: List<EditPlanHslBand> = emptyList(),
    val wheels: EditPlanColorWheels = EditPlanColorWheels(),
    val curves: EditPlanToneCurves = EditPlanToneCurves(),
    val lutPath: String? = null,
    val lutSize: Int = 0,
    val lutIntensity: Float = 1f,
)

@Serializable
data class EditPlanSpeedCurve(
    val preset: String = "CUSTOM",
    val smoothSlowMo: Boolean = false,
    val bakedSpeeds: List<Float> = emptyList(),
)

@Serializable
data class EditPlanAnimSpec(
    val kind: String = "NONE",
    val durationUs: Long = 0L,
)

@Serializable
data class EditPlanEffect(
    val id: String,
    val effectId: String,
    val timelineStartUs: Long,
    val timelineEndUs: Long,
    val intensity: Float = 0.7f,
    val speed: Float = 1.0f,
    val enabled: Boolean = true,
    val clipId: String? = null,
    val params: Map<String, Float> = emptyMap(),
    val intensityKeyframes: List<EditPlanKeyframe> = emptyList(),
)

@Serializable
data class EditPlanMusicTrack(
    val id: String,
    val uriString: String,
    val startUs: Long = 0L,
    val durationUs: Long = 0L,
    val volume: Float = 0.6f,
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L,
    val volumeKeyframes: List<EditPlanKeyframe> = emptyList(),
    val anchorClipId: String? = null,
    val anchorOffsetMs: Long = 0L,
    val sourceClipId: String? = null,
    val audioEffect: String = "NONE",
    val trimOffsetUs: Long = 0L,
)

@Serializable
data class EditPlanClip(
    val id: String,
    val sourceId: String,
    val srcStartUs: Long,
    val srcEndUs: Long,
    val speed: Float = 1.0f,
    val volume: Float = 1.0f,
    val muted: Boolean = false,
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L,
    val rotationDeg: Int = 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val crop: EditPlanCrop? = null,
    val freezeAtSrcUs: Long? = null,
    val freezeHoldUs: Long = 0L,
    val filter: EditPlanFilter = EditPlanFilter(),
    val transitionIn: EditPlanTransition = EditPlanTransition(),
    val speedCurve: EditPlanSpeedCurve? = null,
    val reversed: Boolean = false,
    val smoothSlowMo: Boolean = false,
    val blendMode: String = "NORMAL",
    val opacity: Float = 1f,
    val mask: EditPlanMask? = null,
    val chromaKey: EditPlanChromaKey? = null,
    val adjustments: EditPlanColorAdjustments? = null,
    val volumeKeyframes: List<EditPlanKeyframe> = emptyList(),
    val animIn: EditPlanAnimSpec? = null,
    val animOut: EditPlanAnimSpec? = null,
    val animLoop: EditPlanAnimSpec? = null,
    val posX: Float = 0.5f,
    val posY: Float = 0.5f,
    val scale: Float = 1f,
    val transformRotationDeg: Float = 0f,
    val keyframesX: List<EditPlanKeyframe> = emptyList(),
    val keyframesY: List<EditPlanKeyframe> = emptyList(),
    val keyframesScale: List<EditPlanKeyframe> = emptyList(),
    val keyframesRotation: List<EditPlanKeyframe> = emptyList(),
    val keyframesOpacity: List<EditPlanKeyframe> = emptyList(),
)

@Serializable
data class EditPlanOverlay(
    val id: String,
    val kind: String,
    val content: String,
    val timelineStartUs: Long,
    val timelineEndUs: Long,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.85f,
    val scale: Float = 1f,
    val scaleY: Float = 1f,
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    val colorArgb: Long = 0xFFFFFFFFL,
    val bgColorArgb: Long = 0x80000000L,
    val fontSizeSp: Float = 20f,
    val bitmapPath: String? = null,
    val bitmapWidth: Int = 0,
    val bitmapHeight: Int = 0,
    val sourceId: String? = null,
    val srcStartUs: Long = 0L,
    val srcEndUs: Long = 0L,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val zIndex: Int = 0,
    val blendMode: String = "NORMAL",
    val mask: EditPlanMask? = null,
    val chromaKey: EditPlanChromaKey? = null,
    val adjustments: EditPlanColorAdjustments? = null,
    val animIn: EditPlanAnimSpec? = null,
    val animOut: EditPlanAnimSpec? = null,
    val animLoop: EditPlanAnimSpec? = null,
    val keyframesX: List<EditPlanKeyframe> = emptyList(),
    val keyframesY: List<EditPlanKeyframe> = emptyList(),
    val keyframesScale: List<EditPlanKeyframe> = emptyList(),
    val keyframesRotation: List<EditPlanKeyframe> = emptyList(),
    val keyframesOpacity: List<EditPlanKeyframe> = emptyList(),
    val fontId: String = "plus_jakarta_sans",
    val strokeColorArgb: Long = 0xFF000000L,
    val strokeWidthPx: Float = 0f,
    val shadowColorArgb: Long = 0x99000000L,
    val shadowOffsetX: Float = 0f,
    val shadowOffsetY: Float = 2f,
    val shadowBlurPx: Float = 0f,
    val bgCornerRadiusPx: Float = 12f,
    val gradientEndArgb: Long? = null,
    val align: String = "CENTER",
    val letterSpacing: Float = 0f,
    val lineHeightMultiplier: Float = 1.15f,
    val bold: Boolean = true,
    val italic: Boolean = false,
    val karaokeEnabled: Boolean = false,
    val karaokeActiveColorArgb: Long = 0xFFFFD54FL,
)

@Serializable
data class EditPlanAudio(
    val sampleRate: Int = 48_000,
    val channels: Int = 2,
    val outputWavPath: String = "",
    val dubWavPath: String? = null,
)

@Serializable
data class EditPlanVideo(
    val outputMp4Path: String = "",
    val fps: Int = 30,
    val bitrateBps: Int = 6_000_000,
    val codec: String = "H264",
    val codecName: String = "",
    val container: String = "MP4",
    val maxHeight: Int = 0,
    val mode: String = "AUTO",
    val burnInSubtitles: Boolean = false,
    val burnInBilingual: Boolean = false,
    val audioWavOverridePath: String? = null,
)

@Serializable
data class EditPlan(
    val schemaVersion: Int = 2,
    val sources: List<EditPlanSource> = emptyList(),
    val canvas: EditPlanCanvas = EditPlanCanvas(width = 1280, height = 720),
    val clips: List<EditPlanClip> = emptyList(),
    val overlays: List<EditPlanOverlay> = emptyList(),
    val effects: List<EditPlanEffect> = emptyList(),
    val musicTracks: List<EditPlanMusicTrack> = emptyList(),
    val expectedDurationUs: Long = 0L,
    val audio: EditPlanAudio = EditPlanAudio(),
    val video: EditPlanVideo = EditPlanVideo(),
) {
    fun hasHdrSource(): Boolean = sources.any { it.isHdr }

    /**
     * True when the plan uses advanced multi-layer/effect features gated to API 26+.
     */
    fun usesAdvancedLayerFeatures(): Boolean =
        effects.isNotEmpty() ||
            clips.any {
                it.speedCurve != null || it.reversed || it.blendMode != "NORMAL" ||
                    it.mask != null || it.chromaKey != null || it.adjustments != null
            } ||
            overlays.any {
                it.kind == "PIP_VIDEO" || it.kind == "ADJUSTMENT" ||
                    it.blendMode != "NORMAL" || it.mask != null || it.chromaKey != null ||
                    it.keyframesX.isNotEmpty() || it.keyframesY.isNotEmpty() || it.keyframesScale.isNotEmpty()
            }
}

@Serializable
data class MediaProbeInfo(
    val width: Int = 0,
    val height: Int = 0,
    val durationUs: Long = 0L,
    val rotationDeg: Int = 0,
    val isHdr: Boolean = false,
    val hasAudio: Boolean = false,
    val videoMime: String = "",
    val audioMime: String = "",
)

@Serializable
data class TimelineAudioResult(
    val outputWavPath: String,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val backendLabel: String,
)

@Serializable
data class TimelineVideoResult(
    val outputMp4Path: String,
    val durationMs: Long,
    val backendLabel: String,
)

@Serializable
data class ThumbStripResult(
    val outputDir: String,
    val framePaths: List<String>,
)

interface NativeEditSink {
    fun onProgress(fraction: Float, stage: String)
    fun isCancelled(): Boolean
}

enum class EditRouteDecision {
    NATIVE,
    MEDIA3_FALLBACK,
}

interface VideoEditGateway {
    suspend fun renderAudio(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<TimelineAudioResult>

    suspend fun renderVideo(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<TimelineVideoResult>

    suspend fun mixDub(
        plan: EditPlan,
        outputWavPath: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<TimelineAudioResult>

    suspend fun extractThumbStrip(
        sourceId: String,
        uriString: String,
        timesUs: LongArray,
        maxWidthPx: Int,
        outDir: String,
    ): Result<ThumbStripResult>

    fun cancel()
}
