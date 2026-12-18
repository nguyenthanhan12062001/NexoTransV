package com.nexo.transvideo.core.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.nexo.transvideo.core.common.DispatcherProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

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
                    VideoMetadata(durationMs, width, height, hasAudio)
                } finally {
                    retriever.release()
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
                totalDurationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else 0L

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(format, null, null, 0)
                codec.start()

                val bufferInfo = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var writtenMixBytes = 0L
                var resamplePhase = 0.0
                var lastMonoSample = 0f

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
                            } else if (outIdx >= 0) {
                                val outBuf = codec.getOutputBuffer(outIdx)
                                if (outBuf != null && bufferInfo.size > 0) {
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    val pcmBb = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
                                    val frames = bufferInfo.size / (2 * channelCount.coerceAtLeast(1))
                                    val bucketIdx = if (totalDurationUs > 0L) {
                                        ((bufferInfo.presentationTimeUs.toDouble() / totalDurationUs.toDouble()) * waveformBuckets)
                                            .toInt().coerceIn(0, waveformBuckets - 1)
                                    } else 0

                                    wavScratch.clear()
                                    asrScratch.clear()
                                    val step = outSampleRate.toDouble() / 16_000.0

                                    for (f in 0 until frames) {
                                        var monoSum = 0f
                                        for (c in 0 until channelCount.coerceAtLeast(1)) {
                                            monoSum += pcmBb.short.toFloat() / 32768f
                                        }
                                        val mono = (monoSum / channelCount.coerceAtLeast(1).toFloat())
                                            .coerceIn(-1f, 1f)
                                        waveformPeaks[bucketIdx] = maxOf(waveformPeaks[bucketIdx], abs(mono))

                                        val s16 = (mono * 32767f).roundToInt().toShort()
                                        if (wavScratch.remaining() < 2) {
                                            wavBos.write(wavScratch.array(), 0, wavScratch.position())
                                            wavScratch.clear()
                                        }
                                        wavScratch.putShort(s16)
                                        writtenMixBytes += 2L

                                        // Linear downsampling to 16kHz Mono for Silero VAD + Sherpa ASR
                                        while (resamplePhase < 1.0) {
                                            val interp = lastMonoSample + (mono - lastMonoSample) * resamplePhase.toFloat()
                                            val asrShort = (interp.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                                            if (asrScratch.remaining() < 2) {
                                                asrBos.write(asrScratch.array(), 0, asrScratch.position())
                                                asrScratch.clear()
                                            }
                                            asrScratch.putShort(asrShort)
                                            resamplePhase += step
                                        }
                                        resamplePhase -= 1.0
                                        lastMonoSample = mono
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

                WavFileUtil.patchMonoWavHeader(mixWavFile, outSampleRate, writtenMixBytes)
                onProgress(1f)
                val durationMs = if (totalDurationUs > 0L) totalDurationUs / 1000L
                else WavFileUtil.readHeader(mixWavFile).durationMs

                ExtractedAudioResult(
                    asrPcm16kMonoPath = asrPcmFile.absolutePath,
                    mixWavPath = mixWavFile.absolutePath,
                    mixSampleRate = outSampleRate,
                    durationMs = durationMs,
                    waveformPeaks = waveformPeaks.toList(),
                )
            } finally {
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
        onProgress: (Float) -> Unit,
    ): Result<String> = withContext(dispatchers.io) {
        cancelled.set(false)
        runCatching {
            val out = StreamingAudioEngine.mixMonoTracksStreaming(
                originalWav = File(originalWavPath),
                placements = placements,
                originalVolume = originalVolume,
                autoDucking = autoDucking,
                outputWav = File(outputWavPath),
                isCancelled = { cancelled.get() },
                onProgress = onProgress,
            )
            out.absolutePath
        }
    }

    @OptIn(UnstableApi::class)
    override suspend fun remuxVideoWithAudio(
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

            suspendCancellableCoroutine { cont ->
                val transformer = Transformer.Builder(context)
                    .addListener(
                        object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                activeTransformer = null
                                onProgress(1f)
                                if (cont.isActive) cont.resume(outFile.absolutePath)
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException,
                            ) {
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
                    transformer.cancel()
                    activeTransformer = null
                }
                transformer.start(composition, outFile.absolutePath)
            }
        }
    }

    override suspend fun exportVideoToGallery(mp4Path: String, displayName: String): Result<String> =
        withContext(dispatchers.io) {
            runCatching {
                val src = File(mp4Path)
                require(src.exists()) { "File xuất chưa tồn tại." }
                val safeName = displayName.ifBlank { "NexoTransV_${System.currentTimeMillis()}" }
                    .let { if (it.endsWith(".mp4", ignoreCase = true)) it else "$it.mp4" }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, safeName)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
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

    override fun cancel() {
        cancelled.set(true)
        activeTransformer?.cancel()
        activeTransformer = null
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) getInteger(key) else default
}
