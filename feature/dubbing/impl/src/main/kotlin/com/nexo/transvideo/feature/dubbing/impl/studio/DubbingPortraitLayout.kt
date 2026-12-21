package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.feature.dubbing.impl.DockedProcessingBanner
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiEvent
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiState
import com.nexo.transvideo.feature.dubbing.impl.StudioMode
import com.nexo.transvideo.feature.dubbing.impl.studio.timeline.MultiTrackTimeline

/**
 * Portrait-mode layout for the original Translation & Dubbing workflow.
 * Preserves all dubbing features while keeping the video preview large and vertical-friendly.
 */
@Composable
internal fun DubbingPortraitLayout(
    state: DubbingStudioUiState,
    project: DubbingProject,
    exoPlayer: ExoPlayer?,
    activeClipForPreview: VideoClip?,
    isPlayingDubbedOutput: Boolean,
    totalDurationMs: Long,
    effectiveShowSubtitles: Boolean,
    showSubtitleActionStrip: Boolean,
    onBack: () -> Unit,
    onOpenWorkflowSetup: () -> Unit,
    onOpenSrtPicker: () -> Unit,
    onRequestThumbnail: (Long) -> Unit,
    onRequestSourceThumbnail: (String, Long) -> Unit,
    onLaunchWithNotificationPrompt: (DubbingStudioUiEvent) -> Unit,
    onRequestRetranslateSelected: () -> Unit,
    onClearRetranslateDialog: () -> Unit,
    onToggleOrientation: () -> Unit,
    onEvent: (DubbingStudioUiEvent) -> Unit,
    modifier: Modifier = Modifier,
    useGlPreviewEffects: Boolean = false,
) {
    var showDialogueDrawer by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val maxTimelineHeight = (maxHeight * 0.26f).coerceIn(140.dp, 220.dp)
        val drawerHeight = (maxHeight * 0.34f).coerceIn(220.dp, 310.dp)

        Column(modifier = Modifier.fillMaxSize()) {
            StudioTopBar(
                project = project,
                isBusy = state.progress != null,
                studioMode = StudioMode.DUB,
                clipCount = state.displayVideoClips.size,
                showReexportBanner = state.needsReexportBanner &&
                    state.progress == null &&
                    state.quotaNotice == null &&
                    state.completionSummary == null,
                compactHeader = true,
                onBack = onBack,
                onAnalyze = { onLaunchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                onContinueFromSubtitles = {
                    onLaunchWithNotificationPrompt(DubbingStudioUiEvent.ContinueFromSubtitles)
                },
                onDubAndExport = {
                    onLaunchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport)
                },
                onExportEditedVideo = { onEvent(DubbingStudioUiEvent.OpenExportScreen) },
                onReexportBannerAction = {
                    if (project.segments.isNotEmpty()) {
                        onLaunchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport)
                    } else {
                        onEvent(DubbingStudioUiEvent.OpenExportScreen)
                    }
                },
                onDismissReexportBanner = { onEvent(DubbingStudioUiEvent.DismissReexportBanner) },
                onOpenEditor = { onEvent(DubbingStudioUiEvent.SetStudioMode(StudioMode.EDIT)) },
                onSaveGallery = { onEvent(DubbingStudioUiEvent.ExportToGallery) },
                onShareVideo = { onEvent(DubbingStudioUiEvent.ShareOutputVideo) },
                onShareSrt = { onEvent(DubbingStudioUiEvent.ShareSrtSubtitle) },
                onOpenWorkflowSetup = onOpenWorkflowSetup,
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            ) {
                VideoPreviewPane(
                    project = project,
                    exoPlayer = exoPlayer,
                    previewMode = state.previewMode,
                    hasSynthesizedClips = state.hasSynthesizedClips,
                    liveDubOverlayEnabled = state.liveDubOverlayEnabled,
                    subtitleText = state.subtitleAtPlayhead?.translatedText,
                    onToggleAudioMode = { onEvent(DubbingStudioUiEvent.TogglePreviewAudioMode) },
                    onToggleLiveOverlay = { onEvent(DubbingStudioUiEvent.ToggleLiveDubOverlay) },
                    canvas = project.canvas,
                    activeClip = if (isPlayingDubbedOutput) null else activeClipForPreview,
                    isCropActive = false,
                    onPreviewCrop = {},
                    onCommitCrop = {},
                    playheadMs = state.playheadMs,
                    isPlaying = state.isPlaying,
                    overlays = project.overlays,
                    selectedOverlayId = state.selectedOverlayId,
                    onSelectOverlay = { onEvent(DubbingStudioUiEvent.SelectOverlay(it)) },
                    onUpdateOverlay = { onEvent(DubbingStudioUiEvent.UpdateOverlay(it)) },
                    onDeleteOverlay = { onEvent(DubbingStudioUiEvent.DeleteOverlay(it)) },
                    useGlPreviewEffects = useGlPreviewEffects,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            state.progress?.let { progress ->
                if (state.isProgressMinimized) {
                    DockedProcessingBanner(
                        progress = progress,
                        onExpand = { onEvent(DubbingStudioUiEvent.ToggleProgressMinimized) },
                        onCancel = { onEvent(DubbingStudioUiEvent.CancelPipeline) },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
            }

            TransportBar(
                playheadMs = state.playheadMs,
                durationMs = totalDurationMs,
                isPlaying = state.isPlaying,
                onTogglePlayPause = { onEvent(DubbingStudioUiEvent.TogglePlayPause) },
                onSeekRelative = { onEvent(DubbingStudioUiEvent.SeekRelative(it)) },
                onZoomChange = { onEvent(DubbingStudioUiEvent.ChangeZoom(it)) },
                onToggleOrientation = onToggleOrientation,
            )

            if (showSubtitleActionStrip) {
                SubtitlePauseActionStrip(
                    hasOriginal = project.segments.isNotEmpty(),
                    hasImported = project.importedSegments.isNotEmpty(),
                    isBusy = state.progress != null,
                    onExportSourceSrt = { onEvent(DubbingStudioUiEvent.ExportSourceSrtToDevice) },
                    onImportSrt = onOpenSrtPicker,
                    onContinue = { onLaunchWithNotificationPrompt(DubbingStudioUiEvent.ContinueFromSubtitles) },
                )
            }

            if (showDialogueDrawer) {
                SegmentInspector(
                    state = state,
                    project = project,
                    compact = true,
                    fillWidth = true,
                    onAnalyze = { onLaunchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                    onToggleAutoTranslate = { onEvent(DubbingStudioUiEvent.ToggleAutoTranslate(it)) },
                    onSelectSegment = { onEvent(DubbingStudioUiEvent.SelectSegment(it.id, true)) },
                    onOpenEditSheet = { onEvent(DubbingStudioUiEvent.OpenEditSegment(it.id)) },
                    onSaveInlineEdit = { seg, newText ->
                        onEvent(
                            DubbingStudioUiEvent.SaveSegmentEdit(
                                seg.id,
                                newText,
                                seg.isMuted,
                                closeEditSheet = false,
                            )
                        )
                    },
                    onUpdateSpeaker = { seg, sp -> onEvent(DubbingStudioUiEvent.UpdateSegmentSpeaker(seg.id, sp)) },
                    onSetSegmentSpeed = { seg, spd -> onEvent(DubbingStudioUiEvent.SetSegmentSpeed(seg.id, spd)) },
                    onAudition = { onEvent(DubbingStudioUiEvent.AuditionSegmentTts(it.id)) },
                    onMergeWithNext = { onEvent(DubbingStudioUiEvent.MergeSegmentWithNext(it.id)) },
                    onToggleMute = { onEvent(DubbingStudioUiEvent.ToggleMuteSegment(it)) },
                    onToggleMultiSelect = { onEvent(DubbingStudioUiEvent.ToggleSegmentMultiSelect(it.id)) },
                    onSelectReviewForRetranslate = { onEvent(DubbingStudioUiEvent.SelectReviewSegmentsForRetranslate) },
                    onSelectAllForRetranslate = { onEvent(DubbingStudioUiEvent.SelectAllSegmentsForRetranslate) },
                    onClearMultiSelect = {
                        onClearRetranslateDialog()
                        onEvent(DubbingStudioUiEvent.ClearSegmentMultiSelect)
                    },
                    onRequestRetranslateSelected = onRequestRetranslateSelected,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(drawerHeight)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            } else {
                MultiTrackTimeline(
                    durationMs = totalDurationMs,
                    playheadMs = state.playheadMs,
                    pxPerSec = state.pxPerSec,
                    waveform = state.waveform,
                    segments = project.segments,
                    importedSegments = project.importedSegments,
                    showImportedSubtitleLane = project.importedSegments.isNotEmpty(),
                    selectedSegmentId = state.selectedSegmentId,
                    thumbnails = state.thumbnails,
                    showSubtitleLane = effectiveShowSubtitles,
                    laneHeight = 38.dp,
                    maxViewportHeight = maxTimelineHeight,
                    onRequestThumbnail = onRequestThumbnail,
                    onScrubTo = { onEvent(DubbingStudioUiEvent.ScrubTo(it)) },
                    onSelectSegment = {
                        onEvent(DubbingStudioUiEvent.SelectSegment(it.id, true))
                        showDialogueDrawer = true
                    },
                    onZoomChange = { onEvent(DubbingStudioUiEvent.ChangeZoom(it)) },
                    onClearSubtitleLane = { onEvent(DubbingStudioUiEvent.ClearSubtitleLane(it)) },
                    selectedSegmentIds = state.selectedSegmentIdsForRetranslate,
                    onLongPressSegment = { onEvent(DubbingStudioUiEvent.ToggleSegmentMultiSelect(it.id)) },
                    videoClips = state.displayVideoClips,
                    selectedClipId = state.selectedClipId,
                    isEditMode = false,
                    isReorderMode = false,
                    sourceThumbnails = state.sourceThumbnails,
                    onRequestSourceThumbnail = onRequestSourceThumbnail,
                    onSelectClip = {},
                    onEnterReorderMode = {},
                    onExitReorderMode = {},
                    onMoveClip = { _, _ -> },
                    onPreviewTrimStart = { _, _ -> },
                    onPreviewTrimEnd = { _, _ -> },
                    onCommitTrim = {},
                    onAddClipClick = {},
                    overlays = state.displayOverlays,
                    selectedOverlayId = state.selectedOverlayId,
                    musicTracks = state.displayMusicTracks,
                    selectedMusicTrackId = state.selectedMusicTrackId,
                    onSelectOverlay = { onEvent(DubbingStudioUiEvent.SelectOverlay(it)) },
                    onSelectMusicTrack = { onEvent(DubbingStudioUiEvent.SelectMusicTrack(it)) },
                    markers = project.markers,
                    mainTrackMagnet = project.mainTrackMagnet,
                    effectClips = state.displayEffectClips,
                    selectedEffectId = state.selectedEffectId,
                )
            }

            CapCutBottomToolbar(
                studioMode = StudioMode.DUB,
                enabled = state.progress == null,
                activeSheet = state.activeSheet,
                hasSelectedClip = false,
                canSplitClip = false,
                canDeleteClip = false,
                activeClipTool = null,
                isClipFrozen = false,
                isDialogueDrawerOpen = showDialogueDrawer,
                onSelectMode = { onEvent(DubbingStudioUiEvent.SetStudioMode(it)) },
                onToggleDialogueDrawer = {
                    if (state.activeSheet != null) {
                        onEvent(DubbingStudioUiEvent.OpenSheetTab(null))
                        showDialogueDrawer = true
                    } else {
                        showDialogueDrawer = !showDialogueDrawer
                    }
                },
                onOpenSheet = { onEvent(DubbingStudioUiEvent.OpenSheetTab(it)) },
                onEditBackLevel = {},
                onEditAddClip = {},
                onEditSplitClip = {},
                onEditDeleteClip = {},
                onEditDuplicateClip = {},
                onEditOpenTool = {},
                onEditRotateClip = {},
                onEditFlipClip = {},
                onEditToggleFreeze = {},
            )
        }
    }
}
