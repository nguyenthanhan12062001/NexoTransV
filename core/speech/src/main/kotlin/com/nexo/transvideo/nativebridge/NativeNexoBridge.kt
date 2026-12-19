package com.nexo.transvideo.nativebridge

/**
 * Callback invoked by JNI during streaming TTS synthesis.
 */
fun interface NativeAudioSink {
    fun onPcmChunk(samples: FloatArray, sampleRate: Int): Boolean
}

/**
 * Low-level JNI wrapper around libnexo_tts.so.
 * Isolated behind typed Result<T> contracts in :core:speech and :core:translate.
 */
object NativeNexoBridge {
    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var loadError: String? = null

    fun ensureLoaded(): Result<Unit> {
        if (loaded) return Result.success(Unit)
        synchronized(this) {
            if (loaded) return Result.success(Unit)
            return runCatching {
                System.loadLibrary("nexo_tts")
                loaded = true
            }.onFailure { err ->
                loadError = err.message ?: "Unable to load native library libnexo_tts.so"
            }
        }
    }

    fun lastLoadError(): String? = loadError

    external fun nativeProbeHardwareJson(): String
    external fun nativeBeginSession()
    external fun nativeInitModel(
        engineKind: Int,
        modelDir: String,
        modelFile: String,
        tokensFile: String,
        lexiconFile: String,
        voicesFile: String,
        espeakDataDir: String,
        codecFile: String,
        numThreads: Int,
        useGpu: Boolean,
        noiseScale: Float,
        noiseScaleW: Float,
    ): Boolean

    external fun nativeSynthesizeChunk(
        text: String,
        speed: Float,
        noiseScale: Float,
        speakerId: Int,
        voiceKey: String,
        topK: Int,
        topP: Float,
        temperature: Float,
        referenceAudioPath: String,
        sink: NativeAudioSink,
    ): Int

    external fun nativeRunVadAsrJson(
        vadModelPath: String,
        asrModelPath: String,
        tokensPath: String,
        modelKind: String,
        languageHint: String,
        pcm16MonoPath: String,
        sampleRate: Int,
        numThreads: Int,
    ): String?

    external fun nativeTranslateBatch(
        modelPath: String,
        sourceLang: String,
        targetLang: String,
        sourceTexts: Array<String>,
        numThreads: Int,
        useGpu: Boolean,
    ): Array<String>?

    external fun nativeRunDiarizationJson(
        segmentationModelPath: String,
        embeddingModelPath: String,
        pcm16MonoPath: String,
        sampleRate: Int,
        numThreads: Int,
    ): String?

    external fun nativeSeparateStemsJson(
        vocalsModelPath: String,
        accompanimentModelPath: String,
        inputWavPath: String,
        outputDir: String,
        numThreads: Int,
    ): String?

    external fun nativeCancel()
    external fun nativeReleaseModel()
    external fun nativeActiveBackendName(): String
    external fun nativeLastError(): String
}
