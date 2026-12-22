package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.media.edit.ExportCapabilityReport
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
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.ExportPlatformPreset
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.LayerMask
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.NormalizedRect
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.SpeedCurve
import com.nexo.transvideo.core.model.SubtitleLane
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.core.model.VoiceTuningParams
import com.nexo.transvideo.core.speech.TtsVoiceOption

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
    OVERLAY,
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
    val dismissedReexportRevision: Int? = null,
    val isExportingEditedVideo: Boolean = false,
    val isDetectingBeats: Boolean = false,
    val selectedClipIds: Set<String> = emptySet(),
    val isClipMultiSelectMode: Boolean = false,
    val pendingExportWarning: ExportCapabilityReport? = null,
    val selectedEffectId: String? = null,
    val pendingOverlays: List<OverlayItem>? = null,
    val pendingMusicTracks: List<AudioOverlayTrack>? = null,
    val pendingEffectClips: List<EffectInstance>? = null,
    val isExportScreenOpen: Boolean = false,
    val exportCompletedSuccess: Boolean = false,
    val exportedGalleryUri: String? = null,
) {
    val displayOverlays: List<OverlayItem>
        get() = pendingOverlays ?: project?.overlays.orEmpty()
    val displayMusicTracks: List<AudioOverlayTrack>
        get() = pendingMusicTracks ?: project?.musicTracks.orEmpty()
    val displayEffectClips: List<EffectInstance>
        get() = pendingEffectClips ?: project?.effectClips.orEmpty()
    val hasSelectedClipsForBatch: Boolean get() = selectedClipIds.isNotEmpty()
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
            return proj.editRevision > lastExportedEditRevision &&
                proj.editRevision > 0 &&
                dismissedReexportRevision != proj.editRevision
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
    data class RenameNanoClonedVoice(val voiceId: String, val newName: String) : DubbingStudioUiEvent
    data class DeleteNanoClonedVoice(val voiceId: String) : DubbingStudioUiEvent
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
    data object ConfirmExportWithWarnings : DubbingStudioUiEvent
    data object DismissExportWarning : DubbingStudioUiEvent
    data object DismissReexportBanner : DubbingStudioUiEvent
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
    data class DetectMusicBeats(val trackId: String) : DubbingStudioUiEvent
    data object ToggleClipMultiSelectMode : DubbingStudioUiEvent
    data class ToggleClipMultiSelect(val clipId: String) : DubbingStudioUiEvent
    data object ClearClipMultiSelect : DubbingStudioUiEvent
    data object BatchDeleteSelectedClips : DubbingStudioUiEvent
    data class BatchSetSelectedClipsSpeed(val speed: Float) : DubbingStudioUiEvent
    data class BatchSetSelectedClipsVolume(val volume: Float) : DubbingStudioUiEvent
    data class ExtractSelectedClipAudio(val linkToClip: Boolean = true) : DubbingStudioUiEvent
    data class ToggleMusicTrackAnchor(val trackId: String) : DubbingStudioUiEvent
    data object SetCoverFrameAtPlayhead : DubbingStudioUiEvent
    data object ExportEditedAudioOnly : DubbingStudioUiEvent
    data class SetClipVolumeKeyframes(val clipId: String, val keyframes: List<FloatKeyframe>) : DubbingStudioUiEvent
    data class ToggleClipVolumeKeyframeAtPlayhead(val clipId: String) : DubbingStudioUiEvent
    data class SetClipFreezeHoldMs(val clipId: String, val holdMs: Long) : DubbingStudioUiEvent
    data class PreviewClipTransform(val clipId: String, val posX: Float, val posY: Float, val scale: Float, val rotationDeg: Float) : DubbingStudioUiEvent
    data class SetClipTransform(val clipId: String, val posX: Float, val posY: Float, val scale: Float, val rotationDeg: Float) : DubbingStudioUiEvent
    data class ToggleClipTransformKeyframeAtPlayhead(val clipId: String, val easing: EasingKind = EasingKind.LINEAR) : DubbingStudioUiEvent
    data class MoveClipKeyframe(val clipId: String, val oldRelMs: Long, val newRelMs: Long) : DubbingStudioUiEvent
    data class SetClipKeyframeEasing(val clipId: String, val relMs: Long, val easing: EasingKind) : DubbingStudioUiEvent
    data class DeleteClipKeyframe(val clipId: String, val relMs: Long) : DubbingStudioUiEvent
    data class UpdateEffectClip(val effect: EffectInstance) : DubbingStudioUiEvent
    data class ToggleEffectEnabled(val effectId: String) : DubbingStudioUiEvent
    data class ReplaceEffectClip(val effectId: String, val newEffectTypeId: String) : DubbingStudioUiEvent
    data class ToggleEffectIntensityKeyframe(val effectId: String, val easing: EasingKind = EasingKind.LINEAR) : DubbingStudioUiEvent
    data class SplitMusicTrackAtPlayhead(val trackId: String) : DubbingStudioUiEvent
    data class MoveMusicTrack(val trackId: String, val newStartMs: Long) : DubbingStudioUiEvent
    data class TrimMusicTrackEnd(val trackId: String, val newDurationMs: Long) : DubbingStudioUiEvent
    data class SelectEffectClip(val effectId: String?) : DubbingStudioUiEvent
    data class PreviewMoveOverlay(val overlayId: String, val newStartMs: Long) : DubbingStudioUiEvent
    data class PreviewTrimOverlay(val overlayId: String, val newStartMs: Long, val newEndMs: Long) : DubbingStudioUiEvent
    data object CommitOverlayEdit : DubbingStudioUiEvent
    data class PreviewMoveMusicTrack(val trackId: String, val newStartMs: Long) : DubbingStudioUiEvent
    data class PreviewTrimMusicStart(val trackId: String, val newStartMs: Long) : DubbingStudioUiEvent
    data class PreviewTrimMusicEnd(val trackId: String, val newDurationMs: Long) : DubbingStudioUiEvent
    data object CommitMusicEdit : DubbingStudioUiEvent
    data class PreviewMoveEffectClip(val effectId: String, val newStartMs: Long) : DubbingStudioUiEvent
    data class PreviewTrimEffectClip(val effectId: String, val newStartMs: Long, val newEndMs: Long) : DubbingStudioUiEvent
    data object CommitEffectEdit : DubbingStudioUiEvent
    data class AddMediaBatchFromUris(val items: List<Pair<String, String>>) : DubbingStudioUiEvent
    data class AddMediaOverlay(val uriString: String, val displayName: String = "") : DubbingStudioUiEvent
    data object AddAdjustmentOverlay : DubbingStudioUiEvent
    data class SplitOverlayAtPlayhead(val overlayId: String) : DubbingStudioUiEvent
    data class BringOverlayForward(val overlayId: String) : DubbingStudioUiEvent
    data class SendOverlayBackward(val overlayId: String) : DubbingStudioUiEvent
    data class PromoteOverlayToMainTrack(val overlayId: String) : DubbingStudioUiEvent
    data object DemoteClipToOverlay : DubbingStudioUiEvent
    data object DuplicateSelectedClipAsOverlay : DubbingStudioUiEvent
    data class AutoAlignOverlayToMain(
        val overlayId: String,
        val matchCanvasFrame: Boolean = true,
    ) : DubbingStudioUiEvent
    data object OpenExportScreen : DubbingStudioUiEvent
    data object CloseExportScreen : DubbingStudioUiEvent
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

internal data class LocalStudioState(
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
    val dismissedReexportRevision: Int? = null,
    val isExportingEditedVideo: Boolean = false,
    val isDetectingBeats: Boolean = false,
    val selectedClipIds: Set<String> = emptySet(),
    val isClipMultiSelectActive: Boolean = false,
    val pendingExportWarning: ExportCapabilityReport? = null,
    val selectedEffectId: String? = null,
    val pendingOverlays: List<OverlayItem>? = null,
    val pendingMusicTracks: List<AudioOverlayTrack>? = null,
    val pendingEffectClips: List<EffectInstance>? = null,
    val isExportScreenOpen: Boolean = false,
    val exportCompletedSuccess: Boolean = false,
    val exportedGalleryUri: String? = null,
)
