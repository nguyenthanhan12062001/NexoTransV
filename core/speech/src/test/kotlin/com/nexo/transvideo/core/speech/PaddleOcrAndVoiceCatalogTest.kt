package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.vieneu.VieNeuVoiceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaddleOcrAndVoiceCatalogTest {

    @Test
    fun `decodeCtcMatrix collapses repeats and skips blank token`() {
        val keys = listOf("", "你", "好", "呀")
        val timeSteps = arrayOf(
            floatArrayOf(0.95f, 0.01f, 0.02f, 0.02f), // blank
            floatArrayOf(0.05f, 0.90f, 0.03f, 0.02f), // 你
            floatArrayOf(0.05f, 0.85f, 0.05f, 0.05f), // duplicate 你
            floatArrayOf(0.92f, 0.02f, 0.04f, 0.02f), // blank
            floatArrayOf(0.04f, 0.02f, 0.88f, 0.06f), // 好
        )
        val (text, conf) = PaddleOcrHelpers.decodeCtcMatrix(timeSteps, keys)
        assertEquals("你好", text)
        assertEquals(0.89f, conf, 0.01f)
    }

    @Test
    fun `computeFrameSignature and signatureDiff distinguish identical vs changed bands`() {
        val dark = IntArray(64 * 16) { 0xFF101010.toInt() }
        val bright = IntArray(64 * 16) { 0xFFEFEFEF.toInt() }
        val sigDark = PaddleOcrHelpers.computeFrameSignature(dark, 64, 16)
        val sigDark2 = PaddleOcrHelpers.computeFrameSignature(dark, 64, 16)
        val sigBright = PaddleOcrHelpers.computeFrameSignature(bright, 64, 16)

        assertEquals(0f, PaddleOcrHelpers.signatureDiff(sigDark, sigDark2), 0.001f)
        assertTrue(PaddleOcrHelpers.signatureDiff(sigDark, sigBright) > 180f)
    }

    @Test
    fun `mergeFrameObservations combines consecutive similar cues and splits distinct ones`() {
        val merged = PaddleOcrHelpers.mergeFrameObservations(
            observations = listOf(
                Triple(1_000L, "你好世界", 0.82f),
                Triple(2_000L, "你好世界", 0.91f),
                Triple(3_000L, "你好世界", 0.87f),
                Triple(5_000L, "欢迎光临", 0.94f),
            ),
            sampleIntervalMs = 1_000L,
        )
        assertEquals(2, merged.size)
        assertEquals(1_000L, merged[0].startMs)
        assertEquals(4_000L, merged[0].endMs)
        assertEquals("你好世界", merged[0].text)
        assertEquals(5_000L, merged[1].startMs)
        assertEquals(6_000L, merged[1].endMs)
        assertEquals("欢迎光临", merged[1].text)
    }

    @Test
    fun `TtsVoiceCatalog exposes full voice counts for all TTS model families`() {
        val vais = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_PIPER_VAIS1000)
        val vivos = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_PIPER_VIVOS)
        val vieneuNano = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_VIENEU_NANO)
        val vieneuOnnx = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_VIENEU_ONNX)
        val vieneuGguf = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_VIENEU_GGUF)

        assertEquals(1, vais.size)
        assertEquals(65, vivos.size)
        assertEquals(0, vivos.first().speakerId)
        assertEquals(64, vivos.last().speakerId)
        assertEquals(11, vieneuNano.size)
        assertEquals("Minh Quân", vieneuNano.first().voiceKey)
        assertEquals(25, vieneuOnnx.size)
        assertEquals(25, vieneuGguf.size)

        // Verify region parsing distinguishes male gender "Nam" from Southern region "Nam".
        val minhQuan = vieneuNano.first { it.voiceKey == "Minh Quân" }
        assertEquals("Nam", minhQuan.gender)
        assertEquals("Bắc", minhQuan.region)
        assertEquals(TtsEngineKind.VIENEU_NANO, minhQuan.engineKind)

        val adam = vieneuNano.first { it.voiceKey == "Adam" }
        assertEquals("Nam", adam.gender)
        assertEquals("Nam", adam.region)

        val aiHan = vieneuNano.first { it.voiceKey == "Ái Hân" }
        assertEquals("Nữ", aiHan.gender)
        assertEquals("Nam", aiHan.region)

        val label = TtsVoiceCatalog.resolveDisplayLabel(
            engineKind = TtsEngineKind.PIPER,
            packId = TtsVoiceCatalog.PACK_PIPER_VIVOS,
            speakerId = 12,
            voiceKey = "vivos_12",
        )
        assertTrue(label.contains("VIVOS"))
        assertTrue(label.contains("12"))

        val nanoLabel = TtsVoiceCatalog.resolveDisplayLabel(
            engineKind = TtsEngineKind.VIENEU_NANO,
            packId = TtsVoiceCatalog.PACK_VIENEU_NANO,
            speakerId = 0,
            voiceKey = "Minh Quân",
        )
        assertTrue(nanoLabel.contains("VieNeu Nano"))
        assertTrue(nanoLabel.contains("Minh Quân"))
    }

    @Test
    fun `VieNeuVoiceStore loads bundled Nano presets with valid embedding and style shapes`() {
        val (defaultName, presets) = VieNeuVoiceStore.loadNanoPresets()
        assertEquals("Minh Quân", defaultName)
        assertEquals(11, presets.size)
        presets.values.forEach { v ->
            assertEquals("Expected 192-d speakerEmb for ${v.name}", VieNeuVoiceStore.SPEAKER_EMB_DIM, v.speakerEmb.size)
            assertEquals(
                "Expected 50x256 styleTokens for ${v.name}",
                VieNeuVoiceStore.STYLE_LEN * VieNeuVoiceStore.STYLE_DIM,
                v.styleTokens.size,
            )
        }
        assertEquals("Minh Quân", VieNeuVoiceStore.resolveNanoVoiceName(presets, "  minh quân "))
    }
}
