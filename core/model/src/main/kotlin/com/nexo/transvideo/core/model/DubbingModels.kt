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
data class SpeakerVoiceProfile(
    val speakerLabel: String,
    val displayName: String,
    val speakerId: Int = 0,
    val ttsEngineKind: TtsEngineKind? = null,
    val ttsPackId: String? = null,
    val voiceKey: String? = null,
    val referenceAudioPath: String? = null,
    val pronounPair: String = "",
)

@Serializable
data class DubbingGlossaryEntry(
    val sourceTerm: String,
    val targetTerm: String,
)

@Serializable
data class PronunciationDictEntry(
    val id: String,
    val source: String,
    val replacement: String,
    val caseSensitive: Boolean = false,
)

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
    val speakerLabel: String = "SPK_0",
    val needsReview: Boolean = false,
    val qualityNote: String? = null,
    val confidence: Float = 1.0f,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(1L)
}

@Serializable
data class DubbingAudioConfig(
    val ttsEngineKind: TtsEngineKind = TtsEngineKind.PIPER,
    val ttsPackId: String? = null,
    val speakerId: Int = 0,
    val voiceKey: String? = null,
    val dubVolume: Float = 1.0f,
    val originalVolume: Float = 0.15f,
    val autoDucking: Boolean = true,
    val maxSpeedCap: Float = 1.35f,
    val exportSrt: Boolean = true,
    val exportSrtBilingual: Boolean = false,
    val useGpuIfAvailable: Boolean = true,
    val enableVocalSeparation: Boolean = false,
    val enableMultiSpeakerDiarization: Boolean = false,
    val enableHardcodedSubtitleOcr: Boolean = false,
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
    VOCAL_SEPARATION,
    VAD_ASR,
    TRANSLATE,
    TTS_SYNTHESIS,
    TIME_ALIGN,
    AUDIO_MIX_REMUX,
}

@Serializable
data class ProgressLogItem(
    val title: String,
    val detail: String = "",
    val badge: String = "",
    val isWarning: Boolean = false,
)

@Serializable
data class PipelineProgress(
    val phase: PipelinePhase,
    val completedItems: Int = 0,
    val totalItems: Int = 0,
    val fraction: Float = 0f,
    val backendLabel: String = "",
    val message: String = "",
    val currentSourceSnippet: String = "",
    val currentTargetSnippet: String = "",
    val recentLogs: List<ProgressLogItem> = emptyList(),
    val startedAtEpochMs: Long = 0L,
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
    val accompanimentStemPath: String? = null,
    val vocalsStemPath: String? = null,
    val speakerProfiles: List<SpeakerVoiceProfile> = emptyList(),
    val glossary: List<DubbingGlossaryEntry> = emptyList(),
    val coverImagePath: String? = null,
)
