package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.vieneu.VieNeuNanoSynthesizer
import com.nexo.transvideo.core.speech.vieneu.VieNeuTurboSynthesizer
import com.nexo.transvideo.nativebridge.NativeAudioSink
import com.nexo.transvideo.nativebridge.NativeNexoBridge
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

class NativeTtsEngine(
    private val dispatchers: DispatcherProvider,
) : TtsEngine {

    private val turboOnnxSynthesizer by lazy { VieNeuTurboSynthesizer() }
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

                        var capturedRate = 22_050
                        var totalSamples = 0L

                        BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                            // Reserve 44-byte RIFF/WAV header
                            bos.write(ByteArray(44))
                            val byteScratch = ByteBuffer.allocate(4096 * 2).order(ByteOrder.LITTLE_ENDIAN)
                            val sink = NativeAudioSink { samples, sampleRate ->
                                if (sampleRate > 0) capturedRate = sampleRate
                                var offset = 0
                                while (offset < samples.size) {
                                    byteScratch.clear()
                                    val batch = minOf(4096, samples.size - offset)
                                    for (i in 0 until batch) {
                                        val clamped = samples[offset + i].coerceIn(-1f, 1f)
                                        val pcm16 = (clamped * 32767f).roundToInt().toShort()
                                        byteScratch.putShort(pcm16)
                                    }
                                    bos.write(byteScratch.array(), 0, batch * 2)
                                    offset += batch
                                    totalSamples += batch
                                }
                                true
                            }

                            val rc = NativeNexoBridge.nativeSynthesizeChunk(
                                text = request.text,
                                speed = request.speed,
                                noiseScale = request.noiseScale,
                                speakerId = request.speakerId,
                                voiceKey = request.voiceKey,
                                topK = request.topK,
                                topP = request.topP,
                                temperature = request.temperature,
                                referenceAudioPath = request.referenceAudioPath,
                                sink = sink,
                            )
                            if (rc == 1) {
                                throw IllegalStateException("TTS synthesis cancelled.")
                            }
                            if (rc != 0) {
                                throw IllegalStateException(
                                    NativeNexoBridge.nativeLastError().ifBlank { "TTS synthesis failed ($rc)." }
                                )
                            }
                        }

                        patchWavHeader(outFile, capturedRate, totalSamples * 2L)
                        val shiftedDurationMs = WavPitchShifter.applyInPlace(outFile, request.pitchSemitones)
                        val polishMode = if (p.engineKind == TtsEngineKind.PIPER) {
                            SpeechPolishMode.PIPER_VITS
                        } else {
                            SpeechPolishMode.VIENEU_48K
                        }
                        val polishedDurationMs = SpeechAudioPolish.applyInPlace(outFile, polishMode)
                        val durationMs = polishedDurationMs
                            ?: shiftedDurationMs
                            ?: if (capturedRate > 0) (totalSamples * 1000L) / capturedRate else 0L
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

    private fun patchWavHeader(file: File, sampleRate: Int, dataBytes: Long) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + dataBytes).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(sampleRate * 2) // Byte rate
            putShort(2) // Block align
            putShort(16) // Bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.toInt())
        }
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header.array())
        }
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
