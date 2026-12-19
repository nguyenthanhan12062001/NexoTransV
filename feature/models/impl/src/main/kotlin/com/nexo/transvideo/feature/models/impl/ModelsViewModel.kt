package com.nexo.transvideo.feature.models.impl

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelCategory
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ModelsUiState(
    val selectedCategory: ModelCategory = ModelCategory.ASR,
    val packs: List<ModelPack> = emptyList(),
    val filteredPacks: List<ModelPack> = emptyList(),
    val readiness: ModelReadiness = ModelReadiness(false, false, false, false),
    val hardware: HardwareCapability = HardwareCapability(),
)

sealed interface ModelsUiEvent {
    data class SelectCategory(val category: ModelCategory) : ModelsUiEvent
    data class DownloadPack(val packId: String) : ModelsUiEvent
    data class CancelDownload(val packId: String) : ModelsUiEvent
    data class DeletePack(val packId: String) : ModelsUiEvent
    data class ImportLocalFiles(val packId: String, val uriStrings: List<String>) : ModelsUiEvent
    data object Refresh : ModelsUiEvent
}

sealed interface ModelsEffect {
    data class ShowResourceMessage(@StringRes val resId: Int) : ModelsEffect
    data class ShowMessage(val message: String) : ModelsEffect
}

class ModelsViewModel(
    private val repository: ModelCatalogRepository,
) : ViewModel() {

    private val selectedCategory = MutableStateFlow(ModelCategory.ASR)
    private val _effects = Channel<ModelsEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    val uiState: StateFlow<ModelsUiState> = combine(
        selectedCategory,
        repository.modelPacks,
        repository.readiness,
        repository.hardwareCapability,
    ) { category, packs, readiness, hardware ->
        ModelsUiState(
            selectedCategory = category,
            packs = packs,
            filteredPacks = packs.filter { it.category == category },
            readiness = readiness,
            hardware = hardware,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ModelsUiState(),
    )

    init {
        onEvent(ModelsUiEvent.Refresh)
    }

    fun onEvent(event: ModelsUiEvent) {
        when (event) {
            is ModelsUiEvent.SelectCategory -> {
                selectedCategory.value = event.category
            }
            is ModelsUiEvent.DownloadPack -> {
                viewModelScope.launch {
                    val res = repository.downloadPack(event.packId)
                    res.onFailure { err ->
                        val msg = err.message
                        if (!msg.isNullOrBlank()) {
                            _effects.trySend(ModelsEffect.ShowMessage(msg))
                        } else {
                            _effects.trySend(ModelsEffect.ShowResourceMessage(R.string.models_msg_download_err))
                        }
                    }
                    res.onSuccess {
                        _effects.trySend(ModelsEffect.ShowResourceMessage(R.string.models_msg_install_ok))
                    }
                }
            }
            is ModelsUiEvent.CancelDownload -> {
                repository.cancelDownload(event.packId)
            }
            is ModelsUiEvent.DeletePack -> {
                viewModelScope.launch {
                    repository.deletePack(event.packId)
                    _effects.trySend(ModelsEffect.ShowResourceMessage(R.string.models_msg_delete_ok))
                }
            }
            is ModelsUiEvent.ImportLocalFiles -> {
                viewModelScope.launch {
                    val res = repository.importLocalFiles(event.packId, event.uriStrings)
                    res.onSuccess {
                        _effects.trySend(ModelsEffect.ShowResourceMessage(R.string.models_msg_import_ok))
                    }
                    res.onFailure { err ->
                        val msg = err.message
                        if (!msg.isNullOrBlank()) {
                            _effects.trySend(ModelsEffect.ShowMessage(msg))
                        } else {
                            _effects.trySend(ModelsEffect.ShowResourceMessage(R.string.models_msg_import_err))
                        }
                    }
                }
            }
            ModelsUiEvent.Refresh -> {
                viewModelScope.launch {
                    repository.refreshState()
                    repository.probeHardware()
                }
            }
        }
    }
}
