package com.nexo.transvideo.feature.dubbing.impl

import android.content.Context
import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.SrtExporter
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.VadAsrRequest
import com.nexo.transvideo.core.translate.TranslationBatchRequest
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.NoOpPipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.api.PipelineLifecycleNotifier
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class DefaultDubbingRepository(
    private val context: Context,
    private val storage: JsonProjectStorage,
    private val mediaProcessor: MediaProcessor,
    private val vadAsrEngine: VadAsrEngine,
    private val translationEngine: TranslationEngine,
    private val ttsEngine: TtsEngine,
    private val hardwareProbe: HardwareProbeGateway,
    private val modelCatalog: ModelCatalogRepository,
    private val dispatchers: DispatcherProvider,
    private val pipelineNotifier: PipelineLifecycleNotifier = NoOpPipelineLifecycleNotifier,
    private val backgroundScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.io),
    private val settingsRepository: SettingsRepository? = null,
) : DubbingRepository {

    companion object {
        const val MAX_VIDEO_DURATION_MS = 30L * 60L * 1000L
    }

    private val _projects = MutableStateFlow<List<DubbingProject>>(emptyList())
    override val projects = _projects.asStateFlow()

    private val progressMap = ConcurrentHashMap<String, MutableStateFlow<PipelineProgress?>>()
    private val waveformMap = ConcurrentHashMap<String, MutableStateFlow<List<Float>>>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val activeJobs = ConcurrentHashMap<String, Deferred<Result<DubbingProject>>>()

    override fun observeProject(projectId: String): Flow<DubbingProject?> =
        _projects.map { list -> list.firstOrNull { it.id == projectId } }

    override fun observeProgress(projectId: String): Flow<PipelineProgress?> =
        progressFlow(projectId).asStateFlow()

    override fun observeWaveform(projectId: String): Flow<List<Float>> =
        waveformFlow(projectId).asStateFlow()

    override suspend fun refreshProjects() = withContext(dispatchers.io) {
        val loaded = storage.loadAllProjects()
        _projects.value = loaded
        loaded.forEach { p ->
            waveformFlow(p.id).value = storage.loadWaveform(p.id)
        }
    }

    override suspend fun createProjectFromVideo(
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
        if (meta.durationMs > MAX_VIDEO_DURATION_MS) {
            return@withContext Result.failure(
                IllegalArgumentException("Video dài hơn giới hạn 30 phút (${meta.durationMs / 60_000}p).")
            )
        }
        if (!meta.hasAudioTrack) {
            return@withContext Result.failure(IllegalArgumentException("Video này không có âm thanh gốc để dịch."))
        }

        val defaultAudio = settingsRepository?.settings?.value?.defaultAudioConfig ?: DubbingAudioConfig()
        val project = DubbingProject(
            id = UUID.randomUUID().toString().take(12),
            title = title.ifBlank { "Video_${System.currentTimeMillis() % 10000}" },
            sourceUriString = videoUriString,
            sourceLanguage = sourceLanguage,
            durationMs = meta.durationMs,
            width = meta.width,
            height = meta.height,
            stage = ProjectStage.CREATED,
            audioConfig = defaultAudio,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        upsertProject(project)
        Result.success(project)
    }

    override suspend fun runPhase1AnalyzeAndTranslate(projectId: String): Result<DubbingProject> {
        activeJobs[projectId]?.let { existing ->
            if (existing.isActive) return existing.await()
        }
        val deferred = backgroundScope.async(dispatchers.io) {
            executePhase1(projectId)
        }
        activeJobs[projectId] = deferred
        deferred.invokeOnCompletion {
            activeJobs.remove(projectId, deferred)
        }
        return deferred.await()
    }

    private suspend fun executePhase1(projectId: String): Result<DubbingProject> =
        withContext(dispatchers.io) {
            cancelledIds.remove(projectId)
            val initial = findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))

            val models = modelCatalog.resolvePhase1Models(initial.sourceLanguage).getOrElse { err ->
                pipelineNotifier.onPipelineFailed(projectId, initial.title, err.message ?: "Thiếu model giai đoạn 1.")
                return@withContext Result.failure(err)
            }
            val hw = hardwareProbe.probe().getOrNull()
            val threads = hw?.recommendedThreads ?: 4
            val useGpu = (hw?.gpuSupported == true) && initial.audioConfig.useGpuIfAvailable

            var current = initial.copy(
                stage = ProjectStage.ANALYZING,
                lastError = null,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            upsertProject(current)
            pipelineNotifier.onPipelineStarted(projectId, current.title, "Đang tách thoại & dịch video")
            try {

            val workDir = storage.projectDir(projectId)
            val audioDir = File(workDir, "audio").apply { mkdirs() }

            // Step 1: Extract audio
            updateProgress(
                projectId,
                PipelineProgress(PipelinePhase.EXTRACT_AUDIO, 0, 1, 0f, "MediaCodec", "Đang tách âm thanh gốc..."),
            )
            val extracted = mediaProcessor.extractAudio(current.sourceUriString, audioDir.absolutePath) { frac ->
                updateProgress(
                    projectId,
                    PipelineProgress(PipelinePhase.EXTRACT_AUDIO, 0, 1, frac, "MediaCodec", "Đang tách âm thanh gốc..."),
                )
            }.getOrElse { err ->
                return@withContext failOrCancel(projectId, current, err)
            }

            storage.saveWaveform(projectId, extracted.waveformPeaks)
            waveformFlow(projectId).value = extracted.waveformPeaks
            if (isCancelled(projectId)) return@withContext markCancelled(projectId, current)

            // Step 2: VAD + ASR
            updateProgress(
                projectId,
                PipelineProgress(PipelinePhase.VAD_ASR, 0, 1, 0.25f, "Sherpa-ONNX (${threads}T)", "Đang tách thoại & nhận dạng giọng nói..."),
            )
            val asrSegments = vadAsrEngine.transcribe(
                VadAsrRequest(
                    vadModelPath = models.vadModelPath,
                    asrModelPath = models.asrModelPath,
                    tokensPath = models.asrTokensPath,
                    modelKind = models.asrModelKind,
                    sourceLanguage = current.sourceLanguage,
                    pcm16MonoPath = extracted.asrPcm16kMonoPath,
                    sampleRate = 16_000,
                    numThreads = threads,
                )
            ).getOrElse { err ->
                return@withContext failOrCancel(projectId, current, err)
            }

            if (isCancelled(projectId)) return@withContext markCancelled(projectId, current)
            if (asrSegments.isEmpty()) {
                return@withContext failOrCancel(
                    projectId,
                    current,
                    IllegalStateException("Không phát hiện được đoạn hội thoại nào trong video."),
                )
            }

            // Step 3: Offline AI Translation
            val totalLines = asrSegments.size
            updateProgress(
                projectId,
                PipelineProgress(
                    PipelinePhase.TRANSLATE,
                    0,
                    totalLines,
                    0f,
                    if (useGpu) "llama.cpp Vulkan" else "llama.cpp CPU",
                    "Đang dịch $totalLines câu sang tiếng Việt...",
                ),
            )
            val translatedLines = translationEngine.translateBatch(
                TranslationBatchRequest(
                    modelPath = models.translationModelPath,
                    sourceLanguage = current.sourceLanguage,
                    targetLanguage = current.targetLanguage,
                    sourceTexts = asrSegments.map { it.text },
                    numThreads = threads,
                    useGpu = useGpu,
                )
            ) { done, total ->
                updateProgress(
                    projectId,
                    PipelineProgress(
                        PipelinePhase.TRANSLATE,
                        done,
                        total,
                        if (total > 0) done.toFloat() / total.toFloat() else 1f,
                        if (useGpu) "llama.cpp Vulkan" else "llama.cpp CPU",
                        "Đang dịch $done / $total câu...",
                    ),
                )
            }.getOrElse { err ->
                return@withContext failOrCancel(projectId, current, err)
            }

            val rawSegments = asrSegments.mapIndexed { idx, asr ->
                DubSegment(
                    id = "${projectId}_seg_$idx",
                    index = idx,
                    startMs = asr.startMs,
                    endMs = asr.endMs,
                    sourceText = asr.text,
                    translatedText = translatedLines.getOrElse(idx) { asr.text },
                )
            }
            val evaluated = AnchorTimeAligner.evaluateAll(
                segments = rawSegments,
                maxSpeedCap = current.audioConfig.maxSpeedCap,
                totalVideoDurationMs = current.durationMs,
            )

            current = current.copy(
                stage = ProjectStage.REVIEW_READY,
                segments = evaluated,
                lastError = null,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            upsertProject(current)
            clearProgress(projectId)
            pipelineNotifier.onPipelineSucceeded(
                projectId = projectId,
                title = current.title,
                summary = "Đã dịch xong ${evaluated.size} câu thoại. Mở app để duyệt trước khi lồng tiếng.",
            )
            Result.success(current)
            } catch (ce: CancellationException) {
                markCancelled(projectId, current)
                throw ce
            } catch (t: Throwable) {
                return@withContext failOrCancel(projectId, current, t)
            }
        }

    override suspend fun updateSegment(
        projectId: String,
        segmentId: String,
        translatedText: String,
        isMuted: Boolean,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        val proj = findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
        val updatedList = proj.segments.map { seg ->
            if (seg.id == segmentId) {
                seg.copy(
                    translatedText = translatedText,
                    isMuted = isMuted,
                    synthesizedAudioPath = if (seg.translatedText != translatedText) null else seg.synthesizedAudioPath,
                )
            } else seg
        }
        val reevaluated = AnchorTimeAligner.evaluateAll(
            segments = updatedList,
            maxSpeedCap = proj.audioConfig.maxSpeedCap,
            totalVideoDurationMs = proj.durationMs,
        )
        val updated = proj.copy(
            segments = reevaluated,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        upsertProject(updated)
        Result.success(updated)
    }

    override suspend fun mergeWithNextSegment(projectId: String, segmentId: String): Result<DubbingProject> =
        withContext(dispatchers.io) {
            val proj = findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
            val idx = proj.segments.indexOfFirst { it.id == segmentId }
            if (idx < 0 || idx + 1 >= proj.segments.size) {
                return@withContext Result.failure(IllegalStateException("Không có câu kế tiếp để gộp."))
            }
            val curr = proj.segments[idx]
            val next = proj.segments[idx + 1]
            val merged = curr.copy(
                endMs = maxOf(curr.endMs, next.endMs),
                sourceText = "${curr.sourceText} ${next.sourceText}".trim(),
                translatedText = "${curr.translatedText} ${next.translatedText}".trim(),
                isMuted = curr.isMuted && next.isMuted,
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
            val updated = proj.copy(segments = evaluated, updatedAtEpochMs = System.currentTimeMillis())
            upsertProject(updated)
            Result.success(updated)
        }

    override suspend fun previewSegmentTts(projectId: String, segmentId: String): Result<String> =
        withContext(dispatchers.io) {
            val proj = findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
            val seg = proj.segments.firstOrNull { it.id == segmentId }
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy đoạn thoại."))
            if (seg.translatedText.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Nội dung tiếng Việt đang trống."))
            }
            val ttsPaths = modelCatalog.resolveTtsModels(proj.audioConfig.ttsEngineKind).getOrElse {
                return@withContext Result.failure(it)
            }
            val hw = hardwareProbe.probe().getOrNull()
            val outWav = File(storage.projectDir(projectId), "tts_audition_${seg.id}.wav")
            val res = ttsEngine.synthesizeToWave(
                TtsSynthesizeRequest(
                    modelPaths = ttsPaths,
                    text = seg.translatedText,
                    outputWavPath = outWav.absolutePath,
                    speed = 1.0f,
                    speakerId = proj.audioConfig.speakerId,
                    numThreads = hw?.recommendedThreads ?: 4,
                    useGpu = (hw?.gpuSupported == true) && proj.audioConfig.useGpuIfAvailable,
                )
            )
            res.map { it.wavPath }
        }

    override suspend fun updateAudioConfig(
        projectId: String,
        config: DubbingAudioConfig,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        val proj = findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
        val reevaluated = AnchorTimeAligner.evaluateAll(
            segments = proj.segments,
            maxSpeedCap = config.maxSpeedCap,
            totalVideoDurationMs = proj.durationMs,
        )
        val updated = proj.copy(
            audioConfig = config,
            segments = reevaluated,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        upsertProject(updated)
        Result.success(updated)
    }

    override suspend fun runPhase2DubAndRemux(projectId: String): Result<DubbingProject> {
        activeJobs[projectId]?.let { existing ->
            if (existing.isActive) return existing.await()
        }
        val deferred = backgroundScope.async(dispatchers.io) {
            executePhase2(projectId)
        }
        activeJobs[projectId] = deferred
        deferred.invokeOnCompletion {
            activeJobs.remove(projectId, deferred)
        }
        return deferred.await()
    }

    private suspend fun executePhase2(projectId: String): Result<DubbingProject> =
        withContext(dispatchers.io) {
            cancelledIds.remove(projectId)
            val initial = findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
            val ttsPaths = modelCatalog.resolveTtsModels(initial.audioConfig.ttsEngineKind).getOrElse { err ->
                pipelineNotifier.onPipelineFailed(projectId, initial.title, err.message ?: "Thiếu model TTS Tiếng Việt.")
                return@withContext Result.failure(err)
            }
            val hw = hardwareProbe.probe().getOrNull()
            val threads = hw?.recommendedThreads ?: 4
            val useGpu = (hw?.gpuSupported == true) && initial.audioConfig.useGpuIfAvailable

            var current = initial.copy(
                stage = ProjectStage.DUBBING,
                lastError = null,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            upsertProject(current)
            pipelineNotifier.onPipelineStarted(projectId, current.title, "Đang lồng tiếng & xuất MP4")
            try {

            val workDir = storage.projectDir(projectId)
            val origMixWav = File(workDir, "audio/original_mix.wav")
            if (!origMixWav.exists()) {
                val extracted = mediaProcessor.extractAudio(
                    current.sourceUriString,
                    File(workDir, "audio").absolutePath,
                ).getOrElse { return@withContext failOrCancel(projectId, current, it) }
                storage.saveWaveform(projectId, extracted.waveformPeaks)
            }

            val ttsDir = File(workDir, "tts").apply { mkdirs() }
            val activeSegments = current.segments.filter { !it.isMuted && it.translatedText.isNotBlank() }
            val placements = ArrayList<AudioTimelinePlacement>(activeSegments.size)
            val updatedSegments = current.segments.toMutableList()

            activeSegments.forEachIndexed { activeIdx, seg ->
                if (isCancelled(projectId)) return@withContext markCancelled(projectId, current)
                val nextStart = activeSegments.getOrNull(activeIdx + 1)?.startMs
                val rawWav = File(ttsDir, "seg_${seg.index}_raw.wav")

                updateProgress(
                    projectId,
                    PipelineProgress(
                        PipelinePhase.TTS_SYNTHESIS,
                        activeIdx,
                        activeSegments.size,
                        activeIdx.toFloat() / activeSegments.size.coerceAtLeast(1),
                        ttsPaths.engineKind.displayName,
                        "Đang tổng hợp giọng Việt ${activeIdx + 1}/${activeSegments.size}...",
                    ),
                )

                val prelimEval = AnchorTimeAligner.evaluateSegment(
                    seg,
                    nextStart,
                    current.audioConfig.maxSpeedCap,
                    current.durationMs,
                )
                val nativeSpeed = if (ttsPaths.engineKind == TtsEngineKind.PIPER) prelimEval.recommendedSpeed else 1.0f

                val ttsResult = ttsEngine.synthesizeToWave(
                    TtsSynthesizeRequest(
                        modelPaths = ttsPaths,
                        text = seg.translatedText,
                        outputWavPath = rawWav.absolutePath,
                        speed = nativeSpeed,
                        speakerId = current.audioConfig.speakerId,
                        numThreads = threads,
                        useGpu = useGpu,
                    )
                ).getOrElse { err ->
                    return@withContext failOrCancel(projectId, current, err)
                }

                val placement = AnchorTimeAligner.planFinalPlacement(
                    segmentStartMs = seg.startMs,
                    segmentEndMs = seg.endMs,
                    nextActiveSegmentStartMs = nextStart,
                    synthesizedAudioMs = ttsResult.durationMs,
                    speedOverride = seg.speedOverride,
                    maxSpeedCap = current.audioConfig.maxSpeedCap,
                    totalVideoDurationMs = current.durationMs,
                )

                val finalClipPath = if (abs(placement.timeStretchSpeed - 1.0f) > 0.03f) {
                    val stretchedFile = File(ttsDir, "seg_${seg.index}_aligned.wav")
                    mediaProcessor.timeStretchWav(
                        inputWavPath = ttsResult.wavPath,
                        outputWavPath = stretchedFile.absolutePath,
                        speed = placement.timeStretchSpeed,
                    ).getOrDefault(ttsResult.wavPath)
                } else {
                    ttsResult.wavPath
                }

                placements.add(
                    AudioTimelinePlacement(
                        wavPath = finalClipPath,
                        startMs = placement.anchorStartMs,
                        maxDurationMs = placement.maxOutputDurationMs,
                        dubVolume = current.audioConfig.dubVolume,
                    )
                )

                val origIdx = updatedSegments.indexOfFirst { it.id == seg.id }
                if (origIdx >= 0) {
                    updatedSegments[origIdx] = updatedSegments[origIdx].copy(synthesizedAudioPath = finalClipPath)
                }
            }

            // Release TTS model from RAM before mixing & remuxing
            ttsEngine.release()
            if (isCancelled(projectId)) return@withContext markCancelled(projectId, current)

            val mixedWav = File(workDir, "dubbed_mix.wav")
            updateProgress(
                projectId,
                PipelineProgress(PipelinePhase.AUDIO_MIX_REMUX, 0, 2, 0.25f, "AudioMixer", "Đang trộn âm thanh & auto-ducking..."),
            )
            mediaProcessor.mixDubbedTrack(
                originalWavPath = origMixWav.absolutePath,
                placements = placements,
                originalVolume = current.audioConfig.originalVolume,
                autoDucking = current.audioConfig.autoDucking,
                outputWavPath = mixedWav.absolutePath,
            ) { mixFrac ->
                updateProgress(
                    projectId,
                    PipelineProgress(
                        PipelinePhase.AUDIO_MIX_REMUX,
                        0,
                        2,
                        mixFrac * 0.5f,
                        "AudioMixer",
                        "Đang trộn âm thanh...",
                    ),
                )
            }.getOrElse { err ->
                return@withContext failOrCancel(projectId, current, err)
            }

            val outputMp4 = File(workDir, "NexoTransV_${current.id}.mp4")
            updateProgress(
                projectId,
                PipelineProgress(PipelinePhase.AUDIO_MIX_REMUX, 1, 2, 0.65f, "Media3 Transformer", "Đang đóng gói video (Fast Remux)..."),
            )
            mediaProcessor.remuxVideoWithAudio(
                videoUriString = current.sourceUriString,
                mixedAudioWavPath = mixedWav.absolutePath,
                outputMp4Path = outputMp4.absolutePath,
            ) { remuxFrac ->
                updateProgress(
                    projectId,
                    PipelineProgress(
                        PipelinePhase.AUDIO_MIX_REMUX,
                        1,
                        2,
                        0.5f + remuxFrac * 0.5f,
                        "Media3 Transformer",
                        "Đang xuất video...",
                    ),
                )
            }.getOrElse { err ->
                return@withContext failOrCancel(projectId, current, err)
            }

            val srtPath = if (current.audioConfig.exportSrt) {
                val srtFile = File(workDir, "NexoTransV_${current.id}.srt")
                srtFile.writeText(SrtExporter.toSrt(updatedSegments), Charsets.UTF_8)
                srtFile.absolutePath
            } else null

            current = current.copy(
                stage = ProjectStage.COMPLETED,
                segments = updatedSegments,
                outputVideoPath = outputMp4.absolutePath,
                outputSrtPath = srtPath,
                lastError = null,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            upsertProject(current)
            clearProgress(projectId)
            pipelineNotifier.onPipelineSucceeded(
                projectId = projectId,
                title = current.title,
                summary = "Xuất video lồng tiếng Tiếng Việt thành công!",
            )
            Result.success(current)
            } catch (ce: CancellationException) {
                markCancelled(projectId, current)
                throw ce
            } catch (t: Throwable) {
                return@withContext failOrCancel(projectId, current, t)
            }
        }

    override suspend fun exportToGallery(projectId: String): Result<String> =
        withContext(dispatchers.io) {
            val proj = findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
            val mp4 = proj.outputVideoPath
                ?: return@withContext Result.failure(IllegalStateException("Video chưa được xuất."))
            mediaProcessor.exportVideoToGallery(mp4, "${proj.title}_vi")
        }

    override suspend fun deleteProject(projectId: String): Result<Unit> =
        withContext(dispatchers.io) {
            cancelActivePipeline(projectId)
            runCatching {
                storage.deleteProject(projectId)
                _projects.update { list -> list.filterNot { it.id == projectId } }
                progressMap.remove(projectId)
                waveformMap.remove(projectId)
                Unit
            }
        }

    override fun cancelActivePipeline(projectId: String) {
        cancelledIds.add(projectId)
        activeJobs[projectId]?.cancel()
        mediaProcessor.cancel()
        vadAsrEngine.cancel()
        translationEngine.cancel()
        ttsEngine.cancel()
    }

    private fun isCancelled(projectId: String): Boolean = cancelledIds.contains(projectId)

    private fun markCancelled(projectId: String, current: DubbingProject): Result<DubbingProject> {
        val nextStage = if (current.segments.isNotEmpty()) ProjectStage.REVIEW_READY else ProjectStage.CANCELLED
        val updated = current.copy(stage = nextStage, updatedAtEpochMs = System.currentTimeMillis())
        upsertProject(updated)
        clearProgress(projectId)
        pipelineNotifier.onPipelineCancelled(projectId, current.title)
        return Result.failure(IllegalStateException("Đã hủy tác vụ."))
    }

    private fun failOrCancel(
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
        pipelineNotifier.onPipelineFailed(projectId, current.title, message)
        return Result.failure(error)
    }

    private fun findProject(projectId: String): DubbingProject? =
        _projects.value.firstOrNull { it.id == projectId }

    private fun upsertProject(project: DubbingProject) {
        storage.saveProject(project)
        _projects.update { list ->
            val filtered = list.filterNot { it.id == project.id }
            (listOf(project) + filtered).sortedByDescending { it.updatedAtEpochMs }
        }
    }

    private fun progressFlow(projectId: String): MutableStateFlow<PipelineProgress?> =
        progressMap.getOrPut(projectId) { MutableStateFlow(null) }

    private fun waveformFlow(projectId: String): MutableStateFlow<List<Float>> =
        waveformMap.getOrPut(projectId) { MutableStateFlow(emptyList()) }

    private fun updateProgress(projectId: String, progress: PipelineProgress) {
        progressFlow(projectId).value = progress
        findProject(projectId)?.let { proj ->
            pipelineNotifier.onPipelineProgress(projectId, proj.title, progress)
        }
    }

    private fun clearProgress(projectId: String) {
        progressFlow(projectId).value = null
    }
}
