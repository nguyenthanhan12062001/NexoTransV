package com.nexo.transvideo.core.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * In-memory pre-decoded dub clip used for real-time ExoPlayer preview mixing
 * without exporting an MP4 file.
 */
data class LiveDubOverlayClip(
    val startMs: Long,
    val maxDurationMs: Long,
    val sampleRate: Int,
    val samplesMono: FloatArray,
    val volume: Float = 1.0f,
    val isVoiceDub: Boolean = true,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val volumeKeyframes: List<Pair<Long, Float>> = emptyList(),
) {
    val endMs: Long get() = startMs + maxDurationMs.coerceAtLeast(1L)

    fun evaluateGain(relMs: Long): Float {
        var gain = volume
        if (volumeKeyframes.isNotEmpty()) {
            val sorted = volumeKeyframes
            gain = when {
                relMs <= sorted.first().first -> sorted.first().second
                relMs >= sorted.last().first -> sorted.last().second
                else -> {
                    var res = sorted.last().second
                    for (i in 0 until sorted.lastIndex) {
                        val (t0, v0) = sorted[i]
                        val (t1, v1) = sorted[i + 1]
                        if (relMs in t0..t1) {
                            val span = (t1 - t0).coerceAtLeast(1L).toFloat()
                            val frac = ((relMs - t0).toFloat() / span).coerceIn(0f, 1f)
                            res = v0 + (v1 - v0) * frac
                            break
                        }
                    }
                    res
                }
            }
        }
        if (fadeInMs > 0L && relMs < fadeInMs) {
            gain *= (relMs.toFloat() / fadeInMs.toFloat()).coerceIn(0f, 1f)
        }
        val dur = maxDurationMs.coerceAtLeast(1L)
        if (fadeOutMs > 0L && relMs > dur - fadeOutMs) {
            val rem = (dur - relMs).coerceAtLeast(0L)
            gain *= (rem.toFloat() / fadeOutMs.toFloat()).coerceIn(0f, 1f)
        }
        return gain.coerceIn(0f, 2f)
    }

    companion object {
        fun fromWavFile(
            wavPath: String,
            startMs: Long,
            maxDurationMs: Long,
            volume: Float = 1.0f,
            isVoiceDub: Boolean = true,
            fadeInMs: Long = 0L,
            fadeOutMs: Long = 0L,
            volumeKeyframes: List<Pair<Long, Float>> = emptyList(),
        ): LiveDubOverlayClip? {
            val file = File(wavPath)
            if (!file.exists() || file.length() <= 44L) return null
            val info = runCatching { WavFileUtil.readHeader(file) }.getOrNull() ?: return null
            if (info.bitsPerSample != 16 || info.dataBytes <= 0L) return null
            val bytes = ByteArray(info.dataBytes.toInt().coerceAtMost(8 * 1024 * 1024))
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(info.dataOffsetBytes)
                raf.readFully(bytes)
            }
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val ch = info.channels.coerceAtLeast(1)
            val totalFrames = bytes.size / (2 * ch)
            val mono = FloatArray(totalFrames) {
                var sum = 0f
                for (c in 0 until ch) sum += bb.short.toFloat() / 32768f
                sum / ch.toFloat()
            }
            return LiveDubOverlayClip(
                startMs = startMs,
                maxDurationMs = maxDurationMs.coerceAtLeast(1L),
                sampleRate = info.sampleRate,
                samplesMono = mono,
                volume = volume,
                isVoiceDub = isVoiceDub,
                fadeInMs = fadeInMs.coerceAtLeast(0L),
                fadeOutMs = fadeOutMs.coerceAtLeast(0L),
                volumeKeyframes = volumeKeyframes.sortedBy { it.first },
            )
        }

        /**
         * Decodes any supported audio URI (local WAV/MP3/M4A or content://) for live preview mixing.
         */
        fun fromAudioUri(
            context: Context,
            uriString: String,
            startMs: Long,
            maxDurationMs: Long,
            volume: Float = 1.0f,
            isVoiceDub: Boolean = false,
            fadeInMs: Long = 0L,
            fadeOutMs: Long = 0L,
            volumeKeyframes: List<Pair<Long, Float>> = emptyList(),
        ): LiveDubOverlayClip? {
            if (uriString.isBlank()) return null
            val localPath = if (uriString.startsWith("file://")) Uri.parse(uriString).path else uriString
            if (!localPath.isNullOrBlank() && localPath.endsWith(".wav", ignoreCase = true) && File(localPath).exists()) {
                return fromWavFile(
                    wavPath = localPath,
                    startMs = startMs,
                    maxDurationMs = maxDurationMs,
                    volume = volume,
                    isVoiceDub = isVoiceDub,
                    fadeInMs = fadeInMs,
                    fadeOutMs = fadeOutMs,
                    volumeKeyframes = volumeKeyframes,
                )
            }
            val safeDur = maxDurationMs.coerceIn(100L, 180_000L)
            val mono = runCatching {
                MediaPcmDecoder.decodeTo16kMonoSamples(context, uriString, maxDurationMs = safeDur)
            }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
            return LiveDubOverlayClip(
                startMs = startMs,
                maxDurationMs = safeDur,
                sampleRate = PcmAudioResampler.TARGET_ASR_SAMPLE_RATE,
                samplesMono = mono,
                volume = volume,
                isVoiceDub = isVoiceDub,
                fadeInMs = fadeInMs.coerceAtLeast(0L),
                fadeOutMs = fadeOutMs.coerceAtLeast(0L),
                volumeKeyframes = volumeKeyframes.sortedBy { it.first },
            )
        }
    }
}

/**
 * Real-time Media3 [AudioProcessor] that overlays synthesized dubbing clips on top of
 * ExoPlayer playback, allowing users to preview edits immediately before MP4 export.
 */
@OptIn(UnstableApi::class)
class LiveDubOverlayAudioProcessor(
    private val currentPlaybackMsProvider: () -> Long,
) : BaseAudioProcessor() {

    private val clipsRef = AtomicReference<List<LiveDubOverlayClip>>(emptyList())

    @Volatile
    var enabled: Boolean = false

    @Volatile
    var originalVolume: Float = 0.25f

    @Volatile
    var autoDucking: Boolean = true

    fun updateClips(clips: List<LiveDubOverlayClip>) {
        clipsRef.set(clips.sortedBy { it.startMs })
    }

    fun clearClips() {
        clipsRef.set(emptyList())
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount in 1..2) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val outBuf = replaceOutputBuffer(remaining).order(ByteOrder.LITTLE_ENDIAN)
        val inBuf = inputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.position(inputBuffer.limit())

        val clips = clipsRef.get()
        if (!enabled || clips.isEmpty()) {
            outBuf.put(inBuf)
            outBuf.flip()
            return
        }

        val ch = inputAudioFormat.channelCount.coerceIn(1, 2)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)
        val frames = remaining / (2 * ch)
        val basePosMs = currentPlaybackMsProvider().coerceAtLeast(0L)

        for (f in 0 until frames) {
            val posMs = basePosMs + (f.toLong() * 1_000L) / sampleRate
            var overlaySample = 0f
            var hasActiveDub = false
            for (clip in clips) {
                if (posMs in clip.startMs until clip.endMs && clip.samplesMono.isNotEmpty()) {
                    val relMs = (posMs - clip.startMs).toDouble()
                    val srcIdx = ((relMs * clip.sampleRate.toDouble()) / 1_000.0).toInt()
                    if (srcIdx in clip.samplesMono.indices) {
                        val gain = clip.evaluateGain(posMs - clip.startMs)
                        overlaySample += clip.samplesMono[srcIdx] * gain
                        if (clip.isVoiceDub) hasActiveDub = true
                    }
                }
            }
            val origGain = if (hasActiveDub && autoDucking) {
                originalVolume * 0.25f
            } else {
                originalVolume
            }
            for (c in 0 until ch) {
                val orig = inBuf.short.toFloat() / 32768f
                val raw = orig * origGain + overlaySample
                val soft = if (abs(raw) > 0.85f) {
                    val sign = if (raw >= 0f) 1f else -1f
                    sign * (0.85f + 0.13f * tanh(((abs(raw) - 0.85f) / 0.13f).toDouble()).toFloat())
                } else {
                    raw
                }
                outBuf.putShort((soft.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
            }
        }
        outBuf.flip()
    }
}
