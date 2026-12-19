package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.speech.vieneu.VieNeuAudioDsp
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Applies duration-preserving pitch shifting to a mono 16-bit PCM WAV file in place.
 * Shared across Piper, VieNeu GGUF, and any engine that outputs RIFF/WAVE PCM16.
 */
object WavPitchShifter {
    fun applyInPlace(wavFile: File, semitones: Float): Long? {
        if (abs(semitones) < 0.05f || !wavFile.isFile || wavFile.length() <= 44L) return null
        val bytes = wavFile.readBytes()
        if (bytes.size <= 44) return null

        val header = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        val channels = header.getShort(22).toInt()
        val sampleRate = header.getInt(24)
        val bitsPerSample = header.getShort(34).toInt()
        if (channels != 1 || bitsPerSample != 16 || sampleRate <= 0) return null

        val dataOffset = findDataChunkOffset(bytes) ?: 44
        val dataBytes = (bytes.size - dataOffset).coerceAtLeast(0)
        val sampleCount = dataBytes / 2
        if (sampleCount <= 0) return null

        val src = FloatArray(sampleCount)
        val buf = ByteBuffer.wrap(bytes, dataOffset, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            src[i] = buf.short / 32768f
        }

        val shifted = VieNeuAudioDsp.pitchShift(src, sampleRate, semitones)
        val outDataBytes = shifted.size * 2
        val outBytes = ByteArray(44 + outDataBytes)
        val outBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + outDataBytes)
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
            putInt(outDataBytes)
            for (s in shifted) {
                val clamped = s.coerceIn(-1f, 1f)
                putShort((clamped * 32767f).roundToInt().toShort())
            }
        }
        val tmp = File(wavFile.parentFile, "${wavFile.name}.pitch.tmp")
        tmp.writeBytes(outBytes)
        if (!tmp.renameTo(wavFile)) {
            tmp.copyTo(wavFile, overwrite = true)
            tmp.delete()
        }
        return (shifted.size * 1000L) / sampleRate
    }

    private fun findDataChunkOffset(bytes: ByteArray): Int? {
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "data") return pos + 8
            if (size < 0) return null
            pos += 8 + size
        }
        return null
    }
}
