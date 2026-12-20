package com.nexo.transvideo.feature.dubbing.impl

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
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
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.nexo.transvideo.core.common.LutParser
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.media.LiveDubOverlayAudioProcessor
import com.nexo.transvideo.core.media.LiveDubOverlayClip
import com.nexo.transvideo.core.media.edit.HevcEncoderSupport
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.LutRef
import com.nexo.transvideo.feature.dubbing.impl.studio.ClipToolPanel
import com.nexo.transvideo.feature.dubbing.impl.studio.RetranslateSelectedDialog
import com.nexo.transvideo.feature.dubbing.impl.studio.SegmentInspector
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioToolRail
import com.nexo.transvideo.feature.dubbing.impl.studio.StudioTopBar
import com.nexo.transvideo.feature.dubbing.impl.studio.TransportBar
import com.nexo.transvideo.feature.dubbing.impl.studio.VideoPreviewPane
import com.nexo.transvideo.feature.dubbing.impl.studio.rememberAddClipPicker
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

    val openAddClipPicker = rememberAddClipPicker { uriString, displayName ->
        viewModel.onEvent(DubbingStudioUiEvent.AddClipFromUri(uriString, displayName))
    }

    val musicPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            uiScope.launch {
                val metaResult = withContext(Dispatchers.IO) {
                    runCatching {
                        val name = resolveAudioDisplayName(context, uri)
                        val durMs = resolveAudioDurationMs(context, uri)
                        name to durMs
                    }
                }
                metaResult.onSuccess { (name, durMs) ->
                    viewModel.onEvent(
                        DubbingStudioUiEvent.AddMusicTrack(
                            uriString = uri.toString(),
                            displayName = name,
                            durationMs = durMs,
                        )
                    )
                }.onFailure {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(context.getString(R.string.dubbing_edit_music_import_err))
                }
            }
        }
    }

    val lutPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            uiScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val fileName = resolveAudioDisplayName(context, uri).ifBlank { "custom.cube" }
                        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                            ?: error("Empty stream")
                        val parsed = LutParser.parseByExtension(fileName, text).getOrThrow()
                        val lutDir = File(context.filesDir, "luts").apply { mkdirs() }
                        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                        val outFile = File(lutDir, safeName)
                        outFile.writeText(text)
                        LutRef(
                            path = outFile.absolutePath,
                            name = parsed.title.ifBlank { safeName },
                            size = parsed.size,
                            intensity = 1f,
                        )
                    }
                }
                res.onSuccess { lutRef ->
                    val targetClip = state.selectedClip ?: state.displayVideoClips.firstOrNull()
                    if (targetClip != null) {
                        val nextAdj = (targetClip.adjustments ?: ColorAdjustments()).copy(lutRef = lutRef)
                        viewModel.onEvent(DubbingStudioUiEvent.SetClipColorAdjustments(targetClip.id, nextAdj))
                    }
                }.onFailure { err ->
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.dubbing_edit_lut_err, err.message ?: "invalid"),
                    )
                }
            }
        }
    }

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

    LaunchedEffect(activeVideoUri, activeClipsForPlayer, project?.mediaSources, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        val pos = state.playheadMs
        if (activeClipsForPlayer.isNotEmpty() && project != null) {
            val items = activeClipsForPlayer.mapNotNull { clip ->
                val uriStr = project.resolveSourceUri(clip.sourceId) ?: return@mapNotNull null
                MediaItem.Builder()
                    .setUri(Uri.parse(uriStr))
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(clip.srcStartMs.coerceAtLeast(0L))
                            .setEndPositionMs(clip.srcEndMs.coerceAtLeast(clip.srcStartMs + 1L))
                            .build()
                    )
                    .build()
            }
            if (items.isNotEmpty()) {
                player.setMediaItems(items)
                player.prepare()
                val mapped = TimelineMapper.timelineToSource(activeClipsForPlayer, pos)
                val clip = activeClipsForPlayer.getOrNull(mapped.clipIndex)
                if (clip != null) {
                    val localMs = (mapped.srcMs - clip.srcStartMs).coerceAtLeast(0L)
                    playbackPosMsRef.set(pos)
                    player.seekTo(mapped.clipIndex.coerceAtMost(items.lastIndex), localMs)
                }
            }
        } else {
            val uri = activeVideoUri ?: return@LaunchedEffect
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            if (pos > 0L) {
                playbackPosMsRef.set(pos)
                player.seekTo(pos)
            }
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

    LaunchedEffect(state.isPlaying, activeClipsForPlayer, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        while (state.isPlaying) {
            if (player.playbackState == Player.STATE_ENDED) {
                viewModel.onEvent(DubbingStudioUiEvent.SetPlaying(false))
            } else {
                val pos = if (activeClipsForPlayer.isNotEmpty()) {
                    val idx = player.currentMediaItemIndex.coerceIn(0, activeClipsForPlayer.lastIndex)
                    val clip = activeClipsForPlayer[idx]
                    val targetSpeed = clip.safeSpeed
                    if (kotlin.math.abs(player.playbackParameters.speed - targetSpeed) > 0.01f) {
                        player.playbackParameters = PlaybackParameters(targetSpeed)
                    }
                    val startTl = TimelineMapper.clipStartMs(activeClipsForPlayer, idx)
                    startTl + (player.currentPosition.coerceAtLeast(0L) / targetSpeed.toDouble()).toLong()
                } else {
                    if (kotlin.math.abs(player.playbackParameters.speed - 1f) > 0.01f) {
                        player.playbackParameters = PlaybackParameters(1f)
                    }
                    player.currentPosition
                }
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
                    val player = exoPlayer
                    if (player != null) {
                        if (activeClipsForPlayer.isNotEmpty()) {
                            val mapped = TimelineMapper.timelineToSource(activeClipsForPlayer, effect.positionMs)
                            val clip = activeClipsForPlayer.getOrNull(mapped.clipIndex)
                            if (clip != null) {
                                val localMs = (mapped.srcMs - clip.srcStartMs).coerceAtLeast(0L)
                                player.seekTo(mapped.clipIndex.coerceAtMost((player.mediaItemCount - 1).coerceAtLeast(0)), localMs)
                            }
                        } else {
                            player.seekTo(effect.positionMs)
                        }
                    }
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
                        studioMode = state.studioMode,
                        hasSelectedClip = state.selectedClipId != null,
                        canSplitClip = state.canSplitAtPlayhead,
                        canDeleteClip = state.displayVideoClips.size > 1,
                        activeClipTool = state.activeClipTool,
                        isClipFrozen = state.selectedClip?.freezeFrame == true,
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
                        onSelectMode = { mode ->
                            viewModel.onEvent(DubbingStudioUiEvent.SetStudioMode(mode))
                        },
                        onEditBackLevel = {
                            viewModel.onEvent(DubbingStudioUiEvent.ClearClipSelection)
                        },
                        onEditAddClip = openAddClipPicker,
                        onEditSplitClip = {
                            viewModel.onEvent(DubbingStudioUiEvent.SplitClipAtPlayhead)
                        },
                        onEditDeleteClip = {
                            viewModel.onEvent(DubbingStudioUiEvent.DeleteSelectedClip)
                        },
                        onEditDuplicateClip = {
                            viewModel.onEvent(DubbingStudioUiEvent.DuplicateSelectedClip)
                        },
                        onEditOpenTool = { tool ->
                            viewModel.onEvent(DubbingStudioUiEvent.OpenClipTool(tool))
                        },
                        onEditRotateClip = {
                            viewModel.onEvent(DubbingStudioUiEvent.RotateSelectedClip)
                        },
                        onEditFlipClip = {
                            viewModel.onEvent(DubbingStudioUiEvent.ToggleFlipSelectedClipH)
                        },
                        onEditToggleFreeze = {
                            viewModel.onEvent(DubbingStudioUiEvent.ToggleFreezeSelectedClip)
                        },
                    )

                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        StudioTopBar(
                            project = project,
                            isBusy = state.progress != null,
                            studioMode = state.studioMode,
                            clipCount = state.displayVideoClips.size,
                            onBack = onBack,
                            onAnalyze = { launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze) },
                            onContinueFromSubtitles = {
                                launchWithNotificationPrompt(DubbingStudioUiEvent.ContinueFromSubtitles)
                            },
                            onDubAndExport = { launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport) },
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
                            val laneHeight = when {
                                totalWorkspaceHeight >= 400.dp -> 38.dp
                                else -> 34.dp
                            }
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
                                } else null
                            }
                            val sourceAspect = remember(project.width, project.height) {
                                if (project.width > 0 && project.height > 0) {
                                    (project.width.toFloat() / project.height.toFloat()).coerceIn(0.45f, 2.4f)
                                } else {
                                    16f / 9f
                                }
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
                                        onCommitCrop = {
                                            viewModel.onEvent(DubbingStudioUiEvent.CommitClipPropertyEdit)
                                        },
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
                                                onPreviewSpeed = { id, spd ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.PreviewClipSpeed(id, spd))
                                                },
                                                onSetSpeed = { id, spd ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipSpeed(id, spd))
                                                },
                                                onPreviewVolume = { id, vol ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.PreviewClipVolume(id, vol))
                                                },
                                                onPreviewFades = { id, fi, fo ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.PreviewClipFades(id, fi, fo))
                                                },
                                                onSetCrop = { id, rect ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipCrop(id, rect))
                                                },
                                                onCommitPropertyEdit = {
                                                    viewModel.onEvent(DubbingStudioUiEvent.CommitClipPropertyEdit)
                                                },
                                                onSetCanvas = { nextCanvas ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetCanvasSpec(nextCanvas))
                                                },
                                                fallbackClip = state.displayVideoClips.firstOrNull(),
                                                overlays = project.overlays,
                                                selectedOverlayId = state.selectedOverlayId,
                                                musicTracks = project.musicTracks,
                                                selectedMusicTrackId = state.selectedMusicTrackId,
                                                totalDurationMs = TimelineMapper.totalDurationMs(
                                                    state.displayVideoClips,
                                                    project.durationMs,
                                                ),
                                                onSelectOverlay = { ovId ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SelectOverlay(ovId))
                                                },
                                                onAddTextOverlay = {
                                                    viewModel.onEvent(
                                                        DubbingStudioUiEvent.AddTextOverlay(
                                                            text = context.getString(R.string.dubbing_edit_text_default),
                                                        )
                                                    )
                                                },
                                                onUpdateOverlay = { item ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.UpdateOverlay(item))
                                                },
                                                onDeleteOverlay = { ovId ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.DeleteOverlay(ovId))
                                                },
                                                onSelectMusicTrack = { trId ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SelectMusicTrack(trId))
                                                },
                                                onAddMusicClick = {
                                                    musicPickerLauncher.launch(arrayOf("audio/*"))
                                                },
                                                onUpdateMusicTrack = { track ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.UpdateMusicTrack(track))
                                                },
                                                onDeleteMusicTrack = { trId ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.DeleteMusicTrack(trId))
                                                },
                                                onPreviewFilter = { id, filter ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.PreviewClipFilter(id, filter))
                                                },
                                                onSetFilter = { id, filter ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipFilter(id, filter))
                                                },
                                                onSetTransition = { id, transition ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipTransition(id, transition))
                                                },
                                                onApplyTransitionToAll = { transition ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.ApplyTransitionToAll(transition))
                                                },
                                                onAddSticker = { glyph ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.AddStickerOverlay(glyph))
                                                },
                                                effects = project.effectClips,
                                                markers = project.markers,
                                                mainTrackMagnet = project.mainTrackMagnet,
                                                playheadMs = state.playheadMs,
                                                onSetSpeedCurve = { id, curve ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipSpeedCurve(id, curve))
                                                },
                                                onSetReversed = { id, rev ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipReversed(id, rev))
                                                },
                                                onSetSmoothSlowMo = { id, smooth ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipSmoothSlowMo(id, smooth))
                                                },
                                                onSetBlendOpacity = { id, mode, op ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipBlendOpacity(id, mode, op))
                                                },
                                                onSetMask = { id, mask ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipMask(id, mask))
                                                },
                                                onSetChromaKey = { id, ck ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipChromaKey(id, ck))
                                                },
                                                onSetColorAdjustments = { id, adj ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.SetClipColorAdjustments(id, adj))
                                                },
                                                onImportLutClick = {
                                                    lutPickerLauncher.launch(arrayOf("*/*"))
                                                },
                                                onAddEffect = { fxId, intensity ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.AddEffectClip(fxId, intensity))
                                                },
                                                onDeleteEffect = { fxId ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.DeleteEffectClip(fxId))
                                                },
                                                onAddMarkerAtPlayhead = {
                                                    viewModel.onEvent(DubbingStudioUiEvent.AddMarkerAtPlayhead)
                                                },
                                                onDeleteMarker = { mkId ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.DeleteMarker(mkId))
                                                },
                                                onToggleMainTrackMagnet = { magnet ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.ToggleMainTrackMagnet(magnet))
                                                },
                                                onSplitAllAtPlayhead = {
                                                    viewModel.onEvent(DubbingStudioUiEvent.SplitAllOverlaysAtPlayhead)
                                                },
                                                onToggleKeyframeAtPlayhead = { ov ->
                                                    viewModel.onEvent(DubbingStudioUiEvent.ToggleOverlayKeyframeAtPlayhead(ov))
                                                },
                                            )
                                        }
                                    } else {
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
                                    durationMs = TimelineMapper.totalDurationMs(state.displayVideoClips, project.durationMs),
                                    isPlaying = state.isPlaying,
                                    showUndoRedo = state.studioMode == StudioMode.EDIT,
                                    canUndo = state.canUndo,
                                    canRedo = state.canRedo,
                                    onUndo = { viewModel.onEvent(DubbingStudioUiEvent.UndoEdit) },
                                    onRedo = { viewModel.onEvent(DubbingStudioUiEvent.RedoEdit) },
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
                                    durationMs = TimelineMapper.totalDurationMs(state.displayVideoClips, project.durationMs),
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
                                    videoClips = state.displayVideoClips,
                                    selectedClipId = state.selectedClipId,
                                    isEditMode = state.studioMode == StudioMode.EDIT,
                                    isReorderMode = state.isReorderMode,
                                    sourceThumbnails = state.sourceThumbnails,
                                    onRequestSourceThumbnail = { sourceId, bucketMs ->
                                        viewModel.loadSourceThumbnail(sourceId, bucketMs)
                                    },
                                    onSelectClip = { clipId ->
                                        viewModel.onEvent(DubbingStudioUiEvent.SelectClip(clipId))
                                    },
                                    onEnterReorderMode = {
                                        viewModel.onEvent(DubbingStudioUiEvent.EnterReorderMode)
                                    },
                                    onExitReorderMode = {
                                        viewModel.onEvent(DubbingStudioUiEvent.ExitReorderMode)
                                    },
                                    onMoveClip = { fromIdx, toIdx ->
                                        viewModel.onEvent(DubbingStudioUiEvent.MoveClip(fromIdx, toIdx))
                                    },
                                    onPreviewTrimStart = { clipId, newSrcStart ->
                                        viewModel.onEvent(DubbingStudioUiEvent.PreviewTrimClipStart(clipId, newSrcStart))
                                    },
                                    onPreviewTrimEnd = { clipId, newSrcEnd ->
                                        viewModel.onEvent(DubbingStudioUiEvent.PreviewTrimClipEnd(clipId, newSrcEnd))
                                    },
                                    onCommitTrim = {
                                        viewModel.onEvent(DubbingStudioUiEvent.CommitTrim)
                                    },
                                    onAddClipClick = openAddClipPicker,
                                    overlays = project.overlays,
                                    selectedOverlayId = state.selectedOverlayId,
                                    musicTracks = project.musicTracks,
                                    selectedMusicTrackId = state.selectedMusicTrackId,
                                    onSelectOverlay = { ovId ->
                                        viewModel.onEvent(DubbingStudioUiEvent.SelectOverlay(ovId))
                                    },
                                    onSelectMusicTrack = { trId ->
                                        viewModel.onEvent(DubbingStudioUiEvent.SelectMusicTrack(trId))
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

                // Floating Video Edited / Needs Re-export Banner below top bar
                if (state.needsReexportBanner &&
                    state.progress == null &&
                    state.quotaNotice == null &&
                    state.completionSummary == null
                ) {
                    Surface(
                        shape = NexoShapes.Control,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shadowElevation = 3.dp,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(
                                top = 52.dp,
                                start = if (state.isRailCollapsed) 12.dp else 66.dp,
                                end = 12.dp,
                            )
                            .testTag("edit_changed_banner"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.dubbing_edit_banner_changed_msg),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            NexoTonalButton(
                                onClick = {
                                    if (project.segments.isNotEmpty()) {
                                        launchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase2DubAndExport)
                                    } else {
                                        viewModel.onEvent(DubbingStudioUiEvent.ExportEditedVideo)
                                    }
                                },
                                shape = NexoShapes.Control,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("edit_changed_banner_cta"),
                            ) {
                                Text(
                                    text = stringResource(R.string.dubbing_edit_banner_reexport),
                                    maxLines = 1,
                                )
                            }
                        }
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
                        exportConfig = project.exportConfig,
                        showHevcOption = showHevcOption,
                        onUpdateExportConfig = { cfg ->
                            viewModel.onEvent(DubbingStudioUiEvent.UpdateExportConfig(cfg))
                        },
                        onApplyPlatformPreset = { preset ->
                            viewModel.onEvent(DubbingStudioUiEvent.ApplyExportPlatformPreset(preset))
                        },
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

private fun resolveAudioDisplayName(context: Context, uri: Uri): String =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                } else null
            }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()

private fun resolveAudioDurationMs(context: Context, uri: Uri): Long =
    runCatching {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            runCatching { mmr.release() }
        }
    }.getOrDefault(0L)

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

