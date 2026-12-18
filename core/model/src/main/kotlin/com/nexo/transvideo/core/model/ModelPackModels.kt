package com.nexo.transvideo.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ModelCategory(val titleVi: String) {
    VAD("Tách thoại (VAD)"),
    ASR("Nhận dạng giọng nói (ASR)"),
    TRANSLATION("AI Dịch thuật"),
    TTS("Giọng đọc Việt (TTS)"),
}

@Serializable
enum class ModelInstallState {
    NOT_INSTALLED,
    DOWNLOADING,
    INSTALLED,
    ERROR,
}

@Serializable
data class ModelFileSpec(
    val fileName: String,
    val downloadUrl: String,
    val relativePath: String,
    val expectedMinBytes: Long = 1024L,
)

@Serializable
data class ModelPack(
    val id: String,
    val title: String,
    val subtitle: String,
    val category: ModelCategory,
    val supportedLanguages: Set<SourceLanguage>,
    val version: String,
    val sizeMb: Int,
    val files: List<ModelFileSpec>,
    val installState: ModelInstallState = ModelInstallState.NOT_INSTALLED,
    val downloadProgress: Float = 0f,
    val errorMessage: String? = null,
    val requires64Bit: Boolean = true,
    val recommendedForLowRam: Boolean = false,
)

@Serializable
data class HardwareCapability(
    val totalCores: Int = 1,
    val bigCores: Int = 1,
    val recommendedThreads: Int = 2,
    val gpuSupported: Boolean = false,
    val gpuName: String = "",
    val vulkanVersion: String = "unknown",
)

@Serializable
data class ModelReadiness(
    val vadReady: Boolean,
    val asrReady: Boolean,
    val translationReady: Boolean,
    val ttsReady: Boolean,
) {
    val isPhase1Ready: Boolean get() = vadReady && asrReady && translationReady
    val isAllReady: Boolean get() = isPhase1Ready && ttsReady
}

sealed interface AppError {
    val message: String

    data class ModelMissing(override val message: String) : AppError
    data class UnsupportedVideoDuration(override val message: String) : AppError
    data class AudioExtractionFailed(override val message: String) : AppError
    data class NativeEngineError(override val message: String) : AppError
    data class TranslationFailed(override val message: String) : AppError
    data class ExportFailed(override val message: String) : AppError
    data class StorageError(override val message: String) : AppError
    data class Cancelled(override val message: String = "Đã hủy tác vụ.") : AppError
}
