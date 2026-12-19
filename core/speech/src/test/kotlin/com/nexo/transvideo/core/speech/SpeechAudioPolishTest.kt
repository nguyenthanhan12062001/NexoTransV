package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.speech.vieneu.LoadedTurboVoices
import com.nexo.transvideo.core.speech.vieneu.VieNeuDialect
import com.nexo.transvideo.core.speech.vieneu.VieNeuTurboVoiceData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class SpeechAudioPolishTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `polish removes DC offset normalizes quiet speech and fades edges without clipping`() {
        val sr = 16_000
        val n = sr / 2
        val raw = FloatArray(n) { i ->
            val tone = 0.04f * sin(2.0 * PI * 300.0 * i / sr).toFloat()
            tone + 0.12f // DC offset + quiet signal
        }
        val polished = SpeechAudioPolish.polish(raw, sr, SpeechPolishMode.PIPER_VITS)
        assertTrue(polished.isNotEmpty())
        assertTrue(polished.all { it.isFinite() && abs(it) <= 1f })

        val mean = polished.average().toFloat()
        assertTrue("Expected DC offset near 0, got $mean", abs(mean) < 0.015f)

        val rms = sqrt(polished.map { it.toDouble() * it.toDouble() }.average()).toFloat()
        assertTrue("Expected normalized loudness > 0.08, got $rms", rms > 0.08f)

        assertTrue("Expected faded start edge", abs(polished.first()) < 0.01f)
        assertTrue("Expected faded end edge", abs(polished.last()) < 0.01f)
    }

    @Test
    fun `polish VIENEU_48K preserves length and soft limits loud peaks`() {
        val sr = 48_000
        val n = sr / 4
        val raw = FloatArray(n) { i ->
            val s = 0.99f * sin(2.0 * PI * 440.0 * i / sr).toFloat()
            if (i == 100) Float.NaN else s
        }
        val polished = SpeechAudioPolish.polish(raw, sr, SpeechPolishMode.VIENEU_48K)
        assertEquals(n, polished.size)
        assertTrue(polished.all { it.isFinite() && abs(it) <= 0.98f })
        assertTrue("Expected faded start edge", abs(polished.first()) < 0.01f)
        assertTrue("Expected faded end edge", abs(polished.last()) < 0.01f)
    }

    @Test
    fun `polish keeps silent clip safe`() {
        val silent = FloatArray(1600)
        val out = SpeechAudioPolish.polish(silent, 16_000, SpeechPolishMode.PIPER_VITS)
        assertEquals(silent.size, out.size)
        assertTrue(out.all { it == 0f })
    }

    @Test
    fun `applyInPlace polishes mono PCM16 WAV file and returns valid duration`() {
        val sr = 16_000
        val pad = sr / 5 // 200 ms leading & trailing silence
        val body = sr / 2 // 500 ms speech tone
        val total = pad * 2 + body
        val pcm = ShortArray(total) { i ->
            if (i in pad until (pad + body)) {
                (0.05f * sin(2.0 * PI * 280.0 * i / sr) * 32767f).roundToInt().toShort()
            } else {
                0
            }
        }
        val wavFile = File(tempFolder.newFolder("wav"), "vivos.wav")
        writeMonoWav(wavFile, sr, pcm)

        val durationMs = SpeechAudioPolish.applyInPlace(wavFile, SpeechPolishMode.PIPER_VITS)
        assertNotNull(durationMs)
        assertTrue("Expected trimmed duration between 450ms and 750ms, got $durationMs", durationMs!! in 450L..750L)
        assertTrue(wavFile.length() > 44L)
    }

    @Test
    fun `LoadedTurboVoices resolveName handles exact alias trimmed and case-insensitive names`() {
        val female = VieNeuTurboVoiceData(
            name = "Ngọc Huyền",
            gender = "Nữ",
            description = "Nữ nhẹ nhàng",
            region = "Bắc",
            featuredRank = 8,
            aliases = listOf("ngoc_huyen"),
            speakerEmb = FloatArray(192) { 0.1f },
            codes = null,
            dialect = VieNeuDialect.NORTH,
        )
        val loaded = LoadedTurboVoices(
            defaultVoice = "Ngọc Huyền",
            voices = mapOf("Ngọc Huyền" to female),
            aliases = mapOf("ngoc_huyen" to "Ngọc Huyền"),
        )
        assertEquals("Ngọc Huyền", loaded.resolveName("Ngọc Huyền"))
        assertEquals("Ngọc Huyền", loaded.resolveName("  Ngọc Huyền  "))
        assertEquals("Ngọc Huyền", loaded.resolveName("ngọc huyền"))
        assertEquals("Ngọc Huyền", loaded.resolveName("NGOC_HUYEN"))
    }

    @Test
    fun `TtsVoiceCatalog favoriteId is deterministic per pack and voiceKey`() {
        assertEquals(
            "tts-vieneu-turbo-onnx-fp32::Ngọc Huyền",
            TtsVoiceCatalog.favoriteId(TtsVoiceCatalog.PACK_VIENEU_ONNX, "Ngọc Huyền"),
        )
        assertEquals(
            "tts-piper-vi-vivos-x-low::vivos_12",
            TtsVoiceCatalog.favoriteId(TtsVoiceCatalog.PACK_PIPER_VIVOS, "vivos_12"),
        )
    }

    private fun writeMonoWav(file: File, sampleRate: Int, pcm: ShortArray) {
        val dataBytes = pcm.size * 2
        val bytes = ByteArray(44 + dataBytes)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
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
            for (s in pcm) putShort(s)
        }
        file.writeBytes(bytes)
    }
}
