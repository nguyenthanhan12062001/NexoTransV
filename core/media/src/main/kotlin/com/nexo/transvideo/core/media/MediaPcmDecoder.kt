package com.nexo.transvideo.core.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Shared MediaExtractor + MediaCodec + PcmAudioResampler decoder helpers for:
 * 1) 16 kHz mono float extraction (used for audio beat detection / waveform analysis)
 * 2) Target-rate stereo float extraction (used for background music track mixing in exports)
 */
internal object MediaPcmDecoder {

    fun decodeTo16kMonoSamples(
        context: Context,
        uriString: String,
        maxDurationMs: Long = 300_000L,
    ): FloatArray {
        val targetRate = PcmAudioResampler.TARGET_ASR_SAMPLE_RATE
        val maxSamples = ((maxDurationMs.coerceAtLeast(1_000L) * targetRate) / 1_000L)
            .coerceAtMost(targetRate * 600L)
            .toInt()
        val out = FloatArray(maxSamples)
        var count = 0
        val resampler = PcmAudioResampler.MonoResampler(targetRate)

        decodeAudioFrames(context, uriString, maxDurationMs) { sr, _, mono ->
            if (count >= maxSamples) return@decodeAudioFrames false
            resampler.pushSample(sr, mono) { pcm16 ->
                if (count < maxSamples) {
                    out[count++] = pcm16 / 32_768f
                }
            }
            count < maxSamples
        }
        return if (count == out.size) out else out.copyOf(count)
    }

    /**
     * Decodes [uriString] into interleaved stereo floats `[L0, R0, L1, R1, ...]` at [targetSampleRate].
     */
    fun decodeToStereoPcm(
        context: Context,
        uriString: String,
        targetSampleRate: Int = 48_000,
        maxDurationMs: Long = 600_000L,
        allowSilentNoAudioTrack: Boolean = false,
    ): FloatArray {
        val safeTargetRate = targetSampleRate.coerceIn(8_000, 96_000)
        val maxFrames = ((maxDurationMs.coerceAtLeast(1_000L) * safeTargetRate) / 1_000L)
            .coerceAtMost(safeTargetRate * 600L)
            .toInt()

        // Fast-path local PCM16 WAV files without going through MediaExtractor/MediaCodec.
        val parsedUri = Uri.parse(uriString)
        val localFile = when (parsedUri.scheme) {
            null, "" -> File(uriString)
            "file" -> parsedUri.path?.let(::File)
            else -> null
        }
        if (localFile != null && localFile.exists() && localFile.extension.equals("wav", ignoreCase = true)) {
            val wavResult = runCatching { readWavAsStereoFloats(localFile, safeTargetRate, maxFrames) }.getOrNull()
            if (wavResult != null) return wavResult
        }

        val leftList = ArrayList<Float>(safeTargetRate * 8)
        val rightList = ArrayList<Float>(safeTargetRate * 8)
        var detectedSr = 0
        decodeAudioFramesStereo(
            context = context,
            uriString = uriString,
            maxDurationMs = maxDurationMs,
            allowNoAudioTrack = allowSilentNoAudioTrack,
        ) { sr, l, r ->
            detectedSr = sr
            if (leftList.size < maxFrames * 2) {
                leftList.add(l)
                rightList.add(r)
                true
            } else {
                false
            }
        }
        if (leftList.isEmpty()) return FloatArray(0)
        val srcSr = if (detectedSr > 0) detectedSr else safeTargetRate
        val srcFrames = leftList.size
        val dstFrames = if (srcSr == safeTargetRate) {
            minOf(srcFrames, maxFrames)
        } else {
            ((srcFrames.toDouble() * safeTargetRate.toDouble()) / srcSr.toDouble())
                .roundToInt()
                .coerceIn(1, maxFrames)
        }
        val out = FloatArray(dstFrames * 2)
        if (srcSr == safeTargetRate) {
            for (i in 0 until dstFrames) {
                out[i * 2] = leftList[i]
                out[i * 2 + 1] = rightList[i]
            }
        } else {
            val step = srcSr.toDouble() / safeTargetRate.toDouble()
            for (i in 0 until dstFrames) {
                val srcPos = i * step
                val i0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
                val i1 = (i0 + 1).coerceAtMost(srcFrames - 1)
                val frac = (srcPos - i0).toFloat()
                out[i * 2] = leftList[i0] + (leftList[i1] - leftList[i0]) * frac
                out[i * 2 + 1] = rightList[i0] + (rightList[i1] - rightList[i0]) * frac
            }
        }
        return out
    }

    /**
     * Decodes `[startMs, endMs]` from [uriString] into interleaved stereo floats `[L0, R0, ...]` at [targetSampleRate].
     */
    fun decodeRangeToStereoPcm(
        context: Context,
        uriString: String,
        startMs: Long,
        endMs: Long,
        targetSampleRate: Int = 48_000,
        allowSilentNoAudioTrack: Boolean = true,
    ): FloatArray {
        val safeStartMs = startMs.coerceAtLeast(0L)
        val safeEndMs = endMs.coerceAtLeast(safeStartMs + 100L)
        if (safeStartMs == 0L) {
            return decodeToStereoPcm(
                context = context,
                uriString = uriString,
                targetSampleRate = targetSampleRate,
                maxDurationMs = safeEndMs,
                allowSilentNoAudioTrack = allowSilentNoAudioTrack,
            )
        }
        val safeTargetRate = targetSampleRate.coerceIn(8_000, 96_000)
        val maxFrames = (((safeEndMs - safeStartMs).coerceAtLeast(100L) * safeTargetRate) / 1_000L)
            .coerceIn(1L, safeTargetRate * 600L)
            .toInt()
        val leftList = ArrayList<Float>(safeTargetRate * 4)
        val rightList = ArrayList<Float>(safeTargetRate * 4)
        var detectedSr = 0
        decodeAudioFramesStereo(
            context = context,
            uriString = uriString,
            maxDurationMs = safeEndMs,
            startMs = safeStartMs,
            allowNoAudioTrack = allowSilentNoAudioTrack,
        ) { sr, l, r ->
            detectedSr = sr
            if (leftList.size < maxFrames * 2) {
                leftList.add(l)
                rightList.add(r)
                true
            } else {
                false
            }
        }
        if (leftList.isEmpty()) return FloatArray(0)
        val srcSr = if (detectedSr > 0) detectedSr else safeTargetRate
        val srcFrames = leftList.size
        val dstFrames = if (srcSr == safeTargetRate) {
            minOf(srcFrames, maxFrames)
        } else {
            ((srcFrames.toDouble() * safeTargetRate.toDouble()) / srcSr.toDouble())
                .roundToInt()
                .coerceIn(1, maxFrames)
        }
        val out = FloatArray(dstFrames * 2)
        if (srcSr == safeTargetRate) {
            for (i in 0 until dstFrames) {
                out[i * 2] = leftList[i]
                out[i * 2 + 1] = rightList[i]
            }
        } else {
            val step = srcSr.toDouble() / safeTargetRate.toDouble()
            for (i in 0 until dstFrames) {
                val srcPos = i * step
                val i0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
                val i1 = (i0 + 1).coerceAtMost(srcFrames - 1)
                val frac = (srcPos - i0).toFloat()
                out[i * 2] = leftList[i0] + (leftList[i1] - leftList[i0]) * frac
                out[i * 2 + 1] = rightList[i0] + (rightList[i1] - rightList[i0]) * frac
            }
        }
        return out
    }

    private fun readWavAsStereoFloats(
        wavFile: File,
        targetSampleRate: Int,
        maxFrames: Int,
    ): FloatArray? {
        val header = WavFileUtil.readHeader(wavFile)
        if (header.bitsPerSample != 16 || header.channels !in 1..2 || header.sampleRate <= 0) return null
        val bytesPerFrame = header.channels * 2
        val totalSrcFrames = (header.dataBytes / bytesPerFrame).toInt().coerceAtLeast(0)
        if (totalSrcFrames == 0) return FloatArray(0)
        val cappedSrcFrames = minOf(totalSrcFrames, (maxFrames.toLong() * header.sampleRate / targetSampleRate).toInt().coerceAtLeast(1))
        val rawBytes = ByteArray(cappedSrcFrames * bytesPerFrame)
        java.io.RandomAccessFile(wavFile, "r").use { raf ->
            raf.seek(header.dataOffsetBytes)
            raf.readFully(rawBytes)
        }
        val bb = java.nio.ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
        val srcL = FloatArray(cappedSrcFrames)
        val srcR = FloatArray(cappedSrcFrames)
        for (i in 0 until cappedSrcFrames) {
            val l = bb.short.toFloat() / 32_768f
            val r = if (header.channels >= 2) bb.short.toFloat() / 32_768f else l
            srcL[i] = l
            srcR[i] = r
        }
        val dstFrames = if (header.sampleRate == targetSampleRate) {
            cappedSrcFrames
        } else {
            ((cappedSrcFrames.toDouble() * targetSampleRate.toDouble()) / header.sampleRate.toDouble())
                .roundToInt()
                .coerceIn(1, maxFrames)
        }
        val out = FloatArray(dstFrames * 2)
        if (header.sampleRate == targetSampleRate) {
            for (i in 0 until dstFrames) {
                out[i * 2] = srcL[i]
                out[i * 2 + 1] = srcR[i]
            }
        } else {
            val step = header.sampleRate.toDouble() / targetSampleRate.toDouble()
            for (i in 0 until dstFrames) {
                val pos = i * step
                val i0 = pos.toInt().coerceIn(0, cappedSrcFrames - 1)
                val i1 = (i0 + 1).coerceAtMost(cappedSrcFrames - 1)
                val frac = (pos - i0).toFloat()
                out[i * 2] = srcL[i0] + (srcL[i1] - srcL[i0]) * frac
                out[i * 2 + 1] = srcR[i0] + (srcR[i1] - srcR[i0]) * frac
            }
        }
        return out
    }

    private fun decodeAudioFrames(
        context: Context,
        uriString: String,
        maxDurationMs: Long,
        onFrame: (sampleRate: Int, channels: Int, monoSample: Float) -> Boolean,
    ) {
        decodeAudioFramesStereo(context, uriString, maxDurationMs) { sr, l, r ->
            onFrame(sr, 2, (l + r) * 0.5f)
        }
    }

    private fun decodeAudioFramesStereo(
        context: Context,
        uriString: String,
        maxDurationMs: Long,
        startMs: Long = 0L,
        allowNoAudioTrack: Boolean = false,
        onFrame: (sampleRate: Int, left: Float, right: Float) -> Boolean,
    ) {
        val uri = Uri.parse(uriString)
        val localFile = when (uri.scheme) {
            null, "" -> File(uriString)
            "file" -> uri.path?.let(::File)
            else -> null
        }
        if (localFile != null && !localFile.exists()) {
            throw java.io.FileNotFoundException("Không tìm thấy nguồn media: $uriString")
        }
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (uri.scheme.isNullOrEmpty()) {
                extractor.setDataSource(uriString)
            } else {
                extractor.setDataSource(context, uri, null)
            }
            val trackCount = extractor.trackCount
            if (trackCount <= 0) {
                throw IllegalStateException("Nguồn media không có track nào hoặc bị hỏng: $uriString")
            }
            val audioTrackIndex = (0 until trackCount).firstOrNull { idx ->
                extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: if (allowNoAudioTrack) {
                return
            } else {
                throw IllegalStateException("Không tìm thấy track âm thanh trong nguồn: $uriString")
            }

            extractor.selectTrack(audioTrackIndex)
            if (startMs > 0L) {
                extractor.seekTo(startMs * 1_000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val format = extractor.getTrackFormat(audioTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalStateException("Không xác định được định dạng âm thanh.")
            var sampleRate = format.intOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
            var channelCount = format.intOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1)
            var pcmEncoding = format.intOrDefault(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var checkedFormat = false
            val maxUs = maxDurationMs.coerceAtLeast(1_000L) * 1_000L
            val minUs = startMs.coerceAtLeast(0L) * 1_000L

            while (!sawOutputEos) {
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        val pts = extractor.sampleTime
                        if (sampleSize < 0 || (pts >= 0L && pts > maxUs)) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFmt = codec.outputFormat
                    sampleRate = outFmt.intOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                    channelCount = outFmt.intOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
                    pcmEncoding = outFmt.intOrDefault(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    checkedFormat = true
                } else if (outIdx >= 0) {
                    if (!checkedFormat) {
                        val outFmt = codec.outputFormat
                        sampleRate = outFmt.intOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                        channelCount = outFmt.intOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
                        pcmEncoding = outFmt.intOrDefault(MediaFormat.KEY_PCM_ENCODING, pcmEncoding)
                        checkedFormat = true
                    }
                    val outBuf = codec.getOutputBuffer(outIdx)
                    var shouldStop = false
                    if (outBuf != null && bufferInfo.size > 0 && (minUs == 0L || bufferInfo.presentationTimeUs + 40_000L >= minUs)) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val pcmBb = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
                        val ch = channelCount.coerceAtLeast(1)
                        val bytesPerSample = PcmAudioResampler.bytesPerSample(pcmEncoding)
                        val bytesPerFrame = bytesPerSample * ch
                        val frames = if (bytesPerFrame > 0) bufferInfo.size / bytesPerFrame else 0
                        for (f in 0 until frames) {
                            if (pcmBb.remaining() < bytesPerFrame) break
                            var l = 0f
                            var r = 0f
                            for (c in 0 until ch) {
                                val s = PcmAudioResampler.readNormalizedSample(pcmBb, pcmEncoding)
                                if (c == 0) l = s
                                if (c == 1) r = s
                            }
                            if (ch == 1) r = l
                            if (!onFrame(sampleRate, l, r)) {
                                shouldStop = true
                                break
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (shouldStop || (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        sawOutputEos = true
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun MediaFormat.intOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) getInteger(key) else default
}
