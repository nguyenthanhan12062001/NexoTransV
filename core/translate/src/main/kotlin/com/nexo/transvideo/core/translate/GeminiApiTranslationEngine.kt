package com.nexo.transvideo.core.translate

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.TranslationContextCodec
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import com.nexo.transvideo.core.model.TranslationStylePreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class GeminiRuntimeConfig(
    val apiKey: String,
    val modelId: String = OnlineTranslationConfig.DEFAULT_GEMINI_MODEL_ID,
    val stylePreset: TranslationStylePreset = TranslationStylePreset.NATURAL,
    val customStyleInstruction: String = "",
)

fun interface GeminiRuntimeConfigProvider {
    suspend fun getConfig(): GeminiRuntimeConfig
}

class GeminiApiException(
    val httpCode: Int?,
    val isTransient: Boolean,
    override val message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

class GeminiApiTranslationEngine(
    private val configProvider: GeminiRuntimeConfigProvider,
    private val dispatchers: DispatcherProvider,
    private val client: OkHttpClient = defaultGeminiHttpClient(),
    private val baseUrl: String = OkHttpGeminiModelCatalogGateway.DEFAULT_GEMINI_API_BASE_URL,
    private val chunkSize: Int = 25,
) : TranslationEngine {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }
    private val cancelled = AtomicBoolean(false)
    private val activeCall = AtomicReference<Call?>(null)

    override suspend fun translateBatch(
        request: TranslationBatchRequest,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Result<List<String>> = withContext(dispatchers.io) {
        if (request.sourceTexts.isEmpty()) {
            return@withContext Result.success(emptyList())
        }
        cancelled.set(false)
        val runtimeConfig = configProvider.getConfig()
        val apiKey = runtimeConfig.apiKey.trim()
        if (apiKey.isEmpty()) {
            return@withContext Result.failure(
                GeminiApiException(
                    httpCode = 401,
                    isTransient = false,
                    message = "Chưa nhập Gemini API Key. Hãy vào Cài đặt → Model Online để cấu hình.",
                )
            )
        }
        val modelId = runtimeConfig.modelId.trim().removePrefix("models/")
            .ifBlank { OnlineTranslationConfig.DEFAULT_GEMINI_MODEL_ID }

        val total = request.sourceTexts.size
        val results = MutableList(total) { "" }
        val slidingTranslatedHistory = ArrayDeque<String>()
        request.surroundingContextBefore
            .filter { it.isNotBlank() }
            .takeLast(4)
            .forEach { slidingTranslatedHistory.addLast(it.trim()) }

        val systemInstruction = buildDubbingSystemPrompt(
            sourceLanguageName = request.sourceLanguage.promptLanguageName,
            targetLanguageName = request.targetLanguage.displayNameVi,
            stylePreset = runtimeConfig.stylePreset,
            customStyleInstruction = runtimeConfig.customStyleInstruction,
            oneOffInstruction = request.customInstruction,
            conciseMode = request.conciseMode,
        )

        val safeChunkSize = chunkSize.coerceIn(1, 40)
        var offset = 0
        try {
            while (offset < total) {
                if (cancelled.get()) {
                    return@withContext Result.failure(CancellationException("Đã hủy dịch Gemini."))
                }
                val end = minOf(total, offset + safeChunkSize)
                val indices = (offset until end).toList()
                val contextBefore = buildList {
                    addAll(slidingTranslatedHistory.toList().takeLast(4))
                    if (isEmpty()) {
                        request.lineContexts?.getOrNull(offset)?.prevContext
                            ?.takeIf { it.isNotBlank() }
                            ?.let { add(it.trim()) }
                    }
                }
                val contextAfter = buildList {
                    if (end < total) {
                        request.sourceTexts.subList(end, minOf(total, end + 2))
                            .filter { it.isNotBlank() }
                            .forEach { add(it.trim()) }
                    } else if (request.surroundingContextAfter.isNotEmpty()) {
                        request.surroundingContextAfter
                            .filter { it.isNotBlank() }
                            .take(2)
                            .forEach { add(it.trim()) }
                    } else {
                        request.lineContexts?.getOrNull(end - 1)?.nextContext
                            ?.takeIf { it.isNotBlank() }
                            ?.let { add(it.trim()) }
                    }
                }

                val translatedMap = translateChunkWithMissingRetry(
                    apiKey = apiKey,
                    modelId = modelId,
                    systemInstruction = systemInstruction,
                    request = request,
                    indices = indices,
                    contextBefore = contextBefore,
                    contextAfter = contextAfter,
                )

                for (idx in indices) {
                    val out = translatedMap[idx]?.trim().orEmpty()
                        .ifBlank { request.sourceTexts[idx] }
                    results[idx] = out
                    if (out.isNotBlank()) {
                        slidingTranslatedHistory.addLast(out)
                        while (slidingTranslatedHistory.size > 4) {
                            slidingTranslatedHistory.removeFirst()
                        }
                    }
                }
                offset = end
                onProgress(offset, total)
            }
            Result.success(results)
        } catch (ce: CancellationException) {
            Result.failure(ce)
        } catch (e: GeminiApiException) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(
                GeminiApiException(
                    httpCode = null,
                    isTransient = true,
                    message = "Không thể kết nối Gemini API: ${e.message ?: "lỗi mạng"}",
                    cause = e,
                )
            )
        } catch (e: Exception) {
            Result.failure(
                GeminiApiException(
                    httpCode = null,
                    isTransient = false,
                    message = "Lỗi dịch Gemini: ${e.message ?: "không xác định"}",
                    cause = e,
                )
            )
        } finally {
            activeCall.set(null)
        }
    }

    override fun cancel() {
        cancelled.set(true)
        activeCall.getAndSet(null)?.cancel()
    }

    private suspend fun translateChunkWithMissingRetry(
        apiKey: String,
        modelId: String,
        systemInstruction: String,
        request: TranslationBatchRequest,
        indices: List<Int>,
        contextBefore: List<String>,
        contextAfter: List<String>,
    ): Map<Int, String> {
        val firstMap = callGeminiChunk(
            apiKey = apiKey,
            modelId = modelId,
            systemInstruction = systemInstruction,
            request = request,
            indices = indices,
            contextBefore = contextBefore,
            contextAfter = contextAfter,
        )
        val missing = indices.filter { idx -> firstMap[idx].isNullOrBlank() }
        if (missing.isEmpty() || cancelled.get()) {
            return firstMap
        }
        val merged = HashMap(firstMap)
        val retryMap = runCatching {
            callGeminiChunk(
                apiKey = apiKey,
                modelId = modelId,
                systemInstruction = systemInstruction,
                request = request,
                indices = missing,
                contextBefore = contextBefore,
                contextAfter = contextAfter,
            )
        }.getOrDefault(emptyMap())
        merged.putAll(retryMap)
        return merged
    }

    private suspend fun callGeminiChunk(
        apiKey: String,
        modelId: String,
        systemInstruction: String,
        request: TranslationBatchRequest,
        indices: List<Int>,
        contextBefore: List<String>,
        contextAfter: List<String>,
    ): Map<Int, String> {
        val glossaryPairs = request.lineContexts
            ?.flatMap { it?.glossary.orEmpty() }
            ?.distinct()
            .orEmpty()

        val userPayloadJson = buildJsonObject {
            put("source_language", request.sourceLanguage.promptLanguageName)
            put("target_language", request.targetLanguage.displayNameVi)
            put("concise_mode", request.conciseMode)
            if (glossaryPairs.isNotEmpty()) {
                put(
                    "glossary",
                    buildJsonArray {
                        glossaryPairs.forEach { (src, tgt) ->
                            add(
                                buildJsonObject {
                                    put("source", src)
                                    put("target", tgt)
                                }
                            )
                        }
                    }
                )
            }
            if (contextBefore.isNotEmpty()) {
                put(
                    "context_before",
                    buildJsonArray { contextBefore.forEach { add(JsonPrimitive(it)) } }
                )
            }
            if (contextAfter.isNotEmpty()) {
                put(
                    "context_after",
                    buildJsonArray { contextAfter.forEach { add(JsonPrimitive(it)) } }
                )
            }
            put(
                "items",
                buildJsonArray {
                    indices.forEach { idx ->
                        val ctx = request.lineContexts?.getOrNull(idx)
                        add(
                            buildJsonObject {
                                put("id", idx)
                                put("text", request.sourceTexts[idx])
                                val maxSyl = ctx?.maxSyllables
                                if (maxSyl != null && maxSyl > 0) {
                                    put("max_syllables", maxSyl)
                                }
                                val pronouns = ctx?.speakerPronouns
                                if (!pronouns.isNullOrBlank()) {
                                    put("pronouns", pronouns)
                                }
                            }
                        )
                    }
                }
            )
        }.toString()

        val lowerModel = modelId.lowercase(Locale.US)
        val supportsSystemAndSchema = !lowerModel.startsWith("gemma-")

        val requestBodyJson = buildJsonObject {
            if (supportsSystemAndSchema) {
                put(
                    "systemInstruction",
                    buildJsonObject {
                        put(
                            "parts",
                            buildJsonArray {
                                add(buildJsonObject { put("text", systemInstruction) })
                            }
                        )
                    }
                )
            }
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "parts",
                                buildJsonArray {
                                    val promptText = if (supportsSystemAndSchema) {
                                        userPayloadJson
                                    } else {
                                        "$systemInstruction\n\nINPUT JSON:\n$userPayloadJson"
                                    }
                                    add(buildJsonObject { put("text", promptText) })
                                }
                            )
                        }
                    )
                }
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("temperature", 0.25)
                    put("maxOutputTokens", 8192)
                    if (supportsSystemAndSchema) {
                        put("responseMimeType", "application/json")
                        put("responseSchema", TRANSLATION_RESPONSE_SCHEMA)
                    }
                }
            )
        }.toString()

        val normalizedBase = baseUrl.trimEnd('/')
        val url = "$normalizedBase/v1beta/models/$modelId:generateContent"
        val httpRequest = Request.Builder()
            .url(url)
            .post(requestBodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json; charset=utf-8")
            .build()

        var attempt = 0
        val maxRetries = 2
        while (true) {
            if (cancelled.get()) {
                throw CancellationException("Đã hủy dịch Gemini.")
            }
            val call = client.newCall(httpRequest)
            activeCall.set(call)
            try {
                call.execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        return parseTranslationsFromResponse(rawBody, indices)
                    }
                    val transient = response.code in setOf(429, 500, 502, 503, 504)
                    if (transient && attempt < maxRetries && !cancelled.get()) {
                        attempt++
                        delay(1_200L * attempt)
                        continue
                    }
                    throw GeminiApiException(
                        httpCode = response.code,
                        isTransient = transient,
                        message = mapGeminiHttpError(response.code, rawBody),
                    )
                }
            } catch (ioe: IOException) {
                if (ioe is GeminiApiException) throw ioe
                if (cancelled.get()) {
                    throw CancellationException("Đã hủy dịch Gemini.")
                }
                if (attempt < maxRetries) {
                    attempt++
                    delay(1_000L * attempt)
                    continue
                }
                throw GeminiApiException(
                    httpCode = null,
                    isTransient = true,
                    message = "Không thể kết nối Gemini API: ${ioe.message ?: "lỗi mạng"}",
                    cause = ioe,
                )
            } finally {
                activeCall.compareAndSet(call, null)
            }
        }
    }

    private fun parseTranslationsFromResponse(
        rawBody: String,
        expectedIndices: List<Int>,
    ): Map<Int, String> {
        val envelope = json.decodeFromString(GeminiGenerateContentResponse.serializer(), rawBody)
        val rawText = envelope.candidates
            .firstOrNull()
            ?.content
            ?.parts
            ?.mapNotNull { it.text }
            ?.joinToString("")
            ?.trim()
            .orEmpty()

        if (rawText.isBlank()) {
            throw GeminiApiException(
                httpCode = null,
                isTransient = true,
                message = "Gemini trả về phản hồi trống.",
            )
        }
        val cleanedJson = stripOptionalMarkdownFence(rawText)
        val parsed = json.decodeFromString(GeminiTranslationOutput.serializer(), cleanedJson)
        val expectedSet = expectedIndices.toSet()
        val out = HashMap<Int, String>(expectedIndices.size)
        for (item in parsed.translations) {
            if (item.id in expectedSet) {
                val cleaned = TranslationContextCodec.stripContextPrefix(item.translated).trim()
                if (cleaned.isNotEmpty()) {
                    out[item.id] = cleaned
                }
            }
        }
        return out
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val TRANSLATION_RESPONSE_SCHEMA: JsonObject = buildJsonObject {
            put("type", "OBJECT")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "translations",
                        buildJsonObject {
                            put("type", "ARRAY")
                            put(
                                "items",
                                buildJsonObject {
                                    put("type", "OBJECT")
                                    put(
                                        "properties",
                                        buildJsonObject {
                                            put("id", buildJsonObject { put("type", "INTEGER") })
                                            put("translated", buildJsonObject { put("type", "STRING") })
                                        }
                                    )
                                    put(
                                        "required",
                                        JsonArray(listOf(JsonPrimitive("id"), JsonPrimitive("translated")))
                                    )
                                }
                            )
                        }
                    )
                }
            )
            put("required", JsonArray(listOf(JsonPrimitive("translations"))))
        }

        fun buildDubbingSystemPrompt(
            sourceLanguageName: String,
            targetLanguageName: String,
            stylePreset: TranslationStylePreset,
            customStyleInstruction: String = "",
            oneOffInstruction: String? = null,
            conciseMode: Boolean = false,
        ): String = buildString {
            appendLine(
                "Bạn là biên dịch viên chuyên nghiệp dịch phụ đề lồng tiếng video từ $sourceLanguageName sang $targetLanguageName tự nhiên (spoken Vietnamese)."
            )
            appendLine()
            appendLine("QUY TẮC BẮT BUỘC:")
            appendLine("1. Dịch mượt mà, đúng văn nói tiếng Việt để đọc lồng tiếng (TTS), tránh dịch cứng nhắc từng chữ.")
            appendLine("2. Giữ nhất quán xưng hô (anh/em, tôi/bạn, tao/mày, ta/ngươi...) dựa theo ngữ cảnh `context_before`, `context_after` và trường `pronouns` nếu có.")
            appendLine("3. TUYỆT ĐỐI tuân thủ từ điển thuật ngữ (`glossary`) nếu được cung cấp.")
            appendLine("4. Bám sát giới hạn độ dài `max_syllables` của từng câu (nếu có) để giọng lồng tiếng khớp khung thời gian video mà không phải tua nhanh.")
            if (conciseMode) {
                appendLine("   - CHẾ ĐỘ CÔ ĐỌNG ĐANG BẬT (`concise_mode = true`): ưu tiên rút gọn câu thật ngắn, súc tích nhưng giữ đủ ý chính.")
            }
            appendLine("5. Chỉ dịch các mục nằm trong mảng `items`; KHÔNG dịch lại `context_before` hay `context_after`.")
            appendLine("6. Giữ nguyên số lượng và đúng từng `id` trong `items`, không gộp dòng, không tách dòng, không thêm lời giải thích hay dấu ngoặc kép thừa.")
            appendLine("7. Chỉ trả về đúng JSON hợp lệ theo schema: {\"translations\": [{\"id\": <số>, \"translated\": \"<câu tiếng Việt>\"}]}.")
            appendLine()
            appendLine("PHONG CÁCH DỊCH:")
            appendLine("- ${stylePreset.promptGuidance}")
            val trimmedCustom = customStyleInstruction.trim()
            if (trimmedCustom.isNotEmpty()) {
                appendLine("- Hướng dẫn tùy chỉnh từ cài đặt: $trimmedCustom")
            }
            val trimmedOneOff = oneOffInstruction?.trim().orEmpty()
            if (trimmedOneOff.isNotEmpty()) {
                appendLine("- Yêu cầu ưu tiên riêng cho đợt dịch này: $trimmedOneOff")
            }
        }.trim()

        internal fun stripOptionalMarkdownFence(raw: String): String {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("```")) return trimmed
            val firstNewline = trimmed.indexOf('\n')
            if (firstNewline < 0) return trimmed
            val withoutOpening = trimmed.substring(firstNewline + 1)
            val closingIdx = withoutOpening.lastIndexOf("```")
            return if (closingIdx >= 0) {
                withoutOpening.substring(0, closingIdx).trim()
            } else {
                withoutOpening.trim()
            }
        }
    }
}

@Serializable
internal data class GeminiGenerateContentResponse(
    val candidates: List<GeminiCandidate> = emptyList(),
)

@Serializable
internal data class GeminiCandidate(
    val content: GeminiContent? = null,
)

@Serializable
internal data class GeminiContent(
    val parts: List<GeminiPart> = emptyList(),
)

@Serializable
internal data class GeminiPart(
    val text: String? = null,
)

@Serializable
internal data class GeminiTranslationOutput(
    val translations: List<GeminiTranslatedLine> = emptyList(),
)

@Serializable
internal data class GeminiTranslatedLine(
    val id: Int,
    val translated: String = "",
)
