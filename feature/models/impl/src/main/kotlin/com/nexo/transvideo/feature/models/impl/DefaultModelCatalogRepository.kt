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
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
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
                        val marker = spec.extractedMarkerPath
                        if (marker != null) {
                            val markerFile = File(dir, marker)
                            markerFile.exists() && markerFile.length() > 0L && !looksLikeHtmlOrJson(markerFile)
                        } else {
                            val f = File(dir, spec.relativePath)
                            if (!f.exists() || f.length() < spec.expectedMinBytes) {
                                false
                            } else if (spec.expectedExactBytes != null && f.length() != spec.expectedExactBytes) {
                                f.delete()
                                false
                            } else if (!spec.fileName.endsWith(".json", ignoreCase = true) && looksLikeHtmlOrJson(f)) {
                                f.delete()
                                false
                            } else {
                                true
                            }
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
                val existingBytes = if (partFile.exists() && partFile.length() > 0L) partFile.length() else 0L

                val reqBuilder = Request.Builder().url(spec.downloadUrl)
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }
                val call = client.newCall(reqBuilder.build())
                activeCalls[packId] = call

                var expectedTotalBytes: Long? = null
                var downloadedThisRequest = 0L
                var serverContentLength = -1L

                call.execute().use { response ->
                    if (response.code == 416 && existingBytes > 0L) {
                        // Existing partial file may already be complete or mismatched; verify before restarting.
                        expectedTotalBytes = parseTotalFromContentRange(response.header("Content-Range")) ?: existingBytes
                    } else if (!response.isSuccessful) {
                        throw IllegalStateException("Lỗi tải ${spec.fileName}: HTTP ${response.code}")
                    } else {
                        val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                        if (!spec.fileName.endsWith(".json", ignoreCase = true) &&
                            (contentType.contains("text/html") || contentType.contains("application/xhtml"))
                        ) {
                            partFile.delete()
                            throw IllegalStateException("Lỗi tải ${spec.fileName}: máy chủ trả về trang HTML thay vì file model.")
                        }
                        val isResumed = response.code == 206 && existingBytes > 0L
                        val startOffset = if (isResumed) existingBytes else 0L
                        if (!isResumed && partFile.exists()) {
                            partFile.delete()
                        }

                        val body = response.body ?: throw IllegalStateException("Empty response body")
                        serverContentLength = body.contentLength()
                        val totalFromRange = if (isResumed) {
                            parseTotalFromContentRange(response.header("Content-Range"))
                        } else null
                        expectedTotalBytes = totalFromRange ?: if (serverContentLength > 0L) {
                            startOffset + serverContentLength
                        } else null

                        body.byteStream().use { input ->
                            FileOutputStream(partFile, isResumed).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var bytesCopied = startOffset
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                    bytesCopied += read
                                    downloadedThisRequest += read
                                    val denom = expectedTotalBytes ?: -1L
                                    val fileFrac = if (denom > 0L) {
                                        (bytesCopied.toFloat() / denom.toFloat()).coerceIn(0f, 1f)
                                    } else 0.5f
                                    val overall = ((idx + fileFrac) / totalFiles.toFloat()).coerceIn(0f, 0.99f)
                                    updatePack(packId) { p -> p.copy(downloadProgress = overall) }
                                }
                            }
                        }

                        if (serverContentLength > 0L && downloadedThisRequest != serverContentLength) {
                            partFile.delete()
                            throw IllegalStateException(
                                "File ${spec.fileName} tải thiếu dữ liệu ($downloadedThisRequest/$serverContentLength bytes)."
                            )
                        }
                    }
                }

                val actualLen = partFile.length()
                if (actualLen < spec.expectedMinBytes) {
                    partFile.delete()
                    throw IllegalStateException("File ${spec.fileName} tải về chưa đầy đủ ($actualLen bytes).")
                }
                val expectedTotal = expectedTotalBytes
                if (expectedTotal != null && expectedTotal > 0L && actualLen != expectedTotal) {
                    partFile.delete()
                    throw IllegalStateException(
                        "File ${spec.fileName} sai kích thước ($actualLen/$expectedTotal bytes)."
                    )
                }
                if (spec.expectedExactBytes != null && actualLen != spec.expectedExactBytes) {
                    partFile.delete()
                    throw IllegalStateException(
                        "File ${spec.fileName} sai kích thước mong đợi ($actualLen/${spec.expectedExactBytes} bytes)."
                    )
                }
                if (!spec.fileName.endsWith(".json", ignoreCase = true) && looksLikeHtmlOrJson(partFile)) {
                    partFile.delete()
                    throw IllegalStateException("File ${spec.fileName} tải về không hợp lệ (HTML/JSON).")
                }
                val expectedHash = spec.sha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                if (expectedHash != null) {
                    val actualHash = computeSha256Hex(partFile)
                    if (actualHash != expectedHash) {
                        partFile.delete()
                        throw IllegalStateException(
                            "File ${spec.fileName} sai mã kiểm tra SHA-256 (tải bị hỏng)."
                        )
                    }
                }
                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                val marker = spec.extractedMarkerPath
                if (marker != null && targetFile.name.endsWith(".tar.bz2", ignoreCase = true)) {
                    extractTarBz2Archive(targetFile, packDir)
                    val markerFile = File(packDir, marker)
                    if (!markerFile.exists() || markerFile.length() == 0L) {
                        targetFile.delete()
                        throw IllegalStateException("Không tìm thấy file $marker sau khi giải nén ${spec.fileName}.")
                    }
                    // Drop compressed archive after verified extraction to save device storage.
                    targetFile.delete()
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
                val requiredEspeak = listOf("phontab", "phonindex", "phondata", "intonations")
                val espeakValid = espeakDir.isDirectory && requiredEspeak.all { name ->
                    val f = File(espeakDir, name)
                    f.isFile && f.length() > 0L
                }
                val lexiconFile = listOf("lexicon-vi.txt", "lexicon.txt")
                    .map { File(dir, it) }
                    .firstOrNull { it.isFile && it.length() > 0L }
                if (!espeakValid && lexiconFile == null) {
                    return@withContext Result.failure(
                        IllegalStateException(
                            "Gói Piper TTS thiếu dữ liệu espeak-ng-data. Hãy vào Quản lý Model tải lại gói Piper Tiếng Việt."
                        )
                    )
                }
                Result.success(
                    TtsModelPaths(
                        engineKind = TtsEngineKind.PIPER,
                        modelDir = dir.absolutePath,
                        modelFile = File(dir, "vi_VN-vais1000-medium.onnx").absolutePath,
                        tokensFile = File(dir, "tokens.txt").absolutePath,
                        lexiconFile = lexiconFile?.absolutePath.orEmpty(),
                        espeakDataDir = if (espeakValid) espeakDir.absolutePath else "",
                    )
                )
            }
        }

    override suspend fun resolveVocalSeparatorModel(): Result<String> =
        withContext(dispatchers.io) {
            refreshState()
            val pack = _modelPacks.value.firstOrNull {
                it.category == ModelCategory.VOCAL_SEPARATION && it.installState == ModelInstallState.INSTALLED
            } ?: return@withContext Result.failure(
                IllegalStateException("Chưa cài model tách giọng/nhạc nền ONNX.")
            )
            val dir = File(modelsRootDir, pack.id)
            val marker = pack.files.firstNotNullOfOrNull { it.extractedMarkerPath }
            val resolved = if (marker != null) File(dir, marker) else File(dir, pack.files.first().relativePath)
            if (resolved.exists()) {
                Result.success(resolved.absolutePath)
            } else {
                Result.failure(IllegalStateException("Thiếu file model tách giọng/nhạc nền: ${resolved.name}"))
            }
        }

    override suspend fun resolveDiarizationModels(): Result<Pair<String, String>> =
        withContext(dispatchers.io) {
            refreshState()
            val pack = _modelPacks.value.firstOrNull {
                it.category == ModelCategory.DIARIZATION && it.installState == ModelInstallState.INSTALLED
            } ?: return@withContext Result.failure(
                IllegalStateException("Chưa cài model phân tách người nói (segmentation + embedding).")
            )
            val dir = File(modelsRootDir, pack.id)
            val segSpec = pack.files.getOrNull(0)
            val embSpec = pack.files.getOrNull(1)
            if (segSpec == null || embSpec == null) {
                return@withContext Result.failure(IllegalStateException("Gói diarization thiếu cấu hình file."))
            }
            val segFile = File(dir, segSpec.extractedMarkerPath ?: segSpec.relativePath)
            val embFile = File(dir, embSpec.extractedMarkerPath ?: embSpec.relativePath)
            if (segFile.exists() && embFile.exists()) {
                Result.success(segFile.absolutePath to embFile.absolutePath)
            } else {
                Result.failure(IllegalStateException("Thiếu file segmentation/embedding cho diarization."))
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

        fun parseTotalFromContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val slash = header.lastIndexOf('/')
            if (slash < 0 || slash + 1 >= header.length) return null
            val totalStr = header.substring(slash + 1).trim()
            if (totalStr == "*") return null
            return totalStr.toLongOrNull()
        }

        fun computeSha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    digest.update(buf, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * Safely extracts a .tar.bz2 archive into [destDir] with Zip-Slip path-traversal protection.
         * Symlinks, hard links, and entries escaping [destDir] are rejected immediately.
         */
        fun extractTarBz2Archive(archiveFile: File, destDir: File) {
            destDir.mkdirs()
            val destCanonical = destDir.canonicalFile.path + File.separator
            archiveFile.inputStream().use { fis ->
                BufferedInputStream(fis).use { bis ->
                    BZip2CompressorInputStream(bis, true).use { bzis ->
                        TarArchiveInputStream(bzis).use { tis ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                @Suppress("DEPRECATION")
                                val entry = tis.nextTarEntry ?: break
                                if (entry.isSymbolicLink || entry.isLink) {
                                    continue
                                }
                                val entryName = entry.name.trimStart('/')
                                if (entryName.isEmpty() || entryName.contains("..")) {
                                    throw SecurityException("Đường dẫn lưu trữ không an toàn: ${entry.name}")
                                }
                                val outFile = File(destDir, entryName).canonicalFile
                                if (!outFile.path.startsWith(destCanonical) && outFile.path != destDir.canonicalPath) {
                                    throw SecurityException("Phát hiện đường dẫn thoát thư mục (Zip-Slip): ${entry.name}")
                                }
                                if (entry.isDirectory) {
                                    outFile.mkdirs()
                                } else {
                                    outFile.parentFile?.mkdirs()
                                    FileOutputStream(outFile).use { fos ->
                                        while (true) {
                                            val read = tis.read(buf)
                                            if (read == -1) break
                                            fos.write(buf, 0, read)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
