package com.nexo.transvideo.core.speech

import android.content.Context
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.vieneu.VieNeuNanoSynthesizer
import com.nexo.transvideo.core.speech.vieneu.VieNeuTurboSynthesizer
import com.nexo.transvideo.nativebridge.NativeNexoBridge
import kotlinx.coroutines.withContext
import java.io.File

class NativeTtsEngine(
    private val dispatchers: DispatcherProvider,
    private val appContext: Context? = null,
) : TtsEngine {

    private val turboOnnxSynthesizer by lazy { VieNeuTurboSynthesizer(appContext = appContext) }
    private val nanoOnnxSynthesizer by lazy { VieNeuNanoSynthesizer() }

    override suspend fun synthesizeToWave(request: TtsSynthesizeRequest): Result<TtsSynthesisResult> =
        withContext(dispatchers.io) {
            val p = request.modelPaths
            if (p.engineKind == TtsEngineKind.VIENEU_NANO &&
                VieNeuNanoSynthesizer.isNanoOnnxModel(p.modelFile, p.modelDir)
            ) {
                return@withContext runCatching {
                    nanoOnnxSynthesizer.synthesizeToWave(request)
                }
            }
            if (p.engineKind == TtsEngineKind.VIENEU_TURBO &&
                VieNeuTurboSynthesizer.isTurboOnnxModel(p.modelFile, p.modelDir)
            ) {
                return@withContext runCatching {
                    turboOnnxSynthesizer.synthesizeToWave(request)
                }
            }

            NativeNexoBridge.ensureLoaded().fold(
                onSuccess = {
                    runCatching {
                        NativeNexoBridge.nativeBeginSession()
                        val okInit = NativeNexoBridge.nativeInitModel(
                            engineKind = p.engineKind.nativeId,
                            modelDir = p.modelDir,
                            modelFile = p.modelFile,
                            tokensFile = p.tokensFile,
                            lexiconFile = p.lexiconFile,
                            voicesFile = p.voicesFile,
                            espeakDataDir = p.espeakDataDir,
                            codecFile = p.codecFile,
                            numThreads = request.numThreads,
                            useGpu = request.useGpu,
                            noiseScale = request.noiseScale,
                            noiseScaleW = request.noiseScaleW,
                        )
                        if (!okInit) {
                            throw IllegalStateException(
                                NativeNexoBridge.nativeLastError().ifBlank { "Failed to initialize TTS model." }
                            )
                        }

                        val outFile = File(request.outputWavPath)
                        outFile.parentFile?.mkdirs()
                        runCatching { NativeNexoBridge.nativePinBigCores(request.numThreads) }

                        val packed = NativeNexoBridge.nativeSynthesizeToWav(
                            text = request.text,
                            speed = request.speed,
                            noiseScale = request.noiseScale,
                            speakerId = request.speakerId,
                            voiceKey = request.voiceKey,
                            topK = request.topK,
                            topP = request.topP,
                            temperature = request.temperature,
                            referenceAudioPath = request.referenceAudioPath,
                            outputWavPath = outFile.absolutePath,
                        )
                        if (packed == -2L) {
                            throw IllegalStateException("TTS synthesis cancelled.")
                        }
                        if (packed < 0L) {
                            throw IllegalStateException(
                                NativeNexoBridge.nativeLastError().ifBlank { "TTS synthesis failed ($packed)." }
                            )
                        }

                        val capturedRate = (packed ushr 32).toInt().takeIf { it > 0 } ?: 22_050
                        val rawDurationMs = (packed and 0xFFFFFFFFL).coerceAtLeast(0L)
                        val polishMode = if (p.engineKind == TtsEngineKind.PIPER) {
                            SpeechPolishMode.PIPER_VITS
                        } else {
                            SpeechPolishMode.VIENEU_48K
                        }
                        val processedDurationMs = SpeechAudioPolish.applyPitchAndPolishInPlace(
                            wavFile = outFile,
                            pitchSemitones = request.pitchSemitones,
                            mode = polishMode,
                        )
                        val durationMs = processedDurationMs ?: rawDurationMs
                        val backend = NativeNexoBridge.nativeActiveBackendName().ifBlank { p.engineKind.displayName }
                        TtsSynthesisResult(
                            wavPath = outFile.absolutePath,
                            sampleRate = capturedRate,
                            durationMs = durationMs,
                            activeBackend = backend,
                        )
                    }
                },
                onFailure = { Result.failure(it) },
            )
        }

    override suspend fun synthesizeBatchToWaves(
        requests: List<TtsSynthesizeRequest>,
        onItemDone: ((index: Int, total: Int, result: TtsSynthesisResult) -> Unit)?,
    ): Result<List<TtsSynthesisResult>> = withContext(dispatchers.io) {
        if (requests.isEmpty()) return@withContext Result.success(emptyList())
        val allTurboOnnx = requests.all { req ->
            val p = req.modelPaths
            p.engineKind == TtsEngineKind.VIENEU_TURBO &&
                VieNeuTurboSynthesizer.isTurboOnnxModel(p.modelFile, p.modelDir)
        }
        if (allTurboOnnx) {
            return@withContext runCatching {
                turboOnnxSynthesizer.synthesizeBatchToWaves(requests, onItemDone)
            }
        }
        val out = ArrayList<TtsSynthesisResult>(requests.size)
        for ((idx, req) in requests.withIndex()) {
            val res = synthesizeToWave(req).getOrElse { return@withContext Result.failure(it) }
            out.add(res)
            onItemDone?.invoke(idx, requests.size, res)
        }
        Result.success(out)
    }

    override suspend fun enrollNanoClonedVoice(
        request: NanoVoiceCloneRequest,
    ): Result<com.nexo.transvideo.core.model.ClonedNanoVoiceInfo> = withContext(dispatchers.io) {
        runCatching {
            nanoOnnxSynthesizer.enrollClonedVoice(request)
        }
    }

    override fun cancel() {
        runCatching { NativeNexoBridge.nativeCancel() }
        runCatching { turboOnnxSynthesizer.cancel() }
        runCatching { nanoOnnxSynthesizer.cancel() }
    }

    override fun release() {
        runCatching { NativeNexoBridge.nativeReleaseModel() }
        runCatching { turboOnnxSynthesizer.release() }
        runCatching { nanoOnnxSynthesizer.release() }
    }
}

class NativeLlamaTranslationGateway(
    private val dispatchers: DispatcherProvider,
) : NativeLlmTranslationGateway {

    override suspend fun translateBatch(request: NativeTranslateRequest): Result<List<String>> =
        withContext(dispatchers.io) {
            NativeNexoBridge.ensureLoaded().fold(
                onSuccess = {
                    runCatching {
                        NativeNexoBridge.nativeBeginSession()
                        val out = NativeNexoBridge.nativeTranslateBatch(
                            modelPath = request.modelPath,
                            sourceLang = request.sourceLanguage.code,
                            targetLang = request.targetLanguageName,
                            sourceTexts = request.sourceTexts.toTypedArray(),
                            numThreads = request.numThreads,
                            useGpu = request.useGpu,
                        )
                        if (out == null) {
                            throw IllegalStateException(
                                NativeNexoBridge.nativeLastError().ifBlank { "Offline translation failed." }
                            )
                        }
                        out.toList()
                    }
                },
                onFailure = { Result.failure(it) },
            )
        }

    override fun cancel() {
        runCatching { NativeNexoBridge.nativeCancel() }
    }
}
