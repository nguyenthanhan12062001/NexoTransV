package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.ClipTool
import com.nexo.transvideo.feature.dubbing.impl.DockedProcessingBanner
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiEvent
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiState
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.StudioMode
import com.nexo.transvideo.feature.dubbing.impl.studio.timeline.MultiTrackTimeline

/**
 * Dedicated CapCut-style Video Editor layout (works seamlessly in both Portrait and Landscape).
 *
 * Keeps the [VideoPreviewPane] large and unobstructed at all times:
 * - No left vertical rail or 292dp right wall.
 * - Tool parameter panels dock as a full-width bottom drawer above the scrollable bottom toolbar.
 * - Preserves full access to Dubbing workflow sheets (`Lồng tiếng`, `Phụ đề`, `Giọng`, `Âm & AI`).
 */
@Composable
internal fun VideoEditorScreenLayout(
    state: DubbingStudioUiState,
    project: DubbingProject,
    exoPlayer: ExoPlayer?,
    activeClipForPreview: VideoClip?,
    isPlayingDubbedOutput: Boolean,
    sourceAspect: Float,
    totalDurationMs: Long,
    effectiveShowSubtitles: Boolean,
    showSubtitleActionStrip: Boolean,
    defaultTextLabel: String,
    onBack: () -> Unit,
    onOpenWorkflowSetup: () -> Unit,
    onOpenAddClipPicker: () -> Unit,
    onOpenMusicPicker: () -> Unit,
    onOpenLutPicker: () -> Unit,
    onOpenSrtPicker: () -> Unit,
    onRequestThumbnail: (Long) -> Unit,
    onRequestSourceThumbnail: (String, Long) -> Unit,
    onLaunchWithNotificationPrompt: (DubbingStudioUiEvent) -> Unit,
    onToggleOrientation: () -> Unit,
    onEvent: (DubbingStudioUiEvent) -> Unit,
    modifier: Modifier = Modifier,
    useGlPreviewEffects: Boolean = false,
) {
    var showMediaPicker by remember { mutableStateOf(false) }
    var showOverlayPicker by remember { mutableStateOf(false) }
    var showDuplicateChoiceDialog by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isPortrait = maxHeight > maxWidth
        val laneHeight = if (isPortrait) 40.dp else 36.dp
        val maxTimelineHeight = if (isPortrait) {
            (maxHeight * 0.28f).coerceIn(148.dp, 240.dp)
        } else {
            (maxHeight * 0.42f).coerceIn(148.dp, 220.dp)
        }
        val maxDrawerHeight = if (isPortrait) {
            (maxHeight * 0.34f).coerceIn(210.dp, 290.dp)
        } else {
            (maxHeight * 0.44f).coerceIn(155.dp, 220.dp)
        }

        Column(modifier = Modifier.fillMaxSize()) {
            StudioTopBar(
                project = project,
                isBusy = state.progress != null,
                studioMode = StudioMode.EDIT,
                clipCount = state.displayVideoClips.size,
                showReexportBanner = state.needsReexportBanner &&
                    state.progress == null &&
                    state.quotaNotice == null &&
                    state.completionSummary == null,
                compactHeader = isPortrait,
                onBack = onBack,
                onAnalyze = { onLaunchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                onContinueFromSubtitles = {
                    onLaunchWithNotificationPrompt(DubbingStudioUiEvent.ContinueFromSubtitles)
                },
                onDubAndExport = {
                    onLaunchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport)
                },
                onExportEditedVideo = { onEvent(DubbingStudioUiEvent.OpenExportScreen) },
                onReexportBannerAction = { onEvent(DubbingStudioUiEvent.OpenExportScreen) },
                onDismissReexportBanner = { onEvent(DubbingStudioUiEvent.DismissReexportBanner) },
                onSaveGallery = { onEvent(DubbingStudioUiEvent.ExportToGallery) },
                onShareVideo = { onEvent(DubbingStudioUiEvent.ShareOutputVideo) },
                onShareSrt = { onEvent(DubbingStudioUiEvent.ShareSrtSubtitle) },
                onOpenWorkflowSetup = onOpenWorkflowSetup,
            )

            // Dominant, full-width Video Preview
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = if (isPortrait) 4.dp else 10.dp, vertical = 4.dp),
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
                    isCropActive = state.activeClipTool == ClipTool.CROP && state.selectedClip != null,
                    onPreviewCrop = { rect ->
                        state.selectedClipId?.let { id ->
                            onEvent(DubbingStudioUiEvent.PreviewClipCrop(id, rect))
                        }
                    },
                    onCommitCrop = { onEvent(DubbingStudioUiEvent.CommitClipPropertyEdit) },
                    playheadMs = state.playheadMs,
                    isPlaying = state.isPlaying,
                    overlays = project.overlays,
                    selectedOverlayId = state.selectedOverlayId,
                    onSelectOverlay = { onEvent(DubbingStudioUiEvent.SelectOverlay(it)) },
                    onUpdateOverlay = { onEvent(DubbingStudioUiEvent.UpdateOverlay(it)) },
                    onDeleteOverlay = { onEvent(DubbingStudioUiEvent.DeleteOverlay(it)) },
                    useGlPreviewEffects = useGlPreviewEffects,
                    onPreviewClipTransform = { clipId, x, y, scale, rot ->
                        onEvent(DubbingStudioUiEvent.PreviewClipTransform(clipId, x, y, scale, rot))
                    },
                    onCommitClipTransform = { clipId, x, y, scale, rot ->
                        onEvent(DubbingStudioUiEvent.SetClipTransform(clipId, x, y, scale, rot))
                    },
                    onToggleClipTransformKeyframe = { clipId ->
                        onEvent(DubbingStudioUiEvent.ToggleClipTransformKeyframeAtPlayhead(clipId, EasingKind.EASE_IN_OUT))
                    },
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
                showUndoRedo = true,
                canUndo = state.canUndo,
                canRedo = state.canRedo,
                onUndo = { onEvent(DubbingStudioUiEvent.UndoEdit) },
                onRedo = { onEvent(DubbingStudioUiEvent.RedoEdit) },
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

            val activeTool = state.activeClipTool
            if (activeTool != null) {
                ClipToolPanel(
                    tool = activeTool,
                    selectedClip = state.selectedClip,
                    sourceAspect = sourceAspect,
                    canvas = project.canvas,
                    enabled = state.progress == null,
                    isBottomSheet = true,
                    maxDrawerHeight = maxDrawerHeight,
                    onClose = { onEvent(DubbingStudioUiEvent.OpenClipTool(null)) },
                    onPreviewSpeed = { id, spd -> onEvent(DubbingStudioUiEvent.PreviewClipSpeed(id, spd)) },
                    onSetSpeed = { id, spd -> onEvent(DubbingStudioUiEvent.SetClipSpeed(id, spd)) },
                    onPreviewVolume = { id, vol -> onEvent(DubbingStudioUiEvent.PreviewClipVolume(id, vol)) },
                    onPreviewFades = { id, fi, fo -> onEvent(DubbingStudioUiEvent.PreviewClipFades(id, fi, fo)) },
                    onSetCrop = { id, rect -> onEvent(DubbingStudioUiEvent.SetClipCrop(id, rect)) },
                    onCommitPropertyEdit = { onEvent(DubbingStudioUiEvent.CommitClipPropertyEdit) },
                    onSetCanvas = { onEvent(DubbingStudioUiEvent.SetCanvasSpec(it)) },
                    fallbackClip = state.displayVideoClips.firstOrNull(),
                    overlays = project.overlays,
                    selectedOverlayId = state.selectedOverlayId,
                    musicTracks = project.musicTracks,
                    selectedMusicTrackId = state.selectedMusicTrackId,
                    totalDurationMs = totalDurationMs,
                    onSelectOverlay = { onEvent(DubbingStudioUiEvent.SelectOverlay(it)) },
                    onAddTextOverlay = { onEvent(DubbingStudioUiEvent.AddTextOverlay(text = defaultTextLabel)) },
                    onUpdateOverlay = { onEvent(DubbingStudioUiEvent.UpdateOverlay(it)) },
                    onDeleteOverlay = { onEvent(DubbingStudioUiEvent.DeleteOverlay(it)) },
                    onSelectMusicTrack = { onEvent(DubbingStudioUiEvent.SelectMusicTrack(it)) },
                    onAddMusicClick = onOpenMusicPicker,
                    onUpdateMusicTrack = { onEvent(DubbingStudioUiEvent.UpdateMusicTrack(it)) },
                    onDeleteMusicTrack = { onEvent(DubbingStudioUiEvent.DeleteMusicTrack(it)) },
                    onPreviewFilter = { id, filter -> onEvent(DubbingStudioUiEvent.PreviewClipFilter(id, filter)) },
                    onSetFilter = { id, filter -> onEvent(DubbingStudioUiEvent.SetClipFilter(id, filter)) },
                    onSetTransition = { id, tr -> onEvent(DubbingStudioUiEvent.SetClipTransition(id, tr)) },
                    onApplyTransitionToAll = { onEvent(DubbingStudioUiEvent.ApplyTransitionToAll(it)) },
                    onAddSticker = { onEvent(DubbingStudioUiEvent.AddStickerOverlay(it)) },
                    effects = project.effectClips,
                    markers = project.markers,
                    mainTrackMagnet = project.mainTrackMagnet,
                    playheadMs = state.playheadMs,
                    onSetSpeedCurve = { id, curve -> onEvent(DubbingStudioUiEvent.SetClipSpeedCurve(id, curve)) },
                    onSetReversed = { id, rev -> onEvent(DubbingStudioUiEvent.SetClipReversed(id, rev)) },
                    onSetSmoothSlowMo = { id, smooth -> onEvent(DubbingStudioUiEvent.SetClipSmoothSlowMo(id, smooth)) },
                    onSetBlendOpacity = { id, mode, op -> onEvent(DubbingStudioUiEvent.SetClipBlendOpacity(id, mode, op)) },
                    onSetMask = { id, mask -> onEvent(DubbingStudioUiEvent.SetClipMask(id, mask)) },
                    onSetChromaKey = { id, ck -> onEvent(DubbingStudioUiEvent.SetClipChromaKey(id, ck)) },
                    onSetColorAdjustments = { id, adj -> onEvent(DubbingStudioUiEvent.SetClipColorAdjustments(id, adj)) },
                    onImportLutClick = onOpenLutPicker,
                    onAddEffect = { fxId, intensity -> onEvent(DubbingStudioUiEvent.AddEffectClip(fxId, intensity)) },
                    onDeleteEffect = { onEvent(DubbingStudioUiEvent.DeleteEffectClip(it)) },
                    onAddMarkerAtPlayhead = { onEvent(DubbingStudioUiEvent.AddMarkerAtPlayhead) },
                    onDeleteMarker = { onEvent(DubbingStudioUiEvent.DeleteMarker(it)) },
                    onToggleMainTrackMagnet = { onEvent(DubbingStudioUiEvent.ToggleMainTrackMagnet(it)) },
                    onSplitAllAtPlayhead = { onEvent(DubbingStudioUiEvent.SplitAllOverlaysAtPlayhead) },
                    onToggleKeyframeAtPlayhead = { onEvent(DubbingStudioUiEvent.ToggleOverlayKeyframeAtPlayhead(it)) },
                    isDetectingBeats = state.isDetectingBeats,
                    onDetectBeats = { onEvent(DubbingStudioUiEvent.DetectMusicBeats(it)) },
                    selectedClipStartMs = run {
                        val idx = state.displayVideoClips.indexOfFirst { it.id == state.selectedClipId }
                        if (idx >= 0) com.nexo.transvideo.core.common.TimelineMapper.clipStartMs(state.displayVideoClips, idx) else 0L
                    },
                    onToggleClipVolumeKeyframeAtPlayhead = { onEvent(DubbingStudioUiEvent.ToggleClipVolumeKeyframeAtPlayhead(it)) },
                    onSetFreezeHoldMs = { id, holdMs -> onEvent(DubbingStudioUiEvent.SetClipFreezeHoldMs(id, holdMs)) },
                    onToggleMusicAnchor = { onEvent(DubbingStudioUiEvent.ToggleMusicTrackAnchor(it)) },
                    onUpdateEffect = { onEvent(DubbingStudioUiEvent.UpdateEffectClip(it)) },
                    onToggleEffectEnabled = { onEvent(DubbingStudioUiEvent.ToggleEffectEnabled(it)) },
                    onReplaceEffect = { fxId, newType -> onEvent(DubbingStudioUiEvent.ReplaceEffectClip(fxId, newType)) },
                    onToggleEffectKeyframe = { fxId, easing -> onEvent(DubbingStudioUiEvent.ToggleEffectIntensityKeyframe(fxId, easing)) },
                    onSplitMusicTrackAtPlayhead = { onEvent(DubbingStudioUiEvent.SplitMusicTrackAtPlayhead(it)) },
                    onMoveMusicTrack = { id, startMs -> onEvent(DubbingStudioUiEvent.MoveMusicTrack(id, startMs)) },
                    onTrimMusicTrackEnd = { id, durMs -> onEvent(DubbingStudioUiEvent.TrimMusicTrackEnd(id, durMs)) },
                    onAddMediaOverlayClick = { showOverlayPicker = true },
                    onAddAdjustmentOverlay = { onEvent(DubbingStudioUiEvent.AddAdjustmentOverlay) },
                    onSplitOverlayAtPlayhead = { onEvent(DubbingStudioUiEvent.SplitOverlayAtPlayhead(it)) },
                    onBringOverlayForward = { onEvent(DubbingStudioUiEvent.BringOverlayForward(it)) },
                    onSendOverlayBackward = { onEvent(DubbingStudioUiEvent.SendOverlayBackward(it)) },
                    onPromoteOverlayToMainTrack = { onEvent(DubbingStudioUiEvent.PromoteOverlayToMainTrack(it)) },
                    onAutoAlignOverlayToMain = { onEvent(DubbingStudioUiEvent.AutoAlignOverlayToMain(it)) },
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
                    laneHeight = laneHeight,
                    maxViewportHeight = maxTimelineHeight,
                    onRequestThumbnail = onRequestThumbnail,
                    onScrubTo = { onEvent(DubbingStudioUiEvent.ScrubTo(it)) },
                    onSelectSegment = { onEvent(DubbingStudioUiEvent.SelectSegment(it.id, true)) },
                    onZoomChange = { onEvent(DubbingStudioUiEvent.ChangeZoom(it)) },
                    onClearSubtitleLane = { onEvent(DubbingStudioUiEvent.ClearSubtitleLane(it)) },
                    selectedSegmentIds = state.selectedSegmentIdsForRetranslate,
                    onLongPressSegment = { onEvent(DubbingStudioUiEvent.ToggleSegmentMultiSelect(it.id)) },
                    videoClips = state.displayVideoClips,
                    selectedClipId = state.selectedClipId,
                    isEditMode = true,
                    isReorderMode = state.isReorderMode,
                    sourceThumbnails = state.sourceThumbnails,
                    onRequestSourceThumbnail = onRequestSourceThumbnail,
                    onSelectClip = {
                        if (state.isClipMultiSelectMode) {
                            onEvent(DubbingStudioUiEvent.ToggleClipMultiSelect(it))
                        } else {
                            onEvent(DubbingStudioUiEvent.SelectClip(it))
                        }
                    },
                    onEnterReorderMode = { onEvent(DubbingStudioUiEvent.EnterReorderMode) },
                    onExitReorderMode = { onEvent(DubbingStudioUiEvent.ExitReorderMode) },
                    onMoveClip = { fromIdx, toIdx -> onEvent(DubbingStudioUiEvent.MoveClip(fromIdx, toIdx)) },
                    onPreviewTrimStart = { id, ms -> onEvent(DubbingStudioUiEvent.PreviewTrimClipStart(id, ms)) },
                    onPreviewTrimEnd = { id, ms -> onEvent(DubbingStudioUiEvent.PreviewTrimClipEnd(id, ms)) },
                    onCommitTrim = { onEvent(DubbingStudioUiEvent.CommitTrim) },
                    onAddClipClick = { showMediaPicker = true },
                    overlays = state.displayOverlays,
                    selectedOverlayId = state.selectedOverlayId,
                    musicTracks = state.displayMusicTracks,
                    selectedMusicTrackId = state.selectedMusicTrackId,
                    onSelectOverlay = { onEvent(DubbingStudioUiEvent.SelectOverlay(it)) },
                    onSelectMusicTrack = { onEvent(DubbingStudioUiEvent.SelectMusicTrack(it)) },
                    markers = project.markers,
                    mainTrackMagnet = project.mainTrackMagnet,
                    selectedClipIds = state.selectedClipIds,
                    onToggleClipTransformKeyframe = { clipId, easing ->
                        onEvent(DubbingStudioUiEvent.ToggleClipTransformKeyframeAtPlayhead(clipId, easing))
                    },
                    onMoveClipKeyframe = { clipId, oldMs, newMs ->
                        onEvent(DubbingStudioUiEvent.MoveClipKeyframe(clipId, oldMs, newMs))
                    },
                    onSetClipKeyframeEasing = { clipId, relMs, easing ->
                        onEvent(DubbingStudioUiEvent.SetClipKeyframeEasing(clipId, relMs, easing))
                    },
                    onDeleteClipKeyframe = { clipId, relMs ->
                        onEvent(DubbingStudioUiEvent.DeleteClipKeyframe(clipId, relMs))
                    },
                    effectClips = state.displayEffectClips,
                    selectedEffectId = state.selectedEffectId,
                    onSelectEffectClip = { onEvent(DubbingStudioUiEvent.SelectEffectClip(it)) },
                    onPreviewMoveOverlay = { id, startMs ->
                        onEvent(DubbingStudioUiEvent.PreviewMoveOverlay(id, startMs))
                    },
                    onPreviewTrimOverlay = { id, startMs, endMs ->
                        onEvent(DubbingStudioUiEvent.PreviewTrimOverlay(id, startMs, endMs))
                    },
                    onCommitOverlayEdit = { onEvent(DubbingStudioUiEvent.CommitOverlayEdit) },
                    onPreviewMoveMusicTrack = { id, startMs ->
                        onEvent(DubbingStudioUiEvent.PreviewMoveMusicTrack(id, startMs))
                    },
                    onPreviewTrimMusicStart = { id, startMs ->
                        onEvent(DubbingStudioUiEvent.PreviewTrimMusicStart(id, startMs))
                    },
                    onPreviewTrimMusicEnd = { id, durMs ->
                        onEvent(DubbingStudioUiEvent.PreviewTrimMusicEnd(id, durMs))
                    },
                    onCommitMusicEdit = { onEvent(DubbingStudioUiEvent.CommitMusicEdit) },
                    onPreviewMoveEffectClip = { id, startMs ->
                        onEvent(DubbingStudioUiEvent.PreviewMoveEffectClip(id, startMs))
                    },
                    onPreviewTrimEffectClip = { id, startMs, endMs ->
                        onEvent(DubbingStudioUiEvent.PreviewTrimEffectClip(id, startMs, endMs))
                    },
                    onCommitEffectEdit = { onEvent(DubbingStudioUiEvent.CommitEffectEdit) },
                )
            }

            CapCutBottomToolbar(
                studioMode = StudioMode.EDIT,
                enabled = state.progress == null,
                activeSheet = state.activeSheet,
                hasSelectedClip = state.selectedClipId != null,
                canSplitClip = state.canSplitAtPlayhead,
                canDeleteClip = state.displayVideoClips.size > 1,
                activeClipTool = state.activeClipTool,
                isClipFrozen = state.selectedClip?.freezeFrame == true,
                onSelectMode = { onEvent(DubbingStudioUiEvent.SetStudioMode(it)) },
                onOpenSheet = { onEvent(DubbingStudioUiEvent.OpenSheetTab(it)) },
                onEditBackLevel = { onEvent(DubbingStudioUiEvent.ClearClipSelection) },
                onEditAddClip = { showMediaPicker = true },
                onEditSplitClip = { onEvent(DubbingStudioUiEvent.SplitClipAtPlayhead) },
                onEditDeleteClip = { onEvent(DubbingStudioUiEvent.DeleteSelectedClip) },
                onEditDuplicateClip = { showDuplicateChoiceDialog = true },
                onEditOpenTool = { onEvent(DubbingStudioUiEvent.OpenClipTool(it)) },
                onEditRotateClip = { onEvent(DubbingStudioUiEvent.RotateSelectedClip) },
                onEditFlipClip = { onEvent(DubbingStudioUiEvent.ToggleFlipSelectedClipH) },
                onEditToggleFreeze = { onEvent(DubbingStudioUiEvent.ToggleFreezeSelectedClip) },
                isMultiSelectClipsActive = state.isClipMultiSelectMode,
                selectedClipIdsCount = state.selectedClipIds.size,
                onToggleMultiSelectClips = { onEvent(DubbingStudioUiEvent.ToggleClipMultiSelectMode) },
                onBatchDeleteClips = { onEvent(DubbingStudioUiEvent.BatchDeleteSelectedClips) },
                onBatchMuteClips = { onEvent(DubbingStudioUiEvent.BatchSetSelectedClipsVolume(0f)) },
                onBatchSpeed2xClips = { onEvent(DubbingStudioUiEvent.BatchSetSelectedClipsSpeed(2.0f)) },
                onClearMultiSelectClips = { onEvent(DubbingStudioUiEvent.ClearClipMultiSelect) },
                onEditExtractAudio = { onEvent(DubbingStudioUiEvent.ExtractSelectedClipAudio()) },
                onEditSetCoverFrame = { onEvent(DubbingStudioUiEvent.SetCoverFrameAtPlayhead) },
                onEditDemoteClipToOverlay = { onEvent(DubbingStudioUiEvent.DemoteClipToOverlay) },
            )
        }
    }

    if (showMediaPicker) {
        StudioMediaPickerDialog(
            onDismiss = { showMediaPicker = false },
            onConfirmSelection = { items ->
                showMediaPicker = false
                if (items.isNotEmpty()) {
                    onEvent(DubbingStudioUiEvent.AddMediaBatchFromUris(items))
                }
            },
        )
    }

    if (showOverlayPicker) {
        StudioMediaPickerDialog(
            onDismiss = { showOverlayPicker = false },
            onConfirmSelection = { items ->
                showOverlayPicker = false
                items.forEach { (uri, name) ->
                    onEvent(DubbingStudioUiEvent.AddMediaOverlay(uriString = uri, displayName = name))
                }
            },
        )
    }

    if (showDuplicateChoiceDialog) {
        val isDark = NexoTheme.colors.isDark
        val dialogBg = if (isDark) Color(0xFF161B26) else Color(0xFFFFFFFF)
        val tileBg = if (isDark) Color(0xFF1D2433) else Color(0xFFEDF1F7)
        val borderColor = if (isDark) Color(0xFF283145) else Color(0xFFD5DCE8)
        AlertDialog(
            onDismissRequest = { showDuplicateChoiceDialog = false },
            containerColor = dialogBg,
            title = {
                Text(
                    text = stringResource(R.string.dubbing_duplicate_dialog_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.dubbing_duplicate_dialog_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(16.dp))
                            .background(tileBg)
                            .border(1.dp, Color(0xFF7C5CFF).copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                            .clickable(role = Role.Button) {
                                showDuplicateChoiceDialog = false
                                onEvent(DubbingStudioUiEvent.DuplicateSelectedClipAsOverlay)
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                            .testTag("duplicate_choice_as_overlay"),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Brush.linearGradient(listOf(Color(0xFF7C5CFF), Color(0xFF2DD4BF)))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Layers,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.dubbing_duplicate_as_overlay),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(16.dp))
                            .background(tileBg)
                            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
                            .clickable(role = Role.Button) {
                                showDuplicateChoiceDialog = false
                                onEvent(DubbingStudioUiEvent.DuplicateSelectedClip)
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                            .testTag("duplicate_choice_main_track"),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(borderColor.copy(alpha = 0.45f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.dubbing_duplicate_main_track),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { showDuplicateChoiceDialog = false },
                    modifier = Modifier.testTag("duplicate_choice_cancel"),
                ) {
                    Text(text = stringResource(android.R.string.cancel))
                }
            },
            modifier = Modifier.testTag("duplicate_clip_choice_dialog"),
        )
    }
}
