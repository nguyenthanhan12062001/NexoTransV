package com.nexo.transvideo.core.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Pure-Kotlin Direct-ORT Spleeter 2-stems (`vocals.fp16.onnx` + `accompaniment.fp16.onnx`) engine.
 * Runs chunked (~11.9s blocks with overlap-add boundaries) inside the `:native` process so
 * peak RAM stays bounded on 4GB devices without needing a sherpa-onnx v2.0.2+ native upgrade.
 */
class SpleeterOnnxEngine(
    private val hasEnoughMemory: () -> Boolean = ::defaultMemoryCheck,
) : VocalSeparatorGateway {

    private val lock = Any()
    private val cancelled = AtomicBoolean(false)

    private var env: OrtEnvironment? = null
    private var vocalsSession: OrtSession? = null
    private var accompanimentSession: OrtSession? = null
    private var cachedVocalsPath: String? = null
    private var cachedAccompPath: String? = null

    override suspend fun separateStems(
        modelPath: String,
        inputWavPath: String,
        outputDir: String,
        numThreads: Int,
    ): Result<VocalSeparationResult> = synchronized(lock) {
        cancelled.set(false)
        runCatching {
            if (!hasEnoughMemory()) {
                throw IllegalStateException("Không đủ RAM trống để tách giọng/nhạc nền. Hệ thống sẽ dùng Auto-Ducking.")
            }
            val inputFile = File(inputWavPath)
            require(inputFile.exists() && inputFile.length() > 44L) {
                "Không tìm thấy tệp âm thanh đầu vào: $inputWavPath"
            }
            val (vocalsModel, accompModel) = resolveModelPair(modelPath)
            ensureSessionsLocked(vocalsModel, accompModel, numThreads)

            val ortEnv = env ?: error("ORT Environment chưa sẵn sàng.")
            val vSess = vocalsSession ?: error("Không thể khởi tạo phiên Spleeter Vocals.")
            val aSess = accompanimentSession ?: error("Không thể khởi tạo phiên Spleeter Accompaniment.")

            val outDirFile = File(outputDir).apply { mkdirs() }
            val vocalsTarget = File(outDirFile, "vocals.wav")
            val accompTarget = File(outDirFile, "accompaniment.wav")
            val vocalsTmp = File(outDirFile, "vocals.wav.tmp")
            val accompTmp = File(outDirFile, "accompaniment.wav.tmp")

            var ok = false
            try {
                separateStreamingWav(
                    ortEnv = ortEnv,
                    vocalsSession = vSess,
                    accompSession = aSess,
                    inputWav = inputFile,
                    vocalsOut = vocalsTmp,
                    accompOut = accompTmp,
                )
                if (cancelled.get()) {
                    throw IllegalStateException("Đã hủy tách giọng/nhạc nền.")
                }
                if (vocalsTarget.exists()) vocalsTarget.delete()
                if (accompTarget.exists()) accompTarget.delete()
                if (!vocalsTmp.renameTo(vocalsTarget) || !accompTmp.renameTo(accompTarget)) {
                    vocalsTmp.copyTo(vocalsTarget, overwrite = true)
                    accompTmp.copyTo(accompTarget, overwrite = true)
                    vocalsTmp.delete()
                    accompTmp.delete()
                }
                ok = true
                VocalSeparationResult(
                    vocalsWavPath = vocalsTarget.absolutePath,
                    accompanimentWavPath = accompTarget.absolutePath,
                    backendLabel = "Direct-ORT Spleeter FP16",
                )
            } finally {
                if (!ok) {
                    runCatching { vocalsTmp.delete() }
                    runCatching { accompTmp.delete() }
                }
            }
        }
    }

    override fun cancel() {
        cancelled.set(true)
    }

    fun release() = synchronized(lock) {
        runCatching { vocalsSession?.close() }
        runCatching { accompanimentSession?.close() }
        vocalsSession = null
        accompanimentSession = null
        cachedVocalsPath = null
        cachedAccompPath = null
    }

    private fun resolveModelPair(modelPath: String): Pair<File, File> {
        val pathFile = File(modelPath)
        val dir = if (pathFile.isDirectory) pathFile else (pathFile.parentFile ?: pathFile)
        val vocals = when {
            pathFile.isFile && pathFile.name.contains("vocals", ignoreCase = true) -> pathFile
            File(dir, "vocals.fp16.onnx").exists() -> File(dir, "vocals.fp16.onnx")
            File(dir, "vocals.onnx").exists() -> File(dir, "vocals.onnx")
            else -> throw IllegalStateException("Thiếu file model vocals.fp16.onnx trong $dir")
        }
        val accomp = when {
            File(dir, "accompaniment.fp16.onnx").exists() -> File(dir, "accompaniment.fp16.onnx")
            File(dir, "accompaniment.onnx").exists() -> File(dir, "accompaniment.onnx")
            else -> throw IllegalStateException("Thiếu file model accompaniment.fp16.onnx trong $dir")
        }
        return vocals to accomp
    }

    private fun ensureSessionsLocked(vocalsFile: File, accompFile: File, numThreads: Int) {
        val vPath = vocalsFile.absolutePath
        val aPath = accompFile.absolutePath
        if (vocalsSession != null && accompanimentSession != null &&
            cachedVocalsPath == vPath && cachedAccompPath == aPath
        ) {
            return
        }
        release()
        val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
        val threads = numThreads.coerceIn(1, 4)
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        try {
            vocalsSession = ortEnv.createSession(vPath, opts)
            accompanimentSession = ortEnv.createSession(aPath, opts)
            cachedVocalsPath = vPath
            cachedAccompPath = aPath
        } finally {
            opts.close()
        }
    }

    private fun separateStreamingWav(
        ortEnv: OrtEnvironment,
        vocalsSession: OrtSession,
        accompSession: OrtSession,
        inputWav: File,
        vocalsOut: File,
        accompOut: File,
    ) {
        val wav = readWavHeader(inputWav)
        require(wav.bitsPerSample == 16 && wav.sampleRate > 0 && wav.channels > 0) {
            "Tệp WAV đầu vào phải là PCM 16-bit hợp lệ."
        }
        val targetRate = SpleeterStftProcessor.TARGET_SAMPLE_RATE
        val chunkTargetSamples = SpleeterStftProcessor.CHUNK_FRAMES * SpleeterStftProcessor.HOP_LENGTH // 524,288 (~11.88s)
        val chunkSrcFrames = maxOf(
            1,
            ((chunkTargetSamples.toDouble() * wav.sampleRate.toDouble()) / targetRate.toDouble()).toInt(),
        )
        val bytesPerFrame = wav.channels * 2

        val inputName = vocalsSession.inputNames.firstOrNull() ?: "x"
        val inputShapeHint = (vocalsSession.inputInfo[inputName]?.info as? TensorInfo)?.shape
        // Standard sherpa-onnx Spleeter layout is [2, num_splits, 512, 1024] (channels-first).
        val splitsFirst = inputShapeHint != null && inputShapeHint.size == 4 &&
            inputShapeHint[1] == 2L && inputShapeHint[0] != 2L

        var writtenBytes = 0L
        val srcBuf = ByteArray(chunkSrcFrames * bytesPerFrame)
        val outBuf = ByteArray(chunkTargetSamples * 4) // stereo PCM16

        RandomAccessFile(inputWav, "r").use { raf ->
            raf.seek(wav.dataOffsetBytes)
            BufferedOutputStream(FileOutputStream(vocalsOut)).use { vBos ->
                BufferedOutputStream(FileOutputStream(accompOut)).use { aBos ->
                    writeStereoWavHeader(vBos, targetRate, 0L)
                    writeStereoWavHeader(aBos, targetRate, 0L)

                    var remainingFrames = wav.totalFrames
                    while (remainingFrames > 0L) {
                        if (cancelled.get()) {
                            throw IllegalStateException("Đã hủy tách giọng/nhạc nền.")
                        }
                        val readFrames = minOf(remainingFrames, chunkSrcFrames.toLong()).toInt()
                        val bytesToRead = readFrames * bytesPerFrame
                        val readBytes = raf.read(srcBuf, 0, bytesToRead)
                        if (readBytes <= 0) break
                        val actualFrames = readBytes / bytesPerFrame
                        remainingFrames -= actualFrames

                        val (rawL, rawR) = decodeStereoChunk(srcBuf, actualFrames, wav.channels)
                        val left = SpleeterStftProcessor.resampleLinear(rawL, wav.sampleRate, targetRate)
                        val right = SpleeterStftProcessor.resampleLinear(rawR, wav.sampleRate, targetRate)
                        val outFrames = left.size

                        val (vL, vR, aL, aR) = runSpleeterChunk(
                            ortEnv = ortEnv,
                            vocalsSession = vocalsSession,
                            accompSession = accompSession,
                            inputName = inputName,
                            splitsFirst = splitsFirst,
                            left = left,
                            right = right,
                        )

                        val vBb = ByteBuffer.wrap(outBuf, 0, outFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until outFrames) {
                            vBb.putShort((vL[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
                            vBb.putShort((vR[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
                        }
                        vBos.write(outBuf, 0, outFrames * 4)

                        val aBb = ByteBuffer.wrap(outBuf, 0, outFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until outFrames) {
                            aBb.putShort((aL[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
                            aBb.putShort((aR[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
                        }
                        aBos.write(outBuf, 0, outFrames * 4)
                        writtenBytes += outFrames * 4L
                    }
                }
            }
        }
        patchStereoWavHeader(vocalsOut, targetRate, writtenBytes)
        patchStereoWavHeader(accompOut, targetRate, writtenBytes)
    }

    private fun runSpleeterChunk(
        ortEnv: OrtEnvironment,
        vocalsSession: OrtSession,
        accompSession: OrtSession,
        inputName: String,
        splitsFirst: Boolean,
        left: FloatArray,
        right: FloatArray,
    ): QuadFloatArray {
        val frames = SpleeterStftProcessor.CHUNK_FRAMES
        val bins = SpleeterStftProcessor.MODEL_FREQ_BINS
        val freqBins = SpleeterStftProcessor.FREQ_BINS

        val stftL = SpleeterStftProcessor.stft(left, numFramesOverride = frames)
        val stftR = SpleeterStftProcessor.stft(right, numFramesOverride = frames)

        val tensorSize = 2 * frames * bins
        val inputData = FloatArray(tensorSize)
        for (t in 0 until frames) {
            for (f in 0 until bins) {
                val magL = stftL.magnitude(t, f)
                val magR = stftR.magnitude(t, f)
                val idxL = t * bins + f
                val idxR = frames * bins + idxL
                inputData[idxL] = magL
                inputData[idxR] = magR
            }
        }
        val shape = if (splitsFirst) {
            longArrayOf(1L, 2L, frames.toLong(), bins.toLong())
        } else {
            longArrayOf(2L, 1L, frames.toLong(), bins.toLong())
        }

        val vMag: FloatArray
        val aMag: FloatArray
        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(inputData), shape).use { inputTensor ->
            val feed = mapOf(inputName to inputTensor)
            vocalsSession.run(feed).use { res ->
                vMag = extractFlatFloats(res[0].value, tensorSize)
            }
            accompSession.run(feed).use { res ->
                aMag = extractFlatFloats(res[0].value, tensorSize)
            }
        }

        val (vMask, aMask) = SpleeterStftProcessor.computeWienerMasks(vMag, aMag)
        val totalSpec = frames * freqBins
        val vReL = FloatArray(totalSpec)
        val vImL = FloatArray(totalSpec)
        val vReR = FloatArray(totalSpec)
        val vImR = FloatArray(totalSpec)
        val aReL = FloatArray(totalSpec)
        val aImL = FloatArray(totalSpec)
        val aReR = FloatArray(totalSpec)
        val aImR = FloatArray(totalSpec)

        for (t in 0 until frames) {
            val base = t * freqBins
            for (f in 0 until freqBins) {
                val specIdx = base + f
                val mL: Float
                val mR: Float
                val amL: Float
                val amR: Float
                if (f < bins) {
                    val offL = t * bins + f
                    val offR = frames * bins + offL
                    mL = vMask[offL]
                    mR = vMask[offR]
                    amL = aMask[offL]
                    amR = aMask[offR]
                } else {
                    // Preserve high-frequency (>11 kHz) shimmer in accompaniment stem while keeping vocals clean.
                    mL = 0f
                    mR = 0f
                    amL = 1f
                    amR = 1f
                }
                vReL[specIdx] = stftL.real[specIdx] * mL
                vImL[specIdx] = stftL.imag[specIdx] * mL
                vReR[specIdx] = stftR.real[specIdx] * mR
                vImR[specIdx] = stftR.imag[specIdx] * mR
                aReL[specIdx] = stftL.real[specIdx] * amL
                aImL[specIdx] = stftL.imag[specIdx] * amL
                aReR[specIdx] = stftR.real[specIdx] * amR
                aImR[specIdx] = stftR.imag[specIdx] * amR
            }
        }

        val outLen = left.size
        return QuadFloatArray(
            vL = SpleeterStftProcessor.istft(vReL, vImL, frames, outLen),
            vR = SpleeterStftProcessor.istft(vReR, vImR, frames, outLen),
            aL = SpleeterStftProcessor.istft(aReL, aImL, frames, outLen),
            aR = SpleeterStftProcessor.istft(aReR, aImR, frames, outLen),
        )
    }

    private fun extractFlatFloats(raw: Any?, expected: Int): FloatArray {
        val out = FloatArray(expected)
        var cursor = 0
        fun walk(node: Any?) {
            if (cursor >= expected || node == null) return
            when (node) {
                is FloatArray -> {
                    val copy = minOf(node.size, expected - cursor)
                    System.arraycopy(node, 0, out, cursor, copy)
                    cursor += copy
                }
                is Array<*> -> node.forEach { walk(it) }
            }
        }
        walk(raw)
        return out
    }

    private fun decodeStereoChunk(buf: ByteArray, frames: Int, channels: Int): Pair<FloatArray, FloatArray> {
        val left = FloatArray(frames)
        val right = FloatArray(frames)
        val bb = ByteBuffer.wrap(buf, 0, frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val l = bb.short.toFloat() / 32768f
            val r = if (channels >= 2) bb.short.toFloat() / 32768f else l
            for (c in 2 until channels) bb.short
            left[i] = l
            right[i] = r
        }
        return left to right
    }

    private data class QuadFloatArray(
        val vL: FloatArray,
        val vR: FloatArray,
        val aL: FloatArray,
        val aR: FloatArray,
    )

    private data class WavMeta(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val dataOffsetBytes: Long,
        val totalFrames: Long,
    )

    private fun readWavHeader(file: File): WavMeta {
        RandomAccessFile(file, "r").use { raf ->
            val riff = ByteArray(12)
            raf.readFully(riff)
            val bb = ByteBuffer.wrap(riff).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { bb.get(it) }.toString(Charsets.US_ASCII)
            require(magic == "RIFF") { "Not a RIFF WAV: ${file.name}" }
            bb.int
            val wave = ByteArray(4).also { bb.get(it) }.toString(Charsets.US_ASCII)
            require(wave == "WAVE") { "Not a WAVE file: ${file.name}" }

            var sr = 44_100
            var ch = 2
            var bits = 16
            var dataOffset = 44L
            var dataSize = 0L
            while (raf.filePointer + 8 <= raf.length()) {
                val hdr = ByteArray(8)
                raf.readFully(hdr)
                val hBb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                val id = ByteArray(4).also { hBb.get(it) }.toString(Charsets.US_ASCII)
                val size = hBb.int.toLong() and 0xFFFFFFFFL
                if (id == "fmt ") {
                    val fmt = ByteArray(minOf(size.toInt(), 32))
                    raf.readFully(fmt)
                    val fBb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    fBb.short
                    ch = fBb.short.toInt() and 0xFFFF
                    sr = fBb.int
                    fBb.int
                    fBb.short
                    bits = fBb.short.toInt() and 0xFFFF
                    if (size > fmt.size) raf.seek(raf.filePointer + (size - fmt.size))
                } else if (id == "data") {
                    dataOffset = raf.filePointer
                    dataSize = minOf(size, raf.length() - dataOffset)
                    break
                } else {
                    raf.seek(raf.filePointer + size)
                }
            }
            val bytesPerFrame = (ch * (bits / 8)).coerceAtLeast(1)
            return WavMeta(sr, ch, bits, dataOffset, dataSize / bytesPerFrame)
        }
    }

    private fun writeStereoWavHeader(bos: BufferedOutputStream, sampleRate: Int, dataBytes: Long) {
        val header = buildStereoWavHeader(sampleRate, dataBytes)
        bos.write(header)
    }

    private fun patchStereoWavHeader(file: File, sampleRate: Int, dataBytes: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(buildStereoWavHeader(sampleRate, dataBytes))
        }
    }

    private fun buildStereoWavHeader(sampleRate: Int, dataBytes: Long): ByteArray {
        val blockAlign = 4
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + dataBytes).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(2)
            putInt(sampleRate)
            putInt(sampleRate * blockAlign)
            putShort(blockAlign.toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.toInt())
        }.array()
    }

    companion object {
        private const val MIN_FREE_RAM_BYTES = 180L * 1024L * 1024L // 180 MB headroom

        private fun defaultMemoryCheck(): Boolean {
            val rt = Runtime.getRuntime()
            val maxFree = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
            return maxFree >= MIN_FREE_RAM_BYTES
        }
    }
}
