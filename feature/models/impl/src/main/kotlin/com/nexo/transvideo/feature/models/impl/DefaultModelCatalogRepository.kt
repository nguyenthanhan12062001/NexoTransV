package com.nexo.transvideo.feature.models.impl

import android.content.Context
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelCategory
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.TtsModelPaths
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class DefaultModelCatalogRepository(
    private val context: Context,
    private val hardwareProbe: HardwareProbeGateway,
    private val dispatchers: DispatcherProvider,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build(),
) : ModelCatalogRepository {

    private val modelsRootDir: File
        get() = File(context.filesDir, "offline_models").apply { mkdirs() }

    private val activeCalls = ConcurrentHashMap<String, Call>()

    private val _modelPacks = MutableStateFlow(ModelCatalogDefaults.initialCatalog())
    override val modelPacks: StateFlow<List<ModelPack>> = _modelPacks.asStateFlow()

    private val _readiness = MutableStateFlow(ModelReadiness(false, false, false, false))
    override val readiness: StateFlow<ModelReadiness> = _readiness.asStateFlow()

    private val _hardwareCapability = MutableStateFlow(HardwareCapability())
    override val hardwareCapability: StateFlow<HardwareCapability> = _hardwareCapability.asStateFlow()

    override suspend fun refreshState() = withContext(dispatchers.io) {
        _modelPacks.update { list ->
            list.map { pack ->
                if (pack.installState == ModelInstallState.DOWNLOADING) {
                    pack
                } else {
                    val dir = File(modelsRootDir, pack.id)
                    if (pack.id == ModelCatalogDefaults.PACK_VAD_SILERO) {
                        val legacyFile = File(dir, "silero_vad.onnx")
                        if (legacyFile.exists()) {
                            legacyFile.delete()
                        }
                    }
                    val installed = pack.files.all { spec ->
                        val f = File(dir, spec.relativePath)
                        if (!f.exists() || f.length() < spec.expectedMinBytes) {
                            false
                        } else if (!spec.fileName.endsWith(".json", ignoreCase = true) && looksLikeHtmlOrJson(f)) {
                            f.delete()
                            false
                        } else {
                            true
                        }
                    }
                    pack.copy(
                        installState = if (installed) ModelInstallState.INSTALLED else ModelInstallState.NOT_INSTALLED,
                        downloadProgress = if (installed) 1f else 0f,
                        errorMessage = null,
                    )
                }
            }
        }
        recomputeReadiness()
    }

    override suspend fun probeHardware() {
        val result = hardwareProbe.probe()
        result.onSuccess { cap -> _hardwareCapability.value = cap }
    }

    override suspend fun downloadPack(packId: String): Result<Unit> = withContext(dispatchers.io) {
        val pack = _modelPacks.value.firstOrNull { it.id == packId }
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy gói model $packId"))

        updatePack(packId) {
            it.copy(installState = ModelInstallState.DOWNLOADING, downloadProgress = 0f, errorMessage = null)
        }

        val packDir = File(modelsRootDir, pack.id).apply { mkdirs() }
        val result = runCatching {
            val totalFiles = pack.files.size.coerceAtLeast(1)
            pack.files.forEachIndexed { idx, spec ->
                val targetFile = File(packDir, spec.relativePath)
                targetFile.parentFile?.mkdirs()
                val partFile = File(packDir, "${spec.relativePath}.part")

                val request = Request.Builder().url(spec.downloadUrl).build()
                val call = client.newCall(request)
                activeCalls[packId] = call

                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("Lỗi tải ${spec.fileName}: HTTP ${response.code}")
                    }
                    val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                    if (!spec.fileName.endsWith(".json", ignoreCase = true) &&
                        (contentType.contains("text/html") || contentType.contains("application/xhtml"))
                    ) {
                        throw IllegalStateException("Lỗi tải ${spec.fileName}: máy chủ trả về trang HTML thay vì file model.")
                    }
                    val body = response.body ?: throw IllegalStateException("Empty response body")
                    val contentLen = body.contentLength()
                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var bytesCopied = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                bytesCopied += read
                                val fileFrac = if (contentLen > 0L) {
                                    (bytesCopied.toFloat() / contentLen.toFloat()).coerceIn(0f, 1f)
                                } else 0.5f
                                val overall = ((idx + fileFrac) / totalFiles.toFloat()).coerceIn(0f, 0.99f)
                                updatePack(packId) { p -> p.copy(downloadProgress = overall) }
                            }
                        }
                    }
                }

                if (partFile.length() < spec.expectedMinBytes) {
                    val actualLen = partFile.length()
                    partFile.delete()
                    throw IllegalStateException("File ${spec.fileName} tải về chưa đầy đủ ($actualLen bytes).")
                }
                if (!spec.fileName.endsWith(".json", ignoreCase = true) && looksLikeHtmlOrJson(partFile)) {
                    partFile.delete()
                    throw IllegalStateException("File ${spec.fileName} tải về không hợp lệ (HTML/JSON).")
                }
                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
            }
        }

        activeCalls.remove(packId)
        result.fold(
            onSuccess = {
                updatePack(packId) {
                    it.copy(installState = ModelInstallState.INSTALLED, downloadProgress = 1f, errorMessage = null)
                }
                recomputeReadiness()
                Result.success(Unit)
            },
            onFailure = { err ->
                updatePack(packId) {
                    it.copy(
                        installState = ModelInstallState.ERROR,
                        downloadProgress = 0f,
                        errorMessage = err.message ?: "Tải model thất bại",
                    )
                }
                recomputeReadiness()
                Result.failure(err)
            },
        )
    }

    override fun cancelDownload(packId: String) {
        activeCalls.remove(packId)?.cancel()
        updatePack(packId) {
            it.copy(installState = ModelInstallState.NOT_INSTALLED, downloadProgress = 0f, errorMessage = null)
        }
        recomputeReadiness()
    }

    override suspend fun deletePack(packId: String): Result<Unit> = withContext(dispatchers.io) {
        cancelDownload(packId)
        runCatching {
            File(modelsRootDir, packId).deleteRecursively()
            updatePack(packId) {
                it.copy(installState = ModelInstallState.NOT_INSTALLED, downloadProgress = 0f, errorMessage = null)
            }
            recomputeReadiness()
        }
    }

    override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage): Result<ResolvedPhase1Models> =
        withContext(dispatchers.io) {
            refreshState()
            val packs = _modelPacks.value
            val vad = packs.firstOrNull {
                it.category == ModelCategory.VAD && it.installState == ModelInstallState.INSTALLED
            } ?: return@withContext Result.failure(
                IllegalStateException("Chưa tải gói Silero VAD. Hãy vào Quản lý Model để tải.")
            )

            val asr = packs.firstOrNull {
                it.category == ModelCategory.ASR &&
                    it.installState == ModelInstallState.INSTALLED &&
                    sourceLanguage in it.supportedLanguages
            } ?: return@withContext Result.failure(
                IllegalStateException("Chưa có model nhận dạng giọng nói cho ${sourceLanguage.displayNameVi}.")
            )

            val translator = packs.firstOrNull {
                it.category == ModelCategory.TRANSLATION &&
                    it.installState == ModelInstallState.INSTALLED &&
                    sourceLanguage in it.supportedLanguages
            } ?: return@withContext Result.failure(
                IllegalStateException("Chưa tải model AI dịch cho ${sourceLanguage.displayNameVi}.")
            )

            val vadDir = File(modelsRootDir, vad.id)
            val asrDir = File(modelsRootDir, asr.id)
            val mtDir = File(modelsRootDir, translator.id)

            Result.success(
                ResolvedPhase1Models(
                    vadModelPath = File(vadDir, vad.files.first().relativePath).absolutePath,
                    asrModelPath = File(asrDir, asr.files.first { it.fileName.endsWith(".onnx") }.relativePath).absolutePath,
                    asrTokensPath = File(asrDir, asr.files.first { it.fileName == "tokens.txt" }.relativePath).absolutePath,
                    asrModelKind = if (asr.id.contains("paraformer")) "paraformer" else "sensevoice",
                    translationModelPath = File(mtDir, translator.files.first().relativePath).absolutePath,
                )
            )
        }

    override suspend fun resolveTtsModels(preferredKind: TtsEngineKind): Result<TtsModelPaths> =
        withContext(dispatchers.io) {
            refreshState()
            val packs = _modelPacks.value
            val targetId = when (preferredKind) {
                TtsEngineKind.PIPER -> ModelCatalogDefaults.PACK_TTS_PIPER_VI
                TtsEngineKind.VIENEU_TURBO -> ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO
            }
            val selected = packs.firstOrNull {
                it.id == targetId && it.installState == ModelInstallState.INSTALLED
            } ?: packs.firstOrNull {
                it.category == ModelCategory.TTS && it.installState == ModelInstallState.INSTALLED
            } ?: return@withContext Result.failure(
                IllegalStateException("Chưa tải giọng đọc TTS tiếng Việt. Hãy vào Quản lý Model để tải.")
            )

            val dir = File(modelsRootDir, selected.id)
            val effectiveKind = if (selected.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO) {
                TtsEngineKind.VIENEU_TURBO
            } else {
                TtsEngineKind.PIPER
            }

            if (effectiveKind == TtsEngineKind.VIENEU_TURBO) {
                Result.success(
                    TtsModelPaths(
                        engineKind = TtsEngineKind.VIENEU_TURBO,
                        modelDir = dir.absolutePath,
                        modelFile = File(dir, "vieneu_turbo.gguf").absolutePath,
                        voicesFile = File(dir, "voices_turbo.json").absolutePath,
                        codecFile = File(dir, "moss_audio_tokenizer_nano_48k.onnx").absolutePath,
                    )
                )
            } else {
                val espeakDir = File(dir, "espeak-ng-data")
                Result.success(
                    TtsModelPaths(
                        engineKind = TtsEngineKind.PIPER,
                        modelDir = dir.absolutePath,
                        modelFile = File(dir, "vi_VN-vais1000-medium.onnx").absolutePath,
                        tokensFile = File(dir, "tokens.txt").absolutePath,
                        espeakDataDir = if (espeakDir.exists()) espeakDir.absolutePath else "",
                    )
                )
            }
        }

    private fun updatePack(packId: String, transform: (ModelPack) -> ModelPack) {
        _modelPacks.update { list -> list.map { if (it.id == packId) transform(it) else it } }
    }

    private fun recomputeReadiness() {
        val packs = _modelPacks.value
        fun hasInstalled(cat: ModelCategory): Boolean =
            packs.any { it.category == cat && it.installState == ModelInstallState.INSTALLED }
        _readiness.value = ModelReadiness(
            vadReady = hasInstalled(ModelCategory.VAD),
            asrReady = hasInstalled(ModelCategory.ASR),
            translationReady = hasInstalled(ModelCategory.TRANSLATION),
            ttsReady = hasInstalled(ModelCategory.TTS),
        )
    }

    internal companion object {
        private val HTML_PREFIXES = listOf(
            "<!doctype", "<!--", "<?xml", "<html", "<head", "<body", "<title",
            "<meta", "<script", "<style", "<link", "<div", "<pre", "<center",
            "<error", "<h1", "<h2", "<h3", "<p>", "<p ",
        )

        fun looksLikeHtmlOrJson(file: File): Boolean {
            val raw = runCatching {
                file.inputStream().use { stream ->
                    val buf = ByteArray(512)
                    val read = stream.read(buf)
                    if (read <= 0) return false
                    buf.copyOf(read)
                }
            }.getOrNull() ?: return false

            var start = 0
            if (raw.size >= 3 &&
                raw[0] == 0xEF.toByte() &&
                raw[1] == 0xBB.toByte() &&
                raw[2] == 0xBF.toByte()
            ) {
                start = 3
            }
            while (start < raw.size && raw[start].toInt().toChar().isWhitespace()) {
                start++
            }
            if (start >= raw.size) return false

            val trimmed = String(raw, start, raw.size - start, Charsets.UTF_8).lowercase()
            if (HTML_PREFIXES.any { trimmed.startsWith(it) }) {
                return true
            }

            val first = trimmed[0]
            if (first == '{' || first == '[') {
                var j = 1
                while (j < trimmed.length && trimmed[j].isWhitespace()) {
                    j++
                }
                if (j < trimmed.length) {
                    val next = trimmed[j]
                    if (first == '{' && (next == '"' || next == '}')) return true
                    if (first == '[' && (next == '"' || next == '{' || next == '[' || next == ']')) return true
                }
            }
            return false
        }
    }
}
