package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.SrtExporter
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.WavFileUtil
import com.nexo.transvideo.core.media.edit.OverlayBitmapRasterizer
import com.nexo.transvideo.core.media.edit.VideoEditGateway
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProgressLogItem
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.VocalMixMode
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.feature.dubbing.api.PipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.impl.JsonProjectStorage
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs

internal class Phase2DubRemuxRunner(
    private val storage: JsonProjectStorage,
    private val mediaProcessor: MediaProcessor,
    private val ttsEngine: TtsEngine,
    private val hardwareProbe: HardwareProbeGateway,
    private val modelCatalog: ModelCatalogRepository,
    private val dispatchers: DispatcherProvider,
    private val pipelineNotifier: PipelineLifecycleNotifier,
    private val state: DubbingStateCoordinator,
    private val voiceDict: DubbingVoiceDictManager,
    private val overflowRewriter: Phase2OverflowRewriter,
    private val videoEditGateway: VideoEditGateway? = null,
) {
    suspend fun execute(projectId: String): Result<DubbingProject> =
        withContext(dispatchers.io) {
            state.clearCancelled(projectId)
            val initial = state.findProject(projectId)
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

            val prepared = state.promoteImportedToPrimary(initial)
            var current = prepared.copy(
                stage = ProjectStage.DUBBING,
                lastError = null,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            state.upsertProject(current)
            pipelineNotifier.onPipelineStarted(projectId, current.title, "Đang lồng tiếng & xuất MP4")
            try {
                val workDir = storage.projectDir(projectId)
                val phase2StartedAtMs = System.currentTimeMillis()
                val phase2Logs = ArrayDeque<ProgressLogItem>()
                fun pushPhase2Log(item: ProgressLogItem) {
                    phase2Logs.addFirst(item)
                    while (phase2Logs.size > 12) phase2Logs.removeLast()
                }
                val initialActiveCount = current.segments.count { !it.isMuted && it.translatedText.isNotBlank() }.coerceAtLeast(1)
                val origMixWav = File(workDir, "audio/original_mix.wav")
                if (!origMixWav.exists()) {
                    val audioDir = File(workDir, "audio").apply { mkdirs() }
                    state.updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.TTS_SYNTHESIS,
                            completedItems = 0,
                            totalItems = initialActiveCount,
                            fraction = 0f,
                            backendLabel = "MediaCodec",
                            message = "Đang chuẩn bị âm thanh gốc (bỏ qua nhận dạng & dịch)...",
                            currentSourceSnippet = current.title,
                            currentTargetSnippet = "Giải mã luồng âm thanh gốc để trộn nhạc nền & dựng sóng âm...",
                            recentLogs = phase2Logs.toList(),
                            startedAtEpochMs = phase2StartedAtMs,
                        ),
                    )
                    val extracted = mediaProcessor.extractAudio(
                        current.resolveSourceUri() ?: current.sourceUriString,
                        audioDir.absolutePath,
                    ) { frac ->
                        val clamped = frac.coerceIn(0f, 1f)
                        state.updateProgress(
                            projectId,
                            PipelineProgress(
                                phase = PipelinePhase.TTS_SYNTHESIS,
                                completedItems = 0,
                                totalItems = initialActiveCount,
                                fraction = (clamped * 0.045f).coerceIn(0f, 0.045f),
                                backendLabel = "MediaCodec",
                                message = "Đang chuẩn bị âm thanh gốc (bỏ qua nhận dạng & dịch)...",
                                currentSourceSnippet = current.title,
                                currentTargetSnippet = "Đang tách âm thanh gốc (${(clamped * 100f).toInt()}%)...",
                                recentLogs = phase2Logs.toList(),
                                startedAtEpochMs = phase2StartedAtMs,
                            ),
                        )
                    }.getOrElse { return@withContext state.failOrCancel(projectId, current, it) }
                    storage.saveWaveform(projectId, extracted.waveformPeaks)
                    state.setWaveform(projectId, extracted.waveformPeaks)
                    pushPhase2Log(
                        ProgressLogItem(
                            "Chuẩn bị âm thanh",
                            "Đã tách âm thanh gốc (${extracted.waveformPeaks.size} mốc sóng âm)",
                            "OK",
                        )
                    )
                }

                val ttsDir = File(workDir, "tts").apply { mkdirs() }
                val updatedSegments = current.segments.toMutableList()
                fun checkpointSegments() {
                    current = current.copy(
                        segments = updatedSegments.toList(),
                        updatedAtEpochMs = System.currentTimeMillis(),
                    )
                    if (!state.isDeleted(projectId)) {
                        state.upsertProject(current)
                    }
                }
                state.updateProgress(
                    projectId,
                    PipelineProgress(
                        phase = PipelinePhase.TTS_SYNTHESIS,
                        completedItems = 0,
                        totalItems = initialActiveCount,
                        fraction = 0f,
                        backendLabel = ttsPaths.engineKind.displayName,
                        message = "Đang chuẩn bị tạo giọng lồng tiếng...",
                        currentSourceSnippet = current.title,
                        currentTargetSnippet = "Đang kiểm tra $initialActiveCount câu thoại...",
                        recentLogs = phase2Logs.toList(),
                        startedAtEpochMs = phase2StartedAtMs,
                    ),
                )

                // Optional concise LLM pass for OVERFLOW segments before TTS synthesis.
                val beforeRewrite = updatedSegments.toList()
                overflowRewriter.rewriteIfNeeded(
                    current = current,
                    updatedSegments = updatedSegments,
                    threads = threads,
                    useGpu = useGpu,
                    phase2StartedAtMs = phase2StartedAtMs,
                    pushLog = ::pushPhase2Log,
                    recentLogs = { phase2Logs.toList() },
                )
                if (updatedSegments != beforeRewrite) {
                    checkpointSegments()
                }

                val speakerProfileMap = current.speakerProfiles.associateBy { it.speakerLabel }
                val activeSegments = updatedSegments.filter { !it.isMuted && it.translatedText.isNotBlank() }
                val placements = ArrayList<AudioTimelinePlacement>(activeSegments.size)
                val calibrationSamplesByVoice = HashMap<String, MutableList<Pair<String, Long>>>()
                val calibratedRateByVoice = HashMap<String, Double>()
                var lastPlacedEndMs: Long? = null

                val dictRules = voiceDict.pronunciationDict.value
                val dictHash = DubbingTtsPreviewManager.hashPronunciationDict(dictRules)
                val resolvedPackPaths = HashMap<Pair<TtsEngineKind, String>, com.nexo.transvideo.core.speech.TtsModelPaths>()
                resolvedPackPaths[ttsPaths.engineKind to current.audioConfig.ttsPackId.orEmpty()] = ttsPaths

                data class PreparedTtsItem(
                    val activeIdx: Int,
                    val seg: com.nexo.transvideo.core.model.DubSegment,
                    val nextStart: Long?,
                    val segTtsPaths: com.nexo.transvideo.core.speech.TtsModelPaths,
                    val segPackId: String,
                    val effectiveSpeakerId: Int,
                    val effectiveVoiceKey: String,
                    val effectiveReferenceAudio: String,
                    val voiceRateKey: String,
                )

                val preparedItems = activeSegments.mapIndexed { activeIdx, seg ->
                    val nextStart = activeSegments.getOrNull(activeIdx + 1)?.startMs
                    val speakerProfile = speakerProfileMap[seg.speakerLabel]?.takeIf { it.hasExplicitVoiceOverride() }
                    val segEngineKind = speakerProfile?.ttsEngineKind ?: current.audioConfig.ttsEngineKind
                    val segPackId = speakerProfile?.ttsPackId?.takeIf { it.isNotBlank() } ?: current.audioConfig.ttsPackId.orEmpty()
                    val packKey = segEngineKind to segPackId
                    val segTtsPaths = resolvedPackPaths.getOrPut(packKey) {
                        if (
                            speakerProfile?.ttsPackId?.takeIf { it.isNotBlank() } != null && speakerProfile.ttsPackId != current.audioConfig.ttsPackId ||
                            speakerProfile?.ttsEngineKind != null && speakerProfile.ttsEngineKind != current.audioConfig.ttsEngineKind
                        ) {
                            modelCatalog.resolveTtsModels(segEngineKind, segPackId.ifBlank { null }).getOrNull() ?: ttsPaths
                        } else {
                            ttsPaths
                        }
                    }
                    val effectiveSpeakerId = speakerProfile?.speakerId ?: current.audioConfig.speakerId
                    val effectiveVoiceKey = (speakerProfile?.voiceKey?.takeIf { it.isNotBlank() } ?: current.audioConfig.voiceKey).orEmpty()
                    val effectiveReferenceAudio = speakerProfile?.referenceAudioPath.orEmpty()
                    val voiceRateKey = "${segTtsPaths.engineKind.name}:$segPackId:$effectiveSpeakerId:$effectiveVoiceKey:$effectiveReferenceAudio"
                    PreparedTtsItem(
                        activeIdx = activeIdx,
                        seg = seg,
                        nextStart = nextStart,
                        segTtsPaths = segTtsPaths,
                        segPackId = segPackId,
                        effectiveSpeakerId = effectiveSpeakerId,
                        effectiveVoiceKey = effectiveVoiceKey,
                        effectiveReferenceAudio = effectiveReferenceAudio,
                        voiceRateKey = voiceRateKey,
                    )
                }

                // Group synthesis by (engineKind, packId) so alternating speakers never evict/reload
                // cached TTS engines mid-run. Placement still runs strictly in chronological order.
                val synthesisOrder = preparedItems.sortedBy { "${it.segTtsPaths.engineKind.name}:${it.segPackId}" }
                data class SynthesizedItemResult(
                    val ttsResult: TtsSynthesisResult,
                    val normalizedTtsText: String,
                    val nativeSpeed: Float,
                    val cacheKey: String,
                    val wasCacheHit: Boolean,
                    val elapsedMs: Long,
                )
                val synthResultsByIdx = HashMap<Int, SynthesizedItemResult>(preparedItems.size)
                val tuning = current.audioConfig.voiceTuning

                synthesisOrder.forEachIndexed { synthStep, item ->
                    if (state.isCancelled(projectId)) {
                        checkpointSegments()
                        return@withContext state.markCancelled(projectId, current)
                    }
                    val seg = item.seg
                    val voiceMsPerSyllable = calibratedRateByVoice[item.voiceRateKey] ?: AnchorTimeAligner.MS_PER_SYLLABLE_NORMAL

                    val sourceSnippet = if (seg.sourceText.isNotBlank()) {
                        "#${seg.index + 1} • ${seg.speakerLabel} (${seg.sourceText})"
                    } else {
                        "#${seg.index + 1} • ${seg.speakerLabel}"
                    }
                    state.updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.TTS_SYNTHESIS,
                            completedItems = synthStep,
                            totalItems = activeSegments.size,
                            fraction = synthStep.toFloat() / activeSegments.size.coerceAtLeast(1),
                            backendLabel = item.segTtsPaths.engineKind.displayName,
                            message = "Đang tổng hợp giọng Việt ${synthStep + 1}/${activeSegments.size}...",
                            currentSourceSnippet = sourceSnippet,
                            currentTargetSnippet = seg.translatedText,
                            recentLogs = phase2Logs.toList(),
                            startedAtEpochMs = phase2StartedAtMs,
                        ),
                    )

                    val prelimEval = AnchorTimeAligner.evaluateSegment(
                        segment = seg,
                        nextActiveSegmentStartMs = item.nextStart,
                        maxSpeedCap = current.audioConfig.maxSpeedCap,
                        totalVideoDurationMs = current.durationMs,
                        msPerSyllable = voiceMsPerSyllable,
                    )
                    val normalizedTtsText = DubbingTtsPreviewManager.prepareTextForTts(
                        seg.translatedText,
                        item.segTtsPaths.engineKind,
                        dictRules,
                    )
                    val nativeSpeed = if (item.segTtsPaths.engineKind == TtsEngineKind.PIPER) {
                        (prelimEval.recommendedSpeed * tuning.speed).coerceIn(0.5f, maxOf(current.audioConfig.maxSpeedCap, tuning.speed))
                    } else {
                        tuning.speed.coerceIn(0.5f, 2.0f)
                    }
                    val cacheKey = DubbingTtsPreviewManager.buildTtsCacheKey(
                        text = normalizedTtsText,
                        speakerId = item.effectiveSpeakerId,
                        engineKind = item.segTtsPaths.engineKind,
                        nativeSpeed = nativeSpeed,
                        referenceAudioPath = item.effectiveReferenceAudio,
                        packId = item.segPackId,
                        voiceKey = item.effectiveVoiceKey,
                        dictHash = dictHash,
                        tuning = tuning,
                    )
                    val cachedWav = File(ttsDir, "seg_cache_${cacheKey}.wav")
                    val cachedHeader = if (cachedWav.exists() && cachedWav.length() > 44L) {
                        runCatching { WavFileUtil.readHeader(cachedWav) }.getOrNull()?.takeIf { it.durationMs > 0L }
                    } else null

                    val itemStartMs = System.currentTimeMillis()
                    val ttsResult = if (cachedHeader != null) {
                        TtsSynthesisResult(
                            wavPath = cachedWav.absolutePath,
                            sampleRate = cachedHeader.sampleRate,
                            durationMs = cachedHeader.durationMs,
                            activeBackend = "${item.segTtsPaths.engineKind.displayName} (Cache)",
                        )
                    } else {
                        ttsEngine.synthesizeToWave(
                            TtsSynthesizeRequest(
                                modelPaths = item.segTtsPaths,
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
                                speakerId = item.effectiveSpeakerId,
                                voiceKey = item.effectiveVoiceKey,
                                referenceAudioPath = item.effectiveReferenceAudio,
                                cloningDir = voiceDict.nanoCloningDir.absolutePath,
                                numThreads = threads,
                                useGpu = useGpu,
                            )
                        ).getOrElse { err ->
                            return@withContext state.failOrCancel(projectId, current, err)
                        }
                    }
                    val elapsedMs = (System.currentTimeMillis() - itemStartMs).coerceAtLeast(0L)

                    // Calibrate actual speaking rate per TTS voice normalized to 1.0x speed.
                    val normalizedNormalSpeedMs = (ttsResult.durationMs * nativeSpeed).toLong()
                    val voiceSamples = calibrationSamplesByVoice.getOrPut(item.voiceRateKey) { ArrayList() }
                    voiceSamples.add(normalizedTtsText to normalizedNormalSpeedMs)
                    calibratedRateByVoice[item.voiceRateKey] = AnchorTimeAligner.computeCalibratedMsPerSyllable(voiceSamples)

                    synthResultsByIdx[item.activeIdx] = SynthesizedItemResult(
                        ttsResult = ttsResult,
                        normalizedTtsText = normalizedTtsText,
                        nativeSpeed = nativeSpeed,
                        cacheKey = cacheKey,
                        wasCacheHit = cachedHeader != null,
                        elapsedMs = elapsedMs,
                    )
                    val synthOrigIdx = updatedSegments.indexOfFirst { it.id == seg.id }
                    if (synthOrigIdx >= 0) {
                        updatedSegments[synthOrigIdx] = updatedSegments[synthOrigIdx].copy(
                            synthesizedAudioPath = ttsResult.wavPath,
                        )
                    }
                    val synthBadge = if (cachedHeader != null) {
                        "Cache"
                    } else {
                        String.format(Locale.US, "%.1fs", elapsedMs / 1000.0)
                    }
                    pushPhase2Log(
                        ProgressLogItem(
                            title = "#${seg.index + 1} • ${seg.speakerLabel}",
                            detail = seg.translatedText,
                            badge = synthBadge,
                        )
                    )
                    val synthDone = synthStep + 1
                    if (synthDone % 5 == 0 || synthDone == activeSegments.size) {
                        checkpointSegments()
                    }
                    state.updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.TTS_SYNTHESIS,
                            completedItems = synthDone,
                            totalItems = activeSegments.size,
                            fraction = synthDone.toFloat() / activeSegments.size.coerceAtLeast(1),
                            backendLabel = item.segTtsPaths.engineKind.displayName,
                            message = "Đã tổng hợp giọng Việt $synthDone/${activeSegments.size}...",
                            currentSourceSnippet = sourceSnippet,
                            currentTargetSnippet = seg.translatedText,
                            recentLogs = phase2Logs.toList(),
                            startedAtEpochMs = phase2StartedAtMs,
                        ),
                    )
                }

                // Chronological alignment & time-stretch pass preserving exact timeline ordering.
                preparedItems.forEachIndexed { alignIdx, item ->
                    if (state.isCancelled(projectId)) {
                        checkpointSegments()
                        return@withContext state.markCancelled(projectId, current)
                    }
                    val seg = item.seg
                    val res = synthResultsByIdx.getValue(item.activeIdx)
                    val ttsResult = res.ttsResult
                    val postTtsSpeedOverride = if (item.segTtsPaths.engineKind == TtsEngineKind.PIPER) null else seg.speedOverride
                    val placement = AnchorTimeAligner.planFinalPlacement(
                        segmentStartMs = seg.startMs,
                        segmentEndMs = seg.endMs,
                        nextActiveSegmentStartMs = item.nextStart,
                        synthesizedAudioMs = ttsResult.durationMs,
                        speedOverride = postTtsSpeedOverride,
                        maxSpeedCap = current.audioConfig.maxSpeedCap,
                        totalVideoDurationMs = current.durationMs,
                        prevActiveSegmentEndMs = lastPlacedEndMs,
                    )

                    val isStretched = abs(placement.timeStretchSpeed - 1.0f) > 0.03f
                    val finalClipPath = if (isStretched) {
                        val stretchedFile = File(ttsDir, "seg_${seg.index}_${res.cacheKey}_aligned.wav")
                        if (stretchedFile.exists() && stretchedFile.length() > 44L) {
                            stretchedFile.absolutePath
                        } else {
                            mediaProcessor.timeStretchWav(
                                inputWavPath = ttsResult.wavPath,
                                outputWavPath = stretchedFile.absolutePath,
                                speed = placement.timeStretchSpeed,
                            ).getOrElse { err ->
                                checkpointSegments()
                                return@withContext state.failOrCancel(projectId, current, err)
                            }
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
                    if (isStretched) {
                        pushPhase2Log(
                            ProgressLogItem(
                                title = "Căn nhịp #${seg.index + 1} • ${seg.speakerLabel}",
                                detail = seg.translatedText,
                                badge = String.format(Locale.US, "%.2fx", placement.timeStretchSpeed),
                            )
                        )
                    }
                    val alignDone = alignIdx + 1
                    state.updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.TIME_ALIGN,
                            completedItems = alignDone,
                            totalItems = preparedItems.size,
                            fraction = alignDone.toFloat() / preparedItems.size.coerceAtLeast(1),
                            backendLabel = "AnchorAlign",
                            message = "Đang căn nhịp $alignDone/${preparedItems.size} câu...",
                            currentSourceSnippet = "#${seg.index + 1} • ${seg.speakerLabel}",
                            currentTargetSnippet = seg.translatedText,
                            recentLogs = phase2Logs.toList(),
                            startedAtEpochMs = phase2StartedAtMs,
                        ),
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

                // Persist synthesized & aligned segments immediately so cancelling during mix/export never loses TTS work.
                checkpointSegments()

                // Release TTS model from RAM before mixing & remuxing
                ttsEngine.release()
                if (state.isCancelled(projectId)) return@withContext state.markCancelled(projectId, current)

                val mixedWav = File(workDir, "dubbed_mix.wav")
                val mixSigFile = File(workDir, "dubbed_mix.sig")
                val accompanimentFile = current.accompanimentStemPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 44L }
                val vocalsFile = current.vocalsStemPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 44L }
                val effectiveMixMode = when {
                    accompanimentFile == null -> VocalMixMode.AUTO_DUCK
                    current.audioConfig.vocalMixMode == VocalMixMode.THREE_STEM_MIX -> VocalMixMode.THREE_STEM_MIX
                    current.audioConfig.vocalMixMode == VocalMixMode.KEEP_ACCOMPANIMENT ||
                        current.audioConfig.enableVocalSeparation -> VocalMixMode.KEEP_ACCOMPANIMENT
                    else -> VocalMixMode.AUTO_DUCK
                }
                val isStemMix = effectiveMixMode != VocalMixMode.AUTO_DUCK && accompanimentFile != null
                val mixBaseWav = if (isStemMix) accompanimentFile else origMixWav
                val mixOrigVol = when (effectiveMixMode) {
                    VocalMixMode.THREE_STEM_MIX -> current.audioConfig.originalVolume
                    VocalMixMode.KEEP_ACCOMPANIMENT -> maxOf(current.audioConfig.originalVolume, 0.85f)
                    VocalMixMode.AUTO_DUCK -> current.audioConfig.originalVolume
                }
                val mixVocalsPath = if (effectiveMixMode == VocalMixMode.THREE_STEM_MIX) vocalsFile?.absolutePath else null
                val mixVocalsVol = if (effectiveMixMode == VocalMixMode.THREE_STEM_MIX) current.audioConfig.originalVocalsVolume else 0f
                val mixSignature = buildString {
                    append(mixBaseWav.absolutePath).append(':').append(mixBaseWav.length()).append('|')
                    append(effectiveMixMode.name).append('|')
                    append(mixOrigVol).append('|').append(current.audioConfig.autoDucking && !isStemMix).append('|')
                    append(mixVocalsPath.orEmpty()).append(':').append(mixVocalsVol).append('|')
                    placements.forEach { p ->
                        val f = File(p.wavPath)
                        append(p.wavPath).append(':').append(f.length()).append('@')
                            .append(p.startMs).append('/').append(p.maxDurationMs).append('#').append(p.dubVolume).append(';')
                    }
                }.hashCode().toString()
                val canReuseMixedWav = mixedWav.exists() && mixedWav.length() > 44L &&
                    mixSigFile.exists() && runCatching { mixSigFile.readText().trim() == mixSignature }.getOrDefault(false)

                if (canReuseMixedWav) {
                    pushPhase2Log(ProgressLogItem("Trộn âm thanh", "Dùng lại bản mix đã lưu (${placements.size} câu)", "Cache"))
                } else {
                    state.updateProgress(
                        projectId,
                        PipelineProgress(
                            phase = PipelinePhase.AUDIO_MIX_REMUX,
                            completedItems = 0,
                            totalItems = 2,
                            fraction = 0.25f,
                            backendLabel = "AudioMixer",
                            message = when (effectiveMixMode) {
                                VocalMixMode.THREE_STEM_MIX -> "Đang trộn 3 kênh (Giọng Việt · Giọng gốc · Nhạc nền)..."
                                VocalMixMode.KEEP_ACCOMPANIMENT -> "Đang trộn giọng lồng lên nhạc nền đã tách..."
                                VocalMixMode.AUTO_DUCK -> "Đang trộn âm thanh & auto-ducking..."
                            },
                            currentSourceSnippet = "Ghép ${placements.size} đoạn lồng tiếng",
                            currentTargetSnippet = "Cân bằng âm lượng & mượt đoạn nối...",
                            recentLogs = phase2Logs.toList(),
                            startedAtEpochMs = phase2StartedAtMs,
                        ),
                    )
                    mediaProcessor.mixDubbedTrack(
                        originalWavPath = mixBaseWav.absolutePath,
                        placements = placements,
                        originalVolume = mixOrigVol,
                        autoDucking = current.audioConfig.autoDucking && !isStemMix,
                        outputWavPath = mixedWav.absolutePath,
                        isAccompanimentStem = isStemMix,
                        vocalsStemWavPath = mixVocalsPath,
                        vocalsStemVolume = mixVocalsVol,
                    ) { mixFrac ->
                        state.updateProgress(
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
                        return@withContext state.failOrCancel(projectId, current, err)
                    }
                    runCatching { mixSigFile.writeText(mixSignature) }
                    pushPhase2Log(ProgressLogItem("Trộn âm thanh", "Hoàn tất mix ${placements.size} câu lồng tiếng", "OK"))
                }
                if (state.isCancelled(projectId)) return@withContext state.markCancelled(projectId, current)
                val outputMp4 = File(workDir, "NexoTransV_${current.id}.mp4")
                state.updateProgress(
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
                val hasEdits = EditPlanBuilder.hasAnyEdits(current)
                val editGateway = videoEditGateway
                if (hasEdits && editGateway != null) {
                    val rawPlan = EditPlanBuilder.build(
                        project = current,
                        outputMp4Path = outputMp4.absolutePath,
                        audioWavOverridePath = mixedWav.absolutePath,
                    )
                    val editPlan = OverlayBitmapRasterizer.materializePlanOverlays(
                        plan = rawPlan,
                        overlaysDir = File(workDir, "overlays"),
                        revision = current.editRevision,
                    )
                    editGateway.renderVideo(editPlan) { renderFrac, stageLabel ->
                        state.updateProgress(
                            projectId,
                            PipelineProgress(
                                phase = PipelinePhase.AUDIO_MIX_REMUX,
                                completedItems = 1,
                                totalItems = 2,
                                fraction = 0.5f + renderFrac.coerceIn(0f, 1f) * 0.5f,
                                backendLabel = "VideoEdit",
                                message = "Đang xuất video đã dựng...",
                                currentSourceSnippet = current.title,
                                currentTargetSnippet = stageLabel.ifBlank { "Kết xuất MP4 (${(renderFrac * 100f).toInt()}%)..." },
                                recentLogs = phase2Logs.toList(),
                                startedAtEpochMs = phase2StartedAtMs,
                            ),
                        )
                    }.getOrElse { err ->
                        return@withContext state.failOrCancel(projectId, current, err)
                    }
                } else {
                    mediaProcessor.remuxVideoWithAudio(
                        videoUriString = current.resolveSourceUri() ?: current.sourceUriString,
                        mixedAudioWavPath = mixedWav.absolutePath,
                        outputMp4Path = outputMp4.absolutePath,
                    ) { remuxFrac ->
                        state.updateProgress(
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
                        return@withContext state.failOrCancel(projectId, current, err)
                    }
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
                state.upsertProject(current)
                state.clearProgress(projectId)
                pipelineNotifier.onPipelineSucceeded(
                    projectId = projectId,
                    title = current.title,
                    summary = "Xuất video lồng tiếng Tiếng Việt thành công!",
                )
                Result.success(current)
            } catch (ce: CancellationException) {
                state.markCancelled(projectId, current)
                throw ce
            } catch (t: Throwable) {
                return@withContext state.failOrCancel(projectId, current, t)
            }
        }
}
