package com.nexo.transvideo.core.media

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
import kotlin.math.roundToInt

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
) {
    val endMs: Long get() = startMs + maxDurationMs.coerceAtLeast(1L)

    companion object {
        fun fromWavFile(
            wavPath: String,
            startMs: Long,
            maxDurationMs: Long,
            volume: Float = 1.0f,
            isVoiceDub: Boolean = true,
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
                        overlaySample += clip.samplesMono[srcIdx] * clip.volume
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
                val mixed = (orig * origGain + overlaySample).coerceIn(-1f, 1f)
                outBuf.putShort((mixed * 32767f).roundToInt().toShort())
            }
        }
        outBuf.flip()
    }
}
