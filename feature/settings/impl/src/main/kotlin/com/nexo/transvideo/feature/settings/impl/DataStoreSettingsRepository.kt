package com.nexo.transvideo.feature.settings.impl

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.OnlineGeminiModelOption
import com.nexo.transvideo.core.model.OnlineKiloModelOption
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import com.nexo.transvideo.core.model.SavedWorkflowPreset
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TranslationStylePreset
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VocalMixMode
import com.nexo.transvideo.core.model.VoiceTuningParams
import com.nexo.transvideo.core.model.WorkflowPresetConfig
import com.nexo.transvideo.core.translate.OkHttpKiloModelCatalogGateway
import com.nexo.transvideo.feature.settings.api.AppLanguageMode
import com.nexo.transvideo.feature.settings.api.AppSettings
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import com.nexo.transvideo.feature.settings.api.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

class DataStoreSettingsRepository(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(SupervisorJob() + dispatchers.io),
        produceFile = { context.applicationContext.preferencesDataStoreFile("nexo_app_settings") },
    ),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.io),
) : SettingsRepository {

    private val secretCipher = AndroidKeystoreSecretCipher(context.applicationContext)
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val _settings = MutableStateFlow(AppSettings())
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    init {
        dataStore.data
            .catch { err ->
                if (err is IOException) emit(emptyPreferences()) else throw err
            }
            .onEach { prefs ->
                _settings.value = prefs.toAppSettings()
            }
            .launchIn(scope)
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { prefs -> prefs[KEY_THEME_MODE] = mode.name }
    }

    override suspend fun setAppLanguageMode(mode: AppLanguageMode) {
        dataStore.edit { prefs -> prefs[KEY_APP_LANGUAGE] = mode.name }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val lm = context.getSystemService(LocaleManager::class.java)
                val locales = if (mode.tag.isBlank()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(mode.tag)
                }
                lm?.applicationLocales = locales
            }
        }
    }

    override suspend fun setDefaultSourceLanguage(language: SourceLanguage) {
        dataStore.edit { prefs -> prefs[KEY_SOURCE_LANG] = language.code }
    }

    override suspend fun setDefaultTtsEngine(engine: TtsEngineKind) {
        dataStore.edit { prefs -> prefs[KEY_TTS_ENGINE] = engine.name }
    }

    override suspend fun setDefaultTtsSelection(
        engine: TtsEngineKind,
        packId: String?,
        speakerId: Int,
        voiceKey: String?,
    ) {
        dataStore.edit { prefs ->
            prefs[KEY_TTS_ENGINE] = engine.name
            if (packId.isNullOrBlank()) prefs.remove(KEY_TTS_PACK_ID) else prefs[KEY_TTS_PACK_ID] = packId
            prefs[KEY_TTS_SPEAKER_ID] = speakerId
            if (voiceKey.isNullOrBlank()) prefs.remove(KEY_TTS_VOICE_KEY) else prefs[KEY_TTS_VOICE_KEY] = voiceKey
        }
    }

    override suspend fun setDefaultAudioConfig(config: DubbingAudioConfig) {
        val tuningEncoded = runCatching {
            json.encodeToString(VoiceTuningParams.serializer(), config.voiceTuning)
        }.getOrDefault("")
        dataStore.edit { prefs ->
            prefs[KEY_TTS_ENGINE] = config.ttsEngineKind.name
            if (config.ttsPackId.isNullOrBlank()) prefs.remove(KEY_TTS_PACK_ID) else prefs[KEY_TTS_PACK_ID] = config.ttsPackId!!
            prefs[KEY_TTS_SPEAKER_ID] = config.speakerId
            if (config.voiceKey.isNullOrBlank()) prefs.remove(KEY_TTS_VOICE_KEY) else prefs[KEY_TTS_VOICE_KEY] = config.voiceKey!!
            prefs[KEY_USE_GPU] = config.useGpuIfAvailable
            prefs[KEY_AUTO_DUCKING] = config.autoDucking
            prefs[KEY_EXPORT_SRT] = config.exportSrt
            prefs[KEY_EXPORT_SRT_BILINGUAL] = config.exportSrtBilingual
            prefs[KEY_MAX_SPEED_CAP] = config.maxSpeedCap.coerceIn(1.1f, 1.6f)
            prefs[KEY_DUB_VOLUME] = config.dubVolume.coerceIn(0f, 1.5f)
            prefs[KEY_ORIGINAL_VOLUME] = config.originalVolume.coerceIn(0f, 1f)
            prefs[KEY_ORIGINAL_VOCALS_VOLUME] = config.originalVocalsVolume.coerceIn(0f, 1f)
            prefs[KEY_VOCAL_MIX_MODE] = config.vocalMixMode.name
            prefs[KEY_ENABLE_VOCAL_SEP] = config.wantsVocalSeparation
            prefs[KEY_ENABLE_OCR] = config.enableHardcodedSubtitleOcr
            prefs[KEY_AUTO_TRANSLATE_AFTER_EXTRACT] = config.autoTranslateAfterExtract
            if (tuningEncoded.isBlank()) prefs.remove(KEY_VOICE_TUNING_JSON) else prefs[KEY_VOICE_TUNING_JSON] = tuningEncoded
        }
    }

    override suspend fun setUseGpuIfAvailable(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_USE_GPU] = enabled }
    }

    override suspend fun setAutoDucking(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_AUTO_DUCKING] = enabled }
    }

    override suspend fun setExportSrt(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_EXPORT_SRT] = enabled }
    }

    override suspend fun setExportSrtBilingual(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_EXPORT_SRT_BILINGUAL] = enabled }
    }

    override suspend fun setMaxSpeedCap(speedCap: Float) {
        dataStore.edit { prefs -> prefs[KEY_MAX_SPEED_CAP] = speedCap.coerceIn(1.1f, 1.6f) }
    }

    override suspend fun toggleFavoriteVoice(voiceId: String) {
        val normalized = voiceId.trim()
        if (normalized.isEmpty()) return
        dataStore.edit { prefs ->
            val current = prefs[KEY_FAVORITE_VOICE_IDS].orEmpty()
            val updated = if (normalized in current) current - normalized else current + normalized
            if (updated.isEmpty()) {
                prefs.remove(KEY_FAVORITE_VOICE_IDS)
            } else {
                prefs[KEY_FAVORITE_VOICE_IDS] = updated
            }
        }
    }

    override suspend fun getGeminiApiKey(): String = withContext(dispatchers.io) {
        val prefs = dataStore.data
            .catch { err -> if (err is IOException) emit(emptyPreferences()) else throw err }
            .first()
        val encrypted = prefs[KEY_GEMINI_API_KEY_ENC].orEmpty()
        secretCipher.decrypt(encrypted)
    }

    override suspend fun setGeminiApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        val encrypted = withContext(dispatchers.io) {
            if (trimmed.isEmpty()) "" else secretCipher.encrypt(trimmed)
        }
        dataStore.edit { prefs ->
            if (encrypted.isEmpty()) {
                prefs.remove(KEY_GEMINI_API_KEY_ENC)
            } else {
                prefs[KEY_GEMINI_API_KEY_ENC] = encrypted
            }
        }
    }

    override suspend fun setTranslationProvider(provider: TranslationProvider) {
        if (provider == TranslationProvider.FIREBASE_AI_LOGIC) return
        dataStore.edit { prefs -> prefs[KEY_TRANSLATION_PROVIDER] = provider.name }
    }

    override suspend fun setGeminiModelId(modelId: String) {
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return
        dataStore.edit { prefs -> prefs[KEY_GEMINI_MODEL_ID] = trimmed }
    }

    override suspend fun setKiloModelId(modelId: String) {
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return
        dataStore.edit { prefs -> prefs[KEY_KILO_MODEL_ID] = trimmed }
    }

    override suspend fun setCachedKiloModels(
        models: List<OnlineKiloModelOption>,
        catalogSource: String,
    ) {
        val encoded = runCatching {
            json.encodeToString(ListSerializer(OnlineKiloModelOption.serializer()), models)
        }.getOrDefault("[]")
        dataStore.edit { prefs ->
            if (models.isEmpty()) {
                prefs.remove(KEY_CACHED_KILO_MODELS_JSON)
                prefs.remove(KEY_KILO_CATALOG_SOURCE)
                prefs.remove(KEY_KILO_CATALOG_UPDATED_AT)
            } else {
                prefs[KEY_CACHED_KILO_MODELS_JSON] = encoded
                prefs[KEY_KILO_CATALOG_SOURCE] = catalogSource
                prefs[KEY_KILO_CATALOG_UPDATED_AT] = System.currentTimeMillis()
            }
        }
    }

    override suspend fun setTranslationStylePreset(preset: TranslationStylePreset) {
        dataStore.edit { prefs -> prefs[KEY_TRANSLATION_STYLE_PRESET] = preset.name }
    }

    override suspend fun setCustomStyleInstruction(instruction: String) {
        dataStore.edit { prefs ->
            val trimmed = instruction.trim()
            if (trimmed.isEmpty()) {
                prefs.remove(KEY_CUSTOM_STYLE_INSTRUCTION)
            } else {
                prefs[KEY_CUSTOM_STYLE_INSTRUCTION] = trimmed
            }
        }
    }

    override suspend fun setFallbackToOfflineOnError(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_FALLBACK_TO_OFFLINE] = enabled }
    }

    override suspend fun setOnlyFreeGeminiModels(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_ONLY_FREE_GEMINI_MODELS] = enabled }
    }

    override suspend fun setCachedGeminiModels(models: List<OnlineGeminiModelOption>) {
        val encoded = runCatching {
            json.encodeToString(ListSerializer(OnlineGeminiModelOption.serializer()), models)
        }.getOrDefault("[]")
        dataStore.edit { prefs ->
            if (models.isEmpty()) {
                prefs.remove(KEY_CACHED_GEMINI_MODELS_JSON)
            } else {
                prefs[KEY_CACHED_GEMINI_MODELS_JSON] = encoded
            }
        }
    }

    override suspend fun saveWorkflowPreset(preset: SavedWorkflowPreset) {
        val normalized = preset.copy(
            name = preset.name.trim().ifBlank { "Quy trình tùy chỉnh" },
            isBuiltIn = false,
            updatedAtEpochMs = if (preset.updatedAtEpochMs > 0L) preset.updatedAtEpochMs else System.currentTimeMillis(),
        )
        dataStore.edit { prefs ->
            val current = decodeSavedWorkflowPresets(prefs[KEY_SAVED_WORKFLOW_PRESETS_JSON])
            val updated = (current.filterNot { it.id == normalized.id } + normalized)
                .sortedByDescending { it.updatedAtEpochMs }
            prefs[KEY_SAVED_WORKFLOW_PRESETS_JSON] = encodeSavedWorkflowPresets(updated)
            prefs[KEY_ACTIVE_WORKFLOW_PRESET_ID] = normalized.id
        }
    }

    override suspend fun renameWorkflowPreset(presetId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        dataStore.edit { prefs ->
            val current = decodeSavedWorkflowPresets(prefs[KEY_SAVED_WORKFLOW_PRESETS_JSON])
            val updated = current.map { item ->
                if (item.id == presetId) item.copy(name = trimmed, updatedAtEpochMs = System.currentTimeMillis()) else item
            }
            prefs[KEY_SAVED_WORKFLOW_PRESETS_JSON] = encodeSavedWorkflowPresets(updated)
        }
    }

    override suspend fun deleteWorkflowPreset(presetId: String) {
        dataStore.edit { prefs ->
            val current = decodeSavedWorkflowPresets(prefs[KEY_SAVED_WORKFLOW_PRESETS_JSON])
            val updated = current.filterNot { it.id == presetId }
            if (updated.isEmpty()) {
                prefs.remove(KEY_SAVED_WORKFLOW_PRESETS_JSON)
            } else {
                prefs[KEY_SAVED_WORKFLOW_PRESETS_JSON] = encodeSavedWorkflowPresets(updated)
            }
            if (prefs[KEY_ACTIVE_WORKFLOW_PRESET_ID] == presetId) {
                prefs.remove(KEY_ACTIVE_WORKFLOW_PRESET_ID)
            }
        }
    }

    override suspend fun setActiveWorkflowPresetId(presetId: String?) {
        dataStore.edit { prefs ->
            if (presetId.isNullOrBlank()) {
                prefs.remove(KEY_ACTIVE_WORKFLOW_PRESET_ID)
            } else {
                prefs[KEY_ACTIVE_WORKFLOW_PRESET_ID] = presetId
            }
        }
    }

    override suspend fun applyWorkflowPreset(
        config: WorkflowPresetConfig,
        presetId: String?,
    ) {
        val audioCfg = config.toAudioConfig()
        val tuningEncoded = runCatching {
            json.encodeToString(VoiceTuningParams.serializer(), audioCfg.voiceTuning)
        }.getOrDefault("")
        dataStore.edit { prefs ->
            prefs[KEY_SOURCE_LANG] = config.sourceLanguage.code
            prefs[KEY_TTS_ENGINE] = audioCfg.ttsEngineKind.name
            if (audioCfg.ttsPackId.isNullOrBlank()) prefs.remove(KEY_TTS_PACK_ID) else prefs[KEY_TTS_PACK_ID] = audioCfg.ttsPackId!!
            prefs[KEY_TTS_SPEAKER_ID] = audioCfg.speakerId
            if (audioCfg.voiceKey.isNullOrBlank()) prefs.remove(KEY_TTS_VOICE_KEY) else prefs[KEY_TTS_VOICE_KEY] = audioCfg.voiceKey!!
            prefs[KEY_USE_GPU] = audioCfg.useGpuIfAvailable
            prefs[KEY_AUTO_DUCKING] = audioCfg.autoDucking
            prefs[KEY_EXPORT_SRT] = audioCfg.exportSrt
            prefs[KEY_EXPORT_SRT_BILINGUAL] = audioCfg.exportSrtBilingual
            prefs[KEY_MAX_SPEED_CAP] = audioCfg.maxSpeedCap
            prefs[KEY_DUB_VOLUME] = audioCfg.dubVolume
            prefs[KEY_ORIGINAL_VOLUME] = audioCfg.originalVolume
            prefs[KEY_ORIGINAL_VOCALS_VOLUME] = audioCfg.originalVocalsVolume
            prefs[KEY_VOCAL_MIX_MODE] = audioCfg.vocalMixMode.name
            prefs[KEY_ENABLE_VOCAL_SEP] = audioCfg.wantsVocalSeparation
            prefs[KEY_ENABLE_OCR] = audioCfg.enableHardcodedSubtitleOcr
            prefs[KEY_AUTO_TRANSLATE_AFTER_EXTRACT] = audioCfg.autoTranslateAfterExtract
            if (tuningEncoded.isBlank()) prefs.remove(KEY_VOICE_TUNING_JSON) else prefs[KEY_VOICE_TUNING_JSON] = tuningEncoded

            val provider = config.toTranslationProvider()
            if (provider != TranslationProvider.FIREBASE_AI_LOGIC) {
                prefs[KEY_TRANSLATION_PROVIDER] = provider.name
            }
            if (config.kiloModelId.isNotBlank()) prefs[KEY_KILO_MODEL_ID] = config.kiloModelId.trim()
            if (config.geminiModelId.isNotBlank()) prefs[KEY_GEMINI_MODEL_ID] = config.geminiModelId.trim()
            prefs[KEY_TRANSLATION_STYLE_PRESET] = config.stylePreset.name
            val trimmedCustom = config.customStyleInstruction.trim()
            if (trimmedCustom.isEmpty()) {
                prefs.remove(KEY_CUSTOM_STYLE_INSTRUCTION)
            } else {
                prefs[KEY_CUSTOM_STYLE_INSTRUCTION] = trimmedCustom
            }
            prefs[KEY_FALLBACK_TO_OFFLINE] = config.fallbackToOfflineOnError

            if (presetId.isNullOrBlank()) {
                prefs.remove(KEY_ACTIVE_WORKFLOW_PRESET_ID)
            } else {
                prefs[KEY_ACTIVE_WORKFLOW_PRESET_ID] = presetId
            }
        }
    }

    override suspend fun resetDefaults() {
        dataStore.edit { prefs -> prefs.clear() }
    }

    override fun getCacheSizeBytes(): Long {
        val dir = context.cacheDir ?: return 0L
        return calculateDirBytes(dir)
    }

    override suspend fun clearCache(): Result<Long> = withContext(dispatchers.io) {
        runCatching {
            val dir = context.cacheDir ?: return@runCatching 0L
            val before = calculateDirBytes(dir)
            dir.listFiles()?.forEach { child -> child.deleteRecursively() }
            val after = calculateDirBytes(dir)
            (before - after).coerceAtLeast(0L)
        }
    }

    private fun calculateDirBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }

    private fun decodeSavedWorkflowPresets(raw: String?): List<SavedWorkflowPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(SavedWorkflowPreset.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private fun encodeSavedWorkflowPresets(list: List<SavedWorkflowPreset>): String = runCatching {
        json.encodeToString(ListSerializer(SavedWorkflowPreset.serializer()), list)
    }.getOrDefault("[]")

    private fun Preferences.toAppSettings(): AppSettings {
        val defaults = DubbingAudioConfig()
        val onlineDefaults = OnlineTranslationConfig()
        val themeName = this[KEY_THEME_MODE]
        val theme = ThemeMode.entries.firstOrNull { it.name == themeName } ?: ThemeMode.SYSTEM

        val langCode = this[KEY_SOURCE_LANG]
        val lang = SourceLanguage.entries.firstOrNull { it.code == langCode } ?: SourceLanguage.CHINESE

        val ttsName = this[KEY_TTS_ENGINE]
        val tts = TtsEngineKind.entries.firstOrNull { it.name == ttsName } ?: defaults.ttsEngineKind

        val appLangName = this[KEY_APP_LANGUAGE]
        val appLang = AppLanguageMode.entries.firstOrNull { it.name == appLangName } ?: AppLanguageMode.SYSTEM

        val providerName = this[KEY_TRANSLATION_PROVIDER]
        val provider = TranslationProvider.entries.firstOrNull { it.name == providerName }
            ?.takeIf { it != TranslationProvider.FIREBASE_AI_LOGIC }
            ?: onlineDefaults.provider

        val styleName = this[KEY_TRANSLATION_STYLE_PRESET]
        val stylePreset = TranslationStylePreset.entries.firstOrNull { it.name == styleName }
            ?: onlineDefaults.stylePreset

        val cachedGeminiModels = this[KEY_CACHED_GEMINI_MODELS_JSON]
            ?.takeIf { it.isNotBlank() }
            ?.let { raw ->
                runCatching {
                    json.decodeFromString(ListSerializer(OnlineGeminiModelOption.serializer()), raw)
                }.getOrDefault(emptyList())
            }.orEmpty()

        val kiloCatalogSource = this[KEY_KILO_CATALOG_SOURCE].orEmpty()
        val cachedKiloModels = if (kiloCatalogSource == OnlineTranslationConfig.KILO_CATALOG_SOURCE) {
            this[KEY_CACHED_KILO_MODELS_JSON]
                ?.takeIf { it.isNotBlank() }
                ?.let { raw ->
                    runCatching {
                        json.decodeFromString(ListSerializer(OnlineKiloModelOption.serializer()), raw)
                    }.getOrDefault(emptyList())
                }.orEmpty()
        } else {
            emptyList()
        }
        val effectiveKiloModelId = OkHttpKiloModelCatalogGateway.sanitizeKiloModelId(
            selectedModelId = this[KEY_KILO_MODEL_ID],
            cachedModels = cachedKiloModels,
            catalogSource = kiloCatalogSource,
        )

        val voiceTuning = this[KEY_VOICE_TUNING_JSON]
            ?.takeIf { it.isNotBlank() }
            ?.let { raw ->
                runCatching { json.decodeFromString(VoiceTuningParams.serializer(), raw) }.getOrNull()
            } ?: defaults.voiceTuning

        val hasKey = !this[KEY_GEMINI_API_KEY_ENC].isNullOrBlank()
        val savedPresets = decodeSavedWorkflowPresets(this[KEY_SAVED_WORKFLOW_PRESETS_JSON])

        return AppSettings(
            themeMode = theme,
            appLanguageMode = appLang,
            defaultSourceLanguage = lang,
            defaultAudioConfig = defaults.copy(
                ttsEngineKind = tts,
                ttsPackId = this[KEY_TTS_PACK_ID],
                speakerId = this[KEY_TTS_SPEAKER_ID] ?: defaults.speakerId,
                voiceKey = this[KEY_TTS_VOICE_KEY],
                dubVolume = this[KEY_DUB_VOLUME] ?: defaults.dubVolume,
                originalVolume = this[KEY_ORIGINAL_VOLUME] ?: defaults.originalVolume,
                originalVocalsVolume = this[KEY_ORIGINAL_VOCALS_VOLUME] ?: defaults.originalVocalsVolume,
                vocalMixMode = VocalMixMode.entries.firstOrNull { it.name == this[KEY_VOCAL_MIX_MODE] }
                    ?: if (this[KEY_ENABLE_VOCAL_SEP] == true) VocalMixMode.KEEP_ACCOMPANIMENT else defaults.vocalMixMode,
                enableVocalSeparation = (this[KEY_ENABLE_VOCAL_SEP] ?: defaults.enableVocalSeparation) ||
                    (VocalMixMode.entries.firstOrNull { it.name == this[KEY_VOCAL_MIX_MODE] }
                        ?.let { it != VocalMixMode.AUTO_DUCK } == true),
                useGpuIfAvailable = this[KEY_USE_GPU] ?: defaults.useGpuIfAvailable,
                autoDucking = this[KEY_AUTO_DUCKING] ?: defaults.autoDucking,
                exportSrt = this[KEY_EXPORT_SRT] ?: defaults.exportSrt,
                exportSrtBilingual = this[KEY_EXPORT_SRT_BILINGUAL] ?: defaults.exportSrtBilingual,
                maxSpeedCap = this[KEY_MAX_SPEED_CAP] ?: defaults.maxSpeedCap,
                enableHardcodedSubtitleOcr = this[KEY_ENABLE_OCR] ?: defaults.enableHardcodedSubtitleOcr,
                autoTranslateAfterExtract = this[KEY_AUTO_TRANSLATE_AFTER_EXTRACT] ?: defaults.autoTranslateAfterExtract,
                voiceTuning = voiceTuning,
            ),
            favoriteVoiceIds = this[KEY_FAVORITE_VOICE_IDS].orEmpty(),
            onlineTranslation = OnlineTranslationConfig(
                provider = provider,
                geminiModelId = this[KEY_GEMINI_MODEL_ID]?.takeIf { it.isNotBlank() }
                    ?: onlineDefaults.geminiModelId,
                kiloModelId = effectiveKiloModelId,
                kiloCatalogSource = kiloCatalogSource,
                kiloCatalogUpdatedAtEpochMs = this[KEY_KILO_CATALOG_UPDATED_AT] ?: 0L,
                stylePreset = stylePreset,
                customStyleInstruction = this[KEY_CUSTOM_STYLE_INSTRUCTION].orEmpty(),
                fallbackToOfflineOnError = this[KEY_FALLBACK_TO_OFFLINE] ?: onlineDefaults.fallbackToOfflineOnError,
                onlyFreeModels = this[KEY_ONLY_FREE_GEMINI_MODELS] ?: onlineDefaults.onlyFreeModels,
                cachedGeminiModels = cachedGeminiModels,
                cachedKiloModels = cachedKiloModels,
            ),
            hasGeminiApiKey = hasKey,
            savedWorkflowPresets = savedPresets,
            activeWorkflowPresetId = this[KEY_ACTIVE_WORKFLOW_PRESET_ID],
        )
    }

    companion object {
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_APP_LANGUAGE = stringPreferencesKey("app_language_mode")
        private val KEY_SOURCE_LANG = stringPreferencesKey("default_source_language")
        private val KEY_TTS_ENGINE = stringPreferencesKey("default_tts_engine")
        private val KEY_TTS_PACK_ID = stringPreferencesKey("default_tts_pack_id")
        private val KEY_TTS_SPEAKER_ID = intPreferencesKey("default_tts_speaker_id")
        private val KEY_TTS_VOICE_KEY = stringPreferencesKey("default_tts_voice_key")
        private val KEY_USE_GPU = booleanPreferencesKey("default_use_gpu")
        private val KEY_AUTO_DUCKING = booleanPreferencesKey("default_auto_ducking")
        private val KEY_EXPORT_SRT = booleanPreferencesKey("default_export_srt")
        private val KEY_EXPORT_SRT_BILINGUAL = booleanPreferencesKey("default_export_srt_bilingual")
        private val KEY_MAX_SPEED_CAP = floatPreferencesKey("default_max_speed_cap")
        private val KEY_DUB_VOLUME = floatPreferencesKey("default_dub_volume")
        private val KEY_ORIGINAL_VOLUME = floatPreferencesKey("default_original_volume")
        private val KEY_ORIGINAL_VOCALS_VOLUME = floatPreferencesKey("default_original_vocals_volume")
        private val KEY_VOCAL_MIX_MODE = stringPreferencesKey("default_vocal_mix_mode")
        private val KEY_ENABLE_VOCAL_SEP = booleanPreferencesKey("default_enable_vocal_separation")
        private val KEY_ENABLE_OCR = booleanPreferencesKey("default_enable_ocr")
        private val KEY_AUTO_TRANSLATE_AFTER_EXTRACT = booleanPreferencesKey("default_auto_translate_after_extract")
        private val KEY_VOICE_TUNING_JSON = stringPreferencesKey("default_voice_tuning_json")
        private val KEY_FAVORITE_VOICE_IDS = stringSetPreferencesKey("favorite_voice_ids")

        private val KEY_GEMINI_API_KEY_ENC = stringPreferencesKey("gemini_api_key_enc_v1")
        private val KEY_TRANSLATION_PROVIDER = stringPreferencesKey("translation_provider")
        private val KEY_GEMINI_MODEL_ID = stringPreferencesKey("gemini_model_id")
        private val KEY_KILO_MODEL_ID = stringPreferencesKey("kilo_model_id")
        private val KEY_KILO_CATALOG_SOURCE = stringPreferencesKey("kilo_catalog_source")
        private val KEY_KILO_CATALOG_UPDATED_AT = longPreferencesKey("kilo_catalog_updated_at_ms")
        private val KEY_CACHED_KILO_MODELS_JSON = stringPreferencesKey("kilo_cached_models_json")
        private val KEY_TRANSLATION_STYLE_PRESET = stringPreferencesKey("translation_style_preset")
        private val KEY_CUSTOM_STYLE_INSTRUCTION = stringPreferencesKey("translation_custom_style_instruction")
        private val KEY_FALLBACK_TO_OFFLINE = booleanPreferencesKey("translation_fallback_offline")
        private val KEY_ONLY_FREE_GEMINI_MODELS = booleanPreferencesKey("gemini_only_free_models")
        private val KEY_CACHED_GEMINI_MODELS_JSON = stringPreferencesKey("gemini_cached_models_json")

        private val KEY_SAVED_WORKFLOW_PRESETS_JSON = stringPreferencesKey("saved_workflow_presets_json_v1")
        private val KEY_ACTIVE_WORKFLOW_PRESET_ID = stringPreferencesKey("active_workflow_preset_id")
    }
}
