package com.nexo.transvideo.feature.settings.impl

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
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
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val aboutInfo: AppAboutInfo = AppAboutInfo(),
    val cacheSizeBytes: Long = 0L,
    val isClearingCache: Boolean = false,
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
    data object RefreshCacheSize : SettingsUiEvent
    data object ClearCache : SettingsUiEvent
    data object ResetDefaults : SettingsUiEvent
}

sealed interface SettingsEffect {
    data class ShowResourceMessage(@StringRes val resId: Int, val arg: Float? = null) : SettingsEffect
    data class ShowMessage(val message: String) : SettingsEffect
}

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    aboutInfo: AppAboutInfo = AppAboutInfo(),
) : ViewModel() {

    private val cacheSizeFlow = MutableStateFlow(settingsRepository.getCacheSizeBytes())
    private val clearingFlow = MutableStateFlow(false)
    private val aboutFlow = MutableStateFlow(aboutInfo)
    private val _effects = Channel<SettingsEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settings,
        aboutFlow,
        cacheSizeFlow,
        clearingFlow,
    ) { settings, about, cacheBytes, clearing ->
        SettingsUiState(
            settings = settings,
            aboutInfo = about,
            cacheSizeBytes = cacheBytes,
            isClearingCache = clearing,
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
                _effects.trySend(SettingsEffect.ShowResourceMessage(R.string.settings_reset_done))
            }
        }
    }
}
