package com.nexo.transvideo.core.translate

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.OnlineGeminiModelOption
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

interface GeminiModelCatalogGateway {
    suspend fun fetchAvailableModels(
        apiKey: String,
        freeOnly: Boolean = true,
    ): Result<List<OnlineGeminiModelOption>>
}

class OkHttpGeminiModelCatalogGateway(
    private val dispatchers: DispatcherProvider,
    private val client: OkHttpClient = defaultGeminiHttpClient(),
    private val baseUrl: String = DEFAULT_GEMINI_API_BASE_URL,
) : GeminiModelCatalogGateway {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override suspend fun fetchAvailableModels(
        apiKey: String,
        freeOnly: Boolean,
    ): Result<List<OnlineGeminiModelOption>> = withContext(dispatchers.io) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Vui lòng nhập Gemini API Key."))
        }
        val normalizedBase = baseUrl.trimEnd('/')
        val url = "$normalizedBase/v1beta/models?pageSize=200"
        val request = Request.Builder()
            .url(url)
            .get()
            .header("x-goog-api-key", trimmedKey)
            .header("Accept", "application/json")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IOException(mapGeminiHttpError(response.code, body))
                    )
                }
                val parsed = json.decodeFromString(GeminiModelsListResponse.serializer(), body)
                val filtered = filterAndRankGeminiModels(parsed.models, freeOnly = freeOnly)
                if (filtered.isEmpty()) {
                    return@withContext Result.failure(
                        IllegalStateException(
                            if (freeOnly) {
                                "API Key hợp lệ nhưng không tìm thấy model Free hỗ trợ dịch văn bản. Thử tắt bộ lọc Free."
                            } else {
                                "API Key hợp lệ nhưng không có model generateContent khả dụng."
                            }
                        )
                    )
                }
                Result.success(filtered)
            }
        } catch (e: IOException) {
            Result.failure(IOException("Không thể kết nối Gemini API: ${e.message ?: "lỗi mạng"}", e))
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Lỗi đọc danh sách model Gemini: ${e.message}", e))
        }
    }

    companion object {
        const val DEFAULT_GEMINI_API_BASE_URL: String = "https://generativelanguage.googleapis.com"

        private val EXCLUDED_MODEL_KEYWORDS = listOf(
            "embedding",
            "aqa",
            "imagen",
            "veo",
            "tts",
            "audio",
            "live",
            "robotics",
            "computer-use",
            "deep-research",
            "lyria",
            "image",
            "vision",
            "tuning",
            "bisociative",
            "nano-banana",
            "1.0",
            "1.5",
        )

        internal fun filterAndRankGeminiModels(
            rawModels: List<GeminiModelDescriptor>,
            freeOnly: Boolean,
        ): List<OnlineGeminiModelOption> {
            val mapped = rawModels.mapNotNull { item ->
                if ("generateContent" !in item.supportedGenerationMethods) return@mapNotNull null
                val modelId = item.name.removePrefix("models/").trim()
                if (modelId.isEmpty()) return@mapNotNull null
                val lower = modelId.lowercase(Locale.US)
                if (!(lower.startsWith("gemini-") || lower.startsWith("gemma-"))) return@mapNotNull null
                if (EXCLUDED_MODEL_KEYWORDS.any { it in lower }) return@mapNotNull null

                val isFreeFriendly = isFreeTierFriendlyModel(lower)
                if (freeOnly && !isFreeFriendly) return@mapNotNull null

                OnlineGeminiModelOption(
                    modelId = modelId,
                    displayName = item.displayName.ifBlank { modelId },
                    description = item.description.trim(),
                    isFreeTierFriendly = isFreeFriendly,
                )
            }
            return mapped
                .distinctBy { it.modelId }
                .sortedWith(
                    compareByDescending<OnlineGeminiModelOption> { rankModelPriority(it.modelId) }
                        .thenBy { it.modelId }
                )
        }

        internal fun isFreeTierFriendlyModel(lowerModelId: String): Boolean {
            if ("ultra" in lowerModelId || "paid" in lowerModelId) return false
            if ("flash" in lowerModelId || "lite" in lowerModelId || "hydrogen" in lowerModelId) return true
            if (lowerModelId.startsWith("gemma-")) return true
            return false
        }

        private fun rankModelPriority(modelId: String): Int {
            val lower = modelId.lowercase(Locale.US)
            var score = 0
            if ("flash-lite" in lower) score += 40
            else if ("flash" in lower) score += 35
            else if ("hydrogen" in lower) score += 30
            else if (lower.startsWith("gemma-")) score += 10
            if ("4" in lower) score += 25
            else if ("3.8" in lower || "3.5" in lower || "3." in lower) score += 20
            else if ("2.5" in lower) score += 15
            else if ("2.0" in lower) score += 10
            if ("latest" in lower) score += 5
            if ("preview" in lower || "exp" in lower) score -= 2
            return score
        }
    }
}

@Serializable
internal data class GeminiModelsListResponse(
    val models: List<GeminiModelDescriptor> = emptyList(),
)

@Serializable
internal data class GeminiModelDescriptor(
    val name: String = "",
    val displayName: String = "",
    val description: String = "",
    val supportedGenerationMethods: List<String> = emptyList(),
)

internal fun defaultGeminiHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .build()

internal fun mapGeminiHttpError(code: Int, rawBody: String): String {
    val apiMessage = runCatching {
        val parsed = Json { ignoreUnknownKeys = true }
            .decodeFromString(GeminiErrorEnvelope.serializer(), rawBody)
        parsed.error?.message?.trim().orEmpty()
    }.getOrDefault("")

    return when (code) {
        400 -> if (apiMessage.contains("API key", ignoreCase = true)) {
            "Gemini API Key không hợp lệ. Hãy kiểm tra lại khóa trong Cài đặt."
        } else {
            "Yêu cầu Gemini API không hợp lệ (HTTP 400)${if (apiMessage.isNotBlank()) ": $apiMessage" else ""}"
        }
        401, 403 -> "Gemini API Key không đúng hoặc không có quyền truy cập (HTTP $code)."
        404 -> "Model Gemini đã chọn không còn tồn tại (HTTP 404). Hãy tải lại danh sách model."
        429 -> "Gemini API đã chạm giới hạn quota / tốc độ (HTTP 429). Vui lòng chờ hoặc chuyển model khác."
        500, 502, 503, 504 -> "Máy chủ Gemini đang quá tải tạm thời (HTTP $code)."
        else -> "Lỗi Gemini API (HTTP $code)${if (apiMessage.isNotBlank()) ": $apiMessage" else ""}"
    }
}

@Serializable
internal data class GeminiErrorEnvelope(
    val error: GeminiErrorDetail? = null,
)

@Serializable
internal data class GeminiErrorDetail(
    val code: Int? = null,
    val message: String? = null,
    val status: String? = null,
)
