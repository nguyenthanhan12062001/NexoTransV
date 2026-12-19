package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.vieneu.AudioReferenceDecoder
import com.nexo.transvideo.core.speech.vieneu.VieNeuVoiceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class NanoVoiceCloningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `TtsVoiceCatalog merges cloned voices strictly in VieNeu Nano only`() {
        val clone = ClonedNanoVoiceInfo(
            id = "voice_abc123",
            name = "Giọng MC Của Tôi",
            gender = "Nam",
            description = "Voice Cloning · VieNeu Nano",
            createdAtEpochMs = 1700000000000L,
        )
        val nanoVoices = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_VIENEU_NANO, listOf(clone))
        val turboOnnxVoices = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_VIENEU_ONNX, listOf(clone))
        val turboGgufVoices = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_VIENEU_GGUF, listOf(clone))
        val piperVivosVoices = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_PIPER_VIVOS, listOf(clone))
        val piperVaisVoices = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_PIPER_VAIS1000, listOf(clone))

        // Nano includes clone at index 0 + 11 presets = 12
        assertEquals(12, nanoVoices.size)
        assertTrue(nanoVoices.first().isCloned)
        assertEquals("clone:voice_abc123", nanoVoices.first().voiceKey)
        assertEquals("Giọng MC Của Tôi", nanoVoices.first().displayName)
        assertEquals(TtsEngineKind.VIENEU_NANO, nanoVoices.first().engineKind)

        // Turbo and Piper NEVER contain Nano cloned voices
        assertTrue(turboOnnxVoices.none { it.isCloned || it.voiceKey == clone.voiceKey })
        assertTrue(turboGgufVoices.none { it.isCloned || it.voiceKey == clone.voiceKey })
        assertTrue(piperVivosVoices.none { it.isCloned || it.voiceKey == clone.voiceKey })
        assertTrue(piperVaisVoices.none { it.isCloned || it.voiceKey == clone.voiceKey })

        // Pack label shows clone count only when > 0
        assertEquals("VieNeu Nano (11)", TtsVoiceCatalog.shortPackLabel(TtsVoiceCatalog.PACK_VIENEU_NANO, 0))
        assertEquals("VieNeu Nano (11 + 1)", TtsVoiceCatalog.shortPackLabel(TtsVoiceCatalog.PACK_VIENEU_NANO, 1))

        // Display label resolves custom clone name cleanly
        val label = TtsVoiceCatalog.resolveDisplayLabel(
            engineKind = TtsEngineKind.VIENEU_NANO,
            packId = TtsVoiceCatalog.PACK_VIENEU_NANO,
            speakerId = 0,
            voiceKey = clone.voiceKey,
            clonedNanoVoices = listOf(clone),
        )
        assertEquals("VieNeu Nano · Giọng MC Của Tôi", label)
    }

    @Test
    fun `VieNeuVoiceStore save list load rename and delete cloned Nano voice`() {
        val cloningDir = tempFolder.newFolder("vieneu_nano_clones")
        val spk = FloatArray(VieNeuVoiceStore.SPEAKER_EMB_DIM) { (it + 1) * 0.001f }
        val style = FloatArray(VieNeuVoiceStore.STYLE_LEN * VieNeuVoiceStore.STYLE_DIM) { (it % 17) * 0.01f }

        val saved = VieNeuVoiceStore.saveClonedVoice(
            cloningDir = cloningDir,
            name = "Giọng Test 1",
            gender = "Nữ",
            speakerEmb = spk,
            styleTokens = style,
        )
        assertEquals("Giọng Test 1", saved.name)
        assertEquals(1, VieNeuVoiceStore.listClonedVoices(cloningDir).size)

        val loaded = VieNeuVoiceStore.loadClonedVoice(cloningDir, "clone:${saved.id}")
        assertNotNull(loaded)
        assertEquals("Giọng Test 1", loaded!!.name)
        assertEquals(VieNeuVoiceStore.SPEAKER_EMB_DIM, loaded.speakerEmb.size)
        assertEquals(VieNeuVoiceStore.STYLE_LEN * VieNeuVoiceStore.STYLE_DIM, loaded.styleTokens.size)

        assertTrue(VieNeuVoiceStore.renameClonedVoice(cloningDir, saved.id, "Giọng Đã Đổi Tên"))
        val afterRename = VieNeuVoiceStore.loadClonedVoice(cloningDir, "clone:${saved.id}")
        assertNotNull(afterRename)
        assertEquals("Giọng Đã Đổi Tên", afterRename!!.name)

        assertTrue(VieNeuVoiceStore.deleteClonedVoice(cloningDir, saved.id))
        assertNull(VieNeuVoiceStore.loadClonedVoice(cloningDir, "clone:${saved.id}"))
        assertFalse(VieNeuVoiceStore.deleteClonedVoice(cloningDir, saved.id))
    }

    @Test
    fun `AudioReferenceDecoder decodes stereo PCM16 WAV into mono float samples`() {
        val sampleRate = 24_000
        val seconds = 2
        val totalFrames = sampleRate * seconds
        val wavFile = File(tempFolder.root, "ref_stereo.wav")
        writeStereoPcm16Wav(wavFile, sampleRate, totalFrames)

        val decoded = AudioReferenceDecoder.decode(wavFile)
        assertEquals(sampleRate, decoded.sampleRate)
        assertTrue(decoded.samples.size >= sampleRate) // >= 1s after silence trim
        assertTrue(decoded.samples.any { kotlin.math.abs(it) > 0.1f })
    }

    @Test(expected = IllegalArgumentException::class)
    fun `AudioReferenceDecoder rejects audio shorter than half a second`() {
        val sampleRate = 16_000
        val wavFile = File(tempFolder.root, "too_short.wav")
        writeStereoPcm16Wav(wavFile, sampleRate, sampleRate / 5) // 0.2s
        AudioReferenceDecoder.decode(wavFile)
    }

    private fun writeStereoPcm16Wav(file: File, sampleRate: Int, frames: Int) {
        val channels = 2
        val dataBytes = frames * channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * 2)
            putShort((channels * 2).toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
        }.array()
        val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (sin(2.0 * PI * 440.0 * i / sampleRate) * 0.5 * 32767.0).toInt().toShort()
            pcm.putShort(s)
            pcm.putShort(s)
        }
        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcm.array())
        }
    }
}
