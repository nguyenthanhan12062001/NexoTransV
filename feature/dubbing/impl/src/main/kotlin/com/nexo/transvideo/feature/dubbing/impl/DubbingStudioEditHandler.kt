package com.nexo.transvideo.feature.dubbing.impl

import android.os.Build
import com.nexo.transvideo.core.common.EditOps
import com.nexo.transvideo.core.common.EditResult
import com.nexo.transvideo.core.common.RemapSegments
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.common.TimelineSyncOps
import com.nexo.transvideo.core.media.edit.EditEngineCapabilities
import com.nexo.transvideo.core.media.edit.NativeEditBridge
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.BlendModeKind
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.ChromaKeySpec
import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.LayerMask
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.MediaSource
import com.nexo.transvideo.core.model.NormalizedRect
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.SpeedCurve
import com.nexo.transvideo.core.model.TextStyleSpec
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.Track
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import com.nexo.transvideo.feature.dubbing.impl.repository.EditPlanBuilder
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
        val successMessageResId: Int? = null,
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

    private val overlayMusicHandler = DubbingStudioOverlayMusicHandler(
        projectId = projectId,
        dubbingRepository = dubbingRepository,
        localState = localState,
        undoStack = undoStack,
        editQueue = editQueue,
        latestProject = ::latestProject,
        currentSnapshot = ::currentSnapshot,
        sendEffect = sendEffect,
        enqueueEditMutation = ::enqueueEditMutation,
    )

    private val layerEffectsHandler = DubbingStudioLayerEffectsHandler(
        localState = localState,
        latestProject = ::latestProject,
        enqueueEditMutation = ::enqueueEditMutation,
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
                    selectedEffectId = if (event.mode == StudioMode.DUB) null else it.selectedEffectId,
                    activeClipTool = if (event.mode == StudioMode.DUB) null else it.activeClipTool,
                    pendingTrimClips = if (event.mode == StudioMode.DUB) null else it.pendingTrimClips,
                    pendingOverlays = if (event.mode == StudioMode.DUB) null else it.pendingOverlays,
                    pendingMusicTracks = if (event.mode == StudioMode.DUB) null else it.pendingMusicTracks,
                    pendingEffectClips = if (event.mode == StudioMode.DUB) null else it.pendingEffectClips,
                )
            }
            is DubbingStudioUiEvent.SelectClip -> localState.update {
                val keepTool = it.activeClipTool?.takeIf { tool ->
                    tool != ClipTool.CANVAS &&
                        tool != ClipTool.BACKGROUND &&
                        tool != ClipTool.TEXT &&
                        tool != ClipTool.MUSIC &&
                        tool != ClipTool.EFFECTS &&
                        tool != ClipTool.OVERLAY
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
                        tool == ClipTool.COLOR_GRADE ||
                        tool == ClipTool.OVERLAY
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
            DubbingStudioUiEvent.OpenExportScreen -> localState.update {
                it.copy(
                    isExportScreenOpen = true,
                    exportCompletedSuccess = false,
                    exportedGalleryUri = null,
                )
            }
            DubbingStudioUiEvent.CloseExportScreen -> localState.update {
                it.copy(
                    isExportScreenOpen = false,
                    exportCompletedSuccess = false,
                )
            }
            DubbingStudioUiEvent.ExportEditedVideo -> launchExportEditedVideo(skipCapabilityCheck = false)
            DubbingStudioUiEvent.ConfirmExportWithWarnings -> launchExportEditedVideo(skipCapabilityCheck = true)
            DubbingStudioUiEvent.DismissExportWarning -> localState.update { it.copy(pendingExportWarning = null) }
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
                val targetTool = if (event.overlayId != null) {
                    val ov = currentState().displayOverlays.firstOrNull { o -> o.id == event.overlayId }
                    if (ov?.kind == com.nexo.transvideo.core.model.OverlayKind.BITMAP ||
                        ov?.kind == com.nexo.transvideo.core.model.OverlayKind.PIP_VIDEO ||
                        ov?.kind == com.nexo.transvideo.core.model.OverlayKind.ADJUSTMENT
                    ) {
                        ClipTool.OVERLAY
                    } else {
                        ClipTool.TEXT
                    }
                } else {
                    it.activeClipTool
                }
                it.copy(
                    studioMode = StudioMode.EDIT,
                    selectedOverlayId = event.overlayId,
                    activeClipTool = targetTool,
                )
            }
            is DubbingStudioUiEvent.AddMediaOverlay -> overlayMusicHandler.addMediaOverlay(event.uriString, event.displayName)
            DubbingStudioUiEvent.AddAdjustmentOverlay -> overlayMusicHandler.addAdjustmentOverlay()
            is DubbingStudioUiEvent.SplitOverlayAtPlayhead -> overlayMusicHandler.splitOverlayAtPlayhead(event.overlayId)
            is DubbingStudioUiEvent.BringOverlayForward -> overlayMusicHandler.bringOverlayForward(event.overlayId)
            is DubbingStudioUiEvent.SendOverlayBackward -> overlayMusicHandler.sendOverlayBackward(event.overlayId)
            is DubbingStudioUiEvent.PromoteOverlayToMainTrack -> overlayMusicHandler.promoteOverlayToMainTrack(event.overlayId)
            DubbingStudioUiEvent.DemoteClipToOverlay -> overlayMusicHandler.demoteClipToOverlay()
            DubbingStudioUiEvent.DuplicateSelectedClipAsOverlay -> overlayMusicHandler.duplicateSelectedClipAsOverlay()
            is DubbingStudioUiEvent.AutoAlignOverlayToMain ->
                overlayMusicHandler.autoAlignOverlayToMain(event.overlayId, event.matchCanvasFrame)
            is DubbingStudioUiEvent.AddTextOverlay -> overlayMusicHandler.addTextOverlay(event.text, event.x, event.y)
            is DubbingStudioUiEvent.UpdateOverlay -> overlayMusicHandler.updateOverlay(event.item)
            is DubbingStudioUiEvent.DeleteOverlay -> overlayMusicHandler.deleteOverlay(event.overlayId)
            is DubbingStudioUiEvent.SelectMusicTrack -> localState.update {
                it.copy(
                    studioMode = StudioMode.EDIT,
                    selectedMusicTrackId = event.trackId,
                    activeClipTool = if (event.trackId != null) ClipTool.MUSIC else it.activeClipTool,
                )
            }
            is DubbingStudioUiEvent.AddMusicTrack -> overlayMusicHandler.addMusicTrack(event.uriString, event.displayName, event.durationMs)
            is DubbingStudioUiEvent.UpdateMusicTrack -> overlayMusicHandler.updateMusicTrack(event.track)
            is DubbingStudioUiEvent.DeleteMusicTrack -> overlayMusicHandler.deleteMusicTrack(event.trackId)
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
            is DubbingStudioUiEvent.AddEffectClip -> layerEffectsHandler.addEffectClip(event.effectId, event.intensity)
            is DubbingStudioUiEvent.DeleteEffectClip -> layerEffectsHandler.deleteEffectClip(event.effectId)
            DubbingStudioUiEvent.AddMarkerAtPlayhead -> layerEffectsHandler.addMarkerAtPlayhead()
            is DubbingStudioUiEvent.DeleteMarker -> layerEffectsHandler.deleteMarker(event.markerId)
            is DubbingStudioUiEvent.ToggleMainTrackMagnet -> layerEffectsHandler.toggleMainTrackMagnet(event.enabled)
            DubbingStudioUiEvent.SplitAllOverlaysAtPlayhead -> overlayMusicHandler.splitAllOverlaysAtPlayhead()
            is DubbingStudioUiEvent.ToggleOverlayKeyframeAtPlayhead -> overlayMusicHandler.toggleOverlayKeyframeAtPlayhead(event.overlay)
            is DubbingStudioUiEvent.AddStickerOverlay -> overlayMusicHandler.addStickerOverlay(event.glyph)
            is DubbingStudioUiEvent.ApplyExportPlatformPreset -> layerEffectsHandler.applyExportPlatformPreset(event.preset)
            is DubbingStudioUiEvent.UpdateExportConfig -> layerEffectsHandler.updateExportConfig(event.config)
            is DubbingStudioUiEvent.DetectMusicBeats -> overlayMusicHandler.detectMusicBeats(event.trackId)
            is DubbingStudioUiEvent.PreviewClipTransform -> previewClipTransform {
                EditOps.setClipTransform(it, emptyList(), emptyList(), event.clipId, event.posX, event.posY, event.scale, event.rotationDeg)
            }
            is DubbingStudioUiEvent.SetClipTransform -> commitClipTransform {
                EditOps.setClipTransform(it.videoClips, it.segments, it.importedSegments, event.clipId, event.posX, event.posY, event.scale, event.rotationDeg)
            }
            is DubbingStudioUiEvent.ToggleClipTransformKeyframeAtPlayhead -> layerEffectsHandler.toggleClipTransformKeyframe(event.clipId, event.easing)
            is DubbingStudioUiEvent.MoveClipKeyframe -> layerEffectsHandler.moveClipKeyframe(event.clipId, event.oldRelMs, event.newRelMs)
            is DubbingStudioUiEvent.SetClipKeyframeEasing -> layerEffectsHandler.setClipKeyframeEasing(event.clipId, event.relMs, event.easing)
            is DubbingStudioUiEvent.DeleteClipKeyframe -> layerEffectsHandler.deleteClipKeyframe(event.clipId, event.relMs)
            is DubbingStudioUiEvent.UpdateEffectClip -> layerEffectsHandler.updateEffectClip(event.effect)
            is DubbingStudioUiEvent.ToggleEffectEnabled -> layerEffectsHandler.toggleEffectEnabled(event.effectId)
            is DubbingStudioUiEvent.ReplaceEffectClip -> layerEffectsHandler.replaceEffectClip(event.effectId, event.newEffectTypeId)
            is DubbingStudioUiEvent.ToggleEffectIntensityKeyframe -> layerEffectsHandler.toggleEffectIntensityKeyframe(event.effectId, event.easing)
            is DubbingStudioUiEvent.SplitMusicTrackAtPlayhead -> overlayMusicHandler.splitMusicTrackAtPlayhead(event.trackId)
            is DubbingStudioUiEvent.MoveMusicTrack -> overlayMusicHandler.moveMusicTrack(event.trackId, event.newStartMs)
            is DubbingStudioUiEvent.TrimMusicTrackEnd -> overlayMusicHandler.trimMusicTrackEnd(event.trackId, event.newDurationMs)
            is DubbingStudioUiEvent.SelectEffectClip -> localState.update {
                it.copy(
                    studioMode = StudioMode.EDIT,
                    selectedEffectId = event.effectId,
                    activeClipTool = if (event.effectId != null) ClipTool.EFFECTS else it.activeClipTool,
                )
            }
            is DubbingStudioUiEvent.PreviewMoveOverlay -> overlayMusicHandler.previewMoveOverlay(event.overlayId, event.newStartMs)
            is DubbingStudioUiEvent.PreviewTrimOverlay -> overlayMusicHandler.previewTrimOverlay(event.overlayId, event.newStartMs, event.newEndMs)
            DubbingStudioUiEvent.CommitOverlayEdit -> overlayMusicHandler.commitOverlayEdit()
            is DubbingStudioUiEvent.PreviewMoveMusicTrack -> overlayMusicHandler.previewMoveMusicTrack(event.trackId, event.newStartMs)
            is DubbingStudioUiEvent.PreviewTrimMusicStart -> overlayMusicHandler.previewTrimMusicStart(event.trackId, event.newStartMs)
            is DubbingStudioUiEvent.PreviewTrimMusicEnd -> overlayMusicHandler.previewTrimMusicEnd(event.trackId, event.newDurationMs)
            DubbingStudioUiEvent.CommitMusicEdit -> overlayMusicHandler.commitMusicEdit()
            is DubbingStudioUiEvent.PreviewMoveEffectClip -> layerEffectsHandler.previewMoveEffectClip(event.effectId, event.newStartMs)
            is DubbingStudioUiEvent.PreviewTrimEffectClip -> layerEffectsHandler.previewTrimEffectClip(event.effectId, event.newStartMs, event.newEndMs)
            DubbingStudioUiEvent.CommitEffectEdit -> layerEffectsHandler.commitEffectEdit()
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
            pending.successMessageResId?.let { msgRes ->
                sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(msgRes)))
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
            val sameSrcMaxEnd = snapshot.videoClips.filter { it.sourceId == clip.sourceId }.maxOfOrNull { it.srcEndMs } ?: 0L
            src?.durationMs?.takeIf { it > 0L } ?: maxOf(sameSrcMaxEnd, proj.durationMs)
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

    private fun launchExportEditedVideo(skipCapabilityCheck: Boolean = false) {
        if (currentState().isExportingEditedVideo) return
        if (!skipCapabilityCheck) {
            val proj = latestProject()
            if (proj != null) {
                val plan = EditPlanBuilder.build(project = proj, outputMp4Path = "")
                val report = EditEngineCapabilities.assess(
                    plan = plan,
                    sdkInt = Build.VERSION.SDK_INT,
                    nativeAvailable = NativeEditBridge.isLoaded(),
                )
                if (report.hasWarnings) {
                    localState.update { it.copy(pendingExportWarning = report) }
                    return
                }
            }
        }
        localState.update {
            it.copy(
                pendingExportWarning = null,
                isExportingEditedVideo = true,
                isProgressMinimized = false,
            )
        }
        scope.launch {
            try {
                dubbingRepository.exportEditedVideoOnly(projectId)
                    .onSuccess { updated ->
                        sendEffect(DubbingStudioEffect.TriggerHaptic)
                        val galleryRes = dubbingRepository.exportToGallery(projectId)
                        localState.update {
                            it.copy(
                                lastExportedEditRevision = updated.editRevision,
                                exportCompletedSuccess = true,
                                exportedGalleryUri = galleryRes.getOrNull(),
                            )
                        }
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
