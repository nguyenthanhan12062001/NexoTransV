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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger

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
        createTarBz2(
            goodArchive,
            listOf(
                "sherpa-onnx-spleeter-2stems-fp16/vocals.fp16.onnx" to payload,
                "sherpa-onnx-spleeter-2stems-fp16/accompaniment.fp16.onnx" to payload,
            ),
        )

        val destDir = File(dir, "extract")
        DefaultModelCatalogRepository.extractTarBz2Archive(goodArchive, destDir)
        val extracted = File(destDir, "sherpa-onnx-spleeter-2stems-fp16/vocals.fp16.onnx")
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
            File(root, "${ModelCatalogDefaults.PACK_SEP_SPLEETER_FP16}/sherpa-onnx-spleeter-2stems-fp16/vocals.fp16.onnx"),
            1024L,
        )
        writeSizedFile(
            File(root, "${ModelCatalogDefaults.PACK_SEP_SPLEETER_FP16}/sherpa-onnx-spleeter-2stems-fp16/accompaniment.fp16.onnx"),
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
        assertTrue(sepPath.endsWith("vocals.fp16.onnx"))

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

    @Test
    fun `tts catalog uses verified sherpa-onnx piper urls and marks vieneu gguf as local import`() {
        val catalog = ModelCatalogDefaults.initialCatalog()
        val vais = catalog.first { it.id == ModelCatalogDefaults.PACK_TTS_PIPER_VI }
        val vaisOnnx = vais.files.first { it.fileName == "vi_VN-vais1000-medium.onnx" }
        assertTrue(vaisOnnx.downloadUrl.contains("csukuangfj/vits-piper-vi_VN-vais1000-medium"))
        assertTrue(vaisOnnx.downloadUrl.endsWith("?download=true"))
        assertEquals(null, vaisOnnx.sha256)
        assertTrue(vaisOnnx.fallbackUrl?.contains("rhasspy/piper-voices") == true)

        val vaisTokens = vais.files.first { it.fileName == "tokens.txt" }
        assertEquals(null, vaisTokens.expectedExactBytes)
        assertEquals(null, vaisTokens.sha256)
        assertTrue(vaisTokens.downloadUrl.endsWith("?download=true"))

        val vaisEspeak = vais.files.first { it.fileName == "espeak-ng-data.tar.bz2" }
        assertEquals(ModelCatalogDefaults.ESPEAK_REQUIRED_PATHS, vaisEspeak.extractedRequiredPaths)

        val vivos = catalog.first { it.id == ModelCatalogDefaults.PACK_TTS_PIPER_VI_VIVOS }
        assertTrue(vivos.files.first { it.fileName == "vi_VN-vivos-x_low.onnx" }.downloadUrl.endsWith("?download=true"))

        val vieneu = catalog.first { it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO }
        assertTrue(vieneu.requiresLocalImport)
        assertTrue(vieneu.files.none { it.downloadUrl.contains("VieNeu-TTS-Turbo") })
        val voicesSpec = vieneu.files.first { it.relativePath == "voices_turbo.json" }
        assertTrue(voicesSpec.optional)
        assertTrue(voicesSpec.downloadUrl.contains("voices_v3_turbo.json"))
    }

    @Test
    fun `extractEspeakTarBz2Atomic normalizes prefix, enforces required files, and blocks zip slip`() {
        val context = RuntimeEnvironment.getApplication()
        val dir = File(context.cacheDir, "espeak_atomic_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val validArchive = File(dir, "espeak_valid.tar.bz2")
        createTarBz2(
            validArchive,
            listOf(
                "bundle/espeak-ng-data/phontab" to "pt".toByteArray(),
                "bundle/espeak-ng-data/phonindex" to "pi".toByteArray(),
                "bundle/espeak-ng-data/phondata" to "pd".toByteArray(),
                "bundle/espeak-ng-data/intonations" to "in".toByteArray(),
            ),
        )
        val packDir = File(dir, "pack")
        DefaultModelCatalogRepository.extractEspeakTarBz2Atomic(validArchive, packDir)
        assertTrue(DefaultModelCatalogRepository.isValidEspeakDir(File(packDir, "espeak-ng-data")))
        assertFalse(File(packDir, "espeak-ng-data.staging").exists())

        val incompleteArchive = File(dir, "espeak_incomplete.tar.bz2")
        createTarBz2(incompleteArchive, listOf("espeak-ng-data/phontab" to "pt".toByteArray()))
        val incompletePack = File(dir, "pack_incomplete")
        assertTrue(runCatching {
            DefaultModelCatalogRepository.extractEspeakTarBz2Atomic(incompleteArchive, incompletePack)
        }.isFailure)
        assertFalse(File(incompletePack, "espeak-ng-data").exists())

        val slipArchive = File(dir, "espeak_slip.tar.bz2")
        createTarBz2(slipArchive, listOf("espeak-ng-data/../../evil.txt" to "x".toByteArray()))
        assertTrue(runCatching {
            DefaultModelCatalogRepository.extractEspeakTarBz2Atomic(slipArchive, File(dir, "pack_slip"))
        }.isFailure)
    }

    @Test
    fun `resolveOrGenerateTokensFile creates tokens txt from Piper onnx json`() {
        val context = RuntimeEnvironment.getApplication()
        val modelDir = File(context.cacheDir, "piper_tokens_gen").apply {
            deleteRecursively()
            mkdirs()
        }
        File(modelDir, "vi_VN-vais1000-medium.onnx.json").writeText(
            """{"phoneme_id_map":{"_":[0],"^":[1],"$":[2],"a":[14]}}""",
            Charsets.UTF_8,
        )
        val generated = DefaultModelCatalogRepository.resolveOrGenerateTokensFile(modelDir)
        assertTrue(generated != null && generated.isFile)
        val content = generated!!.readText(Charsets.UTF_8)
        assertTrue(content.contains("_ 0"))
        assertTrue(content.contains("a 14"))
    }

    @Test
    fun `downloadPack rejects html response, tiny lfs pointer, and falls back after 404`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.filesDir, "offline_models")
        root.deleteRecursively()

        val lfsClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                assertEquals(DefaultModelCatalogRepository.USER_AGENT, req.header("User-Agent"))
                val body = "version https://git-lfs.github.com/spec/v1\noid sha256:abc\nsize 63200000\n"
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/octet-stream")
                    .body(body.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()
        val lfsRepo = DefaultModelCatalogRepository(context, probe, dispatchers, lfsClient)
        val lfsErr = lfsRepo.downloadPack(ModelCatalogDefaults.PACK_TTS_PIPER_VI).exceptionOrNull()
        assertTrue(lfsErr?.message?.contains("LFS") == true || lfsErr?.message?.contains("quá nhỏ") == true)

        val htmlClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/html; charset=utf-8")
                    .body("<html>login</html>".toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()
        val htmlRepo = DefaultModelCatalogRepository(context, probe, dispatchers, htmlClient)
        val htmlErr = htmlRepo.downloadPack(ModelCatalogDefaults.PACK_TTS_PIPER_VI).exceptionOrNull()
        assertTrue(htmlErr?.message?.contains("HTML") == true)

        val primaryCalls = AtomicInteger(0)
        val fallbackCalls = AtomicInteger(0)
        val stalePart = File(root, "${ModelCatalogDefaults.PACK_TTS_PIPER_VI}/vi_VN-vais1000-medium.onnx.part")
        stalePart.parentFile?.mkdirs()
        stalePart.writeBytes(ByteArray(128))
        val fallbackClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("csukuangfj/vits-piper-vi_VN-vais1000-medium") && url.endsWith(".onnx?download=true")) {
                    primaryCalls.incrementAndGet()
                    val code = if (req.header("Range") != null) 416 else 404
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("Err")
                        .body("".toResponseBody(null))
                        .build()
                }
                if (url.contains("rhasspy/piper-voices")) {
                    fallbackCalls.incrementAndGet()
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("".toResponseBody(null))
                    .build()
            }
            .build()
        val fallbackRepo = DefaultModelCatalogRepository(context, probe, dispatchers, fallbackClient)
        fallbackRepo.downloadPack(ModelCatalogDefaults.PACK_TTS_PIPER_VI)
        assertTrue("Expected stale 416 retry on primary URL", primaryCalls.get() >= 2)
        assertTrue("Expected fallback URL to be attempted", fallbackCalls.get() >= 1)
    }

    @Test
    fun `resolveTtsModels supports Piper VIVOS and dynamically named imported VieNeu GGUF`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.filesDir, "offline_models")
        root.deleteRecursively()

        val vivosDir = File(root, ModelCatalogDefaults.PACK_TTS_PIPER_VI_VIVOS)
        writeSizedFile(File(vivosDir, "vi_VN-vivos-x_low.onnx"), 16_000_000L)
        File(vivosDir, "tokens.txt").writeText("_ 0\n^ 1\n".padEnd(220, ' '), Charsets.UTF_8)
        listOf("phontab", "phonindex", "phondata", "intonations").forEach { name ->
            writeSizedFile(File(vivosDir, "espeak-ng-data/$name"), 128L)
        }

        val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
        val piperResolved = repo.resolveTtsModels(com.nexo.transvideo.core.model.TtsEngineKind.PIPER).getOrThrow()
        assertTrue(piperResolved.modelFile.endsWith("vi_VN-vivos-x_low.onnx"))

        val vieneuDir = File(root, ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO)
        writeSizedFile(File(vieneuDir, "vieneu-v3-turbo-bf16.gguf"), 8192L)
        writeSizedFile(File(vieneuDir, "moss_audio_tokenizer_nano_codec.onnx"), 8192L)
        File(vieneuDir, "voices_v3_turbo.json").writeText("{}", Charsets.UTF_8)

        val vieneuResolved = repo.resolveTtsModels(com.nexo.transvideo.core.model.TtsEngineKind.VIENEU_TURBO).getOrThrow()
        assertTrue(vieneuResolved.modelFile.endsWith("vieneu-v3-turbo-bf16.gguf"))
        assertTrue(vieneuResolved.codecFile.endsWith("moss_audio_tokenizer_nano_codec.onnx"))
        assertTrue(vieneuResolved.voicesFile.endsWith("voices_v3_turbo.json"))

        assertTrue(repo.downloadPack(ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO).isFailure)
    }

    @Test
    fun `vieneu turbo onnx fp32 is directly downloadable and preferred over gguf when installed`() = runBlocking {
        val catalog = ModelCatalogDefaults.initialCatalog()
        val onnxPack = catalog.first { it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_ONNX }
        assertFalse(onnxPack.requiresLocalImport)
        assertEquals(790, onnxPack.sizeMb)
        assertEquals(16, onnxPack.files.size)

        val prefillSpec = onnxPack.files.first { it.fileName == "vieneu_prefill.onnx" }
        assertTrue(prefillSpec.downloadUrl.contains("pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/"))
        assertTrue(prefillSpec.downloadUrl.endsWith("?download=true"))
        assertFalse(prefillSpec.optional)
        assertTrue("vieneu_prefill.onnx min bytes must allow 324499", prefillSpec.expectedMinBytes <= 324_499L)

        val mossDecodeSpec = onnxPack.files.first { it.fileName == "moss_audio_tokenizer_decode_step.onnx" }
        assertTrue(mossDecodeSpec.downloadUrl.contains("OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX"))
        assertTrue(mossDecodeSpec.downloadUrl.endsWith("?download=true"))
        assertTrue(mossDecodeSpec.expectedMinBytes <= 324_499L)

        val seaG2pSpec = onnxPack.files.first { it.fileName == "sea_g2p.bin" }
        assertTrue(seaG2pSpec.downloadUrl.contains("pnnbao97/sea-g2p"))

        val optionalNames = onnxPack.files.filter { it.optional }.map { it.fileName }.toSet()
        assertEquals(
            setOf("tokenizer.json", "codec_browser_onnx_meta.json", "denoiser.onnx", "voices_v3_turbo.json"),
            optionalNames,
        )
        val denoiserSpec = onnxPack.files.first { it.fileName == "denoiser.onnx" }
        assertTrue(denoiserSpec.fallbackUrl?.contains("VieNeu-TTS-v3-Nano") == true)

        val context = RuntimeEnvironment.getApplication()
        val root = File(context.filesDir, "offline_models")
        root.deleteRecursively()

        // Install both GGUF and ONNX FP32 packs and verify ONNX FP32 is preferred.
        val ggufDir = File(root, ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO)
        writeSizedFile(File(ggufDir, "vieneu-v3-turbo-bf16.gguf"), 8192L)
        writeSizedFile(File(ggufDir, "moss_audio_tokenizer_nano_codec.onnx"), 8192L)

        val onnxDir = File(root, ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_ONNX)
        onnxPack.files.filterNot { it.optional }.forEach { spec ->
            val target = File(onnxDir, spec.relativePath)
            if (spec.fileName.endsWith(".json")) {
                target.parentFile?.mkdirs()
                target.writeText("{}".padEnd(300, ' '), Charsets.UTF_8)
            } else {
                writeSizedFile(target, maxOf(spec.expectedMinBytes, 8192L))
            }
        }
        File(onnxDir, "voices_v3_turbo.json").writeText("{}", Charsets.UTF_8)

        val repo = DefaultModelCatalogRepository(context, probe, dispatchers)
        val resolved = repo.resolveTtsModels(com.nexo.transvideo.core.model.TtsEngineKind.VIENEU_TURBO).getOrThrow()
        assertTrue(resolved.modelFile.endsWith("vieneu_prefill.onnx"))
        assertTrue(resolved.codecFile.endsWith("moss_audio_tokenizer_decode_step.onnx"))
        assertTrue(resolved.voicesFile.endsWith("voices_v3_turbo.json"))
    }
}
