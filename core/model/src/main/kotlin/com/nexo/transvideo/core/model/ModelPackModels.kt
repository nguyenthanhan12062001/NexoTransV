package com.nexo.transvideo.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ModelCategory(val titleVi: String) {
    VAD("Tách thoại (VAD)"),
    ASR("Nhận dạng giọng nói (ASR)"),
    TRANSLATION("AI Dịch thuật"),
    TTS("Giọng đọc Việt (TTS)"),
    VOCAL_SEPARATION("Tách giọng/nhạc nền"),
    DIARIZATION("Phân tách người nói"),
    OCR("Đọc phụ đề cứng (OCR)"),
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
    val expectedExactBytes: Long? = null,
    val sha256: String? = null,
    /** When non-null, file is a .tar.bz2 archive extracted into the pack directory and validated by this marker file. */
    val extractedMarkerPath: String? = null,
    /** Optional fallback URL tried if [downloadUrl] fails. */
    val fallbackUrl: String? = null,
    /** Optional file that does not fail pack installation if missing or download fails. */
    val optional: Boolean = false,
    /** All relative paths that must exist and be non-empty after extracting a .tar.bz2 archive. */
    val extractedRequiredPaths: List<String> = emptyList(),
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
    /** True when core model weights have no verified direct download URL and must be imported locally. */
    val requiresLocalImport: Boolean = false,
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

@Serializable
enum class AppErrorCode {
    MODEL_MISSING,
    UNSUPPORTED_VIDEO_DURATION,
    AUDIO_EXTRACTION_FAILED,
    NATIVE_ENGINE_ERROR,
    NATIVE_PROCESS_CRASHED,
    TRANSLATION_FAILED,
    EXPORT_FAILED,
    STORAGE_ERROR,
    CANCELLED,
}

sealed interface AppError {
    val code: AppErrorCode
    val message: String

    data class ModelMissing(override val message: String) : AppError {
        override val code: AppErrorCode = AppErrorCode.MODEL_MISSING
    }

    data class UnsupportedVideoDuration(override val message: String) : AppError {
        override val code: AppErrorCode = AppErrorCode.UNSUPPORTED_VIDEO_DURATION
    }

    data class AudioExtractionFailed(override val message: String) : AppError {
        override val code: AppErrorCode = AppErrorCode.AUDIO_EXTRACTION_FAILED
    }

    data class NativeEngineError(override val message: String) : AppError {
        override val code: AppErrorCode = AppErrorCode.NATIVE_ENGINE_ERROR
    }

    data class NativeProcessCrashed(override val message: String) : AppError {
        override val code: AppErrorCode = AppErrorCode.NATIVE_PROCESS_CRASHED
    }

    data class TranslationFailed(override val message: String) : AppError {
        override val code: AppErrorCode = AppErrorCode.TRANSLATION_FAILED
    }

    data class ExportFailed(override val message: String) : AppError {
        override val code: AppErrorCode = AppErrorCode.EXPORT_FAILED
    }

    data class StorageError(override val message: String) : AppError {
        override val code: AppErrorCode = AppErrorCode.STORAGE_ERROR
    }

    data class Cancelled(override val message: String = "Đã hủy tác vụ.") : AppError {
        override val code: AppErrorCode = AppErrorCode.CANCELLED
    }
}

class AppErrorException(
    val appError: AppError,
    cause: Throwable? = null,
) : RuntimeException(appError.message, cause)

fun Throwable.appErrorCodeOrNull(): AppErrorCode? =
    (this as? AppErrorException)?.appError?.code
        ?: (cause as? AppErrorException)?.appError?.code

