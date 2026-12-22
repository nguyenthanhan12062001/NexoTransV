package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.vieneu.FusedPromptPacker
import com.nexo.transvideo.core.speech.vieneu.NpzArchive
import com.nexo.transvideo.core.speech.vieneu.RepetitionHistory
import com.nexo.transvideo.core.speech.vieneu.VieNeuTurboSynthesizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VieNeuFusedAndInt8Test {

    @Test
    fun `FusedPromptPacker packs text column with 0 to textVocab minus 1 and audio pad 1024 only on cols 1 to 16`() {
        val phoneIds = intArrayOf(12, 999, -5)
        val refCodes = listOf(
            IntArray(16) { idx -> if (idx == 0) 7 else if (idx == 15) 2000 else idx + 1 },
        )
        val packed = FusedPromptPacker.packPrefillRows(
            phoneIds = phoneIds,
            refCodes = refCodes,
        )
        val width = FusedPromptPacker.ROW_WIDTH
        val totalRows = 2 + phoneIds.size + 1 + refCodes.size
        assertEquals(totalRows * width, packed.size)

        // Row 0: style token 16, cols 1..16 = 1024
        assertEquals(16L, packed[0])
        for (c in 1 until width) {
            assertEquals(1024L, packed[c])
        }
        // Row 1: tps token 3
        assertEquals(3L, packed[width])
        // Phone rows clamped into 0..418 (never 1024 in column 0)
        assertEquals(12L, packed[2 * width])
        assertEquals(418L, packed[3 * width])
        assertEquals(0L, packed[4 * width])
        // End text row: tpe token 4
        assertEquals(4L, packed[5 * width])
        // Ref audio row: col 0 = refSlot (7), cols 1..16 = codes (out-of-range mapped to 1024)
        val refBase = 6 * width
        assertEquals(7L, packed[refBase])
        assertEquals(7L, packed[refBase + 1])
        assertEquals(2L, packed[refBase + 2])
        assertEquals(1024L, packed[refBase + 16])
    }

    @Test
    fun `FusedPromptPacker packDecodeStepRow uses sgs on col 0 and validates codebook bounds`() {
        val prev = IntArray(16) { idx -> if (idx == 3) -1 else idx * 10 }
        val row = FusedPromptPacker.packDecodeStepRow(prevCodes = prev)
        assertEquals(17, row.size)
        assertEquals(5L, row[0])
        assertEquals(0L, row[1])
        assertEquals(1024L, row[1 + 3])
        assertEquals(150L, row[1 + 15])
    }

    @Test
    fun `FusedPromptPacker buildRepMask marks only seen channel codes`() {
        val history = RepetitionHistory(nChannels = 16, window = 8)
        history[0].add(42)
        history[15].add(1023)
        val mask = FusedPromptPacker.buildRepMask(history)
        assertEquals(16 * 1024, mask.size)
        assertEquals(1f, mask[42], 0f)
        assertEquals(0f, mask[41], 0f)
        assertEquals(1f, mask[15 * 1024 + 1023], 0f)
    }

    @Test
    fun `isTurboOnnxModel recognizes frame_q8 and INT8 prefill variants`() {
        val tmpDir = kotlin.io.path.createTempDirectory("vieneu_fused_test_").toFile()
        try {
            assertTrue(VieNeuTurboSynthesizer.isTurboOnnxModel("frame_q8.onnx", tmpDir.absolutePath))
            assertTrue(VieNeuTurboSynthesizer.isTurboOnnxModel("vieneu_prefill.int8.onnx", tmpDir.absolutePath))
            assertFalse(VieNeuTurboSynthesizer.isTurboOnnxModel("model.gguf", tmpDir.absolutePath))

            val fused = File(tmpDir, "frame_q8.onnx")
            fused.writeBytes(ByteArray(5000) { 1 })
            assertTrue(VieNeuTurboSynthesizer.isTurboOnnxModel("other.onnx", tmpDir.absolutePath))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `TtsVoiceCatalog registers INT8 and Fused Q8 packs under VIENEU_TURBO`() {
        assertEquals(TtsEngineKind.VIENEU_TURBO, TtsVoiceCatalog.engineForPack(TtsVoiceCatalog.PACK_VIENEU_ONNX_INT8))
        assertEquals(TtsEngineKind.VIENEU_TURBO, TtsVoiceCatalog.engineForPack(TtsVoiceCatalog.PACK_VIENEU_FUSED_Q8))
        assertEquals("VieNeu INT8 (25)", TtsVoiceCatalog.shortPackLabel(TtsVoiceCatalog.PACK_VIENEU_ONNX_INT8))
        assertEquals("VieNeu Q8 Fused (25)", TtsVoiceCatalog.shortPackLabel(TtsVoiceCatalog.PACK_VIENEU_FUSED_Q8))
        val int8Voices = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_VIENEU_ONNX_INT8)
        val fusedVoices = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_VIENEU_FUSED_Q8)
        assertTrue(int8Voices.isNotEmpty())
        assertEquals(int8Voices.size, fusedVoices.size)
        assertTrue(int8Voices.all { it.packId == TtsVoiceCatalog.PACK_VIENEU_ONNX_INT8 })
        assertTrue(fusedVoices.all { it.packId == TtsVoiceCatalog.PACK_VIENEU_FUSED_Q8 })
    }

    @Test
    fun `NpzArchive readFloatArraysByKeys loads only requested arrays and skips unused entries`() {
        val npzFile = File.createTempFile("heads_test_", ".npz")
        try {
            ZipOutputStream(FileOutputStream(npzFile)).use { zos ->
                zos.putNextEntry(ZipEntry("audio_emb.npy"))
                // Deliberately invalid bytes to prove this entry is never read/parsed.
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("xvec_w.npy"))
                zos.write(buildFloat32Npy(floatArrayOf(1.5f, -2.5f, 3.0f), shape = "(3,)"))
                zos.closeEntry()
            }
            val loaded = NpzArchive.readFloatArraysByKeys(npzFile, setOf("xvec_w", "missing_key"))
            assertEquals(setOf("xvec_w"), loaded.keys)
            val arr = loaded.getValue("xvec_w")
            assertEquals(3, arr.data.size)
            assertEquals(1.5f, arr.data[0], 1e-6f)
            assertEquals(-2.5f, arr.data[1], 1e-6f)
            assertEquals(3.0f, arr.data[2], 1e-6f)
        } finally {
            npzFile.delete()
        }
    }

    private fun buildFloat32Npy(values: FloatArray, shape: String): ByteArray {
        val dict = "{'descr': '<f4', 'fortran_order': False, 'shape': $shape, }"
        val rawHeader = dict.toByteArray(Charsets.ISO_8859_1)
        val totalHeader = 10 + rawHeader.size + 1 // + '\n'
        val pad = (64 - (totalHeader % 64)) % 64
        val headerLen = rawHeader.size + pad + 1
        val out = ByteBuffer.allocate(10 + headerLen + values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        out.put(byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte()))
        out.put(1.toByte()) // major
        out.put(0.toByte()) // minor
        out.putShort(headerLen.toShort())
        out.put(rawHeader)
        repeat(pad) { out.put(' '.code.toByte()) }
        out.put('\n'.code.toByte())
        values.forEach { out.putFloat(it) }
        return out.array()
    }
}
