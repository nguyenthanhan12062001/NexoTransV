package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.common.TranslationContextCodec
import com.nexo.transvideo.core.common.TranslationQualityGuard
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.DurationFitStatus
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProgressLogItem
import com.nexo.transvideo.core.translate.TranslationBatchRequest
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.settings.api.SettingsRepository

internal class Phase2OverflowRewriter(
    private val translationEngine: TranslationEngine,
    private val modelCatalog: ModelCatalogRepository,
    private val settingsRepository: SettingsRepository?,
    private val state: DubbingStateCoordinator,
) {
    suspend fun rewriteIfNeeded(
        current: DubbingProject,
        updatedSegments: MutableList<DubSegment>,
        threads: Int,
        useGpu: Boolean,
        phase2StartedAtMs: Long,
        pushLog: (ProgressLogItem) -> Unit,
        recentLogs: () -> List<ProgressLogItem>,
    ) {
        val projectId = current.id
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
        if (overflowEntries.isEmpty() || state.isCancelled(projectId)) return

        val appSettings = settingsRepository?.settings?.value
        val isOnlineTranslationActive = DubbingTranslationSupport.isOnlineProviderActive(
            provider = appSettings?.onlineTranslation?.provider,
            hasGeminiKey = appSettings?.hasGeminiApiKey == true,
        )
        val translationModelPath = modelCatalog.resolvePhase1Models(
            sourceLanguage = current.sourceLanguage,
            requireOfflineTranslation = !isOnlineTranslationActive,
        ).getOrNull()?.translationModelPath.orEmpty()
        if (translationModelPath.isBlank() && !isOnlineTranslationActive) return

        state.updateProgress(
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
                recentLogs = recentLogs(),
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
                speakerLabel = seg.speakerLabel,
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
        ).getOrNull() ?: return

        var acceptedCount = 0
        overflowEntries.forEachIndexed { localIdx, (segIdx, seg) ->
            val candidate = shortenedList.getOrNull(localIdx)?.trim().orEmpty()
            val candidateReport = TranslationQualityGuard.evaluate(
                sourceText = seg.sourceText,
                translatedText = candidate,
                sourceLanguage = current.sourceLanguage,
                targetLanguage = current.targetLanguage,
            )
            if (DubbingTranslationSupport.isStrictlyShorterLine(candidate, seg.translatedText) &&
                !candidateReport.needsReview
            ) {
                updatedSegments[segIdx] = seg.copy(
                    translatedText = candidate,
                    synthesizedAudioPath = null,
                    needsReview = false,
                    qualityNote = null,
                    confidence = candidateReport.confidence,
                )
                pushLog(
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
