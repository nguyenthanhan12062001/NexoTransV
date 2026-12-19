package com.nexo.transvideo.feature.dubbing.impl

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.nexo.transvideo.core.media.LiveDubOverlayAudioProcessor
import com.nexo.transvideo.core.media.LiveDubOverlayClip
import com.nexo.transvideo.feature.dubbing.impl.studio.RetranslateSelectedDialog
import com.nexo.transvideo.feature.dubbing.impl.studio.SegmentInspector
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioToolRail
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioTopBar
import com.nexo.transvideo.feature.dubbing.impl.studio.TransportBar
import com.nexo.transvideo.feature.dubbing.impl.studio.VideoPreviewPane
import com.nexo.transvideo.feature.dubbing.impl.studio.sheets.SubtitlesExportSheet
import com.nexo.transvideo.feature.dubbing.impl.studio.sheets.VoicesAndDictSheet
import com.nexo.transvideo.feature.dubbing.impl.studio.timeline.MultiTrackTimeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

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
    var askedNotificationThisSession by remember { mutableStateOf(false) }
    var pendingPipelineEvent by remember { mutableStateOf<DubbingStudioUiEvent?>(null) }
    var showRetranslateDialog by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        askedNotificationThisSession = true
        pendingPipelineEvent?.let { evt ->
            pendingPipelineEvent = null
            viewModel.onEvent(evt)
        }
    }

    fun launchWithNotificationPrompt(event: DubbingStudioUiEvent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !BackgroundPermissionUtils.hasPostNotificationsPermission(context) &&
            !askedNotificationThisSession
        ) {
            pendingPipelineEvent = event
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.onEvent(event)
        }
    }

    val srtPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            uiScope.launch {
                val contentResult = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)
                            ?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() }
                            ?: error("Cannot read subtitle file")
                    }
                }
                contentResult.onSuccess { raw ->
                    viewModel.onEvent(DubbingStudioUiEvent.ImportSubtitlesSrt(raw))
                }.onFailure {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(context.getString(R.string.dubbing_msg_srt_import_err))
                }
            }
        }
    }

    fun openSrtPicker() {
        srtPickerLauncher.launch(arrayOf("application/x-subrip", "text/plain", "application/octet-stream", "*/*"))
    }

    BackHandler(onBack = onBack)
    BackHandler(enabled = state.isMultiSelectMode) {
        showRetranslateDialog = false
        viewModel.onEvent(DubbingStudioUiEvent.ClearSegmentMultiSelect)
    }

    val project = state.project
    val activeVideoUri = remember(
        project?.sourceUriString,
        project?.outputVideoPath,
        state.previewMode,
        state.liveDubOverlayEnabled,
    ) {
        val outputPath = project?.outputVideoPath
        if (!state.liveDubOverlayEnabled &&
            state.previewMode == PreviewAudioMode.DUBBED_IF_AVAILABLE &&
            !outputPath.isNullOrBlank() &&
            File(outputPath).exists()
        ) {
            Uri.fromFile(File(outputPath))
        } else {
            project?.sourceUriString?.let { Uri.parse(it) }
        }
    }

    // Thread-safe playhead mirror for the real-time ExoPlayer audio processor thread.
    val playbackPosMsRef = remember { AtomicLong(0L) }
    val liveOverlayProcessor = remember {
        LiveDubOverlayAudioProcessor(currentPlaybackMsProvider = { playbackPosMsRef.get() })
    }

    val exoPlayer = remember(context, liveOverlayProcessor) {
        runCatching {
            val renderersFactory = object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): AudioSink {
                    return DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(arrayOf(liveOverlayProcessor))
                        .build()
                }
            }
            ExoPlayer.Builder(context, renderersFactory).build()
        }.getOrNull()
    }
    val auditionPlayer = remember { mutableListOf<MediaPlayer>() }

    DisposableEffect(Unit) {
        onDispose {
            liveOverlayProcessor.clearClips()
            exoPlayer?.release()
            auditionPlayer.forEach { runCatching { it.release() } }
            auditionPlayer.clear()
        }
    }

    // Keep real-time dub overlay processor synced with project segments and audio settings.
    LaunchedEffect(
        state.liveDubOverlayEnabled,
        project?.segments,
        project?.audioConfig?.dubVolume,
        project?.audioConfig?.originalVolume,
        project?.audioConfig?.autoDucking,
    ) {
        val cfg = project?.audioConfig
        liveOverlayProcessor.originalVolume = cfg?.originalVolume ?: 0.25f
        liveOverlayProcessor.autoDucking = cfg?.autoDucking ?: true
        if (!state.liveDubOverlayEnabled || project == null) {
            liveOverlayProcessor.enabled = false
            return@LaunchedEffect
        }
        val clips = withContext(Dispatchers.IO) {
            project.segments
                .filter { !it.isMuted && !it.synthesizedAudioPath.isNullOrBlank() }
                .mapNotNull { seg ->
                    LiveDubOverlayClip.fromWavFile(
                        wavPath = seg.synthesizedAudioPath!!,
                        startMs = seg.startMs,
                        maxDurationMs = seg.durationMs,
                        volume = cfg?.dubVolume ?: 1.0f,
                    )
                }
        }
        liveOverlayProcessor.updateClips(clips)
        liveOverlayProcessor.enabled = clips.isNotEmpty()
    }

    LaunchedEffect(activeVideoUri, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        val uri = activeVideoUri ?: return@LaunchedEffect
        val pos = state.playheadMs
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        if (pos > 0L) {
            playbackPosMsRef.set(pos)
            player.seekTo(pos)
        }
    }

    LaunchedEffect(state.isPlaying, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        if (state.isPlaying) {
            player.play()
        } else {
            player.pause()
        }
    }

    LaunchedEffect(state.isPlaying, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        while (state.isPlaying) {
            if (player.playbackState == Player.STATE_ENDED) {
                viewModel.onEvent(DubbingStudioUiEvent.SetPlaying(false))
            } else {
                val pos = player.currentPosition
                playbackPosMsRef.set(pos)
                viewModel.onEvent(DubbingStudioUiEvent.UpdatePlayheadFromPlayer(pos))
            }
            delay(60L)
        }
    }

    LaunchedEffect(viewModel, context) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is DubbingStudioEffect.ShowMessage -> {
                    val msg = effect.text.resolve(context)
                    launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(msg)
                    }
                }
                is DubbingStudioEffect.SeekPlayer -> {
                    playbackPosMsRef.set(effect.positionMs)
                    exoPlayer?.seekTo(effect.positionMs)
                }
                is DubbingStudioEffect.PlayAuditionWav -> {
                    auditionPlayer.forEach { runCatching { it.release() } }
                    auditionPlayer.clear()
                    runCatching {
                        val mp = MediaPlayer().apply {
                            setDataSource(effect.wavPath)
                            prepare()
                            start()
                        }
                        auditionPlayer.add(mp)
                    }.onFailure { err ->
                        val msg = err.message ?: context.getString(R.string.dubbing_audition_play_err)
                        launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(msg)
                        }
                    }
                }
                is DubbingStudioEffect.ShareFile -> {
                    shareLocalFile(context, effect.path, effect.mimeType, context.getString(effect.chooserTitleResId))
                }
                is DubbingStudioEffect.ShareGeneratedSrt -> {
                    val outFile = withContext(Dispatchers.IO) {
                        val dir = File(context.cacheDir, "shared_subtitles").apply { mkdirs() }
                        val target = File(dir, effect.fileName)
                        target.writeText(effect.content, Charsets.UTF_8)
                        target
                    }
                    shareLocalFile(
                        context = context,
                        path = outFile.absolutePath,
                        mimeType = "application/x-subrip",
                        chooserTitle = context.getString(R.string.dubbing_msg_share_srt_title),
                    )
                }
                DubbingStudioEffect.OpenModelsManager -> onOpenModelsManager()
                DubbingStudioEffect.TriggerHaptic -> {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            }
        }
    }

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
                        onToggleCollapse = {
                            viewModel.onEvent(DubbingStudioUiEvent.ToggleRailCollapsed)
                        },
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
                        onOpenSheet = { tab ->
                            viewModel.onEvent(DubbingStudioUiEvent.OpenSheetTab(tab))
                        },
                    )

                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        StudioTopBar(
                            project = project,
                            isBusy = state.progress != null,
                            onBack = onBack,
                            onAnalyze = { launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                            onContinueFromSubtitles = {
                                launchWithNotificationPrompt(DubbingStudioUiEvent.ContinueFromSubtitles)
                            },
                            onDubAndExport = { launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport) },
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
                            val laneHeight = when {
                                totalWorkspaceHeight >= 400.dp -> 38.dp
                                else -> 34.dp
                            }
                            val maxTimelineHeight = (maxHeight * 0.48f).coerceIn(136.dp, 236.dp)
                            val compactInspector = totalWorkspaceHeight < 400.dp
                            val effectiveShowSubtitles = if (totalWorkspaceHeight < 360.dp && !userToggledSubtitleLane) {
                                project.stage == ProjectStage.SUBTITLES_READY || project.importedSegments.isNotEmpty()
                            } else {
                                state.isSubtitleLaneVisible
                            }
                            val showSubtitleActionStrip =
                                project.stage == ProjectStage.SUBTITLES_READY || project.importedSegments.isNotEmpty()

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
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight(),
                                    )

                                    SegmentInspector(
                                        state = state,
                                        project = project,
                                        compact = compactInspector,
                                        onAnalyze = { launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                                        onToggleAutoTranslate = { enabled ->
                                            viewModel.onEvent(DubbingStudioUiEvent.ToggleAutoTranslate(enabled))
                                        },
                                        onSelectSegment = { seg ->
                                            viewModel.onEvent(DubbingStudioUiEvent.SelectSegment(seg.id, true))
                                        },
                                        onOpenEditSheet = { seg ->
                                            viewModel.onEvent(DubbingStudioUiEvent.OpenEditSegment(seg.id))
                                        },
                                        onSaveInlineEdit = { seg, newText ->
                                            viewModel.onEvent(
                                                DubbingStudioUiEvent.SaveSegmentEdit(
                                                    segmentId = seg.id,
                                                    translatedText = newText,
                                                    isMuted = seg.isMuted,
                                                    closeEditSheet = false,
                                                )
                                            )
                                        },
                                        onUpdateSpeaker = { seg, speakerLabel ->
                                            viewModel.onEvent(
                                                DubbingStudioUiEvent.UpdateSegmentSpeaker(seg.id, speakerLabel)
                                            )
                                        },
                                        onSetSegmentSpeed = { seg, speed ->
                                            viewModel.onEvent(
                                                DubbingStudioUiEvent.SetSegmentSpeed(seg.id, speed)
                                            )
                                        },
                                        onAudition = { seg ->
                                            viewModel.onEvent(DubbingStudioUiEvent.AuditionSegmentTts(seg.id))
                                        },
                                        onMergeWithNext = { seg ->
                                            viewModel.onEvent(DubbingStudioUiEvent.MergeSegmentWithNext(seg.id))
                                        },
                                        onToggleMute = { seg ->
                                            viewModel.onEvent(DubbingStudioUiEvent.ToggleMuteSegment(seg))
                                        },
                                        onToggleMultiSelect = { seg ->
                                            viewModel.onEvent(DubbingStudioUiEvent.ToggleSegmentMultiSelect(seg.id))
                                        },
                                        onSelectReviewForRetranslate = {
                                            viewModel.onEvent(DubbingStudioUiEvent.SelectReviewSegmentsForRetranslate)
                                        },
                                        onSelectAllForRetranslate = {
                                            viewModel.onEvent(DubbingStudioUiEvent.SelectAllSegmentsForRetranslate)
                                        },
                                        onClearMultiSelect = {
                                            showRetranslateDialog = false
                                            viewModel.onEvent(DubbingStudioUiEvent.ClearSegmentMultiSelect)
                                        },
                                        onRequestRetranslateSelected = {
                                            showRetranslateDialog = true
                                        },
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
                                    durationMs = project.durationMs,
                                    isPlaying = state.isPlaying,
                                    onTogglePlayPause = { viewModel.onEvent(DubbingStudioUiEvent.TogglePlayPause) },
                                    onSeekRelative = { delta -> viewModel.onEvent(DubbingStudioUiEvent.SeekRelative(delta)) },
                                    onZoomChange = { factor -> viewModel.onEvent(DubbingStudioUiEvent.ChangeZoom(factor)) },
                                )

                                if (showSubtitleActionStrip) {
                                    SubtitlePauseActionStrip(
                                        hasOriginal = project.segments.isNotEmpty(),
                                        hasImported = project.importedSegments.isNotEmpty(),
                                        isBusy = state.progress != null,
                                        onExportSourceSrt = {
                                            viewModel.onEvent(DubbingStudioUiEvent.ExportSourceSrtToDevice)
                                        },
                                        onImportSrt = { openSrtPicker() },
                                        onContinue = {
                                            launchWithNotificationPrompt(DubbingStudioUiEvent.ContinueFromSubtitles)
                                        },
                                    )
                                }

                                MultiTrackTimeline(
                                    durationMs = project.durationMs,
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
                                    onRequestThumbnail = { bucketMs -> viewModel.loadThumbnail(bucketMs) },
                                    onScrubTo = { ms -> viewModel.onEvent(DubbingStudioUiEvent.ScrubTo(ms)) },
                                    onSelectSegment = { seg ->
                                        viewModel.onEvent(DubbingStudioUiEvent.SelectSegment(seg.id, true))
                                    },
                                    onZoomChange = { factor -> viewModel.onEvent(DubbingStudioUiEvent.ChangeZoom(factor)) },
                                    onClearSubtitleLane = { lane ->
                                        viewModel.onEvent(DubbingStudioUiEvent.ClearSubtitleLane(lane))
                                    },
                                    selectedSegmentIds = state.selectedSegmentIdsForRetranslate,
                                    onLongPressSegment = { seg ->
                                        viewModel.onEvent(DubbingStudioUiEvent.ToggleSegmentMultiSelect(seg.id))
                                    },
                                )
                            }
                        }
                    }
                }

                if (state.isRailCollapsed) {
                    Surface(
                        shape = RoundedCornerShape(topEnd = 12.dp, bottomEnd = 12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        tonalElevation = 2.dp,
                        shadowElevation = 2.dp,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(top = 56.dp),
                    ) {
                        IconButton(
                            onClick = { viewModel.onEvent(DubbingStudioUiEvent.ToggleRailCollapsed) },
                            modifier = Modifier.testTag("studio_rail_toggle_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = stringResource(R.string.dubbing_rail_expand_cd),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                // Floating Completion Summary Banner below top bar (never shifts layout)
                state.completionSummary?.let { summary ->
                    if (state.progress == null && state.quotaNotice == null) {
                        CompletionSummaryBanner(
                            summary = summary,
                            onJumpToReview = { viewModel.onEvent(DubbingStudioUiEvent.JumpToFirstReviewSegment) },
                            onPreviewNow = { viewModel.onEvent(DubbingStudioUiEvent.PreviewDubbedNow) },
                            onSaveGallery = { viewModel.onEvent(DubbingStudioUiEvent.ExportToGallery) },
                            onDismiss = { viewModel.onEvent(DubbingStudioUiEvent.DismissCompletionSummary) },
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(
                                    top = 52.dp,
                                    start = if (state.isRailCollapsed) 12.dp else 66.dp,
                                    end = 12.dp,
                                ),
                        )
                    }
                }

                // Floating Kilo Free Quota/Rate-Limit Notice Banner with quick provider switch
                state.quotaNotice?.let { notice ->
                    if (state.progress == null) {
                        QuotaExhaustedBanner(
                            notice = notice,
                            onSwitchProvider = {
                                viewModel.onEvent(DubbingStudioUiEvent.DismissQuotaNotice)
                                onOpenWorkflowSetup()
                            },
                            onRetry = {
                                when (notice.origin) {
                                    QuotaRetryOrigin.PHASE1_ANALYZE -> {
                                        viewModel.onEvent(DubbingStudioUiEvent.DismissQuotaNotice)
                                        launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze)
                                    }
                                    QuotaRetryOrigin.RETRANSLATE_SELECTED -> {
                                        viewModel.onEvent(DubbingStudioUiEvent.DismissQuotaNotice)
                                        if (state.isMultiSelectMode) {
                                            showRetranslateDialog = true
                                        } else {
                                            viewModel.onEvent(DubbingStudioUiEvent.RetryAfterQuotaNotice)
                                        }
                                    }
                                }
                            },
                            onDismiss = { viewModel.onEvent(DubbingStudioUiEvent.DismissQuotaNotice) },
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(
                                    top = 52.dp,
                                    start = if (state.isRailCollapsed) 12.dp else 66.dp,
                                    end = 12.dp,
                                ),
                        )
                    }
                }

                // Full Processing Overlay when active and not minimized
                state.progress?.let { progress ->
                    if (!state.isProgressMinimized) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.58f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            ProcessingOverlay(
                                progress = progress,
                                onMinimize = { viewModel.onEvent(DubbingStudioUiEvent.ToggleProgressMinimized) },
                                onCancel = { viewModel.onEvent(DubbingStudioUiEvent.CancelPipeline) },
                            )
                        }
                    }
                }

                state.editingSegment?.let { editing ->
                    val idx = project.segments.indexOfFirst { it.id == editing.id }
                    val knownSpeakers = (project.segments.map { it.speakerLabel } + project.speakerProfiles.map { it.speakerLabel }).distinct()
                    SegmentEditDialog(
                        segment = editing,
                        availableSpeakers = knownSpeakers,
                        canMergeWithNext = idx in 0 until (project.segments.size - 1),
                        isAuditioning = state.isAuditioning,
                        isSaving = state.isSavingSegmentEdit,
                        onDismiss = { viewModel.onEvent(DubbingStudioUiEvent.DismissEditSegment) },
                        onAuditionTts = { viewModel.onEvent(DubbingStudioUiEvent.AuditionSegmentTts(editing.id)) },
                        onMergeWithNext = { viewModel.onEvent(DubbingStudioUiEvent.MergeSegmentWithNext(editing.id)) },
                        onSelectSpeaker = { speaker -> viewModel.onEvent(DubbingStudioUiEvent.UpdateSegmentSpeaker(editing.id, speaker)) },
                        onSave = { text, muted ->
                            viewModel.onEvent(DubbingStudioUiEvent.SaveSegmentEdit(editing.id, text, muted))
                        },
                    )
                }

                if (state.isAudioSettingsOpen) {
                    AudioSettingsDialog(
                        initialConfig = project.audioConfig,
                        ocrModelInstalled = state.ocrModelInstalled,
                        onOpenModelsManager = onOpenModelsManager,
                        onDismiss = { viewModel.onEvent(DubbingStudioUiEvent.OpenSheetTab(null)) },
                        onSave = { cfg -> viewModel.onEvent(DubbingStudioUiEvent.UpdateAudioConfig(cfg)) },
                    )
                }

                if (state.isSpeakerGlossaryOpen) {
                    VoicesAndDictSheet(
                        audioConfig = project.audioConfig,
                        installedTtsPackIds = state.installedTtsPackIds,
                        favoriteVoiceIds = state.favoriteVoiceIds,
                        nanoClonedVoices = state.nanoClonedVoices,
                        isCloningNanoVoice = state.isCloningNanoVoice,
                        knownSpeakerLabels = project.segments.map { it.speakerLabel }.distinct(),
                        initialProfiles = project.speakerProfiles,
                        initialPronunciationDict = state.pronunciationDict,
                        previewingKey = state.previewingKey,
                        onDismiss = { viewModel.onEvent(DubbingStudioUiEvent.OpenSheetTab(null)) },
                        onToggleFavoriteVoice = { voiceId ->
                            viewModel.onEvent(DubbingStudioUiEvent.ToggleFavoriteVoice(voiceId))
                        },
                        onSelectDefaultVoice = { packId, engineKind, speakerId, voiceKey ->
                            viewModel.onEvent(
                                DubbingStudioUiEvent.SelectDefaultVoice(
                                    packId = packId,
                                    engineKind = engineKind,
                                    speakerId = speakerId,
                                    voiceKey = voiceKey,
                                )
                            )
                        },
                        onCloneNanoVoice = { audioFilePath, name, gender, selectAsDefault ->
                            viewModel.onEvent(
                                DubbingStudioUiEvent.CloneNanoVoice(
                                    audioFilePath = audioFilePath,
                                    name = name,
                                    gender = gender,
                                    selectAsDefault = selectAsDefault,
                                )
                            )
                        },
                        onRenameNanoClonedVoice = { voiceId, newName ->
                            viewModel.onEvent(
                                DubbingStudioUiEvent.RenameNanoClonedVoice(
                                    voiceId = voiceId,
                                    newName = newName,
                                )
                            )
                        },
                        onDeleteNanoClonedVoice = { voiceId ->
                            viewModel.onEvent(
                                DubbingStudioUiEvent.DeleteNanoClonedVoice(voiceId = voiceId)
                            )
                        },
                        onUpdateVoiceTuning = { tuning ->
                            viewModel.onEvent(DubbingStudioUiEvent.UpdateVoiceTuning(tuning))
                        },
                        onPreviewVoice = { voice, sampleText, tuning ->
                            viewModel.onEvent(DubbingStudioUiEvent.PreviewVoiceTts(voice, sampleText, tuning))
                        },
                        onPreviewPronunciation = { entry, tuning ->
                            viewModel.onEvent(DubbingStudioUiEvent.PreviewPronunciationTts(entry, tuning))
                        },
                        onSaveSpeakerProfile = { profile ->
                            viewModel.onEvent(DubbingStudioUiEvent.SaveSpeakerProfile(profile))
                        },
                        onSavePronunciationDict = { entries ->
                            viewModel.onEvent(DubbingStudioUiEvent.SavePronunciationDict(entries))
                        },
                        onImportDictionaryJson = { rawJson, merge ->
                            viewModel.onEvent(DubbingStudioUiEvent.ImportDictionaryJson(rawJson, merge))
                        },
                        onManageModels = onOpenModelsManager,
                        onShowMessage = { resId ->
                            uiScope.launch {
                                snackbarHostState.currentSnackbarData?.dismiss()
                                snackbarHostState.showSnackbar(context.getString(resId))
                            }
                        },
                    )
                }

                if (state.isSubtitlesExportOpen) {
                    SubtitlesExportSheet(
                        audioConfig = project.audioConfig,
                        isSubtitleLaneVisible = state.isSubtitleLaneVisible,
                        hasOutputVideo = !project.outputVideoPath.isNullOrBlank() &&
                            File(project.outputVideoPath!!).exists(),
                        hasSegments = project.segments.isNotEmpty(),
                        onToggleSubtitleLane = {
                            userToggledSubtitleLane = true
                            viewModel.onEvent(DubbingStudioUiEvent.ToggleSubtitleLane)
                        },
                        onUpdateAudioConfig = { cfg ->
                            viewModel.onEvent(DubbingStudioUiEvent.UpdateAudioConfig(cfg, closeSheet = false))
                        },
                        onSaveGallery = { viewModel.onEvent(DubbingStudioUiEvent.ExportToGallery) },
                        onExportSrtOnly = { viewModel.onEvent(DubbingStudioUiEvent.ExportSrtToDevice()) },
                        onExportSourceSrt = { viewModel.onEvent(DubbingStudioUiEvent.ExportSourceSrtToDevice) },
                        onImportSrt = { openSrtPicker() },
                        onShareVideo = { viewModel.onEvent(DubbingStudioUiEvent.ShareOutputVideo) },
                        onShareSrt = { viewModel.onEvent(DubbingStudioUiEvent.ShareSrtSubtitle) },
                        onDismiss = { viewModel.onEvent(DubbingStudioUiEvent.OpenSheetTab(null)) },
                    )
                }
                if (showRetranslateDialog && state.isMultiSelectMode) {
                    RetranslateSelectedDialog(
                        selectedCount = state.selectedSegmentIdsForRetranslate.size,
                        activeProvider = state.activeTranslationProvider,
                        hasGeminiApiKey = state.hasGeminiApiKey,
                        onDismiss = { showRetranslateDialog = false },
                        onConfirm = { providerOverride, customNote ->
                            showRetranslateDialog = false
                            launchWithNotificationPrompt(
                                DubbingStudioUiEvent.RetranslateSelectedSegments(
                                    providerOverride = providerOverride,
                                    customInstruction = customNote,
                                )
                            )
                        },
                    )
                }
            }
        }
    }
}

private fun shareLocalFile(context: Context, path: String, mimeType: String, chooserTitle: String) {
    val file = File(path)
    if (!file.exists()) return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, chooserTitle))
}

@Composable
private fun SubtitlePauseActionStrip(
    hasOriginal: Boolean,
    hasImported: Boolean,
    isBusy: Boolean,
    onExportSourceSrt: () -> Unit,
    onImportSrt: () -> Unit,
    onContinue: () -> Unit,
) {
    val palette = NexoTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("subtitle_pause_action_strip"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = if (hasOriginal && hasImported) {
                stringResource(R.string.dubbing_sub_priority_hint)
            } else {
                stringResource(R.string.dubbing_sub_pause_hint)
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (hasOriginal && hasImported) palette.fits else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        NexoTonalButton(
            onClick = onExportSourceSrt,
            enabled = !isBusy && hasOriginal,
            shape = NexoShapes.Control,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier
                .height(36.dp)
                .testTag("studio_export_source_srt_button"),
        ) {
            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(stringResource(R.string.dubbing_sub_export_source_short), maxLines = 1)
        }
        NexoTonalButton(
            onClick = onImportSrt,
            enabled = !isBusy,
            shape = NexoShapes.Control,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier
                .height(36.dp)
                .testTag("studio_import_srt_button"),
        ) {
            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(stringResource(R.string.dubbing_sub_import_short), maxLines = 1)
        }
        NexoPrimaryFillButton(
            onClick = onContinue,
            enabled = !isBusy && (hasOriginal || hasImported),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            modifier = Modifier
                .height(36.dp)
                .testTag("studio_continue_banner_button"),
        ) {
            Text(stringResource(R.string.dubbing_sub_continue_cta), maxLines = 1)
        }
    }
}

