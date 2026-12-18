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
import java.io.File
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
            1_600_000L,
        )
        writeSizedFile(
            File(root, "${ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI}/model.int8.onnx"),
            51_000_000L,
        )
        writeSizedFile(
            File(root, "${ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI}/tokens.txt"),
            12_000L,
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
        val validTokensContent = buildString {
            appendLine("<unk> 0")
            appendLine("<s> 1")
            appendLine("</s> 2")
            repeat(1500) { idx -> appendLine("tok_$idx ${idx + 3}") }
        }
        tokensFile.writeText(validTokensContent)
        assertFalse(DefaultModelCatalogRepository.looksLikeHtmlOrJson(tokensFile))

        val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
        repo.refreshState()
        val installedAsr = repo.modelPacks.value.first { it.id == ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI }
        assertEquals(ModelInstallState.INSTALLED, installedAsr.installState)
        assertTrue(tokensFile.exists())

        val htmlPadding = "x".repeat(11_000)
        tokensFile.writeText("<!DOCTYPE html><html><body>Error $htmlPadding</body></html>")
        assertTrue(DefaultModelCatalogRepository.looksLikeHtmlOrJson(tokensFile))

        repo.refreshState()
        val brokenAsr = repo.modelPacks.value.first { it.id == ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI }
        assertEquals(ModelInstallState.NOT_INSTALLED, brokenAsr.installState)
        assertFalse(tokensFile.exists())

        val jsonPayloadFile = File(root, "tmp_error.json")
        jsonPayloadFile.writeText("""{"error":"Entry not found"}""")
        assertTrue(DefaultModelCatalogRepository.looksLikeHtmlOrJson(jsonPayloadFile))
    }
}
