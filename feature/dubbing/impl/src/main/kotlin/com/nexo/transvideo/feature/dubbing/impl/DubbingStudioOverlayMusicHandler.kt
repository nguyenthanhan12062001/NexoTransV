package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.EditOps
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import java.util.UUID
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs

/**
 * Focused delegate extracted from [DubbingStudioEditHandler] handling text/sticker overlays
 * and audio/music track mutations (including beat marker analysis).
 */
internal class DubbingStudioOverlayMusicHandler(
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

    private val mediaOverlayHelper = DubbingStudioMediaOverlayHelper(
        projectId = projectId,
        dubbingRepository = dubbingRepository,
        localState = localState,
        undoStack = undoStack,
        editQueue = editQueue,
        latestProject = latestProject,
        currentSnapshot = currentSnapshot,
        sendEffect = sendEffect,
        enqueueEditMutation = enqueueEditMutation,
    )

    fun addMediaOverlay(uriString: String, displayName: String) =
        mediaOverlayHelper.addMediaOverlay(uriString, displayName)

    fun addAdjustmentOverlay() = mediaOverlayHelper.addAdjustmentOverlay()

    fun splitOverlayAtPlayhead(overlayId: String) =
        mediaOverlayHelper.splitOverlayAtPlayhead(overlayId)

    fun bringOverlayForward(overlayId: String) =
        mediaOverlayHelper.bringOverlayForward(overlayId)

    fun sendOverlayBackward(overlayId: String) =
        mediaOverlayHelper.sendOverlayBackward(overlayId)

    fun promoteOverlayToMainTrack(overlayId: String) =
        mediaOverlayHelper.promoteOverlayToMainTrack(overlayId)

    fun demoteClipToOverlay() = mediaOverlayHelper.demoteClipToOverlay()

    fun duplicateSelectedClipAsOverlay() = mediaOverlayHelper.duplicateSelectedClipAsOverlay()

    fun autoAlignOverlayToMain(overlayId: String, matchCanvasFrame: Boolean) =
        mediaOverlayHelper.autoAlignOverlayToMain(overlayId, matchCanvasFrame)

    fun addTextOverlay(text: String, x: Float, y: Float) {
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
                preStateUpdate = { it.copy(studioMode = StudioMode.EDIT, selectedOverlayId = item.id, activeClipTool = ClipTool.TEXT) },
            )
        }
    }

    fun updateOverlay(item: OverlayItem) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextOverlays = EditOps.updateOverlay(snapshot.overlays, item)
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

    fun deleteOverlay(overlayId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextOverlays = EditOps.deleteOverlay(snapshot.overlays, overlayId)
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
                preStateUpdate = { it.copy(selectedOverlayId = nextOverlays.firstOrNull()?.id) },
            )
        }
    }

    fun splitAllOverlaysAtPlayhead() {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val nextOverlays = EditOps.splitAllOverlays(snapshot.overlays, atMs)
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

    fun toggleOverlayKeyframeAtPlayhead(overlay: OverlayItem) {
        val relMs = (localState.value.playheadMs - overlay.startMs).coerceAtLeast(0L)
        val exists = overlay.keyframesScale.any { abs(it.tMs - relMs) <= 50L }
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
        updateOverlay(updated)
    }

    fun addStickerOverlay(glyph: String) {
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
                preStateUpdate = { it.copy(studioMode = StudioMode.EDIT, selectedOverlayId = item.id, activeClipTool = ClipTool.TEXT) },
            )
        }
    }

    fun addMusicTrack(uriString: String, displayName: String, durationMs: Long) {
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
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun updateMusicTrack(track: AudioOverlayTrack) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextTracks = snapshot.musicTracks.map { if (it.id == track.id) track else it }
            if (nextTracks == snapshot.musicTracks) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun deleteMusicTrack(trackId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextTracks = snapshot.musicTracks.filterNot { it.id == trackId }
            if (nextTracks == snapshot.musicTracks) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun splitMusicTrackAtPlayhead(trackId: String) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val rightId = "aud_${UUID.randomUUID().toString().take(8)}"
            val nextTracks = EditOps.splitAudioTrack(snapshot.musicTracks, trackId, atMs, rightId)
            if (nextTracks == snapshot.musicTracks) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun moveMusicTrack(trackId: String, newStartMs: Long) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextTracks = EditOps.moveAudioTrack(snapshot.musicTracks, trackId, newStartMs)
            if (nextTracks == snapshot.musicTracks) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun trimMusicTrackEnd(trackId: String, newDurationMs: Long) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextTracks = EditOps.trimAudioTrackEnd(snapshot.musicTracks, trackId, newDurationMs)
            if (nextTracks == snapshot.musicTracks) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun detectMusicBeats(trackId: String) {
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

    fun previewMoveOverlay(overlayId: String, newStartMs: Long) {
        val proj = latestProject() ?: return
        val base = localState.value.pendingOverlays ?: proj.overlays
        val totalDur = TimelineMapper.totalDurationMs(proj.videoClips, proj.durationMs)
        val next = EditOps.moveOverlay(base, overlayId, newStartMs, maxTimelineMs = totalDur)
        if (next != base) localState.update { it.copy(pendingOverlays = next) }
    }

    fun previewTrimOverlay(overlayId: String, newStartMs: Long, newEndMs: Long) {
        val proj = latestProject() ?: return
        val base = localState.value.pendingOverlays ?: proj.overlays
        val totalDur = TimelineMapper.totalDurationMs(proj.videoClips, proj.durationMs)
        val next = EditOps.trimOverlay(base, overlayId, newStartMs, newEndMs, maxTimelineMs = totalDur)
        if (next != base) localState.update { it.copy(pendingOverlays = next) }
    }

    fun commitOverlayEdit() {
        val pending = localState.value.pendingOverlays ?: return
        localState.update { it.copy(pendingOverlays = null) }
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            if (pending == snapshot.overlays) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = pending,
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

    fun previewMoveMusicTrack(trackId: String, newStartMs: Long) {
        val proj = latestProject() ?: return
        val base = localState.value.pendingMusicTracks ?: proj.musicTracks
        val next = EditOps.moveAudioTrack(base, trackId, newStartMs)
        if (next != base) localState.update { it.copy(pendingMusicTracks = next) }
    }

    fun previewTrimMusicStart(trackId: String, newStartMs: Long) {
        val proj = latestProject() ?: return
        val base = localState.value.pendingMusicTracks ?: proj.musicTracks
        val next = EditOps.trimAudioTrackStart(base, trackId, newStartMs)
        if (next != base) localState.update { it.copy(pendingMusicTracks = next) }
    }

    fun previewTrimMusicEnd(trackId: String, newDurationMs: Long) {
        val proj = latestProject() ?: return
        val base = localState.value.pendingMusicTracks ?: proj.musicTracks
        val next = EditOps.trimAudioTrackEnd(base, trackId, newDurationMs)
        if (next != base) localState.update { it.copy(pendingMusicTracks = next) }
    }

    fun commitMusicEdit() {
        val pending = localState.value.pendingMusicTracks ?: return
        localState.update { it.copy(pendingMusicTracks = null) }
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            if (pending == snapshot.musicTracks) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
                nextClips = snapshot.videoClips,
                nextSegments = snapshot.segments,
                nextImported = snapshot.importedSegments,
                nextSelectedClipId = selId,
                nextCanvas = proj.canvas,
                nextOverlays = proj.overlays,
                nextMusicTracks = pending,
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
}
