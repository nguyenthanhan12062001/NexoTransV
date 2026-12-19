package com.nexo.transvideo.feature.dubbing.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DubbingHomeUiState(
    val projects: List<DubbingProject> = emptyList(),
    val selectedSourceLanguage: SourceLanguage = SourceLanguage.CHINESE,
    val readiness: ModelReadiness = ModelReadiness(false, false, false, false),
    val isImporting: Boolean = false,
)

sealed interface DubbingHomeUiEvent {
    data object Refresh : DubbingHomeUiEvent
    data class SelectSourceLanguage(val language: SourceLanguage) : DubbingHomeUiEvent
    data class ImportVideo(val uriString: String, val displayTitle: String) : DubbingHomeUiEvent
    data class DeleteProject(val projectId: String) : DubbingHomeUiEvent
}

sealed interface DubbingHomeEffect {
    data class OpenStudio(val projectId: String) : DubbingHomeEffect
    data class ShowMessage(val text: DubbingUiText) : DubbingHomeEffect
}

class DubbingHomeViewModel(
    private val dubbingRepository: DubbingRepository,
    private val modelCatalogRepository: ModelCatalogRepository,
    private val settingsRepository: SettingsRepository? = null,
) : ViewModel() {

    private val selectedLanguage = MutableStateFlow(
        settingsRepository?.settings?.value?.defaultSourceLanguage ?: SourceLanguage.CHINESE
    )
    private val isImporting = MutableStateFlow(false)
    private val _effects = Channel<DubbingHomeEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    val uiState: StateFlow<DubbingHomeUiState> = combine(
        dubbingRepository.projects,
        selectedLanguage,
        modelCatalogRepository.readiness,
        isImporting,
    ) { projects, language, readiness, importing ->
        DubbingHomeUiState(
            projects = projects,
            selectedSourceLanguage = language,
            readiness = readiness,
            isImporting = importing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DubbingHomeUiState(),
    )

    init {
        onEvent(DubbingHomeUiEvent.Refresh)
        settingsRepository?.let { repo ->
            viewModelScope.launch {
                var lastDefault = repo.settings.value.defaultSourceLanguage
                repo.settings.collect { updated ->
                    if (updated.defaultSourceLanguage != lastDefault) {
                        lastDefault = updated.defaultSourceLanguage
                        selectedLanguage.value = updated.defaultSourceLanguage
                    }
                }
            }
        }
    }

    fun onEvent(event: DubbingHomeUiEvent) {
        when (event) {
            DubbingHomeUiEvent.Refresh -> {
                viewModelScope.launch {
                    dubbingRepository.refreshProjects()
                    modelCatalogRepository.refreshState()
                }
            }
            is DubbingHomeUiEvent.SelectSourceLanguage -> {
                if (!event.language.isReadyForMvp) {
                    _effects.trySend(
                        DubbingHomeEffect.ShowMessage(
                            DubbingUiText.Resource(R.string.dubbing_msg_lang_planned, listOf(event.language.code.uppercase()))
                        )
                    )
                    return
                }
                selectedLanguage.value = event.language
            }
            is DubbingHomeUiEvent.ImportVideo -> {
                if (isImporting.value) return
                viewModelScope.launch {
                    isImporting.value = true
                    val res = dubbingRepository.createProjectFromVideo(
                        videoUriString = event.uriString,
                        title = event.displayTitle,
                        sourceLanguage = selectedLanguage.value,
                    )
                    isImporting.value = false
                    res.onSuccess { created ->
                        _effects.trySend(DubbingHomeEffect.OpenStudio(created.id))
                    }.onFailure { err ->
                        _effects.trySend(
                            DubbingHomeEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_import_err))
                        )
                    }
                }
            }
            is DubbingHomeUiEvent.DeleteProject -> {
                viewModelScope.launch {
                    dubbingRepository.deleteProject(event.projectId)
                        .onSuccess {
                            _effects.trySend(DubbingHomeEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_deleted)))
                        }
                        .onFailure { err ->
                            _effects.trySend(
                                DubbingHomeEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_delete_err))
                            )
                        }
                }
            }
        }
    }
}
