package com.nexo.transvideo.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class TranslationProvider {
    OFFLINE_LLAMA,
    GEMINI_API,
    KILO_FREE,
    AUTO_SMART,
    FIREBASE_AI_LOGIC,
}

@Serializable
enum class TranslationStylePreset(
    val promptGuidance: String,
) {
    NATURAL(
        promptGuidance = "Giọng văn nói tự nhiên, đời thường, mượt mà như lời thoại vlog hoặc hội thoại thực tế.",
    ),
    STORYTELLING(
        promptGuidance = "Phong cách kể chuyện / review lôi cuốn, mạch lạc, câu văn gọn và rõ nhịp dẫn dắt.",
    ),
    HISTORICAL(
        promptGuidance = "Phong cách cổ trang / kiếm hiệp: xưng hô phù hợp (ta - ngươi, huynh - muội, tại hạ...), dùng từ Hán-Việt mượt mà, giàu khí chất.",
    ),
    DRAMATIC(
        promptGuidance = "Phong cách phim ảnh giàu cảm xúc, dứt khoát, ngắn gọn, thể hiện rõ sắc thái biểu cảm của nhân vật.",
    ),
    FORMAL(
        promptGuidance = "Phong cách trang trọng, chuẩn mực, khách quan như bản tin, tài liệu hoặc thuyết minh chuyên đề.",
    ),
    CUSTOM(
        promptGuidance = "Tuân thủ sát hướng dẫn phong cách tùy chỉnh do người dùng cung cấp.",
    ),
}

@Serializable
data class OnlineGeminiModelOption(
    val modelId: String,
    val displayName: String,
    val description: String = "",
    val isFreeTierFriendly: Boolean = true,
)

@Serializable
data class OnlineKiloModelOption(
    val modelId: String,
    val displayName: String,
    val description: String = "",
    val note: String = DEFAULT_KILO_NOTE,
) {
    companion object {
        const val DEFAULT_KILO_NOTE: String = "Kilo · ~200 req/giờ · Không cần API Key"
    }
}

@Serializable
data class OnlineTranslationConfig(
    val provider: TranslationProvider = TranslationProvider.OFFLINE_LLAMA,
    val geminiModelId: String = DEFAULT_GEMINI_MODEL_ID,
    val kiloModelId: String = DEFAULT_KILO_MODEL_ID,
    val kiloCatalogSource: String = "",
    val kiloCatalogUpdatedAtEpochMs: Long = 0L,
    val stylePreset: TranslationStylePreset = TranslationStylePreset.NATURAL,
    val customStyleInstruction: String = "",
    val fallbackToOfflineOnError: Boolean = true,
    val onlyFreeModels: Boolean = true,
    val cachedGeminiModels: List<OnlineGeminiModelOption> = emptyList(),
    val cachedKiloModels: List<OnlineKiloModelOption> = emptyList(),
) {
    companion object {
        const val DEFAULT_GEMINI_MODEL_ID: String = "gemini-3.5-flash-lite"
        const val DEFAULT_KILO_MODEL_ID: String = "kilo-auto/free"
        const val KILO_CATALOG_SOURCE: String = "kilo-free-v1"
    }
}
