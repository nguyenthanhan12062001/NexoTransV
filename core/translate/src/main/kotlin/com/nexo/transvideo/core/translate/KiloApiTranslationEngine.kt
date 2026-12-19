package com.nexo.transvideo.core.translate

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.TranslationContextCodec
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import com.nexo.transvideo.core.model.TranslationStylePreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class KiloRuntimeConfig(
    val modelId: String = OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID,
    val stylePreset: TranslationStylePreset = TranslationStylePreset.NATURAL,
    val customStyleInstruction: String = "",
)

fun interface KiloRuntimeConfigProvider {
    suspend fun getConfig(): KiloRuntimeConfig
}

class KiloApiException(
    val httpCode: Int?,
    val errorCode: String? = null,
    val isQuotaExhausted: Boolean = false,
    val isTransient: Boolean = false,
    val isModelRetired: Boolean = false,
    val retryAfterSeconds: Long? = null,
    override val message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

class KiloApiTranslationEngine(
    private val configProvider: KiloRuntimeConfigProvider,
    private val dispatchers: DispatcherProvider,
    private val client: OkHttpClient = defaultKiloHttpClient(),
    private val baseUrl: String = OkHttpKiloModelCatalogGateway.DEFAULT_KILO_BASE_URL,
    private val chunkSize: Int = 20,
    private val delayMs: suspend (Long) -> Unit = { delay(it) },
    private val onModelRetired: (suspend (retiredModelId: String) -> Unit)? = null,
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
        var activeModelId = runtimeConfig.modelId.trim()
            .ifBlank { OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID }

        val total = request.sourceTexts.size
        val results = MutableList(total) { "" }
        val slidingTranslatedHistory = ArrayDeque<String>()
        request.surroundingContextBefore
            .filter { it.isNotBlank() }
            .takeLast(4)
            .forEach { slidingTranslatedHistory.addLast(it.trim()) }

        val systemInstruction = GeminiApiTranslationEngine.buildDubbingSystemPrompt(
            sourceLanguageName = request.sourceLanguage.promptLanguageName,
            targetLanguageName = request.targetLanguage.displayNameVi,
            stylePreset = runtimeConfig.stylePreset,
            customStyleInstruction = runtimeConfig.customStyleInstruction,
            oneOffInstruction = request.customInstruction,
            conciseMode = request.conciseMode,
        )

        val safeChunkSize = chunkSize.coerceIn(1, 35)
        var offset = 0
        try {
            while (offset < total) {
                if (cancelled.get()) {
                    return@withContext Result.failure(CancellationException("Đã hủy dịch Kilo Free."))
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

                val (translatedMap, resolvedModelId) = translateChunkWithMissingRetry(
                    modelId = activeModelId,
                    systemInstruction = systemInstruction,
                    request = request,
                    indices = indices,
                    contextBefore = contextBefore,
                    contextAfter = contextAfter,
                )
                activeModelId = resolvedModelId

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
        } catch (e: KiloApiException) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(
                KiloApiException(
                    httpCode = null,
                    isTransient = true,
                    message = "Không thể kết nối Kilo Free: ${e.message ?: "lỗi mạng"}",
                    cause = e,
                )
            )
        } catch (e: Exception) {
            Result.failure(
                KiloApiException(
                    httpCode = null,
                    isTransient = false,
                    message = "Lỗi dịch Kilo Free: ${e.message ?: "không xác định"}",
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
        modelId: String,
        systemInstruction: String,
        request: TranslationBatchRequest,
        indices: List<Int>,
        contextBefore: List<String>,
        contextAfter: List<String>,
    ): Pair<Map<Int, String>, String> {
        val (firstMap, effectiveModelId) = callKiloChunk(
            initialModelId = modelId,
            systemInstruction = systemInstruction,
            request = request,
            indices = indices,
            contextBefore = contextBefore,
            contextAfter = contextAfter,
        )
        val missing = indices.filter { idx -> firstMap[idx].isNullOrBlank() }
        if (missing.isEmpty() || cancelled.get()) {
            return firstMap to effectiveModelId
        }
        val merged = HashMap(firstMap)
        val retryPair = runCatching {
            callKiloChunk(
                initialModelId = effectiveModelId,
                systemInstruction = systemInstruction,
                request = request,
                indices = missing,
                contextBefore = contextBefore,
                contextAfter = contextAfter,
            )
        }.getOrNull()
        if (retryPair != null) {
            merged.putAll(retryPair.first)
            return merged to retryPair.second
        }
        return merged to effectiveModelId
    }

    private suspend fun callKiloChunk(
        initialModelId: String,
        systemInstruction: String,
        request: TranslationBatchRequest,
        indices: List<Int>,
        contextBefore: List<String>,
        contextAfter: List<String>,
    ): Pair<Map<Int, String>, String> {
        val userPayloadJson = buildUserPayloadJson(request, indices, contextBefore, contextAfter)
        val normalizedBase = baseUrl.trimEnd('/')
        val url = "$normalizedBase/chat/completions"

        var currentModelId = initialModelId
        var includeReasoningControl = !isKiloAutoRouterModel(currentModelId)
        var fellBackFromRetiredModel = false
        var rateAttempt = 0
        var transientAttempt = 0
        val maxRateRetries = KiloFreeLimit.BACKOFF_DELAYS_MS.size // 6 progressive steps (~61s total)
        val maxTransientRetries = 2

        while (true) {
            if (cancelled.get()) {
                throw CancellationException("Đã hủy dịch Kilo Free.")
            }

            val requestBodyJson = buildChatRequestBodyJson(
                modelId = currentModelId,
                systemInstruction = systemInstruction,
                userPayloadJson = userPayloadJson,
                includeReasoningNone = includeReasoningControl && !isKiloAutoRouterModel(currentModelId),
            )

            val httpRequest = Request.Builder()
                .url(url)
                .post(requestBodyJson.toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .header("User-Agent", OkHttpKiloModelCatalogGateway.USER_AGENT)
                .build()

            val call = client.newCall(httpRequest)
            activeCall.set(call)
            try {
                call.execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    val retryAfterHeader = response.header("Retry-After")

                    if (response.isSuccessful) {
                        val inBodyError = KiloFreeLimit.detectInBodyError(
                            rawBody = rawBody,
                            retryAfterHeader = retryAfterHeader,
                        )
                        if (inBodyError != null) {
                            val limit = inBodyError.parsedLimit
                            if (limit != null) {
                                if (limit.isRetryable && rateAttempt < maxRateRetries && !cancelled.get()) {
                                    val waitMs = KiloFreeLimit.computeBackoffDelayMs(rateAttempt, limit.retryAfterSeconds)
                                    rateAttempt++
                                    delayMs(waitMs)
                                    continue
                                }
                                throw KiloApiException(
                                    httpCode = inBodyError.httpStatusHint ?: 429,
                                    errorCode = limit.errorCode,
                                    isQuotaExhausted = limit.kind == KiloFreeLimit.Kind.QUOTA,
                                    isTransient = limit.isRetryable,
                                    retryAfterSeconds = limit.retryAfterSeconds,
                                    message = limit.userMessage,
                                )
                            }
                            if (inBodyError.isModelRetired &&
                                !fellBackFromRetiredModel &&
                                currentModelId != OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID
                            ) {
                                runCatching { onModelRetired?.invoke(currentModelId) }
                                currentModelId = OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID
                                includeReasoningControl = false
                                fellBackFromRetiredModel = true
                                rateAttempt = 0
                                transientAttempt = 0
                                continue
                            }
                            if (inBodyError.isTransient && transientAttempt < maxTransientRetries && !cancelled.get()) {
                                val waitMs = KiloFreeLimit.computeBackoffDelayMs(transientAttempt, null)
                                transientAttempt++
                                delayMs(waitMs)
                                continue
                            }
                            throw KiloApiException(
                                httpCode = inBodyError.httpStatusHint,
                                errorCode = inBodyError.code,
                                isTransient = inBodyError.isTransient,
                                isModelRetired = inBodyError.isModelRetired,
                                message = inBodyError.message,
                            )
                        }
                        return parseOpenAiTranslations(rawBody, indices) to currentModelId
                    }

                    if (response.code == 429) {
                        val limit = KiloFreeLimit.classifyHttp429(
                            rawBody = rawBody,
                            retryAfterHeader = retryAfterHeader,
                        )
                        if (limit.isRetryable && rateAttempt < maxRateRetries && !cancelled.get()) {
                            val waitMs = KiloFreeLimit.computeBackoffDelayMs(rateAttempt, limit.retryAfterSeconds)
                            rateAttempt++
                            delayMs(waitMs)
                            continue
                        }
                        throw KiloApiException(
                            httpCode = 429,
                            errorCode = limit.errorCode,
                            isQuotaExhausted = limit.kind == KiloFreeLimit.Kind.QUOTA,
                            isTransient = limit.isRetryable,
                            retryAfterSeconds = limit.retryAfterSeconds,
                            message = limit.userMessage,
                        )
                    }

                    // Graceful fallback if a specific upstream model rejects the `reasoning` parameter.
                    if (response.code == 400 &&
                        includeReasoningControl &&
                        !isKiloAutoRouterModel(currentModelId) &&
                        rawBody.contains("reasoning", ignoreCase = true)
                    ) {
                        includeReasoningControl = false
                        continue
                    }

                    // Auto-sanitize retired/removed Kilo models (HTTP 404 / 410) back to kilo-auto/free.
                    val isModelRetired = response.code == 404 || response.code == 410
                    if (isModelRetired &&
                        !fellBackFromRetiredModel &&
                        currentModelId != OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID
                    ) {
                        runCatching { onModelRetired?.invoke(currentModelId) }
                        currentModelId = OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID
                        includeReasoningControl = false
                        fellBackFromRetiredModel = true
                        rateAttempt = 0
                        transientAttempt = 0
                        continue
                    }

                    val transient = response.code in RETRYABLE_HTTP_CODES
                    if (transient && transientAttempt < maxTransientRetries && !cancelled.get()) {
                        val waitMs = KiloFreeLimit.computeBackoffDelayMs(transientAttempt, null)
                        transientAttempt++
                        delayMs(waitMs)
                        continue
                    }

                    throw KiloApiException(
                        httpCode = response.code,
                        isTransient = transient,
                        isModelRetired = isModelRetired,
                        message = mapKiloChatHttpError(response.code, rawBody),
                    )
                }
            } catch (ioe: IOException) {
                if (ioe is KiloApiException) throw ioe
                if (cancelled.get()) {
                    throw CancellationException("Đã hủy dịch Kilo Free.")
                }
                if (transientAttempt < maxTransientRetries) {
                    val waitMs = KiloFreeLimit.computeBackoffDelayMs(transientAttempt, null)
                    transientAttempt++
                    delayMs(waitMs)
                    continue
                }
                throw KiloApiException(
                    httpCode = null,
                    isTransient = true,
                    message = "Không thể kết nối Kilo Free: ${ioe.message ?: "lỗi mạng"}",
                    cause = ioe,
                )
            } finally {
                activeCall.compareAndSet(call, null)
            }
        }
    }

    private fun buildUserPayloadJson(
        request: TranslationBatchRequest,
        indices: List<Int>,
        contextBefore: List<String>,
        contextAfter: List<String>,
    ): String {
        val glossaryPairs = request.lineContexts
            ?.flatMap { it?.glossary.orEmpty() }
            ?.distinct()
            .orEmpty()

        return buildJsonObject {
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
                put("context_before", buildJsonArray { contextBefore.forEach { add(JsonPrimitive(it)) } })
            }
            if (contextAfter.isNotEmpty()) {
                put("context_after", buildJsonArray { contextAfter.forEach { add(JsonPrimitive(it)) } })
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
    }

    private fun parseOpenAiTranslations(
        rawBody: String,
        expectedIndices: List<Int>,
    ): Map<Int, String> {
        val rawContent = extractAssistantMessageContent(rawBody).trim()
        if (rawContent.isBlank()) {
            throw KiloApiException(
                httpCode = null,
                isTransient = true,
                message = "Kilo Free trả về phản hồi trống.",
            )
        }
        val cleaned = extractJsonObjectText(stripThinkingAndFence(rawContent))
        val expectedSet = expectedIndices.toSet()
        val out = HashMap<Int, String>(expectedIndices.size)

        val element = json.parseToJsonElement(cleaned)
        val itemsArray: JsonArray = when (element) {
            is JsonObject -> (element["translations"] as? JsonArray)
                ?: (element["items"] as? JsonArray)
                ?: JsonArray(emptyList())
            is JsonArray -> element
            else -> JsonArray(emptyList())
        }
        for (itemEl in itemsArray) {
            val obj = itemEl as? JsonObject ?: continue
            val id = obj["id"]?.jsonPrimitive?.intOrNull ?: continue
            if (id !in expectedSet) continue
            val rawText = obj["translated"]?.jsonPrimitive?.contentOrNull
                ?: obj["text"]?.jsonPrimitive?.contentOrNull
                ?: continue
            val sanitized = TranslationContextCodec.stripContextPrefix(rawText).trim()
            if (sanitized.isNotEmpty()) {
                out[id] = sanitized
            }
        }
        return out
    }

    private fun extractAssistantMessageContent(rawBody: String): String {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val firstChoice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return ""
        val message = firstChoice["message"] as? JsonObject ?: return ""
        val contentEl = message["content"] ?: return ""
        return when (contentEl) {
            is JsonPrimitive -> contentEl.contentOrNull.orEmpty()
            is JsonArray -> buildString {
                for (part in contentEl) {
                    val piece = when (part) {
                        is JsonPrimitive -> part.contentOrNull.orEmpty()
                        is JsonObject -> {
                            val type = (part["type"] as? JsonPrimitive)?.contentOrNull
                            // Skip explicit reasoning/thinking parts when structured content array is returned
                            if (type.equals("thinking", ignoreCase = true) ||
                                type.equals("reasoning", ignoreCase = true)
                            ) {
                                ""
                            } else {
                                (part["text"] as? JsonPrimitive)?.contentOrNull
                                    ?: (part["content"] as? JsonPrimitive)?.contentOrNull
                                    ?: ""
                            }
                        }
                        else -> ""
                    }
                    if (piece.isNotEmpty()) {
                        append(piece)
                    }
                }
            }
            else -> ""
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val THINK_BLOCK_REGEX = Regex("(?is)<think>.*?</think>")
        private val RETRYABLE_HTTP_CODES = setOf(408, 500, 502, 503, 504)

        internal fun isKiloAutoRouterModel(modelId: String): Boolean {
            val trimmed = modelId.trim()
            return trimmed.equals("kilo-auto", ignoreCase = true) ||
                trimmed.startsWith("kilo-auto/", ignoreCase = true)
        }

        internal fun buildChatRequestBodyJson(
            modelId: String,
            systemInstruction: String,
            userPayloadJson: String,
            includeReasoningNone: Boolean,
        ): String = buildJsonObject {
            put("model", modelId)
            put("stream", false)
            put("temperature", 0.25)
            if (includeReasoningNone) {
                put(
                    "reasoning",
                    buildJsonObject {
                        put("effort", "none")
                    }
                )
            }
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemInstruction)
                        }
                    )
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", userPayloadJson)
                        }
                    )
                }
            )
        }.toString()

        internal fun stripThinkingAndFence(raw: String): String {
            val withoutThink = THINK_BLOCK_REGEX.replace(raw, "").trim()
            return GeminiApiTranslationEngine.stripOptionalMarkdownFence(withoutThink)
        }

        internal fun extractJsonObjectText(cleaned: String): String {
            val trimmed = cleaned.trim()
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) return trimmed
            val firstObj = trimmed.indexOf('{')
            val lastObj = trimmed.lastIndexOf('}')
            if (firstObj >= 0 && lastObj > firstObj) {
                return trimmed.substring(firstObj, lastObj + 1)
            }
            val firstArr = trimmed.indexOf('[')
            val lastArr = trimmed.lastIndexOf(']')
            if (firstArr >= 0 && lastArr > firstArr) {
                return trimmed.substring(firstArr, lastArr + 1)
            }
            return trimmed
        }

        private fun mapKiloChatHttpError(code: Int, rawBody: String): String {
            val detail = runCatching {
                val root = Json { ignoreUnknownKeys = true; isLenient = true }
                    .parseToJsonElement(rawBody).jsonObject
                (root["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: root["message"]?.jsonPrimitive?.contentOrNull
            }.getOrNull()?.trim().orEmpty()

            return when (code) {
                404 -> "Model Kilo Free đã chọn không còn tồn tại (HTTP 404). Hãy bấm tải lại danh sách model."
                410 -> "Model Kilo Free đã chọn đã ngừng phục vụ (HTTP 410). Hãy tải lại danh sách model để chọn model miễn phí mới."
                408 -> "Yêu cầu tới Kilo Free bị quá thời gian chờ (HTTP 408). Vui lòng thử lại."
                500, 502, 503, 504 -> "Máy chủ Kilo Free đang quá tải tạm thời (HTTP $code)."
                else -> "Lỗi Kilo Free (HTTP $code)${if (detail.isNotBlank()) ": $detail" else ""}"
            }
        }
    }
}
