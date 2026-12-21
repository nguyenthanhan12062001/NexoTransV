package com.nexo.transvideo.core.media.edit

import android.content.Context
import com.nexo.transvideo.core.common.AnimationEval
import com.nexo.transvideo.core.media.MediaPcmDecoder
import com.nexo.transvideo.core.media.WavFileUtil
import com.nexo.transvideo.core.media.edit.Media3EffectFactory.toModelFloatKeyframes
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Renders [EditPlan.musicTracks] into a silence-aligned 48 kHz stereo PCM16 WAV file
 * respecting each track's timeline [EditPlanMusicTrack.startUs], [EditPlanMusicTrack.durationUs],
 * [EditPlanMusicTrack.volume], [EditPlanMusicTrack.fadeInUs], and [EditPlanMusicTrack.fadeOutUs].
 *
 * Used by [Media3VideoEditEngine] as a parallel audio [androidx.media3.transformer.EditedMediaItemSequence]
 * so background music tracks align accurately on the Media3 fallback export path.
 */
internal object Media3MusicTrackMixer {

    const val TARGET_SAMPLE_RATE = 48_000
    const val CHANNELS = 2

    fun renderMusicTracksToWav(
        context: Context,
        tracks: List<EditPlanMusicTrack>,
        totalDurationUs: Long,
        outWavFile: File,
    ): File? {
        if (tracks.isEmpty() || totalDurationUs <= 0L) return null
        val totalFrames = ((totalDurationUs.coerceAtLeast(1_000L) * TARGET_SAMPLE_RATE) / 1_000_000L)
            .coerceIn(1L, TARGET_SAMPLE_RATE * 1_800L) // cap 30 min safety
            .toInt()
        val mixBuffer = FloatArray(totalFrames * CHANNELS)
        var mixedAny = false

        for (track in tracks) {
            if (track.uriString.isBlank() || track.volume <= 0.001f) continue
            val startFrame = ((track.startUs.coerceAtLeast(0L) * TARGET_SAMPLE_RATE) / 1_000_000L)
                .toInt()
                .coerceIn(0, totalFrames)
            if (startFrame >= totalFrames) continue

            val trimOffsetMs = (track.trimOffsetUs / 1_000L).coerceAtLeast(0L)
            val requestedDurMs = if (track.durationUs > 0L) {
                trimOffsetMs + (track.durationUs / 1_000L).coerceAtLeast(100L)
            } else {
                trimOffsetMs + ((totalDurationUs - track.startUs).coerceAtLeast(1_000L) / 1_000L)
            }
            val decodedFull = runCatching {
                MediaPcmDecoder.decodeToStereoPcm(
                    context = context,
                    uriString = track.uriString,
                    targetSampleRate = TARGET_SAMPLE_RATE,
                    maxDurationMs = requestedDurMs,
                )
            }.getOrElse { err ->
                throw VideoEditException(
                    EditStatus.IO_ERROR,
                    "Lỗi giải mã nhạc nền ${track.id}: ${err.message ?: "không rõ"}",
                    err,
                )
            }
            val trimFrames = ((trimOffsetMs * TARGET_SAMPLE_RATE) / 1_000L).toInt().coerceAtLeast(0)
            val decoded = if (trimFrames > 0 && trimFrames * CHANNELS < decodedFull.size) {
                decodedFull.copyOfRange(trimFrames * CHANNELS, decodedFull.size)
            } else if (trimFrames > 0) {
                continue
            } else {
                decodedFull
            }
            AudioFxUtil.applyInPlace(decoded, TARGET_SAMPLE_RATE, track.audioEffect)
            val srcFrames = decoded.size / CHANNELS
            if (srcFrames <= 0) continue

            val maxUsableFrames = minOf(
                srcFrames,
                if (track.durationUs > 0L) {
                    ((track.durationUs * TARGET_SAMPLE_RATE) / 1_000_000L).toInt().coerceAtLeast(1)
                } else {
                    totalFrames - startFrame
                },
                totalFrames - startFrame,
            )
            if (maxUsableFrames <= 0) continue

            val fadeInFrames = ((track.fadeInUs.coerceAtLeast(0L) * TARGET_SAMPLE_RATE) / 1_000_000L)
                .toInt()
                .coerceIn(0, maxUsableFrames)
            val fadeOutFrames = ((track.fadeOutUs.coerceAtLeast(0L) * TARGET_SAMPLE_RATE) / 1_000_000L)
                .toInt()
                .coerceIn(0, maxUsableFrames)
            val baseVol = track.volume.coerceIn(0f, 2f)
            val volKeyframes = track.volumeKeyframes.toModelFloatKeyframes()

            for (i in 0 until maxUsableFrames) {
                var gain = if (volKeyframes.isNotEmpty()) {
                    AnimationEval.evalFloat(baseVol, volKeyframes, (i.toLong() * 1_000L) / TARGET_SAMPLE_RATE).coerceIn(0f, 2f)
                } else {
                    baseVol
                }
                if (fadeInFrames > 0 && i < fadeInFrames) {
                    gain *= i.toFloat() / fadeInFrames.toFloat()
                }
                val rem = maxUsableFrames - i
                if (fadeOutFrames > 0 && rem < fadeOutFrames) {
                    gain *= rem.toFloat() / fadeOutFrames.toFloat()
                }
                val dstIdx = (startFrame + i) * CHANNELS
                val srcIdx = i * CHANNELS
                mixBuffer[dstIdx] += decoded[srcIdx] * gain
                mixBuffer[dstIdx + 1] += decoded[srcIdx + 1] * gain
            }
            mixedAny = true
        }

        if (!mixedAny) return null
        outWavFile.parentFile?.mkdirs()
        if (outWavFile.exists()) outWavFile.delete()
        val dataBytes = totalFrames.toLong() * CHANNELS * 2L
        BufferedOutputStream(FileOutputStream(outWavFile)).use { bos ->
            WavFileUtil.writeStereoWavHeader(bos, TARGET_SAMPLE_RATE, dataBytes)
            val chunkFrames = 2048
            val bb = ByteBuffer.allocate(chunkFrames * CHANNELS * 2).order(ByteOrder.LITTLE_ENDIAN)
            var frameIdx = 0
            while (frameIdx < totalFrames) {
                bb.clear()
                val batch = minOf(chunkFrames, totalFrames - frameIdx)
                for (b in 0 until batch) {
                    val base = (frameIdx + b) * CHANNELS
                    val l = (mixBuffer[base].coerceIn(-1f, 1f) * 32_767f).roundToInt().toShort()
                    val r = (mixBuffer[base + 1].coerceIn(-1f, 1f) * 32_767f).roundToInt().toShort()
                    bb.putShort(l)
                    bb.putShort(r)
                }
                bos.write(bb.array(), 0, batch * CHANNELS * 2)
                frameIdx += batch
            }
        }
        return outWavFile
    }
}
