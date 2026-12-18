package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.nativebridge.NativeNexoBridge
import kotlinx.coroutines.withContext

class NativeLlmTranslationGatewayImpl(
    private val dispatchers: DispatcherProvider,
) : NativeLlmTranslationGateway {

    override suspend fun translateBatch(request: NativeTranslateRequest): Result<List<String>> =
        withContext(dispatchers.io) {
            if (request.sourceTexts.isEmpty()) {
                return@withContext Result.success(emptyList())
            }
            NativeNexoBridge.ensureLoaded().fold(
                onSuccess = {
                    runCatching {
                        NativeNexoBridge.nativeBeginSession()
                        val outputs = NativeNexoBridge.nativeTranslateBatch(
                            modelPath = request.modelPath,
                            sourceLang = request.sourceLanguage.promptLanguageName,
                            targetLang = request.targetLanguageName,
                            sourceTexts = request.sourceTexts.toTypedArray(),
                            numThreads = request.numThreads,
                            useGpu = request.useGpu,
                        )
                        if (outputs == null) {
                            val err = NativeNexoBridge.nativeLastError()
                            throw IllegalStateException(
                                err.ifBlank { "Native LLM translation returned null." }
                            )
                        }
                        outputs.toList()
                    }
                },
                onFailure = { err ->
                    Result.failure(
                        IllegalStateException(
                            "Native runtime unavailable (${err.message ?: "no native lib"})"
                        )
                    )
                },
            )
        }

    override fun cancel() {
        if (NativeNexoBridge.ensureLoaded().isSuccess) {
            NativeNexoBridge.nativeCancel()
        }
    }
}
