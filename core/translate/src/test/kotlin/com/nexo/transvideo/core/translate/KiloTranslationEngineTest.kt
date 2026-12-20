package com.nexo.transvideo.core.translate

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.TranslationContextCodec
import com.nexo.transvideo.core.model.OnlineKiloModelOption
import com.nexo.transvideo.core.model.OnlineTranslationConfig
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KiloTranslationEngineTest {

    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Test
    fun `kilo catalog strips auth headers, enforces strict isFree flag, excludes non-text models, and ranks kilo-auto first`() = runBlocking {
        var capturedAuth: String? = "not-checked"
        var capturedApiKey: String? = "not-checked"
        var capturedUserAgent: String? = null

        val payload = """
            {
              "data": [
                {
                  "id": "z-ai/glm-5:free",
                  "name": "GLM-5 Free",
                  "isFree": true,
                  "context_length": 131072,
                  "architecture": { "output_modalities": ["text"] }
                },
                {
                  "id": "kilo-auto/free",
                  "name": "Kilo Auto Free",
                  "isFree": true,
                  "context_length": 200000,
                  "architecture": { "output_modalities": ["text"] }
                },
                {
                  "id": "fake/spoofed:free",
                  "name": "Spoofed Suffix Without isFree",
                  "isFree": false,
                  "architecture": { "output_modalities": ["text"] }
                },
                {
                  "id": "openai/text-embedding-3:free",
                  "name": "Embedding Free",
                  "isFree": true,
                  "architecture": { "output_modalities": ["embeddings"] }
                },
                {
                  "id": "stability/sdxl-image:free",
                  "name": "Image Only",
                  "isFree": true,
                  "architecture": { "output_modalities": ["image"] }
                },
                {
                  "id": "deepseek/deepseek-v3:free",
                  "name": "DeepSeek V3 Free",
                  "isFree": true,
                  "context_length": 65536
                }
              ]
            }
        """.trimIndent()

        val client = mockHttpClient { request ->
            capturedAuth = request.header("Authorization")
            capturedApiKey = request.header("x-api-key")
            capturedUserAgent = request.header("User-Agent")
            jsonResponse(request, 200, payload)
        }

        val gateway = OkHttpKiloModelCatalogGateway(
            dispatchers = dispatchers,
            client = client,
            baseUrl = "https://mock.kilo.local",
        )

        val models = gateway.fetchFreeModels().getOrThrow()
        assertNull(capturedAuth)
        assertNull(capturedApiKey)
        assertTrue(capturedUserAgent.orEmpty().contains("NexoTransV"))
        assertEquals(
            listOf("kilo-auto/free", "deepseek/deepseek-v3:free", "z-ai/glm-5:free"),
            models.map { it.modelId },
        )

        // Stale model sanitization resets removed/non-free model to kilo-auto/free
        assertEquals(
            OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID,
            OkHttpKiloModelCatalogGateway.sanitizeKiloModelId(
                selectedModelId = "fake/spoofed:free",
                cachedModels = models,
                catalogSource = OnlineTranslationConfig.KILO_CATALOG_SOURCE,
            ),
        )
        assertEquals(
            "deepseek/deepseek-v3:free",
            OkHttpKiloModelCatalogGateway.sanitizeKiloModelId(
                selectedModelId = "deepseek/deepseek-v3:free",
                cachedModels = models,
                catalogSource = OnlineTranslationConfig.KILO_CATALOG_SOURCE,
            ),
        )
    }

    @Test
    fun `kilo engine strips auth headers, strips think blocks, retries missing ids, and parses OpenAI format`() = runBlocking {
        val capturedBodies = mutableListOf<String>()
        var authSeen: String? = "not-checked"
        var callCount = 0

        val client = mockHttpClient { request ->
            authSeen = request.header("Authorization")
            val buf = Buffer()
            request.body?.writeTo(buf)
            capturedBodies.add(buf.readUtf8())
            callCount++
            val content = if (callCount == 1) {
                "<think>internal reasoning about tone</think>\n```json\n{\"translations\":[{\"id\":0,\"translated\":\"Xin chào mọi người\"}]}\n```"
            } else {
                """{"translations":[{"id":1,"translated":"Hẹn gặp lại ngày mai"}]}"""
            }
            jsonResponse(request, 200, openAiChatJson(content))
        }

        val engine = KiloApiTranslationEngine(
            configProvider = {
                KiloRuntimeConfig(
                    modelId = "kilo-auto/free",
                    stylePreset = TranslationStylePreset.STORYTELLING,
                    customStyleInstruction = "Lời kể mượt mà",
                )
            },
            dispatchers = dispatchers,
            client = client,
            baseUrl = "https://mock.kilo.local",
            delayMs = { },
        )

        val result = engine.translateBatch(
            TranslationBatchRequest(
                modelPath = "",
                sourceLanguage = SourceLanguage.CHINESE,
                targetLanguage = TargetLanguage.VIETNAMESE,
                sourceTexts = listOf("大家好", "明天见"),
                customInstruction = "Giọng thân thiện",
                surroundingContextBefore = listOf("Chào mừng đến với kênh."),
            )
        ).getOrThrow()

        assertNull(authSeen)
        assertEquals(2, callCount)
        assertEquals(listOf("Xin chào mọi người", "Hẹn gặp lại ngày mai"), result)
        assertTrue(capturedBodies.first().contains("kilo-auto/free"))
        assertTrue(capturedBodies.first().contains("Lời kể mượt mà"))
        assertTrue(capturedBodies.first().contains("Giọng thân thiện"))
    }

    @Test
    fun `kilo free limit classifies promotion quota exhaustion as non-retryable and retries transient 429 with capped backoff`() = runBlocking {
        // 1. Quota exhaustion should NOT retry
        val recordedQuotaDelays = mutableListOf<Long>()
        var quotaCalls = 0
        val quotaClient = mockHttpClient { request ->
            quotaCalls++
            jsonResponse(
                request = request,
                code = 429,
                body = """{"error":{"code":"PROMOTION_MODEL_LIMIT_REACHED","message":"Free model daily limit reached"}}""",
            )
        }
        val quotaEngine = KiloApiTranslationEngine(
            configProvider = { KiloRuntimeConfig(modelId = "kilo-auto/free") },
            dispatchers = dispatchers,
            client = quotaClient,
            baseUrl = "https://mock.kilo.local",
            delayMs = { recordedQuotaDelays.add(it) },
        )
        val quotaResult = quotaEngine.translateBatch(
            TranslationBatchRequest(
                modelPath = "",
                sourceLanguage = SourceLanguage.CHINESE,
                sourceTexts = listOf("你好"),
            )
        )
        assertTrue(quotaResult.isFailure)
        val quotaErr = quotaResult.exceptionOrNull() as KiloApiException
        assertEquals(429, quotaErr.httpCode)
        assertTrue(quotaErr.isQuotaExhausted)
        assertFalse(quotaErr.isTransient)
        assertEquals(1, quotaCalls)
        assertTrue(recordedQuotaDelays.isEmpty())

        // 2. Transient 429 with Retry-After honors server delay (capped at 30s) and succeeds on retry
        val recordedTransientDelays = mutableListOf<Long>()
        var transientCalls = 0
        val transientClient = mockHttpClient { request ->
            transientCalls++
            if (transientCalls == 1) {
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .header("Retry-After", "45") // Should be capped at 30_000ms
                    .body("""{"error":{"message":"Rate limit exceeded, slow down"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            } else {
                jsonResponse(request, 200, openAiChatJson("""{"translations":[{"id":0,"translated":"Xin chào"}]}"""))
            }
        }
        val transientEngine = KiloApiTranslationEngine(
            configProvider = { KiloRuntimeConfig(modelId = "kilo-auto/free") },
            dispatchers = dispatchers,
            client = transientClient,
            baseUrl = "https://mock.kilo.local",
            delayMs = { recordedTransientDelays.add(it) },
        )
        val retryResult = transientEngine.translateBatch(
            TranslationBatchRequest(
                modelPath = "",
                sourceLanguage = SourceLanguage.CHINESE,
                sourceTexts = listOf("你好"),
            )
        ).getOrThrow()

        assertEquals(listOf("Xin chào"), retryResult)
        assertEquals(2, transientCalls)
        assertEquals(listOf(30_000L), recordedTransientDelays)
    }

    @Test
    fun `routing engine supports KILO_FREE offline fallback and AUTO_SMART priority chain`() = runBlocking {
        var offlineCalls = 0
        var kiloCalls = 0
        var geminiCalls = 0
        var geminiSucceeds = true
        var kiloSucceeds = true

        val offline = fakeEngine { req ->
            offlineCalls++
            Result.success(req.sourceTexts.map { "OFFLINE:$it" })
        }
        val kilo = fakeEngine { req ->
            kiloCalls++
            if (kiloSucceeds) {
                Result.success(req.sourceTexts.map { "KILO:$it" })
            } else {
                Result.failure(
                    KiloApiException(
                        httpCode = 429,
                        isTransient = false,
                        isQuotaExhausted = true,
                        message = "Kilo quota exhausted",
                    )
                )
            }
        }
        val gemini = fakeEngine { req ->
            geminiCalls++
            if (geminiSucceeds) {
                Result.success(req.sourceTexts.map { "GEMINI:$it" })
            } else {
                Result.failure(GeminiApiException(429, isTransient = true, message = "Gemini busy"))
            }
        }

        // 1. KILO_FREE succeeds directly
        var decision = TranslationRoutingDecision(
            provider = TranslationProvider.KILO_FREE,
            fallbackToOfflineOnError = true,
            hasGeminiApiKey = false,
        )
        val router = RoutingTranslationEngine(
            offlineEngine = offline,
            geminiEngine = gemini,
            kiloEngine = kilo,
            routingConfigProvider = { decision },
        )
        val reqWithOffline = TranslationBatchRequest(
            modelPath = "/models/hy-mt.gguf",
            sourceLanguage = SourceLanguage.CHINESE,
            sourceTexts = listOf("你好"),
        )
        assertEquals(listOf("KILO:你好"), router.translateBatch(reqWithOffline).getOrThrow())
        assertEquals(1, kiloCalls)
        assertEquals(0, geminiCalls)

        // 2. KILO_FREE falls back to Offline GGUF when quota exhausted and fallback enabled
        kiloSucceeds = false
        assertEquals(listOf("OFFLINE:你好"), router.translateBatch(reqWithOffline).getOrThrow())
        assertEquals(1, offlineCalls)

        // 3. AUTO_SMART with Gemini key tries Gemini first -> falls back to Kilo Free -> then Offline
        decision = TranslationRoutingDecision(
            provider = TranslationProvider.AUTO_SMART,
            fallbackToOfflineOnError = true,
            hasGeminiApiKey = true,
        )
        geminiSucceeds = true
        kiloSucceeds = true
        assertEquals(listOf("GEMINI:你好"), router.translateBatch(reqWithOffline).getOrThrow())
        assertEquals(1, geminiCalls)

        // Gemini fails transiently -> AUTO_SMART switches to Kilo Free automatically
        geminiSucceeds = false
        assertEquals(listOf("KILO:你好"), router.translateBatch(reqWithOffline).getOrThrow())

        // AUTO_SMART without Gemini key skips Gemini straight to Kilo Free
        decision = TranslationRoutingDecision(
            provider = TranslationProvider.AUTO_SMART,
            fallbackToOfflineOnError = true,
            hasGeminiApiKey = false,
        )
        val geminiCallsBefore = geminiCalls
        assertEquals(listOf("KILO:你好"), router.translateBatch(reqWithOffline).getOrThrow())
        assertEquals(geminiCallsBefore, geminiCalls)

        // Both online providers down -> AUTO_SMART falls back to Offline GGUF
        kiloSucceeds = false
        assertEquals(listOf("OFFLINE:你好"), router.translateBatch(reqWithOffline).getOrThrow())
        assertEquals(2, offlineCalls)
    }

    @Test
    fun `kilo handles HTTP 200 in-body quota and transient errors plus multipart content arrays`() = runBlocking {
        // 1. HTTP 200 with in-body PROMOTION_MODEL_LIMIT_REACHED fails fast (0 retries) as quota exhausted
        var quotaCalls = 0
        val inBodyQuotaClient = mockHttpClient { req ->
            quotaCalls++
            jsonResponse(
                req,
                200,
                """{"error":{"code":"PROMOTION_MODEL_LIMIT_REACHED","message":"Hourly free limit reached","metadata":{"retry_after_seconds":"18"}}}""",
            )
        }
        val quotaEngine = KiloApiTranslationEngine(
            configProvider = { KiloRuntimeConfig(modelId = "kilo-auto/free") },
            dispatchers = dispatchers,
            client = inBodyQuotaClient,
            baseUrl = "https://mock.kilo.local",
            delayMs = { },
        )
        val quotaRes = quotaEngine.translateBatch(
            TranslationBatchRequest("", SourceLanguage.CHINESE, sourceTexts = listOf("你好"))
        )
        assertTrue(quotaRes.isFailure)
        val quotaErr = quotaRes.exceptionOrNull() as KiloApiException
        assertTrue(quotaErr.isQuotaExhausted)
        assertEquals(18L, quotaErr.retryAfterSeconds)
        assertEquals(1, quotaCalls)

        // 2. HTTP 200 with choices[0].finish_reason="error" retries transiently, then parses array message.content
        var multipartCalls = 0
        val multipartClient = mockHttpClient { req ->
            multipartCalls++
            if (multipartCalls == 1) {
                jsonResponse(req, 200, """{"choices":[{"finish_reason":"error","error":{"code":502,"message":"Upstream gateway hiccup"}}]}""")
            } else {
                jsonResponse(
                    req,
                    200,
                    """{"choices":[{"message":{"role":"assistant","content":[{"type":"thinking","text":"ignore me"},{"type":"text","text":"{\"translations\":[{\"id\":0,\"translated\":\"Xin chào từ mảng\"}]}"}]}}]}""",
                )
            }
        }
        val multipartEngine = KiloApiTranslationEngine(
            configProvider = { KiloRuntimeConfig(modelId = "kilo-auto/free") },
            dispatchers = dispatchers,
            client = multipartClient,
            baseUrl = "https://mock.kilo.local",
            delayMs = { },
        )
        val out = multipartEngine.translateBatch(
            TranslationBatchRequest("", SourceLanguage.CHINESE, sourceTexts = listOf("你好"))
        ).getOrThrow()
        assertEquals(2, multipartCalls)
        assertEquals(listOf("Xin chào từ mảng"), out)
    }

    @Test
    fun `kilo parses decimal and RFC-1123 Retry-After, nested metadata retryAfterSeconds, and runs full 6-step rate backoff`() = runBlocking {
        // Decimal Retry-After rounds up to 1s
        assertEquals(1L, KiloFreeLimit.parseRetryAfterSeconds("0.2"))
        assertEquals(2L, KiloFreeLimit.parseRetryAfterSeconds("1.4"))
        // RFC-1123 HTTP-date parsed deterministically against injected clock
        val fixedNowMs = 0L // 1970-01-01T00:00:00Z
        assertEquals(
            60L,
            KiloFreeLimit.parseRetryAfterSeconds(
                headerValue = "Thu, 01 Jan 1970 00:01:00 GMT",
                nowMs = { fixedNowMs },
            ),
        )
        // Nested metadata camelCase string retryAfterSeconds
        val nested = KiloFreeLimit.classifyHttp429(
            rawBody = """{"error":{"message":"slow down","metadata":{"retryAfterSeconds":"12"}}}""",
        )
        assertEquals(12L, nested.retryAfterSeconds)
        assertTrue(nested.isRetryable)

        // Full 6-step retry budget succeeds on the 7th call
        val recordedDelays = mutableListOf<Long>()
        var attempts = 0
        val client = mockHttpClient { req ->
            attempts++
            if (attempts <= 6) {
                jsonResponse(req, 429, """{"error":{"message":"Too many requests"}}""")
            } else {
                jsonResponse(req, 200, openAiChatJson("""{"translations":[{"id":0,"translated":"Thành công lần 7"}]}"""))
            }
        }
        val engine = KiloApiTranslationEngine(
            configProvider = { KiloRuntimeConfig(modelId = "kilo-auto/free") },
            dispatchers = dispatchers,
            client = client,
            baseUrl = "https://mock.kilo.local",
            delayMs = { recordedDelays.add(it) },
        )
        val res = engine.translateBatch(
            TranslationBatchRequest("", SourceLanguage.CHINESE, sourceTexts = listOf("你好"))
        ).getOrThrow()
        assertEquals(listOf("Thành công lần 7"), res)
        assertEquals(7, attempts)
        assertEquals(KiloFreeLimit.BACKOFF_DELAYS_MS, recordedDelays)
    }

    @Test
    fun `kilo sends reasoning effort none for explicit models, skips kilo-auto, falls back on 400 and retired 410, and retries 408`() = runBlocking {
        // 1. Explicit model sends reasoning.effort=none, retries without on HTTP 400 rejecting reasoning, and retries 408
        val sentBodies = mutableListOf<String>()
        var step = 0
        val explicitClient = mockHttpClient { req ->
            val buf = Buffer()
            req.body?.writeTo(buf)
            sentBodies.add(buf.readUtf8())
            step++
            when (step) {
                1 -> jsonResponse(req, 400, """{"error":{"message":"Unsupported parameter: reasoning"}}""")
                2 -> jsonResponse(req, 408, """{"error":{"message":"Request timeout"}}""")
                else -> jsonResponse(req, 200, openAiChatJson("""{"translations":[{"id":0,"translated":"Ổn định"}]}"""))
            }
        }
        val explicitEngine = KiloApiTranslationEngine(
            configProvider = { KiloRuntimeConfig(modelId = "deepseek/deepseek-v3:free") },
            dispatchers = dispatchers,
            client = explicitClient,
            baseUrl = "https://mock.kilo.local",
            delayMs = { },
        )
        val explicitOut = explicitEngine.translateBatch(
            TranslationBatchRequest("", SourceLanguage.CHINESE, sourceTexts = listOf("稳定"))
        ).getOrThrow()
        assertEquals(listOf("Ổn định"), explicitOut)
        assertTrue(sentBodies[0].contains("\"reasoning\":{\"effort\":\"none\"}"))
        assertFalse(sentBodies[1].contains("\"reasoning\""))

        // 2. kilo-auto/free never sends reasoning parameter
        var autoBody = ""
        val autoClient = mockHttpClient { req ->
            val buf = Buffer()
            req.body?.writeTo(buf)
            autoBody = buf.readUtf8()
            jsonResponse(req, 200, openAiChatJson("""{"translations":[{"id":0,"translated":"Tự động"}]}"""))
        }
        val autoEngine = KiloApiTranslationEngine(
            configProvider = { KiloRuntimeConfig(modelId = "kilo-auto/free") },
            dispatchers = dispatchers,
            client = autoClient,
            baseUrl = "https://mock.kilo.local",
            delayMs = { },
        )
        autoEngine.translateBatch(
            TranslationBatchRequest("", SourceLanguage.CHINESE, sourceTexts = listOf("自动"))
        ).getOrThrow()
        assertFalse(autoBody.contains("\"reasoning\""))

        // 3. HTTP 410 retired model invokes onModelRetired and auto-falls back to kilo-auto/free
        var retiredReported: String? = null
        val modelsRequested = mutableListOf<String>()
        val retiredClient = mockHttpClient { req ->
            val buf = Buffer()
            req.body?.writeTo(buf)
            val bodyStr = buf.readUtf8()
            modelsRequested.add(bodyStr)
            if (modelsRequested.size == 1) {
                jsonResponse(req, 410, """{"error":{"message":"Model retired"}}""")
            } else {
                jsonResponse(req, 200, openAiChatJson("""{"translations":[{"id":0,"translated":"Đã tự chuyển model"}]}"""))
            }
        }
        val retiredEngine = KiloApiTranslationEngine(
            configProvider = { KiloRuntimeConfig(modelId = "old/retired:free") },
            dispatchers = dispatchers,
            client = retiredClient,
            baseUrl = "https://mock.kilo.local",
            delayMs = { },
            onModelRetired = { retiredReported = it },
        )
        val healed = retiredEngine.translateBatch(
            TranslationBatchRequest("", SourceLanguage.CHINESE, sourceTexts = listOf("你好"))
        ).getOrThrow()
        assertEquals(listOf("Đã tự chuyển model"), healed)
        assertEquals("old/retired:free", retiredReported)
        assertTrue(modelsRequested[1].contains("\"model\":\"kilo-auto/free\""))
    }

    @Test
    fun `kilo catalog fetchFreeModelsIfStale honors 5-minute TTL and preserves freshness`() = runBlocking {
        var now = 1_000_000L
        var networkCalls = 0
        val payload = """{"data":[{"id":"kilo-auto/free","name":"Kilo Auto Free","isFree":true,"architecture":{"output_modalities":["text"]}}]}"""
        val client = mockHttpClient { req ->
            networkCalls++
            jsonResponse(req, 200, payload)
        }
        val gateway = OkHttpKiloModelCatalogGateway(
            dispatchers = dispatchers,
            client = client,
            baseUrl = "https://mock.kilo.local",
            nowMs = { now },
        )

        // Stale cache (empty) -> fetches from network
        val first = gateway.fetchFreeModelsIfStale(
            cachedModels = emptyList(),
            catalogSource = "",
            updatedAtEpochMs = 0L,
            forceRefresh = false,
        )!!.getOrThrow()
        assertEquals(1, networkCalls)
        assertEquals(1, first.size)

        // Within 5-minute TTL -> returns null (no network call)
        now += 60_000L
        val freshCheck = gateway.fetchFreeModelsIfStale(
            cachedModels = first,
            catalogSource = OnlineTranslationConfig.KILO_CATALOG_SOURCE,
            updatedAtEpochMs = 1_000_000L,
            forceRefresh = false,
        )
        assertNull(freshCheck)
        assertEquals(1, networkCalls)

        // Past 5-minute TTL -> refreshes from network
        now += KiloCatalogSync.AUTO_REFRESH_TTL_MS
        val staleCheck = gateway.fetchFreeModelsIfStale(
            cachedModels = first,
            catalogSource = OnlineTranslationConfig.KILO_CATALOG_SOURCE,
            updatedAtEpochMs = 1_000_000L,
            forceRefresh = false,
        )!!.getOrThrow()
        assertEquals(2, networkCalls)
        assertEquals(1, staleCheck.size)
    }

    @Test
    fun `kilo engine forwards speaker field and retries quality-flagged residual CJK lines`() = runBlocking {
        val sentBodies = mutableListOf<String>()
        var callCount = 0
        val client = mockHttpClient { req ->
            val buf = Buffer()
            req.body?.writeTo(buf)
            sentBodies.add(buf.readUtf8())
            callCount++
            val content = if (callCount == 1) {
                """{"translations":[{"id":0,"translated":"Anh đi 哪里 vậy?"}]}"""
            } else {
                """{"translations":[{"id":0,"translated":"Anh đi đâu vậy?"}]}"""
            }
            jsonResponse(req, 200, openAiChatJson(content))
        }
        val engine = KiloApiTranslationEngine(
            configProvider = { KiloRuntimeConfig(modelId = "kilo-auto/free") },
            dispatchers = dispatchers,
            client = client,
            baseUrl = "https://mock.kilo.local",
            delayMs = { },
        )
        val out = engine.translateBatch(
            TranslationBatchRequest(
                modelPath = "",
                sourceLanguage = SourceLanguage.CHINESE,
                targetLanguage = TargetLanguage.VIETNAMESE,
                sourceTexts = listOf("你去哪里？"),
                lineContexts = listOf(
                    TranslationContextCodec.LineContext(
                        speakerLabel = "SPK_1",
                        speakerPronouns = "anh - em",
                        maxSyllables = 8,
                    )
                ),
            )
        ).getOrThrow()

        assertEquals(2, callCount)
        assertTrue(sentBodies[0].contains("\\\"speaker\\\":\\\"SPK_1\\\""))
        assertEquals(listOf("Anh đi đâu vậy?"), out)
    }

    private fun fakeEngine(handler: (TranslationBatchRequest) -> Result<List<String>>) = object : TranslationEngine {
        override suspend fun translateBatch(
            request: TranslationBatchRequest,
            onProgress: (Int, Int) -> Unit,
        ): Result<List<String>> = handler(request)

        override fun cancel() = Unit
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

    private fun openAiChatJson(content: String): String {
        val escaped = content
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
        return """{"choices":[{"message":{"role":"assistant","content":"$escaped"}}]}"""
    }
}
