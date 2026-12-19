package com.nexo.transvideo.core.speech.vieneu

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Decodes a local reference audio file (`.wav`, `.mp3`, `.m4a`, `.aac`, `.ogg`, `.flac`, etc.)
 * into normalized mono float PCM (`[-1f, 1f]`) suitable for [VieNeuNanoOnnxEngine.prepareReference].
 *
 * Uncompressed RIFF/WAVE files are decoded in pure Kotlin so both on-device and JVM unit tests
 * work deterministically; compressed formats fall back to Android [MediaExtractor] + [MediaCodec].
 */
object AudioReferenceDecoder {
    private const val MAX_DECODE_SECONDS = 35
    private const val MIN_AUDIO_SECONDS = 0.5f

    fun decode(file: File, maxSeconds: Int = MAX_DECODE_SECONDS): DecodedMonoAudio {
        require(file.isFile && file.length() > 0L) {
            "Tệp âm thanh mẫu không tồn tại hoặc đang trống."
        }
        val raw = tryDecodeWav(file, maxSeconds)
            ?: decodeWithMediaCodec(file, maxSeconds)
        require(raw.sampleRate > 0 && raw.samples.isNotEmpty()) {
            "Không thể đọc dữ liệu âm thanh từ tệp đã chọn."
        }
        val trimmed = VieNeuAudioDsp.trimEdgeSilence(raw.samples, raw.sampleRate)
        val effective = if (trimmed.size >= (raw.sampleRate * MIN_AUDIO_SECONDS).toInt()) {
            trimmed
        } else {
            raw.samples
        }
        val durationSec = effective.size.toFloat() / raw.sampleRate.toFloat()
        require(durationSec >= MIN_AUDIO_SECONDS) {
            "Âm thanh mẫu quá ngắn (cần ít nhất 0.5 giây, khuyến nghị 5–15 giây giọng nói rõ)."
        }
        return DecodedMonoAudio(samples = effective, sampleRate = raw.sampleRate)
    }

    internal fun tryDecodeWav(file: File, maxSeconds: Int = MAX_DECODE_SECONDS): DecodedMonoAudio? {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.size < 44) return null
        if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte() ||
            bytes[8] != 'W'.code.toByte() || bytes[9] != 'A'.code.toByte() ||
            bytes[10] != 'V'.code.toByte() || bytes[11] != 'E'.code.toByte()
        ) {
            return null
        }

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var audioFormat = -1
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataSize = 0

        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(pos + 4)
            val chunkStart = pos + 8
            if (chunkSize < 0 || chunkStart > bytes.size) break
            val safeChunkEnd = min(bytes.size, chunkStart + chunkSize)

            when (chunkId) {
                "fmt " -> {
                    if (safeChunkEnd - chunkStart >= 16) {
                        audioFormat = bb.getShort(chunkStart).toInt() and 0xFFFF
                        channels = bb.getShort(chunkStart + 2).toInt() and 0xFFFF
                        sampleRate = bb.getInt(chunkStart + 4)
                        bitsPerSample = bb.getShort(chunkStart + 14).toInt() and 0xFFFF
                    }
                }
                "data" -> {
                    dataOffset = chunkStart
                    dataSize = safeChunkEnd - chunkStart
                    break
                }
            }
            val padded = if (chunkSize % 2 == 1) chunkSize + 1 else chunkSize
            pos = chunkStart + padded
        }

        if (dataOffset < 0 || dataSize <= 0 || channels <= 0 || sampleRate <= 0) return null
        val bytesPerSample = bitsPerSample / 8
        if (bytesPerSample <= 0) return null
        val frameStride = channels * bytesPerSample
        val totalFrames = dataSize / frameStride
        val cappedFrames = if (maxSeconds > 0) min(totalFrames, sampleRate * maxSeconds) else totalFrames
        if (cappedFrames <= 0) return null

        val mono = FloatArray(cappedFrames)
        when {
            audioFormat == 1 && bitsPerSample == 16 -> {
                for (f in 0 until cappedFrames) {
                    val base = dataOffset + f * frameStride
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += bb.getShort(base + c * 2).toFloat() / 32768f
                    }
                    mono[f] = (sum / channels).coerceIn(-1f, 1f)
                }
            }
            audioFormat == 1 && bitsPerSample == 24 -> {
                for (f in 0 until cappedFrames) {
                    val base = dataOffset + f * frameStride
                    var sum = 0f
                    for (c in 0 until channels) {
                        val off = base + c * 3
                        val b0 = bytes[off].toInt() and 0xFF
                        val b1 = bytes[off + 1].toInt() and 0xFF
                        val b2 = bytes[off + 2].toInt()
                        val v = (b2 shl 16) or (b1 shl 8) or b0
                        sum += v.toFloat() / 8388608f
                    }
                    mono[f] = (sum / channels).coerceIn(-1f, 1f)
                }
            }
            audioFormat == 1 && bitsPerSample == 32 -> {
                for (f in 0 until cappedFrames) {
                    val base = dataOffset + f * frameStride
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += (bb.getInt(base + c * 4).toDouble() / 2147483648.0).toFloat()
                    }
                    mono[f] = (sum / channels).coerceIn(-1f, 1f)
                }
            }
            audioFormat == 3 && bitsPerSample == 32 -> {
                for (f in 0 until cappedFrames) {
                    val base = dataOffset + f * frameStride
                    var sum = 0f
                    for (c in 0 until channels) {
                        val v = bb.getFloat(base + c * 4)
                        sum += if (v.isFinite()) v else 0f
                    }
                    mono[f] = (sum / channels).coerceIn(-1f, 1f)
                }
            }
            else -> return null
        }
        return DecodedMonoAudio(samples = mono, sampleRate = sampleRate)
    }

    private fun decodeWithMediaCodec(file: File, maxSeconds: Int): DecodedMonoAudio {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var audioTrack = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    trackFormat = fmt
                    break
                }
            }
            require(audioTrack >= 0 && trackFormat != null) {
                "Không tìm thấy luồng âm thanh trong tệp đã chọn."
            }

            extractor.selectTrack(audioTrack)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Định dạng âm thanh không được hỗ trợ.")
            var sampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var pcmEncoding = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                trackFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
            ) {
                trackFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                android.media.AudioFormat.ENCODING_PCM_16BIT
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val maxSamples = if (maxSeconds > 0) sampleRate * maxSeconds else Int.MAX_VALUE
            val chunks = ArrayList<FloatArray>()
            var totalSamples = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone && totalSamples < maxSamples) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        val read = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (read < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, read, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val decodedChunk = decodePcmBufferToMono(
                                buffer = outBuf,
                                byteCount = info.size,
                                channels = channels,
                                pcmEncoding = pcmEncoding,
                                remainingBudget = maxSamples - totalSamples,
                            )
                            if (decodedChunk.isNotEmpty()) {
                                chunks.add(decodedChunk)
                                totalSamples += decodedChunk.size
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            pcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                }
            }

            val merged = FloatArray(totalSamples)
            var cursor = 0
            for (c in chunks) {
                System.arraycopy(c, 0, merged, cursor, c.size)
                cursor += c.size
            }
            return DecodedMonoAudio(samples = merged, sampleRate = sampleRate)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun decodePcmBufferToMono(
        buffer: ByteBuffer,
        byteCount: Int,
        channels: Int,
        pcmEncoding: Int,
        remainingBudget: Int,
    ): FloatArray {
        if (remainingBudget <= 0 || byteCount <= 0) return FloatArray(0)
        val dup = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        return if (pcmEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
            val frameStride = channels * 4
            val frames = min(byteCount / frameStride, remainingBudget)
            FloatArray(frames) { f ->
                var sum = 0f
                val base = f * frameStride
                for (c in 0 until channels) {
                    val v = dup.getFloat(base + c * 4)
                    sum += if (v.isFinite()) v else 0f
                }
                (sum / channels).coerceIn(-1f, 1f)
            }
        } else {
            val frameStride = channels * 2
            val frames = min(byteCount / frameStride, remainingBudget)
            FloatArray(frames) { f ->
                var sum = 0f
                val base = f * frameStride
                for (c in 0 until channels) {
                    sum += dup.getShort(base + c * 2).toFloat() / 32768f
                }
                (sum / channels).coerceIn(-1f, 1f)
            }
        }
    }
}
