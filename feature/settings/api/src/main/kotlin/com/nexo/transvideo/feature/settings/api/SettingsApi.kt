package com.nexo.transvideo.feature.settings.api

import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.OnlineGeminiModelOption
import com.nexo.transvideo.core.model.OnlineKiloModelOption
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import com.nexo.transvideo.core.model.SavedWorkflowPreset
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TranslationStylePreset
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.WorkflowPresetConfig
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data object SettingsRoute

@Serializable
enum class ThemeMode(val displayNameVi: String) {
    SYSTEM("Theo hệ thống"),
    LIGHT("Sáng"),
    DARK("Tối"),
}

@Serializable
enum class AppLanguageMode(val tag: String, val displayLabel: String) {
    SYSTEM("", "System"),
    VIETNAMESE("vi", "Tiếng Việt"),
    ENGLISH("en", "English"),
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val appLanguageMode: AppLanguageMode = AppLanguageMode.SYSTEM,
    val defaultSourceLanguage: SourceLanguage = SourceLanguage.CHINESE,
    val defaultAudioConfig: DubbingAudioConfig = DubbingAudioConfig(),
    val favoriteVoiceIds: Set<String> = emptySet(),
    val onlineTranslation: OnlineTranslationConfig = OnlineTranslationConfig(),
    val hasGeminiApiKey: Boolean = false,
    val savedWorkflowPresets: List<SavedWorkflowPreset> = emptyList(),
    val activeWorkflowPresetId: String? = null,
)

data class AppAboutInfo(
    val appName: String = "NexoTransV",
    val authorName: String = "Nguyen Thanh An",
    val versionName: String = "1.0.0",
    val versionCode: Int = 1,
    val isNativeCppActive: Boolean = false,
    val description: String = "NexoTransV là studio dịch thuật và lồng tiếng video ngoại tuyến (offline) " +
        "thiết kế theo giao diện ngang chuyên nghiệp. Ứng dụng tích hợp Silero VAD, SenseVoice/Paraformer ASR " +
        "và mô hình AI dịch thuật lượng tử hóa GGUF (llama.cpp), cho phép rà soát & chỉnh sửa từng câu thoại " +
        "trước khi tổng hợp giọng Tiếng Việt tự nhiên (Piper / VieNeu-TTS) và đóng gói MP4 tốc độ cao bằng Media3.",
)

interface SettingsRepository {
    val settings: StateFlow<AppSettings>

    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setAppLanguageMode(mode: AppLanguageMode) = Unit
    suspend fun setDefaultSourceLanguage(language: SourceLanguage)
    suspend fun setDefaultTtsEngine(engine: TtsEngineKind)
    suspend fun setDefaultTtsSelection(
        engine: TtsEngineKind,
        packId: String?,
        speakerId: Int,
        voiceKey: String?,
    ) = setDefaultTtsEngine(engine)
    suspend fun setDefaultAudioConfig(config: DubbingAudioConfig) = Unit
    suspend fun setUseGpuIfAvailable(enabled: Boolean)
    suspend fun setAutoDucking(enabled: Boolean)
    suspend fun setExportSrt(enabled: Boolean)
    suspend fun setExportSrtBilingual(enabled: Boolean) = Unit
    suspend fun setMaxSpeedCap(speedCap: Float)
    suspend fun toggleFavoriteVoice(voiceId: String) = Unit

    suspend fun getGeminiApiKey(): String = ""
    suspend fun setGeminiApiKey(apiKey: String) = Unit
    suspend fun setTranslationProvider(provider: TranslationProvider) = Unit
    suspend fun setGeminiModelId(modelId: String) = Unit
    suspend fun setKiloModelId(modelId: String) = Unit
    suspend fun setCachedKiloModels(
        models: List<OnlineKiloModelOption>,
        catalogSource: String = OnlineTranslationConfig.KILO_CATALOG_SOURCE,
    ) = Unit
    suspend fun setTranslationStylePreset(preset: TranslationStylePreset) = Unit
    suspend fun setCustomStyleInstruction(instruction: String) = Unit
    suspend fun setFallbackToOfflineOnError(enabled: Boolean) = Unit
    suspend fun setOnlyFreeGeminiModels(enabled: Boolean) = Unit
    suspend fun setCachedGeminiModels(models: List<OnlineGeminiModelOption>) = Unit

    suspend fun saveWorkflowPreset(preset: SavedWorkflowPreset) = Unit
    suspend fun renameWorkflowPreset(presetId: String, newName: String) = Unit
    suspend fun deleteWorkflowPreset(presetId: String) = Unit
    suspend fun setActiveWorkflowPresetId(presetId: String?) = Unit
    suspend fun applyWorkflowPreset(
        config: WorkflowPresetConfig,
        presetId: String? = null,
    ) = Unit

    suspend fun resetDefaults()

    fun getCacheSizeBytes(): Long
    suspend fun clearCache(): Result<Long>
}
