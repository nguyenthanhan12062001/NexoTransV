package com.nexo.transvideo.core.speech.vieneu

import com.nexo.transvideo.core.speech.SpeechAudioPolish
import com.nexo.transvideo.core.speech.SpeechPolishMode
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Pure-Kotlin VieNeu-TTS v3 Turbo 48 kHz (ONNX FP32) synthesizer adapter.
 *
 * Caches the loaded [VieNeuTurboOnnxEngine] and [SeaG2pPhonemizer] per model directory so
 * dubbing multiple subtitle segments reuses the mapped ONNX backbone & MOSS streaming decoder.
 */
class VieNeuTurboSynthesizer {

    private val lock = Any()

    @Volatile
    private var cachedEngine: VieNeuTurboOnnxEngine? = null
    private var cachedModelDir: String? = null
    private var cachedPhonemizer: SeaG2pPhonemizer? = null
    private var cachedDictPath: String? = null

    fun synthesizeToWave(request: TtsSynthesizeRequest): TtsSynthesisResult = synchronized(lock) {
        val modelDir = File(request.modelPaths.modelDir)
        val threads = request.numThreads.coerceIn(1, 8)
        val (engine, phonemizer) = getOrInitLocked(modelDir, threads)

        val plan = VieNeuChunker.normalizeToChunksWithGaps(request.text, maxChars = 256)
        if (plan.chunks.isEmpty()) {
            throw IllegalArgumentException("Nội dung văn bản trống hoặc không có ký tự đọc được.")
        }

        val voice = engine.resolvePresetVoice(
            presetKey = request.voiceKey.ifBlank { null },
            speakerIdFallback = request.speakerId,
        )
        val dialect = VieNeuDialect.AUTO
        val temperature = request.temperature.coerceIn(0.1f, 1.35f)
        val topK = request.topK.coerceIn(1, 100)
        val topP = request.topP.coerceIn(0.5f, 1.0f)
        val repPenalty = request.repetitionPenalty.coerceIn(1.0f, 1.6f)
        val useRefCodes = request.useRefCodes
        val pitchSemitones = request.pitchSemitones.coerceIn(-6f, 6f)
        val sampleRate = engine.sampleRate
        val backendLabel = engine.backendSummary

        val outFile = File(request.outputWavPath)
        outFile.parentFile?.mkdirs()

        var totalSamples = 0L
        var prevChunkWav: FloatArray? = null

        try {
            BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                bos.write(ByteArray(44)) // Reserve RIFF/WAV header
                val scratch = ByteBuffer.allocate(4096 * 2).order(ByteOrder.LITTLE_ENDIAN)

                fun writePcm(samples: FloatArray) {
                    var offset = 0
                    while (offset < samples.size) {
                        scratch.clear()
                        val batch = minOf(4096, samples.size - offset)
                        for (i in 0 until batch) {
                            val clamped = samples[offset + i].coerceIn(-1f, 1f)
                            scratch.putShort((clamped * 32767f).roundToInt().toShort())
                        }
                        bos.write(scratch.array(), 0, batch * 2)
                        offset += batch
                        totalSamples += batch
                    }
                }

                for ((idx, chunkText) in plan.chunks.withIndex()) {
                    val phones = phonemizer.phonemizeChunk(chunkText, dialect)
                    if (phones.isBlank()) continue

                    val rawWav = engine.infer(
                        phonemes = phones,
                        voice = voice,
                        useRefCodes = useRefCodes,
                        temperature = temperature,
                        topK = topK,
                        topP = topP,
                        repetitionPenalty = repPenalty,
                        speed = request.speed.coerceIn(0.5f, 2.0f),
                        seed = 1234L + idx,
                    )
                    if (rawWav.isEmpty()) continue

                    val pitchAdjusted = if (kotlin.math.abs(pitchSemitones) >= 0.05f) {
                        VieNeuAudioDsp.pitchShift(rawWav, sampleRate, pitchSemitones)
                    } else {
                        rawWav
                    }
                    val polished = SpeechAudioPolish.polish(
                        samples = pitchAdjusted,
                        sampleRate = sampleRate,
                        mode = SpeechPolishMode.VIENEU_48K,
                    )
                    val prev = prevChunkWav
                    if (prev != null && idx - 1 in plan.gaps.indices) {
                        val gapSec = plan.gaps[idx - 1].silenceSec
                        val padCount = VieNeuAudioDsp.pausePadSamples(prev, polished, sampleRate, gapSec)
                        if (padCount > 0) {
                            writePcm(FloatArray(padCount))
                        }
                    }

                    writePcm(polished)
                    prevChunkWav = polished
                }
            }

            if (totalSamples <= 0L) {
                outFile.delete()
                throw IllegalStateException("VieNeu-TTS v3 Turbo ONNX không tạo được dữ liệu âm thanh.")
            }

            patchWavHeader(outFile, sampleRate, totalSamples * 2L)
            val durationMs = (totalSamples * 1000L) / sampleRate
            return TtsSynthesisResult(
                wavPath = outFile.absolutePath,
                sampleRate = sampleRate,
                durationMs = durationMs,
                activeBackend = backendLabel,
            )
        } catch (t: Throwable) {
            outFile.delete()
            throw t
        }
    }

    fun cancel() {
        cachedEngine?.cancel()
    }

    fun release() = synchronized(lock) {
        releaseEngineLocked()
        cachedPhonemizer = null
        cachedDictPath = null
    }

    private fun getOrInitLocked(modelDir: File, threads: Int): Pair<VieNeuTurboOnnxEngine, SeaG2pPhonemizer> {
        val dirPath = modelDir.absolutePath
        val engine = if (cachedEngine != null && cachedModelDir == dirPath) {
            cachedEngine!!
        } else {
            releaseEngineLocked()
            VieNeuTurboOnnxEngine(modelDir = modelDir, numThreads = threads).also {
                cachedEngine = it
                cachedModelDir = dirPath
            }
        }
        val dictFile = File(modelDir, "sea_g2p.bin")
        require(dictFile.isFile && dictFile.length() > 32L) {
            "Thiếu tệp từ điển sea_g2p.bin trong thư mục VieNeu Turbo ONNX."
        }
        val phonemizer = if (cachedPhonemizer != null && cachedDictPath == dictFile.absolutePath) {
            cachedPhonemizer!!
        } else {
            SeaG2pPhonemizer.load(dictFile).also {
                cachedPhonemizer = it
                cachedDictPath = dictFile.absolutePath
            }
        }
        engine.resetCancel()
        return engine to phonemizer
    }

    private fun releaseEngineLocked() {
        runCatching { cachedEngine?.release() }
        cachedEngine = null
        cachedModelDir = null
    }

    private fun patchWavHeader(file: File, sampleRate: Int, dataBytes: Long) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + dataBytes).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.toInt())
        }
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header.array())
        }
    }

    companion object {
        const val PREFILL_MODEL_FILE = "vieneu_prefill.onnx"

        fun isTurboOnnxModel(modelFile: String, modelDir: String): Boolean {
            if (modelFile.endsWith(PREFILL_MODEL_FILE, ignoreCase = true) ||
                modelFile.endsWith("vieneu_prefill.ort", ignoreCase = true) ||
                modelFile.endsWith("vieneu_prefill.int8.onnx", ignoreCase = true) ||
                modelFile.endsWith("vieneu_prefill.fp16.onnx", ignoreCase = true)
            ) {
                return true
            }
            if (modelFile.endsWith(".gguf", ignoreCase = true)) return false
            return modelDir.isNotBlank() &&
                VieNeuModelFiles.resolveVariant(File(modelDir), "vieneu_prefill", minBytes = 1L) != null
        }

        internal fun noiseScaleToTurboTemperature(noiseScale: Float): Float {
            val clamped = noiseScale.coerceIn(0.1f, 1.0f)
            return if (clamped <= 0.667f) {
                0.45f + ((clamped - 0.1f) / (0.667f - 0.1f)) * (VieNeuTurboOnnxEngine.DEFAULT_TEMPERATURE - 0.45f)
            } else {
                VieNeuTurboOnnxEngine.DEFAULT_TEMPERATURE +
                    ((clamped - 0.667f) / (1.0f - 0.667f)) * (1.00f - VieNeuTurboOnnxEngine.DEFAULT_TEMPERATURE)
            }
        }
    }
}
