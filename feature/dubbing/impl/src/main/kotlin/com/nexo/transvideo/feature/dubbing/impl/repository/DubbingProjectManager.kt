package com.nexo.transvideo.feature.dubbing.impl.repository

import android.content.Context
import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.common.BeatDetector
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.EditOps
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.common.TranslationQualityGuard
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.edit.OverlayBitmapRasterizer
import com.nexo.transvideo.core.media.edit.VideoEditGateway
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ExportContainer
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.MediaSource
import com.nexo.transvideo.core.model.MediaSourceKind
import android.net.Uri
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import kotlin.math.abs
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import com.nexo.transvideo.feature.dubbing.impl.JsonProjectStorage
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal class DubbingProjectManager(
    private val storage: JsonProjectStorage,
    private val mediaProcessor: MediaProcessor,
    private val dispatchers: DispatcherProvider,
    private val settingsRepository: SettingsRepository?,
    private val state: DubbingStateCoordinator,
    private val videoEditGateway: VideoEditGateway? = null,
    private val context: Context? = null,
) {
    private val phase1Ops = DubbingPhase1MediaOps(
        context = context,
        storage = storage,
        mediaProcessor = mediaProcessor,
        dispatchers = dispatchers,
        state = state,
        videoEditGateway = videoEditGateway,
    )
    private val thumbnailSemaphore = Semaphore(2)

    suspend fun createProjectFromVideo(
        videoUriString: String,
        title: String,
        sourceLanguage: SourceLanguage,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        val meta = mediaProcessor.readVideoMetadata(videoUriString).getOrElse {
            return@withContext Result.failure(it)
        }
        if (meta.durationMs <= 0L) {
            return@withContext Result.failure(IllegalArgumentException("Không đọc được thời lượng video."))
        }
        if (!meta.hasAudioTrack) {
            return@withContext Result.failure(IllegalArgumentException("Video này không có âm thanh gốc để dịch."))
        }

        val defaultAudio = settingsRepository?.settings?.value?.defaultAudioConfig ?: DubbingAudioConfig()
        val projectId = UUID.randomUUID().toString().take(12)
        val coverPath = runCatching {
            val coverFile = File(storage.projectDir(projectId), "cover.jpg")
            val sampleTimeMs = minOf(1_000L, (meta.durationMs / 4L).coerceAtLeast(0L))
            mediaProcessor.extractThumbnail(
                videoUriString = videoUriString,
                timeMs = sampleTimeMs,
                outputJpegPath = coverFile.absolutePath,
                targetHeightPx = 220,
            ).getOrNull()
        }.getOrNull()

        val project = DubbingProject(
            id = projectId,
            title = title.ifBlank { "Video_${System.currentTimeMillis() % 10000}" },
            sourceUriString = videoUriString,
            sourceLanguage = sourceLanguage,
            durationMs = meta.durationMs,
            width = meta.width,
            height = meta.height,
            stage = ProjectStage.CREATED,
            audioConfig = defaultAudio,
            updatedAtEpochMs = System.currentTimeMillis(),
            coverImagePath = coverPath,
        )
        state.upsertProject(project)
        Result.success(project)
    }

    suspend fun updateSegment(
        projectId: String,
        segmentId: String,
        translatedText: String,
        isMuted: Boolean,
    ): Result<DubbingProject> = state.mutateProjectLocked(projectId) { proj ->
        var updatedGlossary = proj.glossary
        val updatedList = proj.segments.map { seg ->
            if (seg.id == segmentId) {
                val edited = seg.translatedText != translatedText
                val quality = TranslationQualityGuard.evaluate(
                    sourceText = seg.sourceText,
                    translatedText = translatedText,
                    sourceLanguage = proj.sourceLanguage,
                    targetLanguage = proj.targetLanguage,
                )
                // B9 feedback loop: learn concise user term edits into the project glossary.
                val srcTerm = seg.sourceText.trim().trimEnd('。', '！', '？', '.', '!', '?')
                val dstTerm = translatedText.trim()
                if (edited &&
                    srcTerm.length in 1..12 &&
                    dstTerm.length in 1..32 &&
                    !srcTerm.contains(' ') &&
                    updatedGlossary.none { it.sourceTerm == srcTerm }
                ) {
                    updatedGlossary = updatedGlossary + DubbingGlossaryEntry(srcTerm, dstTerm)
                }
                seg.copy(
                    translatedText = translatedText,
                    isMuted = isMuted,
                    synthesizedAudioPath = if (edited) null else seg.synthesizedAudioPath,
                    needsReview = quality.needsReview,
                    qualityNote = quality.summary,
                    confidence = quality.confidence,
                )
            } else seg
        }
        val reevaluated = AnchorTimeAligner.evaluateAll(
            segments = updatedList,
            maxSpeedCap = proj.audioConfig.maxSpeedCap,
            totalVideoDurationMs = proj.durationMs,
        )
        Result.success(
            proj.copy(
                segments = reevaluated,
                glossary = updatedGlossary,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun updateSegmentSpeed(
        projectId: String,
        segmentId: String,
        speed: Float?,
    ): Result<DubbingProject> = state.mutateProjectLocked(projectId) { proj ->
        val maxCap = proj.audioConfig.maxSpeedCap.coerceIn(1.0f, 1.55f)
        val normalizedSpeed = speed?.coerceIn(0.8f, maxCap)
        val updatedList = proj.segments.map { seg ->
            if (seg.id == segmentId) {
                seg.copy(
                    speedOverride = normalizedSpeed,
                    synthesizedAudioPath = null,
                )
            } else seg
        }
        val reevaluated = AnchorTimeAligner.evaluateAll(
            segments = updatedList,
            maxSpeedCap = proj.audioConfig.maxSpeedCap,
            totalVideoDurationMs = proj.durationMs,
        )
        Result.success(
            proj.copy(
                segments = reevaluated,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun thumbnailAt(
        projectId: String,
        timeMs: Long,
        targetHeightPx: Int,
    ): Result<String> = thumbnailAtSource(projectId, MAIN_SOURCE_ID, timeMs, targetHeightPx)

    suspend fun thumbnailAtSource(
        projectId: String,
        sourceId: String,
        timeMs: Long,
        targetHeightPx: Int,
    ): Result<String> = withContext(dispatchers.io) {
        val proj = state.findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
        val sourceUri = proj.resolveSourceUri(sourceId)
            ?: return@withContext Result.failure(IllegalStateException("Video source is empty."))
        val sourceDuration = proj.mediaSources.firstOrNull { it.id == sourceId }?.durationMs
            ?.takeIf { it > 0L } ?: proj.durationMs
        val bucketMs = ((timeMs.coerceAtLeast(0L) / 2_000L) * 2_000L)
            .coerceAtMost(sourceDuration.coerceAtLeast(0L))
        val thumbsDir = File(storage.projectDir(projectId), "thumbs").apply { mkdirs() }
        val filePrefix = if (sourceId == MAIN_SOURCE_ID || sourceId.isBlank()) "t" else "s_${sourceId.take(12)}"
        val thumbFile = File(thumbsDir, "${filePrefix}_${bucketMs}.jpg")
        if (thumbFile.exists() && thumbFile.length() > 0L) {
            return@withContext Result.success(thumbFile.absolutePath)
        }
        thumbnailSemaphore.withPermit {
            if (thumbFile.exists() && thumbFile.length() > 0L) {
                return@withPermit Result.success(thumbFile.absolutePath)
            }
            mediaProcessor.extractThumbnail(
                videoUriString = sourceUri,
                timeMs = bucketMs,
                outputJpegPath = thumbFile.absolutePath,
                targetHeightPx = targetHeightPx,
            )
        }
    }

    suspend fun updateSegmentSpeaker(
        projectId: String,
        segmentId: String,
        speakerLabel: String,
    ): Result<DubbingProject> = state.mutateProjectLocked(projectId) { proj ->
        val safeLabel = speakerLabel.trim().ifBlank { "SPK_0" }
        val updatedList = proj.segments.map { seg ->
            if (seg.id == segmentId) {
                seg.copy(speakerLabel = safeLabel, synthesizedAudioPath = null)
            } else seg
        }
        Result.success(
            proj.copy(
                segments = updatedList,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun updateSpeakerVoiceProfile(
        projectId: String,
        profile: SpeakerVoiceProfile,
    ): Result<DubbingProject> = state.mutateProjectLocked(projectId) { proj ->
        val existing = proj.speakerProfiles.filterNot { it.speakerLabel == profile.speakerLabel }
        Result.success(
            proj.copy(
                speakerProfiles = (existing + profile).sortedBy { it.speakerLabel },
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun updateGlossary(
        projectId: String,
        glossary: List<DubbingGlossaryEntry>,
    ): Result<DubbingProject> = state.mutateProjectLocked(projectId) { proj ->
        val cleaned = glossary.filter { it.sourceTerm.isNotBlank() && it.targetTerm.isNotBlank() }
        Result.success(
            proj.copy(
                glossary = cleaned,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun mergeWithNextSegment(projectId: String, segmentId: String): Result<DubbingProject> =
        state.mutateProjectLocked(projectId) { proj ->
            val idx = proj.segments.indexOfFirst { it.id == segmentId }
            if (idx < 0 || idx + 1 >= proj.segments.size) {
                return@mutateProjectLocked Result.failure(IllegalStateException("Không có câu kế tiếp để gộp."))
            }
            val curr = proj.segments[idx]
            val next = proj.segments[idx + 1]
            val bothMuted = curr.isMuted && next.isMuted
            val mergedSource = when {
                bothMuted || (!curr.isMuted && !next.isMuted) -> "${curr.sourceText} ${next.sourceText}".trim()
                curr.isMuted -> next.sourceText.trim()
                else -> curr.sourceText.trim()
            }
            val mergedTranslated = when {
                bothMuted || (!curr.isMuted && !next.isMuted) -> "${curr.translatedText} ${next.translatedText}".trim()
                curr.isMuted -> next.translatedText.trim()
                else -> curr.translatedText.trim()
            }
            val merged = curr.copy(
                endMs = maxOf(curr.endMs, next.endMs),
                sourceText = mergedSource,
                translatedText = mergedTranslated,
                isMuted = bothMuted,
                synthesizedAudioPath = null,
            )
            val newList = proj.segments.toMutableList().apply {
                set(idx, merged)
                removeAt(idx + 1)
            }.mapIndexed { newIdx, s -> s.copy(index = newIdx) }

            val evaluated = AnchorTimeAligner.evaluateAll(
                segments = newList,
                maxSpeedCap = proj.audioConfig.maxSpeedCap,
                totalVideoDurationMs = proj.durationMs,
            )
            Result.success(proj.copy(segments = evaluated, updatedAtEpochMs = System.currentTimeMillis()))
        }

    suspend fun updateAudioConfig(
        projectId: String,
        config: DubbingAudioConfig,
    ): Result<DubbingProject> = state.mutateProjectLocked(projectId) { proj ->
        val reevaluated = AnchorTimeAligner.evaluateAll(
            segments = proj.segments,
            maxSpeedCap = config.maxSpeedCap,
            totalVideoDurationMs = proj.durationMs,
        )
        Result.success(
            proj.copy(
                audioConfig = config,
                segments = reevaluated,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun saveProjectEdit(
        projectId: String,
        videoClips: List<VideoClip>,
        mediaSources: List<MediaSource>? = null,
        segments: List<DubSegment>? = null,
        importedSegments: List<DubSegment>? = null,
        canvas: CanvasSpec? = null,
        overlays: List<OverlayItem>? = null,
        musicTracks: List<AudioOverlayTrack>? = null,
        exportConfig: VideoExportConfig? = null,
        tracks: List<com.nexo.transvideo.core.model.Track>? = null,
        markers: List<com.nexo.transvideo.core.model.TimelineMarker>? = null,
        effectClips: List<com.nexo.transvideo.core.model.EffectInstance>? = null,
        mainTrackMagnet: Boolean? = null,
        coverFrameMs: Long? = null,
        subtitleTextStyle: com.nexo.transvideo.core.model.TextStyleSpec? = null,
        audioConfig: DubbingAudioConfig? = null,
        speakerProfiles: List<com.nexo.transvideo.core.model.SpeakerVoiceProfile>? = null,
        glossary: List<com.nexo.transvideo.core.model.DubbingGlossaryEntry>? = null,
    ): Result<DubbingProject> = state.mutateProjectLocked(projectId) { proj ->
        val totalMs = TimelineMapper.totalDurationMs(videoClips, proj.durationMs)
        val baselineSources = ensureMainSource(proj.mediaSources, proj)
        val nextSources = if (mediaSources != null) ensureMainSource(mediaSources, proj) else baselineSources
        val rawSegments = segments ?: proj.segments
        val rawImported = importedSegments ?: proj.importedSegments
        val resolvedAudioConfig = audioConfig ?: proj.audioConfig
        val clipsOrAudioConfigChanged = videoClips != proj.videoClips || resolvedAudioConfig != proj.audioConfig
        val nextSegments = when {
            rawSegments.isEmpty() -> emptyList()
            segments != null || clipsOrAudioConfigChanged ->
                AnchorTimeAligner.evaluateAll(rawSegments, resolvedAudioConfig.maxSpeedCap, totalMs)
            else -> rawSegments
        }
        val nextImported = when {
            rawImported.isEmpty() -> emptyList()
            importedSegments != null || clipsOrAudioConfigChanged ->
                AnchorTimeAligner.evaluateAll(rawImported, resolvedAudioConfig.maxSpeedCap, totalMs)
            else -> rawImported
        }
        val resolvedCanvas = canvas ?: proj.canvas
        val resolvedOverlays = overlays ?: proj.overlays
        val resolvedMusicTracks = musicTracks ?: proj.musicTracks
        val resolvedExportConfig = exportConfig ?: proj.exportConfig
        val resolvedTracks = tracks ?: proj.tracks
        val resolvedMarkers = markers ?: proj.markers
        val resolvedEffectClips = effectClips ?: proj.effectClips
        val resolvedMagnet = mainTrackMagnet ?: proj.mainTrackMagnet
        val resolvedCoverFrameMs = coverFrameMs ?: proj.coverFrameMs
        val resolvedSubtitleStyle = subtitleTextStyle ?: proj.subtitleTextStyle
        val resolvedSpeakerProfiles = speakerProfiles ?: proj.speakerProfiles
        val resolvedGlossary = glossary ?: proj.glossary

        val audioTrackMuteChanged =
            resolvedTracks.filter { it.kind == com.nexo.transvideo.core.model.TrackKind.AUDIO }
                .map { it.id to it.muted } !=
                proj.tracks.filter { it.kind == com.nexo.transvideo.core.model.TrackKind.AUDIO }
                    .map { it.id to it.muted }
        val clipsAudioChanged = hasClipAudioInputsChanged(proj.videoClips, videoClips)
        val audioInputsChanged = clipsAudioChanged ||
            nextSources != baselineSources ||
            nextSegments != proj.segments ||
            nextImported != proj.importedSegments ||
            resolvedMusicTracks != proj.musicTracks ||
            audioTrackMuteChanged ||
            resolvedAudioConfig != proj.audioConfig
        val videoOutputInvalidated = audioInputsChanged ||
            videoClips != proj.videoClips ||
            resolvedCanvas != proj.canvas ||
            resolvedOverlays != proj.overlays ||
            resolvedEffectClips != proj.effectClips ||
            resolvedTracks != proj.tracks ||
            resolvedSubtitleStyle != proj.subtitleTextStyle ||
            resolvedExportConfig != proj.exportConfig ||
            totalMs != proj.durationMs

        invalidateDerivedMediaArtifacts(
            projectId = projectId,
            outputVideoPath = proj.outputVideoPath.takeIf { videoOutputInvalidated },
            invalidateAudioMix = audioInputsChanged,
        )
        val nextStage = if (!videoOutputInvalidated) {
            proj.stage
        } else if (nextSegments.isNotEmpty()) {
            ProjectStage.REVIEW_READY
        } else {
            ProjectStage.CREATED
        }
        Result.success(
            proj.copy(
                videoClips = videoClips,
                mediaSources = nextSources,
                segments = nextSegments,
                importedSegments = nextImported,
                canvas = resolvedCanvas,
                overlays = resolvedOverlays,
                musicTracks = resolvedMusicTracks,
                exportConfig = resolvedExportConfig,
                tracks = resolvedTracks,
                markers = resolvedMarkers,
                effectClips = resolvedEffectClips,
                mainTrackMagnet = resolvedMagnet,
                coverFrameMs = resolvedCoverFrameMs,
                subtitleTextStyle = resolvedSubtitleStyle,
                audioConfig = resolvedAudioConfig,
                speakerProfiles = resolvedSpeakerProfiles,
                glossary = resolvedGlossary,
                durationMs = totalMs,
                stage = nextStage,
                outputVideoPath = if (videoOutputInvalidated) null else proj.outputVideoPath,
                editRevision = proj.editRevision + 1,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun restoreEditSnapshot(
        projectId: String,
        snapshot: ProjectEditSnapshot,
    ): Result<DubbingProject> = saveProjectEdit(
        projectId = projectId,
        videoClips = snapshot.videoClips,
        mediaSources = snapshot.mediaSources,
        segments = snapshot.segments,
        importedSegments = snapshot.importedSegments,
        canvas = snapshot.canvas,
        overlays = snapshot.overlays,
        musicTracks = snapshot.musicTracks,
        exportConfig = snapshot.exportConfig,
        tracks = snapshot.tracks,
        markers = snapshot.markers,
        effectClips = snapshot.effectClips,
        mainTrackMagnet = snapshot.mainTrackMagnet,
        coverFrameMs = snapshot.coverFrameMs,
        subtitleTextStyle = snapshot.subtitleTextStyle,
        audioConfig = snapshot.audioConfig,
        speakerProfiles = snapshot.speakerProfiles,
        glossary = snapshot.glossary,
    )

    suspend fun detectMusicBeatMarkers(
        projectId: String,
        trackId: String,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        val proj = state.findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
        val track = proj.musicTracks.firstOrNull { it.id == trackId }
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy track nhạc."))
        val analyzeMaxMs = (if (track.durationMs > 0L) track.durationMs else proj.durationMs)
            .coerceIn(1_000L, 180_000L)
        val samples = mediaProcessor.decodeAudioTo16kMonoSamples(
            audioUriString = track.uriString,
            maxDurationMs = analyzeMaxMs,
        ).getOrElse { return@withContext Result.failure(it) }

        val detectedLocalMs = BeatDetector.detectBeatMarkersMs(samples).take(120)
        if (detectedLocalMs.isEmpty()) {
            return@withContext Result.success(proj)
        }
        val beatPrefix = "beat_${track.id.take(4)}_"
        state.mutateProjectLocked(projectId) { latest ->
            val projectLimitMs = latest.durationMs.coerceAtLeast(analyzeMaxMs)
            var mergedMarkers = latest.markers.filterNot { it.id.startsWith(beatPrefix) }
            detectedLocalMs.forEachIndexed { idx, localMs ->
                val timelineMs = track.startMs + localMs
                if (timelineMs in 0L..projectLimitMs &&
                    mergedMarkers.none { abs(it.tMs - timelineMs) < 50L }
                ) {
                    mergedMarkers = EditOps.addMarker(
                        markers = mergedMarkers,
                        marker = TimelineMarker(
                            id = "$beatPrefix$idx",
                            tMs = timelineMs,
                            label = "♪",
                            colorArgb = 0xFF4DD0E1.toInt(),
                        ),
                    )
                }
            }
            Result.success(
                latest.copy(
                    markers = mergedMarkers,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
            )
        }
    }

    suspend fun addMediaSourceAndClip(
        projectId: String,
        videoUriString: String,
        displayName: String,
        insertAtTimelineMs: Long?,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        val meta = mediaProcessor.readVideoMetadata(videoUriString).getOrElse {
            return@withContext Result.failure(it)
        }
        if (meta.durationMs <= 0L) {
            return@withContext Result.failure(IllegalArgumentException("Không đọc được thời lượng clip."))
        }
        val sourceId = "src_${UUID.randomUUID().toString().take(8)}"
        val clipId = "clip_${UUID.randomUUID().toString().take(8)}"
        val originId = "orig_${UUID.randomUUID().toString().take(8)}"
        val clipDurationMs = if (meta.isImage) {
            meta.durationMs.coerceAtLeast(VideoClip.DEFAULT_IMAGE_DURATION_MS)
        } else {
            meta.durationMs
        }
        val newSource = MediaSource(
            id = sourceId,
            uriString = videoUriString,
            displayName = displayName.ifBlank { "Clip_${sourceId.takeLast(4)}" },
            durationMs = clipDurationMs,
            width = meta.width,
            height = meta.height,
            hasAudio = if (meta.isImage) false else meta.hasAudioTrack,
            kind = if (meta.isImage) MediaSourceKind.IMAGE else MediaSourceKind.VIDEO,
            mimeType = if (meta.isImage) meta.mimeType.ifBlank { "image/jpeg" } else meta.mimeType.ifBlank { "video/mp4" },
        )
        val newClip = VideoClip(
            id = clipId,
            originId = originId,
            sourceId = sourceId,
            srcStartMs = 0L,
            srcEndMs = clipDurationMs,
            volume = if (meta.isImage) 0f else 1f,
        )
        state.mutateProjectLocked(projectId) { proj ->
            val baseClips = proj.videoClips.ifEmpty {
                listOf(
                    VideoClip(
                        id = "main_1",
                        originId = "orig_main_1",
                        sourceId = MAIN_SOURCE_ID,
                        srcStartMs = 0L,
                        srcEndMs = proj.durationMs.coerceAtLeast(VideoClip.MIN_CLIP_DURATION_MS),
                    )
                )
            }
            val insertIndex = if (insertAtTimelineMs != null) {
                val pos = TimelineMapper.timelineToSource(baseClips, insertAtTimelineMs)
                (pos.clipIndex + 1).coerceIn(0, baseClips.size)
            } else {
                baseClips.size
            }
            val result = EditOps.addClip(
                clips = baseClips,
                segments = proj.segments,
                importedSegments = proj.importedSegments,
                newClip = newClip,
                insertAtIndex = insertIndex,
            )
            val nextSources = ensureMainSource(proj.mediaSources, proj) + newSource
            val totalMs = TimelineMapper.totalDurationMs(result.clips, proj.durationMs)
            invalidateDerivedMediaArtifacts(
                projectId = projectId,
                outputVideoPath = proj.outputVideoPath,
                invalidateAudioMix = true,
            )
            val nextSegments = if (result.segments.isNotEmpty()) {
                AnchorTimeAligner.evaluateAll(result.segments, proj.audioConfig.maxSpeedCap, totalMs)
            } else emptyList()
            val nextImported = if (result.importedSegments.isNotEmpty()) {
                AnchorTimeAligner.evaluateAll(result.importedSegments, proj.audioConfig.maxSpeedCap, totalMs)
            } else emptyList()
            val nextStage = if (nextSegments.isNotEmpty()) ProjectStage.REVIEW_READY else ProjectStage.CREATED
            Result.success(
                proj.copy(
                    videoClips = result.clips,
                    mediaSources = nextSources,
                    segments = nextSegments,
                    importedSegments = nextImported,
                    durationMs = totalMs,
                    stage = nextStage,
                    outputVideoPath = null,
                    editRevision = proj.editRevision + 1,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
            )
        }
    }

    suspend fun addMediaOverlay(
        projectId: String,
        mediaUriString: String,
        displayName: String,
        startMs: Long,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        val meta = mediaProcessor.readVideoMetadata(mediaUriString).getOrElse {
            return@withContext Result.failure(it)
        }
        val sourceId = "src_${UUID.randomUUID().toString().take(8)}"
        val overlayId = "ov_${UUID.randomUUID().toString().take(8)}"
        val rawDur = if (meta.isImage) {
            VideoClip.DEFAULT_IMAGE_DURATION_MS
        } else {
            meta.durationMs.coerceAtLeast(VideoClip.MIN_CLIP_DURATION_MS)
        }
        if (!meta.isImage && meta.durationMs <= 0L) {
            return@withContext Result.failure(IllegalArgumentException("Không đọc được thời lượng video phủ."))
        }
        var localImagePath: String? = null
        if (meta.isImage) {
            val overlaysDir = File(storage.projectDir(projectId), "overlays").apply { mkdirs() }
            val dst = File(overlaysDir, "img_${sourceId}.bin")
            val copied = runCatching {
                val uri = Uri.parse(mediaUriString)
                val input = if (uri.scheme.equals("content", ignoreCase = true) || uri.scheme.equals("file", ignoreCase = true)) {
                    context?.contentResolver?.openInputStream(uri)
                } else {
                    File(mediaUriString).takeIf { it.isFile }?.inputStream()
                }
                input?.use { ins -> dst.outputStream().use { outs -> ins.copyTo(outs) } }
                dst.isFile && dst.length() > 0L
            }.getOrDefault(false)
            localImagePath = if (copied) dst.absolutePath else mediaUriString
        }
        val newSource = MediaSource(
            id = sourceId,
            uriString = if (meta.isImage && localImagePath != null && File(localImagePath).isFile) {
                Uri.fromFile(File(localImagePath)).toString()
            } else {
                mediaUriString
            },
            displayName = displayName.ifBlank { if (meta.isImage) "Ảnh_${sourceId.takeLast(4)}" else "PIP_${sourceId.takeLast(4)}" },
            durationMs = rawDur,
            width = meta.width,
            height = meta.height,
            hasAudio = if (meta.isImage) false else meta.hasAudioTrack,
            kind = if (meta.isImage) MediaSourceKind.IMAGE else MediaSourceKind.VIDEO,
            mimeType = if (meta.isImage) meta.mimeType.ifBlank { "image/jpeg" } else meta.mimeType.ifBlank { "video/mp4" },
        )
        state.mutateProjectLocked(projectId) { proj ->
            val totalMs = TimelineMapper.totalDurationMs(proj.videoClips, proj.durationMs).coerceAtLeast(3_000L)
            val safeStart = startMs.coerceIn(0L, (totalMs - 200L).coerceAtLeast(0L))
            val safeEnd = (safeStart + rawDur).coerceAtMost(totalMs).coerceAtLeast(safeStart + 200L)
            val nextZ = (proj.overlays.maxOfOrNull { it.zIndex } ?: -1) + 1
            val item = OverlayItem(
                id = overlayId,
                kind = if (meta.isImage) OverlayKind.BITMAP else OverlayKind.PIP_VIDEO,
                text = newSource.displayName,
                imagePath = localImagePath,
                sourceId = sourceId,
                srcStartMs = 0L,
                srcEndMs = rawDur,
                startMs = safeStart,
                endMs = safeEnd,
                x = 0.5f,
                y = 0.5f,
                scale = 0.5f,
                opacity = 1f,
                speed = 1f,
                volume = if (meta.isImage) 0f else 1f,
                muted = meta.isImage,
                zIndex = nextZ,
            )
            val nextSources = ensureMainSource(proj.mediaSources, proj) + newSource
            val nextOverlays = EditOps.addOverlay(proj.overlays, item)
            invalidateDerivedMediaArtifacts(
                projectId = projectId,
                outputVideoPath = proj.outputVideoPath,
                invalidateAudioMix = !meta.isImage && meta.hasAudioTrack,
            )
            Result.success(
                proj.copy(
                    mediaSources = nextSources,
                    overlays = nextOverlays,
                    outputVideoPath = null,
                    editRevision = proj.editRevision + 1,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
            )
        }
    }

    suspend fun exportEditedVideoOnly(projectId: String): Result<DubbingProject> =
        state.launchOrAwaitPipeline(projectId, PipelineJobPhase.VIDEO_EXPORT) {
            state.clearCancelled(projectId)
            val gateway = videoEditGateway
                ?: return@launchOrAwaitPipeline Result.failure(UnsupportedOperationException("Chưa cấu hình VideoEditGateway."))
            val proj = state.findProject(projectId)
                ?: return@launchOrAwaitPipeline Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
            val workDir = storage.projectDir(projectId).apply { mkdirs() }
            val ext = if (proj.exportConfig.container == ExportContainer.MOV) "mov" else "mp4"
            val outputMp4 = File(workDir, "NexoTransV_${proj.id}.$ext")
            val startedAt = System.currentTimeMillis()
            state.notifyStarted(projectId, proj.title, "Đang xuất video đã dựng")
            state.updateProgress(
                projectId,
                PipelineProgress(
                    phase = PipelinePhase.AUDIO_MIX_REMUX,
                    completedItems = 0,
                    totalItems = 1,
                    fraction = 0.05f,
                    backendLabel = "VideoEdit",
                    message = "Đang xuất video đã dựng...",
                    currentSourceSnippet = proj.title,
                    currentTargetSnippet = "Chuẩn bị ghép clip...",
                    startedAtEpochMs = startedAt,
                ),
            )
            try {
                // B03: rebuild dubbed mix from synthesized per-segment WAVs onto current timeline
                // so editing the timeline never silently strips dubbed voices on "Xuất video".
                val synthesizedPlacements = TimelineDubMixHelper.collectSynthesizedPlacements(proj)
                val audioWavOverridePath: String? = if (synthesizedPlacements.isNotEmpty()) {
                    val origMixWav = File(workDir, "audio/original_mix.wav")
                    if (!origMixWav.exists() && !TimelineDubMixHelper.hasTimelineAudioEdits(proj)) {
                        val audioDir = File(workDir, "audio").apply { mkdirs() }
                        mediaProcessor.extractAudio(
                            proj.resolveSourceUri() ?: proj.sourceUriString,
                            audioDir.absolutePath,
                        )
                    }
                    val mixRes = TimelineDubMixHelper.mixTimelineWithDub(
                        project = proj,
                        workDir = workDir,
                        origMixWav = origMixWav,
                        placements = synthesizedPlacements,
                        mediaProcessor = mediaProcessor,
                        videoEditGateway = videoEditGateway,
                    )
                    mixRes.getOrElse { err ->
                        if (state.isCancelled(projectId)) {
                            return@launchOrAwaitPipeline state.markVideoExportCancelled(projectId, proj)
                        }
                        state.clearProgress(projectId)
                        state.notifyFailed(projectId, proj.title, err.message ?: "Lỗi trộn âm thanh")
                        return@launchOrAwaitPipeline Result.failure(err)
                    }.mixedWavFile.absolutePath
                } else {
                    listOf(
                        File(workDir, "dubbed_mix.wav"),
                        File(workDir, "audio/dubbed_mix.wav"),
                    ).firstOrNull { it.isFile && it.length() > 44L }?.absolutePath
                }
                if (state.isCancelled(projectId)) {
                    return@launchOrAwaitPipeline state.markVideoExportCancelled(projectId, proj)
                }
                val rawPlan = EditPlanBuilder.build(
                    project = proj,
                    outputMp4Path = outputMp4.absolutePath,
                    audioWavOverridePath = audioWavOverridePath,
                )
                val plan = OverlayBitmapRasterizer.materializePlanOverlays(
                    plan = rawPlan,
                    overlaysDir = File(workDir, "overlays"),
                    revision = proj.editRevision,
                )
                val res = gateway.renderVideo(plan) { frac, stage ->
                    state.updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.AUDIO_MIX_REMUX,
                            completedItems = 0,
                            totalItems = 1,
                            fraction = frac.coerceIn(0f, 1f),
                            backendLabel = "VideoEdit",
                            message = "Đang xuất video đã dựng...",
                            currentSourceSnippet = proj.title,
                            currentTargetSnippet = stage.ifBlank { "${(frac * 100f).toInt()}%" },
                            startedAtEpochMs = startedAt,
                        ),
                    )
                }.getOrElse { err ->
                    if (state.isCancelled(projectId)) {
                        return@launchOrAwaitPipeline state.markVideoExportCancelled(projectId, proj)
                    }
                    state.clearProgress(projectId)
                    state.notifyFailed(projectId, proj.title, err.message ?: "Lỗi xuất video")
                    return@launchOrAwaitPipeline Result.failure(err)
                }
                if (state.isCancelled(projectId)) {
                    return@launchOrAwaitPipeline state.markVideoExportCancelled(projectId, proj)
                }
                val saved = state.mutateProjectLocked(projectId) { latest ->
                    val nextStage = if (latest.segments.isEmpty()) ProjectStage.COMPLETED else latest.stage
                    Result.success(
                        latest.copy(
                            outputVideoPath = res.outputMp4Path,
                            durationMs = res.durationMs.takeIf { it > 0L } ?: latest.durationMs,
                            stage = nextStage,
                            lastError = null,
                            updatedAtEpochMs = System.currentTimeMillis(),
                        )
                    )
                }
                state.clearProgress(projectId)
                saved.onSuccess { updated ->
                    state.notifySucceeded(projectId, updated.title, "Xuất video thành công!")
                }.onFailure { err ->
                    state.notifyFailed(projectId, proj.title, err.message ?: "Lỗi lưu dự án sau xuất")
                }
                saved
            } catch (ce: CancellationException) {
                state.markVideoExportCancelled(projectId, proj)
                throw ce
            } catch (t: Throwable) {
                if (state.isCancelled(projectId)) {
                    return@launchOrAwaitPipeline state.markVideoExportCancelled(projectId, proj)
                }
                state.clearProgress(projectId)
                state.notifyFailed(projectId, proj.title, t.message ?: "Lỗi xuất video")
                Result.failure(t)
            }
        }

    suspend fun extractClipAudio(
        projectId: String,
        clipId: String,
        linkToClip: Boolean = true,
    ): Result<DubbingProject> = phase1Ops.extractClipAudio(projectId, clipId, linkToClip)

    suspend fun exportEditedAudioOnly(projectId: String): Result<String> =
        phase1Ops.exportEditedAudioOnly(projectId)

    suspend fun setCoverFrame(projectId: String, frameMs: Long): Result<DubbingProject> =
        phase1Ops.setCoverFrame(projectId, frameMs)

    private fun ensureMainSource(sources: List<MediaSource>, proj: DubbingProject): List<MediaSource> {
        if (sources.any { it.id == MAIN_SOURCE_ID }) return sources
        if (proj.sourceUriString.isBlank()) return sources
        val main = MediaSource(
            id = MAIN_SOURCE_ID,
            uriString = proj.sourceUriString,
            displayName = proj.title,
            durationMs = proj.durationMs,
            width = proj.width,
            height = proj.height,
            hasAudio = true,
        )
        return listOf(main) + sources
    }

    private fun hasClipAudioInputsChanged(oldClips: List<VideoClip>, newClips: List<VideoClip>): Boolean {
        if (oldClips.size != newClips.size) return true
        for (i in oldClips.indices) {
            val a = oldClips[i]
            val b = newClips[i]
            if (a.id != b.id ||
                a.sourceId != b.sourceId ||
                a.srcStartMs != b.srcStartMs ||
                a.srcEndMs != b.srcEndMs ||
                a.speed != b.speed ||
                a.volume != b.volume ||
                a.fadeInMs != b.fadeInMs ||
                a.fadeOutMs != b.fadeOutMs ||
                a.freezeFrame != b.freezeFrame ||
                a.freezeHoldMs != b.freezeHoldMs ||
                a.speedCurve != b.speedCurve ||
                a.reversed != b.reversed ||
                a.volumeKeyframes != b.volumeKeyframes ||
                a.transitionIn != b.transitionIn
            ) {
                return true
            }
        }
        return false
    }

    private fun invalidateDerivedMediaArtifacts(
        projectId: String,
        outputVideoPath: String?,
        invalidateAudioMix: Boolean,
    ) {
        val workDir = storage.projectDir(projectId)
        // Never delete separated vocal/accompaniment stems (stems/*) on timeline edits.
        if (invalidateAudioMix) {
            val stalePaths = listOf(
                File(workDir, "audio/timeline_mix.wav"),
                File(workDir, "audio/dubbed_mix.wav"),
                File(workDir, "dubbed_mix.wav"),
                File(workDir, "dubbed_mix.sig"),
            )
            stalePaths.forEach { file ->
                runCatching { if (file.exists()) file.delete() }
            }
        }
        outputVideoPath?.let { path ->
            runCatching {
                val f = File(path)
                if (f.exists()) f.delete()
            }
        }
    }
}
