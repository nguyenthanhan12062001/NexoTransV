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
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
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
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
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

    private fun Preferences.toAppSettings(): AppSettings {
        val defaults = DubbingAudioConfig()
        val themeName = this[KEY_THEME_MODE]
        val theme = ThemeMode.entries.firstOrNull { it.name == themeName } ?: ThemeMode.SYSTEM

        val langCode = this[KEY_SOURCE_LANG]
        val lang = SourceLanguage.entries.firstOrNull { it.code == langCode } ?: SourceLanguage.CHINESE

        val ttsName = this[KEY_TTS_ENGINE]
        val tts = TtsEngineKind.entries.firstOrNull { it.name == ttsName } ?: defaults.ttsEngineKind

        val appLangName = this[KEY_APP_LANGUAGE]
        val appLang = AppLanguageMode.entries.firstOrNull { it.name == appLangName } ?: AppLanguageMode.SYSTEM

        return AppSettings(
            themeMode = theme,
            appLanguageMode = appLang,
            defaultSourceLanguage = lang,
            defaultAudioConfig = defaults.copy(
                ttsEngineKind = tts,
                ttsPackId = this[KEY_TTS_PACK_ID],
                speakerId = this[KEY_TTS_SPEAKER_ID] ?: defaults.speakerId,
                voiceKey = this[KEY_TTS_VOICE_KEY],
                useGpuIfAvailable = this[KEY_USE_GPU] ?: defaults.useGpuIfAvailable,
                autoDucking = this[KEY_AUTO_DUCKING] ?: defaults.autoDucking,
                exportSrt = this[KEY_EXPORT_SRT] ?: defaults.exportSrt,
                exportSrtBilingual = this[KEY_EXPORT_SRT_BILINGUAL] ?: defaults.exportSrtBilingual,
                maxSpeedCap = this[KEY_MAX_SPEED_CAP] ?: defaults.maxSpeedCap,
            ),
            favoriteVoiceIds = this[KEY_FAVORITE_VOICE_IDS].orEmpty(),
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
        private val KEY_FAVORITE_VOICE_IDS = stringSetPreferencesKey("favorite_voice_ids")
    }
}
