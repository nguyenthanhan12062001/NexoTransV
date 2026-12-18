package com.nexo.transvideo.core.translate

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TargetLanguage
import com.nexo.transvideo.core.speech.NativeLlmTranslationGateway
import com.nexo.transvideo.core.speech.NativeTranslateRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineLlamaTranslationEngineTest {

    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Test
    fun `translateBatch chunks requests and reports cumulative progress`() = runBlocking {
        val batchSizes = mutableListOf<Int>()
        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val gateway = object : NativeLlmTranslationGateway {
            override suspend fun translateBatch(request: NativeTranslateRequest): Result<List<String>> {
                batchSizes.add(request.sourceTexts.size)
                return Result.success(request.sourceTexts.map { "VI:$it" })
            }

            override fun cancel() = Unit
        }
        val engine = OfflineLlamaTranslationEngine(gateway, dispatchers)

        val inputs = (1..12).map { "line_$it" }
        val result = engine.translateBatch(
            TranslationBatchRequest(
                modelPath = "hy-mt.gguf",
                sourceLanguage = SourceLanguage.CHINESE,
                targetLanguage = TargetLanguage.VIETNAMESE,
                sourceTexts = inputs,
            )
        ) { done, total -> progressEvents.add(done to total) }.getOrThrow()

        assertEquals(listOf(10, 2), batchSizes)
        assertEquals(listOf(10 to 12, 12 to 12), progressEvents)
        assertEquals(12, result.size)
        assertEquals("VI:line_12", result.last())
    }

    @Test
    fun `translateBatch propagates native gateway errors`() = runBlocking {
        val gateway = object : NativeLlmTranslationGateway {
            override suspend fun translateBatch(request: NativeTranslateRequest): Result<List<String>> =
                Result.failure(IllegalStateException("Context allocation failed for Vulkan GPU"))

            override fun cancel() = Unit
        }
        val engine = OfflineLlamaTranslationEngine(gateway, dispatchers)

        val res = engine.translateBatch(
            TranslationBatchRequest(
                modelPath = "hy-mt.gguf",
                sourceLanguage = SourceLanguage.CHINESE,
                sourceTexts = listOf("你好"),
            )
        )

        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull()?.message?.contains("Context allocation failed") == true)
    }
}
