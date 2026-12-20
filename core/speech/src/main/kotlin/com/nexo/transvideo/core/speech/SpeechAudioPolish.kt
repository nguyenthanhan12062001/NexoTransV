package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.speech.vieneu.AudioPostProcessor
import com.nexo.transvideo.core.speech.vieneu.VieNeuAudioDsp
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

enum class SpeechPolishMode {
    /**
     * Tuned for 48 kHz VieNeu-TTS v3 Turbo output:
     * DC/rumble removal, consistent speech loudness, soft peak limiter, and gentle edge fades.
     */
    VIENEU_48K,

    /**
     * Tuned for Piper VITS (including 16 kHz VIVOS x-low and 22.05 kHz Vais1000):
     * high-pass rumble cut, subtle warmth + speech-presence EQ, edge trim/fade,
     * loudness normalization, and soft peak limiter.
     */
    PIPER_VITS,
}

/**
 * Pure-Kotlin offline speech post-processing so raw TTS output (both previews and dubbed clips)
 * has clean edges, even loudness, and balanced warmth without altering speaker pitch/identity.
 */
object SpeechAudioPolish {

    private const val SOFT_KNEE_START = 0.86f
    private const val SOFT_KNEE_CEIL = 0.96f
    private const val TARGET_RMS = 0.14f
    private const val PEAK_CEILING = 0.92f
    private const val MAX_GAIN = 4.5f

    fun polish(
        samples: FloatArray,
        sampleRate: Int,
        mode: SpeechPolishMode,
    ): FloatArray {
        if (samples.isEmpty() || sampleRate <= 0) return samples

        val cleaned = FloatArray(samples.size) { i ->
            val v = samples[i]
            if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
        }
        val peakRaw = cleaned.maxOfOrNull { abs(it) } ?: 0f
        if (peakRaw < 1e-4f) return cleaned

        val highPassed = when (mode) {
            SpeechPolishMode.VIENEU_48K -> applyOnePoleHighPass(cleaned, sampleRate, cutoffHz = 60.0)
            SpeechPolishMode.PIPER_VITS -> applyOnePoleHighPass(cleaned, sampleRate, cutoffHz = 75.0)
        }

        val eqShaped = when (mode) {
            SpeechPolishMode.VIENEU_48K -> highPassed
            SpeechPolishMode.PIPER_VITS -> {
                var buf = highPassed
                // Subtle low-mid body warmth + presence lift (guarded well below Nyquist for 16 kHz VIVOS).
                if (sampleRate > 2_000) {
                    buf = applyPeakingEq(buf, sampleRate, centerHz = 220.0, q = 0.9, gainDb = 1.2)
                }
                if (2_800.0 < sampleRate * 0.42) {
                    buf = applyPeakingEq(buf, sampleRate, centerHz = 2_800.0, q = 1.0, gainDb = 1.6)
                }
                buf
            }
        }

        val edged = when (mode) {
            SpeechPolishMode.VIENEU_48K -> applyEdgeFade(eqShaped, sampleRate, fadeSec = 0.010f)
            SpeechPolishMode.PIPER_VITS -> VieNeuAudioDsp.trimAndFade(
                wav = eqShaped,
                sampleRate = sampleRate,
                keepS = 0.04f,
                fadeS = 0.015f,
            )
        }

        val leveled = AudioPostProcessor.normalizeLoudness(
            samples = edged,
            targetRms = TARGET_RMS,
            peakCeiling = PEAK_CEILING,
            maxGain = MAX_GAIN,
        )

        return applySoftLimiter(leveled)
    }

    /**
     * Applies [polish] to a mono 16-bit PCM WAV file in place and returns the updated duration in ms,
     * or `null` if the file is missing/unsupported.
     */
    fun applyInPlace(wavFile: File, mode: SpeechPolishMode): Long? {
        if (!wavFile.isFile || wavFile.length() <= 44L) return null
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

        val polished = polish(src, sampleRate, mode)
        if (polished.isEmpty()) return null

        val outDataBytes = polished.size * 2
        val outBytes = ByteArray(44 + outDataBytes)
        ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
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
            for (s in polished) {
                val clamped = s.coerceIn(-1f, 1f)
                putShort((clamped * 32767f).roundToInt().toShort())
            }
        }

        val tmp = File(wavFile.parentFile, "${wavFile.name}.polish.tmp")
        tmp.writeBytes(outBytes)
        if (!tmp.renameTo(wavFile)) {
            tmp.copyTo(wavFile, overwrite = true)
            tmp.delete()
        }
        return (polished.size * 1000L) / sampleRate
    }

    /**
     * Single-pass pitch-shift + polish on a mono 16-bit PCM WAV file in memory, reading and
     * writing the file once instead of rewriting it twice across separate DSP utilities.
     */
    fun applyPitchAndPolishInPlace(
        wavFile: File,
        pitchSemitones: Float,
        mode: SpeechPolishMode,
    ): Long? {
        if (!wavFile.isFile || wavFile.length() <= 44L) return null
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

        val shifted = if (abs(pitchSemitones) >= 0.05f) {
            VieNeuAudioDsp.pitchShift(src, sampleRate, pitchSemitones)
        } else {
            src
        }
        val polished = polish(shifted, sampleRate, mode)
        if (polished.isEmpty()) return null

        val outDataBytes = polished.size * 2
        val outBytes = ByteArray(44 + outDataBytes)
        ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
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
            for (s in polished) {
                val clamped = s.coerceIn(-1f, 1f)
                putShort((clamped * 32767f).roundToInt().toShort())
            }
        }

        val tmp = File(wavFile.parentFile, "${wavFile.name}.polish.tmp")
        tmp.writeBytes(outBytes)
        if (!tmp.renameTo(wavFile)) {
            tmp.copyTo(wavFile, overwrite = true)
            tmp.delete()
        }
        return (polished.size * 1000L) / sampleRate
    }

    private fun applyOnePoleHighPass(samples: FloatArray, sampleRate: Int, cutoffHz: Double): FloatArray {
        if (samples.size < 2) return samples
        val rc = 1.0 / (2.0 * PI * cutoffHz)
        val dt = 1.0 / sampleRate.toDouble()
        val alpha = (rc / (rc + dt)).toFloat()
        val out = FloatArray(samples.size)
        var prevX = samples[0]
        var prevY = 0f
        out[0] = 0f
        for (i in 1 until samples.size) {
            val x = samples[i]
            val y = alpha * (prevY + x - prevX)
            out[i] = y
            prevX = x
            prevY = y
        }
        return out
    }

    private fun applyPeakingEq(
        samples: FloatArray,
        sampleRate: Int,
        centerHz: Double,
        q: Double,
        gainDb: Double,
    ): FloatArray {
        if (samples.size < 3 || abs(gainDb) < 0.05) return samples
        val a = 10.0.pow(gainDb / 40.0)
        val omega = 2.0 * PI * centerHz / sampleRate.toDouble()
        val sn = sin(omega)
        val cs = cos(omega)
        val alpha = sn / (2.0 * q)

        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cs
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cs
        val a2 = 1.0 - alpha / a

        val cb0 = (b0 / a0).toFloat()
        val cb1 = (b1 / a0).toFloat()
        val cb2 = (b2 / a0).toFloat()
        val ca1 = (a1 / a0).toFloat()
        val ca2 = (a2 / a0).toFloat()

        val out = FloatArray(samples.size)
        var x1 = 0f
        var x2 = 0f
        var y1 = 0f
        var y2 = 0f
        for (i in samples.indices) {
            val x0 = samples[i]
            val y0 = cb0 * x0 + cb1 * x1 + cb2 * x2 - ca1 * y1 - ca2 * y2
            out[i] = if (y0.isFinite()) y0.coerceIn(-1.5f, 1.5f) else 0f
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = out[i]
        }
        return out
    }

    private fun applyEdgeFade(samples: FloatArray, sampleRate: Int, fadeSec: Float): FloatArray {
        val n = minOf((fadeSec * sampleRate).toInt(), samples.size / 2)
        if (n <= 1) return samples
        val out = samples.copyOf()
        for (i in 0 until n) {
            val ramp = (0.5 - 0.5 * cos(PI * i.toDouble() / (n - 1).toDouble())).toFloat()
            out[i] *= ramp
            out[out.size - 1 - i] *= ramp
        }
        return out
    }

    private fun applySoftLimiter(samples: FloatArray): FloatArray {
        val head = (SOFT_KNEE_CEIL - SOFT_KNEE_START).coerceAtLeast(1e-4f)
        return FloatArray(samples.size) { i ->
            val x = samples[i]
            if (!x.isFinite()) {
                0f
            } else {
                val ax = abs(x)
                if (ax <= SOFT_KNEE_START) {
                    x
                } else {
                    val excess = (ax - SOFT_KNEE_START) / head
                    val shaped = SOFT_KNEE_START + head * tanh(excess.toDouble()).toFloat()
                    if (x >= 0f) shaped.coerceAtMost(1f) else (-shaped).coerceAtLeast(-1f)
                }
            }
        }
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
