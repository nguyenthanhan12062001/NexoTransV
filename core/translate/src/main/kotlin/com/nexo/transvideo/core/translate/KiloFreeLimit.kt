package com.nexo.transvideo.core.translate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil

/**
 * Classifies Kilo anonymous gateway HTTP 429 and OpenAI-compatible HTTP 200 in-body errors into:
 * - [Kind.QUOTA]: hourly IP allowance exhausted (non-retryable, user should wait or switch/fallback).
 * - [Kind.TEMPORARY]: transient rate limit (retryable with progressive backoff).
 */
internal object KiloFreeLimit {
    const val QUOTA_CODE = "kilo_free_quota_exhausted"
    const val RATE_CODE = "kilo_free_rate_limited"

    private const val QUOTA_TITLE = "Kilo Free đã hết hạn mức miễn phí trong giờ này."
    private const val RATE_TITLE = "Kilo Free đang giới hạn tốc độ tạm thời."

    private val quotaRegex = Regex(
        "free[- ]model (?:usage )?limit (?:reached|exceeded)|" +
            "rate limit exceeded for free models|" +
            "free[- ]model.{0,40}quota.{0,20}(?:exhausted|exceeded)",
        RegexOption.IGNORE_CASE,
    )

    private val rateLimitRegex = Regex(
        "rate[- ]?limit|too many requests|throttl",
        RegexOption.IGNORE_CASE,
    )

    val BACKOFF_DELAYS_MS: List<Long> = listOf(2_000L, 4_000L, 8_000L, 12_000L, 15_000L, 20_000L)
    const val MAX_RETRY_AFTER_MS: Long = 30_000L

    private val RETRYABLE_UPSTREAM_CODES = setOf(408, 500, 502, 503, 504)
    private val NESTED_ERROR_KEYS = listOf("error", "metadata", "details", "data")
    private val RETRY_FIELD_KEYS = listOf(
        "retry_after_seconds",
        "retryAfterSeconds",
        "retry_after",
        "retryAfter",
    )

    enum class Kind {
        QUOTA,
        TEMPORARY,
    }

    data class ParsedLimit(
        val kind: Kind,
        val errorCode: String,
        val retryAfterSeconds: Long? = null,
        val isRetryable: Boolean,
        val userMessage: String,
    )

    data class InBodyError(
        val httpStatusHint: Int? = null,
        val code: String? = null,
        val message: String,
        val parsedLimit: ParsedLimit? = null,
        val isTransient: Boolean = false,
        val isModelRetired: Boolean = false,
    )

    private data class BodyErrorFields(
        val code: String? = null,
        val numericCode: Int? = null,
        val message: String? = null,
        val retryAfterSeconds: Long? = null,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun classifyHttp429(
        rawBody: String,
        retryAfterHeader: String? = null,
        nowMs: () -> Long = { System.currentTimeMillis() },
    ): ParsedLimit {
        val fields = extractBodyErrorFields(rawBody)
        val combinedText = listOfNotNull(fields.code, fields.message, rawBody).joinToString(" ")
        val isQuota = fields.code.equals("PROMOTION_MODEL_LIMIT_REACHED", ignoreCase = true) ||
            fields.code.equals(QUOTA_CODE, ignoreCase = true) ||
            rawBody.contains("PROMOTION_MODEL_LIMIT_REACHED", ignoreCase = true) ||
            quotaRegex.containsMatchIn(combinedText)

        val retryAfterSeconds = parseRetryAfterSeconds(retryAfterHeader, nowMs) ?: fields.retryAfterSeconds
        val kind = if (isQuota) Kind.QUOTA else Kind.TEMPORARY
        return ParsedLimit(
            kind = kind,
            errorCode = if (isQuota) QUOTA_CODE else RATE_CODE,
            retryAfterSeconds = retryAfterSeconds,
            isRetryable = !isQuota,
            userMessage = formatUserMessage(kind, retryAfterSeconds),
        )
    }

    /**
     * Detects error envelopes returned inside an HTTP 200 OpenAI-compatible payload, including:
     * - Top-level `{"error": {...}}` or `{"error": "..."}`
     * - `choices[0].error`
     * - `choices[0].finish_reason == "error"`
     */
    fun detectInBodyError(
        rawBody: String,
        retryAfterHeader: String? = null,
        nowMs: () -> Long = { System.currentTimeMillis() },
    ): InBodyError? {
        if (rawBody.isBlank()) return null
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull() ?: return null

        val topErrorEl = root["error"]
        val firstChoice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        val choiceErrorEl = firstChoice?.get("error")
        val finishReasonError = firstChoice?.get("finish_reason")
            ?.jsonPrimitive
            ?.contentOrNull
            ?.equals("error", ignoreCase = true) == true

        val hasTopError = topErrorEl != null &&
            (topErrorEl is JsonObject || (topErrorEl is JsonPrimitive && !topErrorEl.contentOrNull.isNullOrBlank()))
        val hasChoiceError = choiceErrorEl != null &&
            (choiceErrorEl is JsonObject || (choiceErrorEl is JsonPrimitive && !choiceErrorEl.contentOrNull.isNullOrBlank()))

        if (!hasTopError && !hasChoiceError && !finishReasonError) {
            return null
        }

        val targetObj = (topErrorEl as? JsonObject)
            ?: (choiceErrorEl as? JsonObject)
            ?: root
        val fields = extractFieldsFromObject(targetObj, root)
        val primitiveMessage = (topErrorEl as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: (choiceErrorEl as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val resolvedMessage = fields.message?.takeIf { it.isNotBlank() }
            ?: primitiveMessage
            ?: if (finishReasonError) "Kilo Free báo lỗi xử lý (finish_reason=error)." else "Kilo Free trả về lỗi nội bộ."

        val combined = listOfNotNull(fields.code, resolvedMessage, rawBody).joinToString(" ")
        val isRateOrQuota = fields.numericCode == 429 ||
            fields.code.equals("PROMOTION_MODEL_LIMIT_REACHED", ignoreCase = true) ||
            fields.code.equals(QUOTA_CODE, ignoreCase = true) ||
            fields.code.equals(RATE_CODE, ignoreCase = true) ||
            rawBody.contains("PROMOTION_MODEL_LIMIT_REACHED", ignoreCase = true) ||
            quotaRegex.containsMatchIn(combined) ||
            rateLimitRegex.containsMatchIn(combined)

        if (isRateOrQuota) {
            val limit = classifyHttp429(rawBody = rawBody, retryAfterHeader = retryAfterHeader, nowMs = nowMs)
            return InBodyError(
                httpStatusHint = fields.numericCode ?: 429,
                code = limit.errorCode,
                message = limit.userMessage,
                parsedLimit = limit,
                isTransient = limit.isRetryable,
                isModelRetired = false,
            )
        }

        val statusHint = fields.numericCode
        val isModelRetired = statusHint == 404 || statusHint == 410
        val isTransient = (statusHint != null && statusHint in RETRYABLE_UPSTREAM_CODES) ||
            (finishReasonError && statusHint == null)

        val formattedMsg = when (statusHint) {
            404, 410 -> "Model Kilo Free đã chọn không còn hoạt động (HTTP $statusHint). Hãy tải lại danh sách model."
            408, 500, 502, 503, 504 -> "Máy chủ Kilo Free đang quá tải tạm thời (HTTP $statusHint): $resolvedMessage"
            else -> "Lỗi Kilo Free: $resolvedMessage"
        }

        return InBodyError(
            httpStatusHint = statusHint,
            code = fields.code,
            message = formattedMsg,
            parsedLimit = null,
            isTransient = isTransient,
            isModelRetired = isModelRetired,
        )
    }

    fun formatUserMessage(kind: Kind, retryAfterSeconds: Long?): String = buildString {
        append(if (kind == Kind.QUOTA) QUOTA_TITLE else RATE_TITLE)
        retryAfterSeconds?.takeIf { it > 0L }?.let { sec ->
            append("\nThử lại sau ").append(sec).append(" giây.")
        }
        append(
            if (kind == Kind.QUOTA) {
                "\nHạn mức miễn phí được làm mới theo khung giờ. Hãy chờ đặt lại hoặc chuyển sang Gemini / Offline."
            } else {
                "\nVui lòng thử lại sau ít phút hoặc chuyển sang nhà cung cấp khác."
            }
        )
    }

    fun computeBackoffDelayMs(attemptIndex: Int, retryAfterSeconds: Long?): Long {
        val headerMs = retryAfterSeconds?.takeIf { it > 0L }?.let { (it * 1_000L).coerceAtMost(MAX_RETRY_AFTER_MS) }
        val tableMs = BACKOFF_DELAYS_MS[attemptIndex.coerceIn(0, BACKOFF_DELAYS_MS.lastIndex)]
        return maxOf(headerMs ?: 0L, tableMs).coerceAtMost(MAX_RETRY_AFTER_MS)
    }

    /**
     * Parses HTTP `Retry-After` headers supporting:
     * - Integer seconds (`"15"`)
     * - Decimal seconds (`"0.2"` → `1L`, rounded up)
     * - RFC-1123 HTTP dates (`"Thu, 01 Jan 1970 00:01:00 GMT"`)
     */
    fun parseRetryAfterSeconds(
        headerValue: String?,
        nowMs: () -> Long = { System.currentTimeMillis() },
    ): Long? {
        val trimmed = headerValue?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        val numeric = trimmed.toDoubleOrNull()
        if (numeric != null) {
            if (!numeric.isFinite() || numeric <= 0.0) return null
            return ceil(numeric).toLong().coerceAtLeast(1L)
        }

        val parsedEpochMs = parseHttpDateEpochMs(trimmed) ?: return null
        val diffMs = parsedEpochMs - nowMs()
        if (diffMs <= 0L) return null
        return ceil(diffMs / 1_000.0).toLong().coerceAtLeast(1L)
    }

    private fun parseHttpDateEpochMs(raw: String): Long? {
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss z",
            "EEEE, dd-MMM-yy HH:mm:ss z",
            "EEE MMM d HH:mm:ss yyyy",
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                    isLenient = true
                }.parse(raw)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun extractBodyErrorFields(rawBody: String): BodyErrorFields {
        if (rawBody.isBlank()) return BodyErrorFields()
        return runCatching {
            val root = json.parseToJsonElement(rawBody).jsonObject
            val errObj = (root["error"] as? JsonObject) ?: root
            extractFieldsFromObject(errObj, root)
        }.getOrDefault(BodyErrorFields())
    }

    private fun extractFieldsFromObject(primary: JsonObject, root: JsonObject): BodyErrorFields {
        val objectsToInspect = buildList {
            collectNestedObjects(primary, depth = 0, out = this)
            if (root !== primary) {
                collectNestedObjects(root, depth = 0, out = this)
            }
        }

        var code: String? = null
        var numericCode: Int? = null
        var message: String? = null
        var retrySec: Long? = null

        for (obj in objectsToInspect) {
            if (code == null) {
                val rawCode = (obj["code"] as? JsonPrimitive)?.contentOrNull?.trim()
                    ?: (obj["type"] as? JsonPrimitive)?.contentOrNull?.trim()
                if (!rawCode.isNullOrEmpty()) {
                    code = rawCode
                }
            }
            if (numericCode == null) {
                numericCode = parseIntField(obj["code"])
                    ?: parseIntField(obj["status"])
                    ?: parseIntField(obj["statusCode"])
                    ?: parseIntField(obj["http_status"])
            }
            if (message == null) {
                val rawMsg = (obj["message"] as? JsonPrimitive)?.contentOrNull?.trim()
                    ?: (obj["error_message"] as? JsonPrimitive)?.contentOrNull?.trim()
                    ?: (obj["detail"] as? JsonPrimitive)?.contentOrNull?.trim()
                if (!rawMsg.isNullOrEmpty()) {
                    message = rawMsg
                }
            }
            if (retrySec == null) {
                for (key in RETRY_FIELD_KEYS) {
                    val candidate = parsePositiveSecondsField(obj[key])
                    if (candidate != null) {
                        retrySec = candidate
                        break
                    }
                }
            }
        }

        return BodyErrorFields(
            code = code,
            numericCode = numericCode,
            message = message,
            retryAfterSeconds = retrySec,
        )
    }

    private fun collectNestedObjects(obj: JsonObject, depth: Int, out: MutableList<JsonObject>) {
        if (depth > 4) return
        out.add(obj)
        for (key in NESTED_ERROR_KEYS) {
            val nested = obj[key] as? JsonObject ?: continue
            collectNestedObjects(nested, depth + 1, out)
        }
    }

    private fun parseIntField(el: kotlinx.serialization.json.JsonElement?): Int? {
        val prim = el as? JsonPrimitive ?: return null
        return prim.intOrNull ?: prim.contentOrNull?.trim()?.toIntOrNull()
    }

    private fun parsePositiveSecondsField(el: kotlinx.serialization.json.JsonElement?): Long? {
        val prim = el as? JsonPrimitive ?: return null
        val dbl = prim.doubleOrNull ?: prim.contentOrNull?.trim()?.toDoubleOrNull() ?: return null
        if (!dbl.isFinite() || dbl <= 0.0) return null
        return ceil(dbl).toLong().coerceAtLeast(1L)
    }
}
