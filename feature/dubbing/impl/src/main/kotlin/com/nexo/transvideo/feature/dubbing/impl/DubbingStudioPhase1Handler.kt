package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.EditOps
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.TimelineAnchor
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Modular Phase 1 studio handler for multi-clip batch operations, volume keyframes,
 * freeze-frame hold duration, audio extraction, cover frame picking, music anchors,
 * and audio-only WAV export.
 */
internal class DubbingStudioPhase1Handler(
    private val projectId: String,
    private val dubbingRepository: DubbingRepository,
    private val scope: CoroutineScope,
    private val localState: MutableStateFlow<LocalStudioState>,
    private val undoStack: EditUndoStack,
    private val currentState: () -> DubbingStudioUiState,
    private val latestProject: () -> DubbingProject?,
    private val sendEffect: (DubbingStudioEffect) -> Unit,
    private val currentSnapshot: (DubbingProject) -> ProjectEditSnapshot,
    private val enqueueEdit: (
        build: (DubbingProject, ProjectEditSnapshot) -> DubbingStudioEditHandler.PendingQueuedEdit?,
    ) -> Unit,
    private val enqueueTask: (suspend () -> Unit) -> Unit,
) {
    fun handleEvent(event: DubbingStudioUiEvent): Boolean {
        when (event) {
            DubbingStudioUiEvent.ToggleClipMultiSelectMode -> localState.update {
                val nextActive = !it.isClipMultiSelectActive
                val seeded = if (nextActive && it.selectedClipId != null && it.selectedClipIds.isEmpty()) {
                    setOf(it.selectedClipId)
                } else if (!nextActive) {
                    emptySet()
                } else {
                    it.selectedClipIds
                }
                it.copy(
                    studioMode = StudioMode.EDIT,
                    isClipMultiSelectActive = nextActive,
                    selectedClipIds = seeded,
                )
            }
            is DubbingStudioUiEvent.ToggleClipMultiSelect -> localState.update {
                val nextSet = if (event.clipId in it.selectedClipIds) {
                    it.selectedClipIds - event.clipId
                } else {
                    it.selectedClipIds + event.clipId
                }
                it.copy(
                    studioMode = StudioMode.EDIT,
                    isClipMultiSelectActive = it.isClipMultiSelectActive || nextSet.isNotEmpty(),
                    selectedClipIds = nextSet,
                    selectedClipId = event.clipId,
                )
            }
            DubbingStudioUiEvent.ClearClipMultiSelect -> localState.update {
                it.copy(isClipMultiSelectActive = false, selectedClipIds = emptySet())
            }
            DubbingStudioUiEvent.BatchDeleteSelectedClips -> handleBatchDeleteClips()
            is DubbingStudioUiEvent.BatchSetSelectedClipsSpeed -> handleBatchSetSpeed(event.speed)
            is DubbingStudioUiEvent.BatchSetSelectedClipsVolume -> handleBatchSetVolume(event.volume)
            is DubbingStudioUiEvent.ExtractSelectedClipAudio -> handleExtractSelectedClipAudio(event.linkToClip)
            is DubbingStudioUiEvent.ToggleMusicTrackAnchor -> handleToggleMusicAnchor(event.trackId)
            DubbingStudioUiEvent.SetCoverFrameAtPlayhead -> handleSetCoverFrameAtPlayhead()
            DubbingStudioUiEvent.ExportEditedAudioOnly -> handleExportEditedAudioOnly()
            is DubbingStudioUiEvent.SetClipVolumeKeyframes -> handleSetClipVolumeKeyframes(event.clipId, event.keyframes)
            is DubbingStudioUiEvent.ToggleClipVolumeKeyframeAtPlayhead -> handleToggleClipVolumeKeyframe(event.clipId)
            is DubbingStudioUiEvent.SetClipFreezeHoldMs -> handleSetClipFreezeHoldMs(event.clipId, event.holdMs)
            else -> return false
        }
        return true
    }

    private fun pendingFrom(
        proj: DubbingProject,
        clips: List<VideoClip>,
        segments: List<DubSegment>,
        imported: List<DubSegment>,
        selectedClipId: String? = localState.value.selectedClipId,
        musicTracks: List<AudioOverlayTrack> = proj.musicTracks,
        preStateUpdate: ((LocalStudioState) -> LocalStudioState)? = null,
    ) = DubbingStudioEditHandler.PendingQueuedEdit(
        nextClips = clips,
        nextSegments = segments,
        nextImported = imported,
        nextSelectedClipId = selectedClipId,
        nextCanvas = proj.canvas,
        nextOverlays = proj.overlays,
        nextMusicTracks = musicTracks,
        nextExportConfig = proj.exportConfig,
        nextTracks = proj.tracks,
        nextMarkers = proj.markers,
        nextEffectClips = proj.effectClips,
        nextMainTrackMagnet = proj.mainTrackMagnet,
        nextCoverFrameMs = proj.coverFrameMs,
        nextSubtitleTextStyle = proj.subtitleTextStyle,
        preStateUpdate = preStateUpdate,
    )

    private fun handleBatchDeleteClips() {
        val ids = localState.value.selectedClipIds
        if (ids.isEmpty()) return
        enqueueEdit { proj, snapshot ->
            if (ids.size >= snapshot.videoClips.size) {
                sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_delete_last_clip_err)))
                return@enqueueEdit null
            }
            val res = EditOps.batchDeleteClips(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, ids)
            if (res.clips == snapshot.videoClips) return@enqueueEdit null
            pendingFrom(
                proj = proj,
                clips = res.clips,
                segments = res.segments,
                imported = res.importedSegments,
                selectedClipId = res.clips.firstOrNull()?.id,
                preStateUpdate = { it.copy(selectedClipIds = emptySet(), isClipMultiSelectActive = false) },
            )
        }
    }

    private fun handleBatchSetSpeed(speed: Float) {
        val ids = localState.value.selectedClipIds
        if (ids.isEmpty()) return
        enqueueEdit { proj, snapshot ->
            val res = EditOps.batchSetSpeed(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, ids, speed)
            if (res.clips == snapshot.videoClips) return@enqueueEdit null
            pendingFrom(proj, res.clips, res.segments, res.importedSegments)
        }
    }

    private fun handleBatchSetVolume(volume: Float) {
        val ids = localState.value.selectedClipIds
        if (ids.isEmpty()) return
        enqueueEdit { proj, snapshot ->
            val res = EditOps.batchSetVolume(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, ids, volume)
            if (res.clips == snapshot.videoClips) return@enqueueEdit null
            pendingFrom(proj, res.clips, res.segments, res.importedSegments)
        }
    }

    private fun handleSetClipFreezeHoldMs(clipId: String, holdMs: Long) {
        enqueueEdit { proj, snapshot ->
            val res = EditOps.setFreezeHoldMs(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, clipId, holdMs)
            if (res.clips == snapshot.videoClips) return@enqueueEdit null
            pendingFrom(proj, res.clips, res.segments, res.importedSegments)
        }
    }

    private fun handleSetClipVolumeKeyframes(clipId: String, keyframes: List<FloatKeyframe>) {
        enqueueEdit { proj, snapshot ->
            val res = EditOps.setClipVolumeKeyframes(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, clipId, keyframes)
            if (res.clips == snapshot.videoClips) return@enqueueEdit null
            pendingFrom(proj, res.clips, res.segments, res.importedSegments)
        }
    }

    private fun handleToggleClipVolumeKeyframe(clipId: String) {
        val atMs = localState.value.playheadMs
        enqueueEdit { proj, snapshot ->
            val clipIndex = snapshot.videoClips.indexOfFirst { it.id == clipId }
            if (clipIndex < 0) return@enqueueEdit null
            val clip = snapshot.videoClips[clipIndex]
            val clipStartMs = TimelineMapper.clipStartMs(snapshot.videoClips, clipIndex)
            val relMs = (atMs - clipStartMs).coerceIn(0L, clip.timelineDurationMs)
            val exists = clip.volumeKeyframes.any { abs(it.tMs - relMs) <= 50L }
            val nextKfs = if (exists) {
                EditOps.deleteFloatKeyframe(clip.volumeKeyframes, relMs, toleranceMs = 50L)
            } else {
                EditOps.addOrUpdateFloatKeyframe(
                    clip.volumeKeyframes,
                    FloatKeyframe(tMs = relMs, value = clip.volume.coerceIn(0f, 2f)),
                    toleranceMs = 50L,
                )
            }
            val res = EditOps.setClipVolumeKeyframes(snapshot.videoClips, snapshot.segments, snapshot.importedSegments, clipId, nextKfs)
            if (res.clips == snapshot.videoClips) return@enqueueEdit null
            pendingFrom(proj, res.clips, res.segments, res.importedSegments)
        }
    }

    private fun handleToggleMusicAnchor(trackId: String) {
        enqueueEdit { proj, snapshot ->
            val track = snapshot.musicTracks.firstOrNull { it.id == trackId } ?: return@enqueueEdit null
            val nextTrack = if (track.anchor != null) {
                track.copy(anchor = null)
            } else {
                val pos = TimelineMapper.timelineToSource(snapshot.videoClips, track.startMs)
                val clip = snapshot.videoClips.getOrNull(pos.clipIndex) ?: return@enqueueEdit null
                val clipStart = TimelineMapper.clipStartMs(snapshot.videoClips, pos.clipIndex)
                val offset = (track.startMs - clipStart).coerceIn(0L, clip.timelineDurationMs)
                track.copy(anchor = TimelineAnchor(clipId = clip.id, offsetMs = offset))
            }
            val nextTracks = snapshot.musicTracks.map { if (it.id == trackId) nextTrack else it }
            pendingFrom(proj, snapshot.videoClips, snapshot.segments, snapshot.importedSegments, musicTracks = nextTracks)
        }
    }

    private fun handleExtractSelectedClipAudio(linkToClip: Boolean) {
        val clipId = localState.value.selectedClipId ?: run {
            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_need_clip_err)))
            return
        }
        enqueueTask {
            val proj = latestProject() ?: return@enqueueTask
            val before = currentSnapshot(proj)
            undoStack.pushBeforeEdit(before)
            localState.update {
                it.copy(
                    canUndo = undoStack.canUndo,
                    canRedo = undoStack.canRedo,
                    lastExportedEditRevision = it.lastExportedEditRevision ?: proj.editRevision,
                )
            }
            dubbingRepository.extractClipAudio(projectId, clipId, linkToClip)
                .onSuccess { updated ->
                    val newTrackId = updated.musicTracks.lastOrNull()?.id
                    localState.update {
                        it.copy(
                            studioMode = StudioMode.EDIT,
                            selectedMusicTrackId = newTrackId,
                            canUndo = undoStack.canUndo,
                            canRedo = undoStack.canRedo,
                        )
                    }
                    sendEffect(DubbingStudioEffect.TriggerHaptic)
                    sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_extract_audio_done)))
                }
                .onFailure { err ->
                    undoStack.discardLastUndo()
                    localState.update { it.copy(canUndo = undoStack.canUndo, canRedo = undoStack.canRedo) }
                    sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_extract_audio_err)))
                }
        }
    }

    private fun handleSetCoverFrameAtPlayhead() {
        val frameMs = localState.value.playheadMs.coerceAtLeast(0L)
        enqueueTask {
            dubbingRepository.setCoverFrame(projectId, frameMs)
                .onSuccess {
                    sendEffect(DubbingStudioEffect.TriggerHaptic)
                    sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_cover_saved)))
                }
                .onFailure { err ->
                    sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_cover_err)))
                }
        }
    }

    private fun handleExportEditedAudioOnly() {
        if (localState.value.isExportingEditedVideo) return
        localState.update { it.copy(isExportingEditedVideo = true) }
        scope.launch {
            try {
                dubbingRepository.exportEditedAudioOnly(projectId)
                    .onSuccess { savedPath ->
                        sendEffect(DubbingStudioEffect.TriggerHaptic)
                        sendEffect(
                            DubbingStudioEffect.ShowMessage(
                                DubbingUiText.Resource(R.string.dubbing_export_audio_only_done, listOf(savedPath))
                            )
                        )
                    }
                    .onFailure { err ->
                        sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_err_export)))
                    }
            } finally {
                localState.update { it.copy(isExportingEditedVideo = false) }
            }
        }
    }
}
