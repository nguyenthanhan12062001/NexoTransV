package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.common.KaraokeTimingEstimator
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.TranslationContextCodec
import com.nexo.transvideo.core.common.TranslationQualityGuard
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProgressLogItem
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.RecognizedSpeechSegment
import com.nexo.transvideo.core.translate.TranslationBatchRequest
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.feature.dubbing.api.PipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.impl.JsonProjectStorage
import com.nexo.transvideo.feature.dubbing.impl.TranslationCheckpointData
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

internal class Phase1AnalyzeTranslateRunner(
    private val storage: JsonProjectStorage,
    private val translationEngine: TranslationEngine,
    private val hardwareProbe: HardwareProbeGateway,
    private val modelCatalog: ModelCatalogRepository,
    private val dispatchers: DispatcherProvider,
    private val pipelineNotifier: PipelineLifecycleNotifier,
    private val settingsRepository: SettingsRepository?,
    private val state: DubbingStateCoordinator,
    private val extractTranscribeRunner: Phase1ExtractTranscribeRunner,
) {
    suspend fun execute(projectId: String): Result<DubbingProject> =
        withContext(dispatchers.io) {
            state.clearCancelled(projectId)
            val initial = state.findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))

            // Priority rule: if user-imported subtitles exist, promote them immediately and never overwrite them.
            if (initial.importedSegments.isNotEmpty()) {
                val promoted = state.promoteImportedToPrimary(initial).copy(
                    stage = ProjectStage.REVIEW_READY,
                    lastError = null,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                state.upsertProject(promoted)
                state.clearProgress(projectId)
                if (!state.isDeleted(projectId)) {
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
            val isOnlineTranslationActive = DubbingTranslationSupport.isOnlineProviderActive(
                provider = onlineCfg?.provider,
                hasGeminiKey = hasGeminiKey,
            )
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
            state.upsertProject(current)
            pipelineNotifier.onPipelineStarted(
                projectId,
                current.title,
                if (resumeFromExtractedSubtitles) "Đang dịch phụ đề đã tách" else "Đang tách thoại & dịch video",
            )
            try {
                val workDir = storage.projectDir(projectId)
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
                    when (
                        val outcome = extractTranscribeRunner.run(
                            initialProject = current,
                            models = models,
                            threads = threads,
                            workDir = workDir,
                            phase1StartedAtMs = phase1StartedAtMs,
                            pushLog = ::pushPhase1Log,
                            recentLogs = { liveLogs.toList() },
                        )
                    ) {
                        is Phase1ExtractOutcome.Terminated -> return@withContext outcome.result
                        is Phase1ExtractOutcome.Ready -> {
                            current = outcome.project
                            refinedAsrSegments = outcome.segments
                            speakerLabelsByIndex.putAll(outcome.speakerLabelsByIndex)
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
                                wordTimings = KaraokeTimingEstimator.fromNativeTokens(
                                    tokens = asr.tokens,
                                    timestampsSec = asr.timestampsSec,
                                    segStartMs = asr.startMs,
                                    segEndMs = asr.endMs,
                                    fallbackText = asr.text,
                                ),
                            )
                        }
                        current = current.copy(
                            stage = ProjectStage.SUBTITLES_READY,
                            segments = extractedSegments,
                            lastError = null,
                            updatedAtEpochMs = System.currentTimeMillis(),
                        )
                        state.upsertProject(current)
                        state.clearProgress(projectId)
                        if (!state.isDeleted(projectId)) {
                            pipelineNotifier.onPipelineSucceeded(
                                projectId = projectId,
                                title = current.title,
                                summary = "Đã lấy ${extractedSegments.size} câu phụ đề gốc. Hãy xuất/nhập hoặc bấm Tiếp tục để dịch.",
                            )
                        }
                        return@withContext Result.success(current)
                    }
                }

                // Step 3: Duration-budgeted, context-aware AI Translation with per-batch checkpointing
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
                val activeTranslationSignature = DubbingTranslationSupport.buildTranslationSignature(
                    isOnlineActive = isOnlineTranslationActive,
                    onlineCfg = onlineCfg,
                    hasGeminiKey = hasGeminiKey,
                    offlineModelPath = models.translationModelPath,
                )
                val backendLabel = DubbingTranslationSupport.buildPhase1BackendLabel(
                    isOnlineActive = isOnlineTranslationActive,
                    onlineCfg = onlineCfg,
                    hasGeminiKey = hasGeminiKey,
                    useGpu = useGpu,
                )
                state.updateProgress(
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

                val batchSize = if (isOnlineTranslationActive) 20 else 10
                var cacheMutated = false
                pendingIndices.chunked(batchSize).forEach { batchIndices ->
                    if (state.isCancelled(projectId)) return@withContext state.markCancelled(projectId, current)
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
                        val ctx = if (prevText != null || nextText != null || glossaryPairs.isNotEmpty() || pronouns != null || speakerLabel.isNotBlank()) {
                            TranslationContextCodec.LineContext(
                                maxSyllables = syllableBudget,
                                prevContext = prevText,
                                nextContext = nextText,
                                glossary = glossaryPairs,
                                speakerPronouns = pronouns,
                                speakerLabel = speakerLabel,
                            )
                        } else {
                            null
                        }
                        val cacheKey = DubbingTranslationSupport.buildCacheKey(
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
                        state.updateProgress(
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
                        val surroundingBefore = ((firstSegIdx - 4).coerceAtLeast(0) until firstSegIdx)
                            .mapNotNull { idx ->
                                if (idx in cleanTranslatedIndices) {
                                    translatedByIndex[idx]
                                } else {
                                    null
                                }
                            }
                            .filter { it.isNotBlank() }
                        val surroundingAfter = ((lastSegIdx + 1)..(lastSegIdx + 2).coerceAtMost(totalLines - 1))
                            .mapNotNull { idx ->
                                refinedAsrSegments.getOrNull(idx)?.text?.takeIf { it.isNotBlank() }
                            }
                        val batchTranslated = translationEngine.translateBatch(
                            TranslationBatchRequest(
                                modelPath = models.translationModelPath,
                                sourceLanguage = current.sourceLanguage,
                                targetLanguage = current.targetLanguage,
                                sourceTexts = toTranslate.map { it.second },
                                numThreads = threads,
                                useGpu = useGpu,
                                lineContexts = toTranslate.map { it.third },
                                surroundingContextBefore = surroundingBefore,
                                surroundingContextAfter = surroundingAfter,
                            )
                        ) { doneInBatch, _ ->
                            val overallDone = (batchDoneBefore + doneInBatch).coerceAtMost(totalLines)
                            val activeIdx = toTranslate.getOrNull(doneInBatch.coerceAtMost(toTranslate.lastIndex))?.first ?: lastSegIdx
                            val activeSrc = refinedAsrSegments.getOrNull(activeIdx)?.text.orEmpty()
                            state.updateProgress(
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
                            return@withContext state.failOrCancel(projectId, current, err)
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
                        state.updateProgress(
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
                    if (!state.isDeleted(projectId)) {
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
                        wordTimings = if (trText.isNotBlank() && trText != asr.text) {
                            KaraokeTimingEstimator.estimateForSegment(trText, asr.startMs, asr.endMs)
                        } else {
                            KaraokeTimingEstimator.fromNativeTokens(
                                tokens = asr.tokens,
                                timestampsSec = asr.timestampsSec,
                                segStartMs = asr.startMs,
                                segEndMs = asr.endMs,
                                fallbackText = asr.text,
                            )
                        },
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
                state.upsertProject(current)
                state.clearProgress(projectId)
                if (!state.isDeleted(projectId)) {
                    pipelineNotifier.onPipelineSucceeded(
                        projectId = projectId,
                        title = current.title,
                        summary = "Đã dịch xong ${evaluated.size} câu thoại. Mở app để duyệt trước khi lồng tiếng.",
                    )
                }
                Result.success(current)
            } catch (ce: CancellationException) {
                state.markCancelled(projectId, current)
                throw ce
            } catch (t: Throwable) {
                return@withContext state.failOrCancel(projectId, current, t)
            }
        }
}
