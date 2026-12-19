package com.nexo.transvideo.feature.models.impl

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelCategory
import com.nexo.transvideo.core.model.ModelFileSpec
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.OcrModelPaths
import com.nexo.transvideo.core.speech.TtsModelPaths
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import kotlinx.coroutines.CancellationException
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
import org.json.JSONObject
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
        .followRedirects(true)
        .followSslRedirects(true)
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
                    val installed = isPackInstalled(pack, dir)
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

        if (pack.requiresLocalImport) {
            val msg = "Gói ${pack.title} không có link tải trực tiếp. Hãy bấm \"Nhập file\" để chọn file .gguf và MOSS .onnx từ máy."
            updatePack(packId) {
                it.copy(
                    installState = ModelInstallState.ERROR,
                    downloadProgress = 0f,
                    errorMessage = msg,
                )
            }
            return@withContext Result.failure(IllegalStateException(msg))
        }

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
                val urls = buildList {
                    spec.downloadUrl.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                    spec.fallbackUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                }

                if (urls.isEmpty()) {
                    if (spec.optional) return@forEachIndexed
                    throw IllegalStateException("Thiếu đường dẫn tải cho ${spec.fileName}.")
                }

                var lastError: Throwable? = null
                var downloaded = false
                for (url in urls) {
                    val hadPartial = partFile.exists() && partFile.length() > 0L
                    var attempt = runCatching {
                        downloadFileFromUrl(
                            packId = packId,
                            fileIndex = idx,
                            totalFiles = totalFiles,
                            spec = spec,
                            url = url,
                            partFile = partFile,
                            allowResume = true,
                        )
                    }
                    if (attempt.isFailure && hadPartial && attempt.exceptionOrNull() !is CancellationException) {
                        // A stale .part file from a previous failed attempt or URL mirror can cause HTTP 416 or mismatch.
                        partFile.delete()
                        attempt = runCatching {
                            downloadFileFromUrl(
                                packId = packId,
                                fileIndex = idx,
                                totalFiles = totalFiles,
                                spec = spec,
                                url = url,
                                partFile = partFile,
                                allowResume = false,
                            )
                        }
                    }
                    if (attempt.isSuccess) {
                        downloaded = true
                        break
                    }
                    val err = attempt.exceptionOrNull()
                    if (err is CancellationException) throw err
                    partFile.delete()
                    lastError = err
                }

                if (!downloaded) {
                    if (spec.optional) return@forEachIndexed
                    throw (lastError ?: IllegalStateException("Lỗi tải ${spec.fileName}"))
                }

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                val marker = spec.extractedMarkerPath
                if (marker != null && targetFile.name.endsWith(".tar.bz2", ignoreCase = true)) {
                    val requiredPaths = spec.extractedRequiredPaths.ifEmpty { listOf(marker) }
                    if (marker.startsWith("espeak-ng-data/")) {
                        extractEspeakTarBz2Atomic(
                            archiveFile = targetFile,
                            packDir = packDir,
                            requiredRelativePaths = requiredPaths,
                        )
                    } else {
                        extractTarBz2Archive(targetFile, packDir)
                        requiredPaths.forEach { rel ->
                            val reqFile = File(packDir, rel)
                            if (!reqFile.exists() || reqFile.length() == 0L) {
                                targetFile.delete()
                                throw IllegalStateException("Không tìm thấy file $rel sau khi giải nén ${spec.fileName}.")
                            }
                        }
                    }
                    // Drop compressed archive after verified extraction to save device storage.
                    targetFile.delete()
                }
            }
            if (pack.category == ModelCategory.TTS &&
                pack.files.any { it.fileName.equals("tokens.txt", ignoreCase = true) }
            ) {
                resolveOrGenerateTokensFile(packDir)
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

    override suspend fun importLocalFiles(packId: String, uriStrings: List<String>): Result<Int> =
        withContext(dispatchers.io) {
            val pack = _modelPacks.value.firstOrNull { it.id == packId }
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy gói model $packId"))
            if (uriStrings.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Chưa chọn file nào để nhập."))
            }

            val packDir = File(modelsRootDir, pack.id).apply { mkdirs() }
            runCatching {
                var imported = 0
                for (rawUri in uriStrings) {
                    val uri = Uri.parse(rawUri)
                    val displayName = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}"
                    val safeName = sanitizeFileName(displayName)
                    val part = File(packDir, "$safeName.part")
                    val dest = File(packDir, safeName)
                    try {
                        val stream = context.contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException("Không thể đọc file: $safeName")
                        stream.use { input ->
                            FileOutputStream(part).use { output ->
                                input.copyTo(output, bufferSize = 64 * 1024)
                                output.fd.sync()
                            }
                        }
                        if (part.length() <= 0L) {
                            throw IllegalStateException("File $safeName rỗng.")
                        }
                        if (isBinaryModelExtension(safeName) && part.length() < MIN_BINARY_MODEL_BYTES) {
                            throw IllegalStateException("File $safeName quá nhỏ (${part.length()} bytes), không phải model hợp lệ.")
                        }
                        if (!safeName.endsWith(".json", ignoreCase = true) && looksLikeHtmlOrJson(part)) {
                            throw IllegalStateException("File $safeName chứa nội dung HTML/JSON không hợp lệ.")
                        }
                        if (dest.exists()) dest.delete()
                        if (!part.renameTo(dest)) {
                            part.copyTo(dest, overwrite = true)
                            part.delete()
                        }
                        imported++
                    } finally {
                        if (part.exists()) part.delete()
                    }
                }
                if (pack.category == ModelCategory.TTS &&
                    pack.files.any { it.fileName.equals("tokens.txt", ignoreCase = true) }
                ) {
                    resolveOrGenerateTokensFile(packDir)
                }
                refreshState()
                imported
            }
        }

    private fun downloadFileFromUrl(
        packId: String,
        fileIndex: Int,
        totalFiles: Int,
        spec: ModelFileSpec,
        url: String,
        partFile: File,
        allowResume: Boolean,
    ) {
        val existingBytes = if (allowResume && partFile.exists() && partFile.length() > 0L) partFile.length() else 0L
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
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
                            val overall = ((fileIndex + fileFrac) / totalFiles.toFloat()).coerceIn(0f, 0.99f)
                            updatePack(packId) { p -> p.copy(downloadProgress = overall) }
                        }
                        output.fd.sync()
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
        if (isBinaryModelExtension(spec.relativePath) && actualLen < MIN_BINARY_MODEL_BYTES) {
            partFile.delete()
            throw IllegalStateException(
                "File ${spec.fileName} quá nhỏ ($actualLen bytes, có thể là LFS pointer chưa giải quyết)."
            )
        }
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
    }

    private fun isPackInstalled(pack: ModelPack, dir: File): Boolean {
        if (!dir.isDirectory) return false
        if (pack.requiresLocalImport && pack.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO) {
            return resolveVieNeuGgufFile(dir) != null && resolveVieNeuCodecFile(dir) != null
        }
        return pack.files.all { spec ->
            if (spec.optional) return@all true
            val marker = spec.extractedMarkerPath
            if (marker != null) {
                val required = spec.extractedRequiredPaths.ifEmpty { listOf(marker) }
                required.all { rel ->
                    val reqFile = File(dir, rel)
                    reqFile.isFile && reqFile.length() > 0L && !looksLikeHtmlOrJson(reqFile)
                }
            } else {
                val f = File(dir, spec.relativePath)
                if (spec.fileName.equals("tokens.txt", ignoreCase = true) &&
                    pack.category == ModelCategory.TTS &&
                    (!f.exists() || f.length() < spec.expectedMinBytes || looksLikeHtmlOrJson(f))
                ) {
                    val generated = resolveOrGenerateTokensFile(dir)
                    return@all generated != null && generated.length() >= 1L && !looksLikeHtmlOrJson(generated)
                }
                if (!f.exists() || f.length() < spec.expectedMinBytes) {
                    false
                } else if (isBinaryModelExtension(spec.relativePath) && f.length() < MIN_BINARY_MODEL_BYTES) {
                    f.delete()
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
    }

    private fun queryDisplayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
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
        resolvePhase1Models(sourceLanguage, requireOfflineTranslation = true)

    override suspend fun resolvePhase1Models(
        sourceLanguage: SourceLanguage,
        requireOfflineTranslation: Boolean,
    ): Result<ResolvedPhase1Models> =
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
            }
            if (translator == null && requireOfflineTranslation) {
                return@withContext Result.failure(
                    IllegalStateException("Chưa tải model AI dịch cho ${sourceLanguage.displayNameVi}.")
                )
            }

            val vadDir = File(modelsRootDir, vad.id)
            val asrDir = File(modelsRootDir, asr.id)
            val translationPath = if (translator != null) {
                val mtDir = File(modelsRootDir, translator.id)
                File(mtDir, translator.files.first().relativePath).absolutePath
            } else {
                ""
            }

            Result.success(
                ResolvedPhase1Models(
                    vadModelPath = File(vadDir, vad.files.first().relativePath).absolutePath,
                    asrModelPath = File(asrDir, asr.files.first { it.fileName.endsWith(".onnx") }.relativePath).absolutePath,
                    asrTokensPath = File(asrDir, asr.files.first { it.fileName == "tokens.txt" }.relativePath).absolutePath,
                    asrModelKind = if (asr.id.contains("paraformer")) "paraformer" else "sensevoice",
                    translationModelPath = translationPath,
                )
            )
        }

    override suspend fun resolveTtsModels(preferredKind: TtsEngineKind): Result<TtsModelPaths> =
        resolveTtsModels(preferredKind, preferredPackId = null)

    override suspend fun resolveTtsModels(
        preferredKind: TtsEngineKind,
        preferredPackId: String?,
    ): Result<TtsModelPaths> =
        withContext(dispatchers.io) {
            refreshState()
            val packs = _modelPacks.value
            val normalizedPackId = preferredPackId?.trim()?.takeIf { it.isNotEmpty() }
            val explicit = if (normalizedPackId != null) {
                packs.firstOrNull {
                    it.id == normalizedPackId &&
                        it.category == ModelCategory.TTS &&
                        it.installState == ModelInstallState.INSTALLED
                }
            } else {
                null
            }
            val selected = explicit ?: when (preferredKind) {
                TtsEngineKind.VIENEU_NANO -> packs.firstOrNull {
                    it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_NANO && it.installState == ModelInstallState.INSTALLED
                } ?: packs.firstOrNull {
                    it.category == ModelCategory.TTS && it.installState == ModelInstallState.INSTALLED
                }
                TtsEngineKind.VIENEU_TURBO -> packs.firstOrNull {
                    it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_ONNX && it.installState == ModelInstallState.INSTALLED
                } ?: packs.firstOrNull {
                    it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO && it.installState == ModelInstallState.INSTALLED
                } ?: packs.firstOrNull {
                    it.category == ModelCategory.TTS && it.installState == ModelInstallState.INSTALLED
                }
                TtsEngineKind.PIPER -> packs.firstOrNull {
                    it.id == ModelCatalogDefaults.PACK_TTS_PIPER_VI && it.installState == ModelInstallState.INSTALLED
                } ?: packs.firstOrNull {
                    it.id == ModelCatalogDefaults.PACK_TTS_PIPER_VI_VIVOS && it.installState == ModelInstallState.INSTALLED
                } ?: packs.firstOrNull {
                    it.category == ModelCategory.TTS && it.installState == ModelInstallState.INSTALLED
                }
            } ?: return@withContext Result.failure(
                IllegalStateException("Chưa tải giọng đọc TTS tiếng Việt. Hãy vào Quản lý Model để tải.")
            )

            val dir = File(modelsRootDir, selected.id)
            val effectiveKind = when (selected.id) {
                ModelCatalogDefaults.PACK_TTS_VIENEU_NANO -> TtsEngineKind.VIENEU_NANO
                ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_ONNX,
                ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO,
                -> TtsEngineKind.VIENEU_TURBO
                else -> TtsEngineKind.PIPER
            }

            if (selected.id == ModelCatalogDefaults.PACK_TTS_VIENEU_NANO) {
                val requiredCore = listOf(
                    "text_encoder.onnx" to MIN_BINARY_MODEL_BYTES,
                    "duration_predictor.onnx" to MIN_BINARY_MODEL_BYTES,
                    "vector_estimator.onnx" to MIN_BINARY_MODEL_BYTES,
                    "codec_decoder.onnx" to MIN_BINARY_MODEL_BYTES,
                    "config.json" to 16L,
                    "constants.npz" to 16L,
                    "sea_g2p.bin" to 32L,
                )
                val missing = requiredCore.firstOrNull { (name, minBytes) ->
                    val f = File(dir, name)
                    !f.isFile || f.length() < minBytes
                }
                if (missing != null) {
                    return@withContext Result.failure(
                        IllegalStateException("Thiếu file ${missing.first} trong gói VieNeu-TTS v3 Nano ONNX.")
                    )
                }
                val voicesFile = File(dir, "voices_v3_nano.json")
                    .takeIf { it.isFile && it.length() > 0L }
                Result.success(
                    TtsModelPaths(
                        engineKind = TtsEngineKind.VIENEU_NANO,
                        modelDir = dir.absolutePath,
                        modelFile = File(dir, "vector_estimator.onnx").absolutePath,
                        voicesFile = voicesFile?.absolutePath.orEmpty(),
                        codecFile = File(dir, "codec_decoder.onnx").absolutePath,
                    )
                )
            } else if (selected.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_ONNX) {
                val prefillFile = File(dir, "vieneu_prefill.onnx")
                if (!prefillFile.isFile || prefillFile.length() < MIN_BINARY_MODEL_BYTES) {
                    return@withContext Result.failure(
                        IllegalStateException("Thiếu file vieneu_prefill.onnx trong gói VieNeu-TTS v3 Turbo ONNX.")
                    )
                }
                val codecStepFile = File(dir, "moss_audio_tokenizer_decode_step.onnx")
                    .takeIf { it.isFile && it.length() >= MIN_BINARY_MODEL_BYTES }
                    ?: File(dir, "moss_audio_tokenizer_decode_full.onnx")
                        .takeIf { it.isFile && it.length() >= MIN_BINARY_MODEL_BYTES }
                    ?: return@withContext Result.failure(
                        IllegalStateException("Thiếu file giải mã MOSS 48kHz trong gói VieNeu-TTS v3 Turbo ONNX.")
                    )
                val voicesFile = listOf("voices_v3_turbo.json", "voices_turbo.json")
                    .map { File(dir, it) }
                    .firstOrNull { it.isFile && it.length() > 0L }
                Result.success(
                    TtsModelPaths(
                        engineKind = TtsEngineKind.VIENEU_TURBO,
                        modelDir = dir.absolutePath,
                        modelFile = prefillFile.absolutePath,
                        voicesFile = voicesFile?.absolutePath.orEmpty(),
                        codecFile = codecStepFile.absolutePath,
                    )
                )
            } else if (effectiveKind == TtsEngineKind.VIENEU_TURBO) {
                val ggufFile = resolveVieNeuGgufFile(dir)
                    ?: return@withContext Result.failure(
                        IllegalStateException("Thiếu file .gguf cho VieNeu-TTS Turbo. Hãy nhập file cục bộ.")
                    )
                val codecFile = resolveVieNeuCodecFile(dir)
                    ?: return@withContext Result.failure(
                        IllegalStateException("Thiếu file codec MOSS .onnx cho VieNeu-TTS Turbo. Hãy nhập file cục bộ.")
                    )
                val voicesFile = listOf("voices_turbo.json", "voices_v3_turbo.json", "voices.json")
                    .map { File(dir, it) }
                    .firstOrNull { it.isFile && it.length() > 0L }
                Result.success(
                    TtsModelPaths(
                        engineKind = TtsEngineKind.VIENEU_TURBO,
                        modelDir = dir.absolutePath,
                        modelFile = ggufFile.absolutePath,
                        voicesFile = voicesFile?.absolutePath.orEmpty(),
                        codecFile = codecFile.absolutePath,
                    )
                )
            } else {
                val localEspeak = File(dir, "espeak-ng-data")
                val globalEspeak = File(context.filesDir, "espeak-ng-data")
                val espeakDir = when {
                    isValidEspeakDir(localEspeak) -> localEspeak
                    isValidEspeakDir(globalEspeak) -> globalEspeak
                    else -> null
                }
                val lexiconFile = listOf("lexicon-vi.txt", "lexicon.txt")
                    .map { File(dir, it) }
                    .firstOrNull { it.isFile && it.length() > 0L }
                if (espeakDir == null && lexiconFile == null) {
                    return@withContext Result.failure(
                        IllegalStateException(
                            "Gói Piper TTS thiếu dữ liệu espeak-ng-data. Hãy vào Quản lý Model tải lại gói Piper Tiếng Việt."
                        )
                    )
                }
                val modelFile = selected.files
                    .firstOrNull { it.fileName.endsWith(".onnx", ignoreCase = true) }
                    ?.let { File(dir, it.relativePath) }
                    ?.takeIf { it.isFile && it.length() >= MIN_BINARY_MODEL_BYTES }
                    ?: dir.listFiles()?.firstOrNull {
                        it.isFile && it.name.endsWith(".onnx", ignoreCase = true) && it.length() >= MIN_BINARY_MODEL_BYTES
                    }
                    ?: return@withContext Result.failure(
                        IllegalStateException("Thiếu file model .onnx trong gói Piper TTS.")
                    )
                val tokensFile = resolveOrGenerateTokensFile(dir)
                    ?: return@withContext Result.failure(
                        IllegalStateException("Thiếu hoặc hỏng file tokens.txt cho Piper TTS. Hãy tải lại gói.")
                    )
                Result.success(
                    TtsModelPaths(
                        engineKind = TtsEngineKind.PIPER,
                        modelDir = dir.absolutePath,
                        modelFile = modelFile.absolutePath,
                        tokensFile = tokensFile.absolutePath,
                        lexiconFile = lexiconFile?.absolutePath.orEmpty(),
                        espeakDataDir = espeakDir?.absolutePath.orEmpty(),
                    )
                )
            }
        }

    override suspend fun resolveOcrModels(): Result<OcrModelPaths> =
        withContext(dispatchers.io) {
            refreshState()
            val pack = _modelPacks.value.firstOrNull {
                it.id == ModelCatalogDefaults.PACK_OCR_PADDLE_V4 && it.installState == ModelInstallState.INSTALLED
            } ?: _modelPacks.value.firstOrNull {
                it.category == ModelCategory.OCR && it.installState == ModelInstallState.INSTALLED
            } ?: return@withContext Result.failure(
                IllegalStateException("Chưa cài model OCR phụ đề cứng (PaddleOCR v4).")
            )
            val dir = File(modelsRootDir, pack.id)
            val det = File(dir, "ch_PP-OCRv4_det_infer.onnx")
            val rec = File(dir, "ch_PP-OCRv4_rec_infer.onnx")
            val keys = File(dir, "ppocr_keys_v1.txt")
            if (det.isFile && rec.isFile && keys.isFile) {
                Result.success(
                    OcrModelPaths(
                        detModelPath = det.absolutePath,
                        recModelPath = rec.absolutePath,
                        keysPath = keys.absolutePath,
                    )
                )
            } else {
                Result.failure(
                    IllegalStateException("Thiếu file model PaddleOCR v4 (det/rec/keys).")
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
        internal const val USER_AGENT = "NexoTransV-Android-App"
        internal const val MIN_BINARY_MODEL_BYTES = 4096L
        private val REQUIRED_ESPEAK_FILES = listOf("phontab", "phonindex", "phondata", "intonations")
        private val HTML_PREFIXES = listOf(
            "<!doctype", "<!--", "<?xml", "<html", "<head", "<body", "<title",
            "<meta", "<script", "<style", "<link", "<div", "<pre", "<center",
            "<error", "<h1", "<h2", "<h3", "<p>", "<p ",
        )

        fun isBinaryModelExtension(name: String): Boolean {
            val lower = name.lowercase()
            return lower.endsWith(".onnx") ||
                lower.endsWith(".gguf") ||
                lower.endsWith(".data") ||
                lower.endsWith(".npz")
        }

        fun sanitizeFileName(rawName: String): String =
            rawName.substringAfterLast('/')
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trimStart('.')
                .ifBlank { "imported_model.bin" }

        fun isValidEspeakDir(dir: File?): Boolean {
            if (dir == null || !dir.isDirectory) return false
            return REQUIRED_ESPEAK_FILES.all { name ->
                File(dir, name).let { it.isFile && it.length() > 0L && !looksLikeHtmlOrJson(it) }
            }
        }

        fun resolveVieNeuGgufFile(dir: File): File? =
            dir.listFiles()?.sortedBy { it.name }?.firstOrNull {
                it.isFile &&
                    it.name.endsWith(".gguf", ignoreCase = true) &&
                    it.length() >= MIN_BINARY_MODEL_BYTES &&
                    !looksLikeHtmlOrJson(it)
            }

        fun resolveVieNeuCodecFile(dir: File): File? {
            val candidates = dir.listFiles()?.sortedBy { it.name }.orEmpty().filter {
                it.isFile &&
                    it.name.endsWith(".onnx", ignoreCase = true) &&
                    it.length() >= MIN_BINARY_MODEL_BYTES &&
                    !it.name.contains("encoder", ignoreCase = true) &&
                    !it.name.contains("denoiser", ignoreCase = true) &&
                    !looksLikeHtmlOrJson(it)
            }
            return candidates.firstOrNull {
                it.name.contains("moss", ignoreCase = true) || it.name.contains("codec", ignoreCase = true)
            } ?: candidates.firstOrNull()
        }

        /**
         * Resolves a valid `tokens.txt` inside [modelDir].
         * If missing/invalid and a Piper `.onnx.json` config exists, generates `tokens.txt`
         * from its `phoneme_id_map` field (adapted from NexoTTS EspeakDataProvisioner).
         */
        fun resolveOrGenerateTokensFile(modelDir: File): File? {
            val tokensFile = File(modelDir, "tokens.txt")
            if (tokensFile.isFile && tokensFile.length() > 0L && !looksLikeHtmlOrJson(tokensFile)) {
                return tokensFile
            }
            val jsonConfig = modelDir.listFiles()?.firstOrNull {
                it.isFile && it.name.endsWith(".onnx.json", ignoreCase = true) && it.length() > 0L
            } ?: return null

            return runCatching {
                val root = JSONObject(jsonConfig.readText(Charsets.UTF_8))
                val idMap = root.optJSONObject("phoneme_id_map") ?: return@runCatching null
                if (idMap.length() == 0) return@runCatching null

                val sb = StringBuilder()
                val keys = idMap.keys()
                while (keys.hasNext()) {
                    val symbol = keys.next()
                    if (symbol.contains('\n') || symbol.contains('\r')) continue
                    val idArray = idMap.optJSONArray(symbol) ?: continue
                    if (idArray.length() == 0) continue
                    val id = idArray.optInt(0, Int.MIN_VALUE)
                    if (id == Int.MIN_VALUE) continue
                    sb.append(symbol).append(' ').append(id).append('\n')
                }
                if (sb.isEmpty()) return@runCatching null

                val tmp = File(modelDir, "tokens.txt.tmp")
                tmp.writeText(sb.toString(), Charsets.UTF_8)
                if (tokensFile.exists()) tokensFile.delete()
                if (!tmp.renameTo(tokensFile)) {
                    tmp.copyTo(tokensFile, overwrite = true)
                    tmp.delete()
                }
                tokensFile.takeIf { it.isFile && it.length() > 0L && !looksLikeHtmlOrJson(it) }
            }.getOrNull()
        }

        fun normalizeEspeakEntryPath(rawName: String): String {
            val parts = rawName.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.any { it == ".." }) {
                throw SecurityException("Đường dẫn lưu trữ không an toàn: $rawName")
            }
            val espeakIdx = parts.indexOf("espeak-ng-data")
            val effective = if (espeakIdx >= 0) {
                parts.subList(espeakIdx + 1, parts.size)
            } else {
                parts
            }
            return effective.joinToString("/")
        }

        fun extractEspeakTarBz2Atomic(
            archiveFile: File,
            packDir: File,
            requiredRelativePaths: List<String> = ModelCatalogDefaults.ESPEAK_REQUIRED_PATHS,
        ) {
            val espeakDir = File(packDir, "espeak-ng-data")
            val stagingDir = File(packDir, "espeak-ng-data.staging")
            try {
                stagingDir.deleteRecursively()
                stagingDir.mkdirs()
                val baseCanonical = stagingDir.canonicalPath
                val basePrefix = baseCanonical + File.separator
                archiveFile.inputStream().use { fis ->
                    BufferedInputStream(fis, 64 * 1024).use { bis ->
                        BZip2CompressorInputStream(bis, true).use { bzis ->
                            TarArchiveInputStream(bzis).use { tis ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    @Suppress("DEPRECATION")
                                    val entry = tis.nextTarEntry ?: break
                                    if (entry.isSymbolicLink || entry.isLink) continue
                                    val normalized = normalizeEspeakEntryPath(entry.name)
                                    if (normalized.isBlank()) continue
                                    val dest = File(stagingDir, normalized).canonicalFile
                                    if (dest.path != baseCanonical && !dest.path.startsWith(basePrefix)) {
                                        throw SecurityException("Phát hiện đường dẫn thoát thư mục (Zip-Slip): ${entry.name}")
                                    }
                                    if (entry.isDirectory) {
                                        dest.mkdirs()
                                    } else {
                                        dest.parentFile?.mkdirs()
                                        FileOutputStream(dest).use { out ->
                                            while (true) {
                                                val read = tis.read(buf)
                                                if (read == -1) break
                                                out.write(buf, 0, read)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val requiredNames = requiredRelativePaths.map { it.substringAfter("espeak-ng-data/") }
                val missing = requiredNames.filter { name ->
                    val f = File(stagingDir, name)
                    !f.isFile || f.length() <= 0L
                }
                if (missing.isNotEmpty()) {
                    throw IllegalStateException(
                        "Giải nén espeak-ng-data chưa đầy đủ, thiếu: ${missing.joinToString(", ")}"
                    )
                }
                espeakDir.deleteRecursively()
                if (!stagingDir.renameTo(espeakDir)) {
                    stagingDir.copyRecursively(espeakDir, overwrite = true)
                    stagingDir.deleteRecursively()
                }
            } catch (t: Throwable) {
                stagingDir.deleteRecursively()
                if (!isValidEspeakDir(espeakDir)) {
                    espeakDir.deleteRecursively()
                }
                throw t
            }
        }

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
