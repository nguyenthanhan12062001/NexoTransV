package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind

data class VadAsrRequest(
    val vadModelPath: String,
    val asrModelPath: String,
    val tokensPath: String,
    val modelKind: String = "sensevoice",
    val sourceLanguage: SourceLanguage = SourceLanguage.CHINESE,
    val pcm16MonoPath: String,
    val sampleRate: Int = 16_000,
    val numThreads: Int = 4,
)

data class RecognizedSpeechSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

data class TtsModelPaths(
    val engineKind: TtsEngineKind,
    val modelDir: String,
    val modelFile: String,
    val tokensFile: String = "",
    val lexiconFile: String = "",
    val voicesFile: String = "",
    val espeakDataDir: String = "",
    val codecFile: String = "",
)

data class TtsSynthesizeRequest(
    val modelPaths: TtsModelPaths,
    val text: String,
    val outputWavPath: String,
    val speed: Float = 1.0f,
    val noiseScale: Float = 0.667f,
    val speakerId: Int = 0,
    val referenceAudioPath: String = "",
    val numThreads: Int = 4,
    val useGpu: Boolean = true,
)

data class TtsSynthesisResult(
    val wavPath: String,
    val sampleRate: Int,
    val durationMs: Long,
    val activeBackend: String,
)

data class NativeTranslateRequest(
    val modelPath: String,
    val sourceLanguage: SourceLanguage,
    val targetLanguageName: String = "Vietnamese",
    val sourceTexts: List<String>,
    val numThreads: Int = 4,
    val useGpu: Boolean = true,
)

interface HardwareProbeGateway {
    suspend fun probe(): Result<HardwareCapability>
}

interface VadAsrEngine {
    suspend fun transcribe(request: VadAsrRequest): Result<List<RecognizedSpeechSegment>>
    fun cancel()
}

interface TtsEngine {
    suspend fun synthesizeToWave(request: TtsSynthesizeRequest): Result<TtsSynthesisResult>
    fun cancel()
    fun release()
}

interface NativeLlmTranslationGateway {
    suspend fun translateBatch(request: NativeTranslateRequest): Result<List<String>>
    fun cancel()
}
