package com.nexo.transvideo.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class TranslationProvider {
    OFFLINE_LLAMA,
    GEMINI_API,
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
data class OnlineTranslationConfig(
    val provider: TranslationProvider = TranslationProvider.OFFLINE_LLAMA,
    val geminiModelId: String = DEFAULT_GEMINI_MODEL_ID,
    val stylePreset: TranslationStylePreset = TranslationStylePreset.NATURAL,
    val customStyleInstruction: String = "",
    val fallbackToOfflineOnError: Boolean = true,
    val onlyFreeModels: Boolean = true,
    val cachedGeminiModels: List<OnlineGeminiModelOption> = emptyList(),
) {
    companion object {
        const val DEFAULT_GEMINI_MODEL_ID: String = "gemini-3.5-flash-lite"
    }
}
