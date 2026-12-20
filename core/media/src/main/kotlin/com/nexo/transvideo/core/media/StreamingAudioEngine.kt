package com.nexo.transvideo.core.media

import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

data class WavHeaderInfo(
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val dataOffsetBytes: Long,
    val dataBytes: Long,
) {
    val totalFrames: Long
        get() {
            val bytesPerFrame = (channels * (bitsPerSample / 8)).coerceAtLeast(1)
            return dataBytes / bytesPerFrame
        }

    val durationMs: Long
        get() = if (sampleRate > 0) (totalFrames * 1000L) / sampleRate else 0L
}

object WavFileUtil {

    fun readHeader(file: File): WavHeaderInfo {
        RandomAccessFile(file, "r").use { raf ->
            val riff = ByteArray(12)
            raf.readFully(riff)
            val bb = ByteBuffer.wrap(riff).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { bb.get(it) }.toString(Charsets.US_ASCII)
            require(magic == "RIFF") { "Not a RIFF WAV file: ${file.name}" }
            bb.int // chunk size
            val wave = ByteArray(4).also { bb.get(it) }.toString(Charsets.US_ASCII)
            require(wave == "WAVE") { "Not a WAVE file: ${file.name}" }

            var sampleRate = 22050
            var channels = 1
            var bitsPerSample = 16
            var dataOffset = 44L
            var dataSize = 0L

            while (raf.filePointer + 8 <= raf.length()) {
                val chunkHdr = ByteArray(8)
                raf.readFully(chunkHdr)
                val chBb = ByteBuffer.wrap(chunkHdr).order(ByteOrder.LITTLE_ENDIAN)
                val id = ByteArray(4).also { chBb.get(it) }.toString(Charsets.US_ASCII)
                val size = chBb.int.toLong() and 0xFFFFFFFFL
                if (id == "fmt ") {
                    val fmt = ByteArray(minOf(size.toInt(), 32))
                    raf.readFully(fmt)
                    val fmtBb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    fmtBb.short // audio format
                    channels = fmtBb.short.toInt() and 0xFFFF
                    sampleRate = fmtBb.int
                    fmtBb.int // byte rate
                    fmtBb.short // block align
                    bitsPerSample = fmtBb.short.toInt() and 0xFFFF
                    if (size > fmt.size) {
                        raf.seek(raf.filePointer + (size - fmt.size))
                    }
                } else if (id == "data") {
                    dataOffset = raf.filePointer
                    dataSize = minOf(size, raf.length() - dataOffset)
                    break
                } else {
                    raf.seek(raf.filePointer + size)
                }
            }
            return WavHeaderInfo(sampleRate, channels, bitsPerSample, dataOffset, dataSize)
        }
    }

    fun writeMonoWavHeader(bos: BufferedOutputStream, sampleRate: Int, dataBytes: Long) =
        writeWavHeader(bos, sampleRate, channels = 1, dataBytes = dataBytes)

    fun writeStereoWavHeader(bos: BufferedOutputStream, sampleRate: Int, dataBytes: Long) =
        writeWavHeader(bos, sampleRate, channels = 2, dataBytes = dataBytes)

    fun writeWavHeader(bos: BufferedOutputStream, sampleRate: Int, channels: Int, dataBytes: Long) {
        val ch = channels.coerceIn(1, 2)
        val blockAlign = ch * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + dataBytes).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(ch.toShort())
            putInt(sampleRate)
            putInt(sampleRate * blockAlign)
            putShort(blockAlign.toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.toInt())
        }
        bos.write(header.array())
    }

    fun patchMonoWavHeader(file: File, sampleRate: Int, dataBytes: Long) =
        patchWavHeader(file, sampleRate, channels = 1, dataBytes = dataBytes)

    fun patchStereoWavHeader(file: File, sampleRate: Int, dataBytes: Long) =
        patchWavHeader(file, sampleRate, channels = 2, dataBytes = dataBytes)

    fun patchWavHeader(file: File, sampleRate: Int, channels: Int, dataBytes: Long) {
        val ch = channels.coerceIn(1, 2)
        val blockAlign = ch * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + dataBytes).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(ch.toShort())
            putInt(sampleRate)
            putInt(sampleRate * blockAlign)
            putShort(blockAlign.toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.toInt())
        }
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header.array())
        }
    }
}

/**
 * Pure streaming PCM audio time-stretcher powered by Media3 SonicAudioProcessor
 * (keeps pitch natural while adjusting speed for dubbing alignment) and streaming WAV mixer.
 */
object StreamingAudioEngine {

    @OptIn(UnstableApi::class)
    fun timeStretchMonoWav(inputWav: File, outputWav: File, speed: Float): File {
        val clamped = speed.coerceIn(0.5f, 1.8f)
        if (abs(clamped - 1.0f) < 0.02f) {
            if (inputWav.absolutePath != outputWav.absolutePath) {
                inputWav.copyTo(outputWav, overwrite = true)
            }
            return outputWav
        }

        val info = WavFileUtil.readHeader(inputWav)
        val sonic = SonicAudioProcessor().apply {
            setSpeed(clamped)
            setPitch(1.0f)
        }
        val inputFormat = AudioProcessor.AudioFormat(
            info.sampleRate,
            info.channels,
            androidx.media3.common.C.ENCODING_PCM_16BIT,
        )
        sonic.configure(inputFormat)
        sonic.flush(AudioProcessor.StreamMetadata.DEFAULT)

        outputWav.parentFile?.mkdirs()
        var totalWritten = 0L

        BufferedInputStream(FileInputStream(inputWav)).use { bis ->
            bis.skip(info.dataOffsetBytes)
            BufferedOutputStream(FileOutputStream(outputWav)).use { bos ->
                bos.write(ByteArray(44))
                val chunkBuf = ByteArray(8192)
                var remaining = info.dataBytes
                while (remaining > 0) {
                    val toRead = minOf(chunkBuf.size.toLong(), remaining).toInt()
                    val read = bis.read(chunkBuf, 0, toRead)
                    if (read <= 0) break
                    remaining -= read

                    val inBb = ByteBuffer.wrap(chunkBuf, 0, read).order(ByteOrder.LITTLE_ENDIAN)
                    sonic.queueInput(inBb)
                    totalWritten += drainSonicOutput(sonic, bos)
                }
                sonic.queueEndOfStream()
                totalWritten += drainSonicOutput(sonic, bos)
            }
        }
        sonic.reset()
        WavFileUtil.patchMonoWavHeader(outputWav, info.sampleRate, totalWritten)
        return outputWav
    }

    @OptIn(UnstableApi::class)
    private fun drainSonicOutput(sonic: SonicAudioProcessor, bos: BufferedOutputStream): Long {
        var bytesWritten = 0L
        while (true) {
            val out = sonic.output
            if (!out.hasRemaining()) break
            val bytes = ByteArray(out.remaining())
            out.get(bytes)
            bos.write(bytes)
            bytesWritten += bytes.size.toLong()
        }
        return bytesWritten
    }

    private const val DEFAULT_FADE_MS = 15L
    private const val TRUNCATED_FADE_OUT_MS = 25L
    private const val TARGET_CLIP_RMS = 0.16f // ~ -16 dBFS nominal speech loudness
    private const val MAX_CLIP_PEAK = 0.92f   // leave ~0.7 dB headroom before mixing

    internal fun computeLoudnessGain(samples: ShortArray): Float {
        if (samples.isEmpty()) return 1.0f
        var sumSq = 0.0
        var peak = 0f
        for (s in samples) {
            val v = s.toFloat() / 32768f
            val a = abs(v)
            if (a > peak) peak = a
            sumSq += (v * v).toDouble()
        }
        val rms = kotlin.math.sqrt(sumSq / samples.size.toDouble()).toFloat()
        if (rms < 0.005f || peak < 0.01f) return 1.0f
        val rmsGain = TARGET_CLIP_RMS / rms
        val peakCap = MAX_CLIP_PEAK / peak
        return minOf(rmsGain, peakCap).coerceIn(0.4f, 3.0f)
    }

    /**
     * Streams the original mono WAV track in fixed chunks and mixes each dubbed segment
     * at its exact anchor timestamp with optional smooth auto-ducking and RMS loudness normalization.
     */
    fun mixMonoTracksStreaming(
        originalWav: File,
        placements: List<AudioTimelinePlacement>,
        originalVolume: Float,
        autoDucking: Boolean,
        outputWav: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
        normalizeDubClips: Boolean = false,
    ): File {
        val origInfo = WavFileUtil.readHeader(originalWav)
        val targetRate = origInfo.sampleRate
        val totalFrames = origInfo.totalFrames

        data class ActiveClip(
            val wavFile: File,
            val info: WavHeaderInfo,
            val startFrame: Long,
            val endFrame: Long,
            val dubVolume: Float,
            val wasTruncated: Boolean,
        )

        val clips = placements.mapNotNull { placement ->
            val f = File(placement.wavPath)
            if (!f.exists() || f.length() <= 44L) return@mapNotNull null
            val info = WavFileUtil.readHeader(f)
            val startFrame = (placement.startMs * targetRate) / 1000L
            val maxFrames = (placement.maxDurationMs * targetRate) / 1000L
            val resampledFrames = if (info.sampleRate == targetRate) {
                info.totalFrames
            } else {
                (info.totalFrames * targetRate.toLong()) / info.sampleRate.coerceAtLeast(1)
            }
            val safeMaxFrames = maxFrames.coerceAtLeast(1L)
            val clipFrames = minOf(resampledFrames, safeMaxFrames)
            val wasTruncated = resampledFrames > safeMaxFrames
            ActiveClip(f, info, startFrame, startFrame + clipFrames, placement.dubVolume, wasTruncated)
        }.sortedBy { it.startFrame }

        // Pre-decode each short dubbed sentence clip on demand via streaming random-access read
        // or frame cursor to keep memory tiny even for 30-min videos.
        class ClipReader(val clip: ActiveClip) {
            private var samples: ShortArray? = null
            private var normGain: Float = 1.0f

            fun sampleAtGlobalFrame(globalFrame: Long): Float {
                val relTargetFrame = globalFrame - clip.startFrame
                if (relTargetFrame < 0L || globalFrame >= clip.endFrame) return 0f
                val data = ensureLoaded()
                if (data.isEmpty()) return 0f
                val srcPos = if (clip.info.sampleRate == targetRate) {
                    relTargetFrame.toDouble()
                } else {
                    relTargetFrame.toDouble() * clip.info.sampleRate.toDouble() / targetRate.toDouble()
                }
                val idx0 = srcPos.toInt()
                if (idx0 >= data.size) return 0f
                val idx1 = minOf(idx0 + 1, data.size - 1)
                val frac = (srcPos - idx0).toFloat()
                val s0 = data[idx0].toFloat() / 32768f
                val s1 = data[idx1].toFloat() / 32768f
                val clipLength = (clip.endFrame - clip.startFrame).coerceAtLeast(1L)
                val fadeInFrames = minOf((targetRate * DEFAULT_FADE_MS) / 1000L, clipLength / 2L).coerceAtLeast(1L)
                val fadeOutMs = if (clip.wasTruncated) TRUNCATED_FADE_OUT_MS else DEFAULT_FADE_MS
                val fadeOutFrames = minOf((targetRate * fadeOutMs) / 1000L, clipLength / 2L).coerceAtLeast(1L)
                val framesRemaining = (clip.endFrame - globalFrame).coerceAtLeast(0L)
                val fadeInGain = if (relTargetFrame < fadeInFrames) {
                    (relTargetFrame.toFloat() / fadeInFrames.toFloat()).coerceIn(0f, 1f)
                } else 1f
                val fadeOutGain = if (framesRemaining <= fadeOutFrames) {
                    ((framesRemaining - 1L).coerceAtLeast(0L).toFloat() / fadeOutFrames.toFloat()).coerceIn(0f, 1f)
                } else 1f
                val envGain = minOf(fadeInGain, fadeOutGain)
                return (s0 + (s1 - s0) * frac) * clip.dubVolume * normGain * envGain
            }

            fun releaseIfPast(currentChunkStart: Long) {
                if (currentChunkStart > clip.endFrame) {
                    samples = null
                }
            }

            private fun ensureLoaded(): ShortArray {
                samples?.let { return it }
                val bytes = ByteArray(clip.info.dataBytes.toInt().coerceAtLeast(0))
                RandomAccessFile(clip.wavFile, "r").use { raf ->
                    raf.seek(clip.info.dataOffsetBytes)
                    raf.readFully(bytes)
                }
                val count = bytes.size / 2
                val out = ShortArray(count)
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until count) {
                    out[i] = bb.short
                }
                normGain = if (normalizeDubClips) computeLoudnessGain(out) else 1.0f
                samples = out
                return out
            }
        }

        val readers = clips.map { ClipReader(it) }
        val chunkSizeFrames = 4096
        val duckFadeFrames = (targetRate * 80L) / 1000L // 80ms smooth ducking fade

        outputWav.parentFile?.mkdirs()
        var writtenBytes = 0L

        RandomAccessFile(originalWav, "r").use { origRaf ->
            origRaf.seek(origInfo.dataOffsetBytes)
            BufferedOutputStream(FileOutputStream(outputWav)).use { bos ->
                bos.write(ByteArray(44))
                val bytesPerOrigFrame = origInfo.channels * 2
                val origChunkBytes = ByteArray(chunkSizeFrames * bytesPerOrigFrame)
                val outChunkBytes = ByteArray(chunkSizeFrames * 2)
                var globalFrame = 0L

                while (globalFrame < totalFrames) {
                    if (isCancelled()) {
                        throw IllegalStateException("Audio mixing cancelled.")
                    }
                    val framesThisChunk = minOf(chunkSizeFrames.toLong(), totalFrames - globalFrame).toInt()
                    val bytesToRead = framesThisChunk * bytesPerOrigFrame
                    val actuallyRead = origRaf.read(origChunkBytes, 0, bytesToRead)
                    if (actuallyRead <= 0) break
                    val actualFrames = actuallyRead / bytesPerOrigFrame

                    val inBb = ByteBuffer.wrap(origChunkBytes, 0, actuallyRead).order(ByteOrder.LITTLE_ENDIAN)
                    val outBb = ByteBuffer.wrap(outChunkBytes, 0, actualFrames * 2).order(ByteOrder.LITTLE_ENDIAN)

                    val activeReaders = readers.filter {
                        it.clip.endFrame > globalFrame && it.clip.startFrame < globalFrame + actualFrames
                    }

                    for (f in 0 until actualFrames) {
                        val absFrame = globalFrame + f
                        val origSample = if (origInfo.channels == 1) {
                            inBb.short.toFloat() / 32768f
                        } else {
                            var sum = 0f
                            for (c in 0 until origInfo.channels) {
                                sum += inBb.short.toFloat() / 32768f
                            }
                            sum / origInfo.channels.toFloat()
                        }

                        var dubSample = 0f
                        var duckFactor = 1.0f
                        for (r in activeReaders) {
                            if (absFrame in r.clip.startFrame until r.clip.endFrame) {
                                dubSample += r.sampleAtGlobalFrame(absFrame)
                                if (autoDucking) {
                                    val distStart = absFrame - r.clip.startFrame
                                    val distEnd = r.clip.endFrame - absFrame
                                    val edgeDist = minOf(distStart, distEnd)
                                    val ramp = if (duckFadeFrames > 0L) {
                                        (edgeDist.toFloat() / duckFadeFrames.toFloat()).coerceIn(0f, 1f)
                                    } else 1f
                                    // Smoothly duck background to 25% of user's originalVolume during speech
                                    val targetDuck = 1.0f - (0.75f * ramp)
                                    duckFactor = minOf(duckFactor, targetDuck)
                                }
                            }
                        }

                        val mixed = (origSample * originalVolume * duckFactor + dubSample)
                            .coerceIn(-1f, 1f)
                        outBb.putShort((mixed * 32767f).roundToInt().toShort())
                    }

                    bos.write(outChunkBytes, 0, actualFrames * 2)
                    writtenBytes += actualFrames * 2L
                    globalFrame += actualFrames
                    readers.forEach { it.releaseIfPast(globalFrame) }

                    if (totalFrames > 0L) {
                        onProgress((globalFrame.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f))
                    }
                }
            }
        }

        WavFileUtil.patchMonoWavHeader(outputWav, targetRate, writtenBytes)
        return outputWav
    }

    /**
     * Streams a true stereo (2-channel) mix combining original background/accompaniment audio
     * with centered dubbed mono/stereo clips. When [isAccompanimentStem] is true, original speech
     * is assumed already removed so ducking is skipped and full music/SFX dynamics are preserved.
     */
    fun mixStereoTracksStreaming(
        originalWav: File,
        placements: List<AudioTimelinePlacement>,
        originalVolume: Float,
        autoDucking: Boolean,
        outputWav: File,
        isAccompanimentStem: Boolean = false,
        vocalsStemWav: File? = null,
        vocalsStemVolume: Float = 0f,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
        normalizeDubClips: Boolean = false,
    ): File {
        val origInfo = WavFileUtil.readHeader(originalWav)
        val targetRate = origInfo.sampleRate.coerceAtLeast(16_000)
        val totalFrames = origInfo.totalFrames

        data class ActiveClip(
            val wavFile: File,
            val info: WavHeaderInfo,
            val startFrame: Long,
            val endFrame: Long,
            val dubVolume: Float,
            val wasTruncated: Boolean,
        )

        val clips = placements.mapNotNull { placement ->
            val f = File(placement.wavPath)
            if (!f.exists() || f.length() <= 44L) return@mapNotNull null
            val info = runCatching { WavFileUtil.readHeader(f) }.getOrNull() ?: return@mapNotNull null
            val startFrame = ((placement.startMs * targetRate) / 1000L).coerceAtLeast(0L)
            val maxFrames = ((placement.maxDurationMs * targetRate) / 1000L).coerceAtLeast(1L)
            val resampledFrames = if (info.sampleRate == targetRate) {
                info.totalFrames
            } else {
                (info.totalFrames * targetRate.toLong()) / info.sampleRate.coerceAtLeast(1)
            }
            val clipFrames = minOf(resampledFrames, maxFrames)
            val wasTruncated = resampledFrames > maxFrames
            ActiveClip(f, info, startFrame, startFrame + clipFrames, placement.dubVolume, wasTruncated)
        }.sortedBy { it.startFrame }

        class ClipReader(val clip: ActiveClip) {
            private var samples: ShortArray? = null
            private var normGain: Float = 1.0f

            fun samplePairAtGlobalFrame(globalFrame: Long): Pair<Float, Float> {
                val relTargetFrame = globalFrame - clip.startFrame
                if (relTargetFrame < 0L || globalFrame >= clip.endFrame) return 0f to 0f
                val data = ensureLoaded()
                val ch = clip.info.channels.coerceIn(1, 2)
                val totalSrcFrames = data.size / ch
                if (totalSrcFrames == 0) return 0f to 0f
                val srcPos = if (clip.info.sampleRate == targetRate) {
                    relTargetFrame.toDouble()
                } else {
                    relTargetFrame.toDouble() * clip.info.sampleRate.toDouble() / targetRate.toDouble()
                }
                val idx0 = srcPos.toInt()
                if (idx0 >= totalSrcFrames) return 0f to 0f
                val idx1 = minOf(idx0 + 1, totalSrcFrames - 1)
                val frac = (srcPos - idx0).toFloat()

                val l0 = data[idx0 * ch].toFloat() / 32768f
                val l1 = data[idx1 * ch].toFloat() / 32768f
                val r0 = if (ch == 2) data[idx0 * ch + 1].toFloat() / 32768f else l0
                val r1 = if (ch == 2) data[idx1 * ch + 1].toFloat() / 32768f else l1

                val clipLength = (clip.endFrame - clip.startFrame).coerceAtLeast(1L)
                val fadeInFrames = minOf((targetRate * DEFAULT_FADE_MS) / 1000L, clipLength / 2L).coerceAtLeast(1L)
                val fadeOutMs = if (clip.wasTruncated) TRUNCATED_FADE_OUT_MS else DEFAULT_FADE_MS
                val fadeOutFrames = minOf((targetRate * fadeOutMs) / 1000L, clipLength / 2L).coerceAtLeast(1L)
                val framesRemaining = (clip.endFrame - globalFrame).coerceAtLeast(0L)
                val fadeInGain = if (relTargetFrame < fadeInFrames) {
                    (relTargetFrame.toFloat() / fadeInFrames.toFloat()).coerceIn(0f, 1f)
                } else 1f
                val fadeOutGain = if (framesRemaining <= fadeOutFrames) {
                    ((framesRemaining - 1L).coerceAtLeast(0L).toFloat() / fadeOutFrames.toFloat()).coerceIn(0f, 1f)
                } else 1f
                val gain = clip.dubVolume * normGain * minOf(fadeInGain, fadeOutGain)
                return ((l0 + (l1 - l0) * frac) * gain) to ((r0 + (r1 - r0) * frac) * gain)
            }

            fun releaseIfPast(currentChunkStart: Long) {
                if (currentChunkStart > clip.endFrame) {
                    samples = null
                }
            }

            private fun ensureLoaded(): ShortArray {
                samples?.let { return it }
                val bytes = ByteArray(clip.info.dataBytes.toInt().coerceAtLeast(0))
                RandomAccessFile(clip.wavFile, "r").use { raf ->
                    raf.seek(clip.info.dataOffsetBytes)
                    raf.readFully(bytes)
                }
                val count = bytes.size / 2
                val out = ShortArray(count)
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until count) out[i] = bb.short
                normGain = if (normalizeDubClips) computeLoudnessGain(out) else 1.0f
                samples = out
                return out
            }
        }

        val readers = clips.map { ClipReader(it) }
        val chunkSizeFrames = 4096
        val duckFadeFrames = (targetRate * 80L) / 1000L
        val effectiveDucking = autoDucking && !isAccompanimentStem

        outputWav.parentFile?.mkdirs()
        var writtenBytes = 0L

        val validVocalsFile = vocalsStemWav
            ?.takeIf { vocalsStemVolume > 0.001f && it.exists() && it.length() > 44L }
        val vocalsInfo = validVocalsFile?.let { runCatching { WavFileUtil.readHeader(it) }.getOrNull() }
        val vocalsRaf = if (validVocalsFile != null && vocalsInfo != null) {
            RandomAccessFile(validVocalsFile, "r").apply { seek(vocalsInfo.dataOffsetBytes) }
        } else {
            null
        }
        val bytesPerVocalFrame = (vocalsInfo?.channels ?: 1).coerceIn(1, 2) * 2
        val vocalsChunkBytes = ByteArray(chunkSizeFrames * bytesPerVocalFrame)

        try {
            RandomAccessFile(originalWav, "r").use { origRaf ->
                origRaf.seek(origInfo.dataOffsetBytes)
                BufferedOutputStream(FileOutputStream(outputWav)).use { bos ->
                    bos.write(ByteArray(44))
                    val bytesPerOrigFrame = origInfo.channels * 2
                    val origChunkBytes = ByteArray(chunkSizeFrames * bytesPerOrigFrame)
                    val outChunkBytes = ByteArray(chunkSizeFrames * 4)
                    var globalFrame = 0L

                    while (globalFrame < totalFrames) {
                        if (isCancelled()) {
                            throw IllegalStateException("Audio mixing cancelled.")
                        }
                        val framesThisChunk = minOf(chunkSizeFrames.toLong(), totalFrames - globalFrame).toInt()
                        val bytesToRead = framesThisChunk * bytesPerOrigFrame
                        val actuallyRead = origRaf.read(origChunkBytes, 0, bytesToRead)
                        if (actuallyRead <= 0) break
                        val actualFrames = actuallyRead / bytesPerOrigFrame

                        val vocalsBb = if (vocalsRaf != null && vocalsInfo != null) {
                            val vRead = vocalsRaf.read(vocalsChunkBytes, 0, actualFrames * bytesPerVocalFrame)
                            if (vRead > 0) ByteBuffer.wrap(vocalsChunkBytes, 0, vRead).order(ByteOrder.LITTLE_ENDIAN) else null
                        } else null

                        val inBb = ByteBuffer.wrap(origChunkBytes, 0, actuallyRead).order(ByteOrder.LITTLE_ENDIAN)
                        val outBb = ByteBuffer.wrap(outChunkBytes, 0, actualFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
                        val activeReaders = readers.filter {
                            it.clip.endFrame > globalFrame && it.clip.startFrame < globalFrame + actualFrames
                        }

                        for (f in 0 until actualFrames) {
                            val absFrame = globalFrame + f
                            val origL: Float
                            val origR: Float
                            if (origInfo.channels == 1) {
                                val mono = inBb.short.toFloat() / 32768f
                                origL = mono
                                origR = mono
                            } else {
                                origL = inBb.short.toFloat() / 32768f
                                origR = inBb.short.toFloat() / 32768f
                                for (c in 2 until origInfo.channels) inBb.short
                            }

                            var vocL = 0f
                            var vocR = 0f
                            if (vocalsBb != null && vocalsInfo != null && vocalsBb.remaining() >= bytesPerVocalFrame) {
                                if (vocalsInfo.channels == 1) {
                                    val m = (vocalsBb.short.toFloat() / 32768f) * vocalsStemVolume
                                    vocL = m
                                    vocR = m
                                } else {
                                    vocL = (vocalsBb.short.toFloat() / 32768f) * vocalsStemVolume
                                    vocR = (vocalsBb.short.toFloat() / 32768f) * vocalsStemVolume
                                }
                            }

                            var dubL = 0f
                            var dubR = 0f
                            var duckFactor = 1.0f
                            for (r in activeReaders) {
                                if (absFrame in r.clip.startFrame until r.clip.endFrame) {
                                    val (dl, dr) = r.samplePairAtGlobalFrame(absFrame)
                                    dubL += dl
                                    dubR += dr
                                    if (effectiveDucking) {
                                        val edgeDist = minOf(absFrame - r.clip.startFrame, r.clip.endFrame - absFrame)
                                        val ramp = if (duckFadeFrames > 0L) {
                                            (edgeDist.toFloat() / duckFadeFrames.toFloat()).coerceIn(0f, 1f)
                                        } else 1f
                                        duckFactor = minOf(duckFactor, 1.0f - (0.75f * ramp))
                                    }
                                }
                            }

                            val mixedL = (origL * originalVolume * duckFactor + vocL + dubL).coerceIn(-1f, 1f)
                            val mixedR = (origR * originalVolume * duckFactor + vocR + dubR).coerceIn(-1f, 1f)
                            outBb.putShort((mixedL * 32767f).roundToInt().toShort())
                            outBb.putShort((mixedR * 32767f).roundToInt().toShort())
                        }

                        bos.write(outChunkBytes, 0, actualFrames * 4)
                        writtenBytes += actualFrames * 4L
                        globalFrame += actualFrames
                        readers.forEach { it.releaseIfPast(globalFrame) }

                        if (totalFrames > 0L) {
                            onProgress((globalFrame.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
        } finally {
            runCatching { vocalsRaf?.close() }
        }

        WavFileUtil.patchStereoWavHeader(outputWav, targetRate, writtenBytes)
        return outputWav
    }

    /**
     * Streams a 16-bit PCM WAV file (mono or stereo, any sample rate) into a 16 kHz mono PCM file
     * suitable for Silero VAD + SenseVoice ASR. Used to feed isolated vocal stems into ASR.
     */
    fun resampleWavToPcm16kMono(inputWav: File, outputPcm: File): Long {
        val info = WavFileUtil.readHeader(inputWav)
        require(info.bitsPerSample == 16) { "Only 16-bit PCM WAV supported for ASR resampling." }
        val ch = info.channels.coerceAtLeast(1)
        val bytesPerFrame = ch * 2
        val resampler = PcmAudioResampler.MonoResampler(PcmAudioResampler.TARGET_ASR_SAMPLE_RATE)
        var totalSamples = 0L

        outputPcm.parentFile?.mkdirs()
        RandomAccessFile(inputWav, "r").use { raf ->
            raf.seek(info.dataOffsetBytes)
            BufferedOutputStream(FileOutputStream(outputPcm)).use { bos ->
                val chunkBytes = ByteArray(4096 * bytesPerFrame)
                val outScratch = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
                var remaining = info.dataBytes
                while (remaining > 0L) {
                    val toRead = minOf(remaining, chunkBytes.size.toLong()).toInt()
                    val read = raf.read(chunkBytes, 0, toRead)
                    if (read <= 0) break
                    remaining -= read
                    val frames = read / bytesPerFrame
                    val bb = ByteBuffer.wrap(chunkBytes, 0, frames * bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
                    for (f in 0 until frames) {
                        var sum = 0f
                        for (c in 0 until ch) sum += bb.short.toFloat() / 32768f
                        val mono = sum / ch.toFloat()
                        resampler.pushSample(info.sampleRate, mono) { s16 ->
                            if (outScratch.remaining() < 2) {
                                bos.write(outScratch.array(), 0, outScratch.position())
                                outScratch.clear()
                            }
                            outScratch.putShort(s16)
                            totalSamples++
                        }
                    }
                }
                if (outScratch.position() > 0) {
                    bos.write(outScratch.array(), 0, outScratch.position())
                }
            }
        }
        return totalSamples
    }
}
