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
data class EditPlanMusicTrack(
    val id: String,
    val uriString: String,
    val startUs: Long = 0L,
    val durationUs: Long = 0L,
    val volume: Float = 0.6f,
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L,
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
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    val colorArgb: Long = 0xFFFFFFFFL,
    val bgColorArgb: Long = 0x80000000L,
    val fontSizeSp: Float = 20f,
    val bitmapPath: String? = null,
    val bitmapWidth: Int = 0,
    val bitmapHeight: Int = 0,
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
    val maxHeight: Int = 0,
    val mode: String = "AUTO",
    val burnInSubtitles: Boolean = false,
    val burnInBilingual: Boolean = false,
    val audioWavOverridePath: String? = null,
)

@Serializable
data class EditPlan(
    val schemaVersion: Int = 1,
    val sources: List<EditPlanSource> = emptyList(),
    val canvas: EditPlanCanvas = EditPlanCanvas(width = 1280, height = 720),
    val clips: List<EditPlanClip> = emptyList(),
    val overlays: List<EditPlanOverlay> = emptyList(),
    val musicTracks: List<EditPlanMusicTrack> = emptyList(),
    val expectedDurationUs: Long = 0L,
    val audio: EditPlanAudio = EditPlanAudio(),
    val video: EditPlanVideo = EditPlanVideo(),
) {
    fun hasHdrSource(): Boolean = sources.any { it.isHdr }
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
