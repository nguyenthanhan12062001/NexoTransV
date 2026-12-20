package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.media.edit.EditPlan
import com.nexo.transvideo.core.media.edit.EditPlanAudio
import com.nexo.transvideo.core.media.edit.EditPlanCanvas
import com.nexo.transvideo.core.media.edit.EditPlanClip
import com.nexo.transvideo.core.media.edit.EditPlanCrop
import com.nexo.transvideo.core.media.edit.EditPlanFilter
import com.nexo.transvideo.core.media.edit.EditPlanMusicTrack
import com.nexo.transvideo.core.media.edit.EditPlanOverlay
import com.nexo.transvideo.core.media.edit.EditPlanSource
import com.nexo.transvideo.core.media.edit.EditPlanTransition
import com.nexo.transvideo.core.media.edit.EditPlanVideo
import com.nexo.transvideo.core.media.edit.HevcEncoderSupport
import com.nexo.transvideo.core.model.CanvasAspect
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ExportCodec
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.VideoExportConfig

/**
 * Converts a [DubbingProject] timeline into a typed [EditPlan] for [com.nexo.transvideo.core.media.edit.VideoEditGateway].
 */
internal object EditPlanBuilder {

    fun build(
        project: DubbingProject,
        outputMp4Path: String,
        audioWavOverridePath: String? = null,
    ): EditPlan {
        val clips = project.videoClips.ifEmpty {
            listOf(
                com.nexo.transvideo.core.model.VideoClip(
                    id = "main_full",
                    originId = "main_full",
                    sourceId = MAIN_SOURCE_ID,
                    srcStartMs = 0L,
                    srcEndMs = project.durationMs.coerceAtLeast(100L),
                ),
            )
        }
        val mainSource = project.mediaSources.firstOrNull { it.id == MAIN_SOURCE_ID }
        val sourcesById = linkedMapOf<String, EditPlanSource>()
        if (project.sourceUriString.isNotBlank()) {
            sourcesById[MAIN_SOURCE_ID] = EditPlanSource(
                id = MAIN_SOURCE_ID,
                uriString = project.sourceUriString,
                durationUs = ((mainSource?.durationMs ?: project.durationMs).coerceAtLeast(0L)) * 1_000L,
            )
        }
        for (src in project.mediaSources) {
            if (src.uriString.isNotBlank()) {
                sourcesById[src.id] = EditPlanSource(
                    id = src.id,
                    uriString = src.uriString,
                    durationUs = src.durationMs.coerceAtLeast(0L) * 1_000L,
                )
            }
        }
        val usedSources = clips.map { it.sourceId }.toSet()
        val planSources = sourcesById.values.filter { it.id in usedSources }

        val (canvasW, canvasH) = resolveCanvasSize(project)
        val planClips = clips.map { clip ->
            EditPlanClip(
                id = clip.id,
                sourceId = clip.sourceId,
                srcStartUs = clip.srcStartMs.coerceAtLeast(0L) * 1_000L,
                srcEndUs = clip.srcEndMs.coerceAtLeast(clip.srcStartMs + 1L) * 1_000L,
                speed = clip.safeSpeed,
                volume = clip.volume.coerceIn(0f, 2f),
                muted = clip.volume <= 0.001f,
                fadeInUs = clip.fadeInMs.coerceAtLeast(0L) * 1_000L,
                fadeOutUs = clip.fadeOutMs.coerceAtLeast(0L) * 1_000L,
                rotationDeg = clip.rotationDegrees,
                flipH = clip.flipH,
                flipV = clip.flipV,
                crop = clip.crop?.let { EditPlanCrop(it.left, it.top, it.right, it.bottom) },
                freezeAtSrcUs = if (clip.freezeFrame) clip.srcStartMs.coerceAtLeast(0L) * 1_000L else null,
                freezeHoldUs = if (clip.freezeFrame) clip.timelineDurationMs * 1_000L else 0L,
                filter = EditPlanFilter(
                    preset = clip.filter.preset.name,
                    brightness = clip.filter.brightness.coerceIn(-0.5f, 0.5f),
                    contrast = clip.filter.contrast.coerceIn(0.5f, 1.5f),
                    saturation = clip.filter.saturation.coerceIn(0f, 2f),
                ),
                transitionIn = EditPlanTransition(
                    kind = clip.transitionIn.kind.name,
                    durationUs = if (clip.transitionIn.isEnabled()) {
                        clip.transitionIn.durationMs.coerceAtLeast(0L) * 1_000L
                    } else 0L,
                ),
            )
        }

        val userOverlays = project.overlays.map { ov ->
            EditPlanOverlay(
                id = ov.id,
                kind = ov.kind.name,
                content = ov.text,
                timelineStartUs = ov.startMs.coerceAtLeast(0L) * 1_000L,
                timelineEndUs = ov.endMs.coerceAtLeast(ov.startMs + 100L) * 1_000L,
                centerX = ov.x.coerceIn(0f, 1f),
                centerY = ov.y.coerceIn(0f, 1f),
                scale = ov.scale.coerceIn(0.2f, 4f),
                rotationDeg = ov.rotationDegrees,
                opacity = ov.opacity.coerceIn(0f, 1f),
                colorArgb = ov.colorArgb.toLong() and 0xFFFFFFFFL,
                bgColorArgb = ov.bgColorArgb.toLong() and 0xFFFFFFFFL,
                fontSizeSp = ov.fontSizeSp.coerceIn(10f, 120f),
                bitmapPath = ov.imagePath,
            )
        }

        val burnInOverlays = if (project.exportConfig.burnInSubtitles) {
            val activeSegs = project.segments.ifEmpty { project.importedSegments }
            activeSegs.mapNotNull { seg ->
                if (seg.isMuted || seg.endMs <= seg.startMs) return@mapNotNull null
                val content = if (project.exportConfig.burnInBilingual &&
                    seg.sourceText.isNotBlank() &&
                    seg.translatedText.isNotBlank()
                ) {
                    "${seg.sourceText.trim()}\n${seg.translatedText.trim()}"
                } else {
                    seg.translatedText.ifBlank { seg.sourceText }.trim()
                }
                if (content.isBlank()) return@mapNotNull null
                EditPlanOverlay(
                    id = "sub_${seg.id}",
                    kind = OverlayKind.SUBTITLE.name,
                    content = content,
                    timelineStartUs = seg.startMs.coerceAtLeast(0L) * 1_000L,
                    timelineEndUs = seg.endMs * 1_000L,
                    centerX = 0.5f,
                    centerY = 0.88f,
                    scale = 1f,
                    rotationDeg = 0f,
                    opacity = 1f,
                    colorArgb = 0xFFFFFFFFL,
                    bgColorArgb = 0x99000000L,
                    fontSizeSp = 18f,
                )
            }
        } else {
            emptyList()
        }

        val planMusicTracks = project.musicTracks.map { mt ->
            EditPlanMusicTrack(
                id = mt.id,
                uriString = mt.uriString,
                startUs = mt.startMs.coerceAtLeast(0L) * 1_000L,
                durationUs = mt.durationMs.coerceAtLeast(0L) * 1_000L,
                volume = mt.volume.coerceIn(0f, 2f),
                fadeInUs = mt.fadeInMs.coerceAtLeast(0L) * 1_000L,
                fadeOutUs = mt.fadeOutMs.coerceAtLeast(0L) * 1_000L,
            )
        }

        val expectedDurationUs = TimelineMapper.totalDurationMs(clips, project.durationMs) * 1_000L
        val fps = project.exportConfig.fps.takeIf { it > 0 } ?: 30
        val bitrate = project.exportConfig.videoBitrateKbps.takeIf { it > 0 }?.times(1_000) ?: 6_000_000
        val preferredCodecName = HevcEncoderSupport.findPreferredEncoderName(
            mime = HevcEncoderSupport.resolveVideoMime(project.exportConfig.codec.name),
            requireHardware = project.exportConfig.codec == ExportCodec.HEVC,
        ).orEmpty()

        return EditPlan(
            sources = planSources,
            canvas = EditPlanCanvas(
                width = canvasW,
                height = canvasH,
                fit = project.canvas.fit.name,
                bgColorArgb = project.canvas.backgroundArgb.toLong() and 0xFFFFFFFFL,
            ),
            clips = planClips,
            overlays = userOverlays + burnInOverlays,
            musicTracks = planMusicTracks,
            expectedDurationUs = expectedDurationUs,
            audio = EditPlanAudio(),
            video = EditPlanVideo(
                outputMp4Path = outputMp4Path,
                fps = fps,
                bitrateBps = bitrate,
                codec = project.exportConfig.codec.name,
                codecName = preferredCodecName,
                maxHeight = project.exportConfig.maxHeight.coerceAtLeast(0),
                mode = project.exportConfig.mode.name,
                burnInSubtitles = project.exportConfig.burnInSubtitles,
                burnInBilingual = project.exportConfig.burnInBilingual,
                audioWavOverridePath = audioWavOverridePath,
            ),
        )
    }

    fun hasAnyEdits(project: DubbingProject): Boolean =
        TimelineMapper.hasVideoEdits(project.videoClips, mainSourceDurationMs(project)) ||
            project.canvas != CanvasSpec() ||
            project.overlays.isNotEmpty() ||
            project.musicTracks.isNotEmpty() ||
            project.exportConfig != VideoExportConfig() ||
            project.videoClips.any { !it.filter.isIdentity() || it.transitionIn.isEnabled() }

    fun mainSourceDurationMs(project: DubbingProject): Long =
        project.mediaSources.firstOrNull { it.id == MAIN_SOURCE_ID }?.durationMs
            ?.takeIf { it > 0L }
            ?: project.durationMs

    private fun resolveCanvasSize(project: DubbingProject): Pair<Int, Int> {
        val baseW = project.width.takeIf { it > 0 } ?: 1280
        val baseH = project.height.takeIf { it > 0 } ?: 720
        val raw = when (project.canvas.aspect) {
            CanvasAspect.ORIGINAL -> baseW to baseH
            CanvasAspect.RATIO_9_16 -> 720 to 1280
            CanvasAspect.RATIO_16_9 -> 1280 to 720
            CanvasAspect.RATIO_1_1 -> 1080 to 1080
            CanvasAspect.RATIO_4_5 -> 1080 to 1350
        }
        val maxH = project.exportConfig.maxHeight
        if (maxH > 0 && raw.second > maxH) {
            val scale = maxH.toFloat() / raw.second.toFloat()
            val w = ((raw.first * scale).toInt() / 2) * 2
            val h = (maxH / 2) * 2
            return w.coerceAtLeast(2) to h.coerceAtLeast(2)
        }
        return ((raw.first / 2) * 2).coerceAtLeast(2) to ((raw.second / 2) * 2).coerceAtLeast(2)
    }
}
