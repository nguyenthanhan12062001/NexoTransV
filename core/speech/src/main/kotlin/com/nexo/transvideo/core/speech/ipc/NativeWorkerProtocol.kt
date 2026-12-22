package com.nexo.transvideo.core.speech.ipc

import kotlinx.serialization.Serializable

object NativeWorkerProtocol {
    // Client -> Worker (:native process)
    const val MSG_PROBE_HARDWARE = 1
    const val MSG_RUN_VAD_ASR = 2
    const val MSG_TRANSLATE_BATCH = 3
    const val MSG_TTS_SYNTHESIZE = 4
    const val MSG_TTS_RELEASE = 5
    const val MSG_CANCEL = 6
    const val MSG_ENROLL_NANO_VOICE = 7
    const val MSG_SEPARATE_STEMS = 8
    const val MSG_EDIT_RENDER_AUDIO = 9
    const val MSG_EDIT_RENDER_VIDEO = 10
    const val MSG_EDIT_MIX_DUB = 11
    const val MSG_EDIT_THUMB_STRIP = 12
    const val MSG_TTS_SYNTHESIZE_BATCH = 13

    // Worker -> Client (main process)
    const val MSG_PROGRESS = 101
    const val MSG_RESULT = 102
    const val MSG_ERROR = 103

    // Bundle keys
    const val KEY_REQUEST_ID = "request_id"
    const val KEY_PAYLOAD_JSON = "payload_json"
    const val KEY_PROGRESS_FRACTION = "progress_fraction"
    const val KEY_PROGRESS_MESSAGE = "progress_message"
    const val KEY_ERROR_MESSAGE = "error_message"
    const val KEY_IS_CANCELLED = "is_cancelled"

    const val CRASH_ERROR_MESSAGE =
        "Tiến trình AI native đã dừng đột ngột (có thể do thiếu RAM, model lỗi hoặc sự cố native). Hệ thống đã tự khởi động lại, vui lòng thử lại."
    const val BIND_ERROR_MESSAGE =
        "Không thể kết nối tới tiến trình AI native (:native). Vui lòng thử lại."
}

@Serializable
data class WorkerVadAsrPayload(
    val vadModelPath: String,
    val asrModelPath: String,
    val tokensPath: String,
    val modelKind: String,
    val sourceLanguageCode: String,
    val pcm16MonoPath: String,
    val sampleRate: Int,
    val numThreads: Int,
)

@Serializable
data class WorkerAsrSegmentDto(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val tokens: List<String> = emptyList(),
    val timestampsSec: List<Float> = emptyList(),
)

@Serializable
data class WorkerAsrSegmentsResult(
    val segments: List<WorkerAsrSegmentDto>,
)

@Serializable
data class WorkerTranslatePayload(
    val modelPath: String,
    val sourceLanguageCode: String,
    val targetLanguageName: String,
    val sourceTexts: List<String>,
    val numThreads: Int,
    val useGpu: Boolean,
)

@Serializable
data class WorkerTranslateResult(
    val translations: List<String>,
)

@Serializable
data class WorkerTtsPayload(
    val engineKindName: String,
    val modelDir: String,
    val modelFile: String,
    val tokensFile: String = "",
    val lexiconFile: String = "",
    val voicesFile: String = "",
    val espeakDataDir: String = "",
    val codecFile: String = "",
    val text: String,
    val outputWavPath: String,
    val speed: Float,
    val noiseScale: Float,
    val noiseScaleW: Float = 0.8f,
    val pitchSemitones: Float = 0f,
    val temperature: Float = 0.8f,
    val topK: Int = 25,
    val topP: Float = 0.95f,
    val repetitionPenalty: Float = 1.2f,
    val useRefCodes: Boolean = true,
    val nanoSteps: Int = 16,
    val nanoCfg: Float = 3.0f,
    val nanoSway: Float = 0.0f,
    val speakerId: Int,
    val voiceKey: String = "",
    val referenceAudioPath: String,
    val cloningDir: String = "",
    val numThreads: Int,
    val useGpu: Boolean,
    val allowSpinning: Boolean = true,
    val avoidPrimeCore: Boolean = false,
)

@Serializable
data class WorkerTtsResult(
    val wavPath: String,
    val sampleRate: Int,
    val durationMs: Long,
    val activeBackend: String,
)

@Serializable
data class WorkerTtsBatchPayload(
    val items: List<WorkerTtsPayload>,
)

@Serializable
data class WorkerTtsBatchResult(
    val results: List<WorkerTtsResult>,
)

@Serializable
data class WorkerEnrollNanoVoicePayload(
    val modelDir: String,
    val audioFilePath: String,
    val voiceName: String,
    val gender: String = "Đa dạng",
    val cloningDir: String,
    val numThreads: Int = 4,
    val denoise: Boolean = true,
)

@Serializable
data class WorkerEnrollNanoVoiceResult(
    val id: String,
    val name: String,
    val gender: String = "Đa dạng",
    val description: String = "",
    val createdAtEpochMs: Long = 0L,
)

@Serializable
data class WorkerHardwareResult(
    val totalCores: Int,
    val bigCores: Int,
    val recommendedThreads: Int,
    val gpuSupported: Boolean,
    val gpuName: String,
    val vulkanVersion: String,
)

@Serializable
data class WorkerSeparateStemsPayload(
    val modelPath: String,
    val inputWavPath: String,
    val outputDir: String,
    val numThreads: Int = 4,
)

@Serializable
data class WorkerSeparateStemsResult(
    val vocalsWavPath: String,
    val accompanimentWavPath: String,
    val backendLabel: String,
)

@Serializable
data class WorkerEditPlanPayload(
    val planJson: String,
    val outputPath: String = "",
)

@Serializable
data class WorkerEditAudioResult(
    val outputWavPath: String,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val backendLabel: String,
)

@Serializable
data class WorkerEditVideoResult(
    val outputMp4Path: String,
    val durationMs: Long,
    val backendLabel: String,
)

@Serializable
data class WorkerEditThumbStripPayload(
    val sourceId: String,
    val uriString: String,
    val timesUs: List<Long>,
    val maxWidthPx: Int,
    val outDir: String,
)

@Serializable
data class WorkerEditThumbStripResult(
    val outputDir: String,
    val framePaths: List<String>,
)
