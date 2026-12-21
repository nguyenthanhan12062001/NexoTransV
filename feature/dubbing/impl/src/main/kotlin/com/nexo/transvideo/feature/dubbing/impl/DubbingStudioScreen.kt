package com.nexo.transvideo.feature.dubbing.impl

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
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
import com.nexo.transvideo.feature.dubbing.impl.studio.DubbingPortraitLayout
import com.nexo.transvideo.feature.dubbing.impl.studio.SegmentInspector
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioFloatingOverlaysAndDialogs
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioToolRail
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioTopBar
import com.nexo.transvideo.feature.dubbing.impl.studio.SubtitlePauseActionStrip
import com.nexo.transvideo.feature.dubbing.impl.studio.TransportBar
import com.nexo.transvideo.feature.dubbing.impl.studio.VideoEditorScreenLayout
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

    val toggleOrientation = remember(context) {
        {
            val activity = context.findActivity()
            if (activity != null) {
                val isPortraitNow = activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                activity.requestedOrientation = if (isPortraitNow) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }
        }
    }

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

    var glPreviewEffectsActive by remember { mutableStateOf(false) }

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
        onGlPreviewEffectsActiveChanged = { glPreviewEffectsActive = it },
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
                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout)),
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
                val showSubtitleActionStrip =
                    project.stage == ProjectStage.SUBTITLES_READY || project.importedSegments.isNotEmpty()
                val defaultTextLabel = stringResource(R.string.dubbing_edit_text_default)

                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val isPortrait = maxHeight > maxWidth
                    val effectiveShowSubtitles = if (maxHeight < 410.dp && !userToggledSubtitleLane) {
                        project.stage == ProjectStage.SUBTITLES_READY || project.importedSegments.isNotEmpty()
                    } else {
                        state.isSubtitleLaneVisible
                    }

                    when {
                        // 1. Dedicated CapCut-style Video Editor (Portrait & Landscape)
                        state.studioMode == StudioMode.EDIT -> {
                            VideoEditorScreenLayout(
                                state = state,
                                project = project,
                                exoPlayer = exoPlayer,
                                activeClipForPreview = activeClipForPreview,
                                isPlayingDubbedOutput = isPlayingDubbedOutput,
                                sourceAspect = sourceAspect,
                                totalDurationMs = totalDurationMs,
                                effectiveShowSubtitles = effectiveShowSubtitles,
                                showSubtitleActionStrip = showSubtitleActionStrip,
                                defaultTextLabel = defaultTextLabel,
                                onBack = onBack,
                                onOpenWorkflowSetup = onOpenWorkflowSetup,
                                onOpenAddClipPicker = pickers.openAddClipPicker,
                                onOpenMusicPicker = pickers.openMusicPicker,
                                onOpenLutPicker = pickers.openLutPicker,
                                onOpenSrtPicker = pickers.openSrtPicker,
                                onRequestThumbnail = { viewModel.loadThumbnail(it) },
                                onRequestSourceThumbnail = { sourceId, bucketMs ->
                                    viewModel.loadSourceThumbnail(sourceId, bucketMs)
                                },
                                onLaunchWithNotificationPrompt = pickers.launchWithNotificationPrompt,
                                onToggleOrientation = toggleOrientation,
                                useGlPreviewEffects = glPreviewEffectsActive,
                                onEvent = viewModel::onEvent,
                            )
                        }

                        // 2. Portrait Dubbing & Translation Studio
                        isPortrait -> {
                            DubbingPortraitLayout(
                                state = state,
                                project = project,
                                exoPlayer = exoPlayer,
                                activeClipForPreview = activeClipForPreview,
                                isPlayingDubbedOutput = isPlayingDubbedOutput,
                                totalDurationMs = totalDurationMs,
                                effectiveShowSubtitles = effectiveShowSubtitles,
                                showSubtitleActionStrip = showSubtitleActionStrip,
                                onBack = onBack,
                                onOpenWorkflowSetup = onOpenWorkflowSetup,
                                onOpenSrtPicker = pickers.openSrtPicker,
                                onRequestThumbnail = { viewModel.loadThumbnail(it) },
                                onRequestSourceThumbnail = { sourceId, bucketMs ->
                                    viewModel.loadSourceThumbnail(sourceId, bucketMs)
                                },
                                onLaunchWithNotificationPrompt = pickers.launchWithNotificationPrompt,
                                onRequestRetranslateSelected = { showRetranslateDialog = true },
                                onClearRetranslateDialog = { showRetranslateDialog = false },
                                onToggleOrientation = toggleOrientation,
                                useGlPreviewEffects = glPreviewEffectsActive,
                                onEvent = viewModel::onEvent,
                            )
                        }

                        // 3. Original Landscape Dubbing & Translation Studio (preserved)
                        else -> {
                            val totalWorkspaceHeight = maxHeight
                            val laneHeight = if (totalWorkspaceHeight >= 400.dp) 38.dp else 34.dp
                            val maxTimelineHeight = (maxHeight * 0.42f).coerceIn(136.dp, 236.dp)
                            val compactInspector = totalWorkspaceHeight < 400.dp

                            Row(modifier = Modifier.fillMaxSize()) {
                                StudioToolRail(
                                    inspectorTab = state.inspectorTab,
                                    activeSheet = state.activeSheet,
                                    isCollapsed = state.isRailCollapsed,
                                    enabled = state.progress == null,
                                    studioMode = StudioMode.DUB,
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
                                )

                                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                    StudioTopBar(
                                        project = project,
                                        isBusy = state.progress != null,
                                        studioMode = StudioMode.DUB,
                                        clipCount = state.displayVideoClips.size,
                                        showReexportBanner = state.needsReexportBanner &&
                                            state.progress == null &&
                                            state.quotaNotice == null &&
                                            state.completionSummary == null,
                                        compactHeader = false,
                                        onBack = onBack,
                                        onAnalyze = { pickers.launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                                        onContinueFromSubtitles = {
                                            pickers.launchWithNotificationPrompt(DubbingStudioUiEvent.ContinueFromSubtitles)
                                        },
                                        onDubAndExport = {
                                            pickers.launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport)
                                        },
                                        onExportEditedVideo = { viewModel.onEvent(DubbingStudioUiEvent.OpenExportScreen) },
                                        onReexportBannerAction = {
                                            if (project.segments.isNotEmpty()) {
                                                pickers.launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport)
                                            } else {
                                                viewModel.onEvent(DubbingStudioUiEvent.OpenExportScreen)
                                            }
                                        },
                                        onDismissReexportBanner = { viewModel.onEvent(DubbingStudioUiEvent.DismissReexportBanner) },
                                        onOpenEditor = { viewModel.onEvent(DubbingStudioUiEvent.SetStudioMode(StudioMode.EDIT)) },
                                        onSaveGallery = { viewModel.onEvent(DubbingStudioUiEvent.ExportToGallery) },
                                        onShareVideo = { viewModel.onEvent(DubbingStudioUiEvent.ShareOutputVideo) },
                                        onShareSrt = { viewModel.onEvent(DubbingStudioUiEvent.ShareSrtSubtitle) },
                                        onOpenWorkflowSetup = onOpenWorkflowSetup,
                                    )

                                    Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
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
                                                isCropActive = false,
                                                onPreviewCrop = {},
                                                onCommitCrop = {},
                                                playheadMs = state.playheadMs,
                                                isPlaying = state.isPlaying,
                                                overlays = project.overlays,
                                                selectedOverlayId = state.selectedOverlayId,
                                                onSelectOverlay = { viewModel.onEvent(DubbingStudioUiEvent.SelectOverlay(it)) },
                                                onUpdateOverlay = { viewModel.onEvent(DubbingStudioUiEvent.UpdateOverlay(it)) },
                                                onDeleteOverlay = { viewModel.onEvent(DubbingStudioUiEvent.DeleteOverlay(it)) },
                                                useGlPreviewEffects = glPreviewEffectsActive,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight(),
                                            )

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
                                                        DubbingStudioUiEvent.SaveSegmentEdit(
                                                            seg.id,
                                                            newText,
                                                            seg.isMuted,
                                                            closeEditSheet = false,
                                                        )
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
                                            onTogglePlayPause = { viewModel.onEvent(DubbingStudioUiEvent.TogglePlayPause) },
                                            onSeekRelative = { viewModel.onEvent(DubbingStudioUiEvent.SeekRelative(it)) },
                                            onZoomChange = { viewModel.onEvent(DubbingStudioUiEvent.ChangeZoom(it)) },
                                            onToggleOrientation = toggleOrientation,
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
                                            isEditMode = false,
                                            isReorderMode = false,
                                            sourceThumbnails = state.sourceThumbnails,
                                            onRequestSourceThumbnail = { sourceId, bucketMs ->
                                                viewModel.loadSourceThumbnail(sourceId, bucketMs)
                                            },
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
                                            onSelectOverlay = { viewModel.onEvent(DubbingStudioUiEvent.SelectOverlay(it)) },
                                            onSelectMusicTrack = { viewModel.onEvent(DubbingStudioUiEvent.SelectMusicTrack(it)) },
                                            markers = project.markers,
                                            mainTrackMagnet = project.mainTrackMagnet,
                                            effectClips = state.displayEffectClips,
                                            selectedEffectId = state.selectedEffectId,
                                        )
                                    }
                                }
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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

