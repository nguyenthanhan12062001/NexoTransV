package com.nexo.transvideo.feature.dubbing.impl.repository

import android.content.Context
import com.nexo.transvideo.core.common.DictionaryJsonCodec
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.NanoVoiceCloneRequest
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.speech.vieneu.VieNeuVoiceStore
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

internal class DubbingVoiceDictManager(
    private val context: Context,
    private val ttsEngine: TtsEngine,
    private val hardwareProbe: HardwareProbeGateway,
    private val modelCatalog: ModelCatalogRepository,
    private val dispatchers: DispatcherProvider,
    private val state: DubbingStateCoordinator,
) {
    private val _pronunciationDict = MutableStateFlow<List<PronunciationDictEntry>>(emptyList())
    val pronunciationDict = _pronunciationDict.asStateFlow()

    private val _nanoClonedVoices = MutableStateFlow<List<ClonedNanoVoiceInfo>>(emptyList())
    val nanoClonedVoices = _nanoClonedVoices.asStateFlow()

    private val pronunciationDictFile: File
        get() = File(context.filesDir, "nexo_pronunciation_dict.json")

    val nanoCloningDir: File
        get() = File(context.filesDir, "vieneu_nano_clones").apply { mkdirs() }

    fun loadFromDisk() {
        val dictFile = pronunciationDictFile
        if (dictFile.isFile) {
            runCatching {
                DictionaryJsonCodec.decodePronunciationDict(dictFile.readText(Charsets.UTF_8)).getOrNull()
            }.getOrNull()?.let { _pronunciationDict.value = it }
        }
        reloadNanoClonedVoicesLocked()
    }

    suspend fun refreshNanoClonedVoices() = withContext(dispatchers.io) {
        reloadNanoClonedVoicesLocked()
    }

    suspend fun enrollNanoClonedVoice(
        audioFilePath: String,
        name: String,
        gender: String,
    ): Result<ClonedNanoVoiceInfo> = withContext(dispatchers.io) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Vui lòng nhập tên cho giọng nhân bản."))
        }
        val nanoPaths = modelCatalog.resolveTtsModels(
            preferredKind = TtsEngineKind.VIENEU_NANO,
            preferredPackId = TtsVoiceCatalog.PACK_VIENEU_NANO,
        ).getOrElse {
            return@withContext Result.failure(
                IllegalStateException("Chức năng nhân bản giọng chỉ hỗ trợ VieNeu-TTS v3 Nano. Vui lòng tải gói VieNeu Nano trong Kho Model trước.")
            )
        }
        if (nanoPaths.engineKind != TtsEngineKind.VIENEU_NANO) {
            return@withContext Result.failure(
                IllegalStateException("Chức năng nhân bản giọng chỉ hỗ trợ VieNeu-TTS v3 Nano. Vui lòng tải gói VieNeu Nano trong Kho Model trước.")
            )
        }
        val hw = hardwareProbe.probe().getOrNull()
        val result = ttsEngine.enrollNanoClonedVoice(
            NanoVoiceCloneRequest(
                modelDir = nanoPaths.modelDir,
                audioFilePath = audioFilePath,
                voiceName = cleanName,
                gender = gender.ifBlank { "Đa dạng" },
                cloningDir = nanoCloningDir.absolutePath,
                numThreads = hw?.recommendedThreads ?: 4,
                denoise = true,
            )
        )
        result.onSuccess { reloadNanoClonedVoicesLocked() }
        result
    }

    suspend fun renameNanoClonedVoice(
        voiceId: String,
        newName: String,
    ): Result<Unit> = withContext(dispatchers.io) {
        val cleanName = newName.trim()
        if (cleanName.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Tên giọng không được để trống."))
        }
        val ok = VieNeuVoiceStore.renameClonedVoice(nanoCloningDir, voiceId, cleanName)
        if (!ok) {
            return@withContext Result.failure(IllegalStateException("Không tìm thấy giọng nhân bản để đổi tên."))
        }
        reloadNanoClonedVoicesLocked()
        Result.success(Unit)
    }

    suspend fun deleteNanoClonedVoice(
        voiceId: String,
    ): Result<Unit> = withContext(dispatchers.io) {
        val ok = VieNeuVoiceStore.deleteClonedVoice(nanoCloningDir, voiceId)
        if (!ok) {
            return@withContext Result.failure(IllegalStateException("Không tìm thấy giọng nhân bản để xóa."))
        }
        reloadNanoClonedVoicesLocked()
        val deletedKey = "clone:${voiceId.removePrefix("clone:").removePrefix("clone_")}"
        val fallbackPreset = TtsVoiceCatalog.voicesForPack(TtsVoiceCatalog.PACK_VIENEU_NANO)
            .firstOrNull { !it.isCloned }?.voiceKey ?: "Minh Quân"
        state.projects.value.forEach { proj ->
            val defaultMatches = proj.audioConfig.voiceKey == deletedKey
            val speakerMatches = proj.speakerProfiles.any { it.voiceKey == deletedKey }
            if (defaultMatches || speakerMatches) {
                state.mutateProjectLocked(proj.id) { current ->
                    val nextConfig = if (current.audioConfig.voiceKey == deletedKey) {
                        current.audioConfig.copy(voiceKey = fallbackPreset)
                    } else {
                        current.audioConfig
                    }
                    val nextProfiles = current.speakerProfiles.map { profile ->
                        if (profile.voiceKey == deletedKey) {
                            profile.copy(voiceKey = fallbackPreset)
                        } else {
                            profile
                        }
                    }
                    Result.success(
                        current.copy(
                            audioConfig = nextConfig,
                            speakerProfiles = nextProfiles,
                            updatedAtEpochMs = System.currentTimeMillis(),
                        )
                    )
                }
            }
        }
        Result.success(Unit)
    }

    suspend fun updatePronunciationDict(
        entries: List<PronunciationDictEntry>,
    ): Result<List<PronunciationDictEntry>> = withContext(dispatchers.io) {
        runCatching {
            val cleaned = entries.filter { it.source.isNotBlank() && it.replacement.isNotBlank() }
            val file = pronunciationDictFile
            file.parentFile?.mkdirs()
            val encoded = DictionaryJsonCodec.encodePronunciationDict(cleaned)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            _pronunciationDict.value = cleaned
            cleaned
        }
    }

    private fun reloadNanoClonedVoicesLocked() {
        val list = runCatching {
            VieNeuVoiceStore.listClonedVoices(nanoCloningDir).map { rec ->
                ClonedNanoVoiceInfo(
                    id = rec.id,
                    name = rec.name,
                    gender = rec.gender,
                    description = rec.description,
                    createdAtEpochMs = rec.createdAtEpochMs,
                )
            }
        }.getOrDefault(emptyList())
        _nanoClonedVoices.value = list
    }
}
