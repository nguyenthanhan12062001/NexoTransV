package com.nexo.transvideo.feature.dubbing.impl.repository

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.EditOps
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.edit.VideoEditGateway
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.feature.dubbing.impl.JsonProjectStorage
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * Handles Phase 1 video/audio workspace operations:
 * - Extracting single-clip audio via [VideoEditGateway.renderAudio] (C++ primary + Media3 fallback)
 * - Exporting timeline audio-only (.wav)
 * - Setting a custom project cover frame thumbnail from timeline timestamp
 */
internal class DubbingPhase1MediaOps(
    private val context: Context?,
    private val storage: JsonProjectStorage,
    private val mediaProcessor: MediaProcessor,
    private val dispatchers: DispatcherProvider,
    private val state: DubbingStateCoordinator,
    private val videoEditGateway: VideoEditGateway?,
) {
    suspend fun extractClipAudio(
        projectId: String,
        clipId: String,
        linkToClip: Boolean,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        val proj = state.findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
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
        val clipIndex = baseClips.indexOfFirst { it.id == clipId }
        if (clipIndex < 0) {
            return@withContext Result.failure(IllegalArgumentException("Không tìm thấy clip cần tách âm."))
        }
        val clip = baseClips[clipIndex]
        val workDir = storage.projectDir(projectId)
        val outDir = File(workDir, "extracted_audio").apply { mkdirs() }
        val outWav = File(outDir, "clip_${clip.id.take(12)}_${UUID.randomUUID().toString().take(6)}.wav")

        val gateway = videoEditGateway
        if (gateway != null) {
            val singleClipPlanRaw = EditPlanBuilder.build(
                project = proj.copy(
                    videoClips = listOf(clip.copy(volume = if (clip.volume <= 0.001f) 1f else clip.volume)),
                    overlays = emptyList(),
                    musicTracks = emptyList(),
                    effectClips = emptyList(),
                ),
                outputMp4Path = File(outDir, "tmp_extract.mp4").absolutePath,
                audioWavOverridePath = null,
            )
            val singleClipPlan = singleClipPlanRaw.copy(
                audio = singleClipPlanRaw.audio.copy(outputWavPath = outWav.absolutePath)
            )
            gateway.renderAudio(singleClipPlan).getOrElse {
                return@withContext Result.failure(it)
            }
        } else {
            val srcUri = proj.mediaSources.firstOrNull { it.id == clip.sourceId }?.uriString
                ?.takeIf { it.isNotBlank() }
                ?: proj.sourceUriString
            val extracted = mediaProcessor.extractAudio(srcUri, outDir.absolutePath).getOrElse {
                return@withContext Result.failure(it)
            }
            val srcFile = File(extracted.mixWavPath)
            if (srcFile.exists() && srcFile.absolutePath != outWav.absolutePath) {
                srcFile.copyTo(outWav, overwrite = true)
            }
        }

        val trackTitle = proj.mediaSources.firstOrNull { it.id == clip.sourceId }?.displayName
            ?.takeIf { it.isNotBlank() }
            ?: "Audio #${clipIndex + 1}"

        state.mutateProjectLocked(projectId) { latest ->
            val currentClips = latest.videoClips.ifEmpty { baseClips }
            val result = EditOps.extractAudioFromClip(
                clips = currentClips,
                musicTracks = latest.musicTracks,
                clipId = clipId,
                wavPathOrUri = outWav.absolutePath,
                linkToClip = linkToClip,
            )
            val nextTotalMs = TimelineMapper.totalDurationMs(result.clips, latest.durationMs)
            Result.success(
                latest.copy(
                    videoClips = result.clips,
                    musicTracks = result.musicTracks,
                    durationMs = nextTotalMs,
                    outputVideoPath = null,
                    editRevision = latest.editRevision + 1,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
            )
        }
    }

    suspend fun exportEditedAudioOnly(projectId: String): Result<String> = withContext(dispatchers.io) {
        val gateway = videoEditGateway
            ?: return@withContext Result.failure(UnsupportedOperationException("Chưa cấu hình VideoEditGateway."))
        val proj = state.findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
        val workDir = storage.projectDir(projectId).apply { mkdirs() }
        val outWav = File(workDir, "NexoTransV_${proj.id}.wav")
        val dubbedMixWav = listOf(
            File(workDir, "dubbed_mix.wav"),
            File(workDir, "audio/dubbed_mix.wav"),
        ).firstOrNull { it.isFile && it.length() > 44L }

        val rawPlan = EditPlanBuilder.build(
            project = proj,
            outputMp4Path = File(workDir, "NexoTransV_${proj.id}_tmp.mp4").absolutePath,
            audioWavOverridePath = dubbedMixWav?.absolutePath,
        )
        val plan = rawPlan.copy(
            audio = rawPlan.audio.copy(outputWavPath = outWav.absolutePath)
        )
        val startedAt = System.currentTimeMillis()
        state.updateProgress(
            projectId,
            PipelineProgress(
                phase = PipelinePhase.AUDIO_MIX_REMUX,
                completedItems = 0,
                totalItems = 1,
                fraction = 0.05f,
                backendLabel = "AudioMix",
                message = "Đang xuất âm thanh (.wav)...",
                currentSourceSnippet = proj.title,
                currentTargetSnippet = "Đang trộn track...",
                startedAtEpochMs = startedAt,
            ),
        )
        try {
            val res = gateway.renderAudio(plan) { frac, stage ->
                state.updateProgress(
                    projectId,
                    PipelineProgress(
                        phase = PipelinePhase.AUDIO_MIX_REMUX,
                        completedItems = 0,
                        totalItems = 1,
                        fraction = frac.coerceIn(0f, 1f),
                        backendLabel = "AudioMix",
                        message = "Đang xuất âm thanh (.wav)...",
                        currentSourceSnippet = proj.title,
                        currentTargetSnippet = stage.ifBlank { "${(frac * 100f).toInt()}%" },
                        startedAtEpochMs = startedAt,
                    ),
                )
            }.getOrElse { err ->
                state.clearProgress(projectId)
                return@withContext Result.failure(err)
            }
            val renderedFile = File(res.outputWavPath)
            val savedPath = if (renderedFile.exists()) {
                exportWavToDevice(renderedFile, "NexoTransV_${proj.title.ifBlank { proj.id }}.wav")
            } else {
                res.outputWavPath
            }
            state.clearProgress(projectId)
            Result.success(savedPath)
        } catch (ce: CancellationException) {
            state.clearProgress(projectId)
            throw ce
        } catch (t: Throwable) {
            state.clearProgress(projectId)
            Result.failure(t)
        }
    }

    suspend fun setCoverFrame(
        projectId: String,
        frameMs: Long,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        val proj = state.findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
        val safeTimelineMs = frameMs.coerceIn(0L, proj.durationMs.coerceAtLeast(0L))
        val pos = TimelineMapper.timelineToSource(proj.videoClips, safeTimelineMs)
        val sourceUri = proj.mediaSources.firstOrNull { it.id == pos.sourceId }?.uriString
            ?.takeIf { it.isNotBlank() }
            ?: proj.sourceUriString
        if (sourceUri.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Thiếu nguồn video để lấy ảnh bìa."))
        }
        val workDir = storage.projectDir(projectId).apply { mkdirs() }
        val coverOut = File(workDir, "cover.jpg")
        val extractedPath = mediaProcessor.extractThumbnail(
            videoUriString = sourceUri,
            timeMs = pos.srcMs,
            outputJpegPath = coverOut.absolutePath,
            targetHeightPx = 360,
        ).getOrElse { err ->
            return@withContext Result.failure(err)
        }
        state.mutateProjectLocked(projectId) { latest ->
            Result.success(
                latest.copy(
                    coverFrameMs = safeTimelineMs,
                    coverImagePath = extractedPath,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
            )
        }
    }

    private fun exportWavToDevice(srcWav: File, displayName: String): String {
        val appContext = context ?: return srcWav.absolutePath
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let { if (it.endsWith(".wav", ignoreCase = true)) it else "$it.wav" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/NexoTransV")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = appContext.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(srcWav).use { input -> input.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    return uri.toString()
                }
            }
        }
        val fallbackDir = File(appContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: appContext.filesDir, "NexoTransV")
            .apply { mkdirs() }
        val dst = File(fallbackDir, safeName)
        srcWav.copyTo(dst, overwrite = true)
        return dst.absolutePath
    }
}
