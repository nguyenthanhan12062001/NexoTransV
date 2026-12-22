package com.nexo.transvideo.core.speech.vieneu

/**
 * Shared contract implemented by both the split-graph VieNeu-TTS v3 Turbo ONNX engine
 * (`prefill`/`decode_step`/`acoustic_cached` — FP32 & INT8) and the fused single-frame Q8 engine
 * (`frame_q8.onnx`).
 */
interface VieNeuTurboInferenceEngine {
    val sampleRate: Int
    val backendSummary: String

    fun resetCancel()
    fun cancel()
    fun resolvePresetVoice(presetKey: String?, speakerIdFallback: Int): VieNeuTurboVoiceData

    fun infer(
        phonemes: String,
        voice: VieNeuTurboVoiceData,
        useRefCodes: Boolean = true,
        temperature: Float = VieNeuTurboOnnxEngine.DEFAULT_TEMPERATURE,
        topK: Int = VieNeuTurboOnnxEngine.DEFAULT_TOP_K,
        topP: Float = VieNeuTurboOnnxEngine.DEFAULT_TOP_P,
        repetitionPenalty: Float = VieNeuTurboOnnxEngine.DEFAULT_REP_PENALTY,
        repetitionWindow: Int = RepetitionHistory.DEFAULT_REP_WINDOW,
        maxNewFrames: Int = VieNeuTurboOnnxEngine.DEFAULT_MAX_NEW_FRAMES,
        frameCap: Boolean = true,
        speed: Float = 1.0f,
        seed: Long = 1234L,
    ): FloatArray

    fun release()
}
