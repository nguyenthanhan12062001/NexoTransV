package com.nexo.transvideo.feature.models.impl

import com.nexo.transvideo.core.model.ModelCategory
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.OcrModelPaths
import com.nexo.transvideo.core.speech.TtsModelPaths
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import org.json.JSONObject
import java.io.File

internal object ModelPathResolver {
    fun resolvePhase1Models(
        packs: List<ModelPack>,
        modelsRootDir: File,
        sourceLanguage: SourceLanguage,
        requireOfflineTranslation: Boolean,
    ): Result<ResolvedPhase1Models> {
        val vad = packs.firstOrNull {
            it.category == ModelCategory.VAD && it.installState == ModelInstallState.INSTALLED
        } ?: return Result.failure(
            IllegalStateException("Chưa tải gói Silero VAD. Hãy vào Quản lý Model để tải.")
        )

        val asr = packs.firstOrNull {
            it.category == ModelCategory.ASR &&
                it.installState == ModelInstallState.INSTALLED &&
                sourceLanguage in it.supportedLanguages
        } ?: return Result.failure(
            IllegalStateException("Chưa có model nhận dạng giọng nói cho ${sourceLanguage.displayNameVi}.")
        )

        val translator = packs.firstOrNull {
            it.category == ModelCategory.TRANSLATION &&
                it.installState == ModelInstallState.INSTALLED &&
                sourceLanguage in it.supportedLanguages
        }
        if (translator == null && requireOfflineTranslation) {
            return Result.failure(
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

        return Result.success(
            ResolvedPhase1Models(
                vadModelPath = File(vadDir, vad.files.first().relativePath).absolutePath,
                asrModelPath = File(asrDir, asr.files.first { it.fileName.endsWith(".onnx") }.relativePath).absolutePath,
                asrTokensPath = File(asrDir, asr.files.first { it.fileName == "tokens.txt" }.relativePath).absolutePath,
                asrModelKind = if (asr.id.contains("paraformer")) "paraformer" else "sensevoice",
                translationModelPath = translationPath,
            )
        )
    }

    fun resolveTtsModels(
        packs: List<ModelPack>,
        modelsRootDir: File,
        appFilesDir: File,
        preferredKind: TtsEngineKind,
        preferredPackId: String?,
    ): Result<TtsModelPaths> {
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
                it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_FUSED_Q8 && it.installState == ModelInstallState.INSTALLED
            } ?: packs.firstOrNull {
                it.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_INT8 && it.installState == ModelInstallState.INSTALLED
            } ?: packs.firstOrNull {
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
        } ?: return Result.failure(
            IllegalStateException("Chưa tải giọng đọc TTS tiếng Việt. Hãy vào Quản lý Model để tải.")
        )

        val dir = File(modelsRootDir, selected.id)
        val effectiveKind = when (selected.id) {
            ModelCatalogDefaults.PACK_TTS_VIENEU_NANO -> TtsEngineKind.VIENEU_NANO
            ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_ONNX,
            ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_INT8,
            ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_FUSED_Q8,
            ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO,
            -> TtsEngineKind.VIENEU_TURBO
            else -> TtsEngineKind.PIPER
        }

        return when {
            selected.id == ModelCatalogDefaults.PACK_TTS_VIENEU_NANO -> resolveVieNeuNano(dir)
            selected.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_FUSED_Q8 -> resolveVieNeuTurboFusedQ8(dir)
            selected.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_ONNX ||
                selected.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_INT8 -> resolveVieNeuTurboOnnx(dir)
            effectiveKind == TtsEngineKind.VIENEU_TURBO -> resolveVieNeuTurboGguf(dir)
            else -> resolvePiper(selected, dir, appFilesDir)
        }
    }

    private fun resolveVieNeuNano(dir: File): Result<TtsModelPaths> {
        val minBin = ModelFileDownloader.MIN_BINARY_MODEL_BYTES
        val requiredCore = listOf(
            "text_encoder.onnx" to minBin,
            "duration_predictor.onnx" to minBin,
            "vector_estimator.onnx" to minBin,
            "codec_decoder.onnx" to minBin,
            "config.json" to 16L,
            "constants.npz" to 16L,
            "sea_g2p.bin" to 32L,
        )
        val missing = requiredCore.firstOrNull { (name, minBytes) ->
            val f = File(dir, name)
            !f.isFile || f.length() < minBytes
        }
        if (missing != null) {
            return Result.failure(
                IllegalStateException("Thiếu file ${missing.first} trong gói VieNeu-TTS v3 Nano ONNX.")
            )
        }
        val voicesFile = File(dir, "voices_v3_nano.json")
            .takeIf { it.isFile && it.length() > 0L }
        return Result.success(
            TtsModelPaths(
                engineKind = TtsEngineKind.VIENEU_NANO,
                modelDir = dir.absolutePath,
                modelFile = File(dir, "vector_estimator.onnx").absolutePath,
                voicesFile = voicesFile?.absolutePath.orEmpty(),
                codecFile = File(dir, "codec_decoder.onnx").absolutePath,
            )
        )
    }

    private fun resolveVieNeuTurboOnnx(dir: File): Result<TtsModelPaths> {
        val minBin = ModelFileDownloader.MIN_BINARY_MODEL_BYTES
        val prefillFile = com.nexo.transvideo.core.speech.vieneu.VieNeuModelFiles
            .resolveVariant(dir, "vieneu_prefill", minBytes = minBin)
            ?: return Result.failure(
                IllegalStateException("Thiếu file vieneu_prefill (.ort/.int8.onnx/.onnx) trong gói VieNeu-TTS v3 Turbo ONNX.")
            )
        val codecStepFile = com.nexo.transvideo.core.speech.vieneu.VieNeuModelFiles
            .resolveVariant(dir, "moss_audio_tokenizer_decode_step", minBytes = minBin)
            ?: com.nexo.transvideo.core.speech.vieneu.VieNeuModelFiles
                .resolveVariant(dir, "moss_audio_tokenizer_decode_full", minBytes = minBin)
            ?: return Result.failure(
                IllegalStateException("Thiếu file giải mã MOSS 48kHz trong gói VieNeu-TTS v3 Turbo ONNX.")
            )
        val voicesFile = listOf("voices_v3_turbo.json", "voices_turbo.json")
            .map { File(dir, it) }
            .firstOrNull { it.isFile && it.length() > 0L }
        return Result.success(
            TtsModelPaths(
                engineKind = TtsEngineKind.VIENEU_TURBO,
                modelDir = dir.absolutePath,
                modelFile = prefillFile.absolutePath,
                voicesFile = voicesFile?.absolutePath.orEmpty(),
                codecFile = codecStepFile.absolutePath,
            )
        )
    }

    private fun resolveVieNeuTurboFusedQ8(dir: File): Result<TtsModelPaths> {
        val minBin = ModelFileDownloader.MIN_BINARY_MODEL_BYTES
        val fusedFile = File(dir, com.nexo.transvideo.core.speech.vieneu.VieNeuTurboFusedOnnxEngine.FUSED_MODEL_FILE)
        if (!fusedFile.isFile || fusedFile.length() < minBin) {
            return Result.failure(
                IllegalStateException("Thiếu file frame_q8.onnx trong gói VieNeu-TTS v3 Turbo Fused Q8.")
            )
        }
        for (i in 0..4) {
            val shard = File(dir, "frame_q8.data$i")
            if (!shard.isFile || shard.length() < minBin) {
                return Result.failure(
                    IllegalStateException("Thiếu file external data frame_q8.data$i trong gói VieNeu-TTS v3 Turbo Fused Q8.")
                )
            }
        }
        val codecStepFile = com.nexo.transvideo.core.speech.vieneu.VieNeuModelFiles
            .resolveVariant(dir, "moss_audio_tokenizer_decode_step", minBytes = minBin)
            ?: com.nexo.transvideo.core.speech.vieneu.VieNeuModelFiles
                .resolveVariant(dir, "moss_audio_tokenizer_decode_full", minBytes = minBin)
            ?: return Result.failure(
                IllegalStateException("Thiếu file giải mã MOSS 48kHz trong gói VieNeu-TTS v3 Turbo Fused Q8.")
            )
        val voicesFile = listOf("voices_v3_turbo.json", "voices_turbo.json")
            .map { File(dir, it) }
            .firstOrNull { it.isFile && it.length() > 0L }
        return Result.success(
            TtsModelPaths(
                engineKind = TtsEngineKind.VIENEU_TURBO,
                modelDir = dir.absolutePath,
                modelFile = fusedFile.absolutePath,
                voicesFile = voicesFile?.absolutePath.orEmpty(),
                codecFile = codecStepFile.absolutePath,
            )
        )
    }

    private fun resolveVieNeuTurboGguf(dir: File): Result<TtsModelPaths> {
        val ggufFile = resolveVieNeuGgufFile(dir)
            ?: return Result.failure(
                IllegalStateException("Thiếu file .gguf cho VieNeu-TTS Turbo. Hãy nhập file cục bộ.")
            )
        val codecFile = resolveVieNeuCodecFile(dir)
            ?: return Result.failure(
                IllegalStateException("Thiếu file codec MOSS .onnx cho VieNeu-TTS Turbo. Hãy nhập file cục bộ.")
            )
        val voicesFile = listOf("voices_turbo.json", "voices_v3_turbo.json", "voices.json")
            .map { File(dir, it) }
            .firstOrNull { it.isFile && it.length() > 0L }
        return Result.success(
            TtsModelPaths(
                engineKind = TtsEngineKind.VIENEU_TURBO,
                modelDir = dir.absolutePath,
                modelFile = ggufFile.absolutePath,
                voicesFile = voicesFile?.absolutePath.orEmpty(),
                codecFile = codecFile.absolutePath,
            )
        )
    }

    private fun resolvePiper(selected: ModelPack, dir: File, appFilesDir: File): Result<TtsModelPaths> {
        val minBin = ModelFileDownloader.MIN_BINARY_MODEL_BYTES
        val localEspeak = File(dir, "espeak-ng-data")
        val globalEspeak = File(appFilesDir, "espeak-ng-data")
        val espeakDir = when {
            ModelArchiveUtils.isValidEspeakDir(localEspeak) -> localEspeak
            ModelArchiveUtils.isValidEspeakDir(globalEspeak) -> globalEspeak
            else -> null
        }
        val lexiconFile = listOf("lexicon-vi.txt", "lexicon.txt")
            .map { File(dir, it) }
            .firstOrNull { it.isFile && it.length() > 0L }
        if (espeakDir == null && lexiconFile == null) {
            return Result.failure(
                IllegalStateException(
                    "Gói Piper TTS thiếu dữ liệu espeak-ng-data. Hãy vào Quản lý Model tải lại gói Piper Tiếng Việt."
                )
            )
        }
        val modelFile = selected.files
            .firstOrNull { it.fileName.endsWith(".onnx", ignoreCase = true) }
            ?.let { File(dir, it.relativePath) }
            ?.takeIf { it.isFile && it.length() >= minBin }
            ?: dir.listFiles()?.firstOrNull {
                it.isFile && it.name.endsWith(".onnx", ignoreCase = true) && it.length() >= minBin
            }
            ?: return Result.failure(
                IllegalStateException("Thiếu file model .onnx trong gói Piper TTS.")
            )
        val tokensFile = resolveOrGenerateTokensFile(dir)
            ?: return Result.failure(
                IllegalStateException("Thiếu hoặc hỏng file tokens.txt cho Piper TTS. Hãy tải lại gói.")
            )
        return Result.success(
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

    fun resolveOcrModels(packs: List<ModelPack>, modelsRootDir: File): Result<OcrModelPaths> {
        val pack = packs.firstOrNull {
            it.id == ModelCatalogDefaults.PACK_OCR_PADDLE_V4 && it.installState == ModelInstallState.INSTALLED
        } ?: packs.firstOrNull {
            it.category == ModelCategory.OCR && it.installState == ModelInstallState.INSTALLED
        } ?: return Result.failure(
            IllegalStateException("Chưa cài model OCR phụ đề cứng (PaddleOCR v4).")
        )
        val dir = File(modelsRootDir, pack.id)
        val det = File(dir, "ch_PP-OCRv4_det_infer.onnx")
        val rec = File(dir, "ch_PP-OCRv4_rec_infer.onnx")
        val keys = File(dir, "ppocr_keys_v1.txt")
        return if (det.isFile && rec.isFile && keys.isFile) {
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

    fun resolveVocalSeparatorModel(packs: List<ModelPack>, modelsRootDir: File): Result<String> {
        val pack = packs.firstOrNull {
            it.category == ModelCategory.VOCAL_SEPARATION && it.installState == ModelInstallState.INSTALLED
        } ?: return Result.failure(
            IllegalStateException("Chưa cài model tách giọng/nhạc nền ONNX.")
        )
        val dir = File(modelsRootDir, pack.id)
        val marker = pack.files.firstNotNullOfOrNull { it.extractedMarkerPath }
        val resolved = if (marker != null) File(dir, marker) else File(dir, pack.files.first().relativePath)
        return if (resolved.exists()) {
            Result.success(resolved.absolutePath)
        } else {
            Result.failure(IllegalStateException("Thiếu file model tách giọng/nhạc nền: ${resolved.name}"))
        }
    }

    fun resolveDiarizationModels(packs: List<ModelPack>, modelsRootDir: File): Result<Pair<String, String>> {
        val pack = packs.firstOrNull {
            it.category == ModelCategory.DIARIZATION && it.installState == ModelInstallState.INSTALLED
        } ?: return Result.failure(
            IllegalStateException("Chưa cài model phân tách người nói (segmentation + embedding).")
        )
        val dir = File(modelsRootDir, pack.id)
        val segSpec = pack.files.getOrNull(0)
        val embSpec = pack.files.getOrNull(1)
        if (segSpec == null || embSpec == null) {
            return Result.failure(IllegalStateException("Gói diarization thiếu cấu hình file."))
        }
        val segFile = File(dir, segSpec.extractedMarkerPath ?: segSpec.relativePath)
        val embFile = File(dir, embSpec.extractedMarkerPath ?: embSpec.relativePath)
        return if (segFile.exists() && embFile.exists()) {
            Result.success(segFile.absolutePath to embFile.absolutePath)
        } else {
            Result.failure(IllegalStateException("Thiếu file segmentation/embedding cho diarization."))
        }
    }

    fun resolveVieNeuGgufFile(dir: File): File? =
        dir.listFiles()?.sortedBy { it.name }?.firstOrNull {
            it.isFile &&
                it.name.endsWith(".gguf", ignoreCase = true) &&
                it.length() >= ModelFileDownloader.MIN_BINARY_MODEL_BYTES &&
                !ModelFileDownloader.looksLikeHtmlOrJson(it)
        }

    fun resolveVieNeuCodecFile(dir: File): File? {
        val candidates = dir.listFiles()?.sortedBy { it.name }.orEmpty().filter {
            it.isFile &&
                it.name.endsWith(".onnx", ignoreCase = true) &&
                it.length() >= ModelFileDownloader.MIN_BINARY_MODEL_BYTES &&
                !it.name.contains("encoder", ignoreCase = true) &&
                !it.name.contains("denoiser", ignoreCase = true) &&
                !ModelFileDownloader.looksLikeHtmlOrJson(it)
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
        if (tokensFile.isFile && tokensFile.length() > 0L && !ModelFileDownloader.looksLikeHtmlOrJson(tokensFile)) {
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
            tokensFile.takeIf {
                it.isFile && it.length() > 0L && !ModelFileDownloader.looksLikeHtmlOrJson(it)
            }
        }.getOrNull()
    }
}
