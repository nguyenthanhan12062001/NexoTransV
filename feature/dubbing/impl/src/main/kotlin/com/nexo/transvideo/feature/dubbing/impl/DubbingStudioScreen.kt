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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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
import com.nexo.transvideo.feature.dubbing.impl.studio.SegmentInspector
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioToolRail
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioTopBar
import com.nexo.transvideo.feature.dubbing.impl.studio.TransportBar
import com.nexo.transvideo.feature.dubbing.impl.studio.VideoPreviewPane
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
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var askedNotificationThisSession by remember { mutableStateOf(false) }
    var pendingPipelineEvent by remember { mutableStateOf<DubbingStudioUiEvent?>(null) }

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

    BackHandler(onBack = onBack)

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
                .windowInsetsPadding(WindowInsets.safeDrawing),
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
                        isSpeedPanelOpen = state.isSpeedPanelOpen,
                        isSubtitleLaneVisible = state.isSubtitleLaneVisible,
                        isSpeakerSheetOpen = state.isSpeakerGlossaryOpen,
                        isAudioSheetOpen = state.isAudioSettingsOpen,
                        enabled = state.progress == null,
                        onToggleDialogueTab = {
                            if (state.isSpeedPanelOpen) {
                                viewModel.onEvent(DubbingStudioUiEvent.SetSpeedPanelOpen(false))
                            } else {
                                val next = if (state.inspectorTab == InspectorTab.SELECTED_DETAIL) {
                                    InspectorTab.ALL_SEGMENTS
                                } else {
                                    InspectorTab.SELECTED_DETAIL
                                }
                                viewModel.onEvent(DubbingStudioUiEvent.SelectInspectorTab(next))
                            }
                        },
                        onOpenSpeakersGlossary = {
                            viewModel.onEvent(DubbingStudioUiEvent.SetSpeakerGlossaryOpen(true))
                        },
                        onOpenAudioSettings = {
                            viewModel.onEvent(DubbingStudioUiEvent.SetAudioSettingsOpen(true))
                        },
                        onToggleSubtitleLane = {
                            userToggledSubtitleLane = true
                            viewModel.onEvent(DubbingStudioUiEvent.ToggleSubtitleLane)
                        },
                        onToggleSpeedPanel = {
                            viewModel.onEvent(DubbingStudioUiEvent.SetSpeedPanelOpen(!state.isSpeedPanelOpen))
                        },
                    )

                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        StudioTopBar(
                            project = project,
                            isBusy = state.progress != null,
                            onBack = onBack,
                            onAnalyze = { launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                            onDubAndExport = { launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport) },
                            onSaveGallery = { viewModel.onEvent(DubbingStudioUiEvent.ExportToGallery) },
                            onShareVideo = { viewModel.onEvent(DubbingStudioUiEvent.ShareOutputVideo) },
                            onShareSrt = { viewModel.onEvent(DubbingStudioUiEvent.ShareSrtSubtitle) },
                        )

                        BoxWithConstraints(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            val totalWorkspaceHeight = maxHeight + 48.dp
                            val laneHeight = when {
                                totalWorkspaceHeight >= 400.dp -> 30.dp
                                else -> 26.dp
                            }
                            val compactInspector = totalWorkspaceHeight < 400.dp
                            val effectiveShowSubtitles = if (totalWorkspaceHeight < 360.dp && !userToggledSubtitleLane) {
                                false
                            } else {
                                state.isSubtitleLaneVisible
                            }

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

                                MultiTrackTimeline(
                                    durationMs = project.durationMs,
                                    playheadMs = state.playheadMs,
                                    pxPerSec = state.pxPerSec,
                                    waveform = state.waveform,
                                    segments = project.segments,
                                    selectedSegmentId = state.selectedSegmentId,
                                    thumbnails = state.thumbnails,
                                    showSubtitleLane = effectiveShowSubtitles,
                                    laneHeight = laneHeight,
                                    onRequestThumbnail = { bucketMs -> viewModel.loadThumbnail(bucketMs) },
                                    onScrubTo = { ms -> viewModel.onEvent(DubbingStudioUiEvent.ScrubTo(ms)) },
                                    onSelectSegment = { seg ->
                                        viewModel.onEvent(DubbingStudioUiEvent.SelectSegment(seg.id, true))
                                    },
                                    onZoomChange = { factor -> viewModel.onEvent(DubbingStudioUiEvent.ChangeZoom(factor)) },
                                )
                            }
                        }
                    }
                }

                // Floating Completion Summary Banner below top bar (never shifts layout)
                state.completionSummary?.let { summary ->
                    if (state.progress == null) {
                        CompletionSummaryBanner(
                            summary = summary,
                            onJumpToReview = { viewModel.onEvent(DubbingStudioUiEvent.JumpToFirstReviewSegment) },
                            onPreviewNow = { viewModel.onEvent(DubbingStudioUiEvent.PreviewDubbedNow) },
                            onSaveGallery = { viewModel.onEvent(DubbingStudioUiEvent.ExportToGallery) },
                            onDismiss = { viewModel.onEvent(DubbingStudioUiEvent.DismissCompletionSummary) },
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 52.dp, start = 64.dp, end = 12.dp),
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
                        onDismiss = { viewModel.onEvent(DubbingStudioUiEvent.SetAudioSettingsOpen(false)) },
                        onSave = { cfg -> viewModel.onEvent(DubbingStudioUiEvent.UpdateAudioConfig(cfg)) },
                    )
                }

                if (state.isSpeakerGlossaryOpen) {
                    SpeakerAndGlossaryDialog(
                        knownSpeakerLabels = project.segments.map { it.speakerLabel }.distinct(),
                        initialProfiles = project.speakerProfiles,
                        initialGlossary = project.glossary,
                        onDismiss = { viewModel.onEvent(DubbingStudioUiEvent.SetSpeakerGlossaryOpen(false)) },
                        onSaveSpeakerProfile = { profile -> viewModel.onEvent(DubbingStudioUiEvent.SaveSpeakerProfile(profile)) },
                        onSaveGlossary = { entries -> viewModel.onEvent(DubbingStudioUiEvent.SaveGlossary(entries)) },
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
