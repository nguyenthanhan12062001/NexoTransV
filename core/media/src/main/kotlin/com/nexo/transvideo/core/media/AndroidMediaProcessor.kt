package com.nexo.transvideo.core.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.AudioFormat
import android.media.ExifInterface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.nexo.transvideo.core.common.DispatcherProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.sqrt

class AndroidMediaProcessor(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
) : MediaProcessor {

    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var activeTransformer: Transformer? = null

    override suspend fun readVideoMetadata(videoUriString: String): Result<VideoMetadata> =
        withContext(dispatchers.io) {
            runCatching {
                val detectedImageMime = detectImageMimeType(videoUriString)
                if (detectedImageMime != null) {
                    return@runCatching probeImageMetadata(videoUriString, detectedImageMime)
                }
                val uri = Uri.parse(videoUriString)
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    val durationMs = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION
                    )?.toLongOrNull() ?: 0L
                    val width = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
                    )?.toIntOrNull() ?: 0
                    val height = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
                    )?.toIntOrNull() ?: 0
                    val hasAudio = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO
                    ) == "yes"
                    if (durationMs <= 0L && width <= 0 && height <= 0) {
                        runCatching { probeImageMetadata(videoUriString, null) }.getOrNull()
                            ?.let { return@runCatching it }
                    }
                    VideoMetadata(durationMs, width, height, hasAudio)
                } catch (t: Throwable) {
                    runCatching { probeImageMetadata(videoUriString, null) }.getOrNull()
                        ?: throw t
                } finally {
                    runCatching { retriever.release() }
                }
            }
        }

    override suspend fun extractAudio(
        videoUriString: String,
        workDir: String,
        onProgress: (Float) -> Unit,
    ): Result<ExtractedAudioResult> = withContext(dispatchers.io) {
        cancelled.set(false)
        runCatching {
            val outDir = File(workDir).apply { mkdirs() }
            val asrPcmFile = File(outDir, "asr_16k_mono.pcm")
            val mixWavFile = File(outDir, "original_mix.wav")

            val uri = Uri.parse(videoUriString)
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            var outSampleRate = 44_100
            var totalDurationUs = 0L
            val waveformBuckets = 160
            val waveformPeaks = FloatArray(waveformBuckets) { 0f }
            var extractionSucceeded = false

            try {
                extractor.setDataSource(context, uri, null)
                val audioTrackIndex = (0 until extractor.trackCount).firstOrNull { idx ->
                    val mime = extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)
                    mime?.startsWith("audio/") == true
                } ?: throw IllegalStateException("Video không có track âm thanh.")

                extractor.selectTrack(audioTrackIndex)
                val format = extractor.getTrackFormat(audioTrackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME)
                    ?: throw IllegalStateException("Không xác định được định dạng audio.")
                outSampleRate = format.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
                var channelCount = format.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1)
                var pcmEncoding = format.getIntegerOrDefault(
                    MediaFormat.KEY_PCM_ENCODING,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                totalDurationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else 0L

                // Ask decoders to emit 16-bit PCM when supported, while still reading actual outputFormat encoding.
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(format, null, null, 0)
                codec.start()

                val bufferInfo = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var checkedInitialOutputFormat = false
                var mixChannels = channelCount.coerceIn(1, 2)
                var writtenMixBytes = 0L
                var totalAsrSamples = 0L
                var peakAbs = 0f
                var sumSq = 0.0
                var totalInputFrames = 0L
                val resampler = PcmAudioResampler.MonoResampler(PcmAudioResampler.TARGET_ASR_SAMPLE_RATE)

                BufferedOutputStream(FileOutputStream(asrPcmFile)).use { asrBos ->
                    BufferedOutputStream(FileOutputStream(mixWavFile)).use { wavBos ->
                        wavBos.write(ByteArray(44))
                        val asrScratch = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
                        val wavScratch = ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN)

                        while (!sawOutputEos) {
                            if (cancelled.get()) {
                                throw IllegalStateException("Đã hủy tách âm thanh.")
                            }
                            if (!sawInputEos) {
                                val inIdx = codec.dequeueInputBuffer(10_000)
                                if (inIdx >= 0) {
                                    val inBuf = codec.getInputBuffer(inIdx)!!
                                    val sampleSize = extractor.readSampleData(inBuf, 0)
                                    if (sampleSize < 0) {
                                        codec.queueInputBuffer(
                                            inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                        )
                                        sawInputEos = true
                                    } else {
                                        val pts = extractor.sampleTime
                                        codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                        extractor.advance()
                                        if (totalDurationUs > 0L) {
                                            onProgress((pts.toFloat() / totalDurationUs.toFloat()).coerceIn(0f, 0.98f))
                                        }
                                    }
                                }
                            }

                            val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                val newFmt = codec.outputFormat
                                outSampleRate = newFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, outSampleRate)
                                channelCount = newFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
                                pcmEncoding = newFmt.getIntegerOrDefault(
                                    MediaFormat.KEY_PCM_ENCODING,
                                    AudioFormat.ENCODING_PCM_16BIT,
                                )
                                checkedInitialOutputFormat = true
                                if (writtenMixBytes == 0L) {
                                    mixChannels = channelCount.coerceIn(1, 2)
                                }
                                Log.i(
                                    "AndroidMediaProcessor",
                                    "Audio output format: mime=$mime sr=$outSampleRate ch=$channelCount enc=${PcmAudioResampler.encodingName(pcmEncoding)}"
                                )
                            } else if (outIdx >= 0) {
                                if (!checkedInitialOutputFormat) {
                                    val initFmt = codec.outputFormat
                                    outSampleRate = initFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, outSampleRate)
                                    channelCount = initFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
                                    pcmEncoding = initFmt.getIntegerOrDefault(
                                        MediaFormat.KEY_PCM_ENCODING,
                                        pcmEncoding,
                                    )
                                    checkedInitialOutputFormat = true
                                    if (writtenMixBytes == 0L) {
                                        mixChannels = channelCount.coerceIn(1, 2)
                                    }
                                }
                                val outBuf = codec.getOutputBuffer(outIdx)
                                if (outBuf != null && bufferInfo.size > 0) {
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    val pcmBb = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
                                    val ch = channelCount.coerceAtLeast(1)
                                    val bytesPerSample = PcmAudioResampler.bytesPerSample(pcmEncoding)
                                    val bytesPerFrame = bytesPerSample * ch
                                    val frames = if (bytesPerFrame > 0) bufferInfo.size / bytesPerFrame else 0
                                    val bucketIdx = if (totalDurationUs > 0L) {
                                        ((bufferInfo.presentationTimeUs.toDouble() / totalDurationUs.toDouble()) * waveformBuckets)
                                            .toInt().coerceIn(0, waveformBuckets - 1)
                                    } else 0

                                    wavScratch.clear()
                                    asrScratch.clear()

                                    for (f in 0 until frames) {
                                        if (pcmBb.remaining() < bytesPerFrame) break
                                        var monoSum = 0f
                                        var firstCh = 0f
                                        var secondCh = 0f
                                        for (c in 0 until ch) {
                                            val sample = PcmAudioResampler.readNormalizedSample(pcmBb, pcmEncoding)
                                            if (c == 0) firstCh = sample
                                            if (c == 1) secondCh = sample
                                            monoSum += sample
                                        }
                                        val mono = (monoSum / ch.toFloat()).coerceIn(-1f, 1f)
                                        val absMono = abs(mono)
                                        if (absMono > peakAbs) peakAbs = absMono
                                        sumSq += mono.toDouble() * mono.toDouble()
                                        totalInputFrames++
                                        waveformPeaks[bucketIdx] = maxOf(waveformPeaks[bucketIdx], absMono)

                                        if (mixChannels == 2) {
                                            if (wavScratch.remaining() < 4) {
                                                wavBos.write(wavScratch.array(), 0, wavScratch.position())
                                                wavScratch.clear()
                                            }
                                            val l = PcmAudioResampler.floatToPcm16(firstCh)
                                            val r = PcmAudioResampler.floatToPcm16(if (ch >= 2) secondCh else firstCh)
                                            wavScratch.putShort(l)
                                            wavScratch.putShort(r)
                                            writtenMixBytes += 4L
                                        } else {
                                            val s16 = PcmAudioResampler.floatToPcm16(mono)
                                            if (wavScratch.remaining() < 2) {
                                                wavBos.write(wavScratch.array(), 0, wavScratch.position())
                                                wavScratch.clear()
                                            }
                                            wavScratch.putShort(s16)
                                            writtenMixBytes += 2L
                                        }

                                        resampler.pushSample(outSampleRate, mono) { asrShort ->
                                            if (asrScratch.remaining() < 2) {
                                                asrBos.write(asrScratch.array(), 0, asrScratch.position())
                                                asrScratch.clear()
                                            }
                                            asrScratch.putShort(asrShort)
                                            totalAsrSamples++
                                        }
                                    }

                                    if (wavScratch.position() > 0) {
                                        wavBos.write(wavScratch.array(), 0, wavScratch.position())
                                    }
                                    if (asrScratch.position() > 0) {
                                        asrBos.write(asrScratch.array(), 0, asrScratch.position())
                                    }
                                }
                                codec.releaseOutputBuffer(outIdx, false)
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    sawOutputEos = true
                                }
                            }
                        }
                    }
                }

                if (totalAsrSamples <= 0L) {
                    throw IllegalStateException("Không giải mã được mẫu âm thanh nào từ video ($mime).")
                }

                val rms = if (totalInputFrames > 0L) sqrt(sumSq / totalInputFrames.toDouble()) else 0.0
                val asrDurationMs = (totalAsrSamples * 1000L) / PcmAudioResampler.TARGET_ASR_SAMPLE_RATE
                Log.i(
                    "AndroidMediaProcessor",
                    "Extracted audio: sr=$outSampleRate ch=$channelCount enc=${PcmAudioResampler.encodingName(pcmEncoding)} " +
                        "asrSamples=$totalAsrSamples asrDurMs=$asrDurationMs peak=${"%.3f".format(peakAbs)} rms=${"%.4f".format(rms)}"
                )

                WavFileUtil.patchWavHeader(mixWavFile, outSampleRate, mixChannels, writtenMixBytes)
                onProgress(1f)
                val durationMs = if (totalDurationUs > 0L) totalDurationUs / 1000L
                else WavFileUtil.readHeader(mixWavFile).durationMs
                extractionSucceeded = true

                ExtractedAudioResult(
                    asrPcm16kMonoPath = asrPcmFile.absolutePath,
                    mixWavPath = mixWavFile.absolutePath,
                    mixSampleRate = outSampleRate,
                    durationMs = durationMs,
                    waveformPeaks = waveformPeaks.toList(),
                )
            } finally {
                if (!extractionSucceeded) {
                    runCatching { asrPcmFile.delete() }
                    runCatching { mixWavFile.delete() }
                }
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor.release() }
            }
        }
    }

    override suspend fun timeStretchWav(
        inputWavPath: String,
        outputWavPath: String,
        speed: Float,
    ): Result<String> = withContext(dispatchers.io) {
        runCatching {
            val out = StreamingAudioEngine.timeStretchMonoWav(
                inputWav = File(inputWavPath),
                outputWav = File(outputWavPath),
                speed = speed,
            )
            out.absolutePath
        }
    }

    override suspend fun mixDubbedTrack(
        originalWavPath: String,
        placements: List<AudioTimelinePlacement>,
        originalVolume: Float,
        autoDucking: Boolean,
        outputWavPath: String,
        isAccompanimentStem: Boolean,
        vocalsStemWavPath: String?,
        vocalsStemVolume: Float,
        onProgress: (Float) -> Unit,
    ): Result<String> = withContext(dispatchers.io) {
        cancelled.set(false)
        runCatching {
            val origFile = File(originalWavPath)
            val header = WavFileUtil.readHeader(origFile)
            val vocalsFile = vocalsStemWavPath?.takeIf { it.isNotBlank() }?.let { File(it) }
            val hasVocalsStem = vocalsFile != null && vocalsStemVolume > 0.001f && vocalsFile.exists()
            val out = if (header.channels >= 2 || isAccompanimentStem || hasVocalsStem) {
                StreamingAudioEngine.mixStereoTracksStreaming(
                    originalWav = origFile,
                    placements = placements,
                    originalVolume = originalVolume,
                    autoDucking = autoDucking,
                    outputWav = File(outputWavPath),
                    isAccompanimentStem = isAccompanimentStem,
                    vocalsStemWav = vocalsFile,
                    vocalsStemVolume = vocalsStemVolume,
                    isCancelled = { cancelled.get() },
                    onProgress = onProgress,
                    normalizeDubClips = true,
                )
            } else {
                StreamingAudioEngine.mixMonoTracksStreaming(
                    originalWav = origFile,
                    placements = placements,
                    originalVolume = originalVolume,
                    autoDucking = autoDucking,
                    outputWav = File(outputWavPath),
                    isCancelled = { cancelled.get() },
                    onProgress = onProgress,
                    normalizeDubClips = true,
                )
            }
            out.absolutePath
        }
    }

    override suspend fun remuxVideoWithAudio(
        videoUriString: String,
        mixedAudioWavPath: String,
        outputMp4Path: String,
        onProgress: (Float) -> Unit,
    ): Result<String> {
        cancelled.set(false)
        val fastResult = withContext(dispatchers.io) {
            runCatching {
                remuxWithMediaMuxer(
                    videoUriString = videoUriString,
                    mixedAudioWavPath = mixedAudioWavPath,
                    outputMp4Path = outputMp4Path,
                    onProgress = onProgress,
                )
            }
        }
        if (fastResult.isSuccess) return fastResult
        if (cancelled.get()) {
            return Result.failure(
                fastResult.exceptionOrNull() ?: IllegalStateException("Đã hủy đóng gói video.")
            )
        }
        Log.w(
            "AndroidMediaProcessor",
            "MediaMuxer passthrough failed, falling back to Media3 Transformer: ${fastResult.exceptionOrNull()?.message}",
        )
        return remuxWithTransformerFallback(
            videoUriString = videoUriString,
            mixedAudioWavPath = mixedAudioWavPath,
            outputMp4Path = outputMp4Path,
            onProgress = onProgress,
        )
    }

    private fun remuxWithMediaMuxer(
        videoUriString: String,
        mixedAudioWavPath: String,
        outputMp4Path: String,
        onProgress: (Float) -> Unit,
    ): String {
        val outFile = File(outputMp4Path)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val wavFile = File(mixedAudioWavPath)
        require(wavFile.exists() && wavFile.length() > 44L) { "File âm thanh lồng tiếng không hợp lệ." }
        val wavInfo = WavFileUtil.readHeader(wavFile)
        if (wavInfo.bitsPerSample != 16 || wavInfo.channels !in 1..2) {
            throw UnsupportedOperationException(
                "Định dạng WAV không hỗ trợ passthrough (${wavInfo.bitsPerSample}bit, ${wavInfo.channels}ch)."
            )
        }

        val uri = Uri.parse(videoUriString)
        val videoExtractor = MediaExtractor()
        var audioEncoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var completedOk = false

        try {
            val retriever = MediaMetadataRetriever()
            val retrieverRotation: Int
            val retrieverDurationUs: Long
            try {
                retriever.setDataSource(context, uri)
                retrieverRotation = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                )?.toIntOrNull() ?: 0
                retrieverDurationUs = (retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull() ?: 0L) * 1_000L
            } finally {
                runCatching { retriever.release() }
            }

            videoExtractor.setDataSource(context, uri, null)
            val videoTrackIndex = (0 until videoExtractor.trackCount).firstOrNull { idx ->
                videoExtractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IllegalStateException("Video không có track hình ảnh.")

            val videoFormat = videoExtractor.getTrackFormat(videoTrackIndex)
            val videoMime = videoFormat.getString(MediaFormat.KEY_MIME)
            if (!MediaRemuxHelper.isPassthroughVideoMimeSupported(videoMime)) {
                throw UnsupportedOperationException("Codec video $videoMime không hỗ trợ MediaMuxer passthrough.")
            }

            val rotation = MediaRemuxHelper.normalizeRotationDegrees(
                if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                    videoFormat.getInteger(MediaFormat.KEY_ROTATION)
                } else {
                    retrieverRotation
                }
            )
            val videoDurationUs = when {
                videoFormat.containsKey(MediaFormat.KEY_DURATION) -> videoFormat.getLong(MediaFormat.KEY_DURATION)
                else -> retrieverDurationUs
            }.coerceAtLeast(0L)

            val videoDurationMs = videoDurationUs / 1_000L
            val audioDurationMs = wavInfo.durationMs
            val driftMs = MediaRemuxHelper.computeAvDriftMs(videoDurationMs, audioDurationMs)
            if (MediaRemuxHelper.isSignificantAvDrift(videoDurationMs, audioDurationMs)) {
                Log.w(
                    "AndroidMediaProcessor",
                    "A/V duration drift detected: video=${videoDurationMs}ms audio=${audioDurationMs}ms drift=${driftMs}ms",
                )
            } else {
                Log.i(
                    "AndroidMediaProcessor",
                    "MediaMuxer passthrough: video=${videoDurationMs}ms audio=${audioDurationMs}ms drift=${driftMs}ms rot=$rotation",
                )
            }

            val targetSampleRate = MediaRemuxHelper.resolveAacSampleRate(wavInfo.sampleRate)
            val targetChannels = wavInfo.channels.coerceIn(1, 2)
            val bitrate = if (targetChannels == 1) 128_000 else 192_000
            val targetTotalFrames = MediaRemuxHelper.computeTargetAudioFrames(videoDurationUs, targetSampleRate)
            val resampler = MediaRemuxHelper.PcmLinearResampler(
                srcRate = wavInfo.sampleRate,
                dstRate = targetSampleRate,
                channels = targetChannels,
            )

            val aacFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                targetSampleRate,
                targetChannels,
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }

            audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            audioEncoder.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            audioEncoder.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation != 0) {
                muxer.setOrientationHint(rotation)
            }
            var muxerVideoTrack = -1
            var muxerAudioTrack = -1
            videoExtractor.selectTrack(videoTrackIndex)

            val maxInputSize = videoFormat.getIntegerOrDefault(MediaFormat.KEY_MAX_INPUT_SIZE, 1024 * 1024)
                .coerceAtLeast(1024 * 1024)
            var videoBuf = ByteBuffer.allocateDirect(maxInputSize)
            val videoBufInfo = MediaCodec.BufferInfo()
            val audioBufInfo = MediaCodec.BufferInfo()
            val pendingAudioFrames = ArrayDeque<Pair<ByteArray, MediaCodec.BufferInfo>>()

            var videoDone = false
            var audioInputDone = false
            var audioOutputDone = false
            var writtenVideoSamples = 0L
            var lastVideoPtsUs = -1L
            var lastAudioPtsUs = -1L
            var encodedFrames = 0L
            var remainingWavBytes = wavInfo.dataBytes

            val readChunkBytes = 4096 * targetChannels
            val wavChunk = ByteArray(readChunkBytes)
            val silenceChunk = ShortArray(1024 * targetChannels)
            val pcmQueue = ArrayDeque<Short>()

            FileInputStream(wavFile).use { fis ->
                // Skip WAV header + any extra chunks up to 'data' payload
                var toSkip = wavInfo.dataOffsetBytes
                while (toSkip > 0L) {
                    val skipped = fis.skip(toSkip)
                    if (skipped <= 0L) break
                    toSkip -= skipped
                }

                fun refillPcmQueue(): Boolean {
                    if (pcmQueue.isNotEmpty()) return true
                    if (targetTotalFrames != null && encodedFrames >= targetTotalFrames) {
                        return false
                    }
                    if (remainingWavBytes > 0L) {
                        val toRead = minOf(wavChunk.size.toLong(), remainingWavBytes).toInt()
                        val read = fis.read(wavChunk, 0, toRead)
                        if (read > 0) {
                            remainingWavBytes -= read
                            val framesRead = read / (2 * targetChannels)
                            val bb = ByteBuffer.wrap(wavChunk, 0, framesRead * 2 * targetChannels)
                                .order(ByteOrder.LITTLE_ENDIAN)
                            val rawShorts = ShortArray(framesRead * targetChannels) { bb.short }
                            val resampled = resampler.resampleChunk(rawShorts, framesRead)
                            for (s in resampled) pcmQueue.addLast(s)
                            if (pcmQueue.isNotEmpty()) return true
                        } else {
                            remainingWavBytes = 0L
                        }
                    }
                    // Pad silence if audio ended before video so A/V tracks have matching duration
                    if (targetTotalFrames != null && encodedFrames < targetTotalFrames) {
                        val remainingFrames = targetTotalFrames - encodedFrames
                        val padFrames = minOf(remainingFrames, (silenceChunk.size / targetChannels).toLong()).toInt()
                        repeat(padFrames * targetChannels) { pcmQueue.addLast(0) }
                        return pcmQueue.isNotEmpty()
                    }
                    return false
                }

                while (!videoDone || !audioOutputDone) {
                    if (cancelled.get()) {
                        throw IllegalStateException("Đã hủy đóng gói video.")
                    }

                    // 1. Feed PCM into AAC encoder
                    if (!audioInputDone) {
                        val inIdx = audioEncoder.dequeueInputBuffer(5_000)
                        if (inIdx >= 0) {
                            val inBuf = audioEncoder.getInputBuffer(inIdx)
                            if (inBuf == null) {
                                audioEncoder.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                            } else {
                                inBuf.clear()
                                if (!refillPcmQueue()) {
                                    audioEncoder.queueInputBuffer(
                                        inIdx,
                                        0,
                                        0,
                                        (encodedFrames * 1_000_000L) / targetSampleRate,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                    )
                                    audioInputDone = true
                                } else {
                                    val maxFramesByCap = inBuf.remaining() / (2 * targetChannels)
                                    val remainingTarget = targetTotalFrames?.let { (it - encodedFrames).coerceAtLeast(0L) }
                                    val maxFrames = if (remainingTarget != null) {
                                        minOf(maxFramesByCap.toLong(), remainingTarget).toInt()
                                    } else {
                                        maxFramesByCap
                                    }
                                    val availFrames = pcmQueue.size / targetChannels
                                    val framesToWrite = minOf(maxFrames, availFrames)
                                    if (framesToWrite <= 0) {
                                        audioEncoder.queueInputBuffer(
                                            inIdx,
                                            0,
                                            0,
                                            (encodedFrames * 1_000_000L) / targetSampleRate,
                                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                        )
                                        audioInputDone = true
                                    } else {
                                        inBuf.order(ByteOrder.LITTLE_ENDIAN)
                                        val sampleCount = framesToWrite * targetChannels
                                        repeat(sampleCount) {
                                            inBuf.putShort(pcmQueue.removeFirst())
                                        }
                                        val ptsUs = (encodedFrames * 1_000_000L) / targetSampleRate
                                        encodedFrames += framesToWrite
                                        audioEncoder.queueInputBuffer(
                                            inIdx,
                                            0,
                                            sampleCount * 2,
                                            ptsUs,
                                            0,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 2. Drain encoded AAC frames
                    while (!audioOutputDone) {
                        val outIdx = audioEncoder.dequeueOutputBuffer(audioBufInfo, 0)
                        when {
                            outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                if (!muxerStarted) {
                                    muxerVideoTrack = muxer.addTrack(videoFormat)
                                    muxerAudioTrack = muxer.addTrack(audioEncoder.outputFormat)
                                    muxer.start()
                                    muxerStarted = true
                                    while (pendingAudioFrames.isNotEmpty()) {
                                        val (bytes, info) = pendingAudioFrames.removeFirst()
                                        if (info.presentationTimeUs > lastAudioPtsUs) {
                                            muxer.writeSampleData(muxerAudioTrack, ByteBuffer.wrap(bytes), info)
                                            lastAudioPtsUs = info.presentationTimeUs
                                        }
                                    }
                                }
                            }
                            outIdx >= 0 -> {
                                val outBuf = audioEncoder.getOutputBuffer(outIdx)
                                val isConfig = (audioBufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                                if (outBuf != null && audioBufInfo.size > 0 && !isConfig) {
                                    outBuf.position(audioBufInfo.offset)
                                    outBuf.limit(audioBufInfo.offset + audioBufInfo.size)
                                    if (muxerStarted) {
                                        if (audioBufInfo.presentationTimeUs > lastAudioPtsUs) {
                                            muxer.writeSampleData(muxerAudioTrack, outBuf, audioBufInfo)
                                            lastAudioPtsUs = audioBufInfo.presentationTimeUs
                                        }
                                    } else {
                                        val copy = ByteArray(audioBufInfo.size)
                                        outBuf.get(copy)
                                        val infoCopy = MediaCodec.BufferInfo().apply {
                                            set(0, copy.size, audioBufInfo.presentationTimeUs, audioBufInfo.flags)
                                        }
                                        pendingAudioFrames.addLast(copy to infoCopy)
                                    }
                                }
                                audioEncoder.releaseOutputBuffer(outIdx, false)
                                if ((audioBufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    audioOutputDone = true
                                }
                            }
                        }
                    }

                    // 3. Copy compressed video samples verbatim (zero re-encoding), interleaved with audio
                    if (muxerStarted && !videoDone) {
                        var copiedThisPass = 0
                        while (!videoDone && (audioOutputDone || lastVideoPtsUs <= lastAudioPtsUs + 100_000L) && copiedThisPass < 16) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                val nextSampleSize = videoExtractor.sampleSize
                                if (nextSampleSize > videoBuf.capacity()) {
                                    videoBuf = ByteBuffer.allocateDirect((nextSampleSize * 1.25).toInt())
                                }
                            }
                            videoBuf.clear()
                            val sampleSize = videoExtractor.readSampleData(videoBuf, 0)
                            if (sampleSize < 0) {
                                videoDone = true
                            } else {
                                val rawPts = videoExtractor.sampleTime.coerceAtLeast(0L)
                                val safePts = if (rawPts > lastVideoPtsUs) rawPts else lastVideoPtsUs + 1L
                                var flags = 0
                                val exFlags = videoExtractor.sampleFlags
                                if ((exFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                    flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                                }
                                if ((exFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                                    flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                                }
                                videoBufInfo.set(0, sampleSize, safePts, flags)
                                muxer.writeSampleData(muxerVideoTrack, videoBuf, videoBufInfo)
                                lastVideoPtsUs = safePts
                                writtenVideoSamples++
                                copiedThisPass++
                                videoExtractor.advance()
                            }
                        }
                    }

                    if (videoDurationUs > 0L) {
                        val frac = (maxOf(lastVideoPtsUs, 0L).toFloat() / videoDurationUs.toFloat()).coerceIn(0f, 0.98f)
                        onProgress(frac)
                    }
                }
            }

            if (!muxerStarted || writtenVideoSamples == 0L) {
                throw IllegalStateException("MediaMuxer không ghi được sample video nào.")
            }

            onProgress(1f)
            completedOk = true
            return outFile.absolutePath
        } finally {
            runCatching { audioEncoder?.stop() }
            runCatching { audioEncoder?.release() }
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            if (!completedOk && outFile.exists()) {
                outFile.delete()
            }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun remuxWithTransformerFallback(
        videoUriString: String,
        mixedAudioWavPath: String,
        outputMp4Path: String,
        onProgress: (Float) -> Unit,
    ): Result<String> = withContext(dispatchers.main) {
        cancelled.set(false)
        runCatching {
            val outFile = File(outputMp4Path)
            outFile.parentFile?.mkdirs()
            if (outFile.exists()) outFile.delete()

            val videoItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.parse(videoUriString)))
                .setRemoveAudio(true)
                .build()
            val videoSeq = EditedMediaItemSequence.withVideoFrom(listOf(videoItem))

            val audioItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(File(mixedAudioWavPath))))
                .build()
            val audioSeq = EditedMediaItemSequence.withAudioFrom(listOf(audioItem))

            val composition = Composition.Builder(videoSeq, audioSeq).build()

            val parentContext = coroutineContext
            suspendCancellableCoroutine { cont ->
                var progressJob: Job? = null
                val transformer = Transformer.Builder(context)
                    .addListener(
                        object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                progressJob?.cancel()
                                activeTransformer = null
                                onProgress(1f)
                                if (cont.isActive) cont.resume(outFile.absolutePath)
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException,
                            ) {
                                progressJob?.cancel()
                                activeTransformer = null
                                if (cont.isActive) {
                                    cont.resumeWith(Result.failure(exportException))
                                }
                            }
                        }
                    )
                    .build()
                activeTransformer = transformer
                cont.invokeOnCancellation {
                    progressJob?.cancel()
                    runCatching { transformer.cancel() }
                    activeTransformer = null
                }
                transformer.start(composition, outFile.absolutePath)
                val progressHolder = ProgressHolder()
                progressJob = CoroutineScope(parentContext).launch {
                    var lastPct = -1
                    var lastChangeAtMs = System.currentTimeMillis()
                    while (cont.isActive) {
                        delay(250L)
                        if (!cont.isActive) break
                        val state = runCatching { transformer.getProgress(progressHolder) }
                            .getOrDefault(Transformer.PROGRESS_STATE_UNAVAILABLE)
                        val now = System.currentTimeMillis()
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            val pct = progressHolder.progress.coerceIn(0, 100)
                            if (pct > lastPct) {
                                lastPct = pct
                                lastChangeAtMs = now
                            }
                            onProgress((pct / 100f).coerceIn(0f, 0.99f))
                        } else if (state == Transformer.PROGRESS_STATE_NOT_STARTED) {
                            break
                        }
                        if (now - lastChangeAtMs > 60_000L) {
                            runCatching { transformer.cancel() }
                            activeTransformer = null
                            if (cont.isActive) {
                                cont.resumeWith(Result.failure(IllegalStateException("Media3 Transformer dừng không tiến triển quá 60s.")))
                            }
                            break
                        }
                    }
                }
            }
        }
    }

    override suspend fun exportVideoToGallery(mp4Path: String, displayName: String): Result<String> =
        withContext(dispatchers.io) {
            runCatching {
                val src = File(mp4Path)
                require(src.exists()) { "File xuất chưa tồn tại." }
                val isMov = mp4Path.endsWith(".mov", ignoreCase = true) ||
                    displayName.endsWith(".mov", ignoreCase = true)
                val targetExt = if (isMov) ".mov" else ".mp4"
                val mimeType = if (isMov) "video/quicktime" else "video/mp4"
                val safeName = displayName.ifBlank { "NexoTransV_${System.currentTimeMillis()}" }
                    .let { raw ->
                        if (raw.endsWith(".mp4", ignoreCase = true) || raw.endsWith(".mov", ignoreCase = true)) {
                            raw
                        } else {
                            "$raw$targetExt"
                        }
                    }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, safeName)
                        put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/NexoTransV")
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("Không thể tạo mục lưu trong Thư viện.")
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(src).use { input -> input.copyTo(out) }
                    } ?: throw IllegalStateException("Không thể ghi dữ liệu video.")
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    uri.toString()
                } else {
                    val outDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "NexoTransV")
                        .apply { mkdirs() }
                    val dst = File(outDir, safeName)
                    src.copyTo(dst, overwrite = true)
                    dst.absolutePath
                }
            }
        }

    override suspend fun exportSrtToGallery(srtPath: String, displayName: String): Result<String> =
        withContext(dispatchers.io) {
            runCatching {
                val src = File(srtPath)
                require(src.exists()) { "File phụ đề .srt chưa tồn tại." }
                val safeName = displayName.ifBlank { "NexoTransV_${System.currentTimeMillis()}" }
                    .let { if (it.endsWith(".srt", ignoreCase = true)) it else "$it.srt" }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/x-subrip")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/NexoTransV")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    val uri = resolver.insert(collection, values)
                        ?: resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values.apply {
                            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/NexoTransV")
                        })
                        ?: throw IllegalStateException("Không thể tạo mục lưu file phụ đề .srt.")
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(src).use { input -> input.copyTo(out) }
                    } ?: throw IllegalStateException("Không thể ghi dữ liệu phụ đề .srt.")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    uri.toString()
                } else {
                    val outDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "NexoTransV")
                        .apply { mkdirs() }
                    val dst = File(outDir, safeName)
                    src.copyTo(dst, overwrite = true)
                    dst.absolutePath
                }
            }
        }

    override suspend fun extractThumbnail(
        videoUriString: String,
        timeMs: Long,
        outputJpegPath: String,
        targetHeightPx: Int,
    ): Result<String> = withContext(dispatchers.io) {
        runCatching {
            val outFile = File(outputJpegPath)
            outFile.parentFile?.mkdirs()
            val targetH = targetHeightPx.coerceIn(48, 360)
            var rawBitmap: Bitmap? = null
            var scaledBitmap: Bitmap? = null
            var retriever: MediaMetadataRetriever? = null
            try {
                if (detectImageMimeType(videoUriString) != null) {
                    rawBitmap = decodeImageBitmap(videoUriString, maxDimPx = targetH * 3)
                        ?: throw IllegalStateException("Cannot decode image for thumbnail.")
                } else {
                    retriever = MediaMetadataRetriever()
                    rawBitmap = try {
                        retriever.setDataSource(context, Uri.parse(videoUriString))
                        val frameUs = (timeMs.coerceAtLeast(0L)) * 1_000L
                        retriever.getFrameAtTime(frameUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: retriever.frameAtTime
                    } catch (_: Throwable) {
                        null
                    } ?: decodeImageBitmap(videoUriString, maxDimPx = targetH * 3)
                        ?: throw IllegalStateException("Cannot extract video frame at ${timeMs}ms.")
                }
                val ratio = targetH.toFloat() / rawBitmap.height.coerceAtLeast(1).toFloat()
                val targetW = (rawBitmap.width * ratio).toInt().coerceAtLeast(48)
                scaledBitmap = if (rawBitmap.height > targetH) {
                    Bitmap.createScaledBitmap(rawBitmap, targetW, targetH, true)
                } else {
                    rawBitmap
                }
                val tmp = File(outFile.parentFile, "${outFile.name}.tmp")
                FileOutputStream(tmp).use { fos ->
                    scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 78, fos)
                }
                if (outFile.exists()) outFile.delete()
                if (!tmp.renameTo(outFile)) {
                    tmp.copyTo(outFile, overwrite = true)
                    tmp.delete()
                }
                outFile.absolutePath
            } finally {
                if (scaledBitmap != null && scaledBitmap !== rawBitmap) {
                    scaledBitmap.recycle()
                }
                rawBitmap?.recycle()
                runCatching { retriever?.release() }
            }
        }
    }

    override suspend fun decodeAudioTo16kMonoSamples(
        audioUriString: String,
        maxDurationMs: Long,
    ): Result<FloatArray> = withContext(dispatchers.io) {
        runCatching {
            MediaPcmDecoder.decodeTo16kMonoSamples(
                context = context,
                uriString = audioUriString,
                maxDurationMs = maxDurationMs,
            )
        }
    }

    override fun cancel() {
        cancelled.set(true)
        activeTransformer?.cancel()
        activeTransformer = null
    }

    private fun detectImageMimeType(uriString: String): String? {
        val uri = Uri.parse(uriString)
        if (uri.scheme.equals("content", ignoreCase = true) || uri.scheme.equals("android.resource", ignoreCase = true)) {
            val resolved = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            if (resolved?.startsWith("image/", ignoreCase = true) == true) {
                return resolved.lowercase()
            }
        }
        val path = (uri.path ?: uriString).lowercase()
        return when {
            path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
            path.endsWith(".png") -> "image/png"
            path.endsWith(".webp") -> "image/webp"
            path.endsWith(".gif") -> "image/gif"
            path.endsWith(".bmp") -> "image/bmp"
            path.endsWith(".heic") -> "image/heic"
            path.endsWith(".heif") -> "image/heif"
            else -> null
        }
    }

    private fun openSourceStream(uriString: String): InputStream? {
        val uri = Uri.parse(uriString)
        return if (uri.scheme.isNullOrEmpty() || uri.scheme.equals("file", ignoreCase = true)) {
            val filePath = if (uri.scheme.equals("file", ignoreCase = true)) uri.path ?: uriString else uriString
            val f = File(filePath)
            if (f.isFile) FileInputStream(f) else null
        } else {
            runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
        }
    }

    private fun readExifOrientation(uriString: String): Int {
        return runCatching {
            openSourceStream(uriString)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    }

    private fun probeImageMetadata(uriString: String, explicitMime: String?): VideoMetadata {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openSourceStream(uriString)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        } ?: throw IllegalStateException("Không mở được tệp ảnh: $uriString")
        val rawW = boundsOpts.outWidth
        val rawH = boundsOpts.outHeight
        if (rawW <= 0 || rawH <= 0) {
            throw IllegalStateException("Không đọc được kích thước ảnh.")
        }
        val orient = readExifOrientation(uriString)
        val rotated90 = orient == ExifInterface.ORIENTATION_ROTATE_90 ||
            orient == ExifInterface.ORIENTATION_ROTATE_270 ||
            orient == ExifInterface.ORIENTATION_TRANSPOSE ||
            orient == ExifInterface.ORIENTATION_TRANSVERSE
        val w = if (rotated90) rawH else rawW
        val h = if (rotated90) rawW else rawH
        val resolvedMime = explicitMime
            ?: boundsOpts.outMimeType?.takeIf { it.startsWith("image/", ignoreCase = true) }
            ?: "image/jpeg"
        return VideoMetadata(
            durationMs = 3_000L,
            width = w,
            height = h,
            hasAudioTrack = false,
            isImage = true,
            mimeType = resolvedMime,
        )
    }

    private fun decodeImageBitmap(uriString: String, maxDimPx: Int): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openSourceStream(uriString)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        } ?: return null
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null
        var sample = 1
        while ((boundsOpts.outWidth / sample) > maxDimPx * 2 || (boundsOpts.outHeight / sample) > maxDimPx * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val base = openSourceStream(uriString)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null
        val orient = readExifOrientation(uriString)
        val matrix = Matrix()
        when (orient) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return base
        }
        return runCatching {
            val rotated = Bitmap.createBitmap(base, 0, 0, base.width, base.height, matrix, true)
            if (rotated !== base) base.recycle()
            rotated
        }.getOrDefault(base)
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) getInteger(key) else default
}
