package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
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
    val tokens: List<String> = emptyList(),
    val timestampsSec: List<Float> = emptyList(),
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
    val speakerId: Int = 0,
    val voiceKey: String = "",
    val referenceAudioPath: String = "",
    val cloningDir: String = "",
    val numThreads: Int = 4,
    val useGpu: Boolean = true,
    val allowSpinning: Boolean = true,
    val avoidPrimeCore: Boolean = false,
)

data class NanoVoiceCloneRequest(
    val modelDir: String,
    val audioFilePath: String,
    val voiceName: String,
    val gender: String = "Đa dạng",
    val cloningDir: String,
    val numThreads: Int = 4,
    val denoise: Boolean = true,
)

data class OcrModelPaths(
    val detModelPath: String,
    val recModelPath: String,
    val keysPath: String,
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
    suspend fun synthesizeBatchToWaves(
        requests: List<TtsSynthesizeRequest>,
        onItemDone: ((index: Int, total: Int, result: TtsSynthesisResult) -> Unit)? = null,
    ): Result<List<TtsSynthesisResult>> {
        if (requests.isEmpty()) return Result.success(emptyList())
        val out = ArrayList<TtsSynthesisResult>(requests.size)
        for ((idx, req) in requests.withIndex()) {
            val res = synthesizeToWave(req).getOrElse { return Result.failure(it) }
            out.add(res)
            onItemDone?.invoke(idx, requests.size, res)
        }
        return Result.success(out)
    }
    suspend fun enrollNanoClonedVoice(request: NanoVoiceCloneRequest): Result<ClonedNanoVoiceInfo> =
        Result.failure(UnsupportedOperationException("VieNeu Nano voice cloning không khả dụng."))
    fun cancel()
    fun release()
}

interface NativeLlmTranslationGateway {
    suspend fun translateBatch(request: NativeTranslateRequest): Result<List<String>>
    fun cancel()
}

data class VocalSeparationResult(
    val vocalsWavPath: String,
    val accompanimentWavPath: String,
    val backendLabel: String,
)

/**
 * Contract for ONNX stem separation (e.g. MDX-Net / Demucs lightweight variant)
 * splitting original audio into vocals and background music/SFX accompaniment.
 */
interface VocalSeparatorGateway {
    suspend fun separateStems(
        modelPath: String,
        inputWavPath: String,
        outputDir: String,
        numThreads: Int = 4,
    ): Result<VocalSeparationResult>

    fun cancel()
}

data class SpeakerTurn(
    val startMs: Long,
    val endMs: Long,
    val speakerLabel: String,
)

/**
 * Contract for speaker diarization (e.g. Sherpa-ONNX segmentation + speaker embedding clustering).
 */
interface SpeakerDiarizationGateway {
    suspend fun diarize(
        segmentationModelPath: String,
        embeddingModelPath: String,
        pcm16MonoPath: String,
        sampleRate: Int = 16_000,
        numThreads: Int = 4,
    ): Result<List<SpeakerTurn>>

    fun cancel()
}
