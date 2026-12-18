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

    fun writeMonoWavHeader(bos: BufferedOutputStream, sampleRate: Int, dataBytes: Long) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + dataBytes).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.toInt())
        }
        bos.write(header.array())
    }

    fun patchMonoWavHeader(file: File, sampleRate: Int, dataBytes: Long) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + dataBytes).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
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

    /**
     * Streams the original mono WAV track in fixed chunks and mixes each dubbed segment
     * at its exact anchor timestamp with optional smooth auto-ducking.
     */
    fun mixMonoTracksStreaming(
        originalWav: File,
        placements: List<AudioTimelinePlacement>,
        originalVolume: Float,
        autoDucking: Boolean,
        outputWav: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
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
            val clipFrames = minOf(resampledFrames, maxFrames.coerceAtLeast(1L))
            ActiveClip(f, info, startFrame, startFrame + clipFrames, placement.dubVolume)
        }.sortedBy { it.startFrame }

        // Pre-decode each short dubbed sentence clip on demand via streaming random-access read
        // or frame cursor to keep memory tiny even for 30-min videos.
        class ClipReader(val clip: ActiveClip) {
            private var samples: ShortArray? = null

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
                return (s0 + (s1 - s0) * frac) * clip.dubVolume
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
}
