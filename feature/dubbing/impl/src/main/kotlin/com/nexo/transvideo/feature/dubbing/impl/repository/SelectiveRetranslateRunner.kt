package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.TranslationContextCodec
import com.nexo.transvideo.core.common.TranslationQualityGuard
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.translate.TranslationBatchRequest
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import kotlinx.coroutines.withContext

internal class SelectiveRetranslateRunner(
    private val translationEngine: TranslationEngine,
    private val hardwareProbe: HardwareProbeGateway,
    private val modelCatalog: ModelCatalogRepository,
    private val dispatchers: DispatcherProvider,
    private val settingsRepository: SettingsRepository?,
    private val state: DubbingStateCoordinator,
) {
    suspend fun retranslateSegments(
        projectId: String,
        segmentIds: Set<String>,
        providerOverride: TranslationProvider?,
        customInstruction: String?,
    ): Result<DubbingProject> = withContext(dispatchers.io) {
        if (segmentIds.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Chưa chọn câu phụ đề nào để dịch lại."))
        }
        val initial = state.findProject(projectId)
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
                ResolvedPhase1Models("", "", "", "", "")
            } else {
                return@withContext Result.failure(err)
            }
        }.translationModelPath

        val hw = hardwareProbe.probe().getOrNull()
        val threads = hw?.recommendedThreads ?: 4
        val useGpu = (hw?.gpuSupported == true) && initial.audioConfig.useGpuIfAvailable

        state.clearCancelled(projectId)
        val startedAtMs = System.currentTimeMillis()
        val backendLabel = DubbingTranslationSupport.buildBackendLabel(
            provider = effectiveProvider,
            onlineCfg = onlineCfg,
            hasGeminiKey = hasGeminiKey,
            useGpu = useGpu,
        )

        val totalSelected = selectedIndices.size
        state.updateProgress(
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
                speakerLabel = seg.speakerLabel,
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
            state.updateProgress(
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

        state.clearProgress(projectId)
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

        state.mutateProjectLocked(projectId) { latest ->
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
}
