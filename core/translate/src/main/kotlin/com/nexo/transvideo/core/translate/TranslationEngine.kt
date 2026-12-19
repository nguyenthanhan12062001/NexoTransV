package com.nexo.transvideo.core.translate

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.TranslationContextCodec
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TargetLanguage
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.speech.NativeLlmTranslationGateway
import com.nexo.transvideo.core.speech.NativeTranslateRequest
import kotlinx.coroutines.withContext

data class TranslationBatchRequest(
    val modelPath: String,
    val sourceLanguage: SourceLanguage,
    val targetLanguage: TargetLanguage = TargetLanguage.VIETNAMESE,
    val sourceTexts: List<String>,
    val numThreads: Int = 4,
    val useGpu: Boolean = true,
    val conciseMode: Boolean = false,
    val lineContexts: List<TranslationContextCodec.LineContext?>? = null,
    val providerOverride: TranslationProvider? = null,
    val customInstruction: String? = null,
    val surroundingContextBefore: List<String> = emptyList(),
    val surroundingContextAfter: List<String> = emptyList(),
)

interface TranslationEngine {
    suspend fun translateBatch(
        request: TranslationBatchRequest,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<List<String>>

    fun cancel()
}

class OfflineLlamaTranslationEngine(
    private val nativeGateway: NativeLlmTranslationGateway,
    private val dispatchers: DispatcherProvider,
) : TranslationEngine {

    override suspend fun translateBatch(
        request: TranslationBatchRequest,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Result<List<String>> = withContext(dispatchers.io) {
        if (request.sourceTexts.isEmpty()) {
            return@withContext Result.success(emptyList())
        }
        val chunkSize = 10
        val total = request.sourceTexts.size
        val accumulated = ArrayList<String>(total)
        val encodedTarget = if (request.conciseMode) {
            "${TranslationContextCodec.CONCISE_PREFIX}${request.targetLanguage.displayNameVi}"
        } else {
            request.targetLanguage.displayNameVi
        }
        val encodedTexts = request.sourceTexts.mapIndexed { idx, text ->
            val ctx = request.lineContexts?.getOrNull(idx)
            TranslationContextCodec.encodeLineWithContext(text, ctx)
        }

        var offset = 0
        while (offset < total) {
            val end = minOf(total, offset + chunkSize)
            val slice = encodedTexts.subList(offset, end)
            val chunkResult = nativeGateway.translateBatch(
                NativeTranslateRequest(
                    modelPath = request.modelPath,
                    sourceLanguage = request.sourceLanguage,
                    targetLanguageName = encodedTarget,
                    sourceTexts = slice,
                    numThreads = request.numThreads,
                    useGpu = request.useGpu,
                )
            )
            if (chunkResult.isFailure) {
                return@withContext Result.failure(
                    chunkResult.exceptionOrNull() ?: IllegalStateException("Translation failed")
                )
            }
            accumulated.addAll(
                chunkResult.getOrThrow().map { TranslationContextCodec.stripContextPrefix(it).trim() }
            )
            offset = end
            onProgress(offset, total)
        }
        Result.success(accumulated)
    }

    override fun cancel() {
        nativeGateway.cancel()
    }
}
