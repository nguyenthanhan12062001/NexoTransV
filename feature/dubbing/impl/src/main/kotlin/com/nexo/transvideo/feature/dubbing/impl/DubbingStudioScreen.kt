package com.nexo.transvideo.feature.dubbing.impl

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.ui.PlayerView
import com.nexo.transvideo.core.media.LiveDubOverlayAudioProcessor
import com.nexo.transvideo.core.media.LiveDubOverlayClip
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.DurationFitStatus
import com.nexo.transvideo.core.model.ProjectStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
                is DubbingStudioEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.text.resolve(context))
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
                        snackbarHostState.showSnackbar(
                            err.message ?: context.getString(R.string.dubbing_audition_play_err)
                        )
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
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            if (project == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.dubbing_loading_project), style = MaterialTheme.typography.bodyLarge)
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StudioTopBar(
                        project = project,
                        isBusy = state.progress != null,
                        onBack = onBack,
                        onOpenSpeakersGlossary = { viewModel.onEvent(DubbingStudioUiEvent.SetSpeakerGlossaryOpen(true)) },
                        onOpenAudioSettings = { viewModel.onEvent(DubbingStudioUiEvent.SetAudioSettingsOpen(true)) },
                        onAnalyze = { launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                        onDubAndExport = { launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport) },
                        onSaveGallery = { viewModel.onEvent(DubbingStudioUiEvent.ExportToGallery) },
                        onShareVideo = { viewModel.onEvent(DubbingStudioUiEvent.ShareOutputVideo) },
                        onShareSrt = { viewModel.onEvent(DubbingStudioUiEvent.ShareSrtSubtitle) },
                    )

                    if (state.completionSummary != null && state.progress == null) {
                        CompletionSummaryBanner(
                            summary = state.completionSummary!!,
                            onJumpToReview = { viewModel.onEvent(DubbingStudioUiEvent.JumpToFirstReviewSegment) },
                            onPreviewNow = { viewModel.onEvent(DubbingStudioUiEvent.PreviewDubbedNow) },
                            onSaveGallery = { viewModel.onEvent(DubbingStudioUiEvent.ExportToGallery) },
                            onDismiss = { viewModel.onEvent(DubbingStudioUiEvent.DismissCompletionSummary) },
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(0.60f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        VideoPreviewPane(
                            project = project,
                            exoPlayer = exoPlayer,
                            isPlaying = state.isPlaying,
                            previewMode = state.previewMode,
                            hasSynthesizedClips = state.hasSynthesizedClips,
                            liveDubOverlayEnabled = state.liveDubOverlayEnabled,
                            subtitleText = state.subtitleAtPlayhead?.translatedText,
                            onTogglePlay = { viewModel.onEvent(DubbingStudioUiEvent.TogglePlayPause) },
                            onSeekRelative = { delta -> viewModel.onEvent(DubbingStudioUiEvent.SeekRelative(delta)) },
                            onToggleAudioMode = { viewModel.onEvent(DubbingStudioUiEvent.TogglePreviewAudioMode) },
                            onToggleLiveOverlay = { viewModel.onEvent(DubbingStudioUiEvent.ToggleLiveDubOverlay) },
                            modifier = Modifier
                                .weight(0.55f)
                                .fillMaxHeight(),
                        )

                        ContextInspectorPane(
                            state = state,
                            onSelectTab = { viewModel.onEvent(DubbingStudioUiEvent.SelectInspectorTab(it)) },
                            onSelectSegment = { seg -> viewModel.onEvent(DubbingStudioUiEvent.SelectSegment(seg.id, true)) },
                            onEditSegment = { seg -> viewModel.onEvent(DubbingStudioUiEvent.OpenEditSegment(seg.id)) },
                            onToggleMute = { seg -> viewModel.onEvent(DubbingStudioUiEvent.ToggleMuteSegment(seg)) },
                            onAudition = { seg -> viewModel.onEvent(DubbingStudioUiEvent.AuditionSegmentTts(seg.id)) },
                            modifier = Modifier
                                .weight(0.45f)
                                .fillMaxHeight(),
                        )
                    }

                    DubbingTimelineCanvas(
                        durationMs = project.durationMs,
                        playheadMs = state.playheadMs,
                        pxPerSec = state.pxPerSec,
                        waveform = state.waveform,
                        segments = project.segments,
                        selectedSegmentId = state.selectedSegmentId,
                        onScrubTo = { ms -> viewModel.onEvent(DubbingStudioUiEvent.ScrubTo(ms)) },
                        onSelectSegment = { seg -> viewModel.onEvent(DubbingStudioUiEvent.SelectSegment(seg.id, true)) },
                        onZoomChange = { factor -> viewModel.onEvent(DubbingStudioUiEvent.ChangeZoom(factor)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(0.40f),
                    )
                }

                state.progress?.let { progress ->
                    if (state.isProgressMinimized) {
                        DockedProcessingBanner(
                            progress = progress,
                            onExpand = { viewModel.onEvent(DubbingStudioUiEvent.ToggleProgressMinimized) },
                            onCancel = { viewModel.onEvent(DubbingStudioUiEvent.CancelPipeline) },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    } else {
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

@Composable
private fun StudioTopBar(
    project: DubbingProject,
    isBusy: Boolean,
    onBack: () -> Unit,
    onOpenSpeakersGlossary: () -> Unit,
    onOpenAudioSettings: () -> Unit,
    onAnalyze: () -> Unit,
    onDubAndExport: () -> Unit,
    onSaveGallery: () -> Unit,
    onShareVideo: () -> Unit,
    onShareSrt: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("studio_back_button")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.dubbing_back_cd))
                }
                Column {
                    Text(
                        text = project.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            R.string.dubbing_studio_meta,
                            project.sourceLanguage.code.uppercase(),
                            project.segments.size,
                            stringResource(project.stage.toDubbingLabelRes()),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = onOpenSpeakersGlossary,
                    enabled = !isBusy,
                    modifier = Modifier.testTag("studio_speakers_glossary_button"),
                ) {
                    Icon(Icons.Default.Groups, contentDescription = stringResource(R.string.dubbing_speakers_glossary_cd))
                }

                IconButton(
                    onClick = onOpenAudioSettings,
                    enabled = !isBusy,
                    modifier = Modifier.testTag("studio_audio_settings_button"),
                ) {
                    Icon(Icons.Default.Tune, contentDescription = stringResource(R.string.dubbing_audio_settings_cd))
                }

                OutlinedButton(
                    onClick = onAnalyze,
                    enabled = !isBusy,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("studio_analyze_button"),
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = stringResource(R.string.dubbing_analyze_cd), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(
                            if (project.segments.isEmpty()) R.string.dubbing_analyze else R.string.dubbing_retranslate
                        )
                    )
                }

                if (project.segments.isNotEmpty()) {
                    Button(
                        onClick = onDubAndExport,
                        enabled = !isBusy,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("studio_dub_export_button"),
                    ) {
                        Icon(Icons.Default.RecordVoiceOver, contentDescription = stringResource(R.string.dubbing_dub_export_cd), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(
                                if (project.stage == ProjectStage.COMPLETED) R.string.dubbing_redub else R.string.dubbing_dub_export
                            )
                        )
                    }
                }

                if (project.outputVideoPath != null) {
                    IconButton(onClick = onSaveGallery, modifier = Modifier.testTag("studio_save_gallery_button")) {
                        Icon(Icons.Default.SaveAlt, contentDescription = stringResource(R.string.dubbing_save_gallery_cd))
                    }
                    IconButton(onClick = onShareVideo, modifier = Modifier.testTag("studio_share_video_button")) {
                        Icon(Icons.Default.Share, contentDescription = stringResource(R.string.dubbing_share_video_cd))
                    }
                }
                if (project.outputSrtPath != null) {
                    IconButton(onClick = onShareSrt, modifier = Modifier.testTag("studio_share_srt_button")) {
                        Icon(Icons.Default.Subtitles, contentDescription = stringResource(R.string.dubbing_share_srt_cd))
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoPreviewPane(
    project: DubbingProject,
    exoPlayer: ExoPlayer?,
    isPlaying: Boolean,
    previewMode: PreviewAudioMode,
    hasSynthesizedClips: Boolean,
    liveDubOverlayEnabled: Boolean,
    subtitleText: String?,
    onTogglePlay: () -> Unit,
    onSeekRelative: (Long) -> Unit,
    onToggleAudioMode: () -> Unit,
    onToggleLiveOverlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.scrim),
                contentAlignment = Alignment.Center,
            ) {
                if (exoPlayer != null) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                player = exoPlayer
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                            }
                        },
                        update = { pv -> if (pv.player !== exoPlayer) pv.player = exoPlayer },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = "${project.title} (${project.width}x${project.height})",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }

                if (!subtitleText.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onSeekRelative(-5_000L) }, modifier = Modifier.testTag("preview_seek_back")) {
                        Icon(Icons.Default.Replay5, contentDescription = stringResource(R.string.dubbing_seek_back_cd))
                    }
                    IconButton(onClick = onTogglePlay, modifier = Modifier.testTag("preview_play_pause")) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = stringResource(R.string.dubbing_play_pause_cd),
                        )
                    }
                    IconButton(onClick = { onSeekRelative(5_000L) }, modifier = Modifier.testTag("preview_seek_forward")) {
                        Icon(Icons.Default.Forward5, contentDescription = stringResource(R.string.dubbing_seek_forward_cd))
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasSynthesizedClips) {
                        FilterChip(
                            selected = liveDubOverlayEnabled,
                            onClick = onToggleLiveOverlay,
                            label = {
                                Text(
                                    text = stringResource(R.string.dubbing_preview_live_overlay),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                )
                            },
                            modifier = Modifier.testTag("preview_live_overlay_toggle"),
                        )
                    }

                    val hasDubbed = !project.outputVideoPath.isNullOrBlank()
                    FilterChip(
                        selected = !liveDubOverlayEnabled && previewMode == PreviewAudioMode.DUBBED_IF_AVAILABLE && hasDubbed,
                        onClick = onToggleAudioMode,
                        enabled = hasDubbed && !liveDubOverlayEnabled,
                        label = {
                            Text(
                                text = stringResource(
                                    when {
                                        !hasDubbed -> R.string.dubbing_preview_original
                                        previewMode == PreviewAudioMode.DUBBED_IF_AVAILABLE -> R.string.dubbing_preview_ab_dubbed
                                        else -> R.string.dubbing_preview_ab_original
                                    }
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                            )
                        },
                        modifier = Modifier.testTag("preview_ab_toggle"),
                    )
                }
            }
        }
    }
}

@Composable
private fun ContextInspectorPane(
    state: DubbingStudioUiState,
    onSelectTab: (InspectorTab) -> Unit,
    onSelectSegment: (DubSegment) -> Unit,
    onEditSegment: (DubSegment) -> Unit,
    onToggleMute: (DubSegment) -> Unit,
    onAudition: (DubSegment) -> Unit,
    modifier: Modifier = Modifier,
) {
    val segments = state.project?.segments.orEmpty()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = state.inspectorTab == InspectorTab.SELECTED_DETAIL,
                    onClick = { onSelectTab(InspectorTab.SELECTED_DETAIL) },
                    label = { Text(stringResource(R.string.dubbing_tab_detail), style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("inspector_tab_detail"),
                )
                FilterChip(
                    selected = state.inspectorTab == InspectorTab.ALL_SEGMENTS,
                    onClick = { onSelectTab(InspectorTab.ALL_SEGMENTS) },
                    label = { Text(stringResource(R.string.dubbing_tab_all, segments.size), style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("inspector_tab_list"),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            if (segments.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = state.project?.lastError ?: stringResource(R.string.dubbing_inspector_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.project?.lastError != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (state.inspectorTab == InspectorTab.SELECTED_DETAIL) {
                val active = state.activePlayheadSegment ?: segments.first()
                SelectedSegmentInspector(
                    segment = active,
                    isAuditioning = state.isAuditioning,
                    onEdit = { onEditSegment(active) },
                    onToggleMute = { onToggleMute(active) },
                    onAudition = { onAudition(active) },
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(segments, key = { it.id }) { seg ->
                        val isSelected = seg.id == state.activePlayheadSegment?.id
                        Card(
                            onClick = { onSelectSegment(seg) },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                else MaterialTheme.colorScheme.surfaceContainer,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("segment_list_item_${seg.index}"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "#${seg.index + 1} • ${seg.speakerLabel} • ${stringResource(fitLabelRes(seg))}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = seg.translatedText,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = { onEditSegment(seg) },
                                    modifier = Modifier.testTag("list_edit_segment_${seg.index}"),
                                ) {
                                    Icon(
                                        Icons.Default.Edit,
                                        contentDescription = stringResource(R.string.dubbing_edit_segment_cd, seg.index + 1),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedSegmentInspector(
    segment: DubSegment,
    isAuditioning: Boolean,
    onEdit: () -> Unit,
    onToggleMute: () -> Unit,
    onAudition: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_segment_title, segment.index + 1, segment.durationMs / 1000f),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = segment.speakerLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = stringResource(fitLabelRes(segment)),
                    style = MaterialTheme.typography.labelSmall,
                    color = when (segment.fitStatus) {
                        DurationFitStatus.FITS -> MaterialTheme.colorScheme.primary
                        DurationFitStatus.TIGHT -> MaterialTheme.colorScheme.tertiary
                        DurationFitStatus.OVERFLOW -> MaterialTheme.colorScheme.error
                    },
                )
            }

            Text(
                text = stringResource(R.string.dubbing_source_prefix, segment.sourceText),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = segment.translatedText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(10.dp),
                )
            }

            if (segment.needsReview && !segment.qualityNote.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.dubbing_quality_review_prefix, segment.qualityNote.orEmpty()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onEdit,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("inspector_edit_button"),
            ) {
                Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.dubbing_edit_btn_cd), modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.dubbing_edit_btn))
            }

            OutlinedButton(
                onClick = onAudition,
                enabled = !isAuditioning,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("inspector_audition_button"),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.dubbing_audition_cd), modifier = Modifier.size(18.dp))
            }

            IconButton(
                onClick = onToggleMute,
                modifier = Modifier.testTag("inspector_mute_button"),
            ) {
                Icon(
                    imageVector = if (segment.isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = stringResource(
                        if (segment.isMuted) R.string.dubbing_unmute_cd else R.string.dubbing_mute_cd
                    ),
                )
            }
        }
    }
}

private fun fitLabelRes(segment: DubSegment): Int = when {
    segment.isMuted -> R.string.dubbing_fit_muted
    segment.fitStatus == DurationFitStatus.FITS -> R.string.dubbing_fit_fits
    segment.fitStatus == DurationFitStatus.TIGHT -> R.string.dubbing_fit_tight
    else -> R.string.dubbing_fit_overflow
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
