package com.nexo.transvideo.core.translate

import com.nexo.transvideo.core.model.TranslationProvider
import kotlinx.coroutines.CancellationException

data class TranslationRoutingDecision(
    val provider: TranslationProvider,
    val fallbackToOfflineOnError: Boolean = true,
    val hasGeminiApiKey: Boolean = false,
)

fun interface TranslationRoutingConfigProvider {
    fun getRoutingDecision(): TranslationRoutingDecision
}

class RoutingTranslationEngine(
    private val offlineEngine: TranslationEngine,
    private val geminiEngine: TranslationEngine,
    private val routingConfigProvider: TranslationRoutingConfigProvider,
    private val kiloEngine: TranslationEngine? = null,
) : TranslationEngine {

    override suspend fun translateBatch(
        request: TranslationBatchRequest,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Result<List<String>> {
        val decision = routingConfigProvider.getRoutingDecision()
        val effectiveProvider = request.providerOverride ?: decision.provider
        return when (effectiveProvider) {
            TranslationProvider.OFFLINE_LLAMA -> translateOffline(request, onProgress)
            TranslationProvider.FIREBASE_AI_LOGIC -> {
                Result.failure(
                    UnsupportedOperationException(
                        "Firebase AI Logic đang ở giai đoạn Beta và chưa được kích hoạt. Vui lòng chọn Kilo Free, Gemini API hoặc Offline."
                    )
                )
            }
            TranslationProvider.GEMINI_API -> translateWithGemini(
                request = request,
                decision = decision,
                allowFallback = request.providerOverride == null,
                onProgress = onProgress,
            )
            TranslationProvider.KILO_FREE -> translateWithKilo(
                request = request,
                decision = decision,
                allowFallback = request.providerOverride == null,
                onProgress = onProgress,
            )
            TranslationProvider.AUTO_SMART -> translateSmartAuto(
                request = request,
                decision = decision,
                onProgress = onProgress,
            )
        }
    }

    private suspend fun translateOffline(
        request: TranslationBatchRequest,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Result<List<String>> {
        if (request.modelPath.isBlank()) {
            return Result.failure(
                IllegalStateException(
                    "Chưa cài model AI dịch offline cho ${request.sourceLanguage.displayNameVi}. Hãy tải model offline hoặc chuyển sang Kilo Free / Gemini API."
                )
            )
        }
        return offlineEngine.translateBatch(request, onProgress)
    }

    private suspend fun translateWithGemini(
        request: TranslationBatchRequest,
        decision: TranslationRoutingDecision,
        allowFallback: Boolean,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Result<List<String>> {
        val onlineResult = geminiEngine.translateBatch(request, onProgress)
        if (onlineResult.isSuccess) return onlineResult
        val err = onlineResult.exceptionOrNull()
        if (err is CancellationException) return onlineResult
        val canFallback = allowFallback &&
            decision.fallbackToOfflineOnError &&
            request.modelPath.isNotBlank() &&
            (err !is GeminiApiException || err.isTransient || err.httpCode == 429)
        return if (canFallback) {
            offlineEngine.translateBatch(request, onProgress)
        } else {
            onlineResult
        }
    }

    private suspend fun translateWithKilo(
        request: TranslationBatchRequest,
        decision: TranslationRoutingDecision,
        allowFallback: Boolean,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Result<List<String>> {
        val engine = kiloEngine
            ?: return Result.failure(
                IllegalStateException("Bộ dịch Kilo Free chưa được khởi tạo.")
            )
        val onlineResult = engine.translateBatch(request, onProgress)
        if (onlineResult.isSuccess) return onlineResult
        val err = onlineResult.exceptionOrNull()
        if (err is CancellationException) return onlineResult
        val canFallback = allowFallback &&
            decision.fallbackToOfflineOnError &&
            request.modelPath.isNotBlank() &&
            (err !is KiloApiException || err.isTransient || err.isQuotaExhausted || err.httpCode == 429)
        return if (canFallback) {
            offlineEngine.translateBatch(request, onProgress)
        } else {
            onlineResult
        }
    }

    /**
     * Smart Auto order:
     * 1. Gemini API (if user has saved an API key)
     * 2. Kilo Free (keyless)
     * 3. Offline GGUF (if installed)
     */
    private suspend fun translateSmartAuto(
        request: TranslationBatchRequest,
        decision: TranslationRoutingDecision,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Result<List<String>> {
        var lastError: Throwable? = null
        if (decision.hasGeminiApiKey) {
            val geminiRes = geminiEngine.translateBatch(request, onProgress)
            if (geminiRes.isSuccess) return geminiRes
            val err = geminiRes.exceptionOrNull()
            if (err is CancellationException) return geminiRes
            lastError = err
        }
        if (kiloEngine != null) {
            val kiloRes = kiloEngine.translateBatch(request, onProgress)
            if (kiloRes.isSuccess) return kiloRes
            val err = kiloRes.exceptionOrNull()
            if (err is CancellationException) return kiloRes
            lastError = err
        }
        if (request.modelPath.isNotBlank()) {
            return offlineEngine.translateBatch(request, onProgress)
        }
        return Result.failure(
            lastError ?: IllegalStateException(
                "Chế độ Tự động không tìm thấy nguồn dịch khả dụng. Hãy kiểm tra mạng hoặc tải model Offline GGUF."
            )
        )
    }

    override fun cancel() {
        geminiEngine.cancel()
        kiloEngine?.cancel()
        offlineEngine.cancel()
    }
}
