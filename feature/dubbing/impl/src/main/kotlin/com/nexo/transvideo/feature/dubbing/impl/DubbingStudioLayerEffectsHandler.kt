package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.EditOps
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EasingSpec
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.ExportPlatformPreset
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs

/**
 * Focused delegate extracted from [DubbingStudioEditHandler] handling effects CRUD/keyframes,
 * timeline markers, main-track magnet, clip transform keyframes, and export config presets.
 */
internal class DubbingStudioLayerEffectsHandler(
    private val localState: MutableStateFlow<LocalStudioState>,
    private val latestProject: () -> DubbingProject?,
    private val enqueueEditMutation: ((DubbingProject, ProjectEditSnapshot) -> DubbingStudioEditHandler.PendingQueuedEdit?) -> Unit,
) {

    fun updateExportConfig(config: VideoExportConfig) {
        val selId = localState.value.selectedClipId
        localState.update { it.copy(exportCompletedSuccess = false, exportedGalleryUri = null) }
        val normalized = if (!config.burnInSubtitles && config.burnInBilingual) {
            config.copy(burnInBilingual = false)
        } else {
            config
        }
        enqueueEditMutation { proj, snapshot ->
            if (proj.exportConfig == normalized) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun applyExportPlatformPreset(preset: ExportPlatformPreset) {
        if (preset == ExportPlatformPreset.CUSTOM) return
        val selId = localState.value.selectedClipId
        localState.update { it.copy(exportCompletedSuccess = false, exportedGalleryUri = null) }
        enqueueEditMutation { proj, snapshot ->
            val nextCanvas = proj.canvas.copy(aspect = preset.aspect)
            val nextExport = proj.exportConfig.copy(
                maxHeight = preset.maxHeight,
                fps = preset.fps,
                videoBitrateKbps = preset.bitrateKbps,
            )
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun addEffectClip(effectId: String, intensity: Float) {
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
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun deleteEffectClip(effectId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextEffects = EditOps.deleteEffectClip(snapshot.effectClips, effectId)
            if (nextEffects == snapshot.effectClips) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun updateEffectClip(effect: EffectInstance) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextEffects = EditOps.updateEffectClip(snapshot.effectClips, effect)
            if (nextEffects == snapshot.effectClips) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun toggleEffectEnabled(effectId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextEffects = EditOps.toggleEffectEnabled(snapshot.effectClips, effectId)
            if (nextEffects == snapshot.effectClips) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun replaceEffectClip(effectId: String, newEffectTypeId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextEffects = EditOps.replaceEffectClip(snapshot.effectClips, effectId, newEffectTypeId)
            if (nextEffects == snapshot.effectClips) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun toggleEffectIntensityKeyframe(effectId: String, easing: EasingKind) {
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
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun addMarkerAtPlayhead() {
        val selId = localState.value.selectedClipId
        val tMs = localState.value.playheadMs.coerceAtLeast(0L)
        enqueueEditMutation { proj, snapshot ->
            val marker = TimelineMarker(
                id = "mk_${UUID.randomUUID().toString().take(8)}",
                tMs = tMs,
                label = "M${snapshot.markers.size + 1}",
            )
            val nextMarkers = EditOps.addMarker(snapshot.markers, marker)
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun deleteMarker(markerId: String) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            val nextMarkers = EditOps.deleteMarker(snapshot.markers, markerId)
            if (nextMarkers == snapshot.markers) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun toggleMainTrackMagnet(enabled: Boolean) {
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            if (proj.mainTrackMagnet == enabled) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun toggleClipTransformKeyframe(clipId: String, easing: EasingKind) {
        val selId = localState.value.selectedClipId
        val atMs = localState.value.playheadMs
        enqueueEditMutation { proj, snapshot ->
            val idx = snapshot.videoClips.indexOfFirst { it.id == clipId }
            if (idx < 0) return@enqueueEditMutation null
            val clip = snapshot.videoClips[idx]
            val startMs = TimelineMapper.clipStartMs(snapshot.videoClips, idx)
            val relMs = (atMs - startMs).coerceIn(0L, clip.timelineDurationMs)
            val hasKf = clip.keyframesScale.any { abs(it.tMs - relMs) <= 50L } ||
                clip.keyframesX.any { abs(it.tMs - relMs) <= 50L } ||
                clip.keyframesRotation.any { abs(it.tMs - relMs) <= 50L }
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
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun moveClipKeyframe(clipId: String, oldRelMs: Long, newRelMs: Long) {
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
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun setClipKeyframeEasing(clipId: String, relMs: Long, easing: EasingKind) {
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
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun deleteClipKeyframe(clipId: String, relMs: Long) {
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
            DubbingStudioEditHandler.PendingQueuedEdit(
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

    fun previewMoveEffectClip(effectId: String, newStartMs: Long) {
        val proj = latestProject() ?: return
        val base = localState.value.pendingEffectClips ?: proj.effectClips
        val totalDur = TimelineMapper.totalDurationMs(proj.videoClips, proj.durationMs)
        val next = EditOps.moveEffectClip(base, effectId, newStartMs, maxTimelineMs = totalDur)
        if (next != base) localState.update { it.copy(pendingEffectClips = next) }
    }

    fun previewTrimEffectClip(effectId: String, newStartMs: Long, newEndMs: Long) {
        val proj = latestProject() ?: return
        val base = localState.value.pendingEffectClips ?: proj.effectClips
        val totalDur = TimelineMapper.totalDurationMs(proj.videoClips, proj.durationMs)
        val next = EditOps.trimEffectClip(base, effectId, newStartMs, newEndMs, maxTimelineMs = totalDur)
        if (next != base) localState.update { it.copy(pendingEffectClips = next) }
    }

    fun commitEffectEdit() {
        val pending = localState.value.pendingEffectClips ?: return
        localState.update { it.copy(pendingEffectClips = null) }
        val selId = localState.value.selectedClipId
        enqueueEditMutation { proj, snapshot ->
            if (pending == snapshot.effectClips) return@enqueueEditMutation null
            DubbingStudioEditHandler.PendingQueuedEdit(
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
                nextEffectClips = pending,
                nextMainTrackMagnet = proj.mainTrackMagnet,
                nextCoverFrameMs = proj.coverFrameMs,
                nextSubtitleTextStyle = proj.subtitleTextStyle,
            )
        }
    }
}
