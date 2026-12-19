package com.nexo.transvideo.core.translate

import com.nexo.transvideo.core.model.TranslationProvider
import kotlinx.coroutines.CancellationException

data class TranslationRoutingDecision(
    val provider: TranslationProvider,
    val fallbackToOfflineOnError: Boolean = true,
)

fun interface TranslationRoutingConfigProvider {
    fun getRoutingDecision(): TranslationRoutingDecision
}

class RoutingTranslationEngine(
    private val offlineEngine: TranslationEngine,
    private val geminiEngine: TranslationEngine,
    private val routingConfigProvider: TranslationRoutingConfigProvider,
) : TranslationEngine {

    override suspend fun translateBatch(
        request: TranslationBatchRequest,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Result<List<String>> {
        val decision = routingConfigProvider.getRoutingDecision()
        val effectiveProvider = request.providerOverride ?: decision.provider
        return when (effectiveProvider) {
            TranslationProvider.OFFLINE_LLAMA -> {
                if (request.modelPath.isBlank()) {
                    Result.failure(
                        IllegalStateException(
                            "Chưa cài model AI dịch offline cho ${request.sourceLanguage.displayNameVi}. Hãy tải model offline hoặc chuyển sang Gemini API."
                        )
                    )
                } else {
                    offlineEngine.translateBatch(request, onProgress)
                }
            }
            TranslationProvider.FIREBASE_AI_LOGIC -> {
                Result.failure(
                    UnsupportedOperationException(
                        "Firebase AI Logic đang ở giai đoạn Beta và chưa được kích hoạt. Vui lòng chọn Gemini API hoặc Offline."
                    )
                )
            }
            TranslationProvider.GEMINI_API -> {
                val onlineResult = geminiEngine.translateBatch(request, onProgress)
                if (onlineResult.isSuccess) {
                    onlineResult
                } else {
                    val err = onlineResult.exceptionOrNull()
                    if (err is CancellationException) {
                        return onlineResult
                    }
                    val canFallback = decision.fallbackToOfflineOnError &&
                        request.providerOverride == null &&
                        request.modelPath.isNotBlank() &&
                        (err !is GeminiApiException || err.isTransient || err.httpCode == 429)
                    if (canFallback) {
                        offlineEngine.translateBatch(request, onProgress)
                    } else {
                        onlineResult
                    }
                }
            }
        }
    }

    override fun cancel() {
        geminiEngine.cancel()
        offlineEngine.cancel()
    }
}
