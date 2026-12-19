package com.nexo.transvideo.core.translate

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.OnlineKiloModelOption
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

object KiloCatalogSync {
    const val AUTO_REFRESH_TTL_MS: Long = 5 * 60 * 1_000L // 5 minutes

    fun isStale(
        cachedModels: List<OnlineKiloModelOption>,
        catalogSource: String,
        updatedAtEpochMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = AUTO_REFRESH_TTL_MS,
    ): Boolean {
        if (catalogSource != OnlineTranslationConfig.KILO_CATALOG_SOURCE || cachedModels.isEmpty()) {
            return true
        }
        if (updatedAtEpochMs <= 0L) return true
        return (nowMs - updatedAtEpochMs) >= ttlMs
    }
}

interface KiloModelCatalogGateway {
    suspend fun fetchFreeModels(): Result<List<OnlineKiloModelOption>>

    /**
     * Fetches the Kilo Free catalog only when [forceRefresh] is true or the cached catalog is stale
     * (missing, wrong source, or older than [ttlMs]). Returns `null` when the current cache is fresh
     * and no network request was required.
     */
    suspend fun fetchFreeModelsIfStale(
        cachedModels: List<OnlineKiloModelOption>,
        catalogSource: String,
        updatedAtEpochMs: Long,
        forceRefresh: Boolean = false,
        ttlMs: Long = KiloCatalogSync.AUTO_REFRESH_TTL_MS,
    ): Result<List<OnlineKiloModelOption>>? {
        if (!forceRefresh && !KiloCatalogSync.isStale(cachedModels, catalogSource, updatedAtEpochMs, ttlMs = ttlMs)) {
            return null
        }
        return fetchFreeModels()
    }
}

class OkHttpKiloModelCatalogGateway(
    private val dispatchers: DispatcherProvider,
    private val client: OkHttpClient = defaultKiloHttpClient(),
    private val baseUrl: String = DEFAULT_KILO_BASE_URL,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : KiloModelCatalogGateway {

    private val refreshMutex = Mutex()
    private var lastSuccessModels: List<OnlineKiloModelOption>? = null
    private var lastSuccessAtMs: Long = 0L

    override suspend fun fetchFreeModels(): Result<List<OnlineKiloModelOption>> =
        refreshMutex.withLock {
            fetchFromNetworkLocked()
        }

    override suspend fun fetchFreeModelsIfStale(
        cachedModels: List<OnlineKiloModelOption>,
        catalogSource: String,
        updatedAtEpochMs: Long,
        forceRefresh: Boolean,
        ttlMs: Long,
    ): Result<List<OnlineKiloModelOption>>? = refreshMutex.withLock {
        val now = nowMs()
        if (!forceRefresh) {
            if (!KiloCatalogSync.isStale(
                    cachedModels = cachedModels,
                    catalogSource = catalogSource,
                    updatedAtEpochMs = updatedAtEpochMs,
                    nowMs = now,
                    ttlMs = ttlMs,
                )
            ) {
                return@withLock null
            }
            val inMemory = lastSuccessModels
            if (inMemory != null && lastSuccessAtMs > 0L && (now - lastSuccessAtMs) < ttlMs) {
                return@withLock Result.success(inMemory)
            }
        }
        fetchFromNetworkLocked()
    }

    private suspend fun fetchFromNetworkLocked(): Result<List<OnlineKiloModelOption>> = withContext(dispatchers.io) {
        val normalizedBase = baseUrl.trimEnd('/')
        val url = "$normalizedBase/models"
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IOException(mapKiloCatalogHttpError(response.code, body))
                    )
                }
                val parsed = parseKiloFreeModels(body)
                if (parsed.isEmpty()) {
                    return@withContext Result.failure(
                        IllegalStateException("Không tìm thấy model miễn phí khả dụng từ Kilo Gateway.")
                    )
                }
                lastSuccessModels = parsed
                lastSuccessAtMs = nowMs()
                Result.success(parsed)
            }
        } catch (e: IOException) {
            Result.failure(IOException("Không thể kết nối Kilo Gateway: ${e.message ?: "lỗi mạng"}", e))
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Lỗi đọc danh sách model Kilo Free: ${e.message}", e))
        }
    }

    companion object {
        const val DEFAULT_KILO_BASE_URL: String = "https://api.kilo.ai/api/gateway"
        const val USER_AGENT: String = "NexoTransV"

        val FALLBACK_MODELS: List<OnlineKiloModelOption> = listOf(
            OnlineKiloModelOption(
                modelId = OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID,
                displayName = "Kilo Auto Free (Tự chọn)",
                description = "Tự động định tuyến tới model miễn phí ổn định nhất của Kilo.",
                note = OnlineKiloModelOption.DEFAULT_KILO_NOTE,
            )
        )

        private val EXCLUDED_KEYWORDS = listOf(
            "embedding",
            "embed-",
            "moderation",
            "whisper",
            "tts",
            "speech",
            "audio-",
            "imagen",
            "flux",
            "dall-e",
            "stable-diffusion",
            "video-",
            "veo",
            "rerank",
        )

        private val catalogJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        /**
         * Kilo explicitly declares free models via `"isFree": true`.
         * A `:free` suffix alone is not sufficient.
         */
        internal fun parseKiloFreeModels(rawBody: String): List<OnlineKiloModelOption> {
            val root = catalogJson.parseToJsonElement(rawBody).jsonObject
            val data = root["data"] as? JsonArray
                ?: throw IllegalArgumentException("Phản hồi catalog Kilo không hợp lệ (thiếu trường data).")

            val models = data.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                if (obj["isFree"]?.jsonPrimitive?.booleanOrNull != true) return@mapNotNull null
                val modelId = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (modelId.isEmpty()) return@mapNotNull null

                val lower = modelId.lowercase(Locale.US)
                if (EXCLUDED_KEYWORDS.any { it in lower }) return@mapNotNull null

                val outputModalities = (obj["architecture"] as? JsonObject)
                    ?.get("output_modalities") as? JsonArray
                if (outputModalities != null && outputModalities.isNotEmpty()) {
                    val hasTextOutput = outputModalities.any {
                        it.jsonPrimitive.contentOrNull?.equals("text", ignoreCase = true) == true
                    }
                    if (!hasTextOutput) return@mapNotNull null
                }

                val displayName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: if (modelId == OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID) {
                        "Kilo Auto Free (Tự chọn)"
                    } else {
                        modelId
                    }
                val description = obj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

                OnlineKiloModelOption(
                    modelId = modelId,
                    displayName = displayName,
                    description = description,
                    note = OnlineKiloModelOption.DEFAULT_KILO_NOTE,
                )
            }.distinctBy { it.modelId }

            return models.sortedWith(
                compareByDescending<OnlineKiloModelOption> {
                    it.modelId == OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID
                }.thenBy { it.displayName.lowercase(Locale.US) }
            )
        }

        fun sanitizeKiloModelId(
            selectedModelId: String?,
            cachedModels: List<OnlineKiloModelOption>,
            catalogSource: String?,
        ): String {
            val trimmed = selectedModelId?.trim().orEmpty()
            val effectiveCatalog = if (catalogSource == OnlineTranslationConfig.KILO_CATALOG_SOURCE && cachedModels.isNotEmpty()) {
                cachedModels
            } else {
                FALLBACK_MODELS
            }
            if (trimmed.isNotEmpty() && effectiveCatalog.any { it.modelId == trimmed }) {
                return trimmed
            }
            return effectiveCatalog.firstOrNull { it.modelId == OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID }?.modelId
                ?: effectiveCatalog.firstOrNull()?.modelId
                ?: OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID
        }
    }
}

internal fun defaultKiloHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(25, TimeUnit.SECONDS)
    .writeTimeout(45, TimeUnit.SECONDS)
    .readTimeout(90, TimeUnit.SECONDS)
    .addInterceptor { chain ->
        val sanitized = chain.request().newBuilder()
            .removeHeader("Authorization")
            .removeHeader("x-api-key")
            .header("User-Agent", OkHttpKiloModelCatalogGateway.USER_AGENT)
            .build()
        chain.proceed(sanitized)
    }
    .build()

internal fun mapKiloCatalogHttpError(code: Int, rawBody: String): String = when (code) {
    429 -> KiloFreeLimit.classifyHttp429(rawBody).userMessage
    500, 502, 503, 504 -> "Máy chủ Kilo Gateway đang quá tải tạm thời (HTTP $code)."
    else -> "Lỗi tải danh sách model Kilo Free (HTTP $code)."
}
