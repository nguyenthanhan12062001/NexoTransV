package com.nexo.transvideo.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class TtsEngineKind(val nativeId: Int, val displayName: String) {
    PIPER(nativeId = 0, displayName = "Piper VITS (Nhanh & Nhẹ)"),
    VIENEU_TURBO(nativeId = 2, displayName = "VieNeu-TTS Turbo 48kHz (Tự nhiên)"),
}

@Serializable
enum class DurationFitStatus {
    FITS,
    TIGHT,
    OVERFLOW,
}

@Serializable
data class DubSegment(
    val id: String,
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val sourceText: String,
    val translatedText: String,
    val isMuted: Boolean = false,
    val speedOverride: Float? = null,
    val estimatedTtsMs: Long = 0L,
    val fitStatus: DurationFitStatus = DurationFitStatus.FITS,
    val synthesizedAudioPath: String? = null,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(1L)
}

@Serializable
data class DubbingAudioConfig(
    val ttsEngineKind: TtsEngineKind = TtsEngineKind.PIPER,
    val speakerId: Int = 0,
    val dubVolume: Float = 1.0f,
    val originalVolume: Float = 0.15f,
    val autoDucking: Boolean = true,
    val maxSpeedCap: Float = 1.35f,
    val exportSrt: Boolean = true,
    val useGpuIfAvailable: Boolean = true,
)

@Serializable
enum class ProjectStage {
    CREATED,
    ANALYZING,
    REVIEW_READY,
    DUBBING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

@Serializable
enum class PipelinePhase {
    EXTRACT_AUDIO,
    VAD_ASR,
    TRANSLATE,
    TTS_SYNTHESIS,
    TIME_ALIGN,
    AUDIO_MIX_REMUX,
}

@Serializable
data class PipelineProgress(
    val phase: PipelinePhase,
    val completedItems: Int = 0,
    val totalItems: Int = 0,
    val fraction: Float = 0f,
    val backendLabel: String = "",
    val message: String = "",
)

@Serializable
data class DubbingProject(
    val id: String,
    val title: String,
    val sourceUriString: String,
    val sourceLanguage: SourceLanguage = SourceLanguage.CHINESE,
    val targetLanguage: TargetLanguage = TargetLanguage.VIETNAMESE,
    val durationMs: Long,
    val width: Int = 0,
    val height: Int = 0,
    val stage: ProjectStage = ProjectStage.CREATED,
    val audioConfig: DubbingAudioConfig = DubbingAudioConfig(),
    val segments: List<DubSegment> = emptyList(),
    val outputVideoPath: String? = null,
    val outputSrtPath: String? = null,
    val lastError: String? = null,
    val updatedAtEpochMs: Long = 0L,
)
