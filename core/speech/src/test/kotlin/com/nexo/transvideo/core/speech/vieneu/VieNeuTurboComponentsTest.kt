package com.nexo.transvideo.core.speech.vieneu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VieNeuTurboComponentsTest {

    @Test
    fun `bundled tokenizer encodes Vietnamese IPA and emotion cues without unk`() {
        val tokenizer = VieNeuTurboTokenizer.fromBundledResource()
        val ids = tokenizer.encode("<|emotion_1|> sˈin1 tʃˈaːw2 kˈaːk3 bˈaːn5.")
        assertTrue(ids.isNotEmpty())
        assertEquals(9, ids.first())
        assertFalse(ids.contains(43))
        assertTrue(tokenizer.encode("").isEmpty())
    }

    @Test
    fun `bundled voices json loads 25 curated VieNeu v3 Turbo presets`() {
        val loaded = VieNeuVoiceStore.loadTurboPresets(null)
        assertEquals(25, loaded.voices.size)
        assertEquals("Hải Đăng", loaded.defaultVoice)
        assertEquals("Hải Đăng", loaded.resolveName("Minh Quân"))
        val sorted = loaded.sortedEntries()
        assertNotNull(sorted.firstOrNull())
        assertEquals(1, sorted.first().featuredRank)
        assertTrue(loaded.voices.values.any { it.dialect == VieNeuDialect.SOUTH })
        assertTrue(loaded.voices.values.any { it.dialect == VieNeuDialect.NORTH })
    }

    @Test
    fun `npzArchive parses NPY v1 float32 and NPY v2 float16`() {
        val tmpZip = File.createTempFile("vieneu_npz_test_", ".npz")
        try {
            val f32 = buildNpyV1Float32(floatArrayOf(0.5f, -1.25f, 2.0f), "(3,)")
            val f16 = buildNpyV2Float16(shortArrayOf(0x3C00.toShort(), 0xC000.toShort()), "(1, 2)")
            ZipOutputStream(tmpZip.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("text_emb.npy"))
                zos.write(f32)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("half.npy"))
                zos.write(f16)
                zos.closeEntry()
            }
            val parsed = NpzArchive.readFloatArrays(tmpZip)
            assertEquals(2, parsed.size)
            assertEquals(0.5f, parsed["text_emb"]!!.data[0], 1e-6f)
            assertEquals(-1.25f, parsed["text_emb"]!!.data[1], 1e-6f)
            assertEquals(1.0f, parsed["half"]!!.data[0], 1e-3f)
            assertEquals(-2.0f, parsed["half"]!!.data[1], 1e-3f)
        } finally {
            tmpZip.delete()
        }
    }

    @Test
    fun `chunker preserves emotion tags and en spans and normalizes Vietnamese text`() {
        val input = "[chuckle] Ông ấy nói: \"Hôm nay trời 25°C, họp lúc 9h30.\" Còn <en>AI Studio</en> rất mượt!\n\nĐoạn hai ngắn."
        val plan = VieNeuChunker.normalizeToChunksWithGaps(input, maxChars = 140, minChunkChars = 10)
        assertTrue(plan.chunks.size >= 2)
        assertTrue(plan.chunks.first().contains("<|emotion_1|>"))
        assertTrue(plan.chunks.any { it.contains("<en>AI Studio</en>") })
        assertTrue(plan.chunks.any { it.contains("chín giờ ba mươi phút") })
        assertTrue(plan.gaps.contains(VieNeuGapType.PARA))
        assertEquals(plan.chunks.size - 1, plan.gaps.size)
    }

    @Test
    fun `isTurboOnnxModel distinguishes ONNX FP32 prefill from GGUF models`() {
        assertTrue(VieNeuTurboSynthesizer.isTurboOnnxModel("/tmp/vieneu_prefill.onnx", "/tmp"))
        assertFalse(VieNeuTurboSynthesizer.isTurboOnnxModel("/tmp/vieneu-v3-turbo-bf16.gguf", "/tmp"))
        assertEquals(
            VieNeuTurboOnnxEngine.DEFAULT_TEMPERATURE,
            VieNeuTurboSynthesizer.noiseScaleToTurboTemperature(0.667f),
            1e-3f,
        )
    }

    @Test
    fun `vieNeuTurboUtils handles frame cap, pad stripping, and speaker anchor`() {
        assertEquals(VieNeuTurboUtils.SINGLE_WORD_MAX_FRAMES, VieNeuTurboUtils.maxExpectedFrames("<|emotion_1|>"))
        assertEquals(18, VieNeuTurboUtils.maxExpectedFrames("sˈin1 tʃˈaːw2"))
        val stripped = VieNeuTurboUtils.stripEncoderPadFrame(
            listOf(intArrayOf(12, 34), intArrayOf(VieNeuTurboUtils.ENCODER_PAD_CODE, 99)),
        )!!
        assertEquals(1, stripped.size)
        val anchor = VieNeuTurboUtils.speakerAnchor(
            speakerEmb = FloatArray(4) { (it + 1).toFloat() },
            xvecW = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f),
            xvecB = floatArrayOf(0f, 0f),
            lnW = floatArrayOf(1f, 1f),
            lnB = floatArrayOf(0f, 0f),
            lnEps = 1e-5f,
            hiddenSize = 2,
            spkDim = 4,
        )
        assertEquals(-1.0f, anchor[0], 1e-3f)
        assertEquals(1.0f, anchor[1], 1e-3f)
    }

    @Test
    fun `trimEdgeSilence strips leading and trailing silence before reference capping`() {
        val sr = 48_000
        val leadSilence = FloatArray(sr * 2) // 2s silence
        val speech = FloatArray(sr * 3) { idx -> if (idx % 2 == 0) 0.5f else -0.5f }
        val tailSilence = FloatArray(sr * 2)
        val combined = leadSilence + speech + tailSilence
        val trimmed = VieNeuAudioDsp.trimEdgeSilence(combined, sr, topDb = 30f)
        assertTrue("Expected trimmed length (${trimmed.size}) < combined (${combined.size})", trimmed.size < combined.size - sr * 3)
        assertTrue("Expected speech preserved (>= 2.5s)", trimmed.size >= (sr * 2.5f).toInt())
    }

    private fun buildNpyV1Float32(values: FloatArray, shapeTuple: String): ByteArray {
        val rawHeader = "{'descr': '<f4', 'fortran_order': False, 'shape': $shapeTuple, }"
        val padLen = (16 - ((10 + rawHeader.length + 1) % 16)) % 16
        val headerBytes = (rawHeader + " ".repeat(padLen) + "\n").toByteArray(Charsets.ISO_8859_1)
        val bb = ByteBuffer.allocate(10 + headerBytes.size + values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(0x93.toByte())
        bb.put("NUMPY".toByteArray(Charsets.US_ASCII))
        bb.put(1)
        bb.put(0)
        bb.putShort(headerBytes.size.toShort())
        bb.put(headerBytes)
        for (v in values) bb.putFloat(v)
        return bb.array()
    }

    private fun buildNpyV2Float16(halfBits: ShortArray, shapeTuple: String): ByteArray {
        val rawHeader = "{'descr': '<f2', 'fortran_order': False, 'shape': $shapeTuple, }"
        val padLen = (16 - ((12 + rawHeader.length + 1) % 16)) % 16
        val headerBytes = (rawHeader + " ".repeat(padLen) + "\n").toByteArray(Charsets.ISO_8859_1)
        val bb = ByteBuffer.allocate(12 + headerBytes.size + halfBits.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(0x93.toByte())
        bb.put("NUMPY".toByteArray(Charsets.US_ASCII))
        bb.put(2)
        bb.put(0)
        bb.putInt(headerBytes.size)
        bb.put(headerBytes)
        for (h in halfBits) bb.putShort(h)
        return bb.array()
    }
}
