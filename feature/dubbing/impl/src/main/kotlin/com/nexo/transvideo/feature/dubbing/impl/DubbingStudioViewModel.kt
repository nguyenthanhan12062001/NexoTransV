package com.nexo.transvideo.feature.dubbing.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.transvideo.core.common.DictionaryJsonCodec
import com.nexo.transvideo.core.common.ImportedDictionary
import com.nexo.transvideo.core.common.SrtExporter
import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.SubtitleLane
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VoiceTuningParams
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.speech.TtsVoiceOption
import com.nexo.transvideo.core.translate.KiloApiException
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.settings.api.AppSettings
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class InspectorTab {
    SELECTED_DETAIL,
    ALL_SEGMENTS,
}

enum class StudioSheetTab {
    VOICES_DICT,
    AUDIO_AI,
    SUBTITLES_EXPORT,
}

enum class PreviewAudioMode {
    DUBBED_IF_AVAILABLE,
    ORIGINAL_ONLY,
}

sealed interface StudioCompletionSummary {
    data class Phase1Summary(
        val totalSegments: Int,
        val speakerCount: Int,
        val reviewCount: Int,
        val firstReviewSegmentId: String?,
    ) : StudioCompletionSummary

    data class Phase2Summary(
        val activeCount: Int,
        val fitCount: Int,
        val tightOrOverflowCount: Int,
    ) : StudioCompletionSummary
}

enum class QuotaRetryOrigin {
    PHASE1_ANALYZE,
    RETRANSLATE_SELECTED,
}

data class TranslationQuotaNotice(
    val message: String,
    val retryAfterSeconds: Long? = null,
    val origin: QuotaRetryOrigin,
    val isQuotaExhausted: Boolean = true,
)

data class DubbingStudioUiState(
    val project: DubbingProject? = null,
    val progress: PipelineProgress? = null,
    val isProgressMinimized: Boolean = false,
    val completionSummary: StudioCompletionSummary? = null,
    val quotaNotice: TranslationQuotaNotice? = null,
    val waveform: List<Float> = emptyList(),
    val readiness: ModelReadiness = ModelReadiness(false, false, false, false),
    val installedTtsPackIds: Set<String> = emptySet(),
    val favoriteVoiceIds: Set<String> = emptySet(),
    val nanoClonedVoices: List<ClonedNanoVoiceInfo> = emptyList(),
    val isCloningNanoVoice: Boolean = false,
    val ocrModelInstalled: Boolean = false,
    val pronunciationDict: List<PronunciationDictEntry> = emptyList(),
    val playheadMs: Long = 0L,
    val isPlaying: Boolean = false,
    val previewMode: PreviewAudioMode = PreviewAudioMode.DUBBED_IF_AVAILABLE,
    val liveDubOverlayEnabled: Boolean = false,
    val pxPerSec: Float = 56f,
    val selectedSegmentId: String? = null,
    val selectedSegmentIdsForRetranslate: Set<String> = emptySet(),
    val activeTranslationProvider: TranslationProvider = TranslationProvider.OFFLINE_LLAMA,
    val hasGeminiApiKey: Boolean = false,
    val editingSegmentId: String? = null,
    val activeSheet: StudioSheetTab? = null,
    val isRailCollapsed: Boolean = false,
    val inspectorTab: InspectorTab = InspectorTab.SELECTED_DETAIL,
    val isAuditioning: Boolean = false,
    val previewingKey: String? = null,
    val isSavingSegmentEdit: Boolean = false,
    val isSubtitleLaneVisible: Boolean = true,
    val thumbnails: Map<Long, String> = emptyMap(),
) {
    val isMultiSelectMode: Boolean get() = selectedSegmentIdsForRetranslate.isNotEmpty()
    val isAudioSettingsOpen: Boolean get() = activeSheet == StudioSheetTab.AUDIO_AI
    val isSpeakerGlossaryOpen: Boolean get() = activeSheet == StudioSheetTab.VOICES_DICT
    val isSubtitlesExportOpen: Boolean get() = activeSheet == StudioSheetTab.SUBTITLES_EXPORT

    val activePlayheadSegment: DubSegment?
        get() {
            val segs = project?.segments.orEmpty().ifEmpty { project?.importedSegments.orEmpty() }
            return segs.firstOrNull { it.id == selectedSegmentId }
                ?: segs.firstOrNull { playheadMs in it.startMs..it.endMs }
                ?: segs.firstOrNull()
        }

    val editingSegment: DubSegment?
        get() = project?.segments?.firstOrNull { it.id == editingSegmentId }

    val subtitleAtPlayhead: DubSegment?
        get() {
            val importedMatch = project?.importedSegments?.firstOrNull {
                !it.isMuted && playheadMs in it.startMs..it.endMs
            }
            if (importedMatch != null) return importedMatch
            return project?.segments?.firstOrNull {
                !it.isMuted && playheadMs in it.startMs..it.endMs
            }
        }

    val hasSynthesizedClips: Boolean
        get() = project?.segments?.any { !it.isMuted && !it.synthesizedAudioPath.isNullOrBlank() } == true
}

sealed interface DubbingStudioUiEvent {
    data object StartPhase1Analyze : DubbingStudioUiEvent
    data object StartPhase2DubAndExport : DubbingStudioUiEvent
    data object CancelPipeline : DubbingStudioUiEvent
    data class SelectSegment(val segmentId: String, val seekToSegment: Boolean = true) : DubbingStudioUiEvent
    data class OpenEditSegment(val segmentId: String) : DubbingStudioUiEvent
    data object DismissEditSegment : DubbingStudioUiEvent
    data class SaveSegmentEdit(
        val segmentId: String,
        val translatedText: String,
        val isMuted: Boolean,
        val closeEditSheet: Boolean = true,
    ) : DubbingStudioUiEvent
    data class UpdateSegmentSpeaker(val segmentId: String, val speakerLabel: String) : DubbingStudioUiEvent
    data class ToggleMuteSegment(val segment: DubSegment) : DubbingStudioUiEvent
    data class MergeSegmentWithNext(val segmentId: String) : DubbingStudioUiEvent
    data class AuditionSegmentTts(val segmentId: String) : DubbingStudioUiEvent
    data class OpenSheetTab(val tab: StudioSheetTab?) : DubbingStudioUiEvent
    data class SetAudioSettingsOpen(val open: Boolean) : DubbingStudioUiEvent
    data class SetSpeakerGlossaryOpen(val open: Boolean) : DubbingStudioUiEvent
    data object ToggleRailCollapsed : DubbingStudioUiEvent
    data class SaveSpeakerProfile(val profile: SpeakerVoiceProfile) : DubbingStudioUiEvent
    data class SaveGlossary(val entries: List<DubbingGlossaryEntry>) : DubbingStudioUiEvent
    data class SavePronunciationDict(val entries: List<PronunciationDictEntry>) : DubbingStudioUiEvent
    data class ImportDictionaryJson(val rawJson: String, val merge: Boolean) : DubbingStudioUiEvent
    data class SelectDefaultVoice(
        val packId: String,
        val engineKind: TtsEngineKind,
        val speakerId: Int,
        val voiceKey: String,
    ) : DubbingStudioUiEvent
    data class ToggleFavoriteVoice(val voiceId: String) : DubbingStudioUiEvent
    data class CloneNanoVoice(
        val audioFilePath: String,
        val name: String,
        val gender: String = "Đa dạng",
        val selectAsDefault: Boolean = true,
    ) : DubbingStudioUiEvent
    data class RenameNanoClonedVoice(
        val voiceId: String,
        val newName: String,
    ) : DubbingStudioUiEvent
    data class DeleteNanoClonedVoice(
        val voiceId: String,
    ) : DubbingStudioUiEvent
    data class UpdateVoiceTuning(val tuning: VoiceTuningParams) : DubbingStudioUiEvent
    data class PreviewVoiceTts(
        val voice: TtsVoiceOption,
        val sampleText: String,
        val tuning: VoiceTuningParams,
    ) : DubbingStudioUiEvent
    data class PreviewPronunciationTts(
        val entry: PronunciationDictEntry,
        val tuning: VoiceTuningParams,
    ) : DubbingStudioUiEvent
    data class UpdateAudioConfig(val config: DubbingAudioConfig, val closeSheet: Boolean = true) : DubbingStudioUiEvent
    data class SelectInspectorTab(val tab: InspectorTab) : DubbingStudioUiEvent
    data class ScrubTo(val positionMs: Long) : DubbingStudioUiEvent
    data class UpdatePlayheadFromPlayer(val positionMs: Long) : DubbingStudioUiEvent
    data class SetPlaying(val playing: Boolean) : DubbingStudioUiEvent
    data object TogglePlayPause : DubbingStudioUiEvent
    data class SeekRelative(val deltaMs: Long) : DubbingStudioUiEvent
    data object TogglePreviewAudioMode : DubbingStudioUiEvent
    data object ToggleLiveDubOverlay : DubbingStudioUiEvent
    data class ChangeZoom(val factor: Float) : DubbingStudioUiEvent
    data object ExportToGallery : DubbingStudioUiEvent
    data class ExportSrtToDevice(val bilingual: Boolean? = null) : DubbingStudioUiEvent
    data object ExportSourceSrtToDevice : DubbingStudioUiEvent
    data class ImportSubtitlesSrt(val srtContent: String) : DubbingStudioUiEvent
    data class ClearSubtitleLane(val lane: SubtitleLane) : DubbingStudioUiEvent
    data object ContinueFromSubtitles : DubbingStudioUiEvent
    data class ToggleAutoTranslate(val enabled: Boolean) : DubbingStudioUiEvent
    data object ShareOutputVideo : DubbingStudioUiEvent
    data object ShareSrtSubtitle : DubbingStudioUiEvent
    data object ToggleProgressMinimized : DubbingStudioUiEvent
    data object DismissCompletionSummary : DubbingStudioUiEvent
    data object JumpToFirstReviewSegment : DubbingStudioUiEvent
    data object PreviewDubbedNow : DubbingStudioUiEvent
    data object ToggleSubtitleLane : DubbingStudioUiEvent
    data class SetSegmentSpeed(val segmentId: String, val speed: Float?) : DubbingStudioUiEvent
    data class ToggleSegmentMultiSelect(val segmentId: String) : DubbingStudioUiEvent
    data object SelectReviewSegmentsForRetranslate : DubbingStudioUiEvent
    data object SelectAllSegmentsForRetranslate : DubbingStudioUiEvent
    data object ClearSegmentMultiSelect : DubbingStudioUiEvent
    data class RetranslateSelectedSegments(
        val providerOverride: TranslationProvider? = null,
        val customInstruction: String? = null,
    ) : DubbingStudioUiEvent
    data object DismissQuotaNotice : DubbingStudioUiEvent
    data object RetryAfterQuotaNotice : DubbingStudioUiEvent
}

sealed interface DubbingStudioEffect {
    data class ShowMessage(val text: DubbingUiText) : DubbingStudioEffect
    data class SeekPlayer(val positionMs: Long) : DubbingStudioEffect
    data class PlayAuditionWav(val wavPath: String) : DubbingStudioEffect
    data class ShareFile(val path: String, val mimeType: String, val chooserTitleResId: Int) : DubbingStudioEffect
    data class ShareGeneratedSrt(val fileName: String, val content: String) : DubbingStudioEffect
    data object OpenModelsManager : DubbingStudioEffect
    data object TriggerHaptic : DubbingStudioEffect
}

private data class LocalStudioState(
    val playheadMs: Long = 0L,
    val isPlaying: Boolean = false,
    val previewMode: PreviewAudioMode = PreviewAudioMode.DUBBED_IF_AVAILABLE,
    val liveDubOverlayEnabled: Boolean = false,
    val pxPerSec: Float = 56f,
    val selectedSegmentId: String? = null,
    val selectedSegmentIdsForRetranslate: Set<String> = emptySet(),
    val editingSegmentId: String? = null,
    val activeSheet: StudioSheetTab? = null,
    val isRailCollapsed: Boolean = false,
    val inspectorTab: InspectorTab = InspectorTab.SELECTED_DETAIL,
    val isAuditioning: Boolean = false,
    val isCloningNanoVoice: Boolean = false,
    val previewingKey: String? = null,
    val isSavingSegmentEdit: Boolean = false,
    val isProgressMinimized: Boolean = false,
    val completionSummary: StudioCompletionSummary? = null,
    val quotaNotice: TranslationQuotaNotice? = null,
    val isSubtitleLaneVisible: Boolean = true,
    val thumbnails: Map<Long, String> = emptyMap(),
)

private data class ModelCatalogSnapshot(
    val readiness: ModelReadiness,
    val installedTtsPackIds: Set<String>,
    val ocrInstalled: Boolean,
)

class DubbingStudioViewModel(
    private val projectId: String,
    private val dubbingRepository: DubbingRepository,
    private val modelCatalogRepository: ModelCatalogRepository,
    private val settingsRepository: SettingsRepository? = null,
) : ViewModel() {

    private val localState = MutableStateFlow(LocalStudioState())
    private val inFlightThumbBuckets = mutableSetOf<Long>()
    private val _effects = Channel<DubbingStudioEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private val appSettingsFlow = settingsRepository?.settings ?: flowOf(AppSettings())

    private val catalogSnapshotFlow = combine(
        modelCatalogRepository.readiness,
        modelCatalogRepository.modelPacks,
    ) { readiness, packs ->
        val installedIds = packs
            .filter { it.installState == ModelInstallState.INSTALLED }
            .map { it.id }
            .toSet()
        val ttsInstalled = installedIds.filter {
            it == TtsVoiceCatalog.PACK_PIPER_VAIS1000 ||
                it == TtsVoiceCatalog.PACK_PIPER_VIVOS ||
                it == TtsVoiceCatalog.PACK_VIENEU_NANO ||
                it == TtsVoiceCatalog.PACK_VIENEU_ONNX ||
                it == TtsVoiceCatalog.PACK_VIENEU_GGUF
        }.toSet()
        val ocrInstalled = "ocr-paddle-v4-zh" in installedIds
        ModelCatalogSnapshot(readiness, ttsInstalled, ocrInstalled)
    }

    val uiState: StateFlow<DubbingStudioUiState> = combine(
        dubbingRepository.observeProject(projectId),
        dubbingRepository.observeProgress(projectId),
        dubbingRepository.observeWaveform(projectId),
        catalogSnapshotFlow,
        dubbingRepository.pronunciationDict,
    ) { project, progress, waveform, catalog, pronDict ->
        BaseStudioData(project, progress, waveform, catalog, pronDict)
    }.combine(appSettingsFlow) { base, appSettings ->
        base to appSettings
    }.combine(dubbingRepository.nanoClonedVoices) { (base, appSettings), clonedVoices ->
        Triple(base, appSettings, clonedVoices)
    }.combine(localState) { (base, appSettings, clonedVoices), local ->
        val segmentIdSet = base.project?.segments?.map { it.id }?.toSet().orEmpty()
        val validSelection = local.selectedSegmentId?.takeIf { it in segmentIdSet }
        val validMultiSelection = local.selectedSegmentIdsForRetranslate.filter { it in segmentIdSet }.toSet()
        DubbingStudioUiState(
            project = base.project,
            progress = base.progress,
            isProgressMinimized = local.isProgressMinimized,
            completionSummary = local.completionSummary,
            quotaNotice = local.quotaNotice,
            waveform = base.waveform,
            readiness = base.catalog.readiness,
            installedTtsPackIds = base.catalog.installedTtsPackIds,
            favoriteVoiceIds = appSettings.favoriteVoiceIds,
            nanoClonedVoices = clonedVoices,
            isCloningNanoVoice = local.isCloningNanoVoice,
            ocrModelInstalled = base.catalog.ocrInstalled,
            pronunciationDict = base.pronDict,
            playheadMs = local.playheadMs,
            isPlaying = local.isPlaying,
            previewMode = local.previewMode,
            liveDubOverlayEnabled = local.liveDubOverlayEnabled,
            pxPerSec = local.pxPerSec,
            selectedSegmentId = validSelection,
            selectedSegmentIdsForRetranslate = validMultiSelection,
            activeTranslationProvider = appSettings.onlineTranslation.provider,
            hasGeminiApiKey = appSettings.hasGeminiApiKey,
            editingSegmentId = local.editingSegmentId,
            activeSheet = local.activeSheet,
            isRailCollapsed = local.isRailCollapsed,
            inspectorTab = local.inspectorTab,
            isAuditioning = local.isAuditioning,
            previewingKey = local.previewingKey,
            isSavingSegmentEdit = local.isSavingSegmentEdit,
            isSubtitleLaneVisible = local.isSubtitleLaneVisible,
            thumbnails = local.thumbnails,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DubbingStudioUiState(),
    )

    private data class BaseStudioData(
        val project: DubbingProject?,
        val progress: PipelineProgress?,
        val waveform: List<Float>,
        val catalog: ModelCatalogSnapshot,
        val pronDict: List<PronunciationDictEntry>,
    )

    init {
        viewModelScope.launch {
            dubbingRepository.refreshProjects()
            dubbingRepository.refreshNanoClonedVoices()
            modelCatalogRepository.refreshState()
        }
    }

    fun onEvent(event: DubbingStudioUiEvent) {
        when (event) {
            DubbingStudioUiEvent.StartPhase1Analyze -> launchPhase1()
            DubbingStudioUiEvent.StartPhase2DubAndExport -> launchPhase2()
            DubbingStudioUiEvent.CancelPipeline -> dubbingRepository.cancelActivePipeline(projectId)
            is DubbingStudioUiEvent.SelectSegment -> {
                localState.update { it.copy(selectedSegmentId = event.segmentId) }
                if (event.seekToSegment) {
                    val seg = uiState.value.project?.segments?.firstOrNull { it.id == event.segmentId }
                    if (seg != null) {
                        localState.update { it.copy(playheadMs = seg.startMs) }
                        _effects.trySend(DubbingStudioEffect.SeekPlayer(seg.startMs))
                    }
                }
            }
            is DubbingStudioUiEvent.OpenEditSegment -> {
                localState.update { it.copy(selectedSegmentId = event.segmentId, editingSegmentId = event.segmentId) }
            }
            DubbingStudioUiEvent.DismissEditSegment -> {
                localState.update { it.copy(editingSegmentId = null) }
            }
            is DubbingStudioUiEvent.SaveSegmentEdit -> {
                viewModelScope.launch {
                    localState.update { it.copy(isSavingSegmentEdit = true) }
                    try {
                        dubbingRepository.updateSegment(projectId, event.segmentId, event.translatedText, event.isMuted)
                            .onSuccess {
                                if (event.closeEditSheet) {
                                    localState.update { it.copy(editingSegmentId = null) }
                                }
                                _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_segment_saved)))
                            }
                            .onFailure { err ->
                                _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_segment_save_err)))
                            }
                    } finally {
                        localState.update { it.copy(isSavingSegmentEdit = false) }
                    }
                }
            }
            is DubbingStudioUiEvent.UpdateSegmentSpeaker -> {
                viewModelScope.launch {
                    dubbingRepository.updateSegmentSpeaker(projectId, event.segmentId, event.speakerLabel)
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_segment_save_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.ToggleMuteSegment -> {
                viewModelScope.launch {
                    dubbingRepository.updateSegment(
                        projectId = projectId,
                        segmentId = event.segment.id,
                        translatedText = event.segment.translatedText,
                        isMuted = !event.segment.isMuted,
                    )
                }
            }
            is DubbingStudioUiEvent.MergeSegmentWithNext -> {
                viewModelScope.launch {
                    dubbingRepository.mergeWithNextSegment(projectId, event.segmentId)
                        .onSuccess {
                            localState.update { it.copy(editingSegmentId = null) }
                            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_merged)))
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_merge_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.AuditionSegmentTts -> {
                if (localState.value.isAuditioning) return
                viewModelScope.launch {
                    localState.update { it.copy(isAuditioning = true) }
                    val res = dubbingRepository.previewSegmentTts(projectId, event.segmentId)
                    localState.update { it.copy(isAuditioning = false) }
                    res.onSuccess { wavPath ->
                        _effects.trySend(DubbingStudioEffect.PlayAuditionWav(wavPath))
                    }.onFailure { err ->
                        _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_audition_err)))
                    }
                }
            }
            is DubbingStudioUiEvent.OpenSheetTab -> {
                localState.update { it.copy(activeSheet = event.tab) }
            }
            is DubbingStudioUiEvent.SetAudioSettingsOpen -> {
                localState.update {
                    it.copy(
                        activeSheet = when {
                            event.open -> StudioSheetTab.AUDIO_AI
                            it.activeSheet == StudioSheetTab.AUDIO_AI -> null
                            else -> it.activeSheet
                        }
                    )
                }
            }
            is DubbingStudioUiEvent.SetSpeakerGlossaryOpen -> {
                localState.update {
                    it.copy(
                        activeSheet = when {
                            event.open -> StudioSheetTab.VOICES_DICT
                            it.activeSheet == StudioSheetTab.VOICES_DICT -> null
                            else -> it.activeSheet
                        }
                    )
                }
            }
            DubbingStudioUiEvent.ToggleRailCollapsed -> {
                localState.update { it.copy(isRailCollapsed = !it.isRailCollapsed) }
            }
            is DubbingStudioUiEvent.SaveSpeakerProfile -> {
                viewModelScope.launch {
                    dubbingRepository.updateSpeakerVoiceProfile(projectId, event.profile)
                        .onSuccess {
                            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_speaker_saved)))
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_audio_save_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.SaveGlossary -> {
                viewModelScope.launch {
                    dubbingRepository.updateGlossary(projectId, event.entries)
                        .onSuccess {
                            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_glossary_saved)))
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_audio_save_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.SavePronunciationDict -> {
                viewModelScope.launch {
                    dubbingRepository.updatePronunciationDict(event.entries)
                        .onSuccess {
                            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_pron_saved)))
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_audio_save_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.ImportDictionaryJson -> {
                viewModelScope.launch {
                    val decoded = DictionaryJsonCodec.decodeAuto(event.rawJson)
                    decoded.onSuccess { imported ->
                        when (imported) {
                            is ImportedDictionary.Pronunciation -> {
                                val next = if (event.merge) {
                                    DictionaryJsonCodec.mergePronunciationDict(
                                        uiState.value.pronunciationDict,
                                        imported.entries,
                                    )
                                } else {
                                    imported.entries
                                }
                                dubbingRepository.updatePronunciationDict(next)
                                    .onSuccess {
                                        _effects.trySend(
                                            DubbingStudioEffect.ShowMessage(
                                                DubbingUiText.Resource(R.string.dubbing_msg_dict_imported, listOf(imported.entries.size))
                                            )
                                        )
                                    }
                                    .onFailure { err ->
                                        _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_dict_err)))
                                    }
                            }
                            is ImportedDictionary.Glossary -> {
                                _effects.trySend(
                                    DubbingStudioEffect.ShowMessage(
                                        DubbingUiText.Resource(R.string.dubbing_dict_pron_only_err)
                                    )
                                )
                            }
                        }
                    }.onFailure {
                        _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_dict_err)))
                    }
                }
            }
            is DubbingStudioUiEvent.SelectDefaultVoice -> {
                val proj = uiState.value.project ?: return
                val updatedCfg = proj.audioConfig.copy(
                    ttsEngineKind = event.engineKind,
                    ttsPackId = event.packId,
                    speakerId = event.speakerId,
                    voiceKey = event.voiceKey,
                )
                viewModelScope.launch {
                    dubbingRepository.updateAudioConfig(projectId, updatedCfg)
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_audio_save_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.ToggleFavoriteVoice -> {
                viewModelScope.launch {
                    settingsRepository?.toggleFavoriteVoice(event.voiceId)
                }
            }
            is DubbingStudioUiEvent.CloneNanoVoice -> {
                if (localState.value.isCloningNanoVoice) return
                viewModelScope.launch {
                    localState.update { it.copy(isCloningNanoVoice = true) }
                    try {
                        dubbingRepository.enrollNanoClonedVoice(
                            audioFilePath = event.audioFilePath,
                            name = event.name,
                            gender = event.gender,
                        ).onSuccess { cloned ->
                            if (event.selectAsDefault) {
                                val proj = uiState.value.project
                                if (proj != null) {
                                    val updatedCfg = proj.audioConfig.copy(
                                        ttsEngineKind = TtsEngineKind.VIENEU_NANO,
                                        ttsPackId = TtsVoiceCatalog.PACK_VIENEU_NANO,
                                        speakerId = 0,
                                        voiceKey = cloned.voiceKey,
                                    )
                                    dubbingRepository.updateAudioConfig(projectId, updatedCfg)
                                }
                            }
                            _effects.trySend(
                                DubbingStudioEffect.ShowMessage(
                                    DubbingUiText.Resource(R.string.dubbing_msg_nano_clone_ok, listOf(cloned.name))
                                )
                            )
                        }.onFailure { err ->
                            _effects.trySend(
                                DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_nano_clone_err))
                            )
                        }
                    } finally {
                        localState.update { it.copy(isCloningNanoVoice = false) }
                        runCatching {
                            val f = java.io.File(event.audioFilePath)
                            if (f.parentFile?.name == "clone_import") {
                                f.delete()
                            }
                        }
                    }
                }
            }
            is DubbingStudioUiEvent.RenameNanoClonedVoice -> {
                viewModelScope.launch {
                    dubbingRepository.renameNanoClonedVoice(event.voiceId, event.newName)
                        .onSuccess {
                            _effects.trySend(
                                DubbingStudioEffect.ShowMessage(
                                    DubbingUiText.Resource(R.string.dubbing_msg_nano_rename_ok, listOf(event.newName.trim()))
                                )
                            )
                        }
                        .onFailure { err ->
                            _effects.trySend(
                                DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_nano_rename_err))
                            )
                        }
                }
            }
            is DubbingStudioUiEvent.DeleteNanoClonedVoice -> {
                viewModelScope.launch {
                    dubbingRepository.deleteNanoClonedVoice(event.voiceId)
                        .onSuccess {
                            _effects.trySend(
                                DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_nano_delete_ok))
                            )
                        }
                        .onFailure { err ->
                            _effects.trySend(
                                DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_nano_delete_err))
                            )
                        }
                }
            }
            is DubbingStudioUiEvent.UpdateVoiceTuning -> {
                val proj = uiState.value.project ?: return
                val updatedCfg = proj.audioConfig.copy(voiceTuning = event.tuning)
                viewModelScope.launch {
                    dubbingRepository.updateAudioConfig(projectId, updatedCfg)
                        .onSuccess {
                            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_vt_saved)))
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_audio_save_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.PreviewVoiceTts -> {
                val proj = uiState.value.project ?: return
                if (localState.value.previewingKey != null) return
                val key = "voice:${event.voice.packId}:${event.voice.voiceKey}"
                val cfg = proj.audioConfig.copy(
                    ttsEngineKind = event.voice.engineKind,
                    ttsPackId = event.voice.packId,
                    speakerId = event.voice.speakerId,
                    voiceKey = event.voice.voiceKey,
                    voiceTuning = event.tuning,
                )
                viewModelScope.launch {
                    localState.update { it.copy(previewingKey = key, isAuditioning = true) }
                    val res = dubbingRepository.previewVoiceTts(
                        projectId = projectId,
                        packId = event.voice.packId,
                        engineKind = event.voice.engineKind,
                        speakerId = event.voice.speakerId,
                        voiceKey = event.voice.voiceKey,
                        sampleText = event.sampleText,
                        audioConfig = cfg,
                    )
                    localState.update { it.copy(previewingKey = null, isAuditioning = false) }
                    res.onSuccess { wavPath ->
                        _effects.trySend(DubbingStudioEffect.PlayAuditionWav(wavPath))
                    }.onFailure { err ->
                        _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_audition_err)))
                    }
                }
            }
            is DubbingStudioUiEvent.PreviewPronunciationTts -> {
                val proj = uiState.value.project ?: return
                if (localState.value.previewingKey != null) return
                val key = "pron:${event.entry.id}"
                val cfg = proj.audioConfig.copy(voiceTuning = event.tuning)
                viewModelScope.launch {
                    localState.update { it.copy(previewingKey = key, isAuditioning = true) }
                    val res = dubbingRepository.previewPronunciationTts(
                        projectId = projectId,
                        sourceText = event.entry.source,
                        replacementText = event.entry.replacement,
                        audioConfig = cfg,
                    )
                    localState.update { it.copy(previewingKey = null, isAuditioning = false) }
                    res.onSuccess { wavPath ->
                        _effects.trySend(DubbingStudioEffect.PlayAuditionWav(wavPath))
                    }.onFailure { err ->
                        _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_audition_err)))
                    }
                }
            }
            is DubbingStudioUiEvent.UpdateAudioConfig -> {
                viewModelScope.launch {
                    dubbingRepository.updateAudioConfig(projectId, event.config)
                        .onSuccess {
                            if (event.closeSheet) {
                                localState.update { it.copy(activeSheet = null) }
                            }
                            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_audio_saved)))
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_audio_save_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.SelectInspectorTab -> {
                localState.update { it.copy(inspectorTab = event.tab) }
            }
            is DubbingStudioUiEvent.ScrubTo -> {
                val maxMs = (uiState.value.project?.durationMs ?: 0L).coerceAtLeast(0L)
                val clamped = event.positionMs.coerceIn(0L, maxMs)
                localState.update { it.copy(playheadMs = clamped) }
                _effects.trySend(DubbingStudioEffect.SeekPlayer(clamped))
            }
            is DubbingStudioUiEvent.UpdatePlayheadFromPlayer -> {
                localState.update { it.copy(playheadMs = event.positionMs) }
            }
            is DubbingStudioUiEvent.SetPlaying -> {
                localState.update { it.copy(isPlaying = event.playing) }
            }
            DubbingStudioUiEvent.TogglePlayPause -> {
                localState.update { it.copy(isPlaying = !it.isPlaying) }
            }
            is DubbingStudioUiEvent.SeekRelative -> {
                val maxMs = (uiState.value.project?.durationMs ?: 0L).coerceAtLeast(0L)
                val next = (localState.value.playheadMs + event.deltaMs).coerceIn(0L, maxMs)
                localState.update { it.copy(playheadMs = next) }
                _effects.trySend(DubbingStudioEffect.SeekPlayer(next))
            }
            DubbingStudioUiEvent.TogglePreviewAudioMode -> {
                localState.update {
                    val next = if (it.previewMode == PreviewAudioMode.DUBBED_IF_AVAILABLE) {
                        PreviewAudioMode.ORIGINAL_ONLY
                    } else {
                        PreviewAudioMode.DUBBED_IF_AVAILABLE
                    }
                    it.copy(previewMode = next)
                }
            }
            DubbingStudioUiEvent.ToggleLiveDubOverlay -> {
                localState.update { it.copy(liveDubOverlayEnabled = !it.liveDubOverlayEnabled) }
            }
            is DubbingStudioUiEvent.ChangeZoom -> {
                localState.update {
                    it.copy(pxPerSec = (it.pxPerSec * event.factor).coerceIn(18f, 180f))
                }
            }
            DubbingStudioUiEvent.ExportToGallery -> {
                viewModelScope.launch {
                    dubbingRepository.exportToGallery(projectId)
                        .onSuccess { uri ->
                            _effects.trySend(
                                DubbingStudioEffect.ShowMessage(
                                    DubbingUiText.Resource(R.string.dubbing_msg_export_ok, listOf(uri))
                                )
                            )
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_export_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.ExportSrtToDevice -> {
                viewModelScope.launch {
                    dubbingRepository.exportSrtToDevice(projectId, event.bilingual)
                        .onSuccess { uri ->
                            _effects.trySend(
                                DubbingStudioEffect.ShowMessage(
                                    DubbingUiText.Resource(R.string.dubbing_msg_srt_exported, listOf(uri))
                                )
                            )
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_srt_export_err)))
                        }
                }
            }
            DubbingStudioUiEvent.ExportSourceSrtToDevice -> {
                viewModelScope.launch {
                    dubbingRepository.exportSourceSrtToDevice(projectId)
                        .onSuccess { uri ->
                            _effects.trySend(
                                DubbingStudioEffect.ShowMessage(
                                    DubbingUiText.Resource(R.string.dubbing_msg_source_srt_exported, listOf(uri))
                                )
                            )
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_srt_export_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.ImportSubtitlesSrt -> {
                viewModelScope.launch {
                    dubbingRepository.importSubtitlesFromSrt(projectId, event.srtContent)
                        .onSuccess { updated ->
                            _effects.trySend(
                                DubbingStudioEffect.ShowMessage(
                                    DubbingUiText.Resource(R.string.dubbing_msg_srt_imported, listOf(updated.importedSegments.size))
                                )
                            )
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_srt_import_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.ClearSubtitleLane -> {
                viewModelScope.launch {
                    dubbingRepository.clearSubtitleLane(projectId, event.lane)
                        .onSuccess {
                            if (event.lane == SubtitleLane.ORIGINAL) {
                                localState.update { it.copy(selectedSegmentId = null, editingSegmentId = null) }
                            }
                            val msgRes = if (event.lane == SubtitleLane.ORIGINAL) {
                                R.string.dubbing_msg_orig_sub_cleared
                            } else {
                                R.string.dubbing_msg_imported_sub_cleared
                            }
                            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(msgRes)))
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_segment_save_err)))
                        }
                }
            }
            DubbingStudioUiEvent.ContinueFromSubtitles -> {
                val proj = uiState.value.project ?: return
                if (proj.importedSegments.isNotEmpty()) {
                    viewModelScope.launch {
                        dubbingRepository.commitPrimarySubtitleLane(projectId)
                            .onSuccess { updated ->
                                localState.update {
                                    it.copy(selectedSegmentId = updated.segments.firstOrNull()?.id)
                                }
                                _effects.trySend(
                                    DubbingStudioEffect.ShowMessage(
                                        DubbingUiText.Resource(
                                            R.string.dubbing_msg_imported_sub_prioritized,
                                            listOf(updated.segments.size),
                                        )
                                    )
                                )
                            }
                            .onFailure { err ->
                                _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_segment_save_err)))
                            }
                    }
                } else if (proj.segments.isNotEmpty()) {
                    launchPhase1()
                } else {
                    _effects.trySend(
                        DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_no_sub_to_continue))
                    )
                }
            }
            is DubbingStudioUiEvent.ToggleAutoTranslate -> {
                val proj = uiState.value.project ?: return
                val updatedCfg = proj.audioConfig.copy(autoTranslateAfterExtract = event.enabled)
                viewModelScope.launch {
                    dubbingRepository.updateAudioConfig(projectId, updatedCfg)
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_audio_save_err)))
                        }
                }
            }
            DubbingStudioUiEvent.ShareOutputVideo -> {
                val mp4 = uiState.value.project?.outputVideoPath
                if (mp4.isNullOrBlank()) {
                    _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_no_video)))
                } else {
                    _effects.trySend(DubbingStudioEffect.ShareFile(mp4, "video/mp4", R.string.dubbing_msg_share_video_title))
                }
            }
            DubbingStudioUiEvent.ShareSrtSubtitle -> {
                val proj = uiState.value.project
                if (proj == null || proj.segments.isEmpty()) {
                    _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_no_srt)))
                    return
                }
                val content = SrtExporter.toSrt(proj.segments, proj.audioConfig.exportSrtBilingual)
                if (content.isBlank()) {
                    val fallback = proj.outputSrtPath
                    if (fallback.isNullOrBlank()) {
                        _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_no_srt)))
                    } else {
                        _effects.trySend(DubbingStudioEffect.ShareFile(fallback, "application/x-subrip", R.string.dubbing_msg_share_srt_title))
                    }
                } else {
                    val safeName = proj.title.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "subtitles" }
                    _effects.trySend(DubbingStudioEffect.ShareGeneratedSrt("$safeName.srt", content))
                }
            }
            DubbingStudioUiEvent.ToggleProgressMinimized -> {
                localState.update { it.copy(isProgressMinimized = !it.isProgressMinimized) }
            }
            DubbingStudioUiEvent.DismissCompletionSummary -> {
                localState.update { it.copy(completionSummary = null) }
            }
            DubbingStudioUiEvent.JumpToFirstReviewSegment -> {
                val reviewSeg = uiState.value.project?.segments?.firstOrNull { it.needsReview }
                    ?: uiState.value.project?.segments?.firstOrNull()
                if (reviewSeg != null) {
                    localState.update {
                        it.copy(
                            selectedSegmentId = reviewSeg.id,
                            playheadMs = reviewSeg.startMs,
                            inspectorTab = InspectorTab.SELECTED_DETAIL,
                            completionSummary = null,
                        )
                    }
                    _effects.trySend(DubbingStudioEffect.SeekPlayer(reviewSeg.startMs))
                }
            }
            DubbingStudioUiEvent.PreviewDubbedNow -> {
                localState.update {
                    it.copy(
                        previewMode = PreviewAudioMode.DUBBED_IF_AVAILABLE,
                        playheadMs = 0L,
                        isPlaying = true,
                        completionSummary = null,
                    )
                }
                _effects.trySend(DubbingStudioEffect.SeekPlayer(0L))
            }
            DubbingStudioUiEvent.ToggleSubtitleLane -> {
                localState.update { it.copy(isSubtitleLaneVisible = !it.isSubtitleLaneVisible) }
            }
            is DubbingStudioUiEvent.SetSegmentSpeed -> {
                viewModelScope.launch {
                    dubbingRepository.updateSegmentSpeed(projectId, event.segmentId, event.speed)
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_segment_save_err)))
                        }
                }
            }
            is DubbingStudioUiEvent.ToggleSegmentMultiSelect -> {
                localState.update { current ->
                    val next = if (event.segmentId in current.selectedSegmentIdsForRetranslate) {
                        current.selectedSegmentIdsForRetranslate - event.segmentId
                    } else {
                        current.selectedSegmentIdsForRetranslate + event.segmentId
                    }
                    current.copy(
                        selectedSegmentId = event.segmentId,
                        selectedSegmentIdsForRetranslate = next,
                    )
                }
            }
            DubbingStudioUiEvent.SelectReviewSegmentsForRetranslate -> {
                val reviewIds = uiState.value.project?.segments
                    ?.filter { it.needsReview }
                    ?.map { it.id }
                    ?.toSet()
                    .orEmpty()
                if (reviewIds.isNotEmpty()) {
                    localState.update { it.copy(selectedSegmentIdsForRetranslate = reviewIds) }
                }
            }
            DubbingStudioUiEvent.SelectAllSegmentsForRetranslate -> {
                val allIds = uiState.value.project?.segments?.map { it.id }?.toSet().orEmpty()
                if (allIds.isNotEmpty()) {
                    localState.update { it.copy(selectedSegmentIdsForRetranslate = allIds) }
                }
            }
            DubbingStudioUiEvent.ClearSegmentMultiSelect -> {
                localState.update { it.copy(selectedSegmentIdsForRetranslate = emptySet()) }
            }
            is DubbingStudioUiEvent.RetranslateSelectedSegments -> {
                launchRetranslateSelected(
                    providerOverride = event.providerOverride,
                    customInstruction = event.customInstruction,
                )
            }
            DubbingStudioUiEvent.DismissQuotaNotice -> {
                localState.update { it.copy(quotaNotice = null) }
            }
            DubbingStudioUiEvent.RetryAfterQuotaNotice -> {
                val origin = localState.value.quotaNotice?.origin
                localState.update { it.copy(quotaNotice = null) }
                when (origin) {
                    QuotaRetryOrigin.PHASE1_ANALYZE -> launchPhase1()
                    QuotaRetryOrigin.RETRANSLATE_SELECTED -> launchRetranslateSelected(null, null)
                    null -> Unit
                }
            }
        }
    }

    private fun launchRetranslateSelected(
        providerOverride: TranslationProvider?,
        customInstruction: String?,
    ) {
        val selectedIds = uiState.value.selectedSegmentIdsForRetranslate
        if (selectedIds.isEmpty()) return
        localState.update { it.copy(isProgressMinimized = false, quotaNotice = null) }
        viewModelScope.launch {
            dubbingRepository.retranslateSegments(
                projectId = projectId,
                segmentIds = selectedIds,
                providerOverride = providerOverride,
                customInstruction = customInstruction,
            ).onSuccess {
                localState.update {
                    it.copy(
                        selectedSegmentIdsForRetranslate = emptySet(),
                        isProgressMinimized = false,
                        quotaNotice = null,
                    )
                }
                _effects.trySend(DubbingStudioEffect.TriggerHaptic)
                _effects.trySend(
                    DubbingStudioEffect.ShowMessage(
                        DubbingUiText.Resource(R.string.dubbing_msg_retranslate_done, listOf(selectedIds.size))
                    )
                )
            }.onFailure { err ->
                val quotaNotice = err.toKiloQuotaNotice(QuotaRetryOrigin.RETRANSLATE_SELECTED)
                if (quotaNotice != null) {
                    localState.update {
                        it.copy(
                            isProgressMinimized = false,
                            completionSummary = null,
                            quotaNotice = quotaNotice,
                        )
                    }
                } else {
                    localState.update { it.copy(isProgressMinimized = false) }
                    _effects.trySend(
                        DubbingStudioEffect.ShowMessage(
                            err.toDubbingUiText(R.string.dubbing_msg_retranslate_err)
                        )
                    )
                }
            }
        }
    }

    fun loadThumbnail(bucketMs: Long) {
        val normalized = (bucketMs.coerceAtLeast(0L) / 2_000L) * 2_000L
        if (localState.value.thumbnails.containsKey(normalized)) return
        if (!inFlightThumbBuckets.add(normalized)) return
        viewModelScope.launch {
            try {
                dubbingRepository.thumbnailAt(projectId, normalized, targetHeightPx = 120)
                    .onSuccess { path ->
                        localState.update { it.copy(thumbnails = it.thumbnails + (normalized to path)) }
                    }
            } finally {
                inFlightThumbBuckets.remove(normalized)
            }
        }
    }

    private fun launchPhase1() {
        val state = uiState.value
        val onlineProviderReady = when (state.activeTranslationProvider) {
            TranslationProvider.GEMINI_API -> state.hasGeminiApiKey
            TranslationProvider.KILO_FREE,
            TranslationProvider.AUTO_SMART,
            -> true
            TranslationProvider.OFFLINE_LLAMA,
            TranslationProvider.FIREBASE_AI_LOGIC,
            -> false
        }
        val onlineReady = onlineProviderReady &&
            state.readiness.vadReady &&
            state.readiness.asrReady
        if (!state.readiness.isPhase1Ready && !onlineReady) {
            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_need_phase1_models)))
            _effects.trySend(DubbingStudioEffect.OpenModelsManager)
            return
        }
        localState.update { it.copy(isProgressMinimized = false, completionSummary = null, quotaNotice = null) }
        viewModelScope.launch {
            dubbingRepository.runPhase1AnalyzeAndTranslate(projectId)
                .onSuccess { updated ->
                    val firstId = updated.segments.firstOrNull()?.id
                    if (updated.stage == ProjectStage.SUBTITLES_READY) {
                        localState.update {
                            it.copy(
                                selectedSegmentId = firstId,
                                isProgressMinimized = false,
                                completionSummary = null,
                                quotaNotice = null,
                            )
                        }
                        _effects.trySend(DubbingStudioEffect.TriggerHaptic)
                        _effects.trySend(
                            DubbingStudioEffect.ShowMessage(
                                DubbingUiText.Resource(R.string.dubbing_msg_subtitles_ready, listOf(updated.segments.size))
                            )
                        )
                    } else {
                        val reviewSegments = updated.segments.filter { it.needsReview }
                        val speakerCount = updated.segments.map { it.speakerLabel }.distinct().size
                        val summary = StudioCompletionSummary.Phase1Summary(
                            totalSegments = updated.segments.size,
                            speakerCount = speakerCount,
                            reviewCount = reviewSegments.size,
                            firstReviewSegmentId = reviewSegments.firstOrNull()?.id,
                        )
                        localState.update {
                            it.copy(
                                selectedSegmentId = firstId,
                                isProgressMinimized = false,
                                completionSummary = summary,
                                quotaNotice = null,
                            )
                        }
                        _effects.trySend(DubbingStudioEffect.TriggerHaptic)
                        _effects.trySend(
                            DubbingStudioEffect.ShowMessage(
                                DubbingUiText.Resource(R.string.dubbing_msg_phase1_done, listOf(updated.segments.size))
                            )
                        )
                    }
                }
                .onFailure { err ->
                    val quotaNotice = err.toKiloQuotaNotice(QuotaRetryOrigin.PHASE1_ANALYZE)
                    if (quotaNotice != null) {
                        localState.update {
                            it.copy(
                                isProgressMinimized = false,
                                completionSummary = null,
                                quotaNotice = quotaNotice,
                            )
                        }
                    } else {
                        localState.update { it.copy(isProgressMinimized = false) }
                        _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_phase1_err)))
                    }
                }
        }
    }

    private fun launchPhase2() {
        val state = uiState.value
        if (!state.readiness.ttsReady) {
            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_need_tts_model)))
            _effects.trySend(DubbingStudioEffect.OpenModelsManager)
            return
        }
        localState.update { it.copy(isProgressMinimized = false, completionSummary = null, quotaNotice = null) }
        viewModelScope.launch {
            dubbingRepository.runPhase2DubAndRemux(projectId)
                .onSuccess { updated ->
                    val active = updated.segments.filterNot { it.isMuted }
                    val fits = active.count { it.fitStatus == com.nexo.transvideo.core.model.DurationFitStatus.FITS }
                    val tightOrOverflow = active.size - fits
                    localState.update {
                        it.copy(
                            previewMode = PreviewAudioMode.DUBBED_IF_AVAILABLE,
                            isProgressMinimized = false,
                            completionSummary = StudioCompletionSummary.Phase2Summary(
                                activeCount = active.size,
                                fitCount = fits,
                                tightOrOverflowCount = tightOrOverflow,
                            ),
                        )
                    }
                    _effects.trySend(DubbingStudioEffect.TriggerHaptic)
                    _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_phase2_done)))
                }
                .onFailure { err ->
                    localState.update { it.copy(isProgressMinimized = false) }
                    _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_phase2_err)))
                }
        }
    }

    private fun Throwable.toKiloQuotaNotice(origin: QuotaRetryOrigin): TranslationQuotaNotice? {
        var cursor: Throwable? = this
        var depth = 0
        while (cursor != null && depth < 6) {
            if (cursor is KiloApiException &&
                (cursor.isQuotaExhausted ||
                    cursor.httpCode == 429 ||
                    cursor.errorCode == "kilo_free_quota_exhausted" ||
                    cursor.errorCode == "kilo_free_rate_limited")
            ) {
                return TranslationQuotaNotice(
                    message = cursor.message,
                    retryAfterSeconds = cursor.retryAfterSeconds,
                    origin = origin,
                    isQuotaExhausted = cursor.isQuotaExhausted || cursor.errorCode == "kilo_free_quota_exhausted",
                )
            }
            cursor = cursor.cause
            depth++
        }
        val msg = message.orEmpty()
        if (msg.contains("hết hạn mức miễn phí", ignoreCase = true) ||
            msg.contains("kilo_free_quota_exhausted", ignoreCase = true) ||
            msg.contains("PROMOTION_MODEL_LIMIT_REACHED", ignoreCase = true)
        ) {
            return TranslationQuotaNotice(
                message = msg,
                retryAfterSeconds = null,
                origin = origin,
                isQuotaExhausted = true,
            )
        }
        return null
    }
}
