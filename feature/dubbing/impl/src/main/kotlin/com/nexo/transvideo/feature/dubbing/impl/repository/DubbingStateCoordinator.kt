package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.edit.VideoEditGateway
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.feature.dubbing.api.PipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.impl.JsonProjectStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

internal enum class PipelineJobPhase { PHASE1, PHASE2, VIDEO_EXPORT }

private data class ActivePipelineJob(
    val phase: PipelineJobPhase,
    val deferred: Deferred<Result<DubbingProject>>,
)

internal class DubbingStateCoordinator(
    private val storage: JsonProjectStorage,
    private val mediaProcessor: MediaProcessor,
    private val vadAsrEngine: VadAsrEngine,
    private val translationEngine: TranslationEngine,
    private val ttsEngine: TtsEngine,
    private val dispatchers: DispatcherProvider,
    private val pipelineNotifier: PipelineLifecycleNotifier,
    private val backgroundScope: CoroutineScope,
    private val videoEditGateway: VideoEditGateway? = null,
) {
    private val _projects = MutableStateFlow<List<DubbingProject>>(emptyList())
    val projects = _projects.asStateFlow()

    private val progressMap = ConcurrentHashMap<String, MutableStateFlow<PipelineProgress?>>()
    private val waveformMap = ConcurrentHashMap<String, MutableStateFlow<List<Float>>>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val deletedIds = ConcurrentHashMap.newKeySet<String>()
    private val activeJobsLock = Any()
    private val activeJobs = ConcurrentHashMap<String, ActivePipelineJob>()
    private val projectWriteMutexes = ConcurrentHashMap<String, Mutex>()

    fun observeProject(projectId: String): Flow<DubbingProject?> =
        _projects.map { list -> list.firstOrNull { it.id == projectId } }

    fun observeProgress(projectId: String): Flow<PipelineProgress?> =
        progressFlow(projectId).asStateFlow()

    fun observeWaveform(projectId: String): Flow<List<Float>> =
        waveformFlow(projectId).asStateFlow()

    fun loadProjectsFromStorage() {
        val loaded = storage.loadAllProjects()
        _projects.value = loaded
        loaded.forEach { p ->
            waveformFlow(p.id).value = storage.loadWaveform(p.id)
        }
    }

    fun setWaveform(projectId: String, peaks: List<Float>) {
        waveformFlow(projectId).value = peaks
    }

    fun findProject(projectId: String): DubbingProject? =
        _projects.value.firstOrNull { it.id == projectId }

    fun clearCancelled(projectId: String) {
        cancelledIds.remove(projectId)
    }

    fun isCancelled(projectId: String): Boolean =
        cancelledIds.contains(projectId) || deletedIds.contains(projectId)

    fun isDeleted(projectId: String): Boolean = deletedIds.contains(projectId)

    fun upsertProject(project: DubbingProject) {
        if (isDeleted(project.id)) return
        storage.saveProject(project)
        _projects.update { list ->
            if (isDeleted(project.id)) {
                list.filterNot { it.id == project.id }
            } else {
                val filtered = list.filterNot { it.id == project.id }
                (listOf(project) + filtered).sortedByDescending { it.updatedAtEpochMs }
            }
        }
    }

    suspend fun mutateProjectLocked(
        projectId: String,
        block: (DubbingProject) -> Result<DubbingProject>,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        projectWriteMutex(projectId).withLock {
            try {
                val proj = findProject(projectId)
                    ?: return@withLock Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
                block(proj).onSuccess { updated ->
                    upsertProject(updated)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    suspend fun launchOrAwaitPipeline(
        projectId: String,
        phase: PipelineJobPhase,
        block: suspend () -> Result<DubbingProject>,
    ): Result<DubbingProject> {
        val jobToAwait: Deferred<Result<DubbingProject>> = synchronized(activeJobsLock) {
            if (deletedIds.contains(projectId)) {
                return Result.failure(IllegalStateException("Dự án đã bị xoá."))
            }
            val existing = activeJobs[projectId]
            if (existing != null && existing.deferred.isActive) {
                if (existing.phase == phase) {
                    existing.deferred
                } else {
                    val busyMsg = when (existing.phase) {
                        PipelineJobPhase.PHASE1 -> "Dự án đang chạy phân tích & dịch. Vui lòng chờ hoàn tất hoặc hủy trước khi tiếp tục."
                        PipelineJobPhase.PHASE2 -> "Dự án đang lồng tiếng & xuất video. Vui lòng chờ hoàn tất hoặc hủy trước."
                        PipelineJobPhase.VIDEO_EXPORT -> "Dự án đang xuất video đã chỉnh sửa. Vui lòng chờ hoàn tất hoặc hủy trước."
                    }
                    return Result.failure(IllegalStateException(busyMsg))
                }
            } else {
                val deferred = backgroundScope.async(dispatchers.io) {
                    block()
                }
                val entry = ActivePipelineJob(phase, deferred)
                activeJobs[projectId] = entry
                deferred.invokeOnCompletion {
                    synchronized(activeJobsLock) {
                        activeJobs.remove(projectId, entry)
                    }
                }
                deferred
            }
        }
        return jobToAwait.await()
    }

    fun updateProgress(projectId: String, progress: PipelineProgress) {
        if (isDeleted(projectId)) return
        progressFlow(projectId).value = progress
        findProject(projectId)?.let { proj ->
            pipelineNotifier.onPipelineProgress(projectId, proj.title, progress)
        }
    }

    fun clearProgress(projectId: String) {
        progressFlow(projectId).value = null
    }

    fun notifyStarted(projectId: String, title: String, stageLabel: String) {
        if (!isDeleted(projectId)) {
            pipelineNotifier.onPipelineStarted(projectId, title, stageLabel)
        }
    }

    fun notifySucceeded(projectId: String, title: String, summary: String) {
        if (!isDeleted(projectId)) {
            pipelineNotifier.onPipelineSucceeded(projectId, title, summary)
        }
    }

    fun notifyFailed(projectId: String, title: String, errorMessage: String) {
        if (!isDeleted(projectId)) {
            pipelineNotifier.onPipelineFailed(projectId, title, errorMessage)
        }
    }

    fun markVideoExportCancelled(projectId: String, current: DubbingProject): Result<DubbingProject> {
        clearProgress(projectId)
        if (isDeleted(projectId)) {
            return Result.failure(IllegalStateException("Dự án đã bị xoá."))
        }
        val latest = findProject(projectId) ?: current
        val nextStage = when {
            latest.segments.isNotEmpty() -> ProjectStage.REVIEW_READY
            !latest.outputVideoPath.isNullOrBlank() -> ProjectStage.COMPLETED
            latest.stage != ProjectStage.CANCELLED && latest.stage != ProjectStage.FAILED -> latest.stage
            else -> ProjectStage.CREATED
        }
        val updated = latest.copy(stage = nextStage, updatedAtEpochMs = System.currentTimeMillis())
        upsertProject(updated)
        pipelineNotifier.onPipelineCancelled(projectId, updated.title)
        return Result.failure(IllegalStateException("Đã hủy xuất video."))
    }

    fun markCancelled(projectId: String, current: DubbingProject): Result<DubbingProject> {
        clearProgress(projectId)
        if (isDeleted(projectId)) {
            return Result.failure(IllegalStateException("Dự án đã bị xoá."))
        }
        val nextStage = if (current.segments.isNotEmpty()) ProjectStage.REVIEW_READY else ProjectStage.CANCELLED
        val updated = current.copy(stage = nextStage, updatedAtEpochMs = System.currentTimeMillis())
        upsertProject(updated)
        pipelineNotifier.onPipelineCancelled(projectId, current.title)
        return Result.failure(IllegalStateException("Đã hủy tác vụ."))
    }

    fun failOrCancel(
        projectId: String,
        current: DubbingProject,
        error: Throwable,
    ): Result<DubbingProject> {
        if (isCancelled(projectId)) return markCancelled(projectId, current)
        val fallbackStage = if (current.segments.isNotEmpty()) ProjectStage.REVIEW_READY else ProjectStage.FAILED
        val message = error.message ?: "Lỗi xử lý"
        val updated = current.copy(
            stage = fallbackStage,
            lastError = message,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        upsertProject(updated)
        clearProgress(projectId)
        if (!isDeleted(projectId)) {
            pipelineNotifier.onPipelineFailed(projectId, current.title, message)
        }
        return Result.failure(error)
    }

    fun promoteImportedToPrimary(proj: DubbingProject): DubbingProject {
        if (proj.importedSegments.isEmpty()) return proj
        val evaluated = AnchorTimeAligner.evaluateAll(
            segments = proj.importedSegments,
            maxSpeedCap = proj.audioConfig.maxSpeedCap,
            totalVideoDurationMs = proj.durationMs,
        )
        return proj.copy(
            segments = evaluated,
            importedSegments = emptyList(),
        )
    }

    suspend fun deleteProject(projectId: String): Result<Unit> =
        withContext(dispatchers.io) {
            deletedIds.add(projectId)
            val runningJob = synchronized(activeJobsLock) { activeJobs[projectId]?.deferred }
            cancelActivePipeline(projectId)
            runningJob?.let { job ->
                runCatching { job.cancelAndJoin() }
            }
            runCatching {
                storage.deleteProject(projectId)
                _projects.update { list -> list.filterNot { it.id == projectId } }
                progressMap.remove(projectId)
                waveformMap.remove(projectId)
                synchronized(activeJobsLock) { activeJobs.remove(projectId) }
                synchronized(projectWriteMutexes) { projectWriteMutexes.remove(projectId) }
                Unit
            }
        }

    fun cancelActivePipeline(projectId: String) {
        cancelledIds.add(projectId)
        val runningJob = synchronized(activeJobsLock) { activeJobs[projectId]?.deferred }
        runningJob?.cancel()
        mediaProcessor.cancel()
        vadAsrEngine.cancel()
        translationEngine.cancel()
        ttsEngine.cancel()
        videoEditGateway?.cancel()
    }

    private fun projectWriteMutex(projectId: String): Mutex =
        synchronized(projectWriteMutexes) {
            projectWriteMutexes.getOrPut(projectId) { Mutex() }
        }

    private fun progressFlow(projectId: String): MutableStateFlow<PipelineProgress?> =
        progressMap.getOrPut(projectId) { MutableStateFlow(null) }

    private fun waveformFlow(projectId: String): MutableStateFlow<List<Float>> =
        waveformMap.getOrPut(projectId) { MutableStateFlow(emptyList()) }
}
