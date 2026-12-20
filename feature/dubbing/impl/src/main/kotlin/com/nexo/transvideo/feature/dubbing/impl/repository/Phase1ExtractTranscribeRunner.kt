package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.AsrSegmentRefiner
import com.nexo.transvideo.core.common.OcrSubtitleCue
import com.nexo.transvideo.core.common.SubtitleOcrAligner
import com.nexo.transvideo.core.common.TimedSpeechCue
import com.nexo.transvideo.core.media.HardcodedSubtitleOcrGateway
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.StreamingAudioEngine
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProgressLogItem
import com.nexo.transvideo.core.speech.RecognizedSpeechSegment
import com.nexo.transvideo.core.speech.SpeakerDiarizationGateway
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.VadAsrRequest
import com.nexo.transvideo.core.speech.VocalSeparatorGateway
import com.nexo.transvideo.feature.dubbing.impl.AsrCheckpointData
import com.nexo.transvideo.feature.dubbing.impl.AsrCheckpointSegment
import com.nexo.transvideo.feature.dubbing.impl.JsonProjectStorage
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import java.io.File

internal sealed interface Phase1ExtractOutcome {
    data class Ready(
        val project: DubbingProject,
        val segments: List<RecognizedSpeechSegment>,
        val speakerLabelsByIndex: Map<Int, String>,
    ) : Phase1ExtractOutcome

    data class Terminated(
        val result: Result<DubbingProject>,
    ) : Phase1ExtractOutcome
}

internal class Phase1ExtractTranscribeRunner(
    private val storage: JsonProjectStorage,
    private val mediaProcessor: MediaProcessor,
    private val vadAsrEngine: VadAsrEngine,
    private val modelCatalog: ModelCatalogRepository,
    private val state: DubbingStateCoordinator,
    private val vocalSeparator: VocalSeparatorGateway?,
    private val diarizationGateway: SpeakerDiarizationGateway?,
    private val ocrGateway: HardcodedSubtitleOcrGateway?,
    private val asrCheckpointSchemaVersion: Int,
    private val isCachedAsrPcmPlausible: (Long, Long) -> Boolean,
) {
    suspend fun run(
        initialProject: DubbingProject,
        models: ResolvedPhase1Models,
        threads: Int,
        workDir: File,
        phase1StartedAtMs: Long,
        pushLog: (ProgressLogItem) -> Unit,
        recentLogs: () -> List<ProgressLogItem>,
    ): Phase1ExtractOutcome {
        val projectId = initialProject.id
        var current = initialProject
        val audioDir = File(workDir, "audio").apply { mkdirs() }
        val cachedAsrPcm = File(audioDir, "asr_16k_mono.pcm")
        val cachedOrigWav = File(audioDir, "original_mix.wav")

        // Step 1: Extract audio (reuse valid checkpointed audio only if PCM length matches video duration)
        val asrPcmPath: String
        val canReuseCachedAudio = cachedAsrPcm.exists() &&
            cachedOrigWav.exists() &&
            cachedOrigWav.length() > 44L &&
            isCachedAsrPcmPlausible(cachedAsrPcm.length(), current.durationMs)
        if (canReuseCachedAudio) {
            asrPcmPath = cachedAsrPcm.absolutePath
            pushLog(ProgressLogItem("Tách âm thanh", "Dùng lại PCM 16kHz đã lưu", "Cache"))
            state.updateProgress(
                projectId,
                PipelineProgress(
                    phase = PipelinePhase.EXTRACT_AUDIO,
                    completedItems = 1,
                    totalItems = 1,
                    fraction = 1f,
                    backendLabel = "Checkpoint",
                    message = "Đã dùng lại âm thanh gốc đã tách.",
                    recentLogs = recentLogs(),
                    startedAtEpochMs = phase1StartedAtMs,
                ),
            )
        } else {
            // Wipe stale PCM/ASR checkpoints so corrupted extraction never poisons a retry.
            runCatching { cachedAsrPcm.delete() }
            runCatching { cachedOrigWav.delete() }
            storage.clearPhase1Checkpoints(projectId)
            state.updateProgress(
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
                    recentLogs = recentLogs(),
                    startedAtEpochMs = phase1StartedAtMs,
                ),
            )
            val mainSourceUri = current.resolveSourceUri() ?: current.sourceUriString
            val extracted = mediaProcessor.extractAudio(mainSourceUri, audioDir.absolutePath) { frac ->
                state.updateProgress(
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
                        recentLogs = recentLogs(),
                        startedAtEpochMs = phase1StartedAtMs,
                    ),
                )
            }.getOrElse { err ->
                return Phase1ExtractOutcome.Terminated(state.failOrCancel(projectId, current, err))
            }

            storage.saveWaveform(projectId, extracted.waveformPeaks)
            state.setWaveform(projectId, extracted.waveformPeaks)
            asrPcmPath = extracted.asrPcm16kMonoPath
            pushLog(ProgressLogItem("Tách âm thanh", "Đã dựng ${extracted.waveformPeaks.size} mốc sóng âm", "OK"))
        }
        if (state.isCancelled(projectId)) {
            return Phase1ExtractOutcome.Terminated(state.markCancelled(projectId, current))
        }

        // Step 1b: Optional vocal/accompaniment stem separation (Direct-ORT Spleeter FP16 in :native)
        var effectiveAsrPcmPath = asrPcmPath
        if (current.audioConfig.wantsVocalSeparation && vocalSeparator != null) {
            val stemsDir = File(workDir, "stems").apply { mkdirs() }
            val cachedVocals = File(stemsDir, "vocals.wav")
            val cachedAccomp = File(stemsDir, "accompaniment.wav")
            val cachedVocalsPcm = File(stemsDir, "vocals_16k_mono.pcm")
            val hasValidCachedStems = cachedVocals.exists() && cachedVocals.length() > 44L &&
                cachedAccomp.exists() && cachedAccomp.length() > 44L

            val resolvedStems: Pair<String, String>? = if (hasValidCachedStems) {
                pushLog(ProgressLogItem("Tách giọng/nhạc nền", "Dùng lại stems đã tách", "Cache"))
                cachedVocals.absolutePath to cachedAccomp.absolutePath
            } else {
                val sepModelPath = modelCatalog.resolveVocalSeparatorModel().getOrNull()
                if (sepModelPath.isNullOrBlank()) {
                    pushLog(
                        ProgressLogItem(
                            title = "Tách giọng/nhạc nền",
                            detail = "Chưa tải model Spleeter — dùng Auto-Ducking",
                            badge = "Fallback",
                            isWarning = true,
                        )
                    )
                    null
                } else {
                    state.updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.VOCAL_SEPARATION,
                            completedItems = 0,
                            totalItems = 1,
                            fraction = 0.1f,
                            backendLabel = "Direct-ORT Spleeter",
                            message = "Đang tách giọng khỏi nhạc nền...",
                            currentSourceSnippet = "Âm thanh gốc (${current.durationMs / 1000}s)",
                            currentTargetSnippet = "Tách riêng kênh thoại & nhạc nền...",
                            recentLogs = recentLogs(),
                            startedAtEpochMs = phase1StartedAtMs,
                        ),
                    )
                    val sepRes = vocalSeparator.separateStems(
                        modelPath = sepModelPath,
                        inputWavPath = cachedOrigWav.absolutePath,
                        outputDir = stemsDir.absolutePath,
                        numThreads = threads,
                    )
                    val ok = sepRes.getOrNull()
                    if (ok != null && File(ok.accompanimentWavPath).exists() && File(ok.vocalsWavPath).exists()) {
                        pushLog(ProgressLogItem("Tách giọng/nhạc nền", "Đã tách 2 kênh (${ok.backendLabel})", "OK"))
                        ok.vocalsWavPath to ok.accompanimentWavPath
                    } else {
                        val reason = sepRes.exceptionOrNull()?.message ?: "Không tách được stems"
                        pushLog(
                            ProgressLogItem(
                                title = "Tách giọng/nhạc nền",
                                detail = "$reason — tự động dùng Auto-Ducking",
                                badge = "Fallback",
                                isWarning = true,
                            )
                        )
                        null
                    }
                }
            }

            if (resolvedStems != null) {
                val (vocalsPath, accompPath) = resolvedStems
                current = current.copy(
                    vocalsStemPath = vocalsPath,
                    accompanimentStemPath = accompPath,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                state.upsertProject(current)
                // Feed isolated vocal stem into ASR for cleaner transcription over loud BGM.
                val pcmSamples = runCatching {
                    if (cachedVocalsPcm.exists() && isCachedAsrPcmPlausible(cachedVocalsPcm.length(), current.durationMs)) {
                        cachedVocalsPcm.length() / 2L
                    } else {
                        StreamingAudioEngine.resampleWavToPcm16kMono(File(vocalsPath), cachedVocalsPcm)
                    }
                }.getOrDefault(0L)
                if (pcmSamples > 0L && cachedVocalsPcm.exists() && cachedVocalsPcm.length() > 0L) {
                    effectiveAsrPcmPath = cachedVocalsPcm.absolutePath
                }
            }
        }
        if (state.isCancelled(projectId)) {
            return Phase1ExtractOutcome.Terminated(state.markCancelled(projectId, current))
        }

        // Step 2: VAD + ASR (reuse checkpoint only if schema version and PCM byte length match)
        val currentPcmBytes = File(effectiveAsrPcmPath).length()
        val existingAsrCheckpoint = storage.loadAsrCheckpoint(projectId)?.takeIf { cp ->
            cp.schemaVersion >= asrCheckpointSchemaVersion &&
                cp.pcmBytes == currentPcmBytes &&
                cp.sourceUriString == current.sourceUriString &&
                cp.durationMs == current.durationMs &&
                cp.sourceLanguageCode == current.sourceLanguage.code &&
                cp.segments.isNotEmpty()
        }
        val asrSegments = if (existingAsrCheckpoint != null) {
            pushLog(ProgressLogItem("Nhận dạng ASR", "Khôi phục ${existingAsrCheckpoint.segments.size} đoạn thoại", "Cache"))
            state.updateProgress(
                projectId,
                PipelineProgress(
                    phase = PipelinePhase.VAD_ASR,
                    completedItems = 1,
                    totalItems = 1,
                    fraction = 1f,
                    backendLabel = "Checkpoint",
                    message = "Đã khôi phục ${existingAsrCheckpoint.segments.size} câu thoại đã nhận dạng.",
                    currentSourceSnippet = existingAsrCheckpoint.segments.firstOrNull()?.text.orEmpty(),
                    recentLogs = recentLogs(),
                    startedAtEpochMs = phase1StartedAtMs,
                ),
            )
            existingAsrCheckpoint.segments.map {
                RecognizedSpeechSegment(it.startMs, it.endMs, it.text, it.tokens, it.timestampsSec)
            }
        } else {
            state.updateProgress(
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
                    recentLogs = recentLogs(),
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
                    pcm16MonoPath = effectiveAsrPcmPath,
                    sampleRate = 16_000,
                    numThreads = threads,
                )
            ).getOrElse { err ->
                return Phase1ExtractOutcome.Terminated(state.failOrCancel(projectId, current, err))
            }
            val detected = AsrSegmentRefiner.refine(
                cues = rawDetected.map { TimedSpeechCue(it.startMs, it.endMs, it.text) },
                sourceLanguage = current.sourceLanguage,
            ).map { RecognizedSpeechSegment(it.startMs, it.endMs, it.text) }
                .ifEmpty { rawDetected }
            pushLog(
                ProgressLogItem(
                    title = "Tách thoại xong (${detected.size} câu)",
                    detail = detected.firstOrNull()?.text.orEmpty(),
                    badge = "ASR",
                )
            )
            if (detected.isNotEmpty() && !state.isDeleted(projectId)) {
                storage.saveAsrCheckpoint(
                    projectId,
                    AsrCheckpointData(
                        sourceUriString = current.sourceUriString,
                        durationMs = current.durationMs,
                        sourceLanguageCode = current.sourceLanguage.code,
                        segments = detected.map {
                            AsrCheckpointSegment(it.startMs, it.endMs, it.text, it.tokens, it.timestampsSec)
                        },
                        schemaVersion = asrCheckpointSchemaVersion,
                        pcmBytes = currentPcmBytes,
                    ),
                )
            }
            detected
        }

        if (state.isCancelled(projectId)) {
            return Phase1ExtractOutcome.Terminated(state.markCancelled(projectId, current))
        }
        if (asrSegments.isEmpty()) {
            return Phase1ExtractOutcome.Terminated(
                state.failOrCancel(
                    projectId,
                    current,
                    IllegalStateException("Không phát hiện được đoạn hội thoại nào trong video."),
                )
            )
        }

        // Step 2b: Optional hardcoded subtitle OCR reconciliation
        val refinedAsrSegments = if (
            current.audioConfig.enableHardcodedSubtitleOcr &&
            ocrGateway?.isAvailable == true
        ) {
            val ocrCues = ocrGateway.extractSubtitleCues(
                videoUriString = current.resolveSourceUri() ?: current.sourceUriString,
                durationMs = current.durationMs,
            ).getOrNull().orEmpty()
            if (ocrCues.isNotEmpty()) {
                SubtitleOcrAligner.alignAsrWithOcr(
                    asrCues = asrSegments.map { TimedSpeechCue(it.startMs, it.endMs, it.text) },
                    ocrCues = ocrCues.map { OcrSubtitleCue(it.startMs, it.endMs, it.text, it.confidence) },
                ).map { RecognizedSpeechSegment(it.startMs, it.endMs, it.text) }
            } else {
                asrSegments
            }
        } else {
            asrSegments
        }

        // Step 2c: Optional multi-speaker diarization
        val speakerLabelsByIndex = HashMap<Int, String>()
        if (current.audioConfig.enableMultiSpeakerDiarization && diarizationGateway != null) {
            val diarModels = modelCatalog.resolveDiarizationModels().getOrNull()
            if (diarModels != null) {
                val turns = diarizationGateway.diarize(
                    segmentationModelPath = diarModels.first,
                    embeddingModelPath = diarModels.second,
                    pcm16MonoPath = effectiveAsrPcmPath,
                    sampleRate = 16_000,
                    numThreads = threads,
                ).getOrNull().orEmpty()
                if (turns.isNotEmpty()) {
                    refinedAsrSegments.forEachIndexed { idx, seg ->
                        val bestTurn = turns.maxByOrNull { turn ->
                            (minOf(seg.endMs, turn.endMs) - maxOf(seg.startMs, turn.startMs)).coerceAtLeast(0L)
                        }
                        if (bestTurn != null) {
                            val overlap = minOf(seg.endMs, bestTurn.endMs) - maxOf(seg.startMs, bestTurn.startMs)
                            if (overlap > 0L) {
                                speakerLabelsByIndex[idx] = bestTurn.speakerLabel
                            }
                        }
                    }
                }
            }
        }

        return Phase1ExtractOutcome.Ready(
            project = current,
            segments = refinedAsrSegments,
            speakerLabelsByIndex = speakerLabelsByIndex,
        )
    }
}
