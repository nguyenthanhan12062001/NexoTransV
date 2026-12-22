package com.nexo.transvideo.feature.models.impl

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultModelCatalogTtsAndOcrTest {

    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Main
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
    }

    private val probe = object : HardwareProbeGateway {
        override suspend fun probe(): Result<HardwareCapability> =
            Result.success(HardwareCapability(8, 4, 4, false, "", "none"))
    }

    @Test
    fun `VieNeu packs skip sha256 verification`() {
        val catalog = ModelCatalogDefaults.initialCatalog()
        val vieneuPacks = catalog.filter {
            it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_NANO ||
                it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_ONNX ||
                it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO
        }
        assertEquals(3, vieneuPacks.size)
        vieneuPacks.forEach { pack ->
            pack.files.forEach { spec ->
                assertNull("VieNeu file ${spec.fileName} must not enforce sha256", spec.sha256)
            }
        }
    }

    @Test
    fun `resolveTtsModels resolves installed VieNeu v3 Nano ONNX pack`(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val modelsRoot = File(context.filesDir, "offline_models")
        modelsRoot.deleteRecursively()
        try {
            val nanoPack = ModelCatalogDefaults.initialCatalog()
                .first { it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_NANO }
            seedPackFiles(File(modelsRoot, nanoPack.id), nanoPack.files)

            val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
            repo.refreshState()

            val resolved = repo.resolveTtsModels(
                preferredKind = TtsEngineKind.VIENEU_NANO,
                preferredPackId = ModelCatalogDefaults.PACK_TTS_VIENEU_NANO,
            ).getOrThrow()
            assertEquals(TtsEngineKind.VIENEU_NANO, resolved.engineKind)
            assertTrue(resolved.modelFile.endsWith("vector_estimator.onnx"))
            assertTrue(resolved.codecFile.endsWith("codec_decoder.onnx"))
        } finally {
            modelsRoot.deleteRecursively()
        }
    }

    @Test
    fun `Official INT8 pack skips sha256 and resolves vieneu_prefill`(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val modelsRoot = File(context.filesDir, "offline_models")
        modelsRoot.deleteRecursively()
        try {
            val int8Pack = ModelCatalogDefaults.initialCatalog()
                .first { it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_INT8 }
            int8Pack.files.forEach { spec ->
                assertNull("Official INT8 file ${spec.fileName} must not enforce sha256", spec.sha256)
                if (spec.fileName.startsWith("vieneu_") || spec.fileName == "config.json" || spec.fileName == "tokenizer.json") {
                    assertTrue(spec.downloadUrl.contains("/onnx_int8/${spec.fileName}"))
                }
            }
            seedPackFiles(File(modelsRoot, int8Pack.id), int8Pack.files)

            val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
            repo.refreshState()

            val resolved = repo.resolveTtsModels(
                preferredKind = TtsEngineKind.VIENEU_TURBO,
                preferredPackId = ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_INT8,
            ).getOrThrow()
            assertEquals(TtsEngineKind.VIENEU_TURBO, resolved.engineKind)
            assertTrue(resolved.modelFile.endsWith("vieneu_prefill.onnx"))
            assertTrue(resolved.codecFile.endsWith("moss_audio_tokenizer_decode_step.onnx"))
        } finally {
            modelsRoot.deleteRecursively()
        }
    }

    @Test
    fun `Fused Q8 pack pins exact bytes and sha256 for all 6 shards and resolves frame_q8`(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val modelsRoot = File(context.filesDir, "offline_models")
        modelsRoot.deleteRecursively()
        try {
            val fusedPack = ModelCatalogDefaults.initialCatalog()
                .first { it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_FUSED_Q8 }
            val shards = fusedPack.files.filter { it.fileName.startsWith("frame_q8.") }
            assertEquals(6, shards.size)
            assertEquals(177_690_683L, shards.sumOf { it.expectedExactBytes ?: 0L })
            shards.forEach { spec ->
                assertTrue("Missing sha256 for ${spec.fileName}", !spec.sha256.isNullOrBlank())
                assertEquals(64, spec.sha256!!.length)
                assertTrue(spec.downloadUrl.contains("khanhphan/sonabooks-vieneu-onnx/resolve/main/turbo/${spec.fileName}"))
            }

            // Seed lightweight synthetic files for ModelPathResolver (bypasses full 177 MB download).
            val packDir = File(modelsRoot, fusedPack.id).apply { mkdirs() }
            fusedPack.files.forEach { spec ->
                if (spec.optional) return@forEach
                val f = File(packDir, spec.relativePath)
                f.parentFile?.mkdirs()
                val size = maxOf(DefaultModelCatalogRepository.MIN_BINARY_MODEL_BYTES, 4096L).toInt()
                f.writeBytes(ByteArray(size) { 3 })
            }

            val resolved = ModelPathResolver.resolveTtsModels(
                packs = listOf(fusedPack.copy(installState = com.nexo.transvideo.core.model.ModelInstallState.INSTALLED)),
                modelsRootDir = modelsRoot,
                appFilesDir = context.filesDir,
                preferredKind = TtsEngineKind.VIENEU_TURBO,
                preferredPackId = ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_FUSED_Q8,
            ).getOrThrow()
            assertEquals(TtsEngineKind.VIENEU_TURBO, resolved.engineKind)
            assertTrue(resolved.modelFile.endsWith("frame_q8.onnx"))
            assertTrue(resolved.codecFile.endsWith("moss_audio_tokenizer_decode_step.onnx"))
        } finally {
            modelsRoot.deleteRecursively()
        }
    }

    @Test
    fun `resolveTtsModels honors preferredPackId when multiple Piper packs are installed`(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val modelsRoot = File(context.filesDir, "offline_models")
        modelsRoot.deleteRecursively()
        try {
            val catalog = ModelCatalogDefaults.initialCatalog()
            val vaisPack = catalog.first { it.id == ModelCatalogDefaults.PACK_TTS_PIPER_VI }
            val vivosPack = catalog.first { it.id == ModelCatalogDefaults.PACK_TTS_PIPER_VI_VIVOS }
            seedPackFiles(File(modelsRoot, vaisPack.id), vaisPack.files)
            seedPackFiles(File(modelsRoot, vivosPack.id), vivosPack.files)

            val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
            repo.refreshState()

            val resolvedVivos = repo.resolveTtsModels(
                preferredKind = TtsEngineKind.PIPER,
                preferredPackId = ModelCatalogDefaults.PACK_TTS_PIPER_VI_VIVOS,
            ).getOrThrow()
            assertTrue(resolvedVivos.modelFile.contains("vivos"))

            val resolvedVais = repo.resolveTtsModels(
                preferredKind = TtsEngineKind.PIPER,
                preferredPackId = ModelCatalogDefaults.PACK_TTS_PIPER_VI,
            ).getOrThrow()
            assertTrue(resolvedVais.modelFile.contains("vais1000"))
        } finally {
            modelsRoot.deleteRecursively()
        }
    }

    @Test
    fun `resolveOcrModels locates installed PaddleOCR v4 files`(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val modelsRoot = File(context.filesDir, "offline_models")
        modelsRoot.deleteRecursively()
        try {
            val ocrPack = ModelCatalogDefaults.initialCatalog().first { it.id == ModelCatalogDefaults.PACK_OCR_PADDLE_V4 }
            seedPackFiles(File(modelsRoot, ocrPack.id), ocrPack.files)

            val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
            repo.refreshState()

            val resolved = repo.resolveOcrModels().getOrThrow()
            assertTrue(File(resolved.detModelPath).exists())
            assertTrue(File(resolved.recModelPath).exists())
            assertTrue(File(resolved.keysPath).exists())
        } finally {
            modelsRoot.deleteRecursively()
        }
    }

    private fun seedPackFiles(
        dir: File,
        specs: List<com.nexo.transvideo.core.model.ModelFileSpec>,
    ) {
        dir.mkdirs()
        for (spec in specs) {
            if (spec.optional) continue
            val marker = spec.extractedMarkerPath
            if (marker != null) {
                val reqs = spec.extractedRequiredPaths.ifEmpty { listOf(marker) }
                reqs.forEach { rel ->
                    val f = File(dir, rel)
                    f.parentFile?.mkdirs()
                    f.writeBytes(ByteArray(32) { 2 })
                }
            } else {
                val f = File(dir, spec.relativePath)
                f.parentFile?.mkdirs()
                if (spec.fileName.equals("tokens.txt", ignoreCase = true)) {
                    f.writeText("a 0\nb 1\n".repeat(maxOf(1, (spec.expectedMinBytes.toInt() / 8) + 1)))
                } else {
                    val minSize = maxOf(
                        DefaultModelCatalogRepository.MIN_BINARY_MODEL_BYTES,
                        spec.expectedMinBytes,
                    ).toInt()
                    f.writeBytes(ByteArray(minSize) { 1 })
                }
            }
        }
    }
}
