package com.nexo.transvideo.feature.dubbing.impl.workflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.transvideo.core.model.BuiltInWorkflowPresets
import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.ModelCategory
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.OnlineGeminiModelOption
import com.nexo.transvideo.core.model.OnlineKiloModelOption
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import com.nexo.transvideo.core.model.SavedWorkflowPreset
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TranslationStylePreset
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VoiceTuningParams
import com.nexo.transvideo.core.model.WorkflowOnlineProvider
import com.nexo.transvideo.core.model.WorkflowPresetConfig
import com.nexo.transvideo.core.model.WorkflowStageId
import com.nexo.transvideo.core.model.WorkflowTranslationMode
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.translate.GeminiModelCatalogGateway
import com.nexo.transvideo.core.translate.KiloModelCatalogGateway
import com.nexo.transvideo.core.translate.OkHttpKiloModelCatalogGateway
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class WorkflowPreflight(
    val stage1Ready: Boolean = false,
    val stage2Ready: Boolean = false,
    val stage3Ready: Boolean = false,
    val stage4Ready: Boolean = true,
    val missingItems: List<String> = emptyList(),
) {
    val isAllReady: Boolean
        get() = stage1Ready && stage2Ready && stage3Ready && stage4Ready
}

data class WorkflowSetupUiState(
    val projectId: String? = null,
    val activeStage: WorkflowStageId = WorkflowStageId.INPUT_SUBTITLE,
    val draft: WorkflowPresetConfig = WorkflowPresetConfig(),
    val activePresetId: String? = null,
    val builtInPresets: List<SavedWorkflowPreset> = BuiltInWorkflowPresets.all,
    val savedCustomPresets: List<SavedWorkflowPreset> = emptyList(),
    val readiness: ModelReadiness = ModelReadiness(
        vadReady = false,
        asrReady = false,
        translationReady = false,
        ttsReady = false,
    ),
    val installedTtsPackIds: Set<String> = emptySet(),
    val ocrModelInstalled: Boolean = false,
    val nanoClonedVoices: List<ClonedNanoVoiceInfo> = emptyList(),
    val hasGeminiApiKey: Boolean = false,
    val geminiApiKeyInput: String = "",
    val onlyFreeGeminiModels: Boolean = true,
    val cachedGeminiModels: List<OnlineGeminiModelOption> = emptyList(),
    val cachedKiloModels: List<OnlineKiloModelOption> = OkHttpKiloModelCatalogGateway.FALLBACK_MODELS,
    val isLoadingKiloModels: Boolean = false,
    val kiloError: String? = null,
    val isLoadingGeminiModels: Boolean = false,
    val geminiError: String? = null,
    val preflight: WorkflowPreflight = WorkflowPreflight(),
)

sealed interface WorkflowSetupUiEvent {
    data class SelectStage(val stage: WorkflowStageId) : WorkflowSetupUiEvent
    data class ApplyPreset(val preset: SavedWorkflowPreset) : WorkflowSetupUiEvent
    data class SaveCustomPreset(val name: String, val description: String = "") : WorkflowSetupUiEvent
    data class RenameCustomPreset(val presetId: String, val newName: String) : WorkflowSetupUiEvent
    data class DeleteCustomPreset(val presetId: String) : WorkflowSetupUiEvent

    // Stage 1
    data class SelectSourceLanguage(val language: SourceLanguage) : WorkflowSetupUiEvent
    data class SetEnableOcr(val enabled: Boolean) : WorkflowSetupUiEvent
    data class SetPauseAfterSubtitles(val enabled: Boolean) : WorkflowSetupUiEvent
    data class SetUseGpu(val enabled: Boolean) : WorkflowSetupUiEvent

    // Stage 2
    data class SelectTranslationMode(val mode: WorkflowTranslationMode) : WorkflowSetupUiEvent
    data class ToggleSmartAuto(val enabled: Boolean) : WorkflowSetupUiEvent
    data class SelectOnlineProvider(val provider: WorkflowOnlineProvider) : WorkflowSetupUiEvent
    data object LoadKiloModels : WorkflowSetupUiEvent
    data class SelectKiloModel(val modelId: String) : WorkflowSetupUiEvent
    data class UpdateGeminiApiKeyInput(val value: String) : WorkflowSetupUiEvent
    data object SaveAndLoadGeminiModels : WorkflowSetupUiEvent
    data class SelectGeminiModel(val modelId: String) : WorkflowSetupUiEvent
    data class SetOnlyFreeGeminiModels(val enabled: Boolean) : WorkflowSetupUiEvent
    data class SelectStylePreset(val preset: TranslationStylePreset) : WorkflowSetupUiEvent
    data class UpdateCustomStyleInstruction(val instruction: String) : WorkflowSetupUiEvent
    data class SetFallbackToOffline(val enabled: Boolean) : WorkflowSetupUiEvent

    // Stage 3
    data class SelectTtsEngine(val engine: TtsEngineKind) : WorkflowSetupUiEvent
    data class SelectTtsVoice(
        val engine: TtsEngineKind,
        val packId: String,
        val speakerId: Int,
        val voiceKey: String,
    ) : WorkflowSetupUiEvent
    data class UpdateVoiceTuning(val tuning: VoiceTuningParams) : WorkflowSetupUiEvent
    data class SetMaxSpeedCap(val speedCap: Float) : WorkflowSetupUiEvent
    data class SetDubVolume(val volume: Float) : WorkflowSetupUiEvent
    data class SetOriginalVolume(val volume: Float) : WorkflowSetupUiEvent
    data class SetAutoDucking(val enabled: Boolean) : WorkflowSetupUiEvent

    // Stage 4
    data class SetExportSrt(val enabled: Boolean) : WorkflowSetupUiEvent
    data class SetExportSrtBilingual(val enabled: Boolean) : WorkflowSetupUiEvent

    // Actions
    data object SaveAsDefault : WorkflowSetupUiEvent
    data object ApplyAndFinish : WorkflowSetupUiEvent
}

sealed interface WorkflowSetupEffect {
    data class ShowMessage(val message: String) : WorkflowSetupEffect
    data object CloseScreen : WorkflowSetupEffect
}

private data class LocalWorkflowState(
    val activeStage: WorkflowStageId = WorkflowStageId.INPUT_SUBTITLE,
    val draft: WorkflowPresetConfig = WorkflowPresetConfig(),
    val activePresetId: String? = null,
    val geminiApiKeyInput: String = "",
    val isLoadingKiloModels: Boolean = false,
    val kiloError: String? = null,
    val isLoadingGeminiModels: Boolean = false,
    val geminiError: String? = null,
)

class WorkflowSetupViewModel(
    private val projectId: String? = null,
    private val settingsRepository: SettingsRepository,
    private val modelCatalogRepository: ModelCatalogRepository,
    private val dubbingRepository: DubbingRepository? = null,
    private val kiloModelCatalogGateway: KiloModelCatalogGateway? = null,
    private val geminiModelCatalogGateway: GeminiModelCatalogGateway? = null,
) : ViewModel() {

    private val initialSettings = settingsRepository.settings.value
    private val localFlow = MutableStateFlow(
        LocalWorkflowState(
            draft = WorkflowPresetConfig.from(
                sourceLanguage = initialSettings.defaultSourceLanguage,
                audioConfig = initialSettings.defaultAudioConfig,
                onlineTranslation = initialSettings.onlineTranslation,
            ),
            activePresetId = initialSettings.activeWorkflowPresetId,
        )
    )

    private val _effects = Channel<WorkflowSetupEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            val savedKey = runCatching { settingsRepository.getGeminiApiKey() }.getOrDefault("")
            if (savedKey.isNotBlank()) {
                localFlow.update { cur ->
                    if (cur.geminiApiKeyInput.isBlank()) cur.copy(geminiApiKeyInput = savedKey) else cur
                }
            }
            if (!projectId.isNullOrBlank() && dubbingRepository != null) {
                val proj = runCatching { dubbingRepository.observeProject(projectId).firstOrNull() }.getOrNull()
                if (proj != null) {
                    val online = settingsRepository.settings.value.onlineTranslation
                    localFlow.update { cur ->
                        cur.copy(
                            draft = WorkflowPresetConfig.from(
                                sourceLanguage = proj.sourceLanguage,
                                audioConfig = proj.audioConfig,
                                onlineTranslation = online,
                            )
                        )
                    }
                }
            }
            runCatching { dubbingRepository?.refreshNanoClonedVoices() }
        }
        loadKiloModels(force = false)
    }

    val uiState: StateFlow<WorkflowSetupUiState> = combine(
        localFlow,
        settingsRepository.settings,
        modelCatalogRepository.readiness,
        modelCatalogRepository.modelPacks,
        dubbingRepository?.nanoClonedVoices ?: MutableStateFlow(emptyList()),
    ) { local, appSettings, readiness, packs, nanoClones ->
        val installedTts = packs
            .filter { it.category == ModelCategory.TTS && it.installState == ModelInstallState.INSTALLED }
            .map { it.id }
            .toSet()
        val ocrInstalled = packs.any {
            it.category == ModelCategory.OCR && it.installState == ModelInstallState.INSTALLED
        }
        val kiloModels = appSettings.onlineTranslation.cachedKiloModels
            .ifEmpty { OkHttpKiloModelCatalogGateway.FALLBACK_MODELS }
        val preflight = evaluatePreflight(
            draft = local.draft,
            readiness = readiness,
            installedTtsPackIds = installedTts,
            ocrInstalled = ocrInstalled,
            hasGeminiApiKey = appSettings.hasGeminiApiKey || local.geminiApiKeyInput.isNotBlank(),
        )
        WorkflowSetupUiState(
            projectId = projectId,
            activeStage = local.activeStage,
            draft = local.draft,
            activePresetId = local.activePresetId,
            builtInPresets = BuiltInWorkflowPresets.all,
            savedCustomPresets = appSettings.savedWorkflowPresets,
            readiness = readiness,
            installedTtsPackIds = installedTts,
            ocrModelInstalled = ocrInstalled,
            nanoClonedVoices = nanoClones,
            hasGeminiApiKey = appSettings.hasGeminiApiKey,
            geminiApiKeyInput = local.geminiApiKeyInput,
            onlyFreeGeminiModels = appSettings.onlineTranslation.onlyFreeModels,
            cachedGeminiModels = appSettings.onlineTranslation.cachedGeminiModels,
            cachedKiloModels = kiloModels,
            isLoadingKiloModels = local.isLoadingKiloModels,
            kiloError = local.kiloError,
            isLoadingGeminiModels = local.isLoadingGeminiModels,
            geminiError = local.geminiError,
            preflight = preflight,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = WorkflowSetupUiState(
            projectId = projectId,
            draft = localFlow.value.draft,
            activePresetId = localFlow.value.activePresetId,
        ),
    )

    fun onEvent(event: WorkflowSetupUiEvent) {
        when (event) {
            is WorkflowSetupUiEvent.SelectStage -> {
                localFlow.update { it.copy(activeStage = event.stage) }
            }
            is WorkflowSetupUiEvent.ApplyPreset -> {
                localFlow.update {
                    it.copy(
                        draft = event.preset.config,
                        activePresetId = event.preset.id,
                    )
                }
                _effects.trySend(WorkflowSetupEffect.ShowMessage("Đã chọn preset \"${event.preset.name}\"."))
            }
            is WorkflowSetupUiEvent.SaveCustomPreset -> viewModelScope.launch {
                val trimmed = event.name.trim()
                if (trimmed.isEmpty()) {
                    _effects.trySend(WorkflowSetupEffect.ShowMessage("Vui lòng nhập tên cho preset quy trình."))
                    return@launch
                }
                val preset = SavedWorkflowPreset(
                    id = "custom_${UUID.randomUUID().toString().take(8)}",
                    name = trimmed,
                    description = event.description.trim(),
                    config = localFlow.value.draft,
                    isBuiltIn = false,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                settingsRepository.saveWorkflowPreset(preset)
                localFlow.update { it.copy(activePresetId = preset.id) }
                _effects.trySend(WorkflowSetupEffect.ShowMessage("Đã lưu preset quy trình \"${preset.name}\"."))
            }
            is WorkflowSetupUiEvent.RenameCustomPreset -> viewModelScope.launch {
                val trimmed = event.newName.trim()
                if (trimmed.isEmpty()) return@launch
                settingsRepository.renameWorkflowPreset(event.presetId, trimmed)
                _effects.trySend(WorkflowSetupEffect.ShowMessage("Đã đổi tên preset thành \"$trimmed\"."))
            }
            is WorkflowSetupUiEvent.DeleteCustomPreset -> viewModelScope.launch {
                settingsRepository.deleteWorkflowPreset(event.presetId)
                localFlow.update { cur ->
                    if (cur.activePresetId == event.presetId) cur.copy(activePresetId = null) else cur
                }
                _effects.trySend(WorkflowSetupEffect.ShowMessage("Đã xóa preset quy trình."))
            }

            // Stage 1
            is WorkflowSetupUiEvent.SelectSourceLanguage -> updateDraft {
                copy(sourceLanguage = event.language)
            }
            is WorkflowSetupUiEvent.SetEnableOcr -> updateDraft {
                copy(enableHardcodedSubtitleOcr = event.enabled)
            }
            is WorkflowSetupUiEvent.SetPauseAfterSubtitles -> updateDraft {
                copy(pauseAfterSubtitles = event.enabled)
            }
            is WorkflowSetupUiEvent.SetUseGpu -> updateDraft {
                copy(useGpuIfAvailable = event.enabled)
            }

            // Stage 2
            is WorkflowSetupUiEvent.SelectTranslationMode -> updateDraft {
                copy(translationMode = event.mode)
            }
            is WorkflowSetupUiEvent.ToggleSmartAuto -> updateDraft {
                copy(
                    translationMode = if (event.enabled) {
                        WorkflowTranslationMode.AUTO_SMART
                    } else {
                        WorkflowTranslationMode.ONLINE
                    }
                )
            }
            is WorkflowSetupUiEvent.SelectOnlineProvider -> updateDraft {
                copy(
                    translationMode = WorkflowTranslationMode.ONLINE,
                    onlineProvider = event.provider,
                )
            }
            WorkflowSetupUiEvent.LoadKiloModels -> loadKiloModels(force = true)
            is WorkflowSetupUiEvent.SelectKiloModel -> {
                updateDraft { copy(kiloModelId = event.modelId) }
                viewModelScope.launch { settingsRepository.setKiloModelId(event.modelId) }
            }
            is WorkflowSetupUiEvent.UpdateGeminiApiKeyInput -> {
                localFlow.update { it.copy(geminiApiKeyInput = event.value, geminiError = null) }
            }
            WorkflowSetupUiEvent.SaveAndLoadGeminiModels -> saveAndLoadGeminiModels()
            is WorkflowSetupUiEvent.SelectGeminiModel -> {
                updateDraft { copy(geminiModelId = event.modelId) }
                viewModelScope.launch { settingsRepository.setGeminiModelId(event.modelId) }
            }
            is WorkflowSetupUiEvent.SetOnlyFreeGeminiModels -> viewModelScope.launch {
                settingsRepository.setOnlyFreeGeminiModels(event.enabled)
            }
            is WorkflowSetupUiEvent.SelectStylePreset -> updateDraft {
                copy(stylePreset = event.preset)
            }
            is WorkflowSetupUiEvent.UpdateCustomStyleInstruction -> updateDraft {
                copy(customStyleInstruction = event.instruction)
            }
            is WorkflowSetupUiEvent.SetFallbackToOffline -> updateDraft {
                copy(fallbackToOfflineOnError = event.enabled)
            }

            // Stage 3
            is WorkflowSetupUiEvent.SelectTtsEngine -> updateDraft {
                val defaultPack = TtsVoiceCatalog.defaultPackForEngine(event.engine)
                val firstVoice = TtsVoiceCatalog.voicesForPack(defaultPack, uiState.value.nanoClonedVoices).firstOrNull()
                copy(
                    ttsEngineKind = event.engine,
                    ttsPackId = defaultPack,
                    speakerId = firstVoice?.speakerId ?: 0,
                    voiceKey = firstVoice?.voiceKey,
                )
            }
            is WorkflowSetupUiEvent.SelectTtsVoice -> updateDraft {
                copy(
                    ttsEngineKind = event.engine,
                    ttsPackId = event.packId,
                    speakerId = event.speakerId,
                    voiceKey = event.voiceKey,
                )
            }
            is WorkflowSetupUiEvent.UpdateVoiceTuning -> updateDraft {
                copy(voiceTuning = event.tuning)
            }
            is WorkflowSetupUiEvent.SetMaxSpeedCap -> updateDraft {
                copy(maxSpeedCap = event.speedCap.coerceIn(1.1f, 1.6f))
            }
            is WorkflowSetupUiEvent.SetDubVolume -> updateDraft {
                copy(dubVolume = event.volume.coerceIn(0f, 1.5f))
            }
            is WorkflowSetupUiEvent.SetOriginalVolume -> updateDraft {
                copy(originalVolume = event.volume.coerceIn(0f, 1f))
            }
            is WorkflowSetupUiEvent.SetAutoDucking -> updateDraft {
                copy(autoDucking = event.enabled)
            }

            // Stage 4
            is WorkflowSetupUiEvent.SetExportSrt -> updateDraft {
                copy(exportSrt = event.enabled)
            }
            is WorkflowSetupUiEvent.SetExportSrtBilingual -> updateDraft {
                copy(exportSrtBilingual = event.enabled)
            }

            WorkflowSetupUiEvent.SaveAsDefault -> viewModelScope.launch {
                val cur = localFlow.value
                val trimmedKey = cur.geminiApiKeyInput.trim()
                if (trimmedKey.isNotEmpty() && !settingsRepository.settings.value.hasGeminiApiKey) {
                    settingsRepository.setGeminiApiKey(trimmedKey)
                }
                settingsRepository.applyWorkflowPreset(cur.draft, cur.activePresetId)
                _effects.trySend(WorkflowSetupEffect.ShowMessage("Đã lưu làm quy trình mặc định."))
            }

            WorkflowSetupUiEvent.ApplyAndFinish -> viewModelScope.launch {
                val cur = localFlow.value
                val trimmedKey = cur.geminiApiKeyInput.trim()
                if (trimmedKey.isNotEmpty()) {
                    settingsRepository.setGeminiApiKey(trimmedKey)
                }
                settingsRepository.applyWorkflowPreset(cur.draft, cur.activePresetId)
                if (!projectId.isNullOrBlank() && dubbingRepository != null) {
                    val existing = runCatching { dubbingRepository.observeProject(projectId).firstOrNull() }.getOrNull()
                    val mergedAudio = cur.draft.toAudioConfig(existing?.audioConfig ?: com.nexo.transvideo.core.model.DubbingAudioConfig())
                    dubbingRepository.updateAudioConfig(projectId, mergedAudio)
                }
                _effects.trySend(
                    WorkflowSetupEffect.ShowMessage(
                        if (projectId.isNullOrBlank()) "Đã áp dụng quy trình mặc định."
                        else "Đã áp dụng quy trình cho dự án hiện tại."
                    )
                )
                _effects.trySend(WorkflowSetupEffect.CloseScreen)
            }
        }
    }

    private fun updateDraft(transform: WorkflowPresetConfig.() -> WorkflowPresetConfig) {
        localFlow.update { cur ->
            cur.copy(
                draft = cur.draft.transform(),
                activePresetId = null,
            )
        }
    }

    private fun loadKiloModels(force: Boolean) {
        if (localFlow.value.isLoadingKiloModels) return
        val gateway = kiloModelCatalogGateway ?: return
        viewModelScope.launch {
            val online = settingsRepository.settings.value.onlineTranslation
            if (force) {
                localFlow.update { it.copy(isLoadingKiloModels = true, kiloError = null) }
            }
            val result = gateway.fetchFreeModelsIfStale(
                cachedModels = online.cachedKiloModels,
                catalogSource = online.kiloCatalogSource,
                updatedAtEpochMs = online.kiloCatalogUpdatedAtEpochMs,
                forceRefresh = force,
            )
            if (result == null) {
                if (force) {
                    localFlow.update { it.copy(isLoadingKiloModels = false) }
                }
                return@launch
            }
            result
                .onSuccess { models ->
                    settingsRepository.setCachedKiloModels(models, OnlineTranslationConfig.KILO_CATALOG_SOURCE)
                    val curModel = localFlow.value.draft.kiloModelId
                    val nextModel = OkHttpKiloModelCatalogGateway.sanitizeKiloModelId(
                        selectedModelId = curModel,
                        cachedModels = models,
                        catalogSource = OnlineTranslationConfig.KILO_CATALOG_SOURCE,
                    )
                    if (nextModel != curModel || settingsRepository.settings.value.onlineTranslation.kiloModelId != nextModel) {
                        settingsRepository.setKiloModelId(nextModel)
                    }
                    localFlow.update { cur ->
                        cur.copy(
                            isLoadingKiloModels = false,
                            kiloError = null,
                            draft = cur.draft.copy(kiloModelId = nextModel),
                        )
                    }
                    if (force) {
                        _effects.trySend(WorkflowSetupEffect.ShowMessage("Đã tải ${models.size} model Kilo Free."))
                    }
                }
                .onFailure { err ->
                    val msg = err.message ?: "Không thể tải danh sách model Kilo Free."
                    localFlow.update {
                        it.copy(
                            isLoadingKiloModels = false,
                            kiloError = if (force) msg else it.kiloError,
                        )
                    }
                }
        }
    }

    private fun saveAndLoadGeminiModels() {
        if (localFlow.value.isLoadingGeminiModels) return
        val key = localFlow.value.geminiApiKeyInput.trim()
        if (key.isEmpty()) {
            localFlow.update { it.copy(geminiError = "Vui lòng nhập Gemini API Key.") }
            return
        }
        viewModelScope.launch {
            localFlow.update { it.copy(isLoadingGeminiModels = true, geminiError = null) }
            settingsRepository.setGeminiApiKey(key)
            val gateway = geminiModelCatalogGateway
            if (gateway == null) {
                localFlow.update { it.copy(isLoadingGeminiModels = false) }
                _effects.trySend(WorkflowSetupEffect.ShowMessage("Đã lưu Gemini API Key."))
                return@launch
            }
            val freeOnly = settingsRepository.settings.value.onlineTranslation.onlyFreeModels
            gateway.fetchAvailableModels(apiKey = key, freeOnly = freeOnly)
                .onSuccess { models ->
                    settingsRepository.setCachedGeminiModels(models)
                    val curModel = localFlow.value.draft.geminiModelId
                    val nextModel = if (models.any { it.modelId == curModel }) {
                        curModel
                    } else {
                        models.firstOrNull()?.modelId ?: OnlineTranslationConfig.DEFAULT_GEMINI_MODEL_ID
                    }
                    settingsRepository.setGeminiModelId(nextModel)
                    localFlow.update { cur ->
                        cur.copy(
                            isLoadingGeminiModels = false,
                            geminiError = null,
                            draft = cur.draft.copy(geminiModelId = nextModel),
                        )
                    }
                    _effects.trySend(WorkflowSetupEffect.ShowMessage("Đã tải ${models.size} model Gemini khả dụng."))
                }
                .onFailure { err ->
                    val msg = err.message ?: "Không thể tải danh sách model Gemini."
                    localFlow.update { it.copy(isLoadingGeminiModels = false, geminiError = msg) }
                }
        }
    }

    companion object {
        internal fun evaluatePreflight(
            draft: WorkflowPresetConfig,
            readiness: ModelReadiness,
            installedTtsPackIds: Set<String>,
            ocrInstalled: Boolean,
            hasGeminiApiKey: Boolean,
        ): WorkflowPreflight {
            val missing = mutableListOf<String>()
            val stage1Ready = readiness.vadReady &&
                readiness.asrReady &&
                (!draft.enableHardcodedSubtitleOcr || ocrInstalled)
            if (!readiness.vadReady) missing += "VAD"
            if (!readiness.asrReady) missing += "ASR"
            if (draft.enableHardcodedSubtitleOcr && !ocrInstalled) missing += "PaddleOCR v4"

            val stage2Ready = when (draft.translationMode) {
                WorkflowTranslationMode.OFFLINE -> {
                    if (!readiness.translationReady) missing += "LLM Offline"
                    readiness.translationReady
                }
                WorkflowTranslationMode.ONLINE -> when (draft.onlineProvider) {
                    WorkflowOnlineProvider.KILO_FREE -> true
                    WorkflowOnlineProvider.GEMINI_API -> {
                        if (!hasGeminiApiKey) missing += "Gemini API Key"
                        hasGeminiApiKey
                    }
                }
                WorkflowTranslationMode.AUTO_SMART -> true // Kilo Free keyless is always available as smart route
            }

            val selectedPack = draft.ttsPackId?.takeIf { it.isNotBlank() }
                ?: TtsVoiceCatalog.defaultPackForEngine(draft.ttsEngineKind)
            val stage3Ready = if (installedTtsPackIds.isNotEmpty()) {
                selectedPack in installedTtsPackIds || installedTtsPackIds.any {
                    TtsVoiceCatalog.engineForPack(it) == draft.ttsEngineKind
                }
            } else {
                readiness.ttsReady
            }
            if (!stage3Ready) {
                missing += "TTS (${TtsVoiceCatalog.shortPackLabel(selectedPack).substringBefore(" (")})"
            }

            return WorkflowPreflight(
                stage1Ready = stage1Ready,
                stage2Ready = stage2Ready,
                stage3Ready = stage3Ready,
                stage4Ready = true,
                missingItems = missing,
            )
        }
    }
}
