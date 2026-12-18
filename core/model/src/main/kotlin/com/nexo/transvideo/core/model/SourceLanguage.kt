package com.nexo.transvideo.core.model

import kotlinx.serialization.Serializable

/**
 * Supported source speech languages for translation into Vietnamese.
 * Designed as an extensible registry so future languages require only adding
 * model catalog entries without changing pipeline orchestration.
 */
@Serializable
enum class SourceLanguage(
    val code: String,
    val displayNameVi: String,
    val promptLanguageName: String,
    val isReadyForMvp: Boolean,
) {
    CHINESE(
        code = "zh",
        displayNameVi = "Tiếng Trung (Phổ thông)",
        promptLanguageName = "Chinese",
        isReadyForMvp = true,
    ),
    CANTONESE(
        code = "yue",
        displayNameVi = "Tiếng Quảng Đông",
        promptLanguageName = "Cantonese",
        isReadyForMvp = false,
    ),
    ENGLISH(
        code = "en",
        displayNameVi = "Tiếng Anh",
        promptLanguageName = "English",
        isReadyForMvp = false,
    ),
    JAPANESE(
        code = "ja",
        displayNameVi = "Tiếng Nhật",
        promptLanguageName = "Japanese",
        isReadyForMvp = false,
    ),
    KOREAN(
        code = "ko",
        displayNameVi = "Tiếng Hàn",
        promptLanguageName = "Korean",
        isReadyForMvp = false,
    ),
    THAI(
        code = "th",
        displayNameVi = "Tiếng Thái",
        promptLanguageName = "Thai",
        isReadyForMvp = false,
    ),
}

@Serializable
enum class TargetLanguage(val code: String, val displayNameVi: String) {
    VIETNAMESE(code = "vi", displayNameVi = "Tiếng Việt"),
}
