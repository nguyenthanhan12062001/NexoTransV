package com.nexo.transvideo.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class TtsEngineKind(val nativeId: Int, val displayName: String) {
    PIPER(nativeId = 0, displayName = "Piper VITS (Nhanh & Nhẹ)"),
    VIENEU_TURBO(nativeId = 2, displayName = "VieNeu-TTS Turbo 48kHz (Tự nhiên)"),
    VIENEU_NANO(nativeId = 3, displayName = "VieNeu-TTS v3 Nano 24kHz (Nhẹ/Clone)"),
}

@Serializable
data class ClonedNanoVoiceInfo(
    val id: String,
    val name: String,
    val gender: String = "Đa dạng",
    val description: String = "",
    val createdAtEpochMs: Long = 0L,
) {
    val voiceKey: String
        get() = "clone:$id"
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
) {
    /**
     * Returns true only when this speaker profile explicitly overrides the project's default voice.
     * Prevents untouched placeholder profiles (e.g. SPK_0 with speakerId=0 and null engine/pack/key)
     * from shadowing the user's selected project default voice.
     */
    fun hasExplicitVoiceOverride(): Boolean =
        ttsEngineKind != null ||
            !ttsPackId.isNullOrBlank() ||
            !voiceKey.isNullOrBlank() ||
            !referenceAudioPath.isNullOrBlank() ||
            speakerId > 0
}

/**
 * Per-model voice tuning controls. UI exposes only the fields supported by the active TTS model:
 * - Common: [speed], [pitchSemitones]
 * - Piper VITS: [noiseScale] (expressiveness), [noiseScaleW] (rhythm/duration variance)
 * - VieNeu-TTS v3 Turbo ONNX: [temperature], [topK], [topP], [repetitionPenalty], [useRefCodes]
 * - VieNeu-TTS Turbo GGUF: [temperature], [topK], [topP]
 * - VieNeu-TTS v3 Nano (Flow-Matching): [nanoSteps], [nanoCfg], [nanoSway]
 */
@Serializable
data class VoiceTuningParams(
    val speed: Float = 1.0f,
    val pitchSemitones: Float = 0f,
    val noiseScale: Float = 0.667f,
    val noiseScaleW: Float = 0.8f,
    val temperature: Float = 0.8f,
    val topK: Int = 25,
    val topP: Float = 0.95f,
    val repetitionPenalty: Float = 1.2f,
    val useRefCodes: Boolean = true,
    val nanoSteps: Int = 16,
    val nanoCfg: Float = 3.0f,
    val nanoSway: Float = 0.0f,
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
    val wordTimings: List<WordTiming> = emptyList(),
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(1L)
}

@Serializable
enum class VocalMixMode {
    AUTO_DUCK,
    KEEP_ACCOMPANIMENT,
    THREE_STEM_MIX,
}

@Serializable
data class DubbingAudioConfig(
    val ttsEngineKind: TtsEngineKind = TtsEngineKind.PIPER,
    val ttsPackId: String? = null,
    val speakerId: Int = 0,
    val voiceKey: String? = null,
    val dubVolume: Float = 1.0f,
    val originalVolume: Float = 0.15f,
    val originalVocalsVolume: Float = 0.0f,
    val vocalMixMode: VocalMixMode = VocalMixMode.AUTO_DUCK,
    val autoDucking: Boolean = true,
    val maxSpeedCap: Float = 1.35f,
    val exportSrt: Boolean = true,
    val exportSrtBilingual: Boolean = false,
    val useGpuIfAvailable: Boolean = true,
    val enableVocalSeparation: Boolean = false,
    val enableMultiSpeakerDiarization: Boolean = false,
    val enableHardcodedSubtitleOcr: Boolean = false,
    val autoTranslateAfterExtract: Boolean = true,
    val voiceTuning: VoiceTuningParams = VoiceTuningParams(),
) {
    val wantsVocalSeparation: Boolean
        get() = enableVocalSeparation || vocalMixMode != VocalMixMode.AUTO_DUCK
}

@Serializable
enum class SubtitleLane {
    ORIGINAL,
    IMPORTED,
}

@Serializable
enum class ProjectStage {
    CREATED,
    ANALYZING,
    SUBTITLES_READY,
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
    val importedSegments: List<DubSegment> = emptyList(),
    val outputVideoPath: String? = null,
    val outputSrtPath: String? = null,
    val lastError: String? = null,
    val updatedAtEpochMs: Long = 0L,
    val accompanimentStemPath: String? = null,
    val vocalsStemPath: String? = null,
    val speakerProfiles: List<SpeakerVoiceProfile> = emptyList(),
    val glossary: List<DubbingGlossaryEntry> = emptyList(),
    val coverImagePath: String? = null,
    val videoClips: List<VideoClip> = emptyList(),
    val mediaSources: List<MediaSource> = emptyList(),
    val canvas: CanvasSpec = CanvasSpec(),
    val exportConfig: VideoExportConfig = VideoExportConfig(),
    val overlays: List<OverlayItem> = emptyList(),
    val musicTracks: List<AudioOverlayTrack> = emptyList(),
    val editRevision: Int = 0,
    val tracks: List<Track> = emptyList(),
    val markers: List<TimelineMarker> = emptyList(),
    val effectClips: List<EffectInstance> = emptyList(),
    val mainTrackMagnet: Boolean = true,
    val editSchemaVersion: Int = 2,
    val coverFrameMs: Long = 0L,
    val subtitleTextStyle: TextStyleSpec? = null,
) {
    fun resolveSourceUri(sourceId: String = MAIN_SOURCE_ID): String? =
        if (sourceId == MAIN_SOURCE_ID || sourceId.isBlank()) {
            sourceUriString.takeIf { it.isNotBlank() }
        } else {
            mediaSources.firstOrNull { it.id == sourceId }?.uriString?.takeIf { it.isNotBlank() }
        }
}
