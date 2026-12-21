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

import android.media.MediaMetadataRetriever
import com.nexo.transvideo.core.common.AnimationEval
import com.nexo.transvideo.core.media.MediaPcmDecoder
import com.nexo.transvideo.core.media.edit.Media3EffectFactory.toModelFloatKeyframes
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Fallback video edit engine backed by Media3 Transformer & `media3-effect`.
 * Applies clip trimming, speed/pitch, volume & fades, keyframed gain envelopes, freeze-frame holds,
 * crop, rotate/flip, all color presets and adjustments, canvas aspect/fit, time-gated animated
 * overlays/subtitles, background music tracks, and standalone timeline audio rendering.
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
    ): Result<TimelineAudioResult> = withContext(dispatchers.io) {
        cancelled.set(false)
        if (plan.clips.isEmpty()) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.INVALID_PLAN, "EditPlan không có clip nào.")
            )
        }
        val outPath = plan.audio.outputWavPath
        if (outPath.isBlank()) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.INVALID_PLAN, "Thiếu đường dẫn xuất WAV.")
            )
        }
        val outFile = File(outPath)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val targetRate = plan.audio.sampleRate.coerceIn(16_000, 48_000)
        val channels = 2
        val sourceMap = plan.sources.associateBy { it.id }

        return@withContext runCatching {
            val clipCount = plan.clips.size.coerceAtLeast(1)
            val offsetsUs = LongArray(plan.clips.size)
            var tlCursorUs = 0L
            for (i in plan.clips.indices) {
                if (i > 0) {
                    val overlap = transitionOverlapUs(plan.clips, i)
                    tlCursorUs = (tlCursorUs - overlap).coerceAtLeast(offsetsUs[i - 1])
                }
                offsetsUs[i] = tlCursorUs
                tlCursorUs += clipExpectedDurUs(plan.clips[i])
            }
            val totalTimelineUs = (offsetsUs.last() + clipExpectedDurUs(plan.clips.last())).coerceAtLeast(1_000L)
            val totalFrames = ((totalTimelineUs * targetRate) / 1_000_000L)
                .coerceIn(1L, targetRate * 3_600L)
                .toInt()
            val mixed = FloatArray(totalFrames * channels)

            for ((idx, clip) in plan.clips.withIndex()) {
                if (cancelled.get()) {
                    throw VideoEditException(EditStatus.CANCELLED, "Đã hủy xuất âm thanh.")
                }
                val isFreezeHold = clip.freezeAtSrcUs != null && clip.freezeHoldUs > 0L
                val expectedClipUs = clipExpectedDurUs(clip)
                val targetFrames = ((expectedClipUs * targetRate) / 1_000_000L)
                    .coerceIn(1L, targetRate * 1_800L)
                    .toInt()
                val clipBuf = FloatArray(targetFrames * channels)

                if (!isFreezeHold && !clip.muted && (clip.volume > 0.001f || clip.volumeKeyframes.isNotEmpty())) {
                    val src = sourceMap[clip.sourceId]
                        ?: throw VideoEditException(EditStatus.INVALID_PLAN, "Thiếu nguồn media cho clip ${clip.id}: ${clip.sourceId}")
                    if (!src.mimeType.startsWith("image/", ignoreCase = true) && src.uriString.isNotBlank()) {
                        val decoded = runCatching {
                            MediaPcmDecoder.decodeRangeToStereoPcm(
                                context = context,
                                uriString = src.uriString,
                                startMs = (clip.srcStartUs / 1_000L).coerceAtLeast(0L),
                                endMs = (clip.srcEndUs / 1_000L).coerceAtLeast(clip.srcStartUs / 1_000L + 100L),
                                targetSampleRate = targetRate,
                                allowSilentNoAudioTrack = true,
                            )
                        }.getOrElse { err ->
                            throw VideoEditException(
                                EditStatus.IO_ERROR,
                                "Lỗi giải mã âm thanh clip ${clip.id}: ${err.message ?: "không rõ"}",
                                err,
                            )
                        }

                        val srcFrames = decoded.size / channels
                        if (srcFrames > 0) {
                            if (clip.reversed) {
                                for (f in 0 until srcFrames / 2) {
                                    val rev = srcFrames - 1 - f
                                    val lTmp = decoded[f * 2]
                                    val rTmp = decoded[f * 2 + 1]
                                    decoded[f * 2] = decoded[rev * 2]
                                    decoded[f * 2 + 1] = decoded[rev * 2 + 1]
                                    decoded[rev * 2] = lTmp
                                    decoded[rev * 2 + 1] = rTmp
                                }
                            }
                            val kfs = clip.volumeKeyframes.toModelFloatKeyframes()
                            val fadeInFrames = ((clip.fadeInUs * targetRate) / 1_000_000L).toInt().coerceIn(0, targetFrames)
                            val fadeOutFrames = ((clip.fadeOutUs * targetRate) / 1_000_000L).toInt().coerceIn(0, targetFrames)
                            val step = srcFrames.toDouble() / targetFrames.toDouble()
                            for (f in 0 until targetFrames) {
                                val pos = f * step
                                val i0 = pos.toInt().coerceIn(0, srcFrames - 1)
                                val i1 = (i0 + 1).coerceAtMost(srcFrames - 1)
                                val frac = (pos - i0).toFloat()
                                val l = decoded[i0 * 2] + (decoded[i1 * 2] - decoded[i0 * 2]) * frac
                                val r = decoded[i0 * 2 + 1] + (decoded[i1 * 2 + 1] - decoded[i0 * 2 + 1]) * frac
                                var gain = if (kfs.isNotEmpty()) {
                                    AnimationEval.evalFloat(clip.volume, kfs, (f.toLong() * 1_000L) / targetRate).coerceIn(0f, 2f)
                                } else {
                                    clip.volume.coerceIn(0f, 2f)
                                }
                                if (fadeInFrames > 0 && f < fadeInFrames) {
                                    gain *= f.toFloat() / fadeInFrames.toFloat()
                                }
                                val rem = targetFrames - 1 - f
                                if (fadeOutFrames > 0 && rem < fadeOutFrames) {
                                    gain *= rem.toFloat() / fadeOutFrames.toFloat()
                                }
                                clipBuf[f * 2] = (l * gain).coerceIn(-1f, 1f)
                                clipBuf[f * 2 + 1] = (r * gain).coerceIn(-1f, 1f)
                            }
                        }
                    }
                }
                val startFrame = ((offsetsUs[idx] * targetRate) / 1_000_000L).toInt().coerceIn(0, totalFrames)
                val overlapInUs = transitionOverlapUs(plan.clips, idx)
                val overlapOutUs = if (idx + 1 < plan.clips.size) transitionOverlapUs(plan.clips, idx + 1) else 0L
                val overlapInFrames = ((overlapInUs * targetRate) / 1_000_000L).toInt().coerceIn(0, targetFrames)
                val overlapOutFrames = ((overlapOutUs * targetRate) / 1_000_000L).toInt().coerceIn(0, targetFrames)
                val writable = minOf(targetFrames, totalFrames - startFrame)
                for (f in 0 until writable) {
                    var xfadeGain = 1f
                    if (overlapInFrames > 0 && f < overlapInFrames) {
                        val p = (f + 0.5) / overlapInFrames.toDouble()
                        xfadeGain *= sin(p * (PI * 0.5)).toFloat()
                    }
                    if (overlapOutFrames > 0 && f >= targetFrames - overlapOutFrames) {
                        val rem = (targetFrames - 1) - f
                        val p = (rem + 0.5) / overlapOutFrames.toDouble()
                        xfadeGain *= sin(p * (PI * 0.5)).toFloat()
                    }
                    val dst = (startFrame + f) * channels
                    mixed[dst] = (mixed[dst] + clipBuf[f * 2] * xfadeGain).coerceIn(-1f, 1f)
                    mixed[dst + 1] = (mixed[dst + 1] + clipBuf[f * 2 + 1] * xfadeGain).coerceIn(-1f, 1f)
                }
                onProgress(((idx + 1).toFloat() / clipCount.toFloat()) * 0.75f, "audio_clips")
            }

            if (plan.musicTracks.isNotEmpty() && totalFrames > 0) {
                val totalUs = (totalFrames.toLong() * 1_000_000L) / targetRate
                val tmpMusic = File(outFile.parentFile ?: context.cacheDir, "m3_aud_mix_${System.nanoTime()}.wav")
                try {
                    val mixedMusic = Media3MusicTrackMixer.renderMusicTracksToWav(
                        context = context,
                        tracks = plan.musicTracks,
                        totalDurationUs = totalUs,
                        outWavFile = tmpMusic,
                    )
                    if (mixedMusic != null && mixedMusic.exists()) {
                        val musicPcm = MediaPcmDecoder.decodeToStereoPcm(
                            context = context,
                            uriString = mixedMusic.absolutePath,
                            targetSampleRate = targetRate,
                            maxDurationMs = (totalUs / 1_000L).coerceAtLeast(100L),
                        )
                        val mFrames = minOf(totalFrames, musicPcm.size / channels)
                        for (f in 0 until mFrames) {
                            mixed[f * 2] = (mixed[f * 2] + musicPcm[f * 2]).coerceIn(-1f, 1f)
                            mixed[f * 2 + 1] = (mixed[f * 2 + 1] + musicPcm[f * 2 + 1]).coerceIn(-1f, 1f)
                        }
                    }
                } finally {
                    runCatching { if (tmpMusic.exists()) tmpMusic.delete() }
                }
            }

            val dataBytes = totalFrames.toLong() * channels * 2L
            BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                WavFileUtil.writeStereoWavHeader(bos, targetRate, dataBytes)
                val chunkFrames = 2048
                val bb = ByteBuffer.allocate(chunkFrames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
                var fIdx = 0
                while (fIdx < totalFrames) {
                    bb.clear()
                    val batch = minOf(chunkFrames, totalFrames - fIdx)
                    for (b in 0 until batch) {
                        val base = (fIdx + b) * channels
                        bb.putShort((mixed[base].coerceIn(-1f, 1f) * 32_767f).roundToInt().toShort())
                        bb.putShort((mixed[base + 1].coerceIn(-1f, 1f) * 32_767f).roundToInt().toShort())
                    }
                    bos.write(bb.array(), 0, batch * channels * 2)
                    fIdx += batch
                }
            }
            onProgress(1f, "done")
            TimelineAudioResult(
                outputWavPath = outFile.absolutePath,
                durationMs = (totalFrames.toLong() * 1_000L) / targetRate,
                sampleRate = targetRate,
                channels = channels,
                backendLabel = "media3_fallback",
            )
        }
    }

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
        val createdTempFiles = mutableListOf<File>()
        val createdBitmaps = mutableListOf<Bitmap>()
        var tempMusicWavFile: File? = null

        fun cleanupTempResources() {
            createdBitmaps.forEach { bmp ->
                runCatching { if (!bmp.isRecycled) bmp.recycle() }
            }
            createdBitmaps.clear()
            createdTempFiles.forEach { f -> runCatching { if (f.exists()) f.delete() } }
            createdTempFiles.clear()
            tempMusicWavFile?.let { f -> runCatching { if (f.exists()) f.delete() } }
            tempMusicWavFile = null
        }

        val useDynamicShader = Media3EffectFactory.planUsesDynamicShader(plan)
        val videoItems = try {
            plan.clips.map { clip ->
                val src = sourceMap[clip.sourceId]
                    ?: throw VideoEditException(EditStatus.INVALID_PLAN, "Thiếu nguồn media: ${clip.sourceId}")
                val isFreezeHold = clip.freezeAtSrcUs != null && clip.freezeHoldUs > 0L
                val clipVideoEffects = Media3EffectFactory.buildClipVideoEffects(
                    clip = clip,
                    skipVisualsForUnifiedShader = useDynamicShader,
                )

                if (src.mimeType.startsWith("image/", ignoreCase = true)) {
                    val imgDurUs = clipExpectedDurUs(clip).coerceAtLeast(100_000L)
                    val mediaItem = MediaItem.Builder()
                        .setUri(Uri.parse(src.uriString))
                        .setMimeType(src.mimeType)
                        .setImageDurationMs((imgDurUs / 1_000L).coerceAtLeast(100L))
                        .build()
                    val builder = EditedMediaItem.Builder(mediaItem)
                        .setDurationUs(imgDurUs)
                        .setFrameRate(plan.video.fps.coerceIn(12, 60))
                        .setRemoveAudio(true)
                    if (clipVideoEffects.isNotEmpty()) {
                        builder.setEffects(Effects(emptyList(), clipVideoEffects))
                    }
                    return@map builder.build()
                }

                if (isFreezeHold) {
                    val freezePng = File(outFile.parentFile ?: context.cacheDir, "m3_freeze_${clip.id}_${System.nanoTime()}.png")
                    val extracted = withContext(dispatchers.io) {
                        val mmr = MediaMetadataRetriever()
                        try {
                            val parsed = Uri.parse(src.uriString)
                            if (parsed.scheme.isNullOrEmpty()) {
                                mmr.setDataSource(src.uriString)
                            } else {
                                mmr.setDataSource(context, parsed)
                            }
                            val bmp = mmr.getFrameAtTime(clip.freezeAtSrcUs!!, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                ?: mmr.getFrameAtTime(clip.freezeAtSrcUs)
                            if (bmp != null) {
                                FileOutputStream(freezePng).use { fos ->
                                    bmp.compress(Bitmap.CompressFormat.PNG, 95, fos)
                                }
                                bmp.recycle()
                                true
                            } else {
                                false
                            }
                        } catch (_: Throwable) {
                            false
                        } finally {
                            runCatching { mmr.release() }
                        }
                    }
                    if (extracted && freezePng.exists()) {
                        createdTempFiles += freezePng
                        val builder = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(freezePng)))
                            .setDurationUs(clip.freezeHoldUs.coerceAtLeast(100_000L))
                            .setFrameRate(plan.video.fps.coerceIn(12, 60))
                            .setRemoveAudio(true)
                        if (clipVideoEffects.isNotEmpty()) {
                            builder.setEffects(Effects(emptyList(), clipVideoEffects))
                        }
                        return@map builder.build()
                    }
                }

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
            cleanupTempResources()
            return@withContext Result.failure(t)
        }

        val expectedVideoUs = if (plan.expectedDurationUs > 0L) {
            plan.expectedDurationUs
        } else {
            var cursor = 0L
            for (i in plan.clips.indices) {
                if (i > 0) {
                    cursor = (cursor - transitionOverlapUs(plan.clips, i)).coerceAtLeast(0L)
                }
                cursor += clipExpectedDurUs(plan.clips[i])
            }
            cursor
        }
        val expectedVideoMs = (expectedVideoUs / 1_000L).coerceAtLeast(0L)

        onProgress(0.03f, "Đang chuẩn bị hiệu ứng & nhạc nền (Media3)...")

        if (plan.musicTracks.isNotEmpty()) {
            val mixedMusic = try {
                withContext(dispatchers.io) {
                    val tmpMusic = File(outFile.parentFile ?: context.cacheDir, "media3_music_${System.nanoTime()}.wav")
                    Media3MusicTrackMixer.renderMusicTracksToWav(
                        context = context,
                        tracks = plan.musicTracks,
                        totalDurationUs = expectedVideoUs,
                        outWavFile = tmpMusic,
                    )
                }
            } catch (t: Throwable) {
                cleanupTempResources()
                return@withContext Result.failure(t)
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

        if (plan.video.container.equals("MOV", ignoreCase = true)) {
            onProgress(0.05f, "Media3 xuất định dạng tương thích MP4...")
        } else {
            onProgress(0.05f, "Đang khởi tạo bộ xuất Media3...")
        }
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

    private fun clipExpectedDurUs(clip: EditPlanClip): Long =
        if (clip.freezeAtSrcUs != null && clip.freezeHoldUs > 0L) {
            clip.freezeHoldUs.coerceAtLeast(100_000L)
        } else {
            val srcDur = (clip.srcEndUs - clip.srcStartUs).coerceAtLeast(1_000L)
            (srcDur / Media3EffectFactory.resolveEffectiveSpeed(clip).toDouble()).toLong().coerceAtLeast(1_000L)
        }

    private fun transitionOverlapUs(clips: List<EditPlanClip>, index: Int): Long {
        if (index <= 0 || index >= clips.size) return 0L
        val tr = clips[index].transitionIn ?: return 0L
        if (tr.kind.equals("NONE", ignoreCase = true) || tr.durationUs < 100_000L) return 0L
        val prevDur = clipExpectedDurUs(clips[index - 1])
        val curDur = clipExpectedDurUs(clips[index])
        val maxAllow = minOf(prevDur / 2L, curDur / 2L, 2_000_000L)
        if (maxAllow < 100_000L) return 0L
        return tr.durationUs.coerceIn(100_000L, maxAllow)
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
