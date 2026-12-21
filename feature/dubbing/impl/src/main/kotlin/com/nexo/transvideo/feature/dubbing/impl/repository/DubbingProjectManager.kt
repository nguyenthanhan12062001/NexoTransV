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
import com.nexo.transvideo.core.model.OverlayItem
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
        val nextSources = ensureMainSource(mediaSources ?: proj.mediaSources, proj)
        val rawSegments = segments ?: proj.segments
        val rawImported = importedSegments ?: proj.importedSegments
        val nextSegments = if (rawSegments.isNotEmpty()) {
            AnchorTimeAligner.evaluateAll(rawSegments, proj.audioConfig.maxSpeedCap, totalMs)
        } else {
            emptyList()
        }
        val nextImported = if (rawImported.isNotEmpty()) {
            AnchorTimeAligner.evaluateAll(rawImported, proj.audioConfig.maxSpeedCap, totalMs)
        } else {
            emptyList()
        }
        invalidateDerivedMediaArtifacts(projectId, proj.outputVideoPath)
        val nextStage = if (nextSegments.isNotEmpty()) ProjectStage.REVIEW_READY else ProjectStage.CREATED
        Result.success(
            proj.copy(
                videoClips = videoClips,
                mediaSources = nextSources,
                segments = nextSegments,
                importedSegments = nextImported,
                canvas = canvas ?: proj.canvas,
                overlays = overlays ?: proj.overlays,
                musicTracks = musicTracks ?: proj.musicTracks,
                exportConfig = exportConfig ?: proj.exportConfig,
                tracks = tracks ?: proj.tracks,
                markers = markers ?: proj.markers,
                effectClips = effectClips ?: proj.effectClips,
                mainTrackMagnet = mainTrackMagnet ?: proj.mainTrackMagnet,
                coverFrameMs = coverFrameMs ?: proj.coverFrameMs,
                subtitleTextStyle = subtitleTextStyle ?: proj.subtitleTextStyle,
                audioConfig = audioConfig ?: proj.audioConfig,
                speakerProfiles = speakerProfiles ?: proj.speakerProfiles,
                glossary = glossary ?: proj.glossary,
                durationMs = totalMs,
                stage = nextStage,
                outputVideoPath = null,
                vocalsStemPath = null,
                accompanimentStemPath = null,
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
        val newSource = MediaSource(
            id = sourceId,
            uriString = videoUriString,
            displayName = displayName.ifBlank { "Clip_${sourceId.takeLast(4)}" },
            durationMs = meta.durationMs,
            width = meta.width,
            height = meta.height,
            hasAudio = meta.hasAudioTrack,
        )
        val newClip = VideoClip(
            id = clipId,
            originId = originId,
            sourceId = sourceId,
            srcStartMs = 0L,
            srcEndMs = meta.durationMs,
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
            invalidateDerivedMediaArtifacts(projectId, proj.outputVideoPath)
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
                    vocalsStemPath = null,
                    accompanimentStemPath = null,
                    editRevision = proj.editRevision + 1,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
            )
        }
    }

    suspend fun exportEditedVideoOnly(projectId: String): Result<DubbingProject> =
        withContext(dispatchers.io) {
            val gateway = videoEditGateway
                ?: return@withContext Result.failure(UnsupportedOperationException("Chưa cấu hình VideoEditGateway."))
            val proj = state.findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
            val workDir = storage.projectDir(projectId).apply { mkdirs() }
            val ext = if (proj.exportConfig.container == ExportContainer.MOV) "mov" else "mp4"
            val outputMp4 = File(workDir, "NexoTransV_${proj.id}.$ext")
            // Preserve the dubbed mix track when present so exporting never strips dubbed audio.
            val dubbedMixWav = listOf(
                File(workDir, "dubbed_mix.wav"),
                File(workDir, "audio/dubbed_mix.wav"),
            ).firstOrNull { it.isFile && it.length() > 44L }
            val rawPlan = EditPlanBuilder.build(
                project = proj,
                outputMp4Path = outputMp4.absolutePath,
                audioWavOverridePath = dubbedMixWav?.absolutePath,
            )
            val plan = OverlayBitmapRasterizer.materializePlanOverlays(
                plan = rawPlan,
                overlaysDir = File(workDir, "overlays"),
                revision = proj.editRevision,
            )
            val startedAt = System.currentTimeMillis()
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
                    state.clearProgress(projectId)
                    return@withContext Result.failure(err)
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
                saved
            } catch (ce: CancellationException) {
                state.clearProgress(projectId)
                throw ce
            } catch (t: Throwable) {
                state.clearProgress(projectId)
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

    private fun invalidateDerivedMediaArtifacts(projectId: String, outputVideoPath: String?) {
        val workDir = storage.projectDir(projectId)
        val stalePaths = listOf(
            File(workDir, "audio/timeline_mix.wav"),
            File(workDir, "audio/dubbed_mix.wav"),
            File(workDir, "dubbed_mix.wav"),
            File(workDir, "stems/vocals.wav"),
            File(workDir, "stems/accompaniment.wav"),
            File(workDir, "stems/vocals_16k_mono.pcm"),
        )
        stalePaths.forEach { file ->
            runCatching { if (file.exists()) file.delete() }
        }
        outputVideoPath?.let { path ->
            runCatching {
                val f = File(path)
                if (f.exists()) f.delete()
            }
        }
    }
}
