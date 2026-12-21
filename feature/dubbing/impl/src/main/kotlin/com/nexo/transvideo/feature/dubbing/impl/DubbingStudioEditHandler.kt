package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.EditOps
import com.nexo.transvideo.core.common.EditResult
import com.nexo.transvideo.core.common.RemapSegments
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.common.TimelineSyncOps
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.BlendModeKind
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.ChromaKeySpec
import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EasingSpec
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.ExportPlatformPreset
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.LayerMask
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.MediaSource
import com.nexo.transvideo.core.model.NormalizedRect
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.SpeedCurve
import com.nexo.transvideo.core.model.TextStyleSpec
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.Track
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Handles all non-destructive video timeline editing actions, undo/redo snapshots,
 * overlays, music tracks, effects, markers, and edited-video export inside Studio.
 */
internal class DubbingStudioEditHandler(
    private val projectId: String,
    private val dubbingRepository: DubbingRepository,
    private val scope: CoroutineScope,
    private val localState: MutableStateFlow<LocalStudioState>,
    private val currentState: () -> DubbingStudioUiState,
    private val sendEffect: (DubbingStudioEffect) -> Unit,
) {
    private val undoStack = EditUndoStack(maxDepth = 50)
    private val editQueue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (op in editQueue) {
                runCatching { op() }
            }
        }
    }

    internal data class PendingQueuedEdit(
        val nextClips: List<VideoClip>,
        val nextSegments: List<DubSegment>,
        val nextImported: List<DubSegment>,
        val nextSelectedClipId: String?,
        val seekAfterMs: Long? = null,
        val nextCanvas: CanvasSpec,
        val nextOverlays: List<OverlayItem>,
        val nextMusicTracks: List<AudioOverlayTrack>,
        val nextExportConfig: VideoExportConfig,
        val nextTracks: List<Track>,
        val nextMarkers: List<TimelineMarker>,
        val nextEffectClips: List<EffectInstance>,
        val nextMainTrackMagnet: Boolean,
        val nextCoverFrameMs: Long,
        val nextSubtitleTextStyle: TextStyleSpec?,
        val preStateUpdate: ((LocalStudioState) -> LocalStudioState)? = null,
    )

    private fun latestProject(): DubbingProject? =
        dubbingRepository.projects.value.firstOrNull { it.id == projectId } ?: currentState().project

    private val phase1Handler = DubbingStudioPhase1Handler(
        projectId = projectId,
        dubbingRepository = dubbingRepository,
        scope = scope,
        localState = localState,
        undoStack = undoStack,
        currentState = currentState,
        latestProject = ::latestProject,
        sendEffect = sendEffect,
        currentSnapshot = ::currentSnapshot,
        enqueueEdit = { build ->
            editQueue.trySend {
                val latest = latestProject() ?: return@trySend
                val before = currentSnapshot(latest)
                val pending = build(latest, before) ?: return@trySend
                executeCommitSync(latest, before, pending)
            }
        },
        enqueueTask = { task ->
            editQueue.trySend(task)
        },
    )

    fun handleEvent(event: DubbingStudioUiEvent): Boolean {
        if (phase1Handler.handleEvent(event)) return true
        when (event) {
            is DubbingStudioUiEvent.SetStudioMode -> localState.update {
                it.copy(
                    studioMode = event.mode,
                    isReorderMode = if (event.mode == StudioMode.DUB) false else it.isReorderMode,
                    selectedClipId = if (event.mode == StudioMode.DUB) null else it.selectedClipId,
                    selectedClipIds = if (event.mode == StudioMode.DUB) emptySet() else it.selectedClipIds,
                    isClipMultiSelectActive = if (event.mode == StudioMode.DUB) false else it.isClipMultiSelectActive,
                    selectedOverlayId = if (event.mode == StudioMode.DUB) null else it.selectedOverlayId,
                    selectedMusicTrackId = if (event.mode == StudioMode.DUB) null else it.selectedMusicTrackId,
                    activeClipTool = if (event.mode == StudioMode.DUB) null else it.activeClipTool,
                    pendingTrimClips = if (event.mode == StudioMode.DUB) null else it.pendingTrimClips,
                )
            }
            is DubbingStudioUiEvent.SelectClip -> localState.update {
                val keepTool = it.activeClipTool?.takeIf { tool ->
                    tool != ClipTool.CANVAS &&
                        tool != ClipTool.BACKGROUND &&
                        tool != ClipTool.TEXT &&
                        tool != ClipTool.MUSIC &&
                        tool != ClipTool.EFFECTS
                }
                it.copy(
                    studioMode = StudioMode.EDIT,
                    selectedClipId = event.clipId,
                    activeClipTool = keepTool,
                    selectedSegmentId = null,
                    selectedSegmentIdsForRetranslate = emptySet(),
                )
            }
            DubbingStudioUiEvent.ClearClipSelection -> localState.update {
                val keepTool = it.activeClipTool?.takeIf { tool ->
                    tool == ClipTool.CANVAS ||
                        tool == ClipTool.BACKGROUND ||
                        tool == ClipTool.TEXT ||
                        tool == ClipTool.MUSIC ||
                        tool == ClipTool.FILTER ||
                        tool == ClipTool.EFFECTS ||
                        tool == ClipTool.COLOR_GRADE
                }
                it.copy(
                    selectedClipId = null,
                    activeClipTool = keepTool,
                    isReorderMode = false,
                    pendingTrimClips = null,
                )
            }
            DubbingStudioUiEvent.EnterReorderMode -> localState.update {
                it.copy(studioMode = StudioMode.EDIT, activeClipTool = null, isReorderMode = true)
            }
            DubbingStudioUiEvent.ExitReorderMode -> localState.update { it.copy(isReorderMode = false) }
            DubbingStudioUiEvent.SplitClipAtPlayhead -> handleSplitClipAtPlayhead()
            is DubbingStudioUiEvent.PreviewTrimClipStart -> handlePreviewTrimStart(event.clipId, event.newSrcStartMs)
            is DubbingStudioUiEvent.PreviewTrimClipEnd -> handlePreviewTrimEnd(event.clipId, event.newSrcEndMs)
            DubbingStudioUiEvent.CommitTrim -> handleCommitTrim()
            DubbingStudioUiEvent.CancelTrimPreview -> localState.update { it.copy(pendingTrimClips = null) }
            DubbingStudioUiEvent.DeleteSelectedClip -> handleDeleteSelectedClip()
            DubbingStudioUiEvent.DuplicateSelectedClip -> handleDuplicateSelectedClip()
            is DubbingStudioUiEvent.MoveClip -> handleMoveClip(event.fromIndex, event.toIndex)
            is DubbingStudioUiEvent.AddClipFromUri -> handleAddClipFromUri(event.uriString, event.displayName)
            DubbingStudioUiEvent.UndoEdit -> handleUndoEdit()
            DubbingStudioUiEvent.RedoEdit -> handleRedoEdit()
            DubbingStudioUiEvent.ExportEditedVideo -> launchExportEditedVideo()
            is DubbingStudioUiEvent.OpenClipTool -> handleOpenClipTool(event.tool)
            is DubbingStudioUiEvent.PreviewClipSpeed -> handlePreviewClipSpeed(event.clipId, event.speed)
            is DubbingStudioUiEvent.SetClipSpeed -> handleSetClipSpeed(event.clipId, event.speed)
            is DubbingStudioUiEvent.PreviewClipVolume -> handlePreviewClipVolume(event.clipId, event.volume)
            is DubbingStudioUiEvent.PreviewClipFades -> handlePreviewClipFades(event.clipId, event.fadeInMs, event.fadeOutMs)
            is DubbingStudioUiEvent.PreviewClipCrop -> handlePreviewClipCrop(event.clipId, event.crop)
            is DubbingStudioUiEvent.SetClipCrop -> handleSetClipCrop(event.clipId, event.crop)
            DubbingStudioUiEvent.CommitClipPropertyEdit -> handleCommitTrim()
            DubbingStudioUiEvent.CancelClipPropertyPreview -> localState.update { it.copy(pendingTrimClips = null) }
            DubbingStudioUiEvent.RotateSelectedClip -> handleRotateSelectedClip()
            DubbingStudioUiEvent.ToggleFlipSelectedClipH -> handleToggleFlipSelectedClip(horizontal = true)
            DubbingStudioUiEvent.ToggleFlipSelectedClipV -> handleToggleFlipSelectedClip(horizontal = false)
            DubbingStudioUiEvent.ToggleFreezeSelectedClip -> handleToggleFreezeSelectedClip()
            is DubbingStudioUiEvent.SetCanvasSpec -> handleSetCanvasSpec(event.canvas)
            is DubbingStudioUiEvent.SelectOverlay -> localState.update {
                it.copy(
                    studioMode = StudioMode.EDIT,
                    selectedOverlayId = event.overlayId,
                    activeClipTool = if (event.overlayId != null) ClipTool.TEXT else it.activeClipTool,
                )
            }
            is DubbingStudioUiEvent.AddTextOverlay -> handleAddTextOverlay(event.text, event.x, event.y)
            is DubbingStudioUiEvent.UpdateOverlay -> handleUpdateOverlay(event.item)
            is DubbingStudioUiEvent.DeleteOverlay -> handleDeleteOverlay(event.overlayId)
            is DubbingStudioUiEvent.SelectMusicTrack -> localState.update {
                it.copy(
                    studioMode = StudioMode.EDIT,
                    selectedMusicTrackId = event.trackId,
                    activeClipTool = if (event.trackId != null) ClipTool.MUSIC else it.activeClipTool,
                )
            }
            is DubbingStudioUiEvent.AddMusicTrack -> handleAddMusicTrack(event.uriString, event.displayName, event.durationMs)
            is DubbingStudioUiEvent.UpdateMusicTrack -> handleUpdateMusicTrack(event.track)
            is DubbingStudioUiEvent.DeleteMusicTrack -> handleDeleteMusicTrack(event.trackId)
            is DubbingStudioUiEvent.PreviewClipFilter -> handlePreviewClipFilter(event.clipId, event.filter)
            is DubbingStudioUiEvent.SetClipFilter -> handleSetClipFilter(event.clipId, event.filter)
            is DubbingStudioUiEvent.SetClipTransition -> handleSetClipTransition(event.clipId, event.transition)
            is DubbingStudioUiEvent.ApplyTransitionToAll -> handleApplyTransitionToAll(event.transition)
            is DubbingStudioUiEvent.SetClipSpeedCurve -> handleSetClipSpeedCurve(event.clipId, event.speedCurve)
            is DubbingStudioUiEvent.SetClipReversed -> handleSetClipReversed(event.clipId, event.reversed)
            is DubbingStudioUiEvent.SetClipSmoothSlowMo -> handleSetClipSmoothSlowMo(event.clipId, event.enabled)
            is DubbingStudioUiEvent.SetClipFilterIntensity -> handleSetClipFilterIntensity(event.clipId, event.intensity)
            is DubbingStudioUiEvent.SetClipBlendOpacity -> handleSetClipBlendOpacity(event.clipId, event.blendMode, event.opacity)
            is DubbingStudioUiEvent.SetClipMask -> handleSetClipMask(event.clipId, event.mask)
            is DubbingStudioUiEvent.SetClipChromaKey -> handleSetClipChromaKey(event.clipId, event.chromaKey)
            is DubbingStudioUiEvent.SetClipColorAdjustments -> handleSetClipColorAdjustments(event.clipId, event.adjustments)
            is DubbingStudioUiEvent.AddEffectClip -> handleAddEffectClip(event.effectId, event.intensity)
            is DubbingStudioUiEvent.DeleteEffectClip -> handleDeleteEffectClip(event.effectId)
            DubbingStudioUiEvent.AddMarkerAtPlayhead -> handleAddMarkerAtPlayhead()
            is DubbingStudioUiEvent.DeleteMarker -> handleDeleteMarker(event.markerId)
            is DubbingStudioUiEvent.ToggleMainTrackMagnet -> handleToggleMainTrackMagnet(event.enabled)
            DubbingStudioUiEvent.SplitAllOverlaysAtPlayhead -> handleSplitAllOverlaysAtPlayhead()
            is DubbingStudioUiEvent.ToggleOverlayKeyframeAtPlayhead -> handleToggleOverlayKeyframeAtPlayhead(event.overlay)
            is DubbingStudioUiEvent.AddStickerOverlay -> handleAddStickerOverlay(event.glyph)
            is DubbingStudioUiEvent.ApplyExportPlatformPreset -> handleApplyExportPlatformPreset(event.preset)
            is DubbingStudioUiEvent.UpdateExportConfig -> handleUpdateExportConfig(event.config)
            is DubbingStudioUiEvent.DetectMusicBeats -> handleDetectMusicBeats(event.trackId)
            is DubbingStudioUiEvent.PreviewClipTransform -> previewClipTransform {
                EditOps.setClipTransform(it, emptyList(), emptyList(), event.clipId, event.posX, event.posY, event.scale, event.rotationDeg)
            }
            is DubbingStudioUiEvent.SetClipTransform -> commitClipTransform {
                EditOps.setClipTransform(it.videoClips, it.segments, it.importedSegments, event.clipId, event.posX, event.posY, event.scale, event.rotationDeg)
            }
            is DubbingStudioUiEvent.ToggleClipTransformKeyframeAtPlayhead -> handleToggleClipTransformKeyframe(event.clipId, event.easing)
            is DubbingStudioUiEvent.MoveClipKeyframe -> handleMoveClipKeyframe(event.clipId, event.oldRelMs, event.newRelMs)
            is DubbingStudioUiEvent.SetClipKeyframeEasing -> handleSetClipKeyframeEasing(event.clipId, event.relMs, event.easing)
            is DubbingStudioUiEvent.DeleteClipKeyframe -> handleDeleteClipKeyframe(event.clipId, event.relMs)
            is DubbingStudioUiEvent.UpdateEffectClip -> handleUpdateEffectClip(event.effect)
            is DubbingStudioUiEvent.ToggleEffectEnabled -> handleToggleEffectEnabled(event.effectId)
            is DubbingStudioUiEvent.ReplaceEffectClip -> handleReplaceEffectClip(event.effectId, event.newEffectTypeId)
            is DubbingStudioUiEvent.ToggleEffectIntensityKeyframe -> handleToggleEffectIntensityKeyframe(event.effectId, event.easing)
            is DubbingStudioUiEvent.SplitMusicTrackAtPlayhead -> handleSplitMusicTrackAtPlayhead(event.trackId)
            is DubbingStudioUiEvent.MoveMusicTrack -> handleMoveMusicTrack(event.trackId, event.newStartMs)
            is DubbingStudioUiEvent.TrimMusicTrackEnd -> handleTrimMusicTrackEnd(event.trackId, event.newDurationMs)
            is DubbingStudioUiEvent.AddMediaBatchFromUris -> handleAddMediaBatchFromUris(event.items)
            else -> return false
        }
        return true
    }

    private fun currentSnapshot(proj: DubbingProject): ProjectEditSnapshot {
        val baseClips = proj.videoClips.ifEmpty {
            listOf(
                VideoClip(
                    id = VIRTUAL_MAIN_CLIP_ID,
                    originId = VIRTUAL_MAIN_ORIGIN_ID,
                    sourceId = MAIN_SOURCE_ID,
                    srcStartMs = 0L,
                    srcEndMs = proj.durationMs.coerceAtLeast(VideoClip.MIN_CLIP_DURATION_MS),
                ),
            )
        }
        val baseSources = if (proj.mediaSources.any { it.id == MAIN_SOURCE_ID } || proj.sourceUriString.isBlank()) {
            proj.mediaSources
        } else {
            listOf(
                MediaSource(
                    id = MAIN_SOURCE_ID,
                    uriString = proj.sourceUriString,
                    displayName = proj.title,
                    durationMs = proj.durationMs,
                    width = proj.width,
                    height = proj.height,
                    hasAudio = true,
                ),
            ) + proj.mediaSources
        }
        return ProjectEditSnapshot(
            videoClips = baseClips,
            mediaSources = baseSources,
            segments = proj.segments,
            importedSegments = proj.importedSegments,
            canvas = proj.canvas,
            overlays = proj.overlays,
            musicTracks = proj.musicTracks,
            exportConfig = proj.exportConfig,
            tracks = proj.tracks,
            markers = proj.markers,
            effectClips = proj.effectClips,
            mainTrackMagnet = proj.mainTrackMagnet,
            coverFrameMs = proj.coverFrameMs,
            subtitleTextStyle = proj.subtitleTextStyle,
            audioConfig = proj.audioConfig,
            speakerProfiles = proj.speakerProfiles,
            glossary = proj.glossary,
        )
    }

    private fun enqueueEditMutation(
        build: (proj: DubbingProject, before: ProjectEditSnapshot) -> PendingQueuedEdit?,
    ) {
        editQueue.trySend {
            val latest = latestProject() ?: return@trySend
            val before = currentSnapshot(latest)
            val pending = build(latest, before) ?: return@trySend
            executeCommitSync(latest, before, pending)
        }
    }

    private suspend fun executeCommitSync(
        proj: DubbingProject,
        before: ProjectEditSnapshot,
        pending: PendingQueuedEdit,
    ) {
        val synced = if (pending.nextClips != before.videoClips) {
            if (pending.nextMainTrackMagnet) {
                TimelineSyncOps.syncDependents(
                    oldClips = before.videoClips,
                    newClips = pending.nextClips,
                    overlays = pending.nextOverlays,
                    musicTracks = pending.nextMusicTracks,
                    markers = pending.nextMarkers,
                    effectClips = pending.nextEffectClips,
                )
            } else {
                com.nexo.transvideo.core.common.TimelineSyncResult(
                    clips = TimelineSyncOps.clampClipTransitions(pending.nextClips),
                    overlays = pending.nextOverlays,
                    musicTracks = pending.nextMusicTracks,
                    markers = pending.nextMarkers,
                    effectClips = pending.nextEffectClips,
                )
            }
        } else {
            com.nexo.transvideo.core.common.TimelineSyncResult(
                clips = pending.nextClips,
                overlays = pending.nextOverlays,
                musicTracks = pending.nextMusicTracks,
                markers = pending.nextMarkers,
                effectClips = pending.nextEffectClips,
            )
        }
        undoStack.pushBeforeEdit(before)
        localState.update { cur ->
            val updated = pending.preStateUpdate?.invoke(cur) ?: cur
            updated.copy(
                pendingTrimClips = null,
                canUndo = undoStack.canUndo,
                canRedo = undoStack.canRedo,
                selectedClipId = pending.nextSelectedClipId,
                lastExportedEditRevision = updated.lastExportedEditRevision ?: proj.editRevision,
            )
        }
        dubbingRepository.saveProjectEdit(
            projectId = projectId,
            videoClips = synced.clips,
            mediaSources = before.mediaSources,
            segments = pending.nextSegments,
            importedSegments = pending.nextImported,
            canvas = pending.nextCanvas,
            overlays = synced.overlays,
            musicTracks = synced.musicTracks,
            exportConfig = pending.nextExportConfig,
            tracks = pending.nextTracks,
            markers = synced.markers,
            effectClips = synced.effectClips,
            mainTrackMagnet = pending.nextMainTrackMagnet,
            coverFrameMs = pending.nextCoverFrameMs,
            subtitleTextStyle = pending.nextSubtitleTextStyle,
        ).onSuccess { updated ->
            val maxDur = updated.durationMs.coerceAtLeast(0L)
            val targetPlayhead = (pending.seekAfterMs ?: localState.value.playheadMs).coerceIn(0L, maxDur)
            localState.update {
                it.copy(
                    playheadMs = targetPlayhead,
                    canUndo = undoStack.canUndo,
                    canRedo = undoStack.canRedo,
                )
            }
            if (pending.seekAfterMs != null) {
                sendEffect(DubbingStudioEffect.SeekPlayer(targetPlayhead))
            }
            sendEffect(DubbingStudioEffect.TriggerHaptic)
        }.onFailure { err ->
            undoStack.discardLastUndo()
            localState.update {
                it.copy(canUndo = undoStack.canUndo, canRedo = undoStack.canRedo)
            }
            sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_add_clip_err)))
        }
    }

    private fun handleSplitClipAtPlayhead() {
        val selId = localState.value.selectedClipId ?: run {
            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_need_clip_err)))
            return
        }
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val clips = snapshot.videoClips
            val idx = clips.indexOfFirst { it.id == selId }
            if (idx < 0) return@enqueueEditMutation null
            val startMs = TimelineMapper.clipStartMs(clips, idx)
            val endMs = startMs + clips[idx].timelineDurationMs
            if (atMs < startMs + VideoClip.MIN_CLIP_DURATION_MS || atMs > endMs - VideoClip.MIN_CLIP_DURATION_MS) {
                sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_split_too_short)))
                return@enqueueEditMutation null
            }
            val leftId = "clip_${UUID.randomUUID().toString().take(8)}"
            val rightId = "clip_${UUID.randomUUID().toString().take(8)}"
            val result = EditOps.split(
                clips = clips,
                segments = snapshot.segments,
                importedSegments = snapshot.importedSegments,
                atTimelineMs = atMs,
                leftId = leftId,
                rightId = rightId,
            )
            if (result.clips == clips) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = result.clips,
                nextSegments = result.segments,
                nextImported = result.importedSegments,
                nextSelectedClipId = rightId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handlePreviewTrimStart(clipId: String, newSrcStartMs: Long) {
        val proj = currentState().project ?: return
        val base = localState.value.pendingTrimClips ?: currentSnapshot(proj).videoClips
        val res = EditOps.trimStart(base, emptyList(), emptyList(), clipId, newSrcStartMs)
        if (res.clips != base) {
            localState.update { it.copy(pendingTrimClips = res.clips) }
        }
    }

    private fun handlePreviewTrimEnd(clipId: String, newSrcEndMs: Long) {
        val proj = currentState().project ?: return
        val snapshot = currentSnapshot(proj)
        val base = localState.value.pendingTrimClips ?: snapshot.videoClips
        val clip = base.firstOrNull { it.id == clipId } ?: return
        val src = snapshot.mediaSources.firstOrNull { it.id == clip.sourceId }
        val maxSrc = if (src?.isImage == true) {
            VideoClip.MAX_IMAGE_CLIP_DURATION_MS
        } else {
            src?.durationMs?.takeIf { it > 0L } ?: proj.durationMs
        }
        val res = EditOps.trimEnd(base, emptyList(), emptyList(), clipId, newSrcEndMs, maxSrc)
        if (res.clips != base) {
            localState.update { it.copy(pendingTrimClips = res.clips) }
        }
    }

    private fun handleCommitTrim() {
        val pending = localState.value.pendingTrimClips ?: return
        localState.update { it.copy(pendingTrimClips = null) }
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            if (pending == snapshot.videoClips) return@enqueueEditMutation null
            val remappedPrimary = RemapSegments.remapSegments(snapshot.videoClips, pending, snapshot.segments)
            val remappedImported = RemapSegments.remapSegments(snapshot.videoClips, pending, snapshot.importedSegments)
            PendingQueuedEdit(
                nextClips = pending,
                nextSegments = remappedPrimary,
                nextImported = remappedImported,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleDeleteSelectedClip() {
        val selId = localState.value.selectedClipId ?: run {
            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_need_clip_err)))
            return
        }
        enqueueEditMutation { proj, snapshot ->
            if (snapshot.videoClips.size <= 1) {
                sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_delete_last_clip_err)))
                return@enqueueEditMutation null
            }
            val deletedIdx = snapshot.videoClips.indexOfFirst { it.id == selId }
            val result = EditOps.deleteClip(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, selId)
            if (result.clips == snapshot.videoClips) return@enqueueEditMutation null
            val nextSel = result.clips.getOrNull(deletedIdx.coerceAtMost(result.clips.lastIndex))?.id
            PendingQueuedEdit(
                nextClips = result.clips,
                nextSegments = result.segments,
                nextImported = result.importedSegments,
                nextSelectedClipId = nextSel,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleDuplicateSelectedClip() {
        val selId = localState.value.selectedClipId ?: run {
            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_need_clip_err)))
            return
        }
        enqueueEditMutation { proj, snapshot ->
            val newClipId = "clip_${UUID.randomUUID().toString().take(8)}"
            val newOriginId = "orig_${UUID.randomUUID().toString().take(8)}"
            val result = EditOps.duplicateClip(
                clips = snapshot.videoClips,
                segments = snapshot.segments,
                importedSegments = snapshot.importedSegments,
                clipId = selId,
                newClipId = newClipId,
                newOriginId = newOriginId,
            )
            if (result.clips == snapshot.videoClips) return@enqueueEditMutation null
            val dupIdx = result.clips.indexOfFirst { it.id == newClipId }
            val dupStartMs = if (dupIdx >= 0) TimelineMapper.clipStartMs(result.clips, dupIdx) else null
            PendingQueuedEdit(
                nextClips = result.clips,
                nextSegments = result.segments,
                nextImported = result.importedSegments,
                nextSelectedClipId = newClipId,
                seekAfterMs = dupStartMs,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleMoveClip(fromIndex: Int, toIndex: Int) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val result = EditOps.moveClip(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, fromIndex, toIndex)
            if (result.clips == snapshot.videoClips) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = result.clips,
                nextSegments = result.segments,
                nextImported = result.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleAddClipFromUri(uriString: String, displayName: String) {
        editQueue.trySend {
            val proj = latestProject() ?: return@trySend
            val before = currentSnapshot(proj)
            undoStack.pushBeforeEdit(before)
            localState.update {
                it.copy(
                    canUndo = undoStack.canUndo,
                    canRedo = undoStack.canRedo,
                    lastExportedEditRevision = it.lastExportedEditRevision ?: proj.editRevision,
                )
            }
            dubbingRepository.addMediaSourceAndClip(
                projectId = projectId,
                videoUriString = uriString,
                displayName = displayName,
                insertAtTimelineMs = null,
            ).onSuccess { updated ->
                val addedId = updated.videoClips.lastOrNull()?.id
                localState.update {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedClipId = addedId,
                        canUndo = undoStack.canUndo,
                        canRedo = undoStack.canRedo,
                    )
                }
                sendEffect(DubbingStudioEffect.TriggerHaptic)
            }.onFailure { err ->
                undoStack.discardLastUndo()
                localState.update {
                    it.copy(canUndo = undoStack.canUndo, canRedo = undoStack.canRedo)
                }
                sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_add_clip_err)))
            }
        }
    }

    private fun handleUndoEdit() = restoreFromStack { current -> undoStack.popUndo(current) }
    private fun handleRedoEdit() = restoreFromStack { current -> undoStack.popRedo(current) }

    private fun restoreFromStack(pop: (ProjectEditSnapshot) -> ProjectEditSnapshot?) {
        editQueue.trySend {
            val proj = latestProject() ?: return@trySend
            val target = pop(currentSnapshot(proj)) ?: return@trySend
            localState.update {
                it.copy(
                    pendingTrimClips = null,
                    canUndo = undoStack.canUndo,
                    canRedo = undoStack.canRedo,
                    lastExportedEditRevision = it.lastExportedEditRevision ?: proj.editRevision,
                )
            }
            dubbingRepository.restoreEditSnapshot(projectId, target)
                .onSuccess { updated ->
                    val maxDur = updated.durationMs.coerceAtLeast(0L)
                    localState.update {
                        it.copy(
                            playheadMs = it.playheadMs.coerceIn(0L, maxDur),
                            selectedClipId = it.selectedClipId?.takeIf { id -> updated.videoClips.any { c -> c.id == id } },
                        )
                    }
                    sendEffect(DubbingStudioEffect.TriggerHaptic)
                }
                .onFailure { err ->
                    sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_add_clip_err)))
                }
        }
    }

    private fun launchExportEditedVideo() {
        if (currentState().isExportingEditedVideo) return
        localState.update { it.copy(isExportingEditedVideo = true, isProgressMinimized = false) }
        scope.launch {
            try {
                dubbingRepository.exportEditedVideoOnly(projectId)
                    .onSuccess { updated ->
                        localState.update { it.copy(lastExportedEditRevision = updated.editRevision) }
                        sendEffect(DubbingStudioEffect.TriggerHaptic)
                        val galleryRes = dubbingRepository.exportToGallery(projectId)
                        galleryRes.onSuccess { uri ->
                            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_export_ok, listOf(uri))))
                        }.onFailure {
                            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_export_done)))
                        }
                    }
                    .onFailure { err ->
                        sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_export_err)))
                    }
            } finally {
                localState.update { it.copy(isExportingEditedVideo = false) }
            }
        }
    }

    private fun handleOpenClipTool(tool: ClipTool?) {
        localState.update { current ->
            val toggled = if (tool != null && current.activeClipTool == tool) null else tool
            current.copy(
                studioMode = if (toggled != null) StudioMode.EDIT else current.studioMode,
                activeClipTool = toggled,
                isReorderMode = if (toggled != null) false else current.isReorderMode,
            )
        }
    }

    private fun previewClipTransform(transform: (List<VideoClip>) -> EditResult) {
        val proj = currentState().project ?: return
        val base = localState.value.pendingTrimClips ?: currentSnapshot(proj).videoClips
        val res = transform(base)
        if (res.clips != base) {
            localState.update { it.copy(pendingTrimClips = res.clips) }
        }
    }

    private fun commitClipTransform(transform: (ProjectEditSnapshot) -> EditResult) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val res = transform(snapshot)
            if (res.clips == snapshot.videoClips) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = res.clips,
                nextSegments = res.segments,
                nextImported = res.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handlePreviewClipSpeed(clipId: String, speed: Float) =
        previewClipTransform { EditOps.setSpeed(it, emptyList(), emptyList(), clipId, speed) }

    private fun handleSetClipSpeed(clipId: String, speed: Float) =
        commitClipTransform { EditOps.setSpeed(it.videoClips, it.segments, it.importedSegments, clipId, speed) }

    private fun handlePreviewClipVolume(clipId: String, volume: Float) =
        previewClipTransform { EditOps.setVolume(it, emptyList(), emptyList(), clipId, volume) }

    private fun handlePreviewClipFades(clipId: String, fadeInMs: Long, fadeOutMs: Long) =
        previewClipTransform { EditOps.setFades(it, emptyList(), emptyList(), clipId, fadeInMs, fadeOutMs) }

    private fun handlePreviewClipCrop(clipId: String, crop: NormalizedRect?) =
        previewClipTransform { EditOps.setCrop(it, emptyList(), emptyList(), clipId, crop) }

    private fun handleSetClipCrop(clipId: String, crop: NormalizedRect?) =
        commitClipTransform { EditOps.setCrop(it.videoClips, it.segments, it.importedSegments, clipId, crop) }

    private fun handlePreviewClipFilter(clipId: String, filter: ClipFilter) =
        previewClipTransform { EditOps.setFilter(it, emptyList(), emptyList(), clipId, filter) }

    private fun handleSetClipFilter(clipId: String, filter: ClipFilter) =
        commitClipTransform { EditOps.setFilter(it.videoClips, it.segments, it.importedSegments, clipId, filter) }

    private fun handleSetClipTransition(clipId: String, transition: ClipTransition) =
        commitClipTransform { EditOps.setTransitionIn(it.videoClips, it.segments, it.importedSegments, clipId, transition) }

    private fun handleApplyTransitionToAll(transition: ClipTransition) =
        commitClipTransform { EditOps.applyTransitionToAll(it.videoClips, it.segments, it.importedSegments, transition) }

    private fun handleSetClipSpeedCurve(clipId: String, speedCurve: SpeedCurve?) =
        commitClipTransform { EditOps.setSpeedCurve(it.videoClips, it.segments, it.importedSegments, clipId, speedCurve) }

    private fun handleSetClipReversed(clipId: String, reversed: Boolean) =
        commitClipTransform { EditOps.setReversed(it.videoClips, it.segments, it.importedSegments, clipId, reversed) }

    private fun handleSetClipSmoothSlowMo(clipId: String, enabled: Boolean) =
        commitClipTransform { EditOps.setSmoothSlowMo(it.videoClips, it.segments, it.importedSegments, clipId, enabled) }

    private fun handleSetClipFilterIntensity(clipId: String, intensity: Float) =
        commitClipTransform { EditOps.setFilterIntensity(it.videoClips, it.segments, it.importedSegments, clipId, intensity) }

    private fun handleSetClipBlendOpacity(clipId: String, blendMode: BlendModeKind, opacity: Float) =
        commitClipTransform { EditOps.setBlendMode(it.videoClips, it.segments, it.importedSegments, clipId, blendMode, opacity) }

    private fun handleSetClipMask(clipId: String, mask: LayerMask?) =
        commitClipTransform { EditOps.setMask(it.videoClips, it.segments, it.importedSegments, clipId, mask) }

    private fun handleSetClipChromaKey(clipId: String, chromaKey: ChromaKeySpec?) =
        commitClipTransform { EditOps.setChromaKey(it.videoClips, it.segments, it.importedSegments, clipId, chromaKey) }

    private fun handleSetClipColorAdjustments(clipId: String, adjustments: ColorAdjustments?) =
        commitClipTransform { EditOps.setColorAdjustments(it.videoClips, it.segments, it.importedSegments, clipId, adjustments) }

    private fun handleRotateSelectedClip() {
        val selId = localState.value.selectedClipId ?: return
        commitClipTransform { snapshot ->
            val current = snapshot.videoClips.firstOrNull { it.id == selId }
                ?: return@commitClipTransform EditResult(snapshot.videoClips, snapshot.segments, snapshot.importedSegments)
            val nextRot = (current.rotationDegrees + 90) % 360
            EditOps.setRotation(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, selId, nextRot)
        }
    }

    private fun handleToggleFlipSelectedClip(horizontal: Boolean) {
        val selId = localState.value.selectedClipId ?: return
        commitClipTransform { snapshot ->
            val current = snapshot.videoClips.firstOrNull { it.id == selId }
                ?: return@commitClipTransform EditResult(snapshot.videoClips, snapshot.segments, snapshot.importedSegments)
            EditOps.setFlip(
                clips = snapshot.videoClips,
                segments = snapshot.segments,
                importedSegments = snapshot.importedSegments,
                clipId = selId,
                flipH = if (horizontal) !current.flipH else current.flipH,
                flipV = if (!horizontal) !current.flipV else current.flipV,
            )
        }
    }

    private fun handleToggleFreezeSelectedClip() {
        val selId = localState.value.selectedClipId ?: return
        commitClipTransform { snapshot ->
            val current = snapshot.videoClips.firstOrNull { it.id == selId }
                ?: return@commitClipTransform EditResult(snapshot.videoClips, snapshot.segments, snapshot.importedSegments)
            EditOps.setFreezeFrame(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, selId, !current.freezeFrame)
        }
    }

    private fun handleSetCanvasSpec(canvas: CanvasSpec) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            if (proj.canvas == canvas) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleAddTextOverlay(text: String, x: Float, y: Float) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val totalDur = TimelineMapper.totalDurationMs(snapshot.videoClips).coerceAtLeast(3_000L)
            val startMs = atMs.coerceIn(0L, (totalDur - 500L).coerceAtLeast(0L))
            val endMs = (startMs + 3_000L).coerceAtMost(totalDur)
            val item = OverlayItem(
                id = "ov_${UUID.randomUUID().toString().take(8)}",
                kind = OverlayKind.TEXT,
                text = text.ifBlank { "Tiêu đề mới" },
                startMs = startMs,
                endMs = endMs,
                x = x.coerceIn(0.05f, 0.95f),
                y = y.coerceIn(0.05f, 0.95f),
            )
            val nextOverlays = EditOps.addOverlay(snapshot.overlays, item)
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = nextOverlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
                preStateUpdate = { it.copy(studioMode = StudioMode.EDIT, selectedOverlayId = item.id, activeClipTool = ClipTool.TEXT) },
            )
        }
    }

    private fun handleUpdateOverlay(item: OverlayItem) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextOverlays = EditOps.updateOverlay(snapshot.overlays, item)
            if (nextOverlays == snapshot.overlays) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = nextOverlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleDeleteOverlay(overlayId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextOverlays = EditOps.deleteOverlay(snapshot.overlays, overlayId)
            if (nextOverlays == snapshot.overlays) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = nextOverlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
                preStateUpdate = { it.copy(selectedOverlayId = nextOverlays.firstOrNull()?.id) },
            )
        }
    }

    private fun handleAddMusicTrack(uriString: String, displayName: String, durationMs: Long) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs.coerceAtLeast(0L)
        enqueueEditMutation { proj, snapshot ->
            val track = AudioOverlayTrack(
                id = "mus_${UUID.randomUUID().toString().take(8)}",
                uriString = uriString,
                displayName = displayName.ifBlank { "Music" },
                startMs = atMs,
                durationMs = durationMs.coerceAtLeast(0L),
            )
            val nextTracks = snapshot.musicTracks + track
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = nextTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
                preStateUpdate = { it.copy(studioMode = StudioMode.EDIT, selectedMusicTrackId = track.id, activeClipTool = ClipTool.MUSIC) },
            )
        }
    }

    private fun handleUpdateMusicTrack(track: AudioOverlayTrack) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextTracks = snapshot.musicTracks.map { if (it.id == track.id) track else it }
            if (nextTracks == snapshot.musicTracks) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = nextTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleDeleteMusicTrack(trackId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextTracks = snapshot.musicTracks.filterNot { it.id == trackId }
            if (nextTracks == snapshot.musicTracks) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = nextTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
                preStateUpdate = { it.copy(selectedMusicTrackId = nextTracks.firstOrNull()?.id) },
            )
        }
    }

    private fun handleUpdateExportConfig(config: VideoExportConfig) {
        val selId = localState.value.selectedClipId
        val normalized = if (!config.burnInSubtitles && config.burnInBilingual) {
            config.copy(burnInBilingual = false)
        } else {
            config
        }
        enqueueEditMutation { proj, snapshot ->
            if (proj.exportConfig == normalized) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = normalized,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleAddEffectClip(effectId: String, intensity: Float) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val totalDur = TimelineMapper.totalDurationMs(snapshot.videoClips).coerceAtLeast(3_000L)
            val startMs = atMs.coerceIn(0L, (totalDur - 500L).coerceAtLeast(0L))
            val endMs = (startMs + 3_000L).coerceAtMost(totalDur)
            val effect = EffectInstance(
                id = "fx_${UUID.randomUUID().toString().take(8)}",
                effectId = effectId,
                startMs = startMs,
                endMs = endMs,
                intensity = intensity.coerceIn(0f, 1f),
            )
            val nextEffects = EditOps.addEffectClip(snapshot.effectClips, effect)
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = nextEffects,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleDeleteEffectClip(effectId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextEffects = EditOps.deleteEffectClip(snapshot.effectClips, effectId)
            if (nextEffects == snapshot.effectClips) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = nextEffects,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleAddMarkerAtPlayhead() {
        val selId = localState.value.selectedClipId
        val tMs = localState.value.playheadMs.coerceAtLeast(0L)
        enqueueEditMutation { proj, snapshot ->
            val marker = TimelineMarker(
                id = "mk_${UUID.randomUUID().toString().take(8)}",
                tMs = tMs,
                label = "M${snapshot.markers.size + 1}",
            )
            val nextMarkers = EditOps.addMarker(snapshot.markers, marker)
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = nextMarkers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleDeleteMarker(markerId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextMarkers = EditOps.deleteMarker(snapshot.markers, markerId)
            if (nextMarkers == snapshot.markers) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = nextMarkers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleToggleMainTrackMagnet(enabled: Boolean) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            if (proj.mainTrackMagnet == enabled) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = enabled,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleSplitAllOverlaysAtPlayhead() {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val nextOverlays = EditOps.splitAllOverlays(snapshot.overlays, atMs)
            if (nextOverlays == snapshot.overlays) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = nextOverlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleToggleOverlayKeyframeAtPlayhead(overlay: OverlayItem) {
        val relMs = (localState.value.playheadMs - overlay.startMs).coerceAtLeast(0L)
        val exists = overlay.keyframesScale.any { kotlin.math.abs(it.tMs - relMs) <= 50L }
        val updated = if (exists) {
            overlay.copy(
                keyframesX = EditOps.deleteFloatKeyframe(overlay.keyframesX, relMs, toleranceMs = 50L),
                keyframesY = EditOps.deleteFloatKeyframe(overlay.keyframesY, relMs, toleranceMs = 50L),
                keyframesScale = EditOps.deleteFloatKeyframe(overlay.keyframesScale, relMs, toleranceMs = 50L),
                keyframesRotation = EditOps.deleteFloatKeyframe(overlay.keyframesRotation, relMs, toleranceMs = 50L),
            )
        } else {
            overlay.copy(
                keyframesX = EditOps.addOrUpdateFloatKeyframe(overlay.keyframesX, FloatKeyframe(tMs = relMs, value = overlay.x), toleranceMs = 50L),
                keyframesY = EditOps.addOrUpdateFloatKeyframe(overlay.keyframesY, FloatKeyframe(tMs = relMs, value = overlay.y), toleranceMs = 50L),
                keyframesScale = EditOps.addOrUpdateFloatKeyframe(overlay.keyframesScale, FloatKeyframe(tMs = relMs, value = overlay.scale), toleranceMs = 50L),
                keyframesRotation = EditOps.addOrUpdateFloatKeyframe(overlay.keyframesRotation, FloatKeyframe(tMs = relMs, value = overlay.rotationDegrees), toleranceMs = 50L),
            )
        }
        handleUpdateOverlay(updated)
    }

    private fun handleAddStickerOverlay(glyph: String) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val totalDur = TimelineMapper.totalDurationMs(snapshot.videoClips).coerceAtLeast(3_000L)
            val startMs = atMs.coerceIn(0L, (totalDur - 500L).coerceAtLeast(0L))
            val endMs = (startMs + 2_500L).coerceAtMost(totalDur)
            val item = OverlayItem(
                id = "stk_${UUID.randomUUID().toString().take(8)}",
                kind = OverlayKind.STICKER,
                text = glyph,
                startMs = startMs,
                endMs = endMs,
                x = 0.5f,
                y = 0.5f,
                fontSizeSp = 40f,
                bgColorArgb = 0x00000000,
            )
            val nextOverlays = EditOps.addOverlay(snapshot.overlays, item)
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = nextOverlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
                preStateUpdate = { it.copy(studioMode = StudioMode.EDIT, selectedOverlayId = item.id, activeClipTool = ClipTool.TEXT) },
            )
        }
    }

    private fun handleApplyExportPlatformPreset(preset: ExportPlatformPreset) {
        if (preset == ExportPlatformPreset.CUSTOM) return
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextCanvas = proj.canvas.copy(aspect = preset.aspect)
            val nextExport = proj.exportConfig.copy(
                maxHeight = preset.maxHeight,
                fps = preset.fps,
                videoBitrateKbps = preset.bitrateKbps,
            )
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = nextCanvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = nextExport,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleDetectMusicBeats(trackId: String) {
        if (localState.value.isDetectingBeats) return
        editQueue.trySend {
            val proj = latestProject() ?: return@trySend
            val before = currentSnapshot(proj)
            val beatPrefix = "beat_${trackId.take(4)}_"
            undoStack.pushBeforeEdit(before)
            localState.update {
                it.copy(
                    isDetectingBeats = true,
                    canUndo = undoStack.canUndo,
                    canRedo = undoStack.canRedo,
                )
            }
            try {
                dubbingRepository.detectMusicBeatMarkers(projectId, trackId)
                    .onSuccess { updated ->
                        val addedCount = updated.markers.count { it.id.startsWith(beatPrefix) }
                        if (addedCount > 0) {
                            sendEffect(DubbingStudioEffect.TriggerHaptic)
                            sendEffect(
                                DubbingStudioEffect.ShowMessage(
                                    DubbingUiText.Resource(R.string.dubbing_edit_music_beats_found, listOf(addedCount))
                                )
                            )
                        } else {
                            undoStack.discardLastUndo()
                            sendEffect(
                                DubbingStudioEffect.ShowMessage(
                                    DubbingUiText.Resource(R.string.dubbing_edit_music_beats_none)
                                )
                            )
                        }
                    }
                    .onFailure { err ->
                        undoStack.discardLastUndo()
                        sendEffect(
                            DubbingStudioEffect.ShowMessage(
                                err.toDubbingUiText(R.string.dubbing_edit_music_beats_none)
                            )
                        )
                    }
            } finally {
                localState.update {
                    it.copy(
                        isDetectingBeats = false,
                        canUndo = undoStack.canUndo,
                        canRedo = undoStack.canRedo,
                    )
                }
            }
        }
    }

    private fun handleToggleClipTransformKeyframe(clipId: String, easing: EasingKind) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val idx = snapshot.videoClips.indexOfFirst { it.id == clipId }
            if (idx < 0) return@enqueueEditMutation null
            val clip = snapshot.videoClips[idx]
            val startMs = TimelineMapper.clipStartMs(snapshot.videoClips, idx)
            val relMs = (atMs - startMs).coerceIn(0L, clip.timelineDurationMs)
            val hasKf = clip.keyframesScale.any { kotlin.math.abs(it.tMs - relMs) <= 50L } ||
                clip.keyframesX.any { kotlin.math.abs(it.tMs - relMs) <= 50L } ||
                clip.keyframesRotation.any { kotlin.math.abs(it.tMs - relMs) <= 50L }
            val spec = EasingSpec(easing)
            val updated = if (hasKf) {
                clip.copy(
                    keyframesX = EditOps.deleteFloatKeyframe(clip.keyframesX, relMs, 50L),
                    keyframesY = EditOps.deleteFloatKeyframe(clip.keyframesY, relMs, 50L),
                    keyframesScale = EditOps.deleteFloatKeyframe(clip.keyframesScale, relMs, 50L),
                    keyframesRotation = EditOps.deleteFloatKeyframe(clip.keyframesRotation, relMs, 50L),
                    keyframesOpacity = EditOps.deleteFloatKeyframe(clip.keyframesOpacity, relMs, 50L),
                )
            } else {
                clip.copy(
                    keyframesX = EditOps.addOrUpdateFloatKeyframe(clip.keyframesX, FloatKeyframe(relMs, clip.posX, spec), 50L),
                    keyframesY = EditOps.addOrUpdateFloatKeyframe(clip.keyframesY, FloatKeyframe(relMs, clip.posY, spec), 50L),
                    keyframesScale = EditOps.addOrUpdateFloatKeyframe(clip.keyframesScale, FloatKeyframe(relMs, clip.scale, spec), 50L),
                    keyframesRotation = EditOps.addOrUpdateFloatKeyframe(clip.keyframesRotation, FloatKeyframe(relMs, clip.transformRotationDeg, spec), 50L),
                    keyframesOpacity = EditOps.addOrUpdateFloatKeyframe(clip.keyframesOpacity, FloatKeyframe(relMs, clip.opacity, spec), 50L),
                )
            }
            val nextClips = snapshot.videoClips.toMutableList().apply { set(idx, updated) }
            PendingQueuedEdit(
                nextClips = nextClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleMoveClipKeyframe(clipId: String, oldRelMs: Long, newRelMs: Long) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val idx = snapshot.videoClips.indexOfFirst { it.id == clipId }
            if (idx < 0) return@enqueueEditMutation null
            val clip = snapshot.videoClips[idx]
            val maxMs = clip.timelineDurationMs
            val updated = clip.copy(
                keyframesX = EditOps.moveFloatKeyframe(clip.keyframesX, oldRelMs, newRelMs, maxMs),
                keyframesY = EditOps.moveFloatKeyframe(clip.keyframesY, oldRelMs, newRelMs, maxMs),
                keyframesScale = EditOps.moveFloatKeyframe(clip.keyframesScale, oldRelMs, newRelMs, maxMs),
                keyframesRotation = EditOps.moveFloatKeyframe(clip.keyframesRotation, oldRelMs, newRelMs, maxMs),
                keyframesOpacity = EditOps.moveFloatKeyframe(clip.keyframesOpacity, oldRelMs, newRelMs, maxMs),
                volumeKeyframes = EditOps.moveFloatKeyframe(clip.volumeKeyframes, oldRelMs, newRelMs, maxMs),
            )
            val nextClips = snapshot.videoClips.toMutableList().apply { set(idx, updated) }
            PendingQueuedEdit(
                nextClips = nextClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleSetClipKeyframeEasing(clipId: String, relMs: Long, easing: EasingKind) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val idx = snapshot.videoClips.indexOfFirst { it.id == clipId }
            if (idx < 0) return@enqueueEditMutation null
            val clip = snapshot.videoClips[idx]
            val spec = EasingSpec(easing)
            val updated = clip.copy(
                keyframesX = EditOps.setFloatKeyframeEasing(clip.keyframesX, relMs, spec),
                keyframesY = EditOps.setFloatKeyframeEasing(clip.keyframesY, relMs, spec),
                keyframesScale = EditOps.setFloatKeyframeEasing(clip.keyframesScale, relMs, spec),
                keyframesRotation = EditOps.setFloatKeyframeEasing(clip.keyframesRotation, relMs, spec),
                keyframesOpacity = EditOps.setFloatKeyframeEasing(clip.keyframesOpacity, relMs, spec),
                volumeKeyframes = EditOps.setFloatKeyframeEasing(clip.volumeKeyframes, relMs, spec),
            )
            val nextClips = snapshot.videoClips.toMutableList().apply { set(idx, updated) }
            PendingQueuedEdit(
                nextClips = nextClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleDeleteClipKeyframe(clipId: String, relMs: Long) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val idx = snapshot.videoClips.indexOfFirst { it.id == clipId }
            if (idx < 0) return@enqueueEditMutation null
            val clip = snapshot.videoClips[idx]
            val updated = clip.copy(
                keyframesX = EditOps.deleteFloatKeyframe(clip.keyframesX, relMs, 50L),
                keyframesY = EditOps.deleteFloatKeyframe(clip.keyframesY, relMs, 50L),
                keyframesScale = EditOps.deleteFloatKeyframe(clip.keyframesScale, relMs, 50L),
                keyframesRotation = EditOps.deleteFloatKeyframe(clip.keyframesRotation, relMs, 50L),
                keyframesOpacity = EditOps.deleteFloatKeyframe(clip.keyframesOpacity, relMs, 50L),
                volumeKeyframes = EditOps.deleteFloatKeyframe(clip.volumeKeyframes, relMs, 50L),
            )
            val nextClips = snapshot.videoClips.toMutableList().apply { set(idx, updated) }
            PendingQueuedEdit(
                nextClips = nextClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleUpdateEffectClip(effect: EffectInstance) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextEffects = EditOps.updateEffectClip(snapshot.effectClips, effect)
            if (nextEffects == snapshot.effectClips) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = nextEffects,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleToggleEffectEnabled(effectId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextEffects = EditOps.toggleEffectEnabled(snapshot.effectClips, effectId)
            if (nextEffects == snapshot.effectClips) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = nextEffects,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleReplaceEffectClip(effectId: String, newEffectTypeId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextEffects = EditOps.replaceEffectClip(snapshot.effectClips, effectId, newEffectTypeId)
            if (nextEffects == snapshot.effectClips) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = nextEffects,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleToggleEffectIntensityKeyframe(effectId: String, easing: EasingKind) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val nextEffects = EditOps.toggleEffectIntensityKeyframe(
                effects = snapshot.effectClips,
                effectId = effectId,
                playheadMs = atMs,
                easing = EasingSpec(easing),
            )
            if (nextEffects == snapshot.effectClips) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = nextEffects,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleSplitMusicTrackAtPlayhead(trackId: String) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val rightId = "aud_${UUID.randomUUID().toString().take(8)}"
            val nextTracks = EditOps.splitAudioTrack(snapshot.musicTracks, trackId, atMs, rightId)
            if (nextTracks == snapshot.musicTracks) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = nextTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
                preStateUpdate = { it.copy(selectedMusicTrackId = rightId) },
            )
        }
    }

    private fun handleMoveMusicTrack(trackId: String, newStartMs: Long) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextTracks = EditOps.moveAudioTrack(snapshot.musicTracks, trackId, newStartMs)
            if (nextTracks == snapshot.musicTracks) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = nextTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleTrimMusicTrackEnd(trackId: String, newDurationMs: Long) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextTracks = EditOps.trimAudioTrackEnd(snapshot.musicTracks, trackId, newDurationMs)
            if (nextTracks == snapshot.musicTracks) return@enqueueEditMutation null
            PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = nextTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }

    private fun handleAddMediaBatchFromUris(items: List<Pair<String, String>>) {
        if (items.isEmpty()) return
        editQueue.trySend {
            val proj = latestProject() ?: return@trySend
            val before = currentSnapshot(proj)
            undoStack.pushBeforeEdit(before)
            localState.update {
                it.copy(
                    canUndo = undoStack.canUndo,
                    canRedo = undoStack.canRedo,
                    lastExportedEditRevision = it.lastExportedEditRevision ?: proj.editRevision,
                )
            }
            var lastAddedId: String? = null
            var anyAdded = false
            for ((uriStr, name) in items) {
                dubbingRepository.addMediaSourceAndClip(
                    projectId = projectId,
                    videoUriString = uriStr,
                    displayName = name,
                    insertAtTimelineMs = null,
                ).onSuccess { updated ->
                    anyAdded = true
                    lastAddedId = updated.videoClips.lastOrNull()?.id
                }
            }
            if (anyAdded) {
                localState.update {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedClipId = lastAddedId ?: it.selectedClipId,
                        canUndo = undoStack.canUndo,
                        canRedo = undoStack.canRedo,
                    )
                }
                sendEffect(DubbingStudioEffect.TriggerHaptic)
            } else {
                undoStack.discardLastUndo()
                localState.update { it.copy(canUndo = undoStack.canUndo, canRedo = undoStack.canRedo) }
                sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_add_clip_err)))
            }
        }
    }
}
