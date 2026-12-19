package com.nexo.transvideo.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class WorkflowStageId {
    INPUT_SUBTITLE,
    TRANSLATION,
    VOICE_TTS,
    EXPORT_OUTPUT,
}

@Serializable
enum class WorkflowTranslationMode {
    ONLINE,
    OFFLINE,
    AUTO_SMART,
}

@Serializable
enum class WorkflowOnlineProvider {
    KILO_FREE,
    GEMINI_API,
}

@Serializable
data class WorkflowPresetConfig(
    // Stage 1: Input & Subtitles
    val sourceLanguage: SourceLanguage = SourceLanguage.CHINESE,
    val enableHardcodedSubtitleOcr: Boolean = false,
    val pauseAfterSubtitles: Boolean = false,
    val useGpuIfAvailable: Boolean = true,
    // Stage 2: Translation
    val translationMode: WorkflowTranslationMode = WorkflowTranslationMode.OFFLINE,
    val onlineProvider: WorkflowOnlineProvider = WorkflowOnlineProvider.KILO_FREE,
    val kiloModelId: String = OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID,
    val geminiModelId: String = OnlineTranslationConfig.DEFAULT_GEMINI_MODEL_ID,
    val stylePreset: TranslationStylePreset = TranslationStylePreset.NATURAL,
    val customStyleInstruction: String = "",
    val fallbackToOfflineOnError: Boolean = true,
    // Stage 3: Voice & Audio
    val ttsEngineKind: TtsEngineKind = TtsEngineKind.PIPER,
    val ttsPackId: String? = null,
    val speakerId: Int = 0,
    val voiceKey: String? = null,
    val voiceTuning: VoiceTuningParams = VoiceTuningParams(),
    val maxSpeedCap: Float = 1.35f,
    val dubVolume: Float = 1.0f,
    val originalVolume: Float = 0.15f,
    val autoDucking: Boolean = true,
    // Stage 4: Export
    val exportSrt: Boolean = true,
    val exportSrtBilingual: Boolean = false,
) {
    fun toTranslationProvider(): TranslationProvider = when (translationMode) {
        WorkflowTranslationMode.OFFLINE -> TranslationProvider.OFFLINE_LLAMA
        WorkflowTranslationMode.AUTO_SMART -> TranslationProvider.AUTO_SMART
        WorkflowTranslationMode.ONLINE -> when (onlineProvider) {
            WorkflowOnlineProvider.KILO_FREE -> TranslationProvider.KILO_FREE
            WorkflowOnlineProvider.GEMINI_API -> TranslationProvider.GEMINI_API
        }
    }

    fun toAudioConfig(base: DubbingAudioConfig = DubbingAudioConfig()): DubbingAudioConfig = base.copy(
        ttsEngineKind = ttsEngineKind,
        ttsPackId = ttsPackId,
        speakerId = speakerId,
        voiceKey = voiceKey,
        dubVolume = dubVolume.coerceIn(0f, 1.5f),
        originalVolume = originalVolume.coerceIn(0f, 1f),
        autoDucking = autoDucking,
        maxSpeedCap = maxSpeedCap.coerceIn(1.1f, 1.6f),
        exportSrt = exportSrt,
        exportSrtBilingual = exportSrtBilingual,
        useGpuIfAvailable = useGpuIfAvailable,
        enableHardcodedSubtitleOcr = enableHardcodedSubtitleOcr,
        autoTranslateAfterExtract = !pauseAfterSubtitles,
        voiceTuning = voiceTuning,
    )

    companion object {
        fun from(
            sourceLanguage: SourceLanguage,
            audioConfig: DubbingAudioConfig,
            onlineTranslation: OnlineTranslationConfig,
        ): WorkflowPresetConfig {
            val (mode, onlineProv) = when (onlineTranslation.provider) {
                TranslationProvider.KILO_FREE ->
                    WorkflowTranslationMode.ONLINE to WorkflowOnlineProvider.KILO_FREE
                TranslationProvider.GEMINI_API ->
                    WorkflowTranslationMode.ONLINE to WorkflowOnlineProvider.GEMINI_API
                TranslationProvider.AUTO_SMART ->
                    WorkflowTranslationMode.AUTO_SMART to WorkflowOnlineProvider.KILO_FREE
                TranslationProvider.OFFLINE_LLAMA,
                TranslationProvider.FIREBASE_AI_LOGIC,
                -> WorkflowTranslationMode.OFFLINE to WorkflowOnlineProvider.KILO_FREE
            }
            return WorkflowPresetConfig(
                sourceLanguage = sourceLanguage,
                enableHardcodedSubtitleOcr = audioConfig.enableHardcodedSubtitleOcr,
                pauseAfterSubtitles = !audioConfig.autoTranslateAfterExtract,
                useGpuIfAvailable = audioConfig.useGpuIfAvailable,
                translationMode = mode,
                onlineProvider = onlineProv,
                kiloModelId = onlineTranslation.kiloModelId,
                geminiModelId = onlineTranslation.geminiModelId,
                stylePreset = onlineTranslation.stylePreset,
                customStyleInstruction = onlineTranslation.customStyleInstruction,
                fallbackToOfflineOnError = onlineTranslation.fallbackToOfflineOnError,
                ttsEngineKind = audioConfig.ttsEngineKind,
                ttsPackId = audioConfig.ttsPackId,
                speakerId = audioConfig.speakerId,
                voiceKey = audioConfig.voiceKey,
                voiceTuning = audioConfig.voiceTuning,
                maxSpeedCap = audioConfig.maxSpeedCap,
                dubVolume = audioConfig.dubVolume,
                originalVolume = audioConfig.originalVolume,
                autoDucking = audioConfig.autoDucking,
                exportSrt = audioConfig.exportSrt,
                exportSrtBilingual = audioConfig.exportSrtBilingual,
            )
        }
    }
}

@Serializable
data class SavedWorkflowPreset(
    val id: String,
    val name: String,
    val description: String = "",
    val config: WorkflowPresetConfig,
    val isBuiltIn: Boolean = false,
    val updatedAtEpochMs: Long = 0L,
)

object BuiltInWorkflowPresets {
    const val ID_KILO_FAST = "builtin_kilo_fast"
    const val ID_OFFLINE_PURE = "builtin_offline_pure"
    const val ID_GEMINI_QUALITY = "builtin_gemini_quality"
    const val ID_AUTO_SMART = "builtin_auto_smart"

    val all: List<SavedWorkflowPreset> = listOf(
        SavedWorkflowPreset(
            id = ID_KILO_FAST,
            name = "Nhanh & Free (Kilo)",
            description = "Dịch online Kilo Free không cần API Key, tự chạy thẳng và xuất kèm SRT.",
            config = WorkflowPresetConfig(
                translationMode = WorkflowTranslationMode.ONLINE,
                onlineProvider = WorkflowOnlineProvider.KILO_FREE,
                kiloModelId = OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID,
                stylePreset = TranslationStylePreset.NATURAL,
                fallbackToOfflineOnError = true,
                pauseAfterSubtitles = false,
                ttsEngineKind = TtsEngineKind.VIENEU_NANO,
                ttsPackId = "tts-vieneu-nano-onnx",
                exportSrt = true,
                exportSrtBilingual = false,
            ),
            isBuiltIn = true,
        ),
        SavedWorkflowPreset(
            id = ID_OFFLINE_PURE,
            name = "100% Offline",
            description = "Toàn bộ dịch GGUF và lồng tiếng chạy cục bộ trên máy, không cần mạng.",
            config = WorkflowPresetConfig(
                translationMode = WorkflowTranslationMode.OFFLINE,
                stylePreset = TranslationStylePreset.NATURAL,
                pauseAfterSubtitles = false,
                ttsEngineKind = TtsEngineKind.VIENEU_NANO,
                ttsPackId = "tts-vieneu-nano-onnx",
                exportSrt = true,
                exportSrtBilingual = false,
            ),
            isBuiltIn = true,
        ),
        SavedWorkflowPreset(
            id = ID_GEMINI_QUALITY,
            name = "Chất lượng (Gemini)",
            description = "Dịch Gemini API, tạm dừng duyệt phụ đề trước khi dịch, giọng VieNeu Turbo 48kHz và SRT song ngữ.",
            config = WorkflowPresetConfig(
                translationMode = WorkflowTranslationMode.ONLINE,
                onlineProvider = WorkflowOnlineProvider.GEMINI_API,
                stylePreset = TranslationStylePreset.DRAMATIC,
                fallbackToOfflineOnError = true,
                pauseAfterSubtitles = true,
                ttsEngineKind = TtsEngineKind.VIENEU_TURBO,
                ttsPackId = "tts-vieneu-turbo-onnx-fp32",
                exportSrt = true,
                exportSrtBilingual = true,
            ),
            isBuiltIn = true,
        ),
        SavedWorkflowPreset(
            id = ID_AUTO_SMART,
            name = "Tự động thông minh",
            description = "Tự chọn nguồn dịch tốt nhất (Gemini → Kilo Free → Offline) và tự dự phòng khi lỗi.",
            config = WorkflowPresetConfig(
                translationMode = WorkflowTranslationMode.AUTO_SMART,
                stylePreset = TranslationStylePreset.NATURAL,
                fallbackToOfflineOnError = true,
                pauseAfterSubtitles = false,
                ttsEngineKind = TtsEngineKind.VIENEU_NANO,
                ttsPackId = "tts-vieneu-nano-onnx",
                exportSrt = true,
                exportSrtBilingual = false,
            ),
            isBuiltIn = true,
        ),
    )
}
