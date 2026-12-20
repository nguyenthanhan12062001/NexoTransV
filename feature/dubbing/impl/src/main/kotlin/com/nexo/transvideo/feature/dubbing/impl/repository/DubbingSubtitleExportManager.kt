package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.SrtCodec
import com.nexo.transvideo.core.common.SrtExporter
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SubtitleLane
import com.nexo.transvideo.feature.dubbing.impl.JsonProjectStorage
import kotlinx.coroutines.withContext
import java.io.File

internal class DubbingSubtitleExportManager(
    private val storage: JsonProjectStorage,
    private val mediaProcessor: MediaProcessor,
    private val dispatchers: DispatcherProvider,
    private val state: DubbingStateCoordinator,
) {
    suspend fun exportToGallery(projectId: String): Result<String> =
        withContext(dispatchers.io) {
            val proj = state.findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
            val mp4 = proj.outputVideoPath
                ?: return@withContext Result.failure(IllegalStateException("Video chưa được xuất."))
            val videoRes = mediaProcessor.exportVideoToGallery(mp4, "${proj.title}_vi")
            if (videoRes.isSuccess && proj.audioConfig.exportSrt && proj.segments.isNotEmpty()) {
                val srtFile = File(storage.projectDir(projectId), "NexoTransV_${proj.id}.srt")
                runCatching {
                    srtFile.writeText(
                        SrtExporter.toSrt(proj.segments, proj.audioConfig.exportSrtBilingual),
                        Charsets.UTF_8,
                    )
                    mediaProcessor.exportSrtToGallery(srtFile.absolutePath, "${proj.title}_vi")
                }
            }
            videoRes
        }

    suspend fun exportSrtToDevice(
        projectId: String,
        bilingual: Boolean?,
    ): Result<String> = withContext(dispatchers.io) {
        val proj = state.findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
        val segmentsToExport = proj.segments.ifEmpty { proj.importedSegments }
        if (segmentsToExport.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Dự án chưa có câu phụ đề để xuất."))
        }
        val includeBilingual = bilingual ?: proj.audioConfig.exportSrtBilingual
        val srtFile = File(storage.projectDir(projectId), "NexoTransV_${proj.id}.srt")
        srtFile.parentFile?.mkdirs()
        runCatching {
            srtFile.writeText(SrtExporter.toSrt(segmentsToExport, includeBilingual), Charsets.UTF_8)
        }.getOrElse { return@withContext Result.failure(it) }
        mediaProcessor.exportSrtToGallery(srtFile.absolutePath, "${proj.title}_vi")
    }

    suspend fun exportSourceSrtToDevice(
        projectId: String,
    ): Result<String> = withContext(dispatchers.io) {
        val proj = state.findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
        val sourceSegments = proj.segments
        if (sourceSegments.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Dự án chưa có phụ đề gốc để xuất."))
        }
        val srtContent = SrtExporter.toSourceSrt(sourceSegments)
        if (srtContent.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Phụ đề gốc đang trống."))
        }
        val srtFile = File(storage.projectDir(projectId), "NexoTransV_${proj.id}_source.srt")
        srtFile.parentFile?.mkdirs()
        runCatching {
            srtFile.writeText(srtContent, Charsets.UTF_8)
        }.getOrElse { return@withContext Result.failure(it) }
        mediaProcessor.exportSrtToGallery(srtFile.absolutePath, "${proj.title}_source")
    }

    suspend fun importSubtitlesFromSrt(
        projectId: String,
        srtContent: String,
    ): Result<DubbingProject> = state.mutateProjectLocked(projectId) { proj ->
        val parsed = SrtCodec.parseSrt(srtContent, projectId = proj.id)
        if (parsed.isEmpty()) {
            return@mutateProjectLocked Result.failure(
                IllegalArgumentException("Tệp SRT không chứa dòng phụ đề có mốc thời gian hợp lệ.")
            )
        }
        val evaluated = AnchorTimeAligner.evaluateAll(
            segments = parsed,
            maxSpeedCap = proj.audioConfig.maxSpeedCap,
            totalVideoDurationMs = proj.durationMs,
        )
        val nextStage = if (proj.stage == ProjectStage.CREATED) ProjectStage.SUBTITLES_READY else proj.stage
        Result.success(
            proj.copy(
                stage = nextStage,
                importedSegments = evaluated,
                lastError = null,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun clearSubtitleLane(
        projectId: String,
        lane: SubtitleLane,
    ): Result<DubbingProject> = state.mutateProjectLocked(projectId) { proj ->
        val updated = when (lane) {
            SubtitleLane.ORIGINAL -> proj.copy(
                segments = emptyList(),
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            SubtitleLane.IMPORTED -> proj.copy(
                importedSegments = emptyList(),
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        }
        Result.success(updated)
    }

    suspend fun commitPrimarySubtitleLane(
        projectId: String,
    ): Result<DubbingProject> = state.mutateProjectLocked(projectId) { proj ->
        when {
            proj.importedSegments.isNotEmpty() -> {
                val promoted = state.promoteImportedToPrimary(proj)
                val nextStage = if (proj.stage == ProjectStage.COMPLETED) {
                    ProjectStage.COMPLETED
                } else {
                    ProjectStage.REVIEW_READY
                }
                Result.success(
                    promoted.copy(
                        stage = nextStage,
                        lastError = null,
                        updatedAtEpochMs = System.currentTimeMillis(),
                    )
                )
            }
            proj.segments.isNotEmpty() -> {
                val nextStage = when (proj.stage) {
                    ProjectStage.CREATED, ProjectStage.SUBTITLES_READY -> ProjectStage.REVIEW_READY
                    else -> proj.stage
                }
                Result.success(
                    proj.copy(
                        stage = nextStage,
                        lastError = null,
                        updatedAtEpochMs = System.currentTimeMillis(),
                    )
                )
            }
            else -> Result.failure(IllegalStateException("Chưa có dòng phụ đề nào để tiếp tục."))
        }
    }
}
