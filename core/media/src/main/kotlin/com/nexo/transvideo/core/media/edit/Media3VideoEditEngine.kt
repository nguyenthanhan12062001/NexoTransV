package com.nexo.transvideo.core.media.edit

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.nexo.transvideo.core.common.DefaultDispatcherProvider
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.WavFileUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

/**
 * Fallback video edit engine backed by Media3 Transformer & `media3-effect`.
 * Applies clip trimming, speed/pitch, volume & fades, crop, rotate/flip, all color presets and
 * adjustments, canvas aspect/fit, time-gated animated overlays/subtitles, background music tracks,
 * and encoder bitrate/codec settings cleanly without requiring `libnexo_edit.so`.
 */
class Media3VideoEditEngine(
    private val context: Context,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider(),
) : VideoEditGateway {

    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var activeTransformer: Transformer? = null

    override suspend fun renderAudio(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineAudioResult> = Result.failure(
        VideoEditException(
            EditStatus.UNSUPPORTED,
            "Media3 fallback chỉ hỗ trợ ghép video; render audio timeline chuyên sâu sẽ kích hoạt ở E1.",
        )
    )

    @OptIn(UnstableApi::class)
    override suspend fun renderVideo(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineVideoResult> = withContext(dispatchers.main) {
        cancelled.set(false)
        if (plan.clips.isEmpty()) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.INVALID_PLAN, "EditPlan không có clip video nào.")
            )
        }
        val outPath = plan.video.outputMp4Path
        if (outPath.isBlank()) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.INVALID_PLAN, "Thiếu đường dẫn xuất MP4.")
            )
        }
        val outFile = File(outPath)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val sourceMap = plan.sources.associateBy { it.id }
        val videoItems = try {
            plan.clips.map { clip ->
                val src = sourceMap[clip.sourceId]
                    ?: throw VideoEditException(EditStatus.INVALID_PLAN, "Thiếu nguồn media: ${clip.sourceId}")
                val srcDurationMs = (src.durationUs / 1_000L).coerceAtLeast(0L)
                val startMs = (clip.srcStartUs / 1_000L).coerceAtLeast(0L).let { s ->
                    if (srcDurationMs > 100L) s.coerceAtMost(srcDurationMs - 100L) else s
                }
                val rawEndMs = (clip.srcEndUs / 1_000L).coerceAtLeast(startMs + 1L)
                val endMs = if (srcDurationMs > 0L) rawEndMs.coerceAtMost(srcDurationMs) else rawEndMs
                val mediaItem = MediaItem.Builder()
                    .setUri(Uri.parse(src.uriString))
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(startMs)
                            .setEndPositionMs(endMs.coerceAtLeast(startMs + 1L))
                            .build()
                    )
                    .build()
                val removeClipAudio = plan.video.audioWavOverridePath != null || clip.muted
                val clipVideoEffects = Media3EffectFactory.buildClipVideoEffects(clip)
                val clipAudioProcessors = if (removeClipAudio) {
                    emptyList()
                } else {
                    Media3EffectFactory.buildClipAudioProcessors(clip)
                }
                val builder = EditedMediaItem.Builder(mediaItem)
                    .setRemoveAudio(removeClipAudio)
                if (clipVideoEffects.isNotEmpty() || clipAudioProcessors.isNotEmpty()) {
                    builder.setEffects(Effects(clipAudioProcessors, clipVideoEffects))
                }
                builder.build()
            }
        } catch (t: Throwable) {
            return@withContext Result.failure(t)
        }

        val expectedVideoUs = if (plan.expectedDurationUs > 0L) {
            plan.expectedDurationUs
        } else {
            plan.clips.sumOf { clip ->
                val srcDur = (clip.srcEndUs - clip.srcStartUs).coerceAtLeast(1_000L)
                (srcDur / clip.speed.coerceIn(0.1f, 10f).toDouble()).toLong().coerceAtLeast(1_000L)
            }
        }
        val expectedVideoMs = (expectedVideoUs / 1_000L).coerceAtLeast(0L)

        var tempMusicWavFile: File? = null
        val createdBitmaps = mutableListOf<Bitmap>()

        fun cleanupTempResources() {
            createdBitmaps.forEach { bmp ->
                runCatching { if (!bmp.isRecycled) bmp.recycle() }
            }
            createdBitmaps.clear()
            tempMusicWavFile?.let { f -> runCatching { if (f.exists()) f.delete() } }
            tempMusicWavFile = null
        }

        onProgress(0.03f, "Đang chuẩn bị hiệu ứng & nhạc nền (Media3)...")

        if (plan.musicTracks.isNotEmpty()) {
            val mixedMusic = withContext(dispatchers.io) {
                val tmpMusic = File(outFile.parentFile ?: context.cacheDir, "media3_music_${System.nanoTime()}.wav")
                Media3MusicTrackMixer.renderMusicTracksToWav(
                    context = context,
                    tracks = plan.musicTracks,
                    totalDurationUs = expectedVideoUs,
                    outWavFile = tmpMusic,
                )
            }
            tempMusicWavFile = mixedMusic
        }

        val sequences = mutableListOf<EditedMediaItemSequence>()
        sequences += EditedMediaItemSequence.withVideoFrom(videoItems)

        val audioOverride = plan.video.audioWavOverridePath?.takeIf { it.isNotBlank() }?.let { File(it) }
        if (audioOverride != null && audioOverride.exists() && audioOverride.length() > 44L) {
            val wavDurationMs = runCatching { WavFileUtil.readHeader(audioOverride).durationMs }.getOrDefault(0L)
            val audioMediaItemBuilder = MediaItem.Builder().setUri(Uri.fromFile(audioOverride))
            if (expectedVideoMs > 0L && wavDurationMs > expectedVideoMs + 200L) {
                audioMediaItemBuilder.setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(0L)
                        .setEndPositionMs(expectedVideoMs)
                        .build()
                )
            }
            val audioItem = EditedMediaItem.Builder(audioMediaItemBuilder.build()).build()
            sequences += EditedMediaItemSequence.withAudioFrom(listOf(audioItem))
        }

        tempMusicWavFile?.takeIf { it.exists() && it.length() > 44L }?.let { musicWav ->
            val musicItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(musicWav))).build()
            sequences += EditedMediaItemSequence.withAudioFrom(listOf(musicItem))
        }

        val compVideoEffects = try {
            Media3EffectFactory.buildCompositionVideoEffects(plan, createdBitmaps)
        } catch (t: Throwable) {
            cleanupTempResources()
            return@withContext Result.failure(t)
        }

        val compBuilder = Composition.Builder(sequences)
        if (compVideoEffects.isNotEmpty()) {
            compBuilder.setEffects(Effects(emptyList(), compVideoEffects))
        }
        val composition = compBuilder.build()

        val targetVideoMime = if (plan.video.codec.equals("HEVC", ignoreCase = true)) {
            MimeTypes.VIDEO_H265
        } else {
            MimeTypes.VIDEO_H264
        }

        val encoderFactoryBuilder = DefaultEncoderFactory.Builder(context)
        if (plan.video.bitrateBps > 0) {
            encoderFactoryBuilder.setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(plan.video.bitrateBps.coerceIn(500_000, 60_000_000))
                    .build()
            )
        }

        onProgress(0.05f, "Đang khởi tạo bộ xuất Media3...")
        val parentContext = coroutineContext
        return@withContext runCatching {
            suspendCancellableCoroutine<String> { cont ->
                var progressJob: Job? = null
                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(targetVideoMime)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactoryBuilder.build())
                    .addListener(
                        object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                progressJob?.cancel()
                                activeTransformer = null
                                cleanupTempResources()
                                onProgress(1f, "Hoàn tất xuất video.")
                                if (cont.isActive) cont.resume(outFile.absolutePath)
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException,
                            ) {
                                progressJob?.cancel()
                                activeTransformer = null
                                cleanupTempResources()
                                if (cont.isActive) {
                                    cont.resumeWith(
                                        Result.failure(
                                            VideoEditException(
                                                EditStatus.CODEC_ERROR,
                                                exportException.message ?: "Lỗi Media3 Transformer.",
                                                exportException,
                                            )
                                        )
                                    )
                                }
                            }
                        }
                    )
                    .build()
                activeTransformer = transformer
                cont.invokeOnCancellation {
                    cancelled.set(true)
                    progressJob?.cancel()
                    runCatching { transformer.cancel() }
                    activeTransformer = null
                    cleanupTempResources()
                }
                transformer.start(composition, outFile.absolutePath)

                val progressHolder = ProgressHolder()
                progressJob = CoroutineScope(parentContext).launch {
                    var lastPct = -1
                    var lastFrac = 0.05f
                    var lastChangeAtMs = System.currentTimeMillis()
                    while (cont.isActive) {
                        delay(PROGRESS_POLL_INTERVAL_MS)
                        if (!cont.isActive) break
                        val progressState = runCatching { transformer.getProgress(progressHolder) }
                            .getOrDefault(Transformer.PROGRESS_STATE_UNAVAILABLE)
                        val now = System.currentTimeMillis()
                        when (progressState) {
                            Transformer.PROGRESS_STATE_AVAILABLE -> {
                                val pct = progressHolder.progress.coerceIn(0, 100)
                                if (pct > lastPct) {
                                    lastPct = pct
                                    lastChangeAtMs = now
                                }
                                lastFrac = (0.05f + (pct / 100f) * 0.93f).coerceIn(0.05f, 0.98f)
                                onProgress(lastFrac, "Đang xuất video qua Media3 ($pct%)...")
                            }
                            Transformer.PROGRESS_STATE_WAITING_FOR_AVAILABILITY -> {
                                onProgress(lastFrac, "Đang chuẩn bị luồng video/âm thanh (Media3)...")
                            }
                            Transformer.PROGRESS_STATE_NOT_STARTED -> break
                        }
                        if (now - lastChangeAtMs > STALL_TIMEOUT_MS) {
                            runCatching { transformer.cancel() }
                            activeTransformer = null
                            cleanupTempResources()
                            if (cont.isActive) {
                                cont.resumeWith(
                                    Result.failure(
                                        VideoEditException(
                                            EditStatus.CODEC_ERROR,
                                            "Media3 Transformer dừng không tiến triển quá ${STALL_TIMEOUT_MS / 1000}s.",
                                        )
                                    )
                                )
                            }
                            break
                        }
                    }
                }
            }
        }.also {
            if (it.isFailure) cleanupTempResources()
        }.map { path ->
            TimelineVideoResult(
                outputMp4Path = path,
                durationMs = expectedVideoUs / 1_000L,
                backendLabel = "media3_fallback",
            )
        }
    }

    private companion object {
        const val PROGRESS_POLL_INTERVAL_MS = 250L
        const val STALL_TIMEOUT_MS = 60_000L
    }

    override suspend fun mixDub(
        plan: EditPlan,
        outputWavPath: String,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineAudioResult> = Result.failure(
        VideoEditException(EditStatus.UNSUPPORTED, "Media3 fallback chưa hỗ trợ mixDub.")
    )

    override suspend fun extractThumbStrip(
        sourceId: String,
        uriString: String,
        timesUs: LongArray,
        maxWidthPx: Int,
        outDir: String,
    ): Result<ThumbStripResult> = Result.failure(
        VideoEditException(EditStatus.UNSUPPORTED, "Media3 fallback chưa hỗ trợ extractThumbStrip.")
    )

    override fun cancel() {
        cancelled.set(true)
        activeTransformer?.cancel()
        activeTransformer = null
    }
}
