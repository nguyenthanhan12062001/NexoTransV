package com.nexo.transvideo.feature.models.impl

import android.content.Context
import android.net.Uri
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelCategory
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
                    val installed = ModelArchiveUtils.isPackInstalled(pack, dir)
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
                it.copy(installState = ModelInstallState.ERROR, downloadProgress = 0f, errorMessage = msg)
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
                        ModelFileDownloader.downloadFileFromUrl(
                            client = client,
                            spec = spec,
                            url = url,
                            partFile = partFile,
                            allowResume = true,
                            fileIndex = idx,
                            totalFiles = totalFiles,
                            onCallCreated = { activeCalls[packId] = it },
                            onProgress = { overall -> updatePack(packId) { p -> p.copy(downloadProgress = overall) } },
                        )
                    }
                    if (attempt.isFailure && hadPartial && attempt.exceptionOrNull() !is CancellationException) {
                        // A stale .part file from a previous failed attempt or URL mirror can cause HTTP 416 or mismatch.
                        partFile.delete()
                        attempt = runCatching {
                            ModelFileDownloader.downloadFileFromUrl(
                                client = client,
                                spec = spec,
                                url = url,
                                partFile = partFile,
                                allowResume = false,
                                fileIndex = idx,
                                totalFiles = totalFiles,
                                onCallCreated = { activeCalls[packId] = it },
                                onProgress = { overall -> updatePack(packId) { p -> p.copy(downloadProgress = overall) } },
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
                        ModelArchiveUtils.extractEspeakTarBz2Atomic(
                            archiveFile = targetFile,
                            packDir = packDir,
                            requiredRelativePaths = requiredPaths,
                        )
                    } else {
                        ModelArchiveUtils.extractTarBz2Archive(targetFile, packDir)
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
                ModelPathResolver.resolveOrGenerateTokensFile(packDir)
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
                    val displayName = ModelFileDownloader.queryDisplayName(context, uri)
                        ?: "imported_${System.currentTimeMillis()}"
                    val safeName = ModelFileDownloader.sanitizeFileName(displayName)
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
                        if (ModelArchiveUtils.isBinaryModelExtension(safeName) &&
                            part.length() < MIN_BINARY_MODEL_BYTES
                        ) {
                            throw IllegalStateException("File $safeName quá nhỏ (${part.length()} bytes), không phải model hợp lệ.")
                        }
                        if (!safeName.endsWith(".json", ignoreCase = true) &&
                            ModelFileDownloader.looksLikeHtmlOrJson(part)
                        ) {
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
                    ModelPathResolver.resolveOrGenerateTokensFile(packDir)
                }
                refreshState()
                imported
            }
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
    ): Result<ResolvedPhase1Models> = withContext(dispatchers.io) {
        refreshState()
        ModelPathResolver.resolvePhase1Models(_modelPacks.value, modelsRootDir, sourceLanguage, requireOfflineTranslation)
    }

    override suspend fun resolveTtsModels(preferredKind: TtsEngineKind): Result<TtsModelPaths> =
        resolveTtsModels(preferredKind, preferredPackId = null)

    override suspend fun resolveTtsModels(
        preferredKind: TtsEngineKind,
        preferredPackId: String?,
    ): Result<TtsModelPaths> = withContext(dispatchers.io) {
        refreshState()
        ModelPathResolver.resolveTtsModels(_modelPacks.value, modelsRootDir, context.filesDir, preferredKind, preferredPackId)
    }

    override suspend fun resolveOcrModels(): Result<OcrModelPaths> = withContext(dispatchers.io) {
        refreshState()
        ModelPathResolver.resolveOcrModels(_modelPacks.value, modelsRootDir)
    }

    override suspend fun resolveVocalSeparatorModel(): Result<String> = withContext(dispatchers.io) {
        refreshState()
        ModelPathResolver.resolveVocalSeparatorModel(_modelPacks.value, modelsRootDir)
    }

    override suspend fun resolveDiarizationModels(): Result<Pair<String, String>> = withContext(dispatchers.io) {
        refreshState()
        ModelPathResolver.resolveDiarizationModels(_modelPacks.value, modelsRootDir)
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
        internal const val USER_AGENT = ModelFileDownloader.USER_AGENT
        internal const val MIN_BINARY_MODEL_BYTES = ModelFileDownloader.MIN_BINARY_MODEL_BYTES

        fun isBinaryModelExtension(name: String): Boolean = ModelArchiveUtils.isBinaryModelExtension(name)
        fun sanitizeFileName(rawName: String): String = ModelFileDownloader.sanitizeFileName(rawName)
        fun isValidEspeakDir(dir: File?): Boolean = ModelArchiveUtils.isValidEspeakDir(dir)
        fun resolveVieNeuGgufFile(dir: File): File? = ModelPathResolver.resolveVieNeuGgufFile(dir)
        fun resolveVieNeuCodecFile(dir: File): File? = ModelPathResolver.resolveVieNeuCodecFile(dir)
        fun resolveOrGenerateTokensFile(modelDir: File): File? = ModelPathResolver.resolveOrGenerateTokensFile(modelDir)
        fun normalizeEspeakEntryPath(rawName: String): String = ModelArchiveUtils.normalizeEspeakEntryPath(rawName)
        fun extractEspeakTarBz2Atomic(
            archiveFile: File,
            packDir: File,
            requiredRelativePaths: List<String> = ModelCatalogDefaults.ESPEAK_REQUIRED_PATHS,
        ) = ModelArchiveUtils.extractEspeakTarBz2Atomic(archiveFile, packDir, requiredRelativePaths)
        fun looksLikeHtmlOrJson(file: File): Boolean = ModelFileDownloader.looksLikeHtmlOrJson(file)
        fun parseTotalFromContentRange(header: String?): Long? = ModelFileDownloader.parseTotalFromContentRange(header)
        fun computeSha256Hex(file: File): String = ModelFileDownloader.computeSha256Hex(file)
        fun extractTarBz2Archive(archiveFile: File, destDir: File) =
            ModelArchiveUtils.extractTarBz2Archive(archiveFile, destDir)
    }
}
