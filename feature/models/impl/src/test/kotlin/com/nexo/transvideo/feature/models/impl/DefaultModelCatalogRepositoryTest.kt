package com.nexo.transvideo.feature.models.impl

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultModelCatalogRepositoryTest {

    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Main
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
    }

    private val probe = object : HardwareProbeGateway {
        override suspend fun probe(): Result<HardwareCapability> =
            Result.success(HardwareCapability(8, 4, 4, false, "", "none"))
    }

    private fun writeSizedFile(file: File, bytes: Long) {
        file.parentFile?.mkdirs()
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(bytes)
        }
    }

    @Test
    fun `legacy silero_vad onnx is deleted and does not mark vad pack installed`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.filesDir, "offline_models")
        root.deleteRecursively()

        val legacyVad = File(root, "${ModelCatalogDefaults.PACK_VAD_SILERO}/silero_vad.onnx")
        writeSizedFile(legacyVad, 2_000_000L)
        assertTrue(legacyVad.exists())

        val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
        repo.refreshState()

        val vadPack = repo.modelPacks.value.first { it.id == ModelCatalogDefaults.PACK_VAD_SILERO }
        assertEquals("silero_vad_v5.onnx", vadPack.files.first().relativePath)
        assertEquals(ModelInstallState.NOT_INSTALLED, vadPack.installState)
        assertFalse(repo.readiness.value.vadReady)
        assertFalse(legacyVad.exists())
    }

    @Test
    fun `resolvePhase1Models resolves silero_vad_v5 onnx when required packs are installed`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.filesDir, "offline_models")
        root.deleteRecursively()

        writeSizedFile(
            File(root, "${ModelCatalogDefaults.PACK_VAD_SILERO}/silero_vad_v5.onnx"),
            2_313_101L,
        )
        writeSizedFile(
            File(root, "${ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI}/model.int8.onnx"),
            51_000_000L,
        )
        writeSizedFile(
            File(root, "${ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI}/tokens.txt"),
            315_894L,
        )
        writeSizedFile(
            File(root, "${ModelCatalogDefaults.PACK_MT_HYMT_1_8B}/HY-MT1.5-1.8B-Q4_K_M.gguf"),
            305_000_000L,
        )

        val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
        val resolved = repo.resolvePhase1Models(SourceLanguage.CHINESE).getOrThrow()

        assertTrue(resolved.vadModelPath.endsWith("silero_vad_v5.onnx"))
        assertEquals("sensevoice", resolved.asrModelKind)
        assertTrue(repo.readiness.value.isPhase1Ready)
    }

    @Test
    fun `sensevoice tokens starting with unk tag stays installed while html error payload is purged`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.filesDir, "offline_models")
        root.deleteRecursively()

        val asrModel = File(root, "${ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI}/model.int8.onnx")
        writeSizedFile(asrModel, 51_000_000L)

        val tokensFile = File(root, "${ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI}/tokens.txt")
        tokensFile.parentFile?.mkdirs()
        val expectedTokensBytes = 315_894
        val validTokensPrefix = buildString {
            appendLine("<unk> 0")
            appendLine("<s> 1")
            appendLine("</s> 2")
            repeat(1500) { idx -> appendLine("tok_$idx ${idx + 3}") }
        }
        val validTokensContent = validTokensPrefix.padEnd(expectedTokensBytes, ' ')
        tokensFile.writeText(validTokensContent, Charsets.US_ASCII)
        assertEquals(expectedTokensBytes.toLong(), tokensFile.length())
        assertFalse(DefaultModelCatalogRepository.looksLikeHtmlOrJson(tokensFile))

        val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
        repo.refreshState()
        val installedAsr = repo.modelPacks.value.first { it.id == ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI }
        assertEquals(ModelInstallState.INSTALLED, installedAsr.installState)
        assertTrue(tokensFile.exists())

        val htmlPayload = ("<!DOCTYPE html><html><body>Error </body></html>").padEnd(expectedTokensBytes, 'x')
        tokensFile.writeText(htmlPayload, Charsets.US_ASCII)
        assertTrue(DefaultModelCatalogRepository.looksLikeHtmlOrJson(tokensFile))

        repo.refreshState()
        val brokenAsr = repo.modelPacks.value.first { it.id == ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI }
        assertEquals(ModelInstallState.NOT_INSTALLED, brokenAsr.installState)
        assertFalse(tokensFile.exists())

        val jsonPayloadFile = File(root, "tmp_error.json")
        jsonPayloadFile.writeText("""{"error":"Entry not found"}""")
        assertTrue(DefaultModelCatalogRepository.looksLikeHtmlOrJson(jsonPayloadFile))
    }

    @Test
    fun `content-range parsing and sha256 digest verification helpers work accurately`() {
        assertEquals(2048L, DefaultModelCatalogRepository.parseTotalFromContentRange("bytes 512-1023/2048"))
        assertEquals(null, DefaultModelCatalogRepository.parseTotalFromContentRange("bytes 512-1023/*"))
        assertEquals(null, DefaultModelCatalogRepository.parseTotalFromContentRange(null))

        val context = RuntimeEnvironment.getApplication()
        val f = File(context.cacheDir, "sha_test.bin")
        f.writeText("abc", Charsets.UTF_8)
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            DefaultModelCatalogRepository.computeSha256Hex(f),
        )
    }

    private fun createTarBz2(outFile: File, entries: List<Pair<String, ByteArray>>) {
        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { fos ->
            BZip2CompressorOutputStream(fos).use { bzos ->
                TarArchiveOutputStream(bzos).use { tos ->
                    tos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    entries.forEach { (name, bytes) ->
                        val entry = TarArchiveEntry(name).apply { size = bytes.size.toLong() }
                        @Suppress("UNCHECKED_CAST")
                        val archiveOut = tos as org.apache.commons.compress.archivers.ArchiveOutputStream<org.apache.commons.compress.archivers.ArchiveEntry>
                        archiveOut.putArchiveEntry(entry)
                        tos.write(bytes)
                        tos.closeArchiveEntry()
                    }
                    tos.finish()
                }
            }
        }
    }

    @Test
    fun `extractTarBz2Archive extracts valid files and blocks zip slip traversal`() {
        val context = RuntimeEnvironment.getApplication()
        val dir = File(context.cacheDir, "tar_bz2_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val goodArchive = File(dir, "good.tar.bz2")
        val payload = "onnx-bytes".toByteArray(Charsets.UTF_8)
        createTarBz2(goodArchive, listOf("sherpa-onnx-spleeter-2stems-fp16/vocals.onnx" to payload))

        val destDir = File(dir, "extract")
        DefaultModelCatalogRepository.extractTarBz2Archive(goodArchive, destDir)
        val extracted = File(destDir, "sherpa-onnx-spleeter-2stems-fp16/vocals.onnx")
        assertTrue(extracted.exists())
        assertEquals("onnx-bytes", extracted.readText(Charsets.UTF_8))

        val evilArchive = File(dir, "evil.tar.bz2")
        createTarBz2(evilArchive, listOf("../../escape.txt" to "pwn".toByteArray(Charsets.UTF_8)))
        val threw = runCatching {
            DefaultModelCatalogRepository.extractTarBz2Archive(evilArchive, destDir)
        }.isFailure
        assertTrue("Zip-Slip archive must be rejected", threw)
    }

    @Test
    fun `resolveVocalSeparatorModel and resolveDiarizationModels detect extracted files`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.filesDir, "offline_models")
        root.deleteRecursively()

        writeSizedFile(
            File(root, "${ModelCatalogDefaults.PACK_SEP_SPLEETER_FP16}/sherpa-onnx-spleeter-2stems-fp16/vocals.onnx"),
            1024L,
        )
        writeSizedFile(
            File(root, "${ModelCatalogDefaults.PACK_DIAR_PYANNOTE_3DSPEAKER}/sherpa-onnx-pyannote-segmentation-3-0/model.onnx"),
            1024L,
        )
        writeSizedFile(
            File(root, "${ModelCatalogDefaults.PACK_DIAR_PYANNOTE_3DSPEAKER}/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"),
            6_000_000L,
        )

        val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
        val sepPath = repo.resolveVocalSeparatorModel().getOrThrow()
        assertTrue(sepPath.endsWith("vocals.onnx"))

        val (segPath, embPath) = repo.resolveDiarizationModels().getOrThrow()
        assertTrue(segPath.endsWith("model.onnx"))
        assertTrue(embPath.endsWith("3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"))
    }

    @Test
    fun `resolveTtsModels requires complete espeak-ng-data for Piper`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.filesDir, "offline_models")
        root.deleteRecursively()

        val piperDir = File(root, ModelCatalogDefaults.PACK_TTS_PIPER_VI)
        writeSizedFile(File(piperDir, "vi_VN-vais1000-medium.onnx"), 21_000_000L)
        writeSizedFile(File(piperDir, "tokens.txt"), 921L)

        val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
        assertTrue(repo.resolveTtsModels(com.nexo.transvideo.core.model.TtsEngineKind.PIPER).isFailure)

        val espeakDir = File(piperDir, "espeak-ng-data")
        listOf("phontab", "phonindex", "phondata", "intonations").forEach { name ->
            writeSizedFile(File(espeakDir, name), 128L)
        }

        val resolved = repo.resolveTtsModels(com.nexo.transvideo.core.model.TtsEngineKind.PIPER).getOrThrow()
        assertEquals(espeakDir.absolutePath, resolved.espeakDataDir)
    }
}
