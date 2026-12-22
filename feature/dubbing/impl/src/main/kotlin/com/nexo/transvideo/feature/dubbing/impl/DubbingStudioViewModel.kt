package com.nexo.transvideo.feature.dubbing.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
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
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    initialMode: StudioMode = StudioMode.DUB,
) : ViewModel() {

    private val localState = MutableStateFlow(LocalStudioState(studioMode = initialMode))
    private val inFlightThumbBuckets = mutableSetOf<Long>()
    private val inFlightSourceThumbs = mutableSetOf<String>()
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
                it == TtsVoiceCatalog.PACK_VIENEU_ONNX_INT8 ||
                it == TtsVoiceCatalog.PACK_VIENEU_FUSED_Q8 ||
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
        val clipIdSet = base.project?.videoClips?.map { it.id }?.toSet()
            ?.takeIf { it.isNotEmpty() }
            ?: setOf(VIRTUAL_MAIN_CLIP_ID)
        val validClipMultiSelection = local.selectedClipIds.filter { it in clipIdSet }.toSet()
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
            sourceThumbnails = local.sourceThumbnails,
            studioMode = local.studioMode,
            selectedClipId = local.selectedClipId,
            selectedOverlayId = local.selectedOverlayId,
            selectedMusicTrackId = local.selectedMusicTrackId,
            activeClipTool = local.activeClipTool,
            isReorderMode = local.isReorderMode,
            pendingTrimClips = local.pendingTrimClips,
            canUndo = local.canUndo,
            canRedo = local.canRedo,
            lastExportedEditRevision = local.lastExportedEditRevision ?: (base.project?.editRevision ?: 0),
            dismissedReexportRevision = local.dismissedReexportRevision,
            isExportingEditedVideo = local.isExportingEditedVideo ||
                base.progress?.backendLabel == "VideoEdit" ||
                base.progress?.backendLabel == "AudioMix",
            isDetectingBeats = local.isDetectingBeats,
            selectedClipIds = validClipMultiSelection,
            isClipMultiSelectMode = local.isClipMultiSelectActive || validClipMultiSelection.isNotEmpty(),
            pendingExportWarning = local.pendingExportWarning,
            selectedEffectId = local.selectedEffectId,
            pendingOverlays = local.pendingOverlays,
            pendingMusicTracks = local.pendingMusicTracks,
            pendingEffectClips = local.pendingEffectClips,
            isExportScreenOpen = local.isExportScreenOpen,
            exportCompletedSuccess = local.exportCompletedSuccess,
            exportedGalleryUri = local.exportedGalleryUri,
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

    private val dubbingHandler = DubbingStudioDubbingHandler(
        projectId = projectId,
        dubbingRepository = dubbingRepository,
        settingsRepository = settingsRepository,
        scope = viewModelScope,
        localState = localState,
        currentState = { uiState.value },
        sendEffect = { _effects.trySend(it) },
    )

    private val editHandler = DubbingStudioEditHandler(
        projectId = projectId,
        dubbingRepository = dubbingRepository,
        scope = viewModelScope,
        localState = localState,
        currentState = { uiState.value },
        sendEffect = { _effects.trySend(it) },
    )

    init {
        viewModelScope.launch {
            dubbingRepository.refreshProjects()
            dubbingRepository.refreshNanoClonedVoices()
            modelCatalogRepository.refreshState()
        }
    }

    fun onEvent(event: DubbingStudioUiEvent) {
        if (handleUiChromeEvent(event)) return
        if (dubbingHandler.handleEvent(event)) return
        editHandler.handleEvent(event)
    }

    private fun handleUiChromeEvent(event: DubbingStudioUiEvent): Boolean {
        when (event) {
            is DubbingStudioUiEvent.OpenSheetTab -> localState.update { it.copy(activeSheet = event.tab) }
            is DubbingStudioUiEvent.SetAudioSettingsOpen -> localState.update {
                it.copy(
                    activeSheet = when {
                        event.open -> StudioSheetTab.AUDIO_AI
                        it.activeSheet == StudioSheetTab.AUDIO_AI -> null
                        else -> it.activeSheet
                    }
                )
            }
            is DubbingStudioUiEvent.SetSpeakerGlossaryOpen -> localState.update {
                it.copy(
                    activeSheet = when {
                        event.open -> StudioSheetTab.VOICES_DICT
                        it.activeSheet == StudioSheetTab.VOICES_DICT -> null
                        else -> it.activeSheet
                    }
                )
            }
            DubbingStudioUiEvent.ToggleRailCollapsed -> localState.update { it.copy(isRailCollapsed = !it.isRailCollapsed) }
            is DubbingStudioUiEvent.SelectInspectorTab -> localState.update { it.copy(inspectorTab = event.tab) }
            is DubbingStudioUiEvent.ScrubTo -> {
                val maxMs = (uiState.value.project?.durationMs ?: 0L).coerceAtLeast(0L)
                val clamped = event.positionMs.coerceIn(0L, maxMs)
                localState.update { it.copy(playheadMs = clamped) }
                _effects.trySend(DubbingStudioEffect.SeekPlayer(clamped))
            }
            is DubbingStudioUiEvent.UpdatePlayheadFromPlayer -> localState.update { it.copy(playheadMs = event.positionMs) }
            is DubbingStudioUiEvent.SetPlaying -> localState.update { it.copy(isPlaying = event.playing) }
            DubbingStudioUiEvent.TogglePlayPause -> localState.update { it.copy(isPlaying = !it.isPlaying) }
            is DubbingStudioUiEvent.SeekRelative -> {
                val maxMs = (uiState.value.project?.durationMs ?: 0L).coerceAtLeast(0L)
                val next = (localState.value.playheadMs + event.deltaMs).coerceIn(0L, maxMs)
                localState.update { it.copy(playheadMs = next) }
                _effects.trySend(DubbingStudioEffect.SeekPlayer(next))
            }
            DubbingStudioUiEvent.TogglePreviewAudioMode -> localState.update {
                val next = if (it.previewMode == PreviewAudioMode.DUBBED_IF_AVAILABLE) {
                    PreviewAudioMode.ORIGINAL_ONLY
                } else {
                    PreviewAudioMode.DUBBED_IF_AVAILABLE
                }
                it.copy(previewMode = next)
            }
            DubbingStudioUiEvent.ToggleLiveDubOverlay -> localState.update {
                it.copy(liveDubOverlayEnabled = !it.liveDubOverlayEnabled)
            }
            is DubbingStudioUiEvent.ChangeZoom -> {
                val proj = uiState.value.project
                val totalDur = proj?.let {
                    com.nexo.transvideo.core.common.TimelineMapper.totalDurationMs(it.videoClips, it.durationMs)
                } ?: 0L
                localState.update {
                    it.copy(
                        pxPerSec = com.nexo.transvideo.core.common.TimelineMapper.clampZoomPxPerSec(
                            it.pxPerSec * event.factor,
                            durationMs = totalDur,
                        ),
                    )
                }
            }
            DubbingStudioUiEvent.ToggleProgressMinimized -> localState.update {
                it.copy(isProgressMinimized = !it.isProgressMinimized)
            }
            DubbingStudioUiEvent.DismissCompletionSummary -> localState.update { it.copy(completionSummary = null) }
            DubbingStudioUiEvent.DismissReexportBanner -> {
                val rev = uiState.value.project?.editRevision ?: return true
                localState.update { it.copy(dismissedReexportRevision = rev) }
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
            DubbingStudioUiEvent.ToggleSubtitleLane -> localState.update {
                it.copy(isSubtitleLaneVisible = !it.isSubtitleLaneVisible)
            }
            else -> return false
        }
        return true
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

    fun loadSourceThumbnail(sourceId: String, bucketMs: Long) {
        val normalized = (bucketMs.coerceAtLeast(0L) / 2_000L) * 2_000L
        val key = "$sourceId:$normalized"
        if (localState.value.sourceThumbnails.containsKey(key)) return
        if (!inFlightSourceThumbs.add(key)) return
        viewModelScope.launch {
            try {
                dubbingRepository.thumbnailAtSource(projectId, sourceId, normalized, targetHeightPx = 120)
                    .onSuccess { path ->
                        localState.update { it.copy(sourceThumbnails = it.sourceThumbnails + (key to path)) }
                    }
            } finally {
                inFlightSourceThumbs.remove(key)
            }
        }
    }
}
