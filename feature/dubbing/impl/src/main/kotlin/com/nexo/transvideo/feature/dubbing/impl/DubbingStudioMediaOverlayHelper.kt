package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.EditOps
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.MediaSourceKind
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import java.util.UUID
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Focused helper for CapCut-style media overlays (`BITMAP`, `PIP_VIDEO`, `ADJUSTMENT`),
 * z-order layer ordering, splitting, and Main-track <-> Overlay track switching.
 */
internal class DubbingStudioMediaOverlayHelper(
    private val projectId: String,
    private val dubbingRepository: DubbingRepository,
    private val localState: MutableStateFlow<LocalStudioState>,
    private val undoStack: EditUndoStack,
    private val editQueue: Channel<suspend () -> Unit>,
    private val latestProject: () -> DubbingProject?,
    private val currentSnapshot: (DubbingProject) -> ProjectEditSnapshot,
    private val sendEffect: (DubbingStudioEffect) -> Unit,
    private val enqueueEditMutation: ((DubbingProject, ProjectEditSnapshot) -> DubbingStudioEditHandler.PendingQueuedEdit?) -> Unit,
) {

    fun addMediaOverlay(uriString: String, displayName: String) {
        if (uriString.isBlank()) return
        editQueue.trySend {
            val proj = latestProject() ?: return@trySend
            val before = currentSnapshot(proj)
            val atMs = localState.value.playheadMs.coerceAtLeast(0L)
            undoStack.pushBeforeEdit(before)
            localState.update {
                it.copy(
                    canUndo = undoStack.canUndo,
                    canRedo = undoStack.canRedo,
                    lastExportedEditRevision = it.lastExportedEditRevision ?: proj.editRevision,
                )
            }
            dubbingRepository.addMediaOverlay(
                projectId = projectId,
                mediaUriString = uriString,
                displayName = displayName,
                startMs = atMs,
            ).onSuccess { updated ->
                val existingIds = proj.overlays.map { it.id }.toSet()
                val created = updated.overlays.firstOrNull { it.id !in existingIds }
                    ?: updated.overlays.maxByOrNull { it.zIndex }
                localState.update {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedOverlayId = created?.id ?: it.selectedOverlayId,
                        activeClipTool = ClipTool.OVERLAY,
                        canUndo = undoStack.canUndo,
                        canRedo = undoStack.canRedo,
                    )
                }
                sendEffect(DubbingStudioEffect.TriggerHaptic)
            }.onFailure { err ->
                undoStack.discardLastUndo()
                localState.update { it.copy(canUndo = undoStack.canUndo, canRedo = undoStack.canRedo) }
                sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_edit_add_clip_err)))
            }
        }
    }

    fun addAdjustmentOverlay() {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs.coerceAtLeast(0L)
        enqueueEditMutation { proj, snapshot ->
            val totalDur = TimelineMapper.totalDurationMs(snapshot.videoClips, proj.durationMs).coerceAtLeast(3_000L)
            val startMs = atMs.coerceIn(0L, (totalDur - 500L).coerceAtLeast(0L))
            val endMs = (startMs + 4_000L).coerceAtMost(totalDur).coerceAtLeast(startMs + 200L)
            val nextZ = (snapshot.overlays.maxOfOrNull { it.zIndex } ?: -1) + 1
            val item = OverlayItem(
                id = "adj_${UUID.randomUUID().toString().take(8)}",
                kind = OverlayKind.ADJUSTMENT,
                text = "Lớp chỉnh màu",
                startMs = startMs,
                endMs = endMs,
                x = 0.5f,
                y = 0.5f,
                scale = 1f,
                opacity = 1f,
                adjustments = ColorAdjustments(),
                zIndex = nextZ,
            )
            val nextOverlays = EditOps.addOverlay(snapshot.overlays, item)
            DubbingStudioEditHandler.PendingQueuedEdit(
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
                preStateUpdate = {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedOverlayId = item.id,
                        activeClipTool = ClipTool.OVERLAY,
                    )
                },
            )
        }
    }

    fun splitOverlayAtPlayhead(overlayId: String) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val rightId = "ov_${UUID.randomUUID().toString().take(8)}"
            val nextOverlays = EditOps.splitOverlay(snapshot.overlays, overlayId, atMs, rightId = rightId)
            if (nextOverlays == snapshot.overlays) {
                sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_split_too_short)))
                return@enqueueEditMutation null
            }
            DubbingStudioEditHandler.PendingQueuedEdit(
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
                preStateUpdate = { it.copy(selectedOverlayId = rightId) },
            )
        }
    }

    fun bringOverlayForward(overlayId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextOverlays = EditOps.bringOverlayForward(snapshot.overlays, overlayId)
            if (nextOverlays == snapshot.overlays) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun sendOverlayBackward(overlayId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextOverlays = EditOps.sendOverlayBackward(snapshot.overlays, overlayId)
            if (nextOverlays == snapshot.overlays) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun promoteOverlayToMainTrack(overlayId: String) {
        enqueueEditMutation { proj, snapshot ->
            val newClipId = "clip_${UUID.randomUUID().toString().take(8)}"
            val newOriginId = "orig_${UUID.randomUUID().toString().take(8)}"
            val res = EditOps.promoteOverlayToMainTrack(
                clips = snapshot.videoClips,
                segments = snapshot.segments,
                importedSegments = snapshot.importedSegments,
                overlays = snapshot.overlays,
                overlayId = overlayId,
                newClipId = newClipId,
                newOriginId = newOriginId,
            )
            if (res.createdId == null) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
                nextClips = res.edit.clips,
                nextSegments = res.edit.segments,
                nextImported = res.edit.importedSegments,
                nextSelectedClipId = res.createdId,
                nextCanvas = proj.canvas,
                nextOverlays = res.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
                preStateUpdate = {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedOverlayId = res.overlays.firstOrNull()?.id,
                        activeClipTool = null,
                    )
                },
            )
        }
    }

    fun demoteClipToOverlay() {
        val targetClipId = localState.value.selectedClipId ?: return
        enqueueEditMutation { proj, snapshot ->
            if (snapshot.videoClips.size <= 1) {
                sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.overlay_demote_min_clip_err)))
                return@enqueueEditMutation null
            }
            val clip = snapshot.videoClips.firstOrNull { it.id == targetClipId } ?: return@enqueueEditMutation null
            val src = snapshot.mediaSources.firstOrNull { it.id == clip.sourceId }
            val isImage = src?.kind == MediaSourceKind.IMAGE
            val imgPath = if (isImage) src?.uriString?.removePrefix("file://") else null
            val newOvId = "ov_${UUID.randomUUID().toString().take(8)}"
            val res = EditOps.demoteClipToOverlay(
                clips = snapshot.videoClips,
                segments = snapshot.segments,
                importedSegments = snapshot.importedSegments,
                overlays = snapshot.overlays,
                clipId = targetClipId,
                isImageSource = isImage,
                imagePath = imgPath,
                newOverlayId = newOvId,
            )
            if (res.createdId == null) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
                nextClips = res.edit.clips,
                nextSegments = res.edit.segments,
                nextImported = res.edit.importedSegments,
                nextSelectedClipId = null,
                nextCanvas = proj.canvas,
                nextOverlays = res.overlays,
                nextMusicTracks = proj.musicTracks,
                nextExportConfig = proj.exportConfig,
                nextTracks = proj.tracks,
                nextMarkers = proj.markers,
                nextEffectClips = proj.effectClips,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
                preStateUpdate = {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedOverlayId = res.createdId,
                        activeClipTool = ClipTool.OVERLAY,
                    )
                },
            )
        }
    }

    fun duplicateSelectedClipAsOverlay() {
        val targetClipId = localState.value.selectedClipId ?: run {
            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_edit_need_clip_err)))
            return
        }
        enqueueEditMutation { proj, snapshot ->
            val clip = snapshot.videoClips.firstOrNull { it.id == targetClipId } ?: return@enqueueEditMutation null
            val src = snapshot.mediaSources.firstOrNull { it.id == clip.sourceId }
            val isImage = src?.kind == MediaSourceKind.IMAGE
            val imgPath = if (isImage) src?.uriString?.removePrefix("file://") else null
            val newOvId = "ov_${UUID.randomUUID().toString().take(8)}"
            val (nextOverlays, createdId) = EditOps.duplicateClipAsOverlay(
                clips = snapshot.videoClips,
                overlays = snapshot.overlays,
                clipId = targetClipId,
                isImageSource = isImage,
                imagePath = imgPath,
                newOverlayId = newOvId,
            )
            if (createdId == null) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = null,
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
                successMessageResId = R.string.overlay_duplicate_done,
                preStateUpdate = {
                    it.copy(
                        studioMode = StudioMode.EDIT,
                        selectedOverlayId = createdId,
                        activeClipTool = ClipTool.OVERLAY,
                    )
                },
            )
        }
    }

    fun autoAlignOverlayToMain(overlayId: String, matchCanvasFrame: Boolean) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val ov = snapshot.overlays.firstOrNull { it.id == overlayId } ?: return@enqueueEditMutation null
            val maxSrcDur = if (ov.kind == OverlayKind.PIP_VIDEO) {
                val src = ov.sourceId?.let { sid -> snapshot.mediaSources.firstOrNull { it.id == sid } }
                src?.durationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
            } else {
                Long.MAX_VALUE
            }
            val nextOverlays = EditOps.autoAlignOverlayToMainClip(
                clips = snapshot.videoClips,
                overlays = snapshot.overlays,
                overlayId = overlayId,
                targetClipId = null,
                playheadMs = atMs,
                maxSourceDurationMs = maxSrcDur,
                matchCanvasFrame = matchCanvasFrame,
            )
            if (nextOverlays == snapshot.overlays) {
                sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.overlay_auto_align_done)))
                return@enqueueEditMutation null
            }
            DubbingStudioEditHandler.PendingQueuedEdit(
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
                successMessageResId = R.string.overlay_auto_align_done,
            )
        }
    }
}
