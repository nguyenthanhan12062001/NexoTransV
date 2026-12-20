package com.nexo.transvideo.feature.dubbing.impl.repository

import android.content.Context
import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.VietnameseTtsNormalizer
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VoiceTuningParams
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale

internal class DubbingTtsPreviewManager(
    private val context: Context,
    private val ttsEngine: TtsEngine,
    private val hardwareProbe: HardwareProbeGateway,
    private val modelCatalog: ModelCatalogRepository,
    private val dispatchers: DispatcherProvider,
    private val state: DubbingStateCoordinator,
    private val voiceDict: DubbingVoiceDictManager,
) {
    suspend fun previewSegmentTts(projectId: String, segmentId: String): Result<String> =
        withContext(dispatchers.io) {
            val proj = state.findProject(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy dự án."))
            val seg = proj.segments.firstOrNull { it.id == segmentId }
                ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy đoạn thoại."))
            if (seg.translatedText.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Nội dung tiếng Việt đang trống."))
            }
            val effectiveProfile = proj.speakerProfiles
                .firstOrNull { it.speakerLabel == seg.speakerLabel }
                ?.takeIf { it.hasExplicitVoiceOverride() }
            val effectiveEngineKind = effectiveProfile?.ttsEngineKind ?: proj.audioConfig.ttsEngineKind
            val effectivePackId = effectiveProfile?.ttsPackId?.takeIf { it.isNotBlank() } ?: proj.audioConfig.ttsPackId
            val effectiveSpeakerId = effectiveProfile?.speakerId ?: proj.audioConfig.speakerId
            val effectiveVoiceKey = (effectiveProfile?.voiceKey?.takeIf { it.isNotBlank() } ?: proj.audioConfig.voiceKey).orEmpty()
            val effectiveReferenceAudio = effectiveProfile?.referenceAudioPath.orEmpty()
            val nextStart = proj.segments.firstOrNull { it.index > seg.index && !it.isMuted && it.translatedText.isNotBlank() }?.startMs
            val prelimEval = AnchorTimeAligner.evaluateSegment(
                segment = seg,
                nextActiveSegmentStartMs = nextStart,
                maxSpeedCap = proj.audioConfig.maxSpeedCap,
                totalVideoDurationMs = proj.durationMs,
            )
            val previewSpeed = if (effectiveEngineKind == TtsEngineKind.PIPER) {
                (seg.speedOverride ?: prelimEval.recommendedSpeed).coerceIn(0.5f, maxOf(proj.audioConfig.maxSpeedCap, 2.0f))
            } else {
                (seg.speedOverride ?: proj.audioConfig.voiceTuning.speed).coerceIn(0.5f, 2.0f)
            }
            val dictRules = voiceDict.pronunciationDict.value
            val normalizedText = prepareTextForTts(seg.translatedText, effectiveEngineKind, dictRules)
            synthesizeCachedPreview(
                engineKind = effectiveEngineKind,
                packId = effectivePackId,
                speakerId = effectiveSpeakerId,
                voiceKey = effectiveVoiceKey,
                referenceAudioPath = effectiveReferenceAudio,
                text = normalizedText,
                speed = previewSpeed,
                audioConfig = proj.audioConfig,
                dictRules = dictRules,
            )
        }

    suspend fun previewVoiceTts(
        packId: String?,
        engineKind: TtsEngineKind,
        speakerId: Int,
        voiceKey: String,
        sampleText: String,
        audioConfig: DubbingAudioConfig,
    ): Result<String> = withContext(dispatchers.io) {
        val cleanText = sampleText.trim()
        if (cleanText.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Nội dung nghe thử trống."))
        }
        val dictRules = voiceDict.pronunciationDict.value
        val normalizedText = prepareTextForTts(cleanText, engineKind, dictRules)
        synthesizeCachedPreview(
            engineKind = engineKind,
            packId = packId,
            speakerId = speakerId,
            voiceKey = voiceKey,
            referenceAudioPath = "",
            text = normalizedText,
            speed = audioConfig.voiceTuning.speed.coerceIn(0.5f, 2.0f),
            audioConfig = audioConfig,
            dictRules = dictRules,
        )
    }

    suspend fun previewPronunciationTts(
        sourceText: String,
        replacementText: String,
        audioConfig: DubbingAudioConfig,
    ): Result<String> = withContext(dispatchers.io) {
        val target = replacementText.trim().ifBlank { sourceText.trim() }
        if (target.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Nội dung cách đọc trống."))
        }
        val normalizedText = prepareTextForTts(target, audioConfig.ttsEngineKind, emptyList())
        synthesizeCachedPreview(
            engineKind = audioConfig.ttsEngineKind,
            packId = audioConfig.ttsPackId,
            speakerId = audioConfig.speakerId,
            voiceKey = audioConfig.voiceKey.orEmpty(),
            referenceAudioPath = "",
            text = normalizedText,
            speed = audioConfig.voiceTuning.speed.coerceIn(0.5f, 2.0f),
            audioConfig = audioConfig,
            dictRules = emptyList(),
        )
    }

    private suspend fun synthesizeCachedPreview(
        engineKind: TtsEngineKind,
        packId: String?,
        speakerId: Int,
        voiceKey: String,
        referenceAudioPath: String,
        text: String,
        speed: Float,
        audioConfig: DubbingAudioConfig,
        dictRules: List<PronunciationDictEntry>,
    ): Result<String> {
        val tuning = audioConfig.voiceTuning
        val dictHash = hashPronunciationDict(dictRules)
        val cacheKey = buildTtsCacheKey(
            text = text,
            speakerId = speakerId,
            engineKind = engineKind,
            nativeSpeed = speed,
            referenceAudioPath = referenceAudioPath,
            packId = packId.orEmpty(),
            voiceKey = voiceKey,
            dictHash = dictHash,
            tuning = tuning,
        )
        val cacheDir = File(context.cacheDir, "tts_preview_cache").apply { mkdirs() }
        val cachedWav = File(cacheDir, "preview_${cacheKey}.wav")
        if (cachedWav.exists() && cachedWav.length() > 44L) {
            return Result.success(cachedWav.absolutePath)
        }
        val ttsPaths = modelCatalog.resolveTtsModels(engineKind, packId).getOrElse {
            return Result.failure(it)
        }
        val hw = hardwareProbe.probe().getOrNull()
        val tmpWav = File(cacheDir, "preview_${cacheKey}.tmp.wav")
        val res = ttsEngine.synthesizeToWave(
            TtsSynthesizeRequest(
                modelPaths = ttsPaths,
                text = text,
                outputWavPath = tmpWav.absolutePath,
                speed = speed,
                noiseScale = tuning.noiseScale,
                noiseScaleW = tuning.noiseScaleW,
                pitchSemitones = tuning.pitchSemitones,
                temperature = tuning.temperature,
                topK = tuning.topK,
                topP = tuning.topP,
                repetitionPenalty = tuning.repetitionPenalty,
                useRefCodes = tuning.useRefCodes,
                nanoSteps = tuning.nanoSteps,
                nanoCfg = tuning.nanoCfg,
                nanoSway = tuning.nanoSway,
                speakerId = speakerId,
                voiceKey = voiceKey,
                referenceAudioPath = referenceAudioPath,
                cloningDir = voiceDict.nanoCloningDir.absolutePath,
                numThreads = hw?.recommendedThreads ?: 4,
                useGpu = (hw?.gpuSupported == true) && audioConfig.useGpuIfAvailable,
            )
        )
        return res.map { result ->
            val produced = File(result.wavPath)
            if (produced.absolutePath != cachedWav.absolutePath && produced.exists() && produced.length() > 44L) {
                if (cachedWav.exists()) cachedWav.delete()
                if (!produced.renameTo(cachedWav)) {
                    produced.copyTo(cachedWav, overwrite = true)
                    produced.delete()
                }
                cachedWav.absolutePath
            } else {
                result.wavPath
            }
        }
    }

    companion object {
        fun prepareTextForTts(
            rawText: String,
            engineKind: TtsEngineKind,
            dictRules: List<PronunciationDictEntry>,
        ): String {
            val clean = rawText.trim()
            if (clean.isEmpty()) return ""
            val prepared = if (engineKind == TtsEngineKind.VIENEU_TURBO || engineKind == TtsEngineKind.VIENEU_NANO) {
                VietnameseTtsNormalizer.applyPronunciationRulesOnly(clean, dictRules)
            } else {
                VietnameseTtsNormalizer.normalize(clean, dictRules)
            }
            return prepared.ifBlank { clean }
        }

        fun hashPronunciationDict(dictRules: List<PronunciationDictEntry>): String =
            if (dictRules.isEmpty()) {
                "nodict"
            } else {
                dictRules.joinToString(";") { "${it.source}:${it.replacement}:${it.caseSensitive}" }
                    .hashCode()
                    .toString(16)
            }

        fun buildTtsCacheKey(
            text: String,
            speakerId: Int,
            engineKind: TtsEngineKind,
            nativeSpeed: Float,
            referenceAudioPath: String = "",
            packId: String = "",
            voiceKey: String = "",
            dictHash: String = "nodict",
            tuning: VoiceTuningParams = VoiceTuningParams(),
        ): String {
            val roundedSpeed = String.format(Locale.US, "%.2f", nativeSpeed)
            val roundedPitch = String.format(Locale.US, "%.2f", tuning.pitchSemitones)
            val roundedNoise = String.format(Locale.US, "%.3f:%.3f", tuning.noiseScale, tuning.noiseScaleW)
            val roundedVieNeu = String.format(
                Locale.US,
                "%.2f:%d:%.2f:%.2f:%b|%d:%.1f:%.2f",
                tuning.temperature,
                tuning.topK,
                tuning.topP,
                tuning.repetitionPenalty,
                tuning.useRefCodes,
                tuning.nanoSteps,
                tuning.nanoCfg,
                tuning.nanoSway,
            )
            val raw = "${engineKind.name}|$packId|$speakerId|$voiceKey|$roundedSpeed|$roundedPitch|$roundedNoise|$roundedVieNeu|$dictHash|${referenceAudioPath.trim()}|${text.trim()}"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.take(10).joinToString("") { "%02x".format(it) }
        }
    }
}
