package com.nexo.transvideo.core.speech.vieneu

import android.content.Context
import com.nexo.transvideo.core.speech.SpeechAudioPolish
import com.nexo.transvideo.core.speech.SpeechPolishMode
import com.nexo.transvideo.core.speech.ThermalExecutionPolicy
import com.nexo.transvideo.core.speech.ThermalHysteresisTracker
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.nativebridge.NativeNexoBridge
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Pure-Kotlin VieNeu-TTS v3 Turbo 48 kHz (ONNX FP32) synthesizer adapter.
 *
 * Caches the loaded [VieNeuTurboOnnxEngine] and [SeaG2pPhonemizer] per model directory so
 * dubbing multiple subtitle segments reuses the mapped ONNX backbone & MOSS streaming decoder.
 */
class VieNeuTurboSynthesizer(
    private val appContext: Context? = null,
) {

    private val lock = Any()
    private val thermalHysteresis = ThermalHysteresisTracker(relaxConfirmations = 2)
    private val batchCancelled = AtomicBoolean(false)

    @Volatile
    private var cachedEngine: VieNeuTurboInferenceEngine? = null
    private var cachedModelDir: String? = null
    private var cachedPolicy: ThermalExecutionPolicy? = null
    private var cachedPhonemizer: SeaG2pPhonemizer? = null
    private var cachedDictPath: String? = null

    private data class PreparedChunk(
        val phones: String,
        val gapSecBefore: Float,
    )

    private data class PreparedRequest(
        val request: TtsSynthesizeRequest,
        val chunks: List<PreparedChunk>,
    )

    private data class PendingFinalize(
        val request: TtsSynthesizeRequest,
        val sampleRate: Int,
        val backendLabel: String,
        val rawChunks: List<Pair<FloatArray, Float>>, // (wav, gapSecBefore)
    )

    fun synthesizeToWave(request: TtsSynthesizeRequest): TtsSynthesisResult = synchronized(lock) {
        batchCancelled.set(false)
        val modelDir = File(request.modelPaths.modelDir)
        val policy = resolveEffectivePolicy(request)
        val (engine, phonemizer) = getOrInitLocked(modelDir, policy)
        val prepared = prepareRequest(request, phonemizer)
        val voice = engine.resolvePresetVoice(
            presetKey = request.voiceKey.ifBlank { null },
            speakerIdFallback = request.speakerId,
        )
        val rawChunks = inferPreparedChunks(engine, prepared, voice)
        return@synchronized finalizeToWav(
            request = request,
            sampleRate = engine.sampleRate,
            backendLabel = engine.backendSummary,
            rawChunks = rawChunks,
        )
    }

    /**
     * Pipelined multi-sentence synthesis: overlaps G2P of sentence `i+1` and DSP/WAV write of
     * sentence `i-1` on LITTLE cores (A55) while the A78 cluster runs ONNX inference for `i`.
     */
    fun synthesizeBatchToWaves(
        requests: List<TtsSynthesizeRequest>,
        onItemDone: ((index: Int, total: Int, result: TtsSynthesisResult) -> Unit)? = null,
    ): List<TtsSynthesisResult> = synchronized(lock) {
        if (requests.isEmpty()) return@synchronized emptyList()
        batchCancelled.set(false)

        val littleExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "vieneu-a55-pipe").apply { isDaemon = true }
        }
        val pinLittle = Runnable {
            if (NativeNexoBridge.isLoaded()) {
                runCatching { NativeNexoBridge.nativePinLittleCores(2) }
            }
        }
        littleExec.submit(pinLittle)

        val results = arrayOfNulls<TtsSynthesisResult>(requests.size)
        var pendingWrite: Future<Pair<Int, TtsSynthesisResult>>? = null
        var nextPrepared: Future<PreparedRequest>? = null

        try {
            val firstReq = requests[0]
            val firstPolicy = resolveEffectivePolicy(firstReq)
            val (firstEngine, firstPhonemizer) = getOrInitLocked(File(firstReq.modelPaths.modelDir), firstPolicy)
            var activeEngine = firstEngine
            var activePhonemizer = firstPhonemizer
            var activeDir = File(firstReq.modelPaths.modelDir).absolutePath

            nextPrepared = littleExec.submit<PreparedRequest> {
                prepareRequest(firstReq, activePhonemizer)
            }

            for (idx in requests.indices) {
                if (batchCancelled.get()) throw InterruptedException("Cancelled")
                val req = requests[idx]
                val reqDir = File(req.modelPaths.modelDir).absolutePath
                val reqPolicy = resolveEffectivePolicy(req)
                val (eng, phon) = if (reqDir == activeDir && reqPolicy == cachedPolicy) {
                    activeEngine to activePhonemizer
                } else {
                    // Finish pending write before swapping engine to keep ordering crisp.
                    pendingWrite?.get()?.let { (doneIdx, doneRes) ->
                        results[doneIdx] = doneRes
                        onItemDone?.invoke(doneIdx, requests.size, doneRes)
                        pendingWrite = null
                    }
                    getOrInitLocked(File(req.modelPaths.modelDir), reqPolicy).also {
                        activeEngine = it.first
                        activePhonemizer = it.second
                        activeDir = reqDir
                    }
                }

                val prepared = nextPrepared!!.get()
                // Prefetch G2P for the next sentence on LITTLE cores if it shares the same model dir.
                nextPrepared = if (idx + 1 < requests.size) {
                    val upcoming = requests[idx + 1]
                    val upcomingPhon = phon
                    littleExec.submit<PreparedRequest> {
                        prepareRequest(upcoming, upcomingPhon)
                    }
                } else {
                    null
                }

                val voice = eng.resolvePresetVoice(
                    presetKey = req.voiceKey.ifBlank { null },
                    speakerIdFallback = req.speakerId,
                )
                val rawChunks = inferPreparedChunks(eng, prepared, voice)

                // Collect previous sentence's WAV write before submitting the next finalize task.
                pendingWrite?.get()?.let { (doneIdx, doneRes) ->
                    results[doneIdx] = doneRes
                    onItemDone?.invoke(doneIdx, requests.size, doneRes)
                }
                val finalizePayload = PendingFinalize(
                    request = req,
                    sampleRate = eng.sampleRate,
                    backendLabel = eng.backendSummary,
                    rawChunks = rawChunks,
                )
                pendingWrite = littleExec.submit<Pair<Int, TtsSynthesisResult>> {
                    idx to finalizeToWav(
                        request = finalizePayload.request,
                        sampleRate = finalizePayload.sampleRate,
                        backendLabel = finalizePayload.backendLabel,
                        rawChunks = finalizePayload.rawChunks,
                    )
                }
            }

            pendingWrite?.get()?.let { (doneIdx, doneRes) ->
                results[doneIdx] = doneRes
                onItemDone?.invoke(doneIdx, requests.size, doneRes)
            }
            return@synchronized results.map { it ?: error("Missing batch TTS result.") }
        } finally {
            runCatching { nextPrepared?.cancel(true) }
            runCatching { pendingWrite?.cancel(true) }
            littleExec.shutdownNow()
        }
    }

    private fun resolveEffectivePolicy(request: TtsSynthesizeRequest): ThermalExecutionPolicy {
        val candidate = ThermalExecutionPolicy(
            threads = request.numThreads.coerceIn(1, 8),
            allowSpinning = request.allowSpinning,
            cooldownMs = 0L,
            label = "",
            avoidPrimeCore = request.avoidPrimeCore,
        )
        return thermalHysteresis.update(candidate)
    }

    private fun prepareRequest(
        request: TtsSynthesizeRequest,
        phonemizer: SeaG2pPhonemizer,
    ): PreparedRequest {
        val plan = VieNeuChunker.normalizeToChunksWithGaps(request.text, maxChars = 256)
        if (plan.chunks.isEmpty()) {
            throw IllegalArgumentException("Nội dung văn bản trống hoặc không có ký tự đọc được.")
        }
        val dialect = VieNeuDialect.AUTO
        val preparedChunks = ArrayList<PreparedChunk>(plan.chunks.size)
        for ((idx, chunkText) in plan.chunks.withIndex()) {
            val phones = phonemizer.phonemizeChunk(chunkText, dialect)
            if (phones.isBlank()) continue
            val gapBefore = if (idx > 0 && idx - 1 in plan.gaps.indices) {
                plan.gaps[idx - 1].silenceSec
            } else {
                0f
            }
            preparedChunks.add(PreparedChunk(phones = phones, gapSecBefore = gapBefore))
        }
        return PreparedRequest(request = request, chunks = preparedChunks)
    }

    private fun inferPreparedChunks(
        engine: VieNeuTurboInferenceEngine,
        prepared: PreparedRequest,
        voice: VieNeuTurboVoiceData,
    ): List<Pair<FloatArray, Float>> {
        val request = prepared.request
        val temperature = request.temperature.coerceIn(0.1f, 1.35f)
        val topK = request.topK.coerceIn(1, 100)
        val topP = request.topP.coerceIn(0.5f, 1.0f)
        val repPenalty = request.repetitionPenalty.coerceIn(1.0f, 1.6f)
        val useRefCodes = request.useRefCodes
        val speed = request.speed.coerceIn(0.5f, 2.0f)
        val rawChunks = ArrayList<Pair<FloatArray, Float>>(prepared.chunks.size)
        for ((idx, chunk) in prepared.chunks.withIndex()) {
            if (batchCancelled.get()) throw InterruptedException("Cancelled")
            val rawWav = engine.infer(
                phonemes = chunk.phones,
                voice = voice,
                useRefCodes = useRefCodes,
                temperature = temperature,
                topK = topK,
                topP = topP,
                repetitionPenalty = repPenalty,
                speed = speed,
                seed = 1234L + idx,
            )
            if (rawWav.isNotEmpty()) {
                rawChunks.add(rawWav to chunk.gapSecBefore)
            }
        }
        return rawChunks
    }

    private fun finalizeToWav(
        request: TtsSynthesizeRequest,
        sampleRate: Int,
        backendLabel: String,
        rawChunks: List<Pair<FloatArray, Float>>,
    ): TtsSynthesisResult {
        val pitchSemitones = request.pitchSemitones.coerceIn(-6f, 6f)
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

                for ((rawWav, gapSecBefore) in rawChunks) {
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
                    if (prev != null && gapSecBefore > 0f) {
                        val padCount = VieNeuAudioDsp.pausePadSamples(prev, polished, sampleRate, gapSecBefore)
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
        batchCancelled.set(true)
        cachedEngine?.cancel()
    }

    fun release() = synchronized(lock) {
        releaseEngineLocked()
        thermalHysteresis.reset()
        cachedPhonemizer = null
        cachedDictPath = null
    }

    private fun getOrInitLocked(
        modelDir: File,
        policy: ThermalExecutionPolicy,
    ): Pair<VieNeuTurboInferenceEngine, SeaG2pPhonemizer> {
        val dirPath = modelDir.absolutePath
        val existingPolicy = cachedPolicy
        val needsRebuild = cachedEngine == null ||
            cachedModelDir != dirPath ||
            existingPolicy == null ||
            thermalHysteresis.shouldRebuildEngine(existingPolicy, policy)
        val engine = if (!needsRebuild) {
            cachedEngine!!
        } else {
            releaseEngineLocked()
            val created: VieNeuTurboInferenceEngine = if (VieNeuTurboFusedOnnxEngine.hasFusedModel(modelDir)) {
                VieNeuTurboFusedOnnxEngine(
                    modelDir = modelDir,
                    numThreads = policy.threads,
                    allowSpinning = policy.allowSpinning,
                    avoidPrimeCore = policy.avoidPrimeCore,
                    appContext = appContext,
                )
            } else {
                VieNeuTurboOnnxEngine(
                    modelDir = modelDir,
                    numThreads = policy.threads,
                    allowSpinning = policy.allowSpinning,
                    avoidPrimeCore = policy.avoidPrimeCore,
                    appContext = appContext,
                )
            }
            created.also {
                cachedEngine = it
                cachedModelDir = dirPath
                cachedPolicy = policy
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
        cachedPolicy = null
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
                modelFile.endsWith(VieNeuTurboFusedOnnxEngine.FUSED_MODEL_FILE, ignoreCase = true) ||
                modelFile.endsWith("vieneu_prefill.ort", ignoreCase = true) ||
                modelFile.endsWith("vieneu_prefill.int8.onnx", ignoreCase = true) ||
                modelFile.endsWith("vieneu_prefill.fp16.onnx", ignoreCase = true)
            ) {
                return true
            }
            if (modelFile.endsWith(".gguf", ignoreCase = true)) return false
            if (modelDir.isBlank()) return false
            val dir = File(modelDir)
            return VieNeuTurboFusedOnnxEngine.hasFusedModel(dir) ||
                VieNeuModelFiles.resolveVariant(dir, "vieneu_prefill", minBytes = 1L) != null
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
