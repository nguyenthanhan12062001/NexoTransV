package com.nexo.transvideo.feature.settings.impl

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TranslationStylePreset
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.translate.GeminiModelCatalogGateway
import com.nexo.transvideo.feature.settings.api.AppAboutInfo
import com.nexo.transvideo.feature.settings.api.AppLanguageMode
import com.nexo.transvideo.feature.settings.api.AppSettings
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import com.nexo.transvideo.feature.settings.api.ThemeMode
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val aboutInfo: AppAboutInfo = AppAboutInfo(),
    val cacheSizeBytes: Long = 0L,
    val isClearingCache: Boolean = false,
    val geminiApiKeyInput: String = "",
    val isLoadingGeminiModels: Boolean = false,
    val geminiModelsError: String? = null,
    val geminiModelsLoadedCount: Int? = null,
)

sealed interface SettingsUiEvent {
    data class SelectThemeMode(val mode: ThemeMode) : SettingsUiEvent
    data class SelectAppLanguage(val mode: AppLanguageMode) : SettingsUiEvent
    data class SelectDefaultSourceLanguage(val language: SourceLanguage) : SettingsUiEvent
    data class SelectDefaultTtsEngine(val engine: TtsEngineKind) : SettingsUiEvent
    data class SetUseGpu(val enabled: Boolean) : SettingsUiEvent
    data class SetAutoDucking(val enabled: Boolean) : SettingsUiEvent
    data class SetExportSrt(val enabled: Boolean) : SettingsUiEvent
    data class SetExportSrtBilingual(val enabled: Boolean) : SettingsUiEvent
    data class SetMaxSpeedCap(val speedCap: Float) : SettingsUiEvent
    data class SelectTranslationProvider(val provider: TranslationProvider) : SettingsUiEvent
    data class UpdateGeminiApiKeyInput(val value: String) : SettingsUiEvent
    data object SaveAndLoadGeminiModels : SettingsUiEvent
    data object ClearGeminiApiKey : SettingsUiEvent
    data class SelectGeminiModel(val modelId: String) : SettingsUiEvent
    data class SetOnlyFreeGeminiModels(val enabled: Boolean) : SettingsUiEvent
    data class SelectTranslationStyle(val preset: TranslationStylePreset) : SettingsUiEvent
    data class UpdateCustomStyleInstruction(val instruction: String) : SettingsUiEvent
    data class SetFallbackToOfflineOnError(val enabled: Boolean) : SettingsUiEvent
    data object RefreshCacheSize : SettingsUiEvent
    data object ClearCache : SettingsUiEvent
    data object ResetDefaults : SettingsUiEvent
}

sealed interface SettingsEffect {
    data class ShowResourceMessage(@StringRes val resId: Int, val arg: Float? = null) : SettingsEffect
    data class ShowMessage(val message: String) : SettingsEffect
}

private data class GeminiEditorState(
    val apiKeyInput: String = "",
    val isLoadingModels: Boolean = false,
    val error: String? = null,
    val loadedCount: Int? = null,
)

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    aboutInfo: AppAboutInfo = AppAboutInfo(),
    private val geminiModelCatalogGateway: GeminiModelCatalogGateway? = null,
) : ViewModel() {

    private val cacheSizeFlow = MutableStateFlow(settingsRepository.getCacheSizeBytes())
    private val clearingFlow = MutableStateFlow(false)
    private val aboutFlow = MutableStateFlow(aboutInfo)
    private val geminiEditorFlow = MutableStateFlow(GeminiEditorState())
    private val _effects = Channel<SettingsEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            val savedKey = runCatching { settingsRepository.getGeminiApiKey() }.getOrDefault("")
            if (savedKey.isNotBlank()) {
                geminiEditorFlow.update { current ->
                    if (current.apiKeyInput.isBlank()) current.copy(apiKeyInput = savedKey) else current
                }
            }
        }
    }

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settings,
        aboutFlow,
        cacheSizeFlow,
        clearingFlow,
        geminiEditorFlow,
    ) { settings, about, cacheBytes, clearing, geminiEditor ->
        SettingsUiState(
            settings = settings,
            aboutInfo = about,
            cacheSizeBytes = cacheBytes,
            isClearingCache = clearing,
            geminiApiKeyInput = geminiEditor.apiKeyInput,
            isLoadingGeminiModels = geminiEditor.isLoadingModels,
            geminiModelsError = geminiEditor.error,
            geminiModelsLoadedCount = geminiEditor.loadedCount,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(
            settings = settingsRepository.settings.value,
            aboutInfo = aboutInfo,
            cacheSizeBytes = settingsRepository.getCacheSizeBytes(),
        ),
    )

    fun onEvent(event: SettingsUiEvent) {
        when (event) {
            is SettingsUiEvent.SelectThemeMode -> viewModelScope.launch {
                settingsRepository.setThemeMode(event.mode)
            }
            is SettingsUiEvent.SelectAppLanguage -> viewModelScope.launch {
                settingsRepository.setAppLanguageMode(event.mode)
            }
            is SettingsUiEvent.SelectDefaultSourceLanguage -> viewModelScope.launch {
                settingsRepository.setDefaultSourceLanguage(event.language)
            }
            is SettingsUiEvent.SelectDefaultTtsEngine -> viewModelScope.launch {
                settingsRepository.setDefaultTtsEngine(event.engine)
            }
            is SettingsUiEvent.SetUseGpu -> viewModelScope.launch {
                settingsRepository.setUseGpuIfAvailable(event.enabled)
            }
            is SettingsUiEvent.SetAutoDucking -> viewModelScope.launch {
                settingsRepository.setAutoDucking(event.enabled)
            }
            is SettingsUiEvent.SetExportSrt -> viewModelScope.launch {
                settingsRepository.setExportSrt(event.enabled)
            }
            is SettingsUiEvent.SetExportSrtBilingual -> viewModelScope.launch {
                settingsRepository.setExportSrtBilingual(event.enabled)
            }
            is SettingsUiEvent.SetMaxSpeedCap -> viewModelScope.launch {
                settingsRepository.setMaxSpeedCap(event.speedCap)
            }
            is SettingsUiEvent.SelectTranslationProvider -> viewModelScope.launch {
                if (event.provider != TranslationProvider.FIREBASE_AI_LOGIC) {
                    settingsRepository.setTranslationProvider(event.provider)
                }
            }
            is SettingsUiEvent.UpdateGeminiApiKeyInput -> {
                geminiEditorFlow.update { it.copy(apiKeyInput = event.value, error = null) }
            }
            SettingsUiEvent.SaveAndLoadGeminiModels -> {
                if (geminiEditorFlow.value.isLoadingModels) return
                val key = geminiEditorFlow.value.apiKeyInput.trim()
                if (key.isEmpty()) {
                    geminiEditorFlow.update { it.copy(error = "Vui lòng nhập Gemini API Key.") }
                    return
                }
                viewModelScope.launch {
                    geminiEditorFlow.update { it.copy(isLoadingModels = true, error = null) }
                    settingsRepository.setGeminiApiKey(key)
                    val gateway = geminiModelCatalogGateway
                    if (gateway == null) {
                        geminiEditorFlow.update { it.copy(isLoadingModels = false) }
                        _effects.trySend(SettingsEffect.ShowResourceMessage(R.string.settings_gemini_key_saved))
                        return@launch
                    }
                    val freeOnly = settingsRepository.settings.value.onlineTranslation.onlyFreeModels
                    val fetched = gateway.fetchAvailableModels(apiKey = key, freeOnly = freeOnly)
                    fetched.onSuccess { models ->
                        settingsRepository.setCachedGeminiModels(models)
                        val currentModelId = settingsRepository.settings.value.onlineTranslation.geminiModelId
                        if (models.none { it.modelId == currentModelId }) {
                            models.firstOrNull()?.let { first ->
                                settingsRepository.setGeminiModelId(first.modelId)
                            }
                        }
                        geminiEditorFlow.update {
                            it.copy(
                                isLoadingModels = false,
                                error = null,
                                loadedCount = models.size,
                            )
                        }
                        _effects.trySend(
                            SettingsEffect.ShowMessage("Đã tải ${models.size} model Gemini khả dụng.")
                        )
                    }.onFailure { err ->
                        val msg = err.message ?: "Không thể tải danh sách model Gemini."
                        geminiEditorFlow.update {
                            it.copy(isLoadingModels = false, error = msg)
                        }
                        _effects.trySend(SettingsEffect.ShowMessage(msg))
                    }
                }
            }
            SettingsUiEvent.ClearGeminiApiKey -> viewModelScope.launch {
                settingsRepository.setGeminiApiKey("")
                settingsRepository.setCachedGeminiModels(emptyList())
                if (settingsRepository.settings.value.onlineTranslation.provider == TranslationProvider.GEMINI_API) {
                    settingsRepository.setTranslationProvider(TranslationProvider.OFFLINE_LLAMA)
                }
                geminiEditorFlow.value = GeminiEditorState()
                _effects.trySend(SettingsEffect.ShowResourceMessage(R.string.settings_gemini_key_cleared))
            }
            is SettingsUiEvent.SelectGeminiModel -> viewModelScope.launch {
                settingsRepository.setGeminiModelId(event.modelId)
            }
            is SettingsUiEvent.SetOnlyFreeGeminiModels -> viewModelScope.launch {
                settingsRepository.setOnlyFreeGeminiModels(event.enabled)
                val key = geminiEditorFlow.value.apiKeyInput.trim()
                val gateway = geminiModelCatalogGateway
                if (key.isNotEmpty() && gateway != null && !geminiEditorFlow.value.isLoadingModels) {
                    geminiEditorFlow.update { it.copy(isLoadingModels = true, error = null) }
                    gateway.fetchAvailableModels(apiKey = key, freeOnly = event.enabled)
                        .onSuccess { models ->
                            settingsRepository.setCachedGeminiModels(models)
                            val currentModelId = settingsRepository.settings.value.onlineTranslation.geminiModelId
                            if (models.none { it.modelId == currentModelId }) {
                                models.firstOrNull()?.let { settingsRepository.setGeminiModelId(it.modelId) }
                            }
                            geminiEditorFlow.update {
                                it.copy(isLoadingModels = false, error = null, loadedCount = models.size)
                            }
                        }.onFailure { err ->
                            geminiEditorFlow.update {
                                it.copy(isLoadingModels = false, error = err.message)
                            }
                        }
                }
            }
            is SettingsUiEvent.SelectTranslationStyle -> viewModelScope.launch {
                settingsRepository.setTranslationStylePreset(event.preset)
            }
            is SettingsUiEvent.UpdateCustomStyleInstruction -> viewModelScope.launch {
                settingsRepository.setCustomStyleInstruction(event.instruction)
            }
            is SettingsUiEvent.SetFallbackToOfflineOnError -> viewModelScope.launch {
                settingsRepository.setFallbackToOfflineOnError(event.enabled)
            }
            SettingsUiEvent.RefreshCacheSize -> {
                cacheSizeFlow.value = settingsRepository.getCacheSizeBytes()
            }
            SettingsUiEvent.ClearCache -> {
                if (clearingFlow.value) return
                viewModelScope.launch {
                    clearingFlow.value = true
                    val res = settingsRepository.clearCache()
                    cacheSizeFlow.value = settingsRepository.getCacheSizeBytes()
                    clearingFlow.value = false
                    res.onSuccess { freed ->
                        val mb = freed / (1024f * 1024f)
                        _effects.trySend(
                            if (freed > 0L) {
                                SettingsEffect.ShowResourceMessage(R.string.settings_cache_cleared_mb, mb)
                            } else {
                                SettingsEffect.ShowResourceMessage(R.string.settings_cache_empty)
                            }
                        )
                    }.onFailure { err ->
                        val msg = err.message
                        if (!msg.isNullOrBlank()) {
                            _effects.trySend(SettingsEffect.ShowMessage(msg))
                        } else {
                            _effects.trySend(SettingsEffect.ShowResourceMessage(R.string.settings_cache_error))
                        }
                    }
                }
            }
            SettingsUiEvent.ResetDefaults -> viewModelScope.launch {
                settingsRepository.resetDefaults()
                geminiEditorFlow.value = GeminiEditorState()
                _effects.trySend(SettingsEffect.ShowResourceMessage(R.string.settings_reset_done))
            }
        }
    }
}
