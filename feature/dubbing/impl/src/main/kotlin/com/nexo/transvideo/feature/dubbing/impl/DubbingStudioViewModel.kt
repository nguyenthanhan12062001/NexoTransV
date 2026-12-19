package com.nexo.transvideo.feature.dubbing.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class InspectorTab {
    SELECTED_DETAIL,
    ALL_SEGMENTS,
}

enum class PreviewAudioMode {
    DUBBED_IF_AVAILABLE,
    ORIGINAL_ONLY,
}

data class DubbingStudioUiState(
    val project: DubbingProject? = null,
    val progress: PipelineProgress? = null,
    val waveform: List<Float> = emptyList(),
    val readiness: ModelReadiness = ModelReadiness(false, false, false, false),
    val playheadMs: Long = 0L,
    val isPlaying: Boolean = false,
    val previewMode: PreviewAudioMode = PreviewAudioMode.DUBBED_IF_AVAILABLE,
    val liveDubOverlayEnabled: Boolean = false,
    val pxPerSec: Float = 56f,
    val selectedSegmentId: String? = null,
    val editingSegmentId: String? = null,
    val isAudioSettingsOpen: Boolean = false,
    val isSpeakerGlossaryOpen: Boolean = false,
    val inspectorTab: InspectorTab = InspectorTab.SELECTED_DETAIL,
    val isAuditioning: Boolean = false,
) {
    val activePlayheadSegment: DubSegment?
        get() {
            val segs = project?.segments.orEmpty()
            return segs.firstOrNull { it.id == selectedSegmentId }
                ?: segs.firstOrNull { playheadMs in it.startMs..it.endMs }
                ?: segs.firstOrNull()
        }

    val editingSegment: DubSegment?
        get() = project?.segments?.firstOrNull { it.id == editingSegmentId }

    val subtitleAtPlayhead: DubSegment?
        get() = project?.segments?.firstOrNull {
            !it.isMuted && playheadMs in it.startMs..it.endMs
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
    data class SaveSegmentEdit(val segmentId: String, val translatedText: String, val isMuted: Boolean) : DubbingStudioUiEvent
    data class UpdateSegmentSpeaker(val segmentId: String, val speakerLabel: String) : DubbingStudioUiEvent
    data class ToggleMuteSegment(val segment: DubSegment) : DubbingStudioUiEvent
    data class MergeSegmentWithNext(val segmentId: String) : DubbingStudioUiEvent
    data class AuditionSegmentTts(val segmentId: String) : DubbingStudioUiEvent
    data class SetAudioSettingsOpen(val open: Boolean) : DubbingStudioUiEvent
    data class SetSpeakerGlossaryOpen(val open: Boolean) : DubbingStudioUiEvent
    data class SaveSpeakerProfile(val profile: SpeakerVoiceProfile) : DubbingStudioUiEvent
    data class SaveGlossary(val entries: List<DubbingGlossaryEntry>) : DubbingStudioUiEvent
    data class UpdateAudioConfig(val config: DubbingAudioConfig) : DubbingStudioUiEvent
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
    data object ShareOutputVideo : DubbingStudioUiEvent
    data object ShareSrtSubtitle : DubbingStudioUiEvent
}

sealed interface DubbingStudioEffect {
    data class ShowMessage(val text: DubbingUiText) : DubbingStudioEffect
    data class SeekPlayer(val positionMs: Long) : DubbingStudioEffect
    data class PlayAuditionWav(val wavPath: String) : DubbingStudioEffect
    data class ShareFile(val path: String, val mimeType: String, val chooserTitleResId: Int) : DubbingStudioEffect
    data object OpenModelsManager : DubbingStudioEffect
}

private data class LocalStudioState(
    val playheadMs: Long = 0L,
    val isPlaying: Boolean = false,
    val previewMode: PreviewAudioMode = PreviewAudioMode.DUBBED_IF_AVAILABLE,
    val liveDubOverlayEnabled: Boolean = false,
    val pxPerSec: Float = 56f,
    val selectedSegmentId: String? = null,
    val editingSegmentId: String? = null,
    val isAudioSettingsOpen: Boolean = false,
    val isSpeakerGlossaryOpen: Boolean = false,
    val inspectorTab: InspectorTab = InspectorTab.SELECTED_DETAIL,
    val isAuditioning: Boolean = false,
)

class DubbingStudioViewModel(
    private val projectId: String,
    private val dubbingRepository: DubbingRepository,
    private val modelCatalogRepository: ModelCatalogRepository,
) : ViewModel() {

    private val localState = MutableStateFlow(LocalStudioState())
    private val _effects = Channel<DubbingStudioEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    val uiState: StateFlow<DubbingStudioUiState> = combine(
        dubbingRepository.observeProject(projectId),
        dubbingRepository.observeProgress(projectId),
        dubbingRepository.observeWaveform(projectId),
        modelCatalogRepository.readiness,
        localState,
    ) { project, progress, waveform, readiness, local ->
        val validSelection = local.selectedSegmentId?.takeIf { id ->
            project?.segments?.any { it.id == id } == true
        }
        DubbingStudioUiState(
            project = project,
            progress = progress,
            waveform = waveform,
            readiness = readiness,
            playheadMs = local.playheadMs,
            isPlaying = local.isPlaying,
            previewMode = local.previewMode,
            liveDubOverlayEnabled = local.liveDubOverlayEnabled,
            pxPerSec = local.pxPerSec,
            selectedSegmentId = validSelection,
            editingSegmentId = local.editingSegmentId,
            isAudioSettingsOpen = local.isAudioSettingsOpen,
            isSpeakerGlossaryOpen = local.isSpeakerGlossaryOpen,
            inspectorTab = local.inspectorTab,
            isAuditioning = local.isAuditioning,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DubbingStudioUiState(),
    )

    init {
        viewModelScope.launch {
            dubbingRepository.refreshProjects()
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
                    dubbingRepository.updateSegment(projectId, event.segmentId, event.translatedText, event.isMuted)
                        .onSuccess {
                            localState.update { it.copy(editingSegmentId = null) }
                            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_segment_saved)))
                        }
                        .onFailure { err ->
                            _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_segment_save_err)))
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
            is DubbingStudioUiEvent.SetAudioSettingsOpen -> {
                localState.update { it.copy(isAudioSettingsOpen = event.open) }
            }
            is DubbingStudioUiEvent.SetSpeakerGlossaryOpen -> {
                localState.update { it.copy(isSpeakerGlossaryOpen = event.open) }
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
            is DubbingStudioUiEvent.UpdateAudioConfig -> {
                viewModelScope.launch {
                    dubbingRepository.updateAudioConfig(projectId, event.config)
                        .onSuccess {
                            localState.update { it.copy(isAudioSettingsOpen = false) }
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
            DubbingStudioUiEvent.ShareOutputVideo -> {
                val mp4 = uiState.value.project?.outputVideoPath
                if (mp4.isNullOrBlank()) {
                    _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_no_video)))
                } else {
                    _effects.trySend(DubbingStudioEffect.ShareFile(mp4, "video/mp4", R.string.dubbing_msg_share_video_title))
                }
            }
            DubbingStudioUiEvent.ShareSrtSubtitle -> {
                val srt = uiState.value.project?.outputSrtPath
                if (srt.isNullOrBlank()) {
                    _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_no_srt)))
                } else {
                    _effects.trySend(DubbingStudioEffect.ShareFile(srt, "application/x-subrip", R.string.dubbing_msg_share_srt_title))
                }
            }
        }
    }

    private fun launchPhase1() {
        val state = uiState.value
        if (!state.readiness.isPhase1Ready) {
            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_need_phase1_models)))
            _effects.trySend(DubbingStudioEffect.OpenModelsManager)
            return
        }
        viewModelScope.launch {
            dubbingRepository.runPhase1AnalyzeAndTranslate(projectId)
                .onSuccess { updated ->
                    val firstId = updated.segments.firstOrNull()?.id
                    localState.update { it.copy(selectedSegmentId = firstId) }
                    _effects.trySend(
                        DubbingStudioEffect.ShowMessage(
                            DubbingUiText.Resource(R.string.dubbing_msg_phase1_done, listOf(updated.segments.size))
                        )
                    )
                }
                .onFailure { err ->
                    _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_phase1_err)))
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
        viewModelScope.launch {
            dubbingRepository.runPhase2DubAndRemux(projectId)
                .onSuccess {
                    localState.update { it.copy(previewMode = PreviewAudioMode.DUBBED_IF_AVAILABLE) }
                    _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_phase2_done)))
                }
                .onFailure { err ->
                    _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_phase2_err)))
                }
        }
    }
}
