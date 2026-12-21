package com.nexo.transvideo.feature.dubbing.impl.studio

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.nexo.transvideo.core.common.SpeedCurveMapper
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.media.LiveDubOverlayAudioProcessor
import com.nexo.transvideo.core.media.LiveDubOverlayClip
import com.nexo.transvideo.core.media.edit.DynamicStudioGlEffect
import com.nexo.transvideo.core.media.edit.Media3EffectFactory
import com.nexo.transvideo.core.media.edit.StudioGlFrameState
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioEffect
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiEvent
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiState
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioViewModel
import com.nexo.transvideo.feature.dubbing.impl.R
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
@Composable
internal fun rememberSyncedStudioPlayer(
    context: Context,
    viewModel: DubbingStudioViewModel,
    state: DubbingStudioUiState,
    project: DubbingProject?,
    activeVideoUri: Uri?,
    activeClipsForPlayer: List<VideoClip>,
    snackbarHostState: SnackbarHostState,
    haptic: HapticFeedback,
    onOpenModelsManager: () -> Unit,
    onGlPreviewEffectsActiveChanged: (Boolean) -> Unit = {},
): ExoPlayer? {
    val latestClips by rememberUpdatedState(activeClipsForPlayer)
    val latestGlCallback by rememberUpdatedState(onGlPreviewEffectsActiveChanged)

    // Thread-safe playhead mirror for the real-time ExoPlayer audio processor thread.
    val playbackPosMsRef = remember { AtomicLong(0L) }
    val liveGlStateRef = remember { AtomicReference(StudioGlFrameState.IDENTITY) }
    val liveGlEffect = remember(liveGlStateRef) { DynamicStudioGlEffect.forLivePreviewEffect(liveGlStateRef) }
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

    // Keep real-time dub + music overlay processor synced with project segments, music tracks, and audio settings.
    LaunchedEffect(
        state.liveDubOverlayEnabled,
        project?.segments,
        project?.musicTracks,
        project?.audioConfig?.dubVolume,
        project?.audioConfig?.originalVolume,
        project?.audioConfig?.autoDucking,
    ) {
        val cfg = project?.audioConfig
        val dubEnabled = state.liveDubOverlayEnabled
        liveOverlayProcessor.originalVolume = if (dubEnabled) (cfg?.originalVolume ?: 0.25f) else 1.0f
        liveOverlayProcessor.autoDucking = dubEnabled && (cfg?.autoDucking ?: true)
        if (project == null) {
            liveOverlayProcessor.enabled = false
            return@LaunchedEffect
        }
        val clips = withContext(Dispatchers.IO) {
            val list = mutableListOf<LiveDubOverlayClip>()
            if (dubEnabled) {
                project.segments
                    .filter { !it.isMuted && !it.synthesizedAudioPath.isNullOrBlank() }
                    .mapNotNullTo(list) { seg ->
                        LiveDubOverlayClip.fromWavFile(
                            wavPath = seg.synthesizedAudioPath!!,
                            startMs = seg.startMs,
                            maxDurationMs = seg.durationMs,
                            volume = cfg?.dubVolume ?: 1.0f,
                            isVoiceDub = true,
                        )
                    }
            }
            project.musicTracks
                .filter { !it.muted && it.volume > 0.001f && it.uriString.isNotBlank() }
                .mapNotNullTo(list) { mt ->
                    LiveDubOverlayClip.fromAudioUri(
                        context = context,
                        uriString = mt.uriString,
                        startMs = mt.startMs,
                        maxDurationMs = mt.durationMs.coerceAtLeast(100L),
                        volume = mt.volume,
                        isVoiceDub = false,
                        fadeInMs = mt.fadeInMs,
                        fadeOutMs = mt.fadeOutMs,
                        volumeKeyframes = mt.keyframesVolume.map { it.tMs to it.value },
                    )
                }
            list
        }
        liveOverlayProcessor.updateClips(clips)
        liveOverlayProcessor.enabled = clips.isNotEmpty()
    }

    val activeClipInfo = remember(activeClipsForPlayer, state.playheadMs) {
        if (activeClipsForPlayer.isEmpty()) {
            null
        } else {
            val mapped = TimelineMapper.timelineToSource(activeClipsForPlayer, state.playheadMs)
            val clip = activeClipsForPlayer.getOrNull(mapped.clipIndex)
            val startTl = TimelineMapper.clipStartMs(activeClipsForPlayer, mapped.clipIndex)
            clip?.let { it to startTl }
        }
    }

    // Install ONE persistent GL shader program per ExoPlayer lifecycle.
    // Never re-call setVideoEffects() on effect/mask/filter/transform/keyframe edits — eliminates black flash!
    LaunchedEffect(exoPlayer, liveGlEffect) {
        val player = exoPlayer ?: return@LaunchedEffect
        val applied = runCatching {
            player.setVideoEffects(listOf(liveGlEffect))
            true
        }.getOrElse {
            false
        }
        latestGlCallback(applied)
    }

    // Push frame uniforms atomically with zero pipeline reset or frame drop.
    val currentEffects = project?.effectClips.orEmpty()
    val currentOverlays = project?.overlays.orEmpty()
    LaunchedEffect(
        activeClipInfo?.first,
        activeClipInfo?.second,
        currentEffects,
        currentOverlays,
        state.playheadMs,
    ) {
        val info = activeClipInfo
        liveGlStateRef.set(
            StudioGlFrameState.fromClipAndEffects(
                clip = info?.first,
                clipStartTimelineMs = info?.second ?: 0L,
                effects = currentEffects,
                timelineMs = state.playheadMs,
                overlays = currentOverlays,
            )
        )
    }

    // Structural playlist key: ONLY rebuild MediaItems when sources or clip trim ranges truly change
    // (NOT on filter, adjustments, mask, chroma key, volume, opacity, transform, effects, or keyframes!).
    val isTrimPreviewActive = state.pendingTrimClips != null
    val structuralPlaylistKey = remember(
        activeVideoUri,
        isTrimPreviewActive,
        project?.mediaSources,
        activeClipsForPlayer.map { listOf(it.id, it.sourceId, it.srcStartMs, it.srcEndMs, it.timelineDurationMs) },
    ) {
        if (isTrimPreviewActive) {
            null
        } else {
            Triple(
                activeVideoUri?.toString().orEmpty(),
                project?.mediaSources?.map { Triple(it.id, it.uriString, it.kind) }.orEmpty(),
                activeClipsForPlayer.map { Triple(it.id, it.sourceId, it.srcStartMs to it.timelineDurationMs) },
            )
        }
    }

    LaunchedEffect(structuralPlaylistKey, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        if (structuralPlaylistKey == null) return@LaunchedEffect
        val pos = playbackPosMsRef.get().takeIf { it > 0L } ?: state.playheadMs
        val wasPlaying = player.isPlaying
        if (activeClipsForPlayer.isNotEmpty() && project != null) {
            val sourceMap = project.mediaSources.associateBy { it.id }
            val items = activeClipsForPlayer.mapNotNull { clip ->
                val uriStr = project.resolveSourceUri(clip.sourceId) ?: return@mapNotNull null
                val src = sourceMap[clip.sourceId]
                if (src?.isImage == true) {
                    val imgMime = src.mimeType.takeIf { it.startsWith("image/", ignoreCase = true) }
                        ?: MimeTypes.IMAGE_JPEG
                    MediaItem.Builder()
                        .setUri(Uri.parse(uriStr))
                        .setMimeType(imgMime)
                        .setImageDurationMs(clip.timelineDurationMs.coerceAtLeast(VideoClip.MIN_CLIP_DURATION_MS))
                        .build()
                } else {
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
                if (wasPlaying) player.play()
            }
        } else {
            val uri = activeVideoUri ?: return@LaunchedEffect
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            if (pos > 0L) {
                playbackPosMsRef.set(pos)
                player.seekTo(pos)
            }
            if (wasPlaying) player.play()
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

    val latestEffects by rememberUpdatedState(project?.effectClips.orEmpty())
    val latestOverlays by rememberUpdatedState(project?.overlays.orEmpty())
    LaunchedEffect(state.isPlaying, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        var virtualFreezePosMs = state.playheadMs
        var lastTickMs = System.currentTimeMillis()
        while (state.isPlaying) {
            val clipsNow = latestClips
            val now = System.currentTimeMillis()
            val dtMs = (now - lastTickMs).coerceIn(0L, 250L)
            lastTickMs = now
            if (player.playbackState == Player.STATE_ENDED) {
                viewModel.onEvent(DubbingStudioUiEvent.SetPlaying(false))
            } else {
                val pos = if (clipsNow.isNotEmpty()) {
                    val idx = player.currentMediaItemIndex.coerceIn(0, clipsNow.lastIndex)
                    val clip = clipsNow[idx]
                    val startTl = TimelineMapper.clipStartMs(clipsNow, idx)
                    if (clip.freezeFrame) {
                        if (player.isPlaying) player.pause()
                        player.seekTo(idx, 0L)
                        virtualFreezePosMs = (virtualFreezePosMs.coerceAtLeast(startTl) + dtMs)
                        val endTl = startTl + clip.timelineDurationMs
                        if (virtualFreezePosMs >= endTl) {
                            if (idx < clipsNow.lastIndex) {
                                player.seekTo(idx + 1, 0L)
                                player.play()
                                virtualFreezePosMs = endTl
                                endTl
                            } else {
                                viewModel.onEvent(DubbingStudioUiEvent.SetPlaying(false))
                                endTl
                            }
                        } else {
                            virtualFreezePosMs
                        }
                    } else {
                        if (!player.isPlaying) player.play()
                        val srcOffset = player.currentPosition.coerceAtLeast(0L)
                        val targetSpeed = if (clip.speedCurve?.isActive() == true && clip.sourceDurationMs > 0L) {
                            val tNorm = (srcOffset.toFloat() / clip.sourceDurationMs.toFloat()).coerceIn(0f, 1f)
                            SpeedCurveMapper.sampleSpeedAt(clip.speedCurve!!, tNorm)
                        } else {
                            clip.safeSpeed
                        }
                        if (kotlin.math.abs(player.playbackParameters.speed - targetSpeed) > 0.01f) {
                            player.playbackParameters = PlaybackParameters(targetSpeed)
                        }
                        val localTl = if (clip.speedCurve?.isActive() == true) {
                            SpeedCurveMapper.sourceOffsetToTimelineOffset(srcOffset, clip.sourceDurationMs, clip.speedCurve)
                        } else {
                            (srcOffset / targetSpeed.toDouble()).toLong()
                        }
                        val computed = startTl + localTl
                        virtualFreezePosMs = computed
                        computed.toLong()
                    }
                } else {
                    if (kotlin.math.abs(player.playbackParameters.speed - 1f) > 0.01f) {
                        player.playbackParameters = PlaybackParameters(1f)
                    }
                    player.currentPosition
                }
                playbackPosMsRef.set(pos)
                // Smooth 30fps live GL state updates for animated VFX & keyframes during playback
                if (clipsNow.isNotEmpty()) {
                    val m = TimelineMapper.timelineToSource(clipsNow, pos)
                    val c = clipsNow.getOrNull(m.clipIndex)
                    val cStart = TimelineMapper.clipStartMs(clipsNow, m.clipIndex)
                    liveGlStateRef.set(
                        StudioGlFrameState.fromClipAndEffects(c, cStart, latestEffects, pos, latestOverlays)
                    )
                }
                viewModel.onEvent(DubbingStudioUiEvent.UpdatePlayheadFromPlayer(pos))
            }
            delay(33L)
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
                        val clips = latestClips
                        if (clips.isNotEmpty()) {
                            val mapped = TimelineMapper.timelineToSource(clips, effect.positionMs)
                            val clip = clips.getOrNull(mapped.clipIndex)
                            if (clip != null) {
                                val localMs = (mapped.srcMs - clip.srcStartMs).coerceAtLeast(0L)
                                player.seekTo(
                                    mapped.clipIndex.coerceAtMost((player.mediaItemCount - 1).coerceAtLeast(0)),
                                    localMs,
                                )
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

    return exoPlayer
}
