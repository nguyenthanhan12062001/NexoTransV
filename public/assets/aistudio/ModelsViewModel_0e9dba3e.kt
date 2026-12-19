package com.nexo.tts.feature.models

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.tts.core.data.ModelInstallState
import com.nexo.tts.core.data.ModelRepository
import com.nexo.tts.core.data.SettingsRepository
import com.nexo.tts.core.model.EngineType
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ModelsUiState(
  val models: List<ModelInstallState> = emptyList(),
  val cloningSamples: List<File> = emptyList(),
  val activeCloningPath: String? = null,
  val statusMessage: String? = null,
)

class ModelsViewModel(
  private val modelRepository: ModelRepository,
  private val settingsRepository: SettingsRepository,
) : ViewModel() {

  private val cloningFlow = MutableStateFlow(modelRepository.listVoiceCloningSamples())
  private val messageFlow = MutableStateFlow<String?>(null)

  val uiState: StateFlow<ModelsUiState> = combine(
    modelRepository.observeModels(),
    settingsRepository.settings,
    cloningFlow,
    messageFlow,
  ) { models, settings, samples, msg ->
    ModelsUiState(
      models = models,
      cloningSamples = samples,
      activeCloningPath = settings.synthesisParams.referenceAudioPath,
      statusMessage = msg,
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ModelsUiState())

  fun downloadModel(modelId: String) {
    modelRepository.enqueueDownload(modelId)
  }

  fun cancelDownload(modelId: String) {
    modelRepository.cancelDownload(modelId)
  }

  fun deleteModel(modelId: String) {
    viewModelScope.launch { modelRepository.deleteModel(modelId) }
  }

  fun importLocalFiles(modelId: String, uris: List<Uri>) {
    if (uris.isEmpty()) return
    viewModelScope.launch {
      modelRepository.importLocalModelFiles(modelId, uris)
        .onSuccess { count -> messageFlow.value = "Imported $count model file(s)." }
        .onFailure { err -> messageFlow.value = err.message ?: "Import failed." }
    }
  }

  fun importCloningSample(uri: Uri) {
    viewModelScope.launch {
      modelRepository.importVoiceCloningSample(uri)
        .onSuccess { file ->
          cloningFlow.value = modelRepository.listVoiceCloningSamples()
          selectCloningSample(file.absolutePath)
        }
        .onFailure { err -> messageFlow.value = err.message ?: "Could not import WAV sample." }
    }
  }

  fun selectCloningSample(path: String?) {
    viewModelScope.launch {
      val current = settingsRepository.settings.first().synthesisParams
      settingsRepository.setSynthesisParams(current.copy(referenceAudioPath = path))
    }
  }

  fun clearMessage() {
    messageFlow.value = null
  }
}

fun EngineType.groupRank(): Int = when (this) {
  EngineType.PIPER -> 0
  EngineType.KOKORO -> 1
  EngineType.VIENEU_NANO, EngineType.VIENEU_TURBO, EngineType.VIENEU_TURBO_ONNX -> 2
  EngineType.ONLINE -> 3
}
