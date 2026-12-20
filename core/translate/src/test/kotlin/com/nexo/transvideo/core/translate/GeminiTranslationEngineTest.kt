package com.nexo.transvideo.core.translate

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.TranslationContextCodec
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TargetLanguage
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TranslationStylePreset
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiTranslationEngineTest {

    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Test
    fun `catalog gateway sends x-goog-api-key header and filters ranked free models`() = runBlocking {
        var capturedHeaderKey: String? = null
        var capturedUrl: String? = null
        val modelsPayload = """
            {
              "models": [
                {
                  "name": "models/gemini-2.5-pro",
                  "displayName": "Gemini 2.5 Pro",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-2.5-flash-lite",
                  "displayName": "Gemini 2.5 Flash-Lite",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-2.5-flash",
                  "displayName": "Gemini 2.5 Flash",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/text-embedding-004",
                  "displayName": "Text Embedding",
                  "supportedGenerationMethods": ["embedContent"]
                },
                {
                  "name": "models/imagen-3.0-generate-002",
                  "displayName": "Imagen 3",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemma-3-12b-it",
                  "displayName": "Gemma 3 12B",
                  "supportedGenerationMethods": ["generateContent"]
                }
              ]
            }
        """.trimIndent()

        val client = mockHttpClient { request ->
            capturedHeaderKey = request.header("x-goog-api-key")
            capturedUrl = request.url.toString()
            jsonResponse(request, 200, modelsPayload)
        }

        val gateway = OkHttpGeminiModelCatalogGateway(
            dispatchers = dispatchers,
            client = client,
            baseUrl = "https://mock.gemini.local",
        )

        val freeModels = gateway.fetchAvailableModels(apiKey = "AIza-test-secret", freeOnly = true).getOrThrow()
        assertEquals("AIza-test-secret", capturedHeaderKey)
        assertFalse(capturedUrl.orEmpty().contains("AIza-test-secret"))
        assertEquals(
            listOf("gemini-2.5-flash-lite", "gemini-2.5-flash", "gemma-3-12b-it"),
            freeModels.map { it.modelId },
        )
        assertTrue(freeModels.all { it.isFreeTierFriendly })

        val allModels = gateway.fetchAvailableModels(apiKey = "AIza-test-secret", freeOnly = false).getOrThrow()
        assertTrue(allModels.any { it.modelId == "gemini-2.5-pro" && !it.isFreeTierFriendly })
        assertFalse(allModels.any { it.modelId.contains("embedding") || it.modelId.contains("imagen") })
    }

    @Test
    fun `gemini engine includes style, custom note, surrounding context, and retries missing ids`() = runBlocking {
        val capturedBodies = mutableListOf<String>()
        var callCount = 0
        val client = mockHttpClient { request ->
            val buf = Buffer()
            request.body?.writeTo(buf)
            capturedBodies.add(buf.readUtf8())
            callCount++
            val responseJson = if (callCount == 1) {
                // Intentionally omit index 1 on first response to verify single targeted retry
                geminiCandidateJson("""{"translations":[{"id":0,"translated":"Tại hạ bái kiến sư phụ"}]}""")
            } else {
                geminiCandidateJson("""{"translations":[{"id":1,"translated":"Mời sư huynh ngồi uống trà"}]}""")
            }
            jsonResponse(request, 200, responseJson)
        }

        val engine = GeminiApiTranslationEngine(
            configProvider = {
                GeminiRuntimeConfig(
                    apiKey = "AIza-valid-key",
                    modelId = "gemini-2.5-flash-lite",
                    stylePreset = TranslationStylePreset.HISTORICAL,
                    customStyleInstruction = "Giữ chất võ hiệp ngắn gọn",
                )
            },
            dispatchers = dispatchers,
            client = client,
            baseUrl = "https://mock.gemini.local",
        )

        val translated = engine.translateBatch(
            TranslationBatchRequest(
                modelPath = "",
                sourceLanguage = SourceLanguage.CHINESE,
                targetLanguage = TargetLanguage.VIETNAMESE,
                sourceTexts = listOf("徒儿拜见师父", "请师兄坐下喝茶"),
                customInstruction = "Xưng tại hạ - sư huynh",
                surroundingContextBefore = listOf("Ngoài sân gió nổi lên rồi."),
                surroundingContextAfter = listOf("Chúng ta bàn đại sự thôi."),
            )
        ).getOrThrow()

        assertEquals(2, callCount)
        assertEquals(listOf("Tại hạ bái kiến sư phụ", "Mời sư huynh ngồi uống trà"), translated)
        val firstReq = capturedBodies.first()
        assertTrue(firstReq.contains("cổ trang", ignoreCase = true))
        assertTrue(firstReq.contains("Giữ chất võ hiệp ngắn gọn"))
        assertTrue(firstReq.contains("Xưng tại hạ - sư huynh"))
        assertTrue(firstReq.contains("Ngoài sân gió nổi lên rồi."))
        assertTrue(firstReq.contains("Chúng ta bàn đại sự thôi."))
    }

    @Test
    fun `routing engine handles gemini fallback on 429, keeps 401 error, and blocks firebase beta`() = runBlocking {
        var offlineCalls = 0
        val offline = object : TranslationEngine {
            override suspend fun translateBatch(
                request: TranslationBatchRequest,
                onProgress: (Int, Int) -> Unit,
            ): Result<List<String>> {
                offlineCalls++
                return Result.success(request.sourceTexts.map { "OFFLINE:$it" })
            }

            override fun cancel() = Unit
        }
        var geminiFailure: Throwable = GeminiApiException(429, isTransient = true, message = "Quota exceeded")
        val failingGemini = object : TranslationEngine {
            override suspend fun translateBatch(
                request: TranslationBatchRequest,
                onProgress: (Int, Int) -> Unit,
            ): Result<List<String>> = Result.failure(geminiFailure)

            override fun cancel() = Unit
        }

        // 1. Transient 429 falls back to offline when modelPath is available
        val routerFallback = RoutingTranslationEngine(
            offlineEngine = offline,
            geminiEngine = failingGemini,
            routingConfigProvider = {
                TranslationRoutingDecision(
                    provider = TranslationProvider.GEMINI_API,
                    fallbackToOfflineOnError = true,
                )
            },
        )
        val res1 = routerFallback.translateBatch(
            TranslationBatchRequest(
                modelPath = "/models/hy-mt.gguf",
                sourceLanguage = SourceLanguage.CHINESE,
                sourceTexts = listOf("你好"),
            )
        ).getOrThrow()
        assertEquals(listOf("OFFLINE:你好"), res1)
        assertEquals(1, offlineCalls)

        // 2. Non-transient 401 does NOT silently fallback
        geminiFailure = GeminiApiException(401, isTransient = false, message = "API Key không hợp lệ")
        val res2 = routerFallback.translateBatch(
            TranslationBatchRequest(
                modelPath = "/models/hy-mt.gguf",
                sourceLanguage = SourceLanguage.CHINESE,
                sourceTexts = listOf("你好"),
            )
        )
        assertTrue(res2.isFailure)
        assertEquals(1, offlineCalls)

        // 3. Firebase AI Logic Beta returns UnsupportedOperationException
        val firebaseRouter = RoutingTranslationEngine(
            offlineEngine = offline,
            geminiEngine = failingGemini,
            routingConfigProvider = {
                TranslationRoutingDecision(
                    provider = TranslationProvider.FIREBASE_AI_LOGIC,
                    fallbackToOfflineOnError = false,
                )
            },
        )
        val res3 = firebaseRouter.translateBatch(
            TranslationBatchRequest(
                modelPath = "",
                sourceLanguage = SourceLanguage.CHINESE,
                sourceTexts = listOf("你好"),
            )
        )
        assertTrue(res3.exceptionOrNull() is UnsupportedOperationException)
    }

    @Test
    fun `prompt differentiates concise mode and includes chinese split-line example only for chinese`() {
        val normalZh = GeminiApiTranslationEngine.buildDubbingSystemPrompt(
            sourceLanguageName = "Chinese",
            targetLanguageName = "Tiếng Việt",
            stylePreset = TranslationStylePreset.NATURAL,
            conciseMode = false,
        )
        assertTrue(normalZh.contains("Ưu tiên đủ nghĩa"))
        assertTrue(normalZh.contains("tham khảo `max_syllables`"))
        assertTrue(normalZh.contains("VÍ DỤ:"))
        assertTrue(normalZh.contains("其实这件事"))
        assertTrue(normalZh.contains("không để sót chữ Chinese"))

        val conciseYue = GeminiApiTranslationEngine.buildDubbingSystemPrompt(
            sourceLanguageName = "Cantonese",
            targetLanguageName = "Tiếng Việt",
            stylePreset = TranslationStylePreset.NATURAL,
            conciseMode = true,
        )
        assertTrue(conciseYue.contains("Rút gọn súc tích để bám sát `max_syllables`"))
        assertTrue(conciseYue.contains("VÍ DỤ:"))

        val normalEn = GeminiApiTranslationEngine.buildDubbingSystemPrompt(
            sourceLanguageName = "English",
            targetLanguageName = "Tiếng Việt",
            stylePreset = TranslationStylePreset.NATURAL,
            conciseMode = false,
        )
        assertFalse(normalEn.contains("VÍ DỤ:"))
        assertFalse(normalEn.contains("其实这件事"))
    }

    @Test
    fun `gemini engine forwards speaker field and retries quality-flagged residual CJK lines`() = runBlocking {
        val capturedBodies = mutableListOf<String>()
        var callCount = 0
        val client = mockHttpClient { request ->
            val buf = Buffer()
            request.body?.writeTo(buf)
            capturedBodies.add(buf.readUtf8())
            callCount++
            val responseJson = if (callCount == 1) {
                geminiCandidateJson(
                    """{"translations":[{"id":0,"translated":"Chuyện này 没你想的那么难"},{"id":1,"translated":"Đợi đã __CTX_META__:leak"}]}"""
                )
            } else {
                // id 0 improves (clean Vietnamese); id 1 stays worse (blank -> discarded, keeps original)
                geminiCandidateJson(
                    """{"translations":[{"id":0,"translated":"Thật ra chuyện này không khó đâu."}]}"""
                )
            }
            jsonResponse(request, 200, responseJson)
        }

        val engine = GeminiApiTranslationEngine(
            configProvider = { GeminiRuntimeConfig(apiKey = "AIza-valid-key") },
            dispatchers = dispatchers,
            client = client,
            baseUrl = "https://mock.gemini.local",
        )

        val result = engine.translateBatch(
            TranslationBatchRequest(
                modelPath = "",
                sourceLanguage = SourceLanguage.CHINESE,
                targetLanguage = TargetLanguage.VIETNAMESE,
                sourceTexts = listOf("其实这件事没你想的那么难", "等等"),
                lineContexts = listOf(
                    TranslationContextCodec.LineContext(
                        speakerLabel = "SPK_0",
                        speakerPronouns = "anh - em",
                        maxSyllables = 12,
                    ),
                    TranslationContextCodec.LineContext(
                        speakerLabel = "SPK_1",
                        maxSyllables = 6,
                    ),
                ),
            )
        ).getOrThrow()

        assertEquals(2, callCount)
        assertTrue(capturedBodies[0].contains("\\\"speaker\\\":\\\"SPK_0\\\""))
        assertTrue(capturedBodies[0].contains("\\\"speaker\\\":\\\"SPK_1\\\""))
        assertTrue(capturedBodies[0].contains("\\\"pronouns\\\":\\\"anh - em\\\""))
        assertEquals("Thật ra chuyện này không khó đâu.", result[0])
        // stripContextPrefix keeps "Đợi đã __CTX_META__:leak" (prefix not at start); retry returned nothing so original is kept
        assertEquals("Đợi đã __CTX_META__:leak", result[1])
    }

    @Test
    fun `mergeRetryResults discards worse retry and keeps original non-blank translation`() {
        val request = TranslationBatchRequest(
            modelPath = "",
            sourceLanguage = SourceLanguage.CHINESE,
            targetLanguage = TargetLanguage.VIETNAMESE,
            sourceTexts = listOf("今天天气很好"),
        )
        val first = mapOf(0 to "Hôm nay 天气 tốt")
        val worseRetry = mapOf(0 to "今天天气很好")
        val merged = GeminiApiTranslationEngine.mergeRetryResults(
            indices = listOf(0),
            request = request,
            firstMap = first,
            retryMap = worseRetry,
        )
        assertEquals("Hôm nay 天气 tốt", merged[0])
    }

    private fun mockHttpClient(handler: (okhttp3.Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    private fun jsonResponse(request: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    private fun geminiCandidateJson(innerText: String): String {
        val escaped = innerText
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        return """{"candidates":[{"content":{"parts":[{"text":"$escaped"}]}}]}"""
    }
}
