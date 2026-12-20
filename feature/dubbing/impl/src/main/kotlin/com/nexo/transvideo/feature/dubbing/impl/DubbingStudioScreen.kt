package com.nexo.transvideo.feature.dubbing.impl

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.media.edit.HevcEncoderSupport
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.feature.dubbing.impl.studio.ClipToolPanel
import com.nexo.transvideo.feature.dubbing.impl.studio.SegmentInspector
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioFloatingOverlaysAndDialogs
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioToolRail
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioTopBar
import com.nexo.transvideo.feature.dubbing.impl.studio.SubtitlePauseActionStrip
import com.nexo.transvideo.feature.dubbing.impl.studio.TransportBar
import com.nexo.transvideo.feature.dubbing.impl.studio.VideoPreviewPane
import com.nexo.transvideo.feature.dubbing.impl.studio.rememberStudioPickers
import com.nexo.transvideo.feature.dubbing.impl.studio.rememberSyncedStudioPlayer
import com.nexo.transvideo.feature.dubbing.impl.studio.timeline.MultiTrackTimeline
import java.io.File

@OptIn(UnstableApi::class)
@Composable
fun DubbingStudioScreen(
    viewModel: DubbingStudioViewModel,
    onBack: () -> Unit,
    onOpenModelsManager: () -> Unit,
    onOpenWorkflowSetup: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var showRetranslateDialog by remember { mutableStateOf(false) }

    val pickers = rememberStudioPickers(
        context = context,
        snackbarHostState = snackbarHostState,
        state = state,
        onEvent = viewModel::onEvent,
    )
    val showHevcOption = remember { HevcEncoderSupport.hasHardwareHevcEncoder() }

    // Compose invokes the LAST registered enabled BackHandler first.
    // Priority (highest → lowest): isReorderMode → activeClipTool → selectedClipId → isMultiSelectMode → onBack
    BackHandler(onBack = onBack)
    BackHandler(enabled = state.isMultiSelectMode) {
        showRetranslateDialog = false
        viewModel.onEvent(DubbingStudioUiEvent.ClearSegmentMultiSelect)
    }
    BackHandler(
        enabled = state.studioMode == StudioMode.EDIT &&
            state.selectedClipId != null &&
            state.activeClipTool == null &&
            !state.isReorderMode,
    ) {
        viewModel.onEvent(DubbingStudioUiEvent.ClearClipSelection)
    }
    BackHandler(enabled = state.activeClipTool != null && !state.isReorderMode) {
        viewModel.onEvent(DubbingStudioUiEvent.OpenClipTool(null))
    }
    BackHandler(enabled = state.isReorderMode) {
        viewModel.onEvent(DubbingStudioUiEvent.ExitReorderMode)
    }

    val project = state.project
    val isPlayingDubbedOutput = remember(
        project?.outputVideoPath,
        state.previewMode,
        state.liveDubOverlayEnabled,
    ) {
        val outputPath = project?.outputVideoPath
        !state.liveDubOverlayEnabled &&
            state.previewMode == PreviewAudioMode.DUBBED_IF_AVAILABLE &&
            !outputPath.isNullOrBlank() &&
            File(outputPath).exists()
    }
    val activeVideoUri = remember(
        project?.sourceUriString,
        project?.mediaSources,
        project?.outputVideoPath,
        isPlayingDubbedOutput,
    ) {
        if (isPlayingDubbedOutput) {
            Uri.fromFile(File(project!!.outputVideoPath!!))
        } else {
            project?.resolveSourceUri()?.let { Uri.parse(it) }
        }
    }
    val activeClipsForPlayer = remember(project?.videoClips, isPlayingDubbedOutput) {
        if (isPlayingDubbedOutput) emptyList() else project?.videoClips.orEmpty()
    }

    val exoPlayer = rememberSyncedStudioPlayer(
        context = context,
        viewModel = viewModel,
        state = state,
        project = project,
        activeVideoUri = activeVideoUri,
        activeClipsForPlayer = activeClipsForPlayer,
        snackbarHostState = snackbarHostState,
        haptic = haptic,
        onOpenModelsManager = onOpenModelsManager,
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
    ) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.displayCutout),
        ) {
            if (project == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.dubbing_loading_project),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                var userToggledSubtitleLane by remember { mutableStateOf(false) }

                Row(modifier = Modifier.fillMaxSize()) {
                    StudioToolRail(
                        inspectorTab = state.inspectorTab,
                        activeSheet = state.activeSheet,
                        isCollapsed = state.isRailCollapsed,
                        enabled = state.progress == null,
                        studioMode = state.studioMode,
                        hasSelectedClip = state.selectedClipId != null,
                        canSplitClip = state.canSplitAtPlayhead,
                        canDeleteClip = state.displayVideoClips.size > 1,
                        activeClipTool = state.activeClipTool,
                        isClipFrozen = state.selectedClip?.freezeFrame == true,
                        onToggleCollapse = { viewModel.onEvent(DubbingStudioUiEvent.ToggleRailCollapsed) },
                        onToggleDialogueTab = {
                            if (state.activeSheet != null) {
                                viewModel.onEvent(DubbingStudioUiEvent.OpenSheetTab(null))
                            } else {
                                val next = if (state.inspectorTab == InspectorTab.SELECTED_DETAIL) {
                                    InspectorTab.ALL_SEGMENTS
                                } else {
                                    InspectorTab.SELECTED_DETAIL
                                }
                                viewModel.onEvent(DubbingStudioUiEvent.SelectInspectorTab(next))
                            }
                        },
                        onOpenSheet = { viewModel.onEvent(DubbingStudioUiEvent.OpenSheetTab(it)) },
                        onSelectMode = { viewModel.onEvent(DubbingStudioUiEvent.SetStudioMode(it)) },
                        onEditBackLevel = { viewModel.onEvent(DubbingStudioUiEvent.ClearClipSelection) },
                        onEditAddClip = pickers.openAddClipPicker,
                        onEditSplitClip = { viewModel.onEvent(DubbingStudioUiEvent.SplitClipAtPlayhead) },
                        onEditDeleteClip = { viewModel.onEvent(DubbingStudioUiEvent.DeleteSelectedClip) },
                        onEditDuplicateClip = { viewModel.onEvent(DubbingStudioUiEvent.DuplicateSelectedClip) },
                        onEditOpenTool = { viewModel.onEvent(DubbingStudioUiEvent.OpenClipTool(it)) },
                        onEditRotateClip = { viewModel.onEvent(DubbingStudioUiEvent.RotateSelectedClip) },
                        onEditFlipClip = { viewModel.onEvent(DubbingStudioUiEvent.ToggleFlipSelectedClipH) },
                        onEditToggleFreeze = { viewModel.onEvent(DubbingStudioUiEvent.ToggleFreezeSelectedClip) },
                    )

                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        StudioTopBar(
                            project = project,
                            isBusy = state.progress != null,
                            studioMode = state.studioMode,
                            clipCount = state.displayVideoClips.size,
                            onBack = onBack,
                            onAnalyze = { pickers.launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                            onContinueFromSubtitles = {
                                pickers.launchWithNotificationPrompt(DubbingStudioUiEvent.ContinueFromSubtitles)
                            },
                            onDubAndExport = {
                                pickers.launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport)
                            },
                            onExportEditedVideo = { viewModel.onEvent(DubbingStudioUiEvent.ExportEditedVideo) },
                            onSaveGallery = { viewModel.onEvent(DubbingStudioUiEvent.ExportToGallery) },
                            onShareVideo = { viewModel.onEvent(DubbingStudioUiEvent.ShareOutputVideo) },
                            onShareSrt = { viewModel.onEvent(DubbingStudioUiEvent.ShareSrtSubtitle) },
                            onOpenWorkflowSetup = onOpenWorkflowSetup,
                        )

                        BoxWithConstraints(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            val totalWorkspaceHeight = maxHeight + 48.dp
                            val laneHeight = if (totalWorkspaceHeight >= 400.dp) 38.dp else 34.dp
                            val maxTimelineHeight = if (state.studioMode == StudioMode.EDIT) {
                                if (maxHeight < 360.dp) 136.dp else (maxHeight * 0.52f).coerceIn(150.dp, 250.dp)
                            } else {
                                (maxHeight * 0.48f).coerceIn(136.dp, 236.dp)
                            }
                            val compactInspector = totalWorkspaceHeight < 400.dp
                            val effectiveShowSubtitles = if (totalWorkspaceHeight < 360.dp && !userToggledSubtitleLane) {
                                project.stage == ProjectStage.SUBTITLES_READY || project.importedSegments.isNotEmpty()
                            } else {
                                state.isSubtitleLaneVisible
                            }
                            val showSubtitleActionStrip =
                                project.stage == ProjectStage.SUBTITLES_READY || project.importedSegments.isNotEmpty()
                            val activeClipForPreview = remember(state.selectedClip, state.displayVideoClips, state.playheadMs) {
                                state.selectedClip ?: if (state.displayVideoClips.isNotEmpty()) {
                                    val pos = TimelineMapper.timelineToSource(state.displayVideoClips, state.playheadMs)
                                    state.displayVideoClips.getOrNull(pos.clipIndex)
                                } else {
                                    null
                                }
                            }
                            val sourceAspect = remember(project.width, project.height) {
                                if (project.width > 0 && project.height > 0) {
                                    (project.width.toFloat() / project.height.toFloat()).coerceIn(0.45f, 2.4f)
                                } else {
                                    16f / 9f
                                }
                            }
                            val totalDurationMs = TimelineMapper.totalDurationMs(state.displayVideoClips, project.durationMs)

                            Column(modifier = Modifier.fillMaxSize()) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    VideoPreviewPane(
                                        project = project,
                                        exoPlayer = exoPlayer,
                                        previewMode = state.previewMode,
                                        hasSynthesizedClips = state.hasSynthesizedClips,
                                        liveDubOverlayEnabled = state.liveDubOverlayEnabled,
                                        subtitleText = state.subtitleAtPlayhead?.translatedText,
                                        onToggleAudioMode = { viewModel.onEvent(DubbingStudioUiEvent.TogglePreviewAudioMode) },
                                        onToggleLiveOverlay = { viewModel.onEvent(DubbingStudioUiEvent.ToggleLiveDubOverlay) },
                                        canvas = project.canvas,
                                        activeClip = if (isPlayingDubbedOutput) null else activeClipForPreview,
                                        isCropActive = state.studioMode == StudioMode.EDIT &&
                                            state.activeClipTool == ClipTool.CROP &&
                                            state.selectedClip != null,
                                        onPreviewCrop = { rect ->
                                            state.selectedClipId?.let { id ->
                                                viewModel.onEvent(DubbingStudioUiEvent.PreviewClipCrop(id, rect))
                                            }
                                        },
                                        onCommitCrop = { viewModel.onEvent(DubbingStudioUiEvent.CommitClipPropertyEdit) },
                                        playheadMs = state.playheadMs,
                                        overlays = project.overlays,
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight(),
                                    )

                                    if (state.studioMode == StudioMode.EDIT) {
                                        state.activeClipTool?.let { tool ->
                                            ClipToolPanel(
                                                tool = tool,
                                                selectedClip = state.selectedClip,
                                                sourceAspect = sourceAspect,
                                                canvas = project.canvas,
                                                enabled = state.progress == null,
                                                onClose = { viewModel.onEvent(DubbingStudioUiEvent.OpenClipTool(null)) },
                                                onPreviewSpeed = { id, spd -> viewModel.onEvent(DubbingStudioUiEvent.PreviewClipSpeed(id, spd)) },
                                                onSetSpeed = { id, spd -> viewModel.onEvent(DubbingStudioUiEvent.SetClipSpeed(id, spd)) },
                                                onPreviewVolume = { id, vol -> viewModel.onEvent(DubbingStudioUiEvent.PreviewClipVolume(id, vol)) },
                                                onPreviewFades = { id, fi, fo -> viewModel.onEvent(DubbingStudioUiEvent.PreviewClipFades(id, fi, fo)) },
                                                onSetCrop = { id, rect -> viewModel.onEvent(DubbingStudioUiEvent.SetClipCrop(id, rect)) },
                                                onCommitPropertyEdit = { viewModel.onEvent(DubbingStudioUiEvent.CommitClipPropertyEdit) },
                                                onSetCanvas = { viewModel.onEvent(DubbingStudioUiEvent.SetCanvasSpec(it)) },
                                                fallbackClip = state.displayVideoClips.firstOrNull(),
                                                overlays = project.overlays,
                                                selectedOverlayId = state.selectedOverlayId,
                                                musicTracks = project.musicTracks,
                                                selectedMusicTrackId = state.selectedMusicTrackId,
                                                totalDurationMs = totalDurationMs,
                                                onSelectOverlay = { viewModel.onEvent(DubbingStudioUiEvent.SelectOverlay(it)) },
                                                onAddTextOverlay = {
                                                    viewModel.onEvent(
                                                        DubbingStudioUiEvent.AddTextOverlay(
                                                            text = context.getString(R.string.dubbing_edit_text_default),
                                                        )
                                                    )
                                                },
                                                onUpdateOverlay = { viewModel.onEvent(DubbingStudioUiEvent.UpdateOverlay(it)) },
                                                onDeleteOverlay = { viewModel.onEvent(DubbingStudioUiEvent.DeleteOverlay(it)) },
                                                onSelectMusicTrack = { viewModel.onEvent(DubbingStudioUiEvent.SelectMusicTrack(it)) },
                                                onAddMusicClick = pickers.openMusicPicker,
                                                onUpdateMusicTrack = { viewModel.onEvent(DubbingStudioUiEvent.UpdateMusicTrack(it)) },
                                                onDeleteMusicTrack = { viewModel.onEvent(DubbingStudioUiEvent.DeleteMusicTrack(it)) },
                                                onPreviewFilter = { id, filter -> viewModel.onEvent(DubbingStudioUiEvent.PreviewClipFilter(id, filter)) },
                                                onSetFilter = { id, filter -> viewModel.onEvent(DubbingStudioUiEvent.SetClipFilter(id, filter)) },
                                                onSetTransition = { id, tr -> viewModel.onEvent(DubbingStudioUiEvent.SetClipTransition(id, tr)) },
                                                onApplyTransitionToAll = { viewModel.onEvent(DubbingStudioUiEvent.ApplyTransitionToAll(it)) },
                                                onAddSticker = { viewModel.onEvent(DubbingStudioUiEvent.AddStickerOverlay(it)) },
                                                effects = project.effectClips,
                                                markers = project.markers,
                                                mainTrackMagnet = project.mainTrackMagnet,
                                                playheadMs = state.playheadMs,
                                                onSetSpeedCurve = { id, curve -> viewModel.onEvent(DubbingStudioUiEvent.SetClipSpeedCurve(id, curve)) },
                                                onSetReversed = { id, rev -> viewModel.onEvent(DubbingStudioUiEvent.SetClipReversed(id, rev)) },
                                                onSetSmoothSlowMo = { id, smooth -> viewModel.onEvent(DubbingStudioUiEvent.SetClipSmoothSlowMo(id, smooth)) },
                                                onSetBlendOpacity = { id, mode, op -> viewModel.onEvent(DubbingStudioUiEvent.SetClipBlendOpacity(id, mode, op)) },
                                                onSetMask = { id, mask -> viewModel.onEvent(DubbingStudioUiEvent.SetClipMask(id, mask)) },
                                                onSetChromaKey = { id, ck -> viewModel.onEvent(DubbingStudioUiEvent.SetClipChromaKey(id, ck)) },
                                                onSetColorAdjustments = { id, adj -> viewModel.onEvent(DubbingStudioUiEvent.SetClipColorAdjustments(id, adj)) },
                                                onImportLutClick = pickers.openLutPicker,
                                                onAddEffect = { fxId, intensity -> viewModel.onEvent(DubbingStudioUiEvent.AddEffectClip(fxId, intensity)) },
                                                onDeleteEffect = { viewModel.onEvent(DubbingStudioUiEvent.DeleteEffectClip(it)) },
                                                onAddMarkerAtPlayhead = { viewModel.onEvent(DubbingStudioUiEvent.AddMarkerAtPlayhead) },
                                                onDeleteMarker = { viewModel.onEvent(DubbingStudioUiEvent.DeleteMarker(it)) },
                                                onToggleMainTrackMagnet = { viewModel.onEvent(DubbingStudioUiEvent.ToggleMainTrackMagnet(it)) },
                                                onSplitAllAtPlayhead = { viewModel.onEvent(DubbingStudioUiEvent.SplitAllOverlaysAtPlayhead) },
                                                onToggleKeyframeAtPlayhead = { viewModel.onEvent(DubbingStudioUiEvent.ToggleOverlayKeyframeAtPlayhead(it)) },
                                            )
                                        }
                                    } else {
                                        SegmentInspector(
                                            state = state,
                                            project = project,
                                            compact = compactInspector,
                                            onAnalyze = { pickers.launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                                            onToggleAutoTranslate = { viewModel.onEvent(DubbingStudioUiEvent.ToggleAutoTranslate(it)) },
                                            onSelectSegment = { viewModel.onEvent(DubbingStudioUiEvent.SelectSegment(it.id, true)) },
                                            onOpenEditSheet = { viewModel.onEvent(DubbingStudioUiEvent.OpenEditSegment(it.id)) },
                                            onSaveInlineEdit = { seg, newText ->
                                                viewModel.onEvent(
                                                    DubbingStudioUiEvent.SaveSegmentEdit(seg.id, newText, seg.isMuted, closeEditSheet = false)
                                                )
                                            },
                                            onUpdateSpeaker = { seg, sp -> viewModel.onEvent(DubbingStudioUiEvent.UpdateSegmentSpeaker(seg.id, sp)) },
                                            onSetSegmentSpeed = { seg, spd -> viewModel.onEvent(DubbingStudioUiEvent.SetSegmentSpeed(seg.id, spd)) },
                                            onAudition = { viewModel.onEvent(DubbingStudioUiEvent.AuditionSegmentTts(it.id)) },
                                            onMergeWithNext = { viewModel.onEvent(DubbingStudioUiEvent.MergeSegmentWithNext(it.id)) },
                                            onToggleMute = { viewModel.onEvent(DubbingStudioUiEvent.ToggleMuteSegment(it)) },
                                            onToggleMultiSelect = { viewModel.onEvent(DubbingStudioUiEvent.ToggleSegmentMultiSelect(it.id)) },
                                            onSelectReviewForRetranslate = { viewModel.onEvent(DubbingStudioUiEvent.SelectReviewSegmentsForRetranslate) },
                                            onSelectAllForRetranslate = { viewModel.onEvent(DubbingStudioUiEvent.SelectAllSegmentsForRetranslate) },
                                            onClearMultiSelect = {
                                                showRetranslateDialog = false
                                                viewModel.onEvent(DubbingStudioUiEvent.ClearSegmentMultiSelect)
                                            },
                                            onRequestRetranslateSelected = { showRetranslateDialog = true },
                                        )
                                    }
                                }

                                state.progress?.let { progress ->
                                    if (state.isProgressMinimized) {
                                        DockedProcessingBanner(
                                            progress = progress,
                                            onExpand = { viewModel.onEvent(DubbingStudioUiEvent.ToggleProgressMinimized) },
                                            onCancel = { viewModel.onEvent(DubbingStudioUiEvent.CancelPipeline) },
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                                        )
                                    }
                                }

                                TransportBar(
                                    playheadMs = state.playheadMs,
                                    durationMs = totalDurationMs,
                                    isPlaying = state.isPlaying,
                                    showUndoRedo = state.studioMode == StudioMode.EDIT,
                                    canUndo = state.canUndo,
                                    canRedo = state.canRedo,
                                    onUndo = { viewModel.onEvent(DubbingStudioUiEvent.UndoEdit) },
                                    onRedo = { viewModel.onEvent(DubbingStudioUiEvent.RedoEdit) },
                                    onTogglePlayPause = { viewModel.onEvent(DubbingStudioUiEvent.TogglePlayPause) },
                                    onSeekRelative = { viewModel.onEvent(DubbingStudioUiEvent.SeekRelative(it)) },
                                    onZoomChange = { viewModel.onEvent(DubbingStudioUiEvent.ChangeZoom(it)) },
                                )

                                if (showSubtitleActionStrip) {
                                    SubtitlePauseActionStrip(
                                        hasOriginal = project.segments.isNotEmpty(),
                                        hasImported = project.importedSegments.isNotEmpty(),
                                        isBusy = state.progress != null,
                                        onExportSourceSrt = { viewModel.onEvent(DubbingStudioUiEvent.ExportSourceSrtToDevice) },
                                        onImportSrt = pickers.openSrtPicker,
                                        onContinue = { pickers.launchWithNotificationPrompt(DubbingStudioUiEvent.ContinueFromSubtitles) },
                                    )
                                }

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
                                    onRequestThumbnail = { viewModel.loadThumbnail(it) },
                                    onScrubTo = { viewModel.onEvent(DubbingStudioUiEvent.ScrubTo(it)) },
                                    onSelectSegment = { viewModel.onEvent(DubbingStudioUiEvent.SelectSegment(it.id, true)) },
                                    onZoomChange = { viewModel.onEvent(DubbingStudioUiEvent.ChangeZoom(it)) },
                                    onClearSubtitleLane = { viewModel.onEvent(DubbingStudioUiEvent.ClearSubtitleLane(it)) },
                                    selectedSegmentIds = state.selectedSegmentIdsForRetranslate,
                                    onLongPressSegment = { viewModel.onEvent(DubbingStudioUiEvent.ToggleSegmentMultiSelect(it.id)) },
                                    videoClips = state.displayVideoClips,
                                    selectedClipId = state.selectedClipId,
                                    isEditMode = state.studioMode == StudioMode.EDIT,
                                    isReorderMode = state.isReorderMode,
                                    sourceThumbnails = state.sourceThumbnails,
                                    onRequestSourceThumbnail = { sourceId, bucketMs ->
                                        viewModel.loadSourceThumbnail(sourceId, bucketMs)
                                    },
                                    onSelectClip = { viewModel.onEvent(DubbingStudioUiEvent.SelectClip(it)) },
                                    onEnterReorderMode = { viewModel.onEvent(DubbingStudioUiEvent.EnterReorderMode) },
                                    onExitReorderMode = { viewModel.onEvent(DubbingStudioUiEvent.ExitReorderMode) },
                                    onMoveClip = { fromIdx, toIdx -> viewModel.onEvent(DubbingStudioUiEvent.MoveClip(fromIdx, toIdx)) },
                                    onPreviewTrimStart = { id, ms -> viewModel.onEvent(DubbingStudioUiEvent.PreviewTrimClipStart(id, ms)) },
                                    onPreviewTrimEnd = { id, ms -> viewModel.onEvent(DubbingStudioUiEvent.PreviewTrimClipEnd(id, ms)) },
                                    onCommitTrim = { viewModel.onEvent(DubbingStudioUiEvent.CommitTrim) },
                                    onAddClipClick = pickers.openAddClipPicker,
                                    overlays = project.overlays,
                                    selectedOverlayId = state.selectedOverlayId,
                                    musicTracks = project.musicTracks,
                                    selectedMusicTrackId = state.selectedMusicTrackId,
                                    onSelectOverlay = { viewModel.onEvent(DubbingStudioUiEvent.SelectOverlay(it)) },
                                    onSelectMusicTrack = { viewModel.onEvent(DubbingStudioUiEvent.SelectMusicTrack(it)) },
                                )
                            }
                        }
                    }
                }

                StudioFloatingOverlaysAndDialogs(
                    state = state,
                    project = project,
                    context = context,
                    uiScope = uiScope,
                    snackbarHostState = snackbarHostState,
                    showHevcOption = showHevcOption,
                    showRetranslateDialog = showRetranslateDialog,
                    onShowRetranslateDialogChange = { showRetranslateDialog = it },
                    onUserToggledSubtitleLane = { userToggledSubtitleLane = true },
                    onOpenModelsManager = onOpenModelsManager,
                    onOpenWorkflowSetup = onOpenWorkflowSetup,
                    onOpenSrtPicker = pickers.openSrtPicker,
                    onLaunchWithNotificationPrompt = pickers.launchWithNotificationPrompt,
                    onEvent = viewModel::onEvent,
                )
            }
        }
    }
}
