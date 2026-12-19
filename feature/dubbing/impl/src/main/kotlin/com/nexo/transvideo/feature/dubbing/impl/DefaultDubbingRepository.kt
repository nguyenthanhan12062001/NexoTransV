package com.nexo.transvideo.feature.dubbing.impl

import android.content.Context
import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.common.AsrSegmentRefiner
import com.nexo.transvideo.core.common.DictionaryJsonCodec
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.OcrSubtitleCue
import com.nexo.transvideo.core.common.SrtCodec
import com.nexo.transvideo.core.common.SrtExporter
import com.nexo.transvideo.core.common.SubtitleOcrAligner
import com.nexo.transvideo.core.common.TimedSpeechCue
import com.nexo.transvideo.core.common.TranslationContextCodec
import com.nexo.transvideo.core.common.TranslationQualityGuard
import com.nexo.transvideo.core.common.VietnameseTtsNormalizer
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.HardcodedSubtitleOcrGateway
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.WavFileUtil
import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.DurationFitStatus
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProgressLogItem
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.SubtitleLane
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.NanoVoiceCloneRequest
import com.nexo.transvideo.core.speech.RecognizedSpeechSegment
import com.nexo.transvideo.core.speech.SpeakerDiarizationGateway
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.VadAsrRequest
import com.nexo.transvideo.core.speech.VocalSeparatorGateway
import com.nexo.transvideo.core.speech.vieneu.VieNeuVoiceStore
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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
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
    private val vocalSeparator: VocalSeparatorGateway? = null,
    private val diarizationGateway: SpeakerDiarizationGateway? = null,
    private val ocrGateway: HardcodedSubtitleOcrGateway? = null,
) : DubbingRepository {

    companion object {
        const val MAX_VIDEO_DURATION_MS = 30L * 60L * 1000L
        const val ASR_CHECKPOINT_SCHEMA_VERSION = 2

        /**
         * Sanity-checks cached 16kHz mono PCM16 byte length against video duration.
         * Catches corrupted double-length float-as-short or truncated partial extractions.
         */
        internal fun isCachedAsrPcmPlausible(pcmBytes: Long, videoDurationMs: Long): Boolean {
            if (pcmBytes < 16_000L) return false // < 0.5s of 16kHz PCM16
            if (videoDurationMs < 3_000L) return true
            val expectedBytes = videoDurationMs * 32L // 16_000 samples/sec * 2 bytes / 1000 ms
            val minBytes = (expectedBytes * 65L) / 100L
            val maxBytes = (expectedBytes * 135L) / 100L
            return pcmBytes in minBytes..maxBytes
        }
    }

    private val _projects = MutableStateFlow<List<DubbingProject>>(emptyList())
    override val projects = _projects.asStateFlow()

    private val _pronunciationDict = MutableStateFlow<List<PronunciationDictEntry>>(emptyList())
    override val pronunciationDict = _pronunciationDict.asStateFlow()

    private val _nanoClonedVoices = MutableStateFlow<List<ClonedNanoVoiceInfo>>(emptyList())
    override val nanoClonedVoices = _nanoClonedVoices.asStateFlow()

    private val pronunciationDictFile: File
        get() = File(context.filesDir, "nexo_pronunciation_dict.json")

    private val nanoCloningDir: File
        get() = File(context.filesDir, "vieneu_nano_clones").apply { mkdirs() }

    private enum class PipelineJobPhase { PHASE1, PHASE2 }

    private data class ActivePipelineJob(
        val phase: PipelineJobPhase,
        val deferred: Deferred<Result<DubbingProject>>,
    )

    private val progressMap = ConcurrentHashMap<String, MutableStateFlow<PipelineProgress?>>()
    private val waveformMap = ConcurrentHashMap<String, MutableStateFlow<List<Float>>>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val deletedIds = ConcurrentHashMap.newKeySet<String>()
    private val activeJobsLock = Any()
    private val activeJobs = ConcurrentHashMap<String, ActivePipelineJob>()
    private val projectWriteMutexes = ConcurrentHashMap<String, Mutex>()
    private val thumbnailSemaphore = Semaphore(2)

    private fun projectWriteMutex(projectId: String): Mutex =
        synchronized(projectWriteMutexes) {
            projectWriteMutexes.getOrPut(projectId) { Mutex() }
        }

    private suspend inline fun mutateProjectLocked(
        projectId: String,
        crossinline block: (DubbingProject) -> Result<DubbingProject>,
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
        val dictFile = pronunciationDictFile
        if (dictFile.isFile) {
            runCatching {
                DictionaryJsonCodec.decodePronunciationDict(dictFile.readText(Charsets.UTF_8)).getOrNull()
            }.getOrNull()?.let { _pronunciationDict.value = it }
        }
        reloadNanoClonedVoicesLocked()
    }

    override suspend fun refreshNanoClonedVoices() = withContext(dispatchers.io) {
        reloadNanoClonedVoicesLocked()
    }

    override suspend fun enrollNanoClonedVoice(
        audioFilePath: String,
        name: String,
        gender: String,
    ): Result<ClonedNanoVoiceInfo> = withContext(dispatchers.io) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Vui lòng nhập tên cho giọng nhân bản."))
        }
        val nanoPaths = modelCatalog.resolveTtsModels(
            preferredKind = TtsEngineKind.VIENEU_NANO,
            preferredPackId = TtsVoiceCatalog.PACK_VIENEU_NANO,
        ).getOrElse {
            return@withContext Result.failure(
                IllegalStateException("Chức năng nhân bản giọng chỉ hỗ trợ VieNeu-TTS v3 Nano. Vui lòng tải gói VieNeu Nano trong Kho Model trước.")
            )
        }
        if (nanoPaths.engineKind != TtsEngineKind.VIENEU_NANO) {
            return@withContext Result.failure(
                IllegalStateException("Chức năng nhân bản giọng chỉ hỗ trợ VieNeu-TTS v3 Nano. Vui lòng tải gói VieNeu Nano trong Kho Model trước.")
            )
        }
        val hw = hardwareProbe.probe().getOrNull()
        val result = ttsEngine.enrollNanoClonedVoice(
            NanoVoiceCloneRequest(
                modelDir = nanoPaths.modelDir,
                audioFilePath = audioFilePath,
                voiceName = cleanName,
                gender = gender.ifBlank { "Đa dạng" },
                cloningDir = nanoCloningDir.absolutePath,
                numThreads = hw?.recommendedThreads ?: 4,
                denoise = true,
            )
        )
        result.onSuccess { reloadNanoClonedVoicesLocked() }
        result
    }

    override suspend fun renameNanoClonedVoice(
        voiceId: String,
        newName: String,
    ): Result<Unit> = withContext(dispatchers.io) {
        val cleanName = newName.trim()
        if (cleanName.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Tên giọng không được để trống."))
        }
        val ok = VieNeuVoiceStore.renameClonedVoice(nanoCloningDir, voiceId, cleanName)
        if (!ok) {
            return@withContext Result.failure(IllegalStateException("Không tìm thấy giọng nhân bản để đổi tên."))
        }
        reloadNanoClonedVoicesLocked()
        Result.success(Unit)
    }

    override suspend fun deleteNanoClonedVoice(
        voiceId: String,
    ): Result<Unit> = withContext(dispatchers.io) {
        val ok = VieNeuVoiceStore.deleteClonedVoice(nanoCloningDir, voiceId)
        if (!ok) {
            return@withContext Result.failure(IllegalStateException("Không tìm thấy giọng nhân bản để xóa."))
        }
        reloadNanoClonedVoicesLocked()
        val deletedKey = "clone:${voiceId.removePrefix("clone:").removePrefix("clone_")}"
        val fallbackPreset = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_VIENEU_NANO)
            .firstOrNull { !it.isCloned }?.voiceKey ?: "Minh Quân"
        _projects.value.forEach { proj ->
            val defaultMatches = proj.audioConfig.voiceKey == deletedKey
            val speakerMatches = proj.speakerProfiles.any { it.voiceKey == deletedKey }
            if (defaultMatches || speakerMatches) {
                mutateProjectLocked(proj.id) { current ->
                    val nextConfig = if (current.audioConfig.voiceKey == deletedKey) {
                        current.audioConfig.copy(voiceKey = fallbackPreset)
                    } else {
                        current.audioConfig
                    }
                    val nextProfiles = current.speakerProfiles.map { profile ->
                        if (profile.voiceKey == deletedKey) {
                            profile.copy(voiceKey = fallbackPreset)
                        } else {
                            profile
                        }
                    }
                    Result.success(
                        current.copy(
                            audioConfig = nextConfig,
                            speakerProfiles = nextProfiles,
                            updatedAtEpochMs = System.currentTimeMillis(),
                        )
                    )
                }
            }
        }
        Result.success(Unit)
    }

    private fun reloadNanoClonedVoicesLocked() {
        val list = runCatching {
            VieNeuVoiceStore.listClonedVoices(nanoCloningDir).map { rec ->
                ClonedNanoVoiceInfo(
                    id = rec.id,
                    name = rec.name,
                    gender = rec.gender,
                    description = rec.description,
                    createdAtEpochMs = rec.createdAtEpochMs,
                )
            }
        }.getOrDefault(emptyList())
        _nanoClonedVoices.value = list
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
        upsertProject(project)
        Result.success(project)
    }

    override suspend fun runPhase1AnalyzeAndTranslate(projectId: String): Result<DubbingProject> =
        launchOrAwaitPipeline(projectId, PipelineJobPhase.PHASE1) {
            executePhase1(projectId)
        }

    private suspend fun launchOrAwaitPipeline(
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
                        PipelineJobPhase.PHASE1 -> "Dự án đang chạy phân tích & dịch. Vui lòng chờ hoàn tất hoặc hủy trước khi lồng tiếng."
                        PipelineJobPhase.PHASE2 -> "Dự án đang lồng tiếng & xuất video. Vui lòng chờ hoàn tất hoặc hủy trước."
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

    private suspend fun executePhase1(projectId: String): Result<DubbingProject> =
        withContext(dispatchers.io) {
            cancelledIds.remove(projectId)
            val initial = findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))

            // Priority rule: if user-imported subtitles exist, promote them immediately and never overwrite them.
            if (initial.importedSegments.isNotEmpty()) {
                val promoted = promoteImportedToPrimary(initial).copy(
                    stage = ProjectStage.REVIEW_READY,
                    lastError = null,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                upsertProject(promoted)
                clearProgress(projectId)
                if (!isDeleted(projectId)) {
                    pipelineNotifier.onPipelineSucceeded(
                        projectId = projectId,
                        title = promoted.title,
                        summary = "Đã ưu tiên ${promoted.segments.size} câu phụ đề bạn nhập. Sẵn sàng duyệt & lồng tiếng.",
                    )
                }
                return@withContext Result.success(promoted)
            }

            val resumeFromExtractedSubtitles =
                initial.stage == ProjectStage.SUBTITLES_READY && initial.segments.isNotEmpty()

            val appSettings = settingsRepository?.settings?.value
            val onlineCfg = appSettings?.onlineTranslation
            val hasGeminiKey = appSettings?.hasGeminiApiKey == true
            val isOnlineTranslationActive = when (onlineCfg?.provider) {
                TranslationProvider.GEMINI_API -> hasGeminiKey
                TranslationProvider.KILO_FREE,
                TranslationProvider.AUTO_SMART,
                -> true
                else -> false
            }
            val models = modelCatalog.resolvePhase1Models(
                sourceLanguage = initial.sourceLanguage,
                requireOfflineTranslation = !isOnlineTranslationActive,
            ).getOrElse { err ->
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
            pipelineNotifier.onPipelineStarted(
                projectId,
                current.title,
                if (resumeFromExtractedSubtitles) "Đang dịch phụ đề đã tách" else "Đang tách thoại & dịch video",
            )
            try {

            val workDir = storage.projectDir(projectId)
            val audioDir = File(workDir, "audio").apply { mkdirs() }
            val cachedAsrPcm = File(audioDir, "asr_16k_mono.pcm")
            val cachedOrigWav = File(audioDir, "original_mix.wav")
            val phase1StartedAtMs = System.currentTimeMillis()
            val liveLogs = ArrayDeque<ProgressLogItem>()
            fun pushPhase1Log(item: ProgressLogItem) {
                liveLogs.addFirst(item)
                while (liveLogs.size > 6) liveLogs.removeLast()
            }

            val refinedAsrSegments: List<RecognizedSpeechSegment>
            val speakerLabelsByIndex = HashMap<Int, String>()
            if (resumeFromExtractedSubtitles) {
                pushPhase1Log(
                    ProgressLogItem(
                        title = "Dùng phụ đề gốc đã tách",
                        detail = "${initial.segments.size} câu thoại",
                        badge = "Tiếp tục",
                    )
                )
                refinedAsrSegments = initial.segments.map { seg ->
                    RecognizedSpeechSegment(
                        startMs = seg.startMs,
                        endMs = seg.endMs,
                        text = seg.sourceText.ifBlank { seg.translatedText },
                    )
                }
                initial.segments.forEachIndexed { idx, seg ->
                    speakerLabelsByIndex[idx] = seg.speakerLabel
                }
            } else {
                // Step 1: Extract audio (reuse valid checkpointed audio only if PCM length matches video duration)
                val asrPcmPath: String
                val canReuseCachedAudio = cachedAsrPcm.exists() &&
                    cachedOrigWav.exists() &&
                    cachedOrigWav.length() > 44L &&
                    isCachedAsrPcmPlausible(cachedAsrPcm.length(), current.durationMs)
                if (canReuseCachedAudio) {
                    asrPcmPath = cachedAsrPcm.absolutePath
                    pushPhase1Log(ProgressLogItem("Tách âm thanh", "Dùng lại PCM 16kHz đã lưu", "Cache"))
                    updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.EXTRACT_AUDIO,
                            completedItems = 1,
                            totalItems = 1,
                            fraction = 1f,
                            backendLabel = "Checkpoint",
                            message = "Đã dùng lại âm thanh gốc đã tách.",
                            recentLogs = liveLogs.toList(),
                            startedAtEpochMs = phase1StartedAtMs,
                        ),
                    )
                } else {
                    // Wipe stale PCM/ASR checkpoints so corrupted extraction never poisons a retry.
                    runCatching { cachedAsrPcm.delete() }
                    runCatching { cachedOrigWav.delete() }
                    storage.clearPhase1Checkpoints(projectId)
                    updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.EXTRACT_AUDIO,
                            completedItems = 0,
                            totalItems = 1,
                            fraction = 0f,
                            backendLabel = "MediaCodec",
                            message = "Đang tách âm thanh gốc...",
                            currentSourceSnippet = current.title,
                            currentTargetSnippet = "Giải mã luồng âm thanh 16kHz mono & dựng sóng âm...",
                            recentLogs = liveLogs.toList(),
                            startedAtEpochMs = phase1StartedAtMs,
                        ),
                    )
                    val extracted = mediaProcessor.extractAudio(current.sourceUriString, audioDir.absolutePath) { frac ->
                        updateProgress(
                            projectId,
                            PipelineProgress(
                                phase = PipelinePhase.EXTRACT_AUDIO,
                                completedItems = 0,
                                totalItems = 1,
                                fraction = frac,
                                backendLabel = "MediaCodec",
                                message = "Đang tách âm thanh gốc...",
                                currentSourceSnippet = current.title,
                                currentTargetSnippet = "Đang đọc mẫu âm thanh (${(frac * 100f).toInt()}%)...",
                                recentLogs = liveLogs.toList(),
                                startedAtEpochMs = phase1StartedAtMs,
                            ),
                        )
                    }.getOrElse { err ->
                        return@withContext failOrCancel(projectId, current, err)
                    }

                    storage.saveWaveform(projectId, extracted.waveformPeaks)
                    waveformFlow(projectId).value = extracted.waveformPeaks
                    asrPcmPath = extracted.asrPcm16kMonoPath
                    pushPhase1Log(ProgressLogItem("Tách âm thanh", "Đã dựng ${extracted.waveformPeaks.size} mốc sóng âm", "OK"))
                }
                if (isCancelled(projectId)) return@withContext markCancelled(projectId, current)

                // Step 1b: Optional vocal/accompaniment stem separation (ONNX MDX-Net / Demucs)
                if (current.audioConfig.enableVocalSeparation && vocalSeparator != null) {
                    val sepModelPath = modelCatalog.resolveVocalSeparatorModel().getOrNull()
                    if (!sepModelPath.isNullOrBlank()) {
                        val stemsDir = File(workDir, "stems").apply { mkdirs() }
                        updateProgress(
                            projectId,
                            PipelineProgress(
                                phase = PipelinePhase.VOCAL_SEPARATION,
                                completedItems = 0,
                                totalItems = 1,
                                fraction = 0.1f,
                                backendLabel = "ONNX Stem",
                                message = "Đang tách giọng khỏi nhạc nền...",
                                currentSourceSnippet = "Âm thanh gốc (${current.durationMs / 1000}s)",
                                currentTargetSnippet = "Tách riêng kênh thoại & nhạc nền...",
                                recentLogs = liveLogs.toList(),
                                startedAtEpochMs = phase1StartedAtMs,
                            ),
                        )
                        val sepRes = vocalSeparator.separateStems(
                            modelPath = sepModelPath,
                            inputWavPath = cachedOrigWav.absolutePath,
                            outputDir = stemsDir.absolutePath,
                            numThreads = threads,
                        ).getOrNull()
                        if (sepRes != null && File(sepRes.accompanimentWavPath).exists()) {
                            current = current.copy(
                                vocalsStemPath = sepRes.vocalsWavPath,
                                accompanimentStemPath = sepRes.accompanimentWavPath,
                                updatedAtEpochMs = System.currentTimeMillis(),
                            )
                            upsertProject(current)
                        }
                    }
                }
                if (isCancelled(projectId)) return@withContext markCancelled(projectId, current)

                // Step 2: VAD + ASR (reuse checkpoint only if schema version and PCM byte length match)
                val currentPcmBytes = File(asrPcmPath).length()
                val existingAsrCheckpoint = storage.loadAsrCheckpoint(projectId)?.takeIf { cp ->
                    cp.schemaVersion >= ASR_CHECKPOINT_SCHEMA_VERSION &&
                        cp.pcmBytes == currentPcmBytes &&
                        cp.sourceUriString == current.sourceUriString &&
                        cp.durationMs == current.durationMs &&
                        cp.sourceLanguageCode == current.sourceLanguage.code &&
                        cp.segments.isNotEmpty()
                }
                val asrSegments = if (existingAsrCheckpoint != null) {
                    pushPhase1Log(ProgressLogItem("Nhận dạng ASR", "Khôi phục ${existingAsrCheckpoint.segments.size} đoạn thoại", "Cache"))
                    updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.VAD_ASR,
                            completedItems = 1,
                            totalItems = 1,
                            fraction = 1f,
                            backendLabel = "Checkpoint",
                            message = "Đã khôi phục ${existingAsrCheckpoint.segments.size} câu thoại đã nhận dạng.",
                            currentSourceSnippet = existingAsrCheckpoint.segments.firstOrNull()?.text.orEmpty(),
                            recentLogs = liveLogs.toList(),
                            startedAtEpochMs = phase1StartedAtMs,
                        ),
                    )
                    existingAsrCheckpoint.segments.map {
                        RecognizedSpeechSegment(it.startMs, it.endMs, it.text)
                    }
                } else {
                    updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.VAD_ASR,
                            completedItems = 0,
                            totalItems = 1,
                            fraction = 0.25f,
                            backendLabel = "Sherpa-ONNX (${threads}T)",
                            message = "Đang tách thoại & nhận dạng giọng nói...",
                            currentSourceSnippet = "Silero VAD → ${models.asrModelKind}",
                            currentTargetSnippet = "Đang quét ${current.durationMs / 1000}s lời thoại nguồn...",
                            recentLogs = liveLogs.toList(),
                            startedAtEpochMs = phase1StartedAtMs,
                        ),
                    )
                    val rawDetected = vadAsrEngine.transcribe(
                        VadAsrRequest(
                            vadModelPath = models.vadModelPath,
                            asrModelPath = models.asrModelPath,
                            tokensPath = models.asrTokensPath,
                            modelKind = models.asrModelKind,
                            sourceLanguage = current.sourceLanguage,
                            pcm16MonoPath = asrPcmPath,
                            sampleRate = 16_000,
                            numThreads = threads,
                        )
                    ).getOrElse { err ->
                        return@withContext failOrCancel(projectId, current, err)
                    }
                    val detected = AsrSegmentRefiner.refine(
                        rawDetected.map { TimedSpeechCue(it.startMs, it.endMs, it.text) }
                    ).map { RecognizedSpeechSegment(it.startMs, it.endMs, it.text) }
                        .ifEmpty { rawDetected }
                    pushPhase1Log(
                        ProgressLogItem(
                            title = "Tách thoại xong (${detected.size} câu)",
                            detail = detected.firstOrNull()?.text.orEmpty(),
                            badge = "ASR",
                        )
                    )
                    if (detected.isNotEmpty() && !isDeleted(projectId)) {
                        storage.saveAsrCheckpoint(
                            projectId,
                            AsrCheckpointData(
                                sourceUriString = current.sourceUriString,
                                durationMs = current.durationMs,
                                sourceLanguageCode = current.sourceLanguage.code,
                                segments = detected.map { AsrCheckpointSegment(it.startMs, it.endMs, it.text) },
                                schemaVersion = ASR_CHECKPOINT_SCHEMA_VERSION,
                                pcmBytes = currentPcmBytes,
                            ),
                        )
                    }
                    detected
                }

                if (isCancelled(projectId)) return@withContext markCancelled(projectId, current)
                if (asrSegments.isEmpty()) {
                    return@withContext failOrCancel(
                        projectId,
                        current,
                        IllegalStateException("Không phát hiện được đoạn hội thoại nào trong video."),
                    )
                }

                // Step 2b: Optional hardcoded subtitle OCR reconciliation
                refinedAsrSegments = if (
                    current.audioConfig.enableHardcodedSubtitleOcr &&
                    ocrGateway?.isAvailable == true
                ) {
                    val ocrCues = ocrGateway.extractSubtitleCues(
                        videoUriString = current.sourceUriString,
                        durationMs = current.durationMs,
                    ).getOrNull().orEmpty()
                    if (ocrCues.isNotEmpty()) {
                        SubtitleOcrAligner.alignAsrWithOcr(
                            asrCues = asrSegments.map { TimedSpeechCue(it.startMs, it.endMs, it.text) },
                            ocrCues = ocrCues.map { OcrSubtitleCue(it.startMs, it.endMs, it.text, it.confidence) },
                        ).map { RecognizedSpeechSegment(it.startMs, it.endMs, it.text) }
                    } else asrSegments
                } else {
                    asrSegments
                }

                // Step 2c: Optional multi-speaker diarization
                if (current.audioConfig.enableMultiSpeakerDiarization && diarizationGateway != null) {
                    val diarModels = modelCatalog.resolveDiarizationModels().getOrNull()
                    if (diarModels != null) {
                        val turns = diarizationGateway.diarize(
                            segmentationModelPath = diarModels.first,
                            embeddingModelPath = diarModels.second,
                            pcm16MonoPath = asrPcmPath,
                            sampleRate = 16_000,
                            numThreads = threads,
                        ).getOrNull().orEmpty()
                        if (turns.isNotEmpty()) {
                            refinedAsrSegments.forEachIndexed { idx, seg ->
                                val bestTurn = turns.maxByOrNull { turn ->
                                    (minOf(seg.endMs, turn.endMs) - maxOf(seg.startMs, turn.startMs)).coerceAtLeast(0L)
                                }
                                if (bestTurn != null) {
                                    val overlap = (minOf(seg.endMs, bestTurn.endMs) - maxOf(seg.startMs, bestTurn.startMs))
                                    if (overlap > 0L) {
                                        speakerLabelsByIndex[idx] = bestTurn.speakerLabel
                                    }
                                }
                            }
                        }
                    }
                }

                // Pause gate: let the user inspect/export/import subtitles before translation.
                if (!current.audioConfig.autoTranslateAfterExtract) {
                    val extractedSegments = refinedAsrSegments.mapIndexed { idx, asr ->
                        DubSegment(
                            id = "${projectId}_seg_$idx",
                            index = idx,
                            startMs = asr.startMs,
                            endMs = asr.endMs,
                            sourceText = asr.text,
                            translatedText = "",
                            speakerLabel = speakerLabelsByIndex[idx] ?: "SPK_0",
                            needsReview = false,
                        )
                    }
                    current = current.copy(
                        stage = ProjectStage.SUBTITLES_READY,
                        segments = extractedSegments,
                        lastError = null,
                        updatedAtEpochMs = System.currentTimeMillis(),
                    )
                    upsertProject(current)
                    clearProgress(projectId)
                    if (!isDeleted(projectId)) {
                        pipelineNotifier.onPipelineSucceeded(
                            projectId = projectId,
                            title = current.title,
                            summary = "Đã lấy ${extractedSegments.size} câu phụ đề gốc. Hãy xuất/nhập hoặc bấm Tiếp tục để dịch.",
                        )
                    }
                    return@withContext Result.success(current)
                }
            }

            // Step 3: Duration-budgeted, context-aware offline AI Translation with per-batch checkpointing
            val totalLines = refinedAsrSegments.size
            val existingTrCheckpoint = storage.loadTranslationCheckpoint(projectId)?.takeIf { cp ->
                cp.sourceUriString == current.sourceUriString &&
                    cp.durationMs == current.durationMs &&
                    cp.sourceLanguageCode == current.sourceLanguage.code &&
                    cp.segmentCount == totalLines
            }
            val translatedByIndex = LinkedHashMap<Int, String>(totalLines)
            val cleanTranslatedIndices = HashSet<Int>(totalLines)
            existingTrCheckpoint?.translatedByIndex?.forEach { (idx, trText) ->
                val srcText = refinedAsrSegments.getOrNull(idx)?.text.orEmpty()
                if (trText.isNotBlank() && srcText.isNotEmpty()) {
                    val report = TranslationQualityGuard.evaluate(
                        sourceText = srcText,
                        translatedText = trText,
                        sourceLanguage = current.sourceLanguage,
                        targetLanguage = current.targetLanguage,
                    )
                    if (!report.needsReview) {
                        translatedByIndex[idx] = trText
                        cleanTranslatedIndices.add(idx)
                    }
                }
            }

            val glossaryPairs = current.glossary.map { it.sourceTerm to it.targetTerm }
            val speakerProfileByLabel = current.speakerProfiles.associateBy { it.speakerLabel }
            val trContentCache = storage.loadTranslationContentCache(projectId)
            val pendingIndices = (0 until totalLines).filter { !translatedByIndex.containsKey(it) }
            val activeTranslationSignature = if (isOnlineTranslationActive && onlineCfg != null) {
                val modelKey = when (onlineCfg.provider) {
                    TranslationProvider.KILO_FREE -> "kilo:${onlineCfg.kiloModelId}"
                    TranslationProvider.AUTO_SMART -> if (hasGeminiKey) {
                        "auto:gemini:${onlineCfg.geminiModelId}"
                    } else {
                        "auto:kilo:${onlineCfg.kiloModelId}"
                    }
                    else -> "gemini:${onlineCfg.geminiModelId}"
                }
                "$modelKey|${onlineCfg.stylePreset.name}|${onlineCfg.customStyleInstruction.trim()}"
            } else {
                models.translationModelPath
            }
            val backendLabel = if (isOnlineTranslationActive && onlineCfg != null) {
                when (onlineCfg.provider) {
                    TranslationProvider.KILO_FREE -> "Kilo Free • ${onlineCfg.kiloModelId}"
                    TranslationProvider.AUTO_SMART -> if (hasGeminiKey) {
                        "Auto • Gemini (${onlineCfg.geminiModelId})"
                    } else {
                        "Auto • Kilo Free (${onlineCfg.kiloModelId})"
                    }
                    else -> "Gemini • ${onlineCfg.geminiModelId}"
                }
            } else if (useGpu) {
                "llama.cpp Vulkan"
            } else {
                "llama.cpp CPU"
            }
            updateProgress(
                projectId,
                PipelineProgress(
                    phase = PipelinePhase.TRANSLATE,
                    completedItems = translatedByIndex.size,
                    totalItems = totalLines,
                    fraction = if (totalLines > 0) translatedByIndex.size.toFloat() / totalLines.toFloat() else 1f,
                    backendLabel = backendLabel,
                    message = if (translatedByIndex.isEmpty()) {
                        "Đang dịch $totalLines câu sang tiếng Việt..."
                    } else {
                        "Đang tiếp tục dịch ${translatedByIndex.size} / $totalLines câu..."
                    },
                    currentSourceSnippet = pendingIndices.firstOrNull()?.let { idx ->
                        "#${idx + 1}: ${refinedAsrSegments[idx].text}"
                    }.orEmpty(),
                    currentTargetSnippet = "Đang chuẩn bị ngữ cảnh & từ điển...",
                    recentLogs = liveLogs.toList(),
                    startedAtEpochMs = phase1StartedAtMs,
                ),
            )

            val batchSize = if (isOnlineTranslationActive) 25 else 10
            var cacheMutated = false
            pendingIndices.chunked(batchSize).forEach { batchIndices ->
                if (isCancelled(projectId)) return@withContext markCancelled(projectId, current)
                val toTranslate = ArrayList<Triple<Int, String, TranslationContextCodec.LineContext?>>(batchIndices.size)
                val keyBySegIdx = HashMap<Int, String>(batchIndices.size)
                for (segIdx in batchIndices) {
                    val seg = refinedAsrSegments[segIdx]
                    val nextStart = refinedAsrSegments.getOrNull(segIdx + 1)?.startMs
                    val slotMs = AnchorTimeAligner.computeAvailableSlotMs(
                        segmentStartMs = seg.startMs,
                        segmentEndMs = seg.endMs,
                        nextActiveSegmentStartMs = nextStart,
                        totalVideoDurationMs = current.durationMs,
                    )
                    val syllableBudget = AnchorTimeAligner.computeSyllableBudget(
                        slotMs = slotMs,
                        maxSpeedCap = current.audioConfig.maxSpeedCap,
                    )
                    // Only feed verified Vietnamese lines as previous context to avoid domino drift.
                    val prevText = if ((segIdx - 1) in cleanTranslatedIndices) {
                        translatedByIndex[segIdx - 1]
                    } else {
                        refinedAsrSegments.getOrNull(segIdx - 1)?.text
                    }
                    val nextText = refinedAsrSegments.getOrNull(segIdx + 1)?.text
                    val speakerLabel = speakerLabelsByIndex[segIdx] ?: "SPK_0"
                    val pronouns = speakerProfileByLabel[speakerLabel]?.pronounPair?.trim()?.takeIf { it.isNotEmpty() }
                    val ctx = if (prevText != null || nextText != null || glossaryPairs.isNotEmpty() || pronouns != null) {
                        TranslationContextCodec.LineContext(
                            maxSyllables = syllableBudget,
                            prevContext = prevText,
                            nextContext = nextText,
                            glossary = glossaryPairs,
                            speakerPronouns = pronouns,
                        )
                    } else {
                        null
                    }
                    val cacheKey = buildTranslationCacheKey(
                        sourceText = seg.text,
                        sourceLang = current.sourceLanguage.code,
                        targetLang = current.targetLanguage.name,
                        context = ctx,
                        modelPath = activeTranslationSignature,
                    )
                    val cachedLine = trContentCache[cacheKey]?.takeIf { candidate ->
                        candidate.isNotBlank() && !TranslationQualityGuard.evaluate(
                            sourceText = seg.text,
                            translatedText = candidate,
                            sourceLanguage = current.sourceLanguage,
                            targetLanguage = current.targetLanguage,
                        ).needsReview
                    }
                    if (cachedLine != null) {
                        translatedByIndex[segIdx] = cachedLine
                        cleanTranslatedIndices.add(segIdx)
                        pushPhase1Log(
                            ProgressLogItem(
                                title = "#${segIdx + 1}: ${seg.text}",
                                detail = cachedLine,
                                badge = "Cache",
                            )
                        )
                    } else {
                        toTranslate.add(Triple(segIdx, seg.text, ctx))
                        keyBySegIdx[segIdx] = cacheKey
                    }
                }

                if (toTranslate.isNotEmpty()) {
                    val batchDoneBefore = translatedByIndex.size
                    val firstSegIdx = toTranslate.first().first
                    val lastSegIdx = toTranslate.last().first
                    val activeRangeLabel = if (firstSegIdx == lastSegIdx) {
                        "#${firstSegIdx + 1}"
                    } else {
                        "#${firstSegIdx + 1}–#${lastSegIdx + 1}"
                    }
                    updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.TRANSLATE,
                            completedItems = batchDoneBefore,
                            totalItems = totalLines,
                            fraction = if (totalLines > 0) batchDoneBefore.toFloat() / totalLines.toFloat() else 1f,
                            backendLabel = backendLabel,
                            message = "Đang dịch câu $activeRangeLabel / $totalLines...",
                            currentSourceSnippet = "[#${firstSegIdx + 1}] ${toTranslate.first().second}",
                            currentTargetSnippet = "AI đang suy luận cụm ${toTranslate.size} câu...",
                            recentLogs = liveLogs.toList(),
                            startedAtEpochMs = phase1StartedAtMs,
                        ),
                    )
                    val batchTranslated = translationEngine.translateBatch(
                        TranslationBatchRequest(
                            modelPath = models.translationModelPath,
                            sourceLanguage = current.sourceLanguage,
                            targetLanguage = current.targetLanguage,
                            sourceTexts = toTranslate.map { it.second },
                            numThreads = threads,
                            useGpu = useGpu,
                            lineContexts = toTranslate.map { it.third },
                        )
                    ) { doneInBatch, _ ->
                        val overallDone = (batchDoneBefore + doneInBatch).coerceAtMost(totalLines)
                        val activeIdx = toTranslate.getOrNull(doneInBatch.coerceAtMost(toTranslate.lastIndex))?.first ?: lastSegIdx
                        val activeSrc = refinedAsrSegments.getOrNull(activeIdx)?.text.orEmpty()
                        updateProgress(
                            projectId,
                            PipelineProgress(
                                phase = PipelinePhase.TRANSLATE,
                                completedItems = overallDone,
                                totalItems = totalLines,
                                fraction = if (totalLines > 0) overallDone.toFloat() / totalLines.toFloat() else 1f,
                                backendLabel = backendLabel,
                                message = "Đang dịch $overallDone / $totalLines câu...",
                                currentSourceSnippet = "[#${activeIdx + 1}] $activeSrc",
                                currentTargetSnippet = "Hoàn thành $overallDone / $totalLines câu",
                                recentLogs = liveLogs.toList(),
                                startedAtEpochMs = phase1StartedAtMs,
                            ),
                        )
                    }.getOrElse { err ->
                        return@withContext failOrCancel(projectId, current, err)
                    }

                    toTranslate.forEachIndexed { localIdx, (segIdx, srcText, _) ->
                        val out = batchTranslated.getOrElse(localIdx) { srcText }
                        translatedByIndex[segIdx] = out
                        val report = TranslationQualityGuard.evaluate(
                            sourceText = srcText,
                            translatedText = out,
                            sourceLanguage = current.sourceLanguage,
                            targetLanguage = current.targetLanguage,
                        )
                        pushPhase1Log(
                            ProgressLogItem(
                                title = "#${segIdx + 1}: $srcText",
                                detail = out,
                                badge = if (report.needsReview) "Cần rà" else "✓",
                                isWarning = report.needsReview,
                            )
                        )
                        if (!report.needsReview) {
                            cleanTranslatedIndices.add(segIdx)
                            keyBySegIdx[segIdx]?.let { key ->
                                trContentCache[key] = out
                                cacheMutated = true
                            }
                        }
                    }
                    val lastTranslatedIdx = toTranslate.last().first
                    val lastTranslatedOut = translatedByIndex[lastTranslatedIdx].orEmpty()
                    updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.TRANSLATE,
                            completedItems = translatedByIndex.size,
                            totalItems = totalLines,
                            fraction = if (totalLines > 0) translatedByIndex.size.toFloat() / totalLines.toFloat() else 1f,
                            backendLabel = backendLabel,
                            message = "Đã dịch ${translatedByIndex.size} / $totalLines câu...",
                            currentSourceSnippet = "[#${lastTranslatedIdx + 1}] ${toTranslate.last().second}",
                            currentTargetSnippet = lastTranslatedOut,
                            recentLogs = liveLogs.toList(),
                            startedAtEpochMs = phase1StartedAtMs,
                        ),
                    )
                }
                if (!isDeleted(projectId)) {
                    val cleanCheckpointMap = translatedByIndex.filterKeys { it in cleanTranslatedIndices }
                    storage.saveTranslationCheckpoint(
                        projectId,
                        TranslationCheckpointData(
                            sourceUriString = current.sourceUriString,
                            durationMs = current.durationMs,
                            sourceLanguageCode = current.sourceLanguage.code,
                            segmentCount = totalLines,
                            translatedByIndex = cleanCheckpointMap,
                        ),
                    )
                    if (cacheMutated) {
                        storage.saveTranslationContentCache(projectId, trContentCache)
                        cacheMutated = false
                    }
                }
            }

            val rawSegments = refinedAsrSegments.mapIndexed { idx, asr ->
                val trText = translatedByIndex[idx] ?: asr.text
                val quality = TranslationQualityGuard.evaluate(
                    sourceText = asr.text,
                    translatedText = trText,
                    sourceLanguage = current.sourceLanguage,
                    targetLanguage = current.targetLanguage,
                )
                DubSegment(
                    id = "${projectId}_seg_$idx",
                    index = idx,
                    startMs = asr.startMs,
                    endMs = asr.endMs,
                    sourceText = asr.text,
                    translatedText = trText,
                    speakerLabel = speakerLabelsByIndex[idx] ?: "SPK_0",
                    needsReview = quality.needsReview,
                    qualityNote = quality.summary,
                    confidence = quality.confidence,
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
            storage.clearPhase1Checkpoints(projectId)
            upsertProject(current)
            clearProgress(projectId)
            if (!isDeleted(projectId)) {
                pipelineNotifier.onPipelineSucceeded(
                    projectId = projectId,
                    title = current.title,
                    summary = "Đã dịch xong ${evaluated.size} câu thoại. Mở app để duyệt trước khi lồng tiếng.",
                )
            }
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
    ): Result<DubbingProject> = mutateProjectLocked(projectId) { proj ->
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

    override suspend fun updateSegmentSpeed(
        projectId: String,
        segmentId: String,
        speed: Float?,
    ): Result<DubbingProject> = mutateProjectLocked(projectId) { proj ->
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

    override suspend fun thumbnailAt(
        projectId: String,
        timeMs: Long,
        targetHeightPx: Int,
    ): Result<String> = withContext(dispatchers.io) {
        val proj = findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
        if (proj.sourceUriString.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Video source is empty."))
        }
        val bucketMs = ((timeMs.coerceAtLeast(0L) / 2_000L) * 2_000L)
            .coerceAtMost(proj.durationMs.coerceAtLeast(0L))
        val thumbsDir = File(storage.projectDir(projectId), "thumbs").apply { mkdirs() }
        val thumbFile = File(thumbsDir, "t_${bucketMs}.jpg")
        if (thumbFile.exists() && thumbFile.length() > 0L) {
            return@withContext Result.success(thumbFile.absolutePath)
        }
        thumbnailSemaphore.withPermit {
            if (thumbFile.exists() && thumbFile.length() > 0L) {
                return@withPermit Result.success(thumbFile.absolutePath)
            }
            mediaProcessor.extractThumbnail(
                videoUriString = proj.sourceUriString,
                timeMs = bucketMs,
                outputJpegPath = thumbFile.absolutePath,
                targetHeightPx = targetHeightPx,
            )
        }
    }

    override suspend fun updateSegmentSpeaker(
        projectId: String,
        segmentId: String,
        speakerLabel: String,
    ): Result<DubbingProject> = mutateProjectLocked(projectId) { proj ->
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

    override suspend fun updateSpeakerVoiceProfile(
        projectId: String,
        profile: SpeakerVoiceProfile,
    ): Result<DubbingProject> = mutateProjectLocked(projectId) { proj ->
        val existing = proj.speakerProfiles.filterNot { it.speakerLabel == profile.speakerLabel }
        Result.success(
            proj.copy(
                speakerProfiles = (existing + profile).sortedBy { it.speakerLabel },
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    override suspend fun updateGlossary(
        projectId: String,
        glossary: List<DubbingGlossaryEntry>,
    ): Result<DubbingProject> = mutateProjectLocked(projectId) { proj ->
        val cleaned = glossary.filter { it.sourceTerm.isNotBlank() && it.targetTerm.isNotBlank() }
        Result.success(
            proj.copy(
                glossary = cleaned,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    override suspend fun updatePronunciationDict(
        entries: List<PronunciationDictEntry>,
    ): Result<List<PronunciationDictEntry>> = withContext(dispatchers.io) {
        runCatching {
            val cleaned = entries.filter { it.source.isNotBlank() && it.replacement.isNotBlank() }
            val file = pronunciationDictFile
            file.parentFile?.mkdirs()
            val encoded = DictionaryJsonCodec.encodePronunciationDict(cleaned)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            _pronunciationDict.value = cleaned
            cleaned
        }
    }

    override suspend fun mergeWithNextSegment(projectId: String, segmentId: String): Result<DubbingProject> =
        mutateProjectLocked(projectId) { proj ->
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

    override suspend fun previewSegmentTts(projectId: String, segmentId: String): Result<String> =
        withContext(dispatchers.io) {
            val proj = findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
            val seg = proj.segments.firstOrNull { it.id == segmentId }
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy đoạn thoại."))
            if (seg.translatedText.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Nội dung tiếng Việt đang trống."))
            }
            val effectiveProfile = proj.speakerProfiles
                .firstOrNull { it.speakerLabel == seg.speakerLabel }
                ?.takeIf { it.hasExplicitVoiceOverride() }
            val effectiveEngineKind = effectiveProfile?.ttsEngineKind ?: proj.audioConfig.ttsEngineKind
            val effectivePackId = effectiveProfile?.ttsPackId?.takeIf { it.isNotBlank() } ?: proj.audioConfig.ttsPackId
            val effectiveSpeakerId = effectiveProfile?.speakerId ?: proj.audioConfig.speakerId
            val effectiveVoiceKey = (effectiveProfile?.voiceKey?.takeIf { it.isNotBlank() } ?: proj.audioConfig.voiceKey).orEmpty()
            val effectiveReferenceAudio = effectiveProfile?.referenceAudioPath.orEmpty()
            val nextStart = proj.segments.firstOrNull { it.index > seg.index && !it.isMuted && it.translatedText.isNotBlank() }?.startMs
            val prelimEval = AnchorTimeAligner.evaluateSegment(
                segment = seg,
                nextActiveSegmentStartMs = nextStart,
                maxSpeedCap = proj.audioConfig.maxSpeedCap,
                totalVideoDurationMs = proj.durationMs,
            )
            val previewSpeed = if (effectiveEngineKind == TtsEngineKind.PIPER) {
                (seg.speedOverride ?: prelimEval.recommendedSpeed).coerceIn(0.5f, maxOf(proj.audioConfig.maxSpeedCap, 2.0f))
            } else {
                (seg.speedOverride ?: proj.audioConfig.voiceTuning.speed).coerceIn(0.5f, 2.0f)
            }
            val dictRules = _pronunciationDict.value
            val normalizedText = prepareTextForTts(seg.translatedText, effectiveEngineKind, dictRules)
            synthesizeCachedPreview(
                engineKind = effectiveEngineKind,
                packId = effectivePackId,
                speakerId = effectiveSpeakerId,
                voiceKey = effectiveVoiceKey,
                referenceAudioPath = effectiveReferenceAudio,
                text = normalizedText,
                speed = previewSpeed,
                audioConfig = proj.audioConfig,
                dictRules = dictRules,
            )
        }

    override suspend fun previewVoiceTts(
        projectId: String,
        packId: String?,
        engineKind: TtsEngineKind,
        speakerId: Int,
        voiceKey: String,
        sampleText: String,
        audioConfig: DubbingAudioConfig,
    ): Result<String> = withContext(dispatchers.io) {
        val cleanText = sampleText.trim()
        if (cleanText.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Nội dung nghe thử trống."))
        }
        val dictRules = _pronunciationDict.value
        val normalizedText = prepareTextForTts(cleanText, engineKind, dictRules)
        synthesizeCachedPreview(
            engineKind = engineKind,
            packId = packId,
            speakerId = speakerId,
            voiceKey = voiceKey,
            referenceAudioPath = "",
            text = normalizedText,
            speed = audioConfig.voiceTuning.speed.coerceIn(0.5f, 2.0f),
            audioConfig = audioConfig,
            dictRules = dictRules,
        )
    }

    override suspend fun previewPronunciationTts(
        projectId: String,
        sourceText: String,
        replacementText: String,
        audioConfig: DubbingAudioConfig,
    ): Result<String> = withContext(dispatchers.io) {
        val target = replacementText.trim().ifBlank { sourceText.trim() }
        if (target.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Nội dung cách đọc trống."))
        }
        val normalizedText = prepareTextForTts(target, audioConfig.ttsEngineKind, emptyList())
        synthesizeCachedPreview(
            engineKind = audioConfig.ttsEngineKind,
            packId = audioConfig.ttsPackId,
            speakerId = audioConfig.speakerId,
            voiceKey = audioConfig.voiceKey.orEmpty(),
            referenceAudioPath = "",
            text = normalizedText,
            speed = audioConfig.voiceTuning.speed.coerceIn(0.5f, 2.0f),
            audioConfig = audioConfig,
            dictRules = emptyList(),
        )
    }

    private fun prepareTextForTts(
        rawText: String,
        engineKind: TtsEngineKind,
        dictRules: List<PronunciationDictEntry>,
    ): String {
        val clean = rawText.trim()
        if (clean.isEmpty()) return ""
        val prepared = if (engineKind == TtsEngineKind.VIENEU_TURBO || engineKind == TtsEngineKind.VIENEU_NANO) {
            VietnameseTtsNormalizer.applyPronunciationRulesOnly(clean, dictRules)
        } else {
            VietnameseTtsNormalizer.normalize(clean, dictRules)
        }
        return prepared.ifBlank { clean }
    }

    private suspend fun synthesizeCachedPreview(
        engineKind: TtsEngineKind,
        packId: String?,
        speakerId: Int,
        voiceKey: String,
        referenceAudioPath: String,
        text: String,
        speed: Float,
        audioConfig: DubbingAudioConfig,
        dictRules: List<PronunciationDictEntry>,
    ): Result<String> {
        val tuning = audioConfig.voiceTuning
        val dictHash = if (dictRules.isEmpty()) "nodict" else {
            dictRules.joinToString(";") { "${it.source}:${it.replacement}:${it.caseSensitive}" }.hashCode().toString(16)
        }
        val cacheKey = buildTtsCacheKey(
            text = text,
            speakerId = speakerId,
            engineKind = engineKind,
            nativeSpeed = speed,
            referenceAudioPath = referenceAudioPath,
            packId = packId.orEmpty(),
            voiceKey = voiceKey,
            dictHash = dictHash,
            tuning = tuning,
        )
        val cacheDir = File(context.cacheDir, "tts_preview_cache").apply { mkdirs() }
        val cachedWav = File(cacheDir, "preview_${cacheKey}.wav")
        if (cachedWav.exists() && cachedWav.length() > 44L) {
            return Result.success(cachedWav.absolutePath)
        }
        val ttsPaths = modelCatalog.resolveTtsModels(engineKind, packId).getOrElse {
            return Result.failure(it)
        }
        val hw = hardwareProbe.probe().getOrNull()
        val tmpWav = File(cacheDir, "preview_${cacheKey}.tmp.wav")
        val res = ttsEngine.synthesizeToWave(
            TtsSynthesizeRequest(
                modelPaths = ttsPaths,
                text = text,
                outputWavPath = tmpWav.absolutePath,
                speed = speed,
                noiseScale = tuning.noiseScale,
                noiseScaleW = tuning.noiseScaleW,
                pitchSemitones = tuning.pitchSemitones,
                temperature = tuning.temperature,
                topK = tuning.topK,
                topP = tuning.topP,
                repetitionPenalty = tuning.repetitionPenalty,
                useRefCodes = tuning.useRefCodes,
                nanoSteps = tuning.nanoSteps,
                nanoCfg = tuning.nanoCfg,
                nanoSway = tuning.nanoSway,
                speakerId = speakerId,
                voiceKey = voiceKey,
                referenceAudioPath = referenceAudioPath,
                cloningDir = nanoCloningDir.absolutePath,
                numThreads = hw?.recommendedThreads ?: 4,
                useGpu = (hw?.gpuSupported == true) && audioConfig.useGpuIfAvailable,
            )
        )
        return res.map { result ->
            val produced = File(result.wavPath)
            if (produced.absolutePath != cachedWav.absolutePath && produced.exists() && produced.length() > 44L) {
                if (cachedWav.exists()) cachedWav.delete()
                if (!produced.renameTo(cachedWav)) {
                    produced.copyTo(cachedWav, overwrite = true)
                    produced.delete()
                }
                cachedWav.absolutePath
            } else {
                result.wavPath
            }
        }
    }

    override suspend fun updateAudioConfig(
        projectId: String,
        config: DubbingAudioConfig,
    ): Result<DubbingProject> = mutateProjectLocked(projectId) { proj ->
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

    override suspend fun runPhase2DubAndRemux(projectId: String): Result<DubbingProject> =
        launchOrAwaitPipeline(projectId, PipelineJobPhase.PHASE2) {
            executePhase2(projectId)
        }

    private suspend fun executePhase2(projectId: String): Result<DubbingProject> =
        withContext(dispatchers.io) {
            cancelledIds.remove(projectId)
            val initial = findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
            val ttsPaths = modelCatalog.resolveTtsModels(
                initial.audioConfig.ttsEngineKind,
                initial.audioConfig.ttsPackId,
            ).getOrElse { err ->
                pipelineNotifier.onPipelineFailed(projectId, initial.title, err.message ?: "Thiếu model TTS Tiếng Việt.")
                return@withContext Result.failure(err)
            }
            val hw = hardwareProbe.probe().getOrNull()
            val threads = hw?.recommendedThreads ?: 4
            val useGpu = (hw?.gpuSupported == true) && initial.audioConfig.useGpuIfAvailable

            val prepared = promoteImportedToPrimary(initial)
            var current = prepared.copy(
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
            val updatedSegments = current.segments.toMutableList()
            val phase2StartedAtMs = System.currentTimeMillis()
            val phase2Logs = ArrayDeque<ProgressLogItem>()
            fun pushPhase2Log(item: ProgressLogItem) {
                phase2Logs.addFirst(item)
                while (phase2Logs.size > 6) phase2Logs.removeLast()
            }

            // Priority 3: Optional concise LLM pass for OVERFLOW segments before TTS synthesis.
            val overflowEntries = updatedSegments.mapIndexedNotNull { idx, seg ->
                if (seg.isMuted || seg.translatedText.isBlank() || seg.sourceText.isBlank()) return@mapIndexedNotNull null
                val nextStart = updatedSegments
                    .drop(idx + 1)
                    .firstOrNull { !it.isMuted && it.translatedText.isNotBlank() }
                    ?.startMs
                val eval = AnchorTimeAligner.evaluateSegment(
                    segment = seg,
                    nextActiveSegmentStartMs = nextStart,
                    maxSpeedCap = current.audioConfig.maxSpeedCap,
                    totalVideoDurationMs = current.durationMs,
                )
                if (eval.fitStatus == DurationFitStatus.OVERFLOW || eval.recommendedSpeed > 1.18f) idx to seg else null
            }
            if (overflowEntries.isNotEmpty() && !isCancelled(projectId)) {
                val isOnlineTranslationActive = settingsRepository?.settings?.value?.let {
                    when (it.onlineTranslation.provider) {
                        TranslationProvider.GEMINI_API -> it.hasGeminiApiKey
                        TranslationProvider.KILO_FREE,
                        TranslationProvider.AUTO_SMART,
                        -> true
                        TranslationProvider.OFFLINE_LLAMA,
                        TranslationProvider.FIREBASE_AI_LOGIC,
                        -> false
                    }
                } == true
                val translationModelPath = modelCatalog.resolvePhase1Models(
                    sourceLanguage = current.sourceLanguage,
                    requireOfflineTranslation = !isOnlineTranslationActive,
                ).getOrNull()?.translationModelPath.orEmpty()
                if (translationModelPath.isNotBlank() || isOnlineTranslationActive) {
                    updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.TTS_SYNTHESIS,
                            completedItems = 0,
                            totalItems = updatedSegments.count { !it.isMuted && it.translatedText.isNotBlank() }.coerceAtLeast(1),
                            fraction = 0f,
                            backendLabel = "Tối ưu câu dài",
                            message = "Đang rút gọn ${overflowEntries.size} câu bị tràn thời lượng...",
                            currentSourceSnippet = overflowEntries.first().second.translatedText,
                            currentTargetSnippet = "Dịch cô đọng ${overflowEntries.size} câu để đọc tự nhiên hơn...",
                            recentLogs = phase2Logs.toList(),
                            startedAtEpochMs = phase2StartedAtMs,
                        ),
                    )
                    val phase2Glossary = current.glossary.map { it.sourceTerm to it.targetTerm }
                    val phase2SpeakerProfiles = current.speakerProfiles.associateBy { it.speakerLabel }
                    val conciseContexts = overflowEntries.map { (segIdx, seg) ->
                        val nextStart = updatedSegments
                            .drop(segIdx + 1)
                            .firstOrNull { !it.isMuted && it.translatedText.isNotBlank() }
                            ?.startMs
                        val slotMs = AnchorTimeAligner.computeAvailableSlotMs(
                            segmentStartMs = seg.startMs,
                            segmentEndMs = seg.endMs,
                            nextActiveSegmentStartMs = nextStart,
                            totalVideoDurationMs = current.durationMs,
                        )
                        val sylBudget = AnchorTimeAligner.computeSyllableBudget(
                            slotMs = slotMs,
                            maxSpeedCap = current.audioConfig.maxSpeedCap,
                        )
                        val prevClean = updatedSegments.getOrNull(segIdx - 1)
                            ?.takeIf { !it.needsReview && it.translatedText.isNotBlank() }
                            ?.translatedText
                        val pronouns = phase2SpeakerProfiles[seg.speakerLabel]?.pronounPair?.trim()?.takeIf { it.isNotEmpty() }
                        TranslationContextCodec.LineContext(
                            maxSyllables = sylBudget,
                            prevContext = prevClean,
                            glossary = phase2Glossary,
                            speakerPronouns = pronouns,
                        )
                    }
                    val shortenedList = translationEngine.translateBatch(
                        TranslationBatchRequest(
                            modelPath = translationModelPath,
                            sourceLanguage = current.sourceLanguage,
                            targetLanguage = current.targetLanguage,
                            sourceTexts = overflowEntries.map { it.second.sourceText },
                            numThreads = threads,
                            useGpu = useGpu,
                            conciseMode = true,
                            lineContexts = conciseContexts,
                        )
                    ).getOrNull()
                    if (shortenedList != null) {
                        var acceptedCount = 0
                        overflowEntries.forEachIndexed { localIdx, (segIdx, seg) ->
                            val candidate = shortenedList.getOrNull(localIdx)?.trim().orEmpty()
                            val candidateReport = TranslationQualityGuard.evaluate(
                                sourceText = seg.sourceText,
                                translatedText = candidate,
                                sourceLanguage = current.sourceLanguage,
                                targetLanguage = current.targetLanguage,
                            )
                            if (isStrictlyShorterLine(candidate, seg.translatedText) && !candidateReport.needsReview) {
                                updatedSegments[segIdx] = seg.copy(
                                    translatedText = candidate,
                                    synthesizedAudioPath = null,
                                    needsReview = false,
                                    qualityNote = null,
                                    confidence = candidateReport.confidence,
                                )
                                pushPhase2Log(
                                    ProgressLogItem(
                                        title = "Rút gọn #${seg.index + 1}",
                                        detail = candidate,
                                        badge = "Ngắn hơn",
                                    )
                                )
                                acceptedCount++
                            }
                        }
                        if (acceptedCount > 0) {
                            val reevaluated = AnchorTimeAligner.evaluateAll(
                                segments = updatedSegments,
                                maxSpeedCap = current.audioConfig.maxSpeedCap,
                                totalVideoDurationMs = current.durationMs,
                            )
                            updatedSegments.clear()
                            updatedSegments.addAll(reevaluated)
                        }
                    }
                }
            }

            val speakerProfileMap = current.speakerProfiles.associateBy { it.speakerLabel }
            val activeSegments = updatedSegments.filter { !it.isMuted && it.translatedText.isNotBlank() }
            val placements = ArrayList<AudioTimelinePlacement>(activeSegments.size)
            val calibrationSamplesByVoice = HashMap<String, MutableList<Pair<String, Long>>>()
            val calibratedRateByVoice = HashMap<String, Double>()
            var lastPlacedEndMs: Long? = null

            val dictRules = _pronunciationDict.value
            val dictHash = if (dictRules.isEmpty()) "nodict" else {
                dictRules.joinToString(";") { "${it.source}:${it.replacement}:${it.caseSensitive}" }.hashCode().toString(16)
            }

            activeSegments.forEachIndexed { activeIdx, seg ->
                if (isCancelled(projectId)) return@withContext markCancelled(projectId, current)
                val nextStart = activeSegments.getOrNull(activeIdx + 1)?.startMs
                val speakerProfile = speakerProfileMap[seg.speakerLabel]?.takeIf { it.hasExplicitVoiceOverride() }
                val segEngineKind = speakerProfile?.ttsEngineKind ?: current.audioConfig.ttsEngineKind
                val segPackId = speakerProfile?.ttsPackId?.takeIf { it.isNotBlank() } ?: current.audioConfig.ttsPackId
                val segTtsPaths = if (
                    speakerProfile?.ttsPackId?.takeIf { it.isNotBlank() } != null && speakerProfile.ttsPackId != current.audioConfig.ttsPackId ||
                    speakerProfile?.ttsEngineKind != null && speakerProfile.ttsEngineKind != current.audioConfig.ttsEngineKind
                ) {
                    modelCatalog.resolveTtsModels(segEngineKind, segPackId).getOrNull() ?: ttsPaths
                } else {
                    ttsPaths
                }
                val effectiveSpeakerId = speakerProfile?.speakerId ?: current.audioConfig.speakerId
                val effectiveVoiceKey = (speakerProfile?.voiceKey?.takeIf { it.isNotBlank() } ?: current.audioConfig.voiceKey).orEmpty()
                val effectiveReferenceAudio = speakerProfile?.referenceAudioPath.orEmpty()
                val voiceRateKey = "${segTtsPaths.engineKind.name}:${segPackId.orEmpty()}:$effectiveSpeakerId:$effectiveVoiceKey:$effectiveReferenceAudio"
                val voiceMsPerSyllable = calibratedRateByVoice[voiceRateKey] ?: AnchorTimeAligner.MS_PER_SYLLABLE_NORMAL

                updateProgress(
                    projectId,
                    PipelineProgress(
                        phase = PipelinePhase.TTS_SYNTHESIS,
                        completedItems = activeIdx,
                        totalItems = activeSegments.size,
                        fraction = activeIdx.toFloat() / activeSegments.size.coerceAtLeast(1),
                        backendLabel = segTtsPaths.engineKind.displayName,
                        message = "Đang tổng hợp giọng Việt ${activeIdx + 1}/${activeSegments.size}...",
                        currentSourceSnippet = "#${seg.index + 1} • ${seg.speakerLabel} (${seg.sourceText})",
                        currentTargetSnippet = seg.translatedText,
                        recentLogs = phase2Logs.toList(),
                        startedAtEpochMs = phase2StartedAtMs,
                    ),
                )

                val prelimEval = AnchorTimeAligner.evaluateSegment(
                    segment = seg,
                    nextActiveSegmentStartMs = nextStart,
                    maxSpeedCap = current.audioConfig.maxSpeedCap,
                    totalVideoDurationMs = current.durationMs,
                    msPerSyllable = voiceMsPerSyllable,
                )
                val normalizedTtsText = prepareTextForTts(seg.translatedText, segTtsPaths.engineKind, dictRules)
                val tuning = current.audioConfig.voiceTuning
                val nativeSpeed = if (segTtsPaths.engineKind == TtsEngineKind.PIPER) {
                    (prelimEval.recommendedSpeed * tuning.speed).coerceIn(0.5f, maxOf(current.audioConfig.maxSpeedCap, tuning.speed))
                } else {
                    tuning.speed.coerceIn(0.5f, 2.0f)
                }
                val cacheKey = buildTtsCacheKey(
                    text = normalizedTtsText,
                    speakerId = effectiveSpeakerId,
                    engineKind = segTtsPaths.engineKind,
                    nativeSpeed = nativeSpeed,
                    referenceAudioPath = effectiveReferenceAudio,
                    packId = segPackId.orEmpty(),
                    voiceKey = effectiveVoiceKey,
                    dictHash = dictHash,
                    tuning = tuning,
                )
                val cachedWav = File(ttsDir, "seg_cache_${cacheKey}.wav")
                val cachedDurationMs = if (cachedWav.exists() && cachedWav.length() > 44L) {
                    runCatching { WavFileUtil.readHeader(cachedWav).durationMs }.getOrNull()?.takeIf { it > 0L }
                } else null

                val ttsResult = if (cachedDurationMs != null) {
                    TtsSynthesisResult(
                        wavPath = cachedWav.absolutePath,
                        sampleRate = WavFileUtil.readHeader(cachedWav).sampleRate,
                        durationMs = cachedDurationMs,
                        activeBackend = "${segTtsPaths.engineKind.displayName} (Cache)",
                    )
                } else {
                    ttsEngine.synthesizeToWave(
                        TtsSynthesizeRequest(
                            modelPaths = segTtsPaths,
                            text = normalizedTtsText,
                            outputWavPath = cachedWav.absolutePath,
                            speed = nativeSpeed,
                            noiseScale = tuning.noiseScale,
                            noiseScaleW = tuning.noiseScaleW,
                            pitchSemitones = tuning.pitchSemitones,
                            temperature = tuning.temperature,
                            topK = tuning.topK,
                            topP = tuning.topP,
                            repetitionPenalty = tuning.repetitionPenalty,
                            useRefCodes = tuning.useRefCodes,
                            nanoSteps = tuning.nanoSteps,
                            nanoCfg = tuning.nanoCfg,
                            nanoSway = tuning.nanoSway,
                            speakerId = effectiveSpeakerId,
                            voiceKey = effectiveVoiceKey,
                            referenceAudioPath = effectiveReferenceAudio,
                            cloningDir = nanoCloningDir.absolutePath,
                            numThreads = threads,
                            useGpu = useGpu,
                        )
                    ).getOrElse { err ->
                        return@withContext failOrCancel(projectId, current, err)
                    }
                }

                // Calibrate actual speaking rate per TTS voice normalized to 1.0x speed.
                val normalizedNormalSpeedMs = (ttsResult.durationMs * nativeSpeed).toLong()
                val voiceSamples = calibrationSamplesByVoice.getOrPut(voiceRateKey) { ArrayList() }
                voiceSamples.add(normalizedTtsText to normalizedNormalSpeedMs)
                calibratedRateByVoice[voiceRateKey] = AnchorTimeAligner.computeCalibratedMsPerSyllable(voiceSamples)

                // Avoid double speed-up for Piper: nativeSpeed already incorporates speedOverride.
                val postTtsSpeedOverride = if (segTtsPaths.engineKind == TtsEngineKind.PIPER) null else seg.speedOverride
                val placement = AnchorTimeAligner.planFinalPlacement(
                    segmentStartMs = seg.startMs,
                    segmentEndMs = seg.endMs,
                    nextActiveSegmentStartMs = nextStart,
                    synthesizedAudioMs = ttsResult.durationMs,
                    speedOverride = postTtsSpeedOverride,
                    maxSpeedCap = current.audioConfig.maxSpeedCap,
                    totalVideoDurationMs = current.durationMs,
                    prevActiveSegmentEndMs = lastPlacedEndMs,
                )

                val finalClipPath = if (abs(placement.timeStretchSpeed - 1.0f) > 0.03f) {
                    val stretchedFile = File(ttsDir, "seg_${seg.index}_${cacheKey}_aligned.wav")
                    mediaProcessor.timeStretchWav(
                        inputWavPath = ttsResult.wavPath,
                        outputWavPath = stretchedFile.absolutePath,
                        speed = placement.timeStretchSpeed,
                    ).getOrElse { err ->
                        return@withContext failOrCancel(projectId, current, err)
                    }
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
                val effectiveClipMs = (ttsResult.durationMs / placement.timeStretchSpeed.coerceAtLeast(1.0f)).toLong()
                    .coerceAtMost(placement.maxOutputDurationMs)
                lastPlacedEndMs = placement.anchorStartMs + effectiveClipMs

                val origIdx = updatedSegments.indexOfFirst { it.id == seg.id }
                if (origIdx >= 0) {
                    updatedSegments[origIdx] = updatedSegments[origIdx].copy(synthesizedAudioPath = finalClipPath)
                }
                val speedTag = when {
                    cachedDurationMs != null && abs(placement.timeStretchSpeed - 1.0f) <= 0.03f -> "Cache"
                    abs(placement.timeStretchSpeed - 1.0f) > 0.03f -> String.format(Locale.US, "%.2fx", placement.timeStretchSpeed)
                    else -> "1.0x"
                }
                pushPhase2Log(
                    ProgressLogItem(
                        title = "#${seg.index + 1} • ${seg.speakerLabel}",
                        detail = seg.translatedText,
                        badge = speedTag,
                    )
                )
            }

            // Refresh estimated durations & fit badges with the average calibrated speaking rate
            val calibrationSamples = calibrationSamplesByVoice.values.flatten()
            val calibratedMsPerSyllable = AnchorTimeAligner.computeCalibratedMsPerSyllable(calibrationSamples)
            if (calibrationSamples.size >= 3) {
                val calibratedList = AnchorTimeAligner.evaluateAll(
                    segments = updatedSegments,
                    maxSpeedCap = current.audioConfig.maxSpeedCap,
                    totalVideoDurationMs = current.durationMs,
                    msPerSyllable = calibratedMsPerSyllable,
                )
                updatedSegments.clear()
                updatedSegments.addAll(calibratedList)
            }

            // Release TTS model from RAM before mixing & remuxing
            ttsEngine.release()
            if (isCancelled(projectId)) return@withContext markCancelled(projectId, current)

            val mixedWav = File(workDir, "dubbed_mix.wav")
            val accompanimentFile = current.accompanimentStemPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 44L }
            val mixBaseWav = accompanimentFile ?: origMixWav
            val isStemMix = accompanimentFile != null
            updateProgress(
                projectId,
                PipelineProgress(
                    phase = PipelinePhase.AUDIO_MIX_REMUX,
                    completedItems = 0,
                    totalItems = 2,
                    fraction = 0.25f,
                    backendLabel = "AudioMixer",
                    message = if (isStemMix) "Đang trộn giọng lồng lên nhạc nền đã tách..." else "Đang trộn âm thanh & auto-ducking...",
                    currentSourceSnippet = "Ghép ${placements.size} đoạn lồng tiếng",
                    currentTargetSnippet = "Cân bằng âm lượng & mượt đoạn nối...",
                    recentLogs = phase2Logs.toList(),
                    startedAtEpochMs = phase2StartedAtMs,
                ),
            )
            mediaProcessor.mixDubbedTrack(
                originalWavPath = mixBaseWav.absolutePath,
                placements = placements,
                originalVolume = if (isStemMix) maxOf(current.audioConfig.originalVolume, 0.85f) else current.audioConfig.originalVolume,
                autoDucking = current.audioConfig.autoDucking && !isStemMix,
                outputWavPath = mixedWav.absolutePath,
                isAccompanimentStem = isStemMix,
            ) { mixFrac ->
                updateProgress(
                    projectId,
                    PipelineProgress(
                        phase = PipelinePhase.AUDIO_MIX_REMUX,
                        completedItems = 0,
                        totalItems = 2,
                        fraction = mixFrac * 0.5f,
                        backendLabel = "AudioMixer",
                        message = "Đang trộn âm thanh...",
                        currentSourceSnippet = "Mix ${placements.size} câu lồng tiếng",
                        currentTargetSnippet = "Đang xử lý âm thanh (${(mixFrac * 100f).toInt()}%)...",
                        recentLogs = phase2Logs.toList(),
                        startedAtEpochMs = phase2StartedAtMs,
                    ),
                )
            }.getOrElse { err ->
                return@withContext failOrCancel(projectId, current, err)
            }

            pushPhase2Log(ProgressLogItem("Trộn âm thanh", "Hoàn tất mix ${placements.size} câu lồng tiếng", "OK"))
            val outputMp4 = File(workDir, "NexoTransV_${current.id}.mp4")
            updateProgress(
                projectId,
                PipelineProgress(
                    phase = PipelinePhase.AUDIO_MIX_REMUX,
                    completedItems = 1,
                    totalItems = 2,
                    fraction = 0.65f,
                    backendLabel = "Fast Remux",
                    message = "Đang đóng gói video (giữ nguyên video track)...",
                    currentSourceSnippet = current.title,
                    currentTargetSnippet = "Đang ghép luồng video + âm thanh mới vào MP4...",
                    recentLogs = phase2Logs.toList(),
                    startedAtEpochMs = phase2StartedAtMs,
                ),
            )
            mediaProcessor.remuxVideoWithAudio(
                videoUriString = current.sourceUriString,
                mixedAudioWavPath = mixedWav.absolutePath,
                outputMp4Path = outputMp4.absolutePath,
            ) { remuxFrac ->
                updateProgress(
                    projectId,
                    PipelineProgress(
                        phase = PipelinePhase.AUDIO_MIX_REMUX,
                        completedItems = 1,
                        totalItems = 2,
                        fraction = 0.5f + remuxFrac * 0.5f,
                        backendLabel = "Fast Remux",
                        message = "Đang xuất video...",
                        currentSourceSnippet = current.title,
                        currentTargetSnippet = "Đóng gói MP4 (${(remuxFrac * 100f).toInt()}%)...",
                        recentLogs = phase2Logs.toList(),
                        startedAtEpochMs = phase2StartedAtMs,
                    ),
                )
            }.getOrElse { err ->
                return@withContext failOrCancel(projectId, current, err)
            }

            val srtPath = if (current.audioConfig.exportSrt) {
                val srtFile = File(workDir, "NexoTransV_${current.id}.srt")
                srtFile.writeText(
                    SrtExporter.toSrt(
                        segments = updatedSegments,
                        includeSourceBilingual = current.audioConfig.exportSrtBilingual,
                    ),
                    Charsets.UTF_8,
                )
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

    override suspend fun exportSrtToDevice(
        projectId: String,
        bilingual: Boolean?,
    ): Result<String> = withContext(dispatchers.io) {
        val proj = findProject(projectId)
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

    override suspend fun exportSourceSrtToDevice(
        projectId: String,
    ): Result<String> = withContext(dispatchers.io) {
        val proj = findProject(projectId)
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

    override suspend fun importSubtitlesFromSrt(
        projectId: String,
        srtContent: String,
    ): Result<DubbingProject> = mutateProjectLocked(projectId) { proj ->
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

    override suspend fun clearSubtitleLane(
        projectId: String,
        lane: SubtitleLane,
    ): Result<DubbingProject> = mutateProjectLocked(projectId) { proj ->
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

    override suspend fun commitPrimarySubtitleLane(
        projectId: String,
    ): Result<DubbingProject> = mutateProjectLocked(projectId) { proj ->
        when {
            proj.importedSegments.isNotEmpty() -> {
                val promoted = promoteImportedToPrimary(proj)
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

    override suspend fun retranslateSegments(
        projectId: String,
        segmentIds: Set<String>,
        providerOverride: TranslationProvider?,
        customInstruction: String?,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        if (segmentIds.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Chưa chọn câu phụ đề nào để dịch lại."))
        }
        val initial = findProject(projectId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
        if (initial.segments.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Dự án chưa có phụ đề để dịch lại."))
        }
        val selectedIndices = initial.segments.mapIndexedNotNull { idx, seg ->
            if (seg.id in segmentIds) idx else null
        }
        if (selectedIndices.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Không tìm thấy câu phụ đề đã chọn."))
        }

        val appSettings = settingsRepository?.settings?.value
        val onlineCfg = appSettings?.onlineTranslation
        val hasGeminiKey = appSettings?.hasGeminiApiKey == true
        val effectiveProvider = providerOverride ?: onlineCfg?.provider ?: TranslationProvider.OFFLINE_LLAMA
        val useOnlineBackend = when (effectiveProvider) {
            TranslationProvider.GEMINI_API,
            TranslationProvider.KILO_FREE,
            TranslationProvider.AUTO_SMART,
            -> true
            TranslationProvider.OFFLINE_LLAMA,
            TranslationProvider.FIREBASE_AI_LOGIC,
            -> false
        }
        val translationModelPath = modelCatalog.resolvePhase1Models(
            sourceLanguage = initial.sourceLanguage,
            requireOfflineTranslation = !useOnlineBackend,
        ).getOrElse { err ->
            if (useOnlineBackend) {
                com.nexo.transvideo.feature.models.api.ResolvedPhase1Models("", "", "", "", "")
            } else {
                return@withContext Result.failure(err)
            }
        }.translationModelPath

        val hw = hardwareProbe.probe().getOrNull()
        val threads = hw?.recommendedThreads ?: 4
        val useGpu = (hw?.gpuSupported == true) && initial.audioConfig.useGpuIfAvailable

        cancelledIds.remove(projectId)
        val startedAtMs = System.currentTimeMillis()
        val backendLabel = when {
            effectiveProvider == TranslationProvider.KILO_FREE ->
                "Kilo Free • ${onlineCfg?.kiloModelId ?: OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID}"
            effectiveProvider == TranslationProvider.AUTO_SMART ->
                if (hasGeminiKey) {
                    "Auto • Gemini (${onlineCfg?.geminiModelId ?: "Online"})"
                } else {
                    "Auto • Kilo Free (${onlineCfg?.kiloModelId ?: OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID})"
                }
            effectiveProvider == TranslationProvider.GEMINI_API ->
                "Gemini • ${onlineCfg?.geminiModelId ?: "Online"}"
            useGpu -> "llama.cpp Vulkan"
            else -> "llama.cpp CPU"
        }

        val totalSelected = selectedIndices.size
        updateProgress(
            projectId,
            PipelineProgress(
                phase = PipelinePhase.TRANSLATE,
                completedItems = 0,
                totalItems = totalSelected,
                fraction = 0f,
                backendLabel = backendLabel,
                message = "Đang dịch lại $totalSelected câu đã chọn...",
                currentSourceSnippet = initial.segments[selectedIndices.first()].sourceText,
                currentTargetSnippet = "Giữ nguyên ngữ cảnh các câu lân cận...",
                startedAtEpochMs = startedAtMs,
            ),
        )

        val glossaryPairs = initial.glossary.map { it.sourceTerm to it.targetTerm }
        val speakerProfiles = initial.speakerProfiles.associateBy { it.speakerLabel }

        val firstIdx = selectedIndices.first()
        val lastIdx = selectedIndices.last()
        val contextBefore = ((firstIdx - 3).coerceAtLeast(0) until firstIdx)
            .mapNotNull { idx ->
                val seg = initial.segments[idx]
                seg.translatedText.ifBlank { seg.sourceText }.takeIf { it.isNotBlank() }
            }
        val contextAfter = ((lastIdx + 1)..(lastIdx + 2).coerceAtMost(initial.segments.lastIndex))
            .mapNotNull { idx ->
                val seg = initial.segments[idx]
                seg.translatedText.ifBlank { seg.sourceText }.takeIf { it.isNotBlank() }
            }

        val sourceTexts = selectedIndices.map { idx ->
            val seg = initial.segments[idx]
            seg.sourceText.ifBlank { seg.translatedText }
        }
        val contexts = selectedIndices.map { idx ->
            val seg = initial.segments[idx]
            val nextStart = initial.segments.getOrNull(idx + 1)?.startMs
            val slotMs = AnchorTimeAligner.computeAvailableSlotMs(
                segmentStartMs = seg.startMs,
                segmentEndMs = seg.endMs,
                nextActiveSegmentStartMs = nextStart,
                totalVideoDurationMs = initial.durationMs,
            )
            val syllableBudget = AnchorTimeAligner.computeSyllableBudget(
                slotMs = slotMs,
                maxSpeedCap = initial.audioConfig.maxSpeedCap,
            )
            val prevLine = initial.segments.getOrNull(idx - 1)
                ?.let { it.translatedText.ifBlank { it.sourceText } }
                ?.takeIf { it.isNotBlank() }
            val nextLine = initial.segments.getOrNull(idx + 1)
                ?.let { it.translatedText.ifBlank { it.sourceText } }
                ?.takeIf { it.isNotBlank() }
            val pronouns = speakerProfiles[seg.speakerLabel]?.pronounPair?.trim()?.takeIf { it.isNotEmpty() }
            TranslationContextCodec.LineContext(
                maxSyllables = syllableBudget,
                prevContext = prevLine,
                nextContext = nextLine,
                glossary = glossaryPairs,
                speakerPronouns = pronouns,
            )
        }

        val translatedResult = translationEngine.translateBatch(
            TranslationBatchRequest(
                modelPath = translationModelPath,
                sourceLanguage = initial.sourceLanguage,
                targetLanguage = initial.targetLanguage,
                sourceTexts = sourceTexts,
                numThreads = threads,
                useGpu = useGpu,
                lineContexts = contexts,
                providerOverride = providerOverride,
                customInstruction = customInstruction?.trim()?.takeIf { it.isNotEmpty() },
                surroundingContextBefore = contextBefore,
                surroundingContextAfter = contextAfter,
            )
        ) { done, total ->
            updateProgress(
                projectId,
                PipelineProgress(
                    phase = PipelinePhase.TRANSLATE,
                    completedItems = done,
                    totalItems = total,
                    fraction = if (total > 0) done.toFloat() / total.toFloat() else 1f,
                    backendLabel = backendLabel,
                    message = "Đang dịch lại $done / $total câu đã chọn...",
                    currentTargetSnippet = "Hoàn thành $done / $total câu",
                    startedAtEpochMs = startedAtMs,
                ),
            )
        }

        clearProgress(projectId)
        val newTranslations = translatedResult.getOrElse { err ->
            return@withContext Result.failure(err)
        }

        val byId = HashMap<String, String>(selectedIndices.size)
        selectedIndices.forEachIndexed { localIdx, segIdx ->
            val seg = initial.segments[segIdx]
            val candidate = newTranslations.getOrNull(localIdx)?.trim().orEmpty()
            if (candidate.isNotEmpty()) {
                byId[seg.id] = candidate
            }
        }

        mutateProjectLocked(projectId) { latest ->
            val updatedList = latest.segments.map { seg ->
                val fresh = byId[seg.id]
                if (fresh == null) {
                    seg
                } else {
                    val report = TranslationQualityGuard.evaluate(
                        sourceText = seg.sourceText.ifBlank { fresh },
                        translatedText = fresh,
                        sourceLanguage = latest.sourceLanguage,
                        targetLanguage = latest.targetLanguage,
                    )
                    seg.copy(
                        translatedText = fresh,
                        synthesizedAudioPath = null,
                        needsReview = report.needsReview,
                        qualityNote = report.summary,
                        confidence = report.confidence,
                    )
                }
            }
            val evaluated = AnchorTimeAligner.evaluateAll(
                segments = updatedList,
                maxSpeedCap = latest.audioConfig.maxSpeedCap,
                totalVideoDurationMs = latest.durationMs,
            )
            val nextStage = if (latest.stage == ProjectStage.SUBTITLES_READY) {
                ProjectStage.REVIEW_READY
            } else {
                latest.stage
            }
            Result.success(
                latest.copy(
                    segments = evaluated,
                    stage = nextStage,
                    lastError = null,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
            )
        }
    }

    private fun promoteImportedToPrimary(proj: DubbingProject): DubbingProject {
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

    override suspend fun deleteProject(projectId: String): Result<Unit> =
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

    override fun cancelActivePipeline(projectId: String) {
        cancelledIds.add(projectId)
        val runningJob = synchronized(activeJobsLock) { activeJobs[projectId]?.deferred }
        runningJob?.cancel()
        mediaProcessor.cancel()
        vadAsrEngine.cancel()
        translationEngine.cancel()
        ttsEngine.cancel()
    }

    private fun isCancelled(projectId: String): Boolean =
        cancelledIds.contains(projectId) || deletedIds.contains(projectId)

    private fun isDeleted(projectId: String): Boolean = deletedIds.contains(projectId)

    private fun markCancelled(projectId: String, current: DubbingProject): Result<DubbingProject> {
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
        if (!isDeleted(projectId)) {
            pipelineNotifier.onPipelineFailed(projectId, current.title, message)
        }
        return Result.failure(error)
    }

    private fun findProject(projectId: String): DubbingProject? =
        _projects.value.firstOrNull { it.id == projectId }

    private fun upsertProject(project: DubbingProject) {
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

    private fun progressFlow(projectId: String): MutableStateFlow<PipelineProgress?> =
        progressMap.getOrPut(projectId) { MutableStateFlow(null) }

    private fun waveformFlow(projectId: String): MutableStateFlow<List<Float>> =
        waveformMap.getOrPut(projectId) { MutableStateFlow(emptyList()) }

    private fun updateProgress(projectId: String, progress: PipelineProgress) {
        if (isDeleted(projectId)) return
        progressFlow(projectId).value = progress
        findProject(projectId)?.let { proj ->
            pipelineNotifier.onPipelineProgress(projectId, proj.title, progress)
        }
    }

    private fun clearProgress(projectId: String) {
        progressFlow(projectId).value = null
    }

    private fun buildTranslationCacheKey(
        sourceText: String,
        sourceLang: String,
        targetLang: String,
        context: TranslationContextCodec.LineContext?,
        modelPath: String,
    ): String {
        val ctxPart = TranslationContextCodec.encodeLineWithContext(sourceText, context)
        val raw = "$modelPath|$sourceLang|$targetLang|$ctxPart"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }

    private fun buildTtsCacheKey(
        text: String,
        speakerId: Int,
        engineKind: TtsEngineKind,
        nativeSpeed: Float,
        referenceAudioPath: String = "",
        packId: String = "",
        voiceKey: String = "",
        dictHash: String = "nodict",
        tuning: com.nexo.transvideo.core.model.VoiceTuningParams = com.nexo.transvideo.core.model.VoiceTuningParams(),
    ): String {
        val roundedSpeed = String.format(Locale.US, "%.2f", nativeSpeed)
        val roundedPitch = String.format(Locale.US, "%.2f", tuning.pitchSemitones)
        val roundedNoise = String.format(Locale.US, "%.3f:%.3f", tuning.noiseScale, tuning.noiseScaleW)
        val roundedVieNeu = String.format(
            Locale.US,
            "%.2f:%d:%.2f:%.2f:%b|%d:%.1f:%.2f",
            tuning.temperature,
            tuning.topK,
            tuning.topP,
            tuning.repetitionPenalty,
            tuning.useRefCodes,
            tuning.nanoSteps,
            tuning.nanoCfg,
            tuning.nanoSway,
        )
        val raw = "${engineKind.name}|$packId|$speakerId|$voiceKey|$roundedSpeed|$roundedPitch|$roundedNoise|$roundedVieNeu|$dictHash|${referenceAudioPath.trim()}|${text.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }

    internal fun isStrictlyShorterLine(candidate: String, original: String): Boolean {
        val candTrim = candidate.trim()
        val origTrim = original.trim()
        if (candTrim.isEmpty() || origTrim.isEmpty()) return false
        val candWords = candTrim.split(Regex("\\s+")).count { it.isNotEmpty() }
        val origWords = origTrim.split(Regex("\\s+")).count { it.isNotEmpty() }
        if (candWords < origWords) return true
        return candWords == origWords && candTrim.length < origTrim.length
    }
}
