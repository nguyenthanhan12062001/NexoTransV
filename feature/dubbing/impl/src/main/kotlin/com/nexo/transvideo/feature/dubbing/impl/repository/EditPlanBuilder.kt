package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.KaraokeTimingEstimator
import com.nexo.transvideo.core.common.SpeedCurveMapper
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.media.edit.EditPlan
import com.nexo.transvideo.core.media.edit.EditPlanAnimSpec
import com.nexo.transvideo.core.media.edit.EditPlanAudio
import com.nexo.transvideo.core.media.edit.EditPlanCanvas
import com.nexo.transvideo.core.media.edit.EditPlanChromaKey
import com.nexo.transvideo.core.media.edit.EditPlanClip
import com.nexo.transvideo.core.media.edit.EditPlanColorAdjustments
import com.nexo.transvideo.core.media.edit.EditPlanColorWheel
import com.nexo.transvideo.core.media.edit.EditPlanColorWheels
import com.nexo.transvideo.core.media.edit.EditPlanCrop
import com.nexo.transvideo.core.media.edit.EditPlanEffect
import com.nexo.transvideo.core.media.edit.EditPlanFilter
import com.nexo.transvideo.core.media.edit.EditPlanHslBand
import com.nexo.transvideo.core.media.edit.EditPlanKeyframe
import com.nexo.transvideo.core.media.edit.EditPlanMask
import com.nexo.transvideo.core.media.edit.EditPlanMusicTrack
import com.nexo.transvideo.core.media.edit.EditPlanOverlay
import com.nexo.transvideo.core.media.edit.EditPlanSource
import com.nexo.transvideo.core.media.edit.EditPlanSpeedCurve
import com.nexo.transvideo.core.media.edit.EditPlanToneCurves
import com.nexo.transvideo.core.media.edit.EditPlanTransition
import com.nexo.transvideo.core.media.edit.EditPlanVideo
import com.nexo.transvideo.core.media.edit.HevcEncoderSupport
import com.nexo.transvideo.core.model.AnimSpec
import com.nexo.transvideo.core.model.BlendModeKind
import com.nexo.transvideo.core.model.CanvasAspect
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.ChromaKeySpec
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ExportCodec
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.LayerMask
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.TrackKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig

/**
 * Converts a [DubbingProject] timeline into a typed v2 [EditPlan] for [com.nexo.transvideo.core.media.edit.VideoEditGateway].
 */
internal object EditPlanBuilder {

    fun build(
        project: DubbingProject,
        outputMp4Path: String,
        audioWavOverridePath: String? = null,
    ): EditPlan {
        val clips = project.videoClips.ifEmpty {
            listOf(
                VideoClip(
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
            val mainMime = mainSource?.mimeType?.takeIf { it.isNotBlank() }
                ?: if (mainSource?.isImage == true) "image/jpeg" else "video/mp4"
            sourcesById[MAIN_SOURCE_ID] = EditPlanSource(
                id = MAIN_SOURCE_ID,
                uriString = project.sourceUriString,
                mimeType = mainMime,
                durationUs = ((mainSource?.durationMs ?: project.durationMs).coerceAtLeast(0L)) * 1_000L,
            )
        }
        for (src in project.mediaSources) {
            if (src.uriString.isNotBlank()) {
                val resolvedMime = when {
                    src.mimeType.isNotBlank() && (src.mimeType.startsWith("image/", ignoreCase = true) || !src.isImage) -> src.mimeType
                    src.isImage -> "image/jpeg"
                    else -> "video/mp4"
                }
                val maxUsedEndMs = if (src.isImage) {
                    clips.filter { it.sourceId == src.id }.maxOfOrNull { it.srcEndMs } ?: src.durationMs
                } else {
                    src.durationMs
                }
                sourcesById[src.id] = EditPlanSource(
                    id = src.id,
                    uriString = src.uriString,
                    mimeType = resolvedMime,
                    durationUs = maxOf(src.durationMs, maxUsedEndMs).coerceAtLeast(0L) * 1_000L,
                )
            }
        }
        val usedSources = (clips.map { it.sourceId } + project.overlays.mapNotNull { it.sourceId }).toSet()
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
                    intensity = clip.filter.intensity.coerceIn(0f, 1f),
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
                speedCurve = clip.speedCurve?.takeIf { it.isActive() }?.let { curve ->
                    EditPlanSpeedCurve(
                        preset = curve.preset.name,
                        smoothSlowMo = curve.smoothSlowMo || clip.smoothSlowMo,
                        bakedSpeeds = SpeedCurveMapper.bakeSpeedSamples(curve),
                    )
                },
                reversed = clip.reversed,
                smoothSlowMo = clip.smoothSlowMo,
                blendMode = clip.blendMode.name,
                opacity = clip.opacity.coerceIn(0f, 1f),
                mask = clip.mask?.toPlanMask(),
                chromaKey = clip.chromaKey?.toPlanChroma(),
                adjustments = clip.adjustments?.toPlanAdjustments(),
                volumeKeyframes = clip.volumeKeyframes.toPlanKeyframes(),
                animIn = clip.animIn?.toPlanAnim(),
                animOut = clip.animOut?.toPlanAnim(),
                animLoop = clip.animLoop?.toPlanAnim(),
                posX = clip.posX,
                posY = clip.posY,
                scale = clip.scale,
                transformRotationDeg = clip.transformRotationDeg,
                keyframesX = clip.keyframesX.toPlanKeyframes(),
                keyframesY = clip.keyframesY.toPlanKeyframes(),
                keyframesScale = clip.keyframesScale.toPlanKeyframes(),
                keyframesRotation = clip.keyframesRotation.toPlanKeyframes(),
                keyframesOpacity = clip.keyframesOpacity.toPlanKeyframes(),
            )
        }

        val hiddenTrackIds = project.tracks.filter { it.hidden }.map { it.id }.toSet()

        val userOverlays = project.overlays
            .filterNot { it.trackId.isNotBlank() && it.trackId in hiddenTrackIds }
            .withIndex()
            .sortedWith(compareBy<IndexedValue<com.nexo.transvideo.core.model.OverlayItem>> { it.value.zIndex }.thenBy { it.index })
            .map { (_, ov) ->
                val style = ov.textStyle
                EditPlanOverlay(
                    id = ov.id,
                    kind = ov.kind.name,
                    content = ov.text,
                    timelineStartUs = ov.startMs.coerceAtLeast(0L) * 1_000L,
                    timelineEndUs = ov.endMs.coerceAtLeast(ov.startMs + 100L) * 1_000L,
                    centerX = ov.x.coerceIn(0f, 1f),
                    centerY = ov.y.coerceIn(0f, 1f),
                    scale = ov.scale.coerceIn(0.1f, 6f),
                    scaleY = (ov.scaleY ?: ov.scale).coerceIn(0.1f, 6f),
                    rotationDeg = ov.rotationDegrees,
                    opacity = ov.opacity.coerceIn(0f, 1f),
                    colorArgb = ov.colorArgb.toLong() and 0xFFFFFFFFL,
                    bgColorArgb = ov.bgColorArgb.toLong() and 0xFFFFFFFFL,
                    fontSizeSp = ov.fontSizeSp.coerceIn(10f, 120f),
                    bitmapPath = ov.imagePath,
                    sourceId = ov.sourceId,
                    srcStartUs = ov.srcStartMs.coerceAtLeast(0L) * 1_000L,
                    srcEndUs = ov.srcEndMs.coerceAtLeast(0L) * 1_000L,
                    speed = ov.speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED),
                    volume = ov.volume.coerceIn(0f, 2f),
                    muted = ov.muted,
                    zIndex = ov.zIndex,
                    blendMode = ov.blendMode.name,
                    mask = ov.mask?.toPlanMask(),
                    chromaKey = ov.chromaKey?.toPlanChroma(),
                    adjustments = ov.adjustments?.toPlanAdjustments(),
                    animIn = ov.animIn?.toPlanAnim(),
                    animOut = ov.animOut?.toPlanAnim(),
                    animLoop = ov.animLoop?.toPlanAnim(),
                    keyframesX = ov.keyframesX.toPlanKeyframes(),
                    keyframesY = ov.keyframesY.toPlanKeyframes(),
                    keyframesScale = ov.keyframesScale.toPlanKeyframes(),
                    keyframesRotation = ov.keyframesRotation.toPlanKeyframes(),
                    keyframesOpacity = ov.keyframesOpacity.toPlanKeyframes(),
                    fontId = style?.fontId ?: "plus_jakarta_sans",
                    strokeColorArgb = (style?.strokeColorArgb ?: 0xFF000000.toInt()).toLong() and 0xFFFFFFFFL,
                    strokeWidthPx = style?.strokeWidthPx ?: 0f,
                    shadowColorArgb = (style?.shadowColorArgb ?: 0x99000000.toInt()).toLong() and 0xFFFFFFFFL,
                    shadowOffsetX = style?.shadowOffsetX ?: 0f,
                    shadowOffsetY = style?.shadowOffsetY ?: 2f,
                    shadowBlurPx = style?.shadowBlurPx ?: 0f,
                    bgCornerRadiusPx = style?.bgCornerRadiusPx ?: 12f,
                    gradientEndArgb = style?.gradientEndArgb?.let { it.toLong() and 0xFFFFFFFFL },
                    align = style?.align?.name ?: "CENTER",
                    letterSpacing = style?.letterSpacing ?: 0f,
                    lineHeightMultiplier = style?.lineHeightMultiplier ?: 1.15f,
                    bold = style?.bold ?: true,
                    italic = style?.italic ?: false,
                    karaokeEnabled = style?.karaokeEnabled ?: false,
                    karaokeActiveColorArgb = (style?.karaokeActiveColorArgb ?: 0xFFFFD54F.toInt()).toLong() and 0xFFFFFFFFL,
                )
            }

        val subStyle = project.subtitleTextStyle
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
                val karaokeOn = subStyle?.karaokeEnabled == true
                if (karaokeOn) {
                    val timings = seg.wordTimings.ifEmpty {
                        KaraokeTimingEstimator.estimateForSegment(content, seg.startMs, seg.endMs)
                    }
                    // Ensure at least one overlay spanning the full segment for compatibility
                    EditPlanOverlay(
                        id = "sub_${seg.id}",
                        kind = OverlayKind.SUBTITLE.name,
                        content = content,
                        timelineStartUs = seg.startMs.coerceAtLeast(0L) * 1_000L,
                        timelineEndUs = timings.lastOrNull()?.endMs?.times(1_000L) ?: (seg.endMs * 1_000L),
                        centerX = 0.5f,
                        centerY = 0.88f,
                        scale = 1f,
                        rotationDeg = 0f,
                        opacity = 1f,
                        colorArgb = 0xFFFFFFFFL,
                        bgColorArgb = 0x99000000L,
                        fontSizeSp = 18f,
                        fontId = subStyle.fontId,
                        strokeColorArgb = subStyle.strokeColorArgb.toLong() and 0xFFFFFFFFL,
                        strokeWidthPx = subStyle.strokeWidthPx,
                        shadowColorArgb = subStyle.shadowColorArgb.toLong() and 0xFFFFFFFFL,
                        shadowOffsetX = subStyle.shadowOffsetX,
                        shadowOffsetY = subStyle.shadowOffsetY,
                        shadowBlurPx = subStyle.shadowBlurPx,
                        bgCornerRadiusPx = subStyle.bgCornerRadiusPx,
                        gradientEndArgb = subStyle.gradientEndArgb?.let { it.toLong() and 0xFFFFFFFFL },
                        align = subStyle.align.name,
                        letterSpacing = subStyle.letterSpacing,
                        lineHeightMultiplier = subStyle.lineHeightMultiplier,
                        bold = subStyle.bold,
                        italic = subStyle.italic,
                        karaokeEnabled = true,
                        karaokeActiveColorArgb = subStyle.karaokeActiveColorArgb.toLong() and 0xFFFFFFFFL,
                    )
                } else {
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
                        fontId = subStyle?.fontId ?: "plus_jakarta_sans",
                        strokeColorArgb = (subStyle?.strokeColorArgb ?: 0xFF000000.toInt()).toLong() and 0xFFFFFFFFL,
                        strokeWidthPx = subStyle?.strokeWidthPx ?: 0f,
                        shadowColorArgb = (subStyle?.shadowColorArgb ?: 0x99000000.toInt()).toLong() and 0xFFFFFFFFL,
                        shadowOffsetX = subStyle?.shadowOffsetX ?: 0f,
                        shadowOffsetY = subStyle?.shadowOffsetY ?: 2f,
                        shadowBlurPx = subStyle?.shadowBlurPx ?: 0f,
                        bgCornerRadiusPx = subStyle?.bgCornerRadiusPx ?: 12f,
                        gradientEndArgb = subStyle?.gradientEndArgb?.let { it.toLong() and 0xFFFFFFFFL },
                        align = subStyle?.align?.name ?: "CENTER",
                        letterSpacing = subStyle?.letterSpacing ?: 0f,
                        lineHeightMultiplier = subStyle?.lineHeightMultiplier ?: 1.15f,
                        bold = subStyle?.bold ?: true,
                        italic = subStyle?.italic ?: false,
                        karaokeActiveColorArgb = (subStyle?.karaokeActiveColorArgb ?: 0xFFFFD54F.toInt()).toLong() and 0xFFFFFFFFL,
                    )
                }
            }
        } else {
            emptyList()
        }

        val planEffects = project.effectClips.filter { it.enabled }.map { eff ->
            EditPlanEffect(
                id = eff.id,
                effectId = eff.effectId,
                timelineStartUs = eff.startMs.coerceAtLeast(0L) * 1_000L,
                timelineEndUs = eff.endMs.coerceAtLeast(eff.startMs + 100L) * 1_000L,
                intensity = eff.intensity.coerceIn(0f, 1f),
                speed = eff.speed.coerceIn(0.1f, 4f),
                enabled = eff.enabled,
                clipId = eff.clipId,
                params = eff.params,
                intensityKeyframes = eff.intensityKeyframes.toPlanKeyframes(),
            )
        }

        val audioMutedGlobally = project.tracks.any { it.muted && it.kind == TrackKind.AUDIO }
        val planMusicTracks = if (audioMutedGlobally) {
            emptyList()
        } else {
            project.musicTracks.map { mt ->
                EditPlanMusicTrack(
                    id = mt.id,
                    uriString = mt.uriString,
                    startUs = mt.startMs.coerceAtLeast(0L) * 1_000L,
                    durationUs = mt.durationMs.coerceAtLeast(0L) * 1_000L,
                    volume = if (mt.muted) 0f else mt.volume.coerceIn(0f, 2f),
                    fadeInUs = mt.fadeInMs.coerceAtLeast(0L) * 1_000L,
                    fadeOutUs = mt.fadeOutMs.coerceAtLeast(0L) * 1_000L,
                    volumeKeyframes = mt.keyframesVolume.toPlanKeyframes(),
                    anchorClipId = mt.anchor?.clipId,
                    anchorOffsetMs = mt.anchor?.offsetMs ?: 0L,
                    sourceClipId = mt.sourceClipId,
                    audioEffect = mt.audioEffect,
                    trimOffsetUs = mt.trimOffsetMs.coerceAtLeast(0L) * 1_000L,
                )
            }
        }

        val expectedDurationUs = TimelineMapper.totalDurationMs(clips, project.durationMs) * 1_000L
        val fps = project.exportConfig.fps.takeIf { it > 0 } ?: 30
        val bitrate = project.exportConfig.videoBitrateKbps.takeIf { it > 0 }?.times(1_000) ?: 6_000_000
        val preferredCodecName = HevcEncoderSupport.findPreferredEncoderName(
            mime = HevcEncoderSupport.resolveVideoMime(project.exportConfig.codec.name),
            requireHardware = project.exportConfig.codec == ExportCodec.HEVC,
        ).orEmpty()

        return EditPlan(
            schemaVersion = 2,
            sources = planSources,
            canvas = EditPlanCanvas(
                width = canvasW,
                height = canvasH,
                fit = project.canvas.fit.name,
                bgColorArgb = project.canvas.backgroundArgb.toLong() and 0xFFFFFFFFL,
            ),
            clips = planClips,
            overlays = userOverlays + burnInOverlays,
            effects = planEffects,
            musicTracks = planMusicTracks,
            expectedDurationUs = expectedDurationUs,
            audio = EditPlanAudio(),
            video = EditPlanVideo(
                outputMp4Path = outputMp4Path,
                fps = fps,
                bitrateBps = bitrate,
                codec = project.exportConfig.codec.name,
                codecName = preferredCodecName,
                container = project.exportConfig.container.name,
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
            project.effectClips.isNotEmpty() ||
            project.musicTracks.isNotEmpty() ||
            project.exportConfig != VideoExportConfig() ||
            project.videoClips.any {
                !it.filter.isIdentity() ||
                    it.transitionIn.isEnabled() ||
                    it.speedCurve?.isActive() == true ||
                    it.reversed ||
                    it.blendMode != BlendModeKind.NORMAL ||
                    it.mask?.isActive() == true ||
                    it.chromaKey?.enabled == true ||
                    it.adjustments?.isIdentity() == false ||
                    it.volumeKeyframes.isNotEmpty() ||
                    it.posX != 0.5f ||
                    it.posY != 0.5f ||
                    it.scale != 1f ||
                    it.transformRotationDeg != 0f ||
                    it.keyframesX.isNotEmpty() ||
                    it.keyframesY.isNotEmpty() ||
                    it.keyframesScale.isNotEmpty() ||
                    it.keyframesRotation.isNotEmpty() ||
                    it.keyframesOpacity.isNotEmpty()
            }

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

    private fun LayerMask.toPlanMask(): EditPlanMask? =
        if (!isActive()) null else EditPlanMask(
            shape = shape.name,
            centerX = centerX.coerceIn(0f, 1f),
            centerY = centerY.coerceIn(0f, 1f),
            width = width.coerceIn(0.05f, 2f),
            height = height.coerceIn(0.05f, 2f),
            cornerRadius = cornerRadius.coerceIn(0f, 0.5f),
            rotationDeg = rotationDeg,
            feather = feather.coerceIn(0f, 0.5f),
            invert = invert,
        )

    private fun ChromaKeySpec.toPlanChroma(): EditPlanChromaKey? =
        if (!enabled) null else EditPlanChromaKey(
            enabled = true,
            keyColorArgb = keyColorArgb.toLong() and 0xFFFFFFFFL,
            strength = strength.coerceIn(0f, 1f),
            shadow = shadow.coerceIn(0f, 1f),
            edgeSpill = edgeSpill.coerceIn(0f, 1f),
        )

    private fun ColorAdjustments.toPlanAdjustments(): EditPlanColorAdjustments? =
        if (isIdentity()) null else EditPlanColorAdjustments(
            exposure = exposure,
            brightness = brightness,
            contrast = contrast,
            saturation = saturation,
            vibrance = vibrance,
            highlights = highlights,
            shadows = shadows,
            whites = whites,
            blacks = blacks,
            temperature = temperature,
            tint = tint,
            fade = fade,
            sharpen = sharpen,
            vignette = vignette,
            grain = grain,
            hslBands = hslBands.map { EditPlanHslBand(it.hueShift, it.saturation, it.lightness) },
            wheels = EditPlanColorWheels(
                shadows = EditPlanColorWheel(wheels.shadows.r, wheels.shadows.g, wheels.shadows.b, wheels.shadows.luminance),
                midtones = EditPlanColorWheel(wheels.midtones.r, wheels.midtones.g, wheels.midtones.b, wheels.midtones.luminance),
                highlights = EditPlanColorWheel(wheels.highlights.r, wheels.highlights.g, wheels.highlights.b, wheels.highlights.luminance),
            ),
            curves = EditPlanToneCurves(
                lumaPoints = curves.lumaPoints,
                redPoints = curves.redPoints,
                greenPoints = curves.greenPoints,
                bluePoints = curves.bluePoints,
            ),
            lutPath = lutRef?.path?.takeIf { it.isNotBlank() },
            lutSize = lutRef?.size ?: 0,
            lutIntensity = lutRef?.intensity ?: 1f,
        )

    private fun AnimSpec.toPlanAnim(): EditPlanAnimSpec =
        EditPlanAnimSpec(kind = kind.name, durationUs = durationMs.coerceAtLeast(0L) * 1_000L)

    private fun List<FloatKeyframe>.toPlanKeyframes(): List<EditPlanKeyframe> =
        sortedBy { it.tMs }.map { EditPlanKeyframe(it.tMs.coerceAtLeast(0L) * 1_000L, it.value, it.easing.kind.name) }
}
