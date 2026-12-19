package com.nexo.tts.core.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.nexo.tts.core.model.ModelInstallStatus
import com.nexo.tts.core.model.TtsModelSpec
import com.nexo.tts.core.nativetts.ResolvedModelPaths
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

data class ModelInstallState(
  val spec: TtsModelSpec,
  val status: ModelInstallStatus,
  val downloadedBytes: Long = 0L,
  val totalBytes: Long = spec.downloadSizeBytes,
  val installedBytesOnDisk: Long = 0L,
  val errorMessage: String? = null,
) {
  val progress: Float
    get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

class ModelRepository(private val context: Context) {
  private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }

  fun modelDirectory(modelId: String): File = File(context.filesDir, "models/$modelId")

  fun voiceCloningRefDir(): File = File(context.filesDir, "voice_cloning_refs").apply { mkdirs() }

  fun observeModels(): Flow<List<ModelInstallState>> {
    val workFlows = ModelCatalog.offlineModels.map { spec ->
      workManager.getWorkInfosForUniqueWorkFlow(workName(spec.id)).combine(flow { emit(Unit) }) { infos, _ ->
        mapState(spec, infos)
      }
    }
    return combine(workFlows) { it.toList() }
  }

  fun isModelInstalled(modelId: String): Boolean {
    val dir = modelDirectory(modelId)
    if (!dir.isDirectory) return false
    val spec = ModelCatalog.findModel(modelId) ?: return false
    if (!spec.isAvailable) return false
    val okFile = File(dir, ".installed.ok")
    if (!okFile.isFile) return false
    if (spec.engine == com.nexo.tts.core.model.EngineType.VIENEU_TURBO) {
      val files = dir.listFiles()?.filter { it.isFile }.orEmpty()
      val hasGguf = files.any { it.name.endsWith(".gguf", ignoreCase = true) && it.length() >= 4096L }
      val hasCodec = files.any {
        it.length() >= 4096L &&
          it.name.endsWith(".onnx", ignoreCase = true) &&
          !it.name.contains("encoder", ignoreCase = true) &&
          !it.name.contains("denoiser", ignoreCase = true)
      }
      return hasGguf && hasCodec
    }
    if (spec.engine == com.nexo.tts.core.model.EngineType.VIENEU_TURBO_ONNX) {
      val hasBackbone =
        File(dir, "vieneu_prefill.onnx").let { it.isFile && it.length() >= 4096L } &&
          File(dir, "vieneu_decode_step.onnx").let { it.isFile && it.length() >= 4096L } &&
          File(dir, "vieneu_acoustic_cached.onnx").let { it.isFile && it.length() >= 4096L } &&
          File(dir, "vieneu_backbone_shared.data").let { it.isFile && it.length() >= 4096L } &&
          File(dir, "vieneu_v3_heads.npz").let { it.isFile && it.length() >= 4096L } &&
          File(dir, "config.json").let { it.isFile && it.length() > 0L } &&
          File(dir, "sea_g2p.bin").let { it.isFile && it.length() > 32L }
      val hasDecodeStep = File(dir, "moss_audio_tokenizer_decode_step.onnx").let { it.isFile && it.length() >= 4096L }
      val hasDecodeFull = File(dir, "moss_audio_tokenizer_decode_full.onnx").let { it.isFile && it.length() >= 4096L }
      val hasDecodeData = File(dir, "moss_audio_tokenizer_decode_shared.data").let { it.isFile && it.length() >= 4096L }
      return hasBackbone && (hasDecodeStep || hasDecodeFull) && hasDecodeData
    }
    return spec.files.all { file ->
      file.optional || File(dir, file.relativePath).let { it.isFile && it.length() > 0L }
    }
  }

  fun resolvePaths(modelId: String): ResolvedModelPaths? {
    val spec = ModelCatalog.findModel(modelId) ?: return null
    if (!spec.isAvailable) return null
    val dir = modelDirectory(modelId)
    if (!dir.isDirectory) return null

    val sortedFiles = dir.listFiles()?.sortedBy { it.name }.orEmpty()
    val expectedPrimary = when (spec.engine) {
      com.nexo.tts.core.model.EngineType.VIENEU_NANO ->
        File(dir, "text_encoder.onnx").takeIf { it.isFile && it.length() > 0L }
      com.nexo.tts.core.model.EngineType.VIENEU_TURBO_ONNX ->
        File(dir, "vieneu_prefill.onnx").takeIf { it.isFile && it.length() >= 4096L }
      com.nexo.tts.core.model.EngineType.VIENEU_TURBO -> {
        spec.files
          .map { it.relativePath }
          .firstOrNull { it.endsWith(".gguf", ignoreCase = true) }
          ?.let { File(dir, it) }
          ?.takeIf { it.isFile && it.length() >= 4096L }
          ?: sortedFiles.firstOrNull { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) && it.length() >= 4096L }
      }
      else -> {
        spec.files
          .map { it.relativePath }
          .firstOrNull { (it.endsWith(".onnx") && !it.contains("codec") && !it.contains("denoiser")) || it.endsWith(".gguf") }
          ?.let { File(dir, it) }
          ?.takeIf { it.isFile && it.length() > 0L }
      }
    }

    val modelFile = expectedPrimary ?: sortedFiles.firstOrNull {
      it.isFile && (it.name.endsWith(".gguf", ignoreCase = true) ||
        (it.name.endsWith(".onnx", ignoreCase = true) &&
          !it.name.contains("codec", ignoreCase = true) &&
          !it.name.contains("denoiser", ignoreCase = true)))
    } ?: return null

    val tokens = if (spec.engine == com.nexo.tts.core.model.EngineType.PIPER ||
      spec.engine == com.nexo.tts.core.model.EngineType.KOKORO
    ) {
      EspeakDataProvisioner.resolveOrGenerateTokensFile(dir)
    } else {
      null
    }
    val lexiconFiles = sortedFiles.filter { it.isFile && it.name.startsWith("lexicon") && it.name.endsWith(".txt") && it.length() > 0L }
    val lexicon = lexiconFiles.firstOrNull()
    val lexiconSpec = lexiconFiles.takeIf { it.isNotEmpty() }?.joinToString(",") { it.absolutePath }
    val voices = when (spec.engine) {
      com.nexo.tts.core.model.EngineType.VIENEU_NANO ->
        File(dir, "voices_v3_nano.json").takeIf { it.isFile && it.length() > 0L }
      com.nexo.tts.core.model.EngineType.VIENEU_TURBO_ONNX ->
        File(dir, "voices_v3_turbo.json").takeIf { it.isFile && it.length() > 0L }
      com.nexo.tts.core.model.EngineType.VIENEU_TURBO ->
        File(dir, "voices_turbo.json").takeIf { it.isFile && it.length() > 0L }
          ?: File(dir, "voices.json").takeIf { it.isFile && it.length() > 0L }
      else ->
        File(dir, "voices.bin").takeIf { it.isFile && it.length() > 0L }
    }
    val globalEspeak = File(context.filesDir, "espeak-ng-data")
    val localEspeak = File(dir, "espeak-ng-data")
    val espeak = when {
      EspeakDataProvisioner.isValid(globalEspeak) -> globalEspeak
      EspeakDataProvisioner.isValid(localEspeak) -> localEspeak
      else -> null
    }
    val codec = sortedFiles.firstOrNull {
      it.isFile &&
        it.length() >= 4096L &&
        it.name.endsWith(".onnx", ignoreCase = true) &&
        !it.name.contains("encoder", ignoreCase = true) &&
        !it.name.contains("denoiser", ignoreCase = true) &&
        (it.name.contains("moss", ignoreCase = true) || it.name.contains("codec", ignoreCase = true))
    } ?: if (spec.engine == com.nexo.tts.core.model.EngineType.VIENEU_TURBO) {
      sortedFiles.firstOrNull {
        it.isFile &&
          it.length() >= 4096L &&
          it.name.endsWith(".onnx", ignoreCase = true) &&
          !it.name.contains("encoder", ignoreCase = true) &&
          !it.name.contains("denoiser", ignoreCase = true)
      }
    } else {
      null
    }

    return ResolvedModelPaths(
      modelDir = dir,
      modelFile = modelFile,
      tokensFile = tokens,
      lexiconFile = lexicon,
      voicesFile = voices,
      espeakDataDir = espeak,
      codecFile = codec,
      lexiconSpec = lexiconSpec,
    )
  }

  suspend fun ensureEngineDependencies(modelId: String) = withContext(Dispatchers.IO) {
    val spec = ModelCatalog.findModel(modelId) ?: return@withContext
    if (spec.engine == com.nexo.tts.core.model.EngineType.PIPER ||
      spec.engine == com.nexo.tts.core.model.EngineType.KOKORO
    ) {
      val dir = modelDirectory(modelId)
      val localEspeak = File(dir, "espeak-ng-data")
      val globalEspeak = File(context.filesDir, "espeak-ng-data")
      if (!EspeakDataProvisioner.isValid(localEspeak) && !EspeakDataProvisioner.isValid(globalEspeak)) {
        EspeakDataProvisioner.ensureInstalled(context)
      }
      EspeakDataProvisioner.resolveOrGenerateTokensFile(dir)
    }
  }

  fun ensureEngineDependenciesBlocking(modelId: String) {
    val spec = ModelCatalog.findModel(modelId) ?: return
    if (spec.engine == com.nexo.tts.core.model.EngineType.PIPER ||
      spec.engine == com.nexo.tts.core.model.EngineType.KOKORO
    ) {
      val dir = modelDirectory(modelId)
      val localEspeak = File(dir, "espeak-ng-data")
      val globalEspeak = File(context.filesDir, "espeak-ng-data")
      if (!EspeakDataProvisioner.isValid(localEspeak) && !EspeakDataProvisioner.isValid(globalEspeak)) {
        EspeakDataProvisioner.ensureInstalled(context)
      }
      EspeakDataProvisioner.resolveOrGenerateTokensFile(dir)
    }
  }

  fun enqueueDownload(modelId: String) {
    val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
      .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL_ID to modelId))
      .setConstraints(
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
      )
      .build()
    workManager.enqueueUniqueWork(workName(modelId), ExistingWorkPolicy.KEEP, request)
  }

  fun cancelDownload(modelId: String) {
    workManager.cancelUniqueWork(workName(modelId))
  }

  suspend fun deleteModel(modelId: String) = withContext(Dispatchers.IO) {
    workManager.cancelUniqueWork(workName(modelId))
    modelDirectory(modelId).deleteRecursively()
  }

  suspend fun importLocalModelFiles(modelId: String, uris: List<Uri>): Result<Int> = withContext(Dispatchers.IO) {
    runCatching {
      val spec = ModelCatalog.findModel(modelId)
      val dir = modelDirectory(modelId).apply { mkdirs() }
      var imported = 0
      for (uri in uris) {
        val rawName = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}"
        val safeName = rawName.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dest = File(dir, safeName)
        context.contentResolver.openInputStream(uri)?.use { input ->
          dest.outputStream().use { output -> input.copyTo(output) }
        } ?: error("Cannot read selected file: $safeName")
        imported++
      }
      if (imported > 0) {
        if (spec?.engine == com.nexo.tts.core.model.EngineType.PIPER ||
          spec?.engine == com.nexo.tts.core.model.EngineType.KOKORO
        ) {
          EspeakDataProvisioner.resolveOrGenerateTokensFile(dir)
        }
        File(dir, ".installed.ok").writeText("imported=${System.currentTimeMillis()}\n")
      }
      imported
    }
  }

  suspend fun importVoiceCloningSample(uri: Uri): Result<File> = withContext(Dispatchers.IO) {
    runCatching {
      val rawName = queryDisplayName(uri) ?: "voice_ref_${System.currentTimeMillis()}.wav"
      val safeName = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_")
      val dest = File(voiceCloningRefDir(), safeName)
      context.contentResolver.openInputStream(uri)?.use { input ->
        dest.outputStream().use { output -> input.copyTo(output) }
      } ?: error("Unable to open selected audio reference.")
      dest
    }
  }

  fun listVoiceCloningSamples(): List<File> {
    return voiceCloningRefDir().listFiles()?.filter {
      it.isFile &&
        !it.name.endsWith(com.nexo.tts.core.nativetts.VieNeuVoiceStore.CLONE_FILE_SUFFIX) &&
        !it.name.endsWith(com.nexo.tts.core.nativetts.VieNeuVoiceStore.TURBO_CLONE_FILE_SUFFIX)
    }?.sortedByDescending { it.lastModified() } ?: emptyList()
  }

  fun listClonedVoices(): List<com.nexo.tts.core.model.VoiceProfile> {
    val refDir = voiceCloningRefDir()
    val turboClones = com.nexo.tts.core.nativetts.VieNeuVoiceStore.listClonedTurboVoices(refDir).map { rec ->
      val parsedDialect = rec.tuning?.dialect ?: com.nexo.tts.core.nativetts.VieNeuVoiceStore.parseDialect(rec.dialect)
      val effectiveTuning = rec.tuning?.copy(dialect = parsedDialect)
        ?: com.nexo.tts.core.model.ClonedVoiceTuning.forPreset(
          preset = com.nexo.tts.core.model.CloneTuningPreset.ORIGINAL_PROSODY,
          engine = com.nexo.tts.core.model.EngineType.VIENEU_TURBO_ONNX,
          dialect = parsedDialect,
        )
      val dialectLabel = when (parsedDialect) {
        com.nexo.tts.core.model.VieNeuDialect.NORTH -> "Bắc"
        com.nexo.tts.core.model.VieNeuDialect.CENTRAL -> "Trung"
        com.nexo.tts.core.model.VieNeuDialect.SOUTH -> "Nam"
        com.nexo.tts.core.model.VieNeuDialect.AUTO -> null
      }
      val baseDesc = rec.description.ifBlank { "Turbo 48kHz · Voice Cloning" }
      com.nexo.tts.core.model.VoiceProfile(
        id = "clone_turbo_${rec.id}",
        modelId = "vieneu-v3-turbo-onnx-fp32",
        name = "${rec.name} (Turbo Clone)",
        languageCode = "vi",
        languageLabel = listOfNotNull("Tiếng Việt · Turbo 48kHz", dialectLabel).joinToString(" · "),
        gender = rec.gender,
        styleTag = baseDesc,
        engine = com.nexo.tts.core.model.EngineType.VIENEU_TURBO_ONNX,
        speakerId = 0,
        isOnline = false,
        presetKey = "clone_turbo:${rec.id}",
        isCloned = true,
        dialect = parsedDialect,
        cloneTuning = effectiveTuning,
      )
    }
    val nanoClones = com.nexo.tts.core.nativetts.VieNeuVoiceStore.listClonedVoices(refDir).map { rec ->
      val parsedDialect = rec.tuning?.dialect ?: com.nexo.tts.core.nativetts.VieNeuVoiceStore.parseDialect(rec.dialect)
      val effectiveTuning = rec.tuning?.copy(dialect = parsedDialect)
        ?: com.nexo.tts.core.model.ClonedVoiceTuning.forPreset(
          preset = com.nexo.tts.core.model.CloneTuningPreset.ORIGINAL_PROSODY,
          engine = com.nexo.tts.core.model.EngineType.VIENEU_NANO,
          dialect = parsedDialect,
        )
      val dialectLabel = when (parsedDialect) {
        com.nexo.tts.core.model.VieNeuDialect.NORTH -> "Bắc"
        com.nexo.tts.core.model.VieNeuDialect.CENTRAL -> "Trung"
        com.nexo.tts.core.model.VieNeuDialect.SOUTH -> "Nam"
        com.nexo.tts.core.model.VieNeuDialect.AUTO -> null
      }
      com.nexo.tts.core.model.VoiceProfile(
        id = "clone_${rec.id}",
        modelId = "vieneu-v3-nano",
        name = "${rec.name} (Nano Clone)",
        languageCode = "vi",
        languageLabel = listOfNotNull("Tiếng Việt · Nano 24kHz", dialectLabel).joinToString(" · "),
        gender = rec.gender,
        styleTag = rec.description.ifBlank { "Voice Cloning · Offline" },
        engine = com.nexo.tts.core.model.EngineType.VIENEU_NANO,
        speakerId = 0,
        isOnline = false,
        presetKey = "clone:${rec.id}",
        isCloned = true,
        dialect = parsedDialect,
        cloneTuning = effectiveTuning,
      )
    }
    return nanoClones + turboClones
  }

  suspend fun updateClonedVoiceTuning(
    voiceId: String,
    tuning: com.nexo.tts.core.model.ClonedVoiceTuning,
  ): Boolean = withContext(Dispatchers.IO) {
    com.nexo.tts.core.nativetts.VieNeuVoiceStore.updateClonedVoiceTuning(voiceCloningRefDir(), voiceId, tuning)
  }

  suspend fun renameClonedVoice(
    voiceId: String,
    newName: String,
  ): Boolean = withContext(Dispatchers.IO) {
    com.nexo.tts.core.nativetts.VieNeuVoiceStore.renameClonedVoice(voiceCloningRefDir(), voiceId, newName)
  }

  suspend fun importGgufReferenceJson(uri: Uri): Result<File> = withContext(Dispatchers.IO) {
    runCatching {
      val rawName = queryDisplayName(uri) ?: "gguf_ref_${System.currentTimeMillis()}.json"
      val base = rawName.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
      val safeName = if (base.endsWith(".json", ignoreCase = true)) base else "$base.json"
      val refDir = File(voiceCloningRefDir(), "gguf_refs").apply { mkdirs() }
      val dest = File(refDir, safeName)
      context.contentResolver.openInputStream(uri)?.use { input ->
        dest.outputStream().use { output -> input.copyTo(output) }
      } ?: error("Không thể đọc tệp tham chiếu JSON đã chọn.")
      require(dest.length() > 16L) { "Tệp JSON tham chiếu không hợp lệ hoặc quá ngắn." }
      dest
    }
  }

  suspend fun deleteClonedVoice(voiceId: String): Boolean = withContext(Dispatchers.IO) {
    com.nexo.tts.core.nativetts.VieNeuVoiceStore.deleteClonedVoice(voiceCloningRefDir(), voiceId)
  }

  fun suggestedClonedVoiceExportFileName(voiceId: String, displayName: String): String {
    val src = com.nexo.tts.core.nativetts.VieNeuVoiceStore.findClonedVoiceFile(voiceCloningRefDir(), voiceId)
    val suffix = if (src?.name?.endsWith(com.nexo.tts.core.nativetts.VieNeuVoiceStore.TURBO_CLONE_FILE_SUFFIX) == true) {
      com.nexo.tts.core.nativetts.VieNeuVoiceStore.TURBO_CLONE_FILE_SUFFIX
    } else {
      com.nexo.tts.core.nativetts.VieNeuVoiceStore.CLONE_FILE_SUFFIX
    }
    val safeName = displayName.trim().replace(Regex("""[^\p{L}\p{N}_-]+"""), "_").take(36).ifBlank { "nexo_voice" }
    return "$safeName$suffix"
  }

  suspend fun exportClonedVoiceToUri(voiceId: String, destUri: Uri): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
      val src = com.nexo.tts.core.nativetts.VieNeuVoiceStore.findClonedVoiceFile(voiceCloningRefDir(), voiceId)
        ?: error("Không tìm thấy tệp giọng clone để sao lưu.")
      context.contentResolver.openOutputStream(destUri)?.use { out ->
        src.inputStream().use { input -> input.copyTo(out) }
      } ?: error("Không thể ghi tệp sao lưu giọng.")
      src.name
    }
  }

  suspend fun importClonedVoiceFromUri(srcUri: Uri): Result<Pair<String, Boolean>> = withContext(Dispatchers.IO) {
    runCatching {
      val raw = context.contentResolver.openInputStream(srcUri)?.use { input ->
        input.bufferedReader(Charsets.UTF_8).readText()
      } ?: error("Không thể đọc tệp sao lưu giọng.")
      com.nexo.tts.core.nativetts.VieNeuVoiceStore.importClonedVoiceJson(voiceCloningRefDir(), raw).getOrThrow()
    }
  }

  private fun queryDisplayName(uri: Uri): String? {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst()) {
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0) return cursor.getString(idx)
      }
    }
    return uri.lastPathSegment?.substringAfterLast('/')
  }

  private fun mapState(spec: TtsModelSpec, infos: List<WorkInfo>): ModelInstallState {
    val installed = isModelInstalled(spec.id)
    val diskBytes = if (installed) modelDirectory(spec.id).walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
    val active = infos.firstOrNull { !it.state.isFinished } ?: infos.firstOrNull()

    if (installed && (active == null || active.state != WorkInfo.State.RUNNING)) {
      return ModelInstallState(
        spec = spec,
        status = ModelInstallStatus.INSTALLED,
        downloadedBytes = spec.downloadSizeBytes,
        totalBytes = spec.downloadSizeBytes,
        installedBytesOnDisk = diskBytes,
      )
    }

    return when (active?.state) {
      WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> ModelInstallState(spec, ModelInstallStatus.QUEUED)
      WorkInfo.State.RUNNING -> {
        val phase = active.progress.getString(ModelDownloadWorker.KEY_PHASE)
        val status = if (phase == "verifying") ModelInstallStatus.VERIFYING else ModelInstallStatus.DOWNLOADING
        val downloaded = active.progress.getLong(ModelDownloadWorker.KEY_DOWNLOADED, 0L)
        val total = active.progress.getLong(ModelDownloadWorker.KEY_TOTAL, spec.downloadSizeBytes)
        ModelInstallState(spec, status, downloaded, total)
      }
      WorkInfo.State.FAILED -> ModelInstallState(
        spec = spec,
        status = ModelInstallStatus.FAILED,
        errorMessage = active.outputData.getString(ModelDownloadWorker.KEY_ERROR),
      )
      else -> ModelInstallState(spec, if (installed) ModelInstallStatus.INSTALLED else ModelInstallStatus.NOT_INSTALLED, installedBytesOnDisk = diskBytes)
    }
  }

  private fun workName(modelId: String) = "nexo-model-dl-$modelId"
}
