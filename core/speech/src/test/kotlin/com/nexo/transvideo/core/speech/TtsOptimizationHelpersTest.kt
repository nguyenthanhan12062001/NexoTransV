package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.speech.vieneu.VieNeuFastMath
import com.nexo.transvideo.core.speech.vieneu.VieNeuModelFiles
import com.nexo.transvideo.core.speech.vieneu.VieNeuNanoSynthesizer
import com.nexo.transvideo.core.speech.vieneu.VieNeuTurboSynthesizer
import com.nexo.transvideo.core.speech.vieneu.VoicePrefixCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin

class TtsOptimizationHelpersTest {

    @Test
    fun `model variant resolver prioritizes ort then int8 then fp16 then onnx`() {
        val dir = Files.createTempDirectory("nexo_model_variants").toFile()
        try {
            val fp32 = File(dir, "vector_estimator.onnx").apply { writeBytes(ByteArray(5000)) }
            assertEquals(fp32.name, VieNeuModelFiles.resolveVariant(dir, "vector_estimator")?.name)
            assertEquals("FP32", VieNeuModelFiles.variantLabel(fp32))

            val fp16 = File(dir, "vector_estimator.fp16.onnx").apply { writeBytes(ByteArray(5000)) }
            assertEquals(fp16.name, VieNeuModelFiles.resolveVariant(dir, "vector_estimator")?.name)
            assertEquals("FP16", VieNeuModelFiles.variantLabel(fp16))

            val int8 = File(dir, "vector_estimator.int8.onnx").apply { writeBytes(ByteArray(5000)) }
            assertEquals(int8.name, VieNeuModelFiles.resolveVariant(dir, "vector_estimator")?.name)
            assertEquals("INT8", VieNeuModelFiles.variantLabel(int8))

            val ort = File(dir, "vector_estimator.ort").apply { writeBytes(ByteArray(5000)) }
            assertEquals(ort.name, VieNeuModelFiles.resolveVariant(dir, "vector_estimator")?.name)
            assertEquals("ORT", VieNeuModelFiles.variantLabel(ort))
            assertTrue(VieNeuModelFiles.isOrtFormat(ort))
            assertFalse(VieNeuModelFiles.isOrtFormat(int8))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `synthesizer detectors recognize quantized and ort variants`() {
        val dir = Files.createTempDirectory("nexo_synth_variants").toFile()
        try {
            assertTrue(VieNeuTurboSynthesizer.isTurboOnnxModel("/m/vieneu_prefill.int8.onnx", ""))
            assertTrue(VieNeuTurboSynthesizer.isTurboOnnxModel("/m/vieneu_prefill.ort", ""))
            assertFalse(VieNeuTurboSynthesizer.isTurboOnnxModel("/m/vieneu_turbo.gguf", ""))

            File(dir, "vieneu_prefill.fp16.onnx").writeBytes(ByteArray(16))
            assertTrue(VieNeuTurboSynthesizer.isTurboOnnxModel("", dir.absolutePath))

            File(dir, "vector_estimator.int8.onnx").writeBytes(ByteArray(16))
            File(dir, "text_encoder.onnx").writeBytes(ByteArray(16))
            File(dir, "duration_predictor.fp16.onnx").writeBytes(ByteArray(16))
            File(dir, "codec_decoder.ort").writeBytes(ByteArray(16))
            assertTrue(VieNeuNanoSynthesizer.isNanoOnnxModel("", dir.absolutePath))
            assertTrue(VieNeuNanoSynthesizer.isNanoOnnxModel("/m/vector_estimator.ort", ""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `matVecDot and isEosSpeech match naive reference for unaligned sizes and ties`() {
        val cols = 19 // not divisible by 4
        val rows = 7
        val baseOffset = 5
        val weights = FloatArray(baseOffset + rows * cols) { idx ->
            sin(idx * 0.37).toFloat()
        }
        val vec = FloatArray(cols) { idx -> (idx - 9) * 0.13f }
        val out = FloatArray(rows)

        VieNeuFastMath.matVecDot(weights, baseOffset, vec, rows, cols, out, useNative = false)
        for (r in 0 until rows) {
            var ref = 0f
            for (c in 0 until cols) ref += weights[baseOffset + r * cols + c] * vec[c]
            assertEquals(ref, out[r], 1e-4f)
        }

        // EOS strictly wins
        val emb = FloatArray(rows * cols) { 0f }
        val slot = FloatArray(cols) { 1f }
        for (c in 0 until cols) emb[3 * cols + c] = 2f
        assertTrue(VieNeuFastMath.isEosSpeech(emb, slot, rows, cols, eosId = 3, useNative = false))

        // Higher score on another token rejects EOS
        for (c in 0 until cols) emb[5 * cols + c] = 3f
        assertFalse(VieNeuFastMath.isEosSpeech(emb, slot, rows, cols, eosId = 3, useNative = false))

        // Tie broken toward lower index: token 2 ties token 3 => EOS (3) must lose
        for (c in 0 until cols) {
            emb[5 * cols + c] = 0f
            emb[2 * cols + c] = 2f
        }
        assertFalse(VieNeuFastMath.isEosSpeech(emb, slot, rows, cols, eosId = 3, useNative = false))
    }

    @Test
    fun `voice prefix cache evicts least recently used entry`() {
        val cache = VoicePrefixCache<String, Int>(maxEntries = 2)
        var builds = 0
        assertEquals(1, cache.getOrPut("a") { ++builds })
        assertEquals(2, cache.getOrPut("b") { ++builds })
        assertEquals(1, cache.getOrPut("a") { ++builds }) // touch "a"
        assertEquals(3, cache.getOrPut("c") { ++builds }) // evicts "b"
        assertEquals(2, cache.size())
        assertNotNull(cache.get("a"))
        assertNull(cache.get("b"))
        assertNotNull(cache.get("c"))
    }

    @Test
    fun `thermal execution monitor steps down threads spinning and cooldown under heat`() {
        val cool = ThermalExecutionMonitor.computeAdaptivePolicy(ThermalExecutionMonitor.STATUS_NONE, baseThreads = 4)
        assertEquals(4, cool.threads)
        assertTrue(cool.allowSpinning)
        assertEquals(0L, cool.cooldownMs)

        val moderate = ThermalExecutionMonitor.computeAdaptivePolicy(ThermalExecutionMonitor.STATUS_MODERATE, baseThreads = 6)
        assertEquals(3, moderate.threads)
        assertFalse(moderate.allowSpinning)
        assertTrue(moderate.cooldownMs > 0L)

        val severe = ThermalExecutionMonitor.computeAdaptivePolicy(ThermalExecutionMonitor.STATUS_SEVERE, baseThreads = 6)
        assertEquals(2, severe.threads)
        assertFalse(severe.allowSpinning)
        assertTrue(severe.cooldownMs >= moderate.cooldownMs)

        val critical = ThermalExecutionMonitor.computeAdaptivePolicy(ThermalExecutionMonitor.STATUS_CRITICAL, baseThreads = 6)
        assertEquals(2, critical.threads)
        assertTrue(critical.cooldownMs > severe.cooldownMs)
    }

    @Test
    fun `applyPitchAndPolishInPlace handles zero and nonzero pitch in single pass`() {
        val sr = 16_000
        val count = sr / 2 // 500 ms
        val tmpDir = Files.createTempDirectory("nexo_single_pass_polish").toFile()
        try {
            val wavZero = File(tmpDir, "zero.wav")
            writeSineWav(wavZero, sr, count)
            val durZero = SpeechAudioPolish.applyPitchAndPolishInPlace(wavZero, 0f, SpeechPolishMode.PIPER_VITS)
            assertNotNull(durZero)
            assertTrue((durZero ?: 0L) in 400L..550L)

            val wavPitch = File(tmpDir, "pitch.wav")
            writeSineWav(wavPitch, sr, count)
            val durPitch = SpeechAudioPolish.applyPitchAndPolishInPlace(wavPitch, 2.0f, SpeechPolishMode.PIPER_VITS)
            assertNotNull(durPitch)
            assertTrue((durPitch ?: 0L) in 400L..550L)

            assertNull(SpeechAudioPolish.applyPitchAndPolishInPlace(File(tmpDir, "missing.wav"), 0f, SpeechPolishMode.VIENEU_48K))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun writeSineWav(file: File, sampleRate: Int, sampleCount: Int) {
        val dataBytes = sampleCount * 2
        val out = ByteArray(44 + dataBytes)
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataBytes)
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
            putInt(dataBytes)
            for (i in 0 until sampleCount) {
                val s = (sin(2.0 * PI * 330.0 * i / sampleRate) * 0.4 * 32767.0).toInt()
                putShort(s.toShort())
            }
        }
        file.writeBytes(out)
    }
}
