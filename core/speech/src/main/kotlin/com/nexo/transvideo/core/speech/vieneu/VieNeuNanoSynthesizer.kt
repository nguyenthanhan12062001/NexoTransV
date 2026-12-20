package com.nexo.transvideo.core.speech.vieneu

import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.speech.NanoVoiceCloneRequest
import com.nexo.transvideo.core.speech.SpeechAudioPolish
import com.nexo.transvideo.core.speech.SpeechPolishMode
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Pure-Kotlin VieNeu-TTS v3 Nano 24 kHz (Flow-Matching ONNX) synthesizer adapter.
 *
 * Caches the loaded [VieNeuNanoOnnxEngine] and [SeaG2pPhonemizer] per model directory so
 * dubbing multiple subtitle segments reuses the ONNX graphs cleanly.
 * Supports both built-in 11 presets and Nano-only offline cloned voices stored in `cloningDir`.
 */
class VieNeuNanoSynthesizer {

    private val lock = Any()

    @Volatile
    private var cachedEngine: VieNeuNanoOnnxEngine? = null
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

        val voiceKeyTrimmed = request.voiceKey.trim()
        val voice = if (TtsVoiceCatalog.isClonedVoiceKey(voiceKeyTrimmed)) {
            val cloneDir = resolveCloningDir(request.cloningDir, modelDir)
            VieNeuVoiceStore.loadClonedVoice(cloneDir, voiceKeyTrimmed)
                ?: throw IllegalStateException(
                    "Không tìm thấy giọng nhân bản VieNeu Nano ($voiceKeyTrimmed). Có thể giọng đã bị xóa."
                )
        } else {
            engine.resolvePresetVoice(
                presetKey = voiceKeyTrimmed.ifBlank { null },
                speakerIdFallback = request.speakerId,
            )
        }
        val dialect = voice.dialect
        val steps = request.nanoSteps.coerceIn(4, 48)
        val cfg = request.nanoCfg.coerceIn(0.0f, 5.0f)
        val sway = request.nanoSway.coerceIn(-1.0f, 1.0f)
        val speed = request.speed.coerceIn(0.5f, 2.0f)
        val pitchSemitones = request.pitchSemitones.coerceIn(-6f, 6f)
        val sampleRate = engine.sampleRate
        val backendLabel = engine.backendSummary

        val outFile = File(request.outputWavPath)
        outFile.parentFile?.mkdirs()

        var totalSamples = 0L
        var prevChunkWav: FloatArray? = null

        try {
            BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                bos.write(ByteArray(44))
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
                        phones = phones,
                        voice = voice,
                        steps = steps,
                        cfg = cfg,
                        sway = sway,
                        speed = speed,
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
                throw IllegalStateException("VieNeu-TTS v3 Nano ONNX không tạo được dữ liệu âm thanh.")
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

    /**
     * Offline VieNeu-TTS v3 Nano-only voice cloning enrollment:
     * decodes the reference audio file, extracts speaker embedding + style tokens using
     * `VieNeuNanoOnnxEngine.prepareReference`, and persists the voice JSON inside [request.cloningDir].
     */
    fun enrollClonedVoice(request: NanoVoiceCloneRequest): ClonedNanoVoiceInfo = synchronized(lock) {
        val cleanName = request.voiceName.trim()
        require(cleanName.isNotEmpty()) {
            "Vui lòng nhập tên cho giọng nhân bản."
        }
        val audioFile = File(request.audioFilePath)
        require(audioFile.isFile && audioFile.length() > 0L) {
            "Không tìm thấy tệp âm thanh mẫu để nhân bản giọng."
        }
        val modelDir = File(request.modelDir)
        val threads = request.numThreads.coerceIn(1, 8)
        val decoded = AudioReferenceDecoder.decode(audioFile)
        val (engine, _) = getOrInitLocked(modelDir, threads)
        val (speakerEmb, styleTokens) = engine.prepareReference(
            decoded = decoded,
            denoise = request.denoise,
        )
        val cloneDir = resolveCloningDir(request.cloningDir, modelDir)
        val record = VieNeuVoiceStore.saveClonedVoice(
            cloningDir = cloneDir,
            name = cleanName,
            gender = request.gender.ifBlank { "Đa dạng" },
            speakerEmb = speakerEmb,
            styleTokens = styleTokens,
            description = "Voice Cloning · VieNeu Nano",
        )
        ClonedNanoVoiceInfo(
            id = record.id,
            name = record.name,
            gender = record.gender,
            description = record.description,
            createdAtEpochMs = record.createdAtEpochMs,
        )
    }

    private fun resolveCloningDir(cloningDir: String, modelDir: File): File =
        if (cloningDir.isNotBlank()) File(cloningDir) else File(modelDir, "clones")

    fun cancel() {
        cachedEngine?.cancel()
    }

    fun release() = synchronized(lock) {
        releaseEngineLocked()
        cachedPhonemizer = null
        cachedDictPath = null
    }

    private fun getOrInitLocked(modelDir: File, threads: Int): Pair<VieNeuNanoOnnxEngine, SeaG2pPhonemizer> {
        val dirPath = modelDir.absolutePath
        val engine = if (cachedEngine != null && cachedModelDir == dirPath) {
            cachedEngine!!
        } else {
            releaseEngineLocked()
            VieNeuNanoOnnxEngine(modelDir = modelDir, numThreads = threads).also {
                cachedEngine = it
                cachedModelDir = dirPath
            }
        }
        val dictFile = File(modelDir, "sea_g2p.bin")
        require(dictFile.isFile && dictFile.length() > 32L) {
            "Thiếu tệp từ điển sea_g2p.bin trong thư mục VieNeu v3 Nano."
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
        const val TEXT_ENCODER_FILE = "text_encoder.onnx"
        const val DURATION_PREDICTOR_FILE = "duration_predictor.onnx"
        const val VECTOR_ESTIMATOR_FILE = "vector_estimator.onnx"
        const val CODEC_DECODER_FILE = "codec_decoder.onnx"
        const val CONSTANTS_FILE = "constants.npz"
        const val CONFIG_FILE = "config.json"

        fun isNanoOnnxModel(modelFile: String, modelDir: String): Boolean {
            val lower = modelFile.lowercase()
            if (lower.endsWith(VECTOR_ESTIMATOR_FILE) ||
                lower.endsWith("vector_estimator.ort") ||
                lower.endsWith("vector_estimator.int8.onnx") ||
                lower.endsWith("vector_estimator.fp16.onnx") ||
                lower.endsWith(TEXT_ENCODER_FILE) ||
                lower.endsWith("text_encoder.ort") ||
                lower.endsWith("text_encoder.int8.onnx") ||
                lower.endsWith("text_encoder.fp16.onnx")
            ) {
                return true
            }
            if (modelDir.isBlank()) return false
            val dir = File(modelDir)
            return VieNeuModelFiles.resolveVariant(dir, "vector_estimator", minBytes = 1L) != null &&
                VieNeuModelFiles.resolveVariant(dir, "text_encoder", minBytes = 1L) != null &&
                VieNeuModelFiles.resolveVariant(dir, "duration_predictor", minBytes = 1L) != null &&
                VieNeuModelFiles.resolveVariant(dir, "codec_decoder", minBytes = 1L) != null
        }
    }
}
