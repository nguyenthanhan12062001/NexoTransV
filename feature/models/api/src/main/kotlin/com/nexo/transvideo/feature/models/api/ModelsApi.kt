package com.nexo.transvideo.feature.models.api

import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.TtsModelPaths
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data object ModelsRoute

data class ResolvedPipelineModels(
    val vadModelPath: String,
    val asrModelPath: String,
    val asrTokensPath: String,
    val asrModelKind: String,
    val translationModelPath: String,
    val ttsModelPaths: TtsModelPaths,
)

interface ModelCatalogRepository {
    val modelPacks: StateFlow<List<ModelPack>>
    val readiness: StateFlow<ModelReadiness>
    val hardwareCapability: StateFlow<HardwareCapability>

    suspend fun refreshState()
    suspend fun probeHardware()
    suspend fun downloadPack(packId: String): Result<Unit>
    fun cancelDownload(packId: String)
    suspend fun deletePack(packId: String): Result<Unit>

    suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage): Result<ResolvedPhase1Models>
    suspend fun resolvePhase1Models(
        sourceLanguage: SourceLanguage,
        requireOfflineTranslation: Boolean,
    ): Result<ResolvedPhase1Models> = resolvePhase1Models(sourceLanguage)
    suspend fun resolveTtsModels(preferredKind: TtsEngineKind): Result<TtsModelPaths>
    suspend fun resolveTtsModels(
        preferredKind: TtsEngineKind,
        preferredPackId: String?,
    ): Result<TtsModelPaths> = resolveTtsModels(preferredKind)

    suspend fun resolveOcrModels(): Result<com.nexo.transvideo.core.speech.OcrModelPaths> =
        Result.failure(IllegalStateException("Chưa cài model OCR phụ đề cứng (PaddleOCR v4)."))

    suspend fun resolveVocalSeparatorModel(): Result<String> =
        Result.failure(IllegalStateException("Chưa cài model tách giọng/nhạc nền ONNX."))

    suspend fun resolveDiarizationModels(): Result<Pair<String, String>> =
        Result.failure(IllegalStateException("Chưa cài model phân tách người nói (segmentation + embedding)."))

    suspend fun importLocalFiles(packId: String, uriStrings: List<String>): Result<Int> =
        Result.failure(UnsupportedOperationException("Không hỗ trợ nhập file cục bộ cho gói $packId."))
}

data class ResolvedPhase1Models(
    val vadModelPath: String,
    val asrModelPath: String,
    val asrTokensPath: String,
    val asrModelKind: String,
    val translationModelPath: String,
)
