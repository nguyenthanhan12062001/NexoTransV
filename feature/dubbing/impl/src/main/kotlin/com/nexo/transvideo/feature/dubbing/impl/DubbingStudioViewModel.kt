package com.nexo.transvideo.feature.dubbing.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.transvideo.core.common.DictionaryJsonCodec
import com.nexo.transvideo.core.common.EditOps
import com.nexo.transvideo.core.common.EditResult
import com.nexo.transvideo.core.common.ImportedDictionary
import com.nexo.transvideo.core.common.SrtExporter
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.BlendModeKind
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.ChromaKeySpec
import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.ExportPlatformPreset
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.LayerMask
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.MediaSource
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.NormalizedRect
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.SpeedCurve
import com.nexo.transvideo.core.model.SubtitleLane
import com.nexo.transvideo.core.model.TextStyleSpec
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.Track
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.core.model.VoiceTuningParams
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.speech.TtsVoiceOption
import com.nexo.transvideo.core.translate.KiloApiException
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.settings.api.AppSettings
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import java.util.UUID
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

enum class StudioMode {
    DUB,
    EDIT,
}

enum class ClipTool {
    SPEED,
    VOLUME,
    CROP,
    CANVAS,
    BACKGROUND,
    TEXT,
    MUSIC,
    FILTER,
    TRANSITION,
    EFFECTS,
    LAYER_MASK,
    COLOR_GRADE,
}

const val VIRTUAL_MAIN_CLIP_ID = "main_1"
const val VIRTUAL_MAIN_ORIGIN_ID = "orig_main_1"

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
    val sourceThumbnails: Map<String, String> = emptyMap(),
    val studioMode: StudioMode = StudioMode.DUB,
    val selectedClipId: String? = null,
    val selectedOverlayId: String? = null,
    val selectedMusicTrackId: String? = null,
    val activeClipTool: ClipTool? = null,
    val isReorderMode: Boolean = false,
    val pendingTrimClips: List<VideoClip>? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val lastExportedEditRevision: Int = 0,
    val isExportingEditedVideo: Boolean = false,
) {
    val isMultiSelectMode: Boolean get() = selectedSegmentIdsForRetranslate.isNotEmpty()
    val isAudioSettingsOpen: Boolean get() = activeSheet == StudioSheetTab.AUDIO_AI
    val isSpeakerGlossaryOpen: Boolean get() = activeSheet == StudioSheetTab.VOICES_DICT
    val isSubtitlesExportOpen: Boolean get() = activeSheet == StudioSheetTab.SUBTITLES_EXPORT

    val displayVideoClips: List<VideoClip>
        get() {
            pendingTrimClips?.let { return it }
            val proj = project ?: return emptyList()
            if (proj.videoClips.isNotEmpty()) return proj.videoClips
            if (proj.durationMs <= 0L) return emptyList()
            return listOf(
                VideoClip(
                    id = VIRTUAL_MAIN_CLIP_ID,
                    originId = VIRTUAL_MAIN_ORIGIN_ID,
                    sourceId = MAIN_SOURCE_ID,
                    srcStartMs = 0L,
                    srcEndMs = proj.durationMs,
                ),
            )
        }

    val selectedClip: VideoClip?
        get() = displayVideoClips.firstOrNull { it.id == selectedClipId }

    val canSplitAtPlayhead: Boolean
        get() {
            val clips = displayVideoClips
            val selId = selectedClipId ?: return false
            val idx = clips.indexOfFirst { it.id == selId }
            if (idx < 0) return false
            val startMs = TimelineMapper.clipStartMs(clips, idx)
            val endMs = startMs + clips[idx].timelineDurationMs
            return playheadMs >= startMs + VideoClip.MIN_CLIP_DURATION_MS &&
                playheadMs <= endMs - VideoClip.MIN_CLIP_DURATION_MS
        }

    val needsReexportBanner: Boolean
        get() {
            val proj = project ?: return false
            return proj.editRevision > lastExportedEditRevision && proj.editRevision > 0
        }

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
    data class SetStudioMode(val mode: StudioMode) : DubbingStudioUiEvent
    data class SelectClip(val clipId: String) : DubbingStudioUiEvent
    data object ClearClipSelection : DubbingStudioUiEvent
    data object EnterReorderMode : DubbingStudioUiEvent
    data object ExitReorderMode : DubbingStudioUiEvent
    data object SplitClipAtPlayhead : DubbingStudioUiEvent
    data class PreviewTrimClipStart(val clipId: String, val newSrcStartMs: Long) : DubbingStudioUiEvent
    data class PreviewTrimClipEnd(val clipId: String, val newSrcEndMs: Long) : DubbingStudioUiEvent
    data object CommitTrim : DubbingStudioUiEvent
    data object CancelTrimPreview : DubbingStudioUiEvent
    data object DeleteSelectedClip : DubbingStudioUiEvent
    data object DuplicateSelectedClip : DubbingStudioUiEvent
    data class MoveClip(val fromIndex: Int, val toIndex: Int) : DubbingStudioUiEvent
    data class AddClipFromUri(val uriString: String, val displayName: String = "") : DubbingStudioUiEvent
    data object UndoEdit : DubbingStudioUiEvent
    data object RedoEdit : DubbingStudioUiEvent
    data object ExportEditedVideo : DubbingStudioUiEvent
    data class OpenClipTool(val tool: ClipTool?) : DubbingStudioUiEvent
    data class PreviewClipSpeed(val clipId: String, val speed: Float) : DubbingStudioUiEvent
    data class SetClipSpeed(val clipId: String, val speed: Float) : DubbingStudioUiEvent
    data class PreviewClipVolume(val clipId: String, val volume: Float) : DubbingStudioUiEvent
    data class PreviewClipFades(val clipId: String, val fadeInMs: Long, val fadeOutMs: Long) : DubbingStudioUiEvent
    data class PreviewClipCrop(val clipId: String, val crop: NormalizedRect?) : DubbingStudioUiEvent
    data class SetClipCrop(val clipId: String, val crop: NormalizedRect?) : DubbingStudioUiEvent
    data object CommitClipPropertyEdit : DubbingStudioUiEvent
    data object CancelClipPropertyPreview : DubbingStudioUiEvent
    data object RotateSelectedClip : DubbingStudioUiEvent
    data object ToggleFlipSelectedClipH : DubbingStudioUiEvent
    data object ToggleFlipSelectedClipV : DubbingStudioUiEvent
    data object ToggleFreezeSelectedClip : DubbingStudioUiEvent
    data class SetCanvasSpec(val canvas: CanvasSpec) : DubbingStudioUiEvent
    data class SelectOverlay(val overlayId: String?) : DubbingStudioUiEvent
    data class AddTextOverlay(val text: String = "", val x: Float = 0.5f, val y: Float = 0.82f) : DubbingStudioUiEvent
    data class UpdateOverlay(val item: OverlayItem) : DubbingStudioUiEvent
    data class DeleteOverlay(val overlayId: String) : DubbingStudioUiEvent
    data class SelectMusicTrack(val trackId: String?) : DubbingStudioUiEvent
    data class AddMusicTrack(val uriString: String, val displayName: String, val durationMs: Long = 0L) : DubbingStudioUiEvent
    data class UpdateMusicTrack(val track: AudioOverlayTrack) : DubbingStudioUiEvent
    data class DeleteMusicTrack(val trackId: String) : DubbingStudioUiEvent
    data class PreviewClipFilter(val clipId: String, val filter: ClipFilter) : DubbingStudioUiEvent
    data class SetClipFilter(val clipId: String, val filter: ClipFilter) : DubbingStudioUiEvent
    data class SetClipTransition(val clipId: String, val transition: ClipTransition) : DubbingStudioUiEvent
    data class ApplyTransitionToAll(val transition: ClipTransition) : DubbingStudioUiEvent
    data class SetClipSpeedCurve(val clipId: String, val speedCurve: SpeedCurve?) : DubbingStudioUiEvent
    data class SetClipReversed(val clipId: String, val reversed: Boolean) : DubbingStudioUiEvent
    data class SetClipSmoothSlowMo(val clipId: String, val enabled: Boolean) : DubbingStudioUiEvent
    data class SetClipFilterIntensity(val clipId: String, val intensity: Float) : DubbingStudioUiEvent
    data class SetClipBlendOpacity(val clipId: String, val blendMode: BlendModeKind, val opacity: Float) : DubbingStudioUiEvent
    data class SetClipMask(val clipId: String, val mask: LayerMask?) : DubbingStudioUiEvent
    data class SetClipChromaKey(val clipId: String, val chromaKey: ChromaKeySpec?) : DubbingStudioUiEvent
    data class SetClipColorAdjustments(val clipId: String, val adjustments: ColorAdjustments?) : DubbingStudioUiEvent
    data class AddEffectClip(val effectId: String, val intensity: Float) : DubbingStudioUiEvent
    data class DeleteEffectClip(val effectId: String) : DubbingStudioUiEvent
    data object AddMarkerAtPlayhead : DubbingStudioUiEvent
    data class DeleteMarker(val markerId: String) : DubbingStudioUiEvent
    data class ToggleMainTrackMagnet(val enabled: Boolean) : DubbingStudioUiEvent
    data object SplitAllOverlaysAtPlayhead : DubbingStudioUiEvent
    data class ToggleOverlayKeyframeAtPlayhead(val overlay: OverlayItem) : DubbingStudioUiEvent
    data class AddStickerOverlay(val glyph: String) : DubbingStudioUiEvent
    data class ApplyExportPlatformPreset(val preset: ExportPlatformPreset) : DubbingStudioUiEvent
    data class UpdateExportConfig(val config: VideoExportConfig) : DubbingStudioUiEvent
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
    val sourceThumbnails: Map<String, String> = emptyMap(),
    val studioMode: StudioMode = StudioMode.DUB,
    val selectedClipId: String? = null,
    val selectedOverlayId: String? = null,
    val selectedMusicTrackId: String? = null,
    val activeClipTool: ClipTool? = null,
    val isReorderMode: Boolean = false,
    val pendingTrimClips: List<VideoClip>? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val lastExportedEditRevision: Int? = null,
    val isExportingEditedVideo: Boolean = false,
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
    private val undoStack = EditUndoStack(maxDepth = 50)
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
            isExportingEditedVideo = local.isExportingEditedVideo,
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
                localState.update {
                    it.copy(
                        studioMode = StudioMode.DUB,
                        selectedClipId = null,
                        activeClipTool = null,
                        isReorderMode = false,
                        selectedSegmentId = event.segmentId,
                    )
                }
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
            is DubbingStudioUiEvent.SetStudioMode -> {
                localState.update {
                    it.copy(
                        studioMode = event.mode,
                        isReorderMode = if (event.mode == StudioMode.DUB) false else it.isReorderMode,
                        selectedClipId = if (event.mode == StudioMode.DUB) null else it.selectedClipId,
                        selectedOverlayId = if (event.mode == StudioMode.DUB) null else it.selectedOverlayId,
                        selectedMusicTrackId = if (event.mode == StudioMode.DUB) null else it.selectedMusicTrackId,
                        activeClipTool = if (event.mode == StudioMode.DUB) null else it.activeClipTool,
                        pendingTrimClips = if (event.mode == StudioMode.DUB) null else it.pendingTrimClips,
                    )
                }
            }
            is DubbingStudioUiEvent.SelectClip -> {
                localState.update {
                    val keepTool = it.activeClipTool?.takeIf { tool ->
                        tool != ClipTool.CANVAS &&
                            tool != ClipTool.BACKGROUND &&
                            tool != ClipTool.TEXT &&
                            tool != ClipTool.MUSIC &&
                            tool != ClipTool.EFFECTS
                    }
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedClipId = event.clipId,
                        activeClipTool = keepTool,
                        selectedSegmentId = null,
                        selectedSegmentIdsForRetranslate = emptySet(),
                    )
                }
            }
            DubbingStudioUiEvent.ClearClipSelection -> {
                localState.update {
                    val keepTool = it.activeClipTool?.takeIf { tool ->
                        tool == ClipTool.CANVAS ||
                            tool == ClipTool.BACKGROUND ||
                            tool == ClipTool.TEXT ||
                            tool == ClipTool.MUSIC ||
                            tool == ClipTool.FILTER ||
                            tool == ClipTool.EFFECTS ||
                            tool == ClipTool.COLOR_GRADE
                    }
                    it.copy(
                        selectedClipId = null,
                        activeClipTool = keepTool,
                        isReorderMode = false,
                        pendingTrimClips = null,
                    )
                }
            }
            DubbingStudioUiEvent.EnterReorderMode -> {
                localState.update {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        activeClipTool = null,
                        isReorderMode = true,
                    )
                }
            }
            DubbingStudioUiEvent.ExitReorderMode -> {
                localState.update { it.copy(isReorderMode = false) }
            }
            DubbingStudioUiEvent.SplitClipAtPlayhead -> handleSplitClipAtPlayhead()
            is DubbingStudioUiEvent.PreviewTrimClipStart -> handlePreviewTrimStart(event.clipId, event.newSrcStartMs)
            is DubbingStudioUiEvent.PreviewTrimClipEnd -> handlePreviewTrimEnd(event.clipId, event.newSrcEndMs)
            DubbingStudioUiEvent.CommitTrim -> handleCommitTrim()
            DubbingStudioUiEvent.CancelTrimPreview -> localState.update { it.copy(pendingTrimClips = null) }
            DubbingStudioUiEvent.DeleteSelectedClip -> handleDeleteSelectedClip()
            DubbingStudioUiEvent.DuplicateSelectedClip -> handleDuplicateSelectedClip()
            is DubbingStudioUiEvent.MoveClip -> handleMoveClip(event.fromIndex, event.toIndex)
            is DubbingStudioUiEvent.AddClipFromUri -> handleAddClipFromUri(event.uriString, event.displayName)
            DubbingStudioUiEvent.UndoEdit -> handleUndoEdit()
            DubbingStudioUiEvent.RedoEdit -> handleRedoEdit()
            DubbingStudioUiEvent.ExportEditedVideo -> launchExportEditedVideo()
            is DubbingStudioUiEvent.OpenClipTool -> handleOpenClipTool(event.tool)
            is DubbingStudioUiEvent.PreviewClipSpeed -> handlePreviewClipSpeed(event.clipId, event.speed)
            is DubbingStudioUiEvent.SetClipSpeed -> handleSetClipSpeed(event.clipId, event.speed)
            is DubbingStudioUiEvent.PreviewClipVolume -> handlePreviewClipVolume(event.clipId, event.volume)
            is DubbingStudioUiEvent.PreviewClipFades -> handlePreviewClipFades(event.clipId, event.fadeInMs, event.fadeOutMs)
            is DubbingStudioUiEvent.PreviewClipCrop -> handlePreviewClipCrop(event.clipId, event.crop)
            is DubbingStudioUiEvent.SetClipCrop -> handleSetClipCrop(event.clipId, event.crop)
            DubbingStudioUiEvent.CommitClipPropertyEdit -> handleCommitTrim()
            DubbingStudioUiEvent.CancelClipPropertyPreview -> localState.update { it.copy(pendingTrimClips = null) }
            DubbingStudioUiEvent.RotateSelectedClip -> handleRotateSelectedClip()
            DubbingStudioUiEvent.ToggleFlipSelectedClipH -> handleToggleFlipSelectedClip(horizontal = true)
            DubbingStudioUiEvent.ToggleFlipSelectedClipV -> handleToggleFlipSelectedClip(horizontal = false)
            DubbingStudioUiEvent.ToggleFreezeSelectedClip -> handleToggleFreezeSelectedClip()
            is DubbingStudioUiEvent.SetCanvasSpec -> handleSetCanvasSpec(event.canvas)
            is DubbingStudioUiEvent.SelectOverlay -> {
                localState.update {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedOverlayId = event.overlayId,
                        activeClipTool = if (event.overlayId != null) ClipTool.TEXT else it.activeClipTool,
                    )
                }
            }
            is DubbingStudioUiEvent.AddTextOverlay -> handleAddTextOverlay(event.text, event.x, event.y)
            is DubbingStudioUiEvent.UpdateOverlay -> handleUpdateOverlay(event.item)
            is DubbingStudioUiEvent.DeleteOverlay -> handleDeleteOverlay(event.overlayId)
            is DubbingStudioUiEvent.SelectMusicTrack -> {
                localState.update {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedMusicTrackId = event.trackId,
                        activeClipTool = if (event.trackId != null) ClipTool.MUSIC else it.activeClipTool,
                    )
                }
            }
            is DubbingStudioUiEvent.AddMusicTrack -> handleAddMusicTrack(event.uriString, event.displayName, event.durationMs)
            is DubbingStudioUiEvent.UpdateMusicTrack -> handleUpdateMusicTrack(event.track)
            is DubbingStudioUiEvent.DeleteMusicTrack -> handleDeleteMusicTrack(event.trackId)
            is DubbingStudioUiEvent.PreviewClipFilter -> handlePreviewClipFilter(event.clipId, event.filter)
            is DubbingStudioUiEvent.SetClipFilter -> handleSetClipFilter(event.clipId, event.filter)
            is DubbingStudioUiEvent.SetClipTransition -> handleSetClipTransition(event.clipId, event.transition)
            is DubbingStudioUiEvent.ApplyTransitionToAll -> handleApplyTransitionToAll(event.transition)
            is DubbingStudioUiEvent.SetClipSpeedCurve -> handleSetClipSpeedCurve(event.clipId, event.speedCurve)
            is DubbingStudioUiEvent.SetClipReversed -> handleSetClipReversed(event.clipId, event.reversed)
            is DubbingStudioUiEvent.SetClipSmoothSlowMo -> handleSetClipSmoothSlowMo(event.clipId, event.enabled)
            is DubbingStudioUiEvent.SetClipFilterIntensity -> handleSetClipFilterIntensity(event.clipId, event.intensity)
            is DubbingStudioUiEvent.SetClipBlendOpacity -> handleSetClipBlendOpacity(event.clipId, event.blendMode, event.opacity)
            is DubbingStudioUiEvent.SetClipMask -> handleSetClipMask(event.clipId, event.mask)
            is DubbingStudioUiEvent.SetClipChromaKey -> handleSetClipChromaKey(event.clipId, event.chromaKey)
            is DubbingStudioUiEvent.SetClipColorAdjustments -> handleSetClipColorAdjustments(event.clipId, event.adjustments)
            is DubbingStudioUiEvent.AddEffectClip -> handleAddEffectClip(event.effectId, event.intensity)
            is DubbingStudioUiEvent.DeleteEffectClip -> handleDeleteEffectClip(event.effectId)
            DubbingStudioUiEvent.AddMarkerAtPlayhead -> handleAddMarkerAtPlayhead()
            is DubbingStudioUiEvent.DeleteMarker -> handleDeleteMarker(event.markerId)
            is DubbingStudioUiEvent.ToggleMainTrackMagnet -> handleToggleMainTrackMagnet(event.enabled)
            DubbingStudioUiEvent.SplitAllOverlaysAtPlayhead -> handleSplitAllOverlaysAtPlayhead()
            is DubbingStudioUiEvent.ToggleOverlayKeyframeAtPlayhead -> handleToggleOverlayKeyframeAtPlayhead(event.overlay)
            is DubbingStudioUiEvent.AddStickerOverlay -> handleAddStickerOverlay(event.glyph)
            is DubbingStudioUiEvent.ApplyExportPlatformPreset -> handleApplyExportPlatformPreset(event.preset)
            is DubbingStudioUiEvent.UpdateExportConfig -> handleUpdateExportConfig(event.config)
        }
    }

    private fun currentSnapshot(proj: DubbingProject): ProjectEditSnapshot {
        val baseClips = proj.videoClips.ifEmpty {
            listOf(
                VideoClip(
                    id = VIRTUAL_MAIN_CLIP_ID,
                    originId = VIRTUAL_MAIN_ORIGIN_ID,
                    sourceId = MAIN_SOURCE_ID,
                    srcStartMs = 0L,
                    srcEndMs = proj.durationMs.coerceAtLeast(VideoClip.MIN_CLIP_DURATION_MS),
                ),
            )
        }
        val baseSources = if (proj.mediaSources.any { it.id == MAIN_SOURCE_ID } || proj.sourceUriString.isBlank()) {
            proj.mediaSources
        } else {
            listOf(
                MediaSource(
                    id = MAIN_SOURCE_ID,
                    uriString = proj.sourceUriString,
                    displayName = proj.title,
                    durationMs = proj.durationMs,
                    width = proj.width,
                    height = proj.height,
                    hasAudio = true,
                ),
            ) + proj.mediaSources
        }
        return ProjectEditSnapshot(
            videoClips = baseClips,
            mediaSources = baseSources,
            segments = proj.segments,
            importedSegments = proj.importedSegments,
            canvas = proj.canvas,
            overlays = proj.overlays,
            musicTracks = proj.musicTracks,
            exportConfig = proj.exportConfig,
            markers = proj.markers,
            effectClips = proj.effectClips,
            mainTrackMagnet = proj.mainTrackMagnet,
        )
    }

    private fun commitEdit(
        proj: DubbingProject,
        nextClips: List<VideoClip>,
        nextSegments: List<DubSegment>,
        nextImported: List<DubSegment>,
        nextSelectedClipId: String? = localState.value.selectedClipId,
        seekAfterMs: Long? = null,
        nextCanvas: CanvasSpec = proj.canvas,
        nextOverlays: List<OverlayItem> = proj.overlays,
        nextMusicTracks: List<AudioOverlayTrack> = proj.musicTracks,
        nextExportConfig: VideoExportConfig = proj.exportConfig,
        nextTracks: List<Track> = proj.tracks,
        nextMarkers: List<TimelineMarker> = proj.markers,
        nextEffectClips: List<EffectInstance> = proj.effectClips,
        nextMainTrackMagnet: Boolean = proj.mainTrackMagnet,
        nextCoverFrameMs: Long = proj.coverFrameMs,
        nextSubtitleTextStyle: TextStyleSpec? = proj.subtitleTextStyle,
    ) {
        val before = currentSnapshot(proj)
        undoStack.pushBeforeEdit(before)
        localState.update {
            it.copy(
                pendingTrimClips = null,
                canUndo = undoStack.canUndo,
                canRedo = undoStack.canRedo,
                selectedClipId = nextSelectedClipId,
                lastExportedEditRevision = it.lastExportedEditRevision ?: proj.editRevision,
            )
        }
        viewModelScope.launch {
            dubbingRepository.saveProjectEdit(
                projectId = projectId,
                videoClips = nextClips,
                mediaSources = before.mediaSources,
                segments = nextSegments,
                importedSegments = nextImported,
                canvas = nextCanvas,
                overlays = nextOverlays,
                musicTracks = nextMusicTracks,
                exportConfig = nextExportConfig,
                tracks = nextTracks,
                markers = nextMarkers,
                effectClips = nextEffectClips,
                mainTrackMagnet = nextMainTrackMagnet,
                coverFrameMs = nextCoverFrameMs,
                subtitleTextStyle = nextSubtitleTextStyle,
            ).onSuccess { updated ->
                val maxDur = updated.durationMs.coerceAtLeast(0L)
                val targetPlayhead = (seekAfterMs ?: localState.value.playheadMs).coerceIn(0L, maxDur)
                localState.update {
                    it.copy(
                        playheadMs = targetPlayhead,
                        canUndo = undoStack.canUndo,
                        canRedo = undoStack.canRedo,
                    )
                }
                if (seekAfterMs != null) {
                    _effects.trySend(DubbingStudioEffect.SeekPlayer(targetPlayhead))
                }
                _effects.trySend(DubbingStudioEffect.TriggerHaptic)
            }.onFailure { err ->
                undoStack.popUndo(before)
                localState.update {
                    it.copy(
                        canUndo = undoStack.canUndo,
                        canRedo = undoStack.canRedo,
                    )
                }
                _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_add_clip_err)))
            }
        }
    }

    private fun handleSplitClipAtPlayhead() {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val selId = localState.value.selectedClipId
        if (selId == null) {
            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_need_clip_err)))
            return
        }
        val clips = snapshot.videoClips
        val idx = clips.indexOfFirst { it.id == selId }
        if (idx < 0) return
        val startMs = TimelineMapper.clipStartMs(clips, idx)
        val endMs = startMs + clips[idx].timelineDurationMs
        val atMs = localState.value.playheadMs
        if (atMs < startMs + VideoClip.MIN_CLIP_DURATION_MS || atMs > endMs - VideoClip.MIN_CLIP_DURATION_MS) {
            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_split_too_short)))
            return
        }
        val leftId = "clip_${UUID.randomUUID().toString().take(8)}"
        val rightId = "clip_${UUID.randomUUID().toString().take(8)}"
        val result = EditOps.split(
            clips = clips,
            segments = snapshot.segments,
            importedSegments = snapshot.importedSegments,
            atTimelineMs = atMs,
            leftId = leftId,
            rightId = rightId,
        )
        if (result.clips == clips) return
        commitEdit(proj, result.clips, result.segments, result.importedSegments, nextSelectedClipId = rightId)
    }

    private fun handlePreviewTrimStart(clipId: String, newSrcStartMs: Long) {
        val proj = uiState.value.project ?: return
        val base = localState.value.pendingTrimClips ?: currentSnapshot(proj).videoClips
        val res = EditOps.trimStart(base, emptyList(), emptyList(), clipId, newSrcStartMs)
        if (res.clips != base) {
            localState.update { it.copy(pendingTrimClips = res.clips) }
        }
    }

    private fun handlePreviewTrimEnd(clipId: String, newSrcEndMs: Long) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val base = localState.value.pendingTrimClips ?: snapshot.videoClips
        val clip = base.firstOrNull { it.id == clipId } ?: return
        val maxSrc = snapshot.mediaSources.firstOrNull { it.id == clip.sourceId }?.durationMs
            ?.takeIf { it > 0L } ?: proj.durationMs
        val res = EditOps.trimEnd(base, emptyList(), emptyList(), clipId, newSrcEndMs, maxSrc)
        if (res.clips != base) {
            localState.update { it.copy(pendingTrimClips = res.clips) }
        }
    }

    private fun handleCommitTrim() {
        val pending = localState.value.pendingTrimClips ?: return
        val proj = uiState.value.project ?: run {
            localState.update { it.copy(pendingTrimClips = null) }
            return
        }
        val snapshot = currentSnapshot(proj)
        if (pending == snapshot.videoClips) {
            localState.update { it.copy(pendingTrimClips = null) }
            return
        }
        val remappedPrimary = com.nexo.transvideo.core.common.RemapSegments.remapSegments(
            snapshot.videoClips,
            pending,
            snapshot.segments,
        )
        val remappedImported = com.nexo.transvideo.core.common.RemapSegments.remapSegments(
            snapshot.videoClips,
            pending,
            snapshot.importedSegments,
        )
        commitEdit(proj, pending, remappedPrimary, remappedImported)
    }

    private fun handleDeleteSelectedClip() {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val selId = localState.value.selectedClipId ?: run {
            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_need_clip_err)))
            return
        }
        if (snapshot.videoClips.size <= 1) {
            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_delete_last_clip_err)))
            return
        }
        val deletedIdx = snapshot.videoClips.indexOfFirst { it.id == selId }
        val result = EditOps.deleteClip(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, selId)
        if (result.clips == snapshot.videoClips) return
        val nextSel = result.clips.getOrNull(deletedIdx.coerceAtMost(result.clips.lastIndex))?.id
        commitEdit(proj, result.clips, result.segments, result.importedSegments, nextSelectedClipId = nextSel)
    }

    private fun handleDuplicateSelectedClip() {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val selId = localState.value.selectedClipId ?: run {
            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_need_clip_err)))
            return
        }
        val newClipId = "clip_${UUID.randomUUID().toString().take(8)}"
        val newOriginId = "orig_${UUID.randomUUID().toString().take(8)}"
        val result = EditOps.duplicateClip(
            clips = snapshot.videoClips,
            segments = snapshot.segments,
            importedSegments = snapshot.importedSegments,
            clipId = selId,
            newClipId = newClipId,
            newOriginId = newOriginId,
        )
        if (result.clips == snapshot.videoClips) return
        if (TimelineMapper.totalDurationMs(result.clips) > VideoClip.MAX_TIMELINE_DURATION_MS) {
            _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_max_duration_err, listOf(30))))
            return
        }
        commitEdit(proj, result.clips, result.segments, result.importedSegments, nextSelectedClipId = newClipId)
    }

    private fun handleMoveClip(fromIndex: Int, toIndex: Int) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val result = EditOps.moveClip(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, fromIndex, toIndex)
        if (result.clips == snapshot.videoClips) return
        commitEdit(proj, result.clips, result.segments, result.importedSegments)
    }

    private fun handleAddClipFromUri(uriString: String, displayName: String) {
        val proj = uiState.value.project ?: return
        val before = currentSnapshot(proj)
        undoStack.pushBeforeEdit(before)
        localState.update {
            it.copy(
                canUndo = undoStack.canUndo,
                canRedo = undoStack.canRedo,
                lastExportedEditRevision = it.lastExportedEditRevision ?: proj.editRevision,
            )
        }
        viewModelScope.launch {
            dubbingRepository.addMediaSourceAndClip(
                projectId = projectId,
                videoUriString = uriString,
                displayName = displayName,
                insertAtTimelineMs = null,
            ).onSuccess { updated ->
                val addedId = updated.videoClips.lastOrNull()?.id
                localState.update {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedClipId = addedId,
                        canUndo = undoStack.canUndo,
                        canRedo = undoStack.canRedo,
                    )
                }
                _effects.trySend(DubbingStudioEffect.TriggerHaptic)
            }.onFailure { err ->
                undoStack.popUndo(before)
                localState.update {
                    it.copy(
                        canUndo = undoStack.canUndo,
                        canRedo = undoStack.canRedo,
                    )
                }
                _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_add_clip_err)))
            }
        }
    }

    private fun handleUndoEdit() {
        val proj = uiState.value.project ?: return
        val current = currentSnapshot(proj)
        val target = undoStack.popUndo(current) ?: return
        localState.update {
            it.copy(
                pendingTrimClips = null,
                canUndo = undoStack.canUndo,
                canRedo = undoStack.canRedo,
                lastExportedEditRevision = it.lastExportedEditRevision ?: proj.editRevision,
            )
        }
        viewModelScope.launch {
            dubbingRepository.restoreEditSnapshot(projectId, target)
                .onSuccess { updated ->
                    val maxDur = updated.durationMs.coerceAtLeast(0L)
                    localState.update {
                        it.copy(
                            playheadMs = it.playheadMs.coerceIn(0L, maxDur),
                            selectedClipId = it.selectedClipId?.takeIf { id -> updated.videoClips.any { c -> c.id == id } },
                        )
                    }
                    _effects.trySend(DubbingStudioEffect.TriggerHaptic)
                }
                .onFailure { err ->
                    _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_add_clip_err)))
                }
        }
    }

    private fun handleRedoEdit() {
        val proj = uiState.value.project ?: return
        val current = currentSnapshot(proj)
        val target = undoStack.popRedo(current) ?: return
        localState.update {
            it.copy(
                pendingTrimClips = null,
                canUndo = undoStack.canUndo,
                canRedo = undoStack.canRedo,
                lastExportedEditRevision = it.lastExportedEditRevision ?: proj.editRevision,
            )
        }
        viewModelScope.launch {
            dubbingRepository.restoreEditSnapshot(projectId, target)
                .onSuccess { updated ->
                    val maxDur = updated.durationMs.coerceAtLeast(0L)
                    localState.update {
                        it.copy(
                            playheadMs = it.playheadMs.coerceIn(0L, maxDur),
                            selectedClipId = it.selectedClipId?.takeIf { id -> updated.videoClips.any { c -> c.id == id } },
                        )
                    }
                    _effects.trySend(DubbingStudioEffect.TriggerHaptic)
                }
                .onFailure { err ->
                    _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_add_clip_err)))
                }
        }
    }

    private fun launchExportEditedVideo() {
        if (localState.value.isExportingEditedVideo) return
        localState.update { it.copy(isExportingEditedVideo = true, isProgressMinimized = false) }
        viewModelScope.launch {
            try {
                dubbingRepository.exportEditedVideoOnly(projectId)
                    .onSuccess { updated ->
                        localState.update { it.copy(lastExportedEditRevision = updated.editRevision) }
                        _effects.trySend(DubbingStudioEffect.TriggerHaptic)
                        _effects.trySend(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_export_done)))
                    }
                    .onFailure { err ->
                        _effects.trySend(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_export_err)))
                    }
            } finally {
                localState.update { it.copy(isExportingEditedVideo = false) }
            }
        }
    }

    private fun handleOpenClipTool(tool: ClipTool?) {
        localState.update { current ->
            val toggled = if (tool != null && current.activeClipTool == tool) null else tool
            current.copy(
                studioMode = if (toggled != null) StudioMode.EDIT else current.studioMode,
                activeClipTool = toggled,
                isReorderMode = if (toggled != null) false else current.isReorderMode,
            )
        }
    }

    private fun handlePreviewClipSpeed(clipId: String, speed: Float) {
        val proj = uiState.value.project ?: return
        val base = localState.value.pendingTrimClips ?: currentSnapshot(proj).videoClips
        val res = EditOps.setSpeed(base, emptyList(), emptyList(), clipId, speed)
        if (res.clips != base) {
            localState.update { it.copy(pendingTrimClips = res.clips) }
        }
    }

    private fun handleSetClipSpeed(clipId: String, speed: Float) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val res = EditOps.setSpeed(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, clipId, speed)
        if (res.clips == snapshot.videoClips) return
        commitEdit(proj, res.clips, res.segments, res.importedSegments)
    }

    private fun handlePreviewClipVolume(clipId: String, volume: Float) {
        val proj = uiState.value.project ?: return
        val base = localState.value.pendingTrimClips ?: currentSnapshot(proj).videoClips
        val res = EditOps.setVolume(base, emptyList(), emptyList(), clipId, volume)
        if (res.clips != base) {
            localState.update { it.copy(pendingTrimClips = res.clips) }
        }
    }

    private fun handlePreviewClipFades(clipId: String, fadeInMs: Long, fadeOutMs: Long) {
        val proj = uiState.value.project ?: return
        val base = localState.value.pendingTrimClips ?: currentSnapshot(proj).videoClips
        val res = EditOps.setFades(base, emptyList(), emptyList(), clipId, fadeInMs, fadeOutMs)
        if (res.clips != base) {
            localState.update { it.copy(pendingTrimClips = res.clips) }
        }
    }

    private fun handlePreviewClipCrop(clipId: String, crop: NormalizedRect?) {
        val proj = uiState.value.project ?: return
        val base = localState.value.pendingTrimClips ?: currentSnapshot(proj).videoClips
        val res = EditOps.setCrop(base, emptyList(), emptyList(), clipId, crop)
        if (res.clips != base) {
            localState.update { it.copy(pendingTrimClips = res.clips) }
        }
    }

    private fun handleSetClipCrop(clipId: String, crop: NormalizedRect?) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val res = EditOps.setCrop(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, clipId, crop)
        if (res.clips == snapshot.videoClips) return
        commitEdit(proj, res.clips, res.segments, res.importedSegments)
    }

    private fun handleRotateSelectedClip() {
        val proj = uiState.value.project ?: return
        val selId = localState.value.selectedClipId ?: return
        val snapshot = currentSnapshot(proj)
        val current = snapshot.videoClips.firstOrNull { it.id == selId } ?: return
        val nextRot = (current.rotationDegrees + 90) % 360
        val res = EditOps.setRotation(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, selId, nextRot)
        if (res.clips == snapshot.videoClips) return
        commitEdit(proj, res.clips, res.segments, res.importedSegments)
    }

    private fun handleToggleFlipSelectedClip(horizontal: Boolean) {
        val proj = uiState.value.project ?: return
        val selId = localState.value.selectedClipId ?: return
        val snapshot = currentSnapshot(proj)
        val current = snapshot.videoClips.firstOrNull { it.id == selId } ?: return
        val res = EditOps.setFlip(
            clips = snapshot.videoClips,
            segments = snapshot.segments,
            importedSegments = snapshot.importedSegments,
            clipId = selId,
            flipH = if (horizontal) !current.flipH else current.flipH,
            flipV = if (!horizontal) !current.flipV else current.flipV,
        )
        if (res.clips == snapshot.videoClips) return
        commitEdit(proj, res.clips, res.segments, res.importedSegments)
    }

    private fun handleToggleFreezeSelectedClip() {
        val proj = uiState.value.project ?: return
        val selId = localState.value.selectedClipId ?: return
        val snapshot = currentSnapshot(proj)
        val current = snapshot.videoClips.firstOrNull { it.id == selId } ?: return
        val res = EditOps.setFreezeFrame(
            clips = snapshot.videoClips,
            segments = snapshot.segments,
            importedSegments = snapshot.importedSegments,
            clipId = selId,
            freeze = !current.freezeFrame,
        )
        if (res.clips == snapshot.videoClips) return
        commitEdit(proj, res.clips, res.segments, res.importedSegments)
    }

    private fun handleSetCanvasSpec(canvas: CanvasSpec) {
        val proj = uiState.value.project ?: return
        if (proj.canvas == canvas) return
        val snapshot = currentSnapshot(proj)
        commitEdit(
            proj = proj,
            nextClips = snapshot.videoClips,
            nextSegments = snapshot.segments,
            nextImported = snapshot.importedSegments,
            nextCanvas = canvas,
        )
    }

    private fun handleAddTextOverlay(text: String, x: Float, y: Float) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val totalDur = TimelineMapper.totalDurationMs(snapshot.videoClips).coerceAtLeast(3_000L)
        val startMs = localState.value.playheadMs.coerceIn(0L, (totalDur - 500L).coerceAtLeast(0L))
        val endMs = (startMs + 3_000L).coerceAtMost(totalDur)
        val item = OverlayItem(
            id = "ov_${UUID.randomUUID().toString().take(8)}",
            kind = OverlayKind.TEXT,
            text = text.ifBlank { "Tiêu đề mới" },
            startMs = startMs,
            endMs = endMs,
            x = x.coerceIn(0.05f, 0.95f),
            y = y.coerceIn(0.05f, 0.95f),
        )
        val nextOverlays = EditOps.addOverlay(snapshot.overlays, item)
        localState.update {
            it.copy(
                studioMode = StudioMode.EDIT,
                selectedOverlayId = item.id,
                activeClipTool = ClipTool.TEXT,
            )
        }
        commitEdit(
            proj = proj,
            nextClips = snapshot.videoClips,
            nextSegments = snapshot.segments,
            nextImported = snapshot.importedSegments,
            nextOverlays = nextOverlays,
        )
    }

    private fun handleUpdateOverlay(item: OverlayItem) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val nextOverlays = EditOps.updateOverlay(snapshot.overlays, item)
        if (nextOverlays == snapshot.overlays) return
        commitEdit(
            proj = proj,
            nextClips = snapshot.videoClips,
            nextSegments = snapshot.segments,
            nextImported = snapshot.importedSegments,
            nextOverlays = nextOverlays,
        )
    }

    private fun handleDeleteOverlay(overlayId: String) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val nextOverlays = EditOps.deleteOverlay(snapshot.overlays, overlayId)
        if (nextOverlays == snapshot.overlays) return
        localState.update {
            it.copy(selectedOverlayId = nextOverlays.firstOrNull()?.id)
        }
        commitEdit(
            proj = proj,
            nextClips = snapshot.videoClips,
            nextSegments = snapshot.segments,
            nextImported = snapshot.importedSegments,
            nextOverlays = nextOverlays,
        )
    }

    private fun handleAddMusicTrack(uriString: String, displayName: String, durationMs: Long) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val track = AudioOverlayTrack(
            id = "mus_${UUID.randomUUID().toString().take(8)}",
            uriString = uriString,
            displayName = displayName.ifBlank { "Music" },
            startMs = localState.value.playheadMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
        )
        val nextTracks = snapshot.musicTracks + track
        localState.update {
            it.copy(
                studioMode = StudioMode.EDIT,
                selectedMusicTrackId = track.id,
                activeClipTool = ClipTool.MUSIC,
            )
        }
        commitEdit(
            proj = proj,
            nextClips = snapshot.videoClips,
            nextSegments = snapshot.segments,
            nextImported = snapshot.importedSegments,
            nextMusicTracks = nextTracks,
        )
    }

    private fun handleUpdateMusicTrack(track: AudioOverlayTrack) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val nextTracks = snapshot.musicTracks.map { if (it.id == track.id) track else it }
        if (nextTracks == snapshot.musicTracks) return
        commitEdit(
            proj = proj,
            nextClips = snapshot.videoClips,
            nextSegments = snapshot.segments,
            nextImported = snapshot.importedSegments,
            nextMusicTracks = nextTracks,
        )
    }

    private fun handleDeleteMusicTrack(trackId: String) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val nextTracks = snapshot.musicTracks.filterNot { it.id == trackId }
        if (nextTracks == snapshot.musicTracks) return
        localState.update {
            it.copy(selectedMusicTrackId = nextTracks.firstOrNull()?.id)
        }
        commitEdit(
            proj = proj,
            nextClips = snapshot.videoClips,
            nextSegments = snapshot.segments,
            nextImported = snapshot.importedSegments,
            nextMusicTracks = nextTracks,
        )
    }

    private fun handlePreviewClipFilter(clipId: String, filter: ClipFilter) {
        val proj = uiState.value.project ?: return
        val base = localState.value.pendingTrimClips ?: currentSnapshot(proj).videoClips
        val res = EditOps.setFilter(base, emptyList(), emptyList(), clipId, filter)
        if (res.clips != base) {
            localState.update { it.copy(pendingTrimClips = res.clips) }
        }
    }

    private fun handleSetClipFilter(clipId: String, filter: ClipFilter) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val res = EditOps.setFilter(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, clipId, filter)
        if (res.clips == snapshot.videoClips) return
        commitEdit(proj, res.clips, res.segments, res.importedSegments)
    }

    private fun handleSetClipTransition(clipId: String, transition: ClipTransition) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val res = EditOps.setTransitionIn(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, clipId, transition)
        if (res.clips == snapshot.videoClips) return
        commitEdit(proj, res.clips, res.segments, res.importedSegments)
    }

    private fun handleUpdateExportConfig(config: VideoExportConfig) {
        val proj = uiState.value.project ?: return
        val normalized = if (!config.burnInSubtitles && config.burnInBilingual) {
            config.copy(burnInBilingual = false)
        } else {
            config
        }
        if (proj.exportConfig == normalized) return
        val snapshot = currentSnapshot(proj)
        commitEdit(
            proj = proj,
            nextClips = snapshot.videoClips,
            nextSegments = snapshot.segments,
            nextImported = snapshot.importedSegments,
            nextExportConfig = normalized,
        )
    }

    private fun commitClipTransform(
        transform: (ProjectEditSnapshot) -> EditResult,
    ) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val res = transform(snapshot)
        if (res.clips == snapshot.videoClips) return
        commitEdit(proj, res.clips, res.segments, res.importedSegments)
    }

    private fun handleApplyTransitionToAll(transition: ClipTransition) =
        commitClipTransform { EditOps.applyTransitionToAll(it.videoClips, it.segments, it.importedSegments, transition) }

    private fun handleSetClipSpeedCurve(clipId: String, speedCurve: SpeedCurve?) =
        commitClipTransform { EditOps.setSpeedCurve(it.videoClips, it.segments, it.importedSegments, clipId, speedCurve) }

    private fun handleSetClipReversed(clipId: String, reversed: Boolean) =
        commitClipTransform { EditOps.setReversed(it.videoClips, it.segments, it.importedSegments, clipId, reversed) }

    private fun handleSetClipSmoothSlowMo(clipId: String, enabled: Boolean) =
        commitClipTransform { EditOps.setSmoothSlowMo(it.videoClips, it.segments, it.importedSegments, clipId, enabled) }

    private fun handleSetClipFilterIntensity(clipId: String, intensity: Float) =
        commitClipTransform { EditOps.setFilterIntensity(it.videoClips, it.segments, it.importedSegments, clipId, intensity) }

    private fun handleSetClipBlendOpacity(clipId: String, blendMode: BlendModeKind, opacity: Float) =
        commitClipTransform { EditOps.setBlendMode(it.videoClips, it.segments, it.importedSegments, clipId, blendMode, opacity) }

    private fun handleSetClipMask(clipId: String, mask: LayerMask?) =
        commitClipTransform { EditOps.setMask(it.videoClips, it.segments, it.importedSegments, clipId, mask) }

    private fun handleSetClipChromaKey(clipId: String, chromaKey: ChromaKeySpec?) =
        commitClipTransform { EditOps.setChromaKey(it.videoClips, it.segments, it.importedSegments, clipId, chromaKey) }

    private fun handleSetClipColorAdjustments(clipId: String, adjustments: ColorAdjustments?) =
        commitClipTransform { EditOps.setColorAdjustments(it.videoClips, it.segments, it.importedSegments, clipId, adjustments) }

    private fun handleAddEffectClip(effectId: String, intensity: Float) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val totalDur = TimelineMapper.totalDurationMs(snapshot.videoClips).coerceAtLeast(3_000L)
        val startMs = localState.value.playheadMs.coerceIn(0L, (totalDur - 500L).coerceAtLeast(0L))
        val endMs = (startMs + 3_000L).coerceAtMost(totalDur)
        val effect = EffectInstance(
            id = "fx_${UUID.randomUUID().toString().take(8)}",
            effectId = effectId,
            startMs = startMs,
            endMs = endMs,
            intensity = intensity.coerceIn(0f, 1f),
        )
        val nextEffects = EditOps.addEffectClip(snapshot.effectClips, effect)
        commitEdit(proj, snapshot.videoClips, snapshot.segments, snapshot.importedSegments, nextEffectClips = nextEffects)
    }

    private fun handleDeleteEffectClip(effectId: String) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val nextEffects = EditOps.deleteEffectClip(snapshot.effectClips, effectId)
        if (nextEffects == snapshot.effectClips) return
        commitEdit(proj, snapshot.videoClips, snapshot.segments, snapshot.importedSegments, nextEffectClips = nextEffects)
    }

    private fun handleAddMarkerAtPlayhead() {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val tMs = localState.value.playheadMs.coerceAtLeast(0L)
        val marker = TimelineMarker(
            id = "mk_${UUID.randomUUID().toString().take(8)}",
            tMs = tMs,
            label = "M${snapshot.markers.size + 1}",
        )
        val nextMarkers = EditOps.addMarker(snapshot.markers, marker)
        commitEdit(proj, snapshot.videoClips, snapshot.segments, snapshot.importedSegments, nextMarkers = nextMarkers)
    }

    private fun handleDeleteMarker(markerId: String) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val nextMarkers = EditOps.deleteMarker(snapshot.markers, markerId)
        if (nextMarkers == snapshot.markers) return
        commitEdit(proj, snapshot.videoClips, snapshot.segments, snapshot.importedSegments, nextMarkers = nextMarkers)
    }

    private fun handleToggleMainTrackMagnet(enabled: Boolean) {
        val proj = uiState.value.project ?: return
        if (proj.mainTrackMagnet == enabled) return
        val snapshot = currentSnapshot(proj)
        commitEdit(proj, snapshot.videoClips, snapshot.segments, snapshot.importedSegments, nextMainTrackMagnet = enabled)
    }

    private fun handleSplitAllOverlaysAtPlayhead() {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val nextOverlays = EditOps.splitAllOverlays(snapshot.overlays, localState.value.playheadMs)
        if (nextOverlays == snapshot.overlays) return
        commitEdit(proj, snapshot.videoClips, snapshot.segments, snapshot.importedSegments, nextOverlays = nextOverlays)
    }

    private fun handleToggleOverlayKeyframeAtPlayhead(overlay: OverlayItem) {
        val relMs = (localState.value.playheadMs - overlay.startMs).coerceAtLeast(0L)
        val exists = overlay.keyframesScale.any { kotlin.math.abs(it.tMs - relMs) <= 50L }
        val nextKfs = if (exists) {
            EditOps.deleteFloatKeyframe(overlay.keyframesScale, relMs, toleranceMs = 50L)
        } else {
            EditOps.addOrUpdateFloatKeyframe(overlay.keyframesScale, FloatKeyframe(tMs = relMs, value = overlay.scale), toleranceMs = 50L)
        }
        handleUpdateOverlay(overlay.copy(keyframesScale = nextKfs))
    }

    private fun handleAddStickerOverlay(glyph: String) {
        val proj = uiState.value.project ?: return
        val snapshot = currentSnapshot(proj)
        val totalDur = TimelineMapper.totalDurationMs(snapshot.videoClips).coerceAtLeast(3_000L)
        val startMs = localState.value.playheadMs.coerceIn(0L, (totalDur - 500L).coerceAtLeast(0L))
        val endMs = (startMs + 2_500L).coerceAtMost(totalDur)
        val item = OverlayItem(
            id = "stk_${UUID.randomUUID().toString().take(8)}",
            kind = OverlayKind.STICKER,
            text = glyph,
            startMs = startMs,
            endMs = endMs,
            x = 0.5f,
            y = 0.5f,
            fontSizeSp = 40f,
            bgColorArgb = 0x00000000,
        )
        val nextOverlays = EditOps.addOverlay(snapshot.overlays, item)
        localState.update { it.copy(studioMode = StudioMode.EDIT, selectedOverlayId = item.id, activeClipTool = ClipTool.TEXT) }
        commitEdit(proj, snapshot.videoClips, snapshot.segments, snapshot.importedSegments, nextOverlays = nextOverlays)
    }

    private fun handleApplyExportPlatformPreset(preset: ExportPlatformPreset) {
        val proj = uiState.value.project ?: return
        if (preset == ExportPlatformPreset.CUSTOM) return
        val snapshot = currentSnapshot(proj)
        val nextCanvas = proj.canvas.copy(aspect = preset.aspect)
        val nextExport = proj.exportConfig.copy(
            maxHeight = preset.maxHeight,
            fps = preset.fps,
            videoBitrateKbps = preset.bitrateKbps,
        )
        commitEdit(
            proj = proj,
            nextClips = snapshot.videoClips,
            nextSegments = snapshot.segments,
            nextImported = snapshot.importedSegments,
            nextCanvas = nextCanvas,
            nextExportConfig = nextExport,
        )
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
                            lastExportedEditRevision = updated.editRevision,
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
