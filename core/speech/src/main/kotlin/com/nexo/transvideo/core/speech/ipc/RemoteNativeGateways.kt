package com.nexo.transvideo.core.speech.ipc

import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.NanoVoiceCloneRequest
import com.nexo.transvideo.core.speech.NativeLlmTranslationGateway
import com.nexo.transvideo.core.speech.NativeTranslateRequest
import com.nexo.transvideo.core.speech.RecognizedSpeechSegment
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.VadAsrRequest
import com.nexo.transvideo.core.speech.VocalSeparationResult
import com.nexo.transvideo.core.speech.VocalSeparatorGateway
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicLong

private val workerJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

class RemoteHardwareProbeGateway(
    private val client: NativeWorkerClient,
) : HardwareProbeGateway {
    override suspend fun probe(): Result<HardwareCapability> {
        return client.execute(
            command = NativeWorkerProtocol.MSG_PROBE_HARDWARE,
            payloadJson = "{}",
        ).mapCatching { raw ->
            val dto = workerJson.decodeFromString(WorkerHardwareResult.serializer(), raw)
            HardwareCapability(
                totalCores = dto.totalCores,
                bigCores = dto.bigCores,
                recommendedThreads = dto.recommendedThreads,
                gpuSupported = dto.gpuSupported,
                gpuName = dto.gpuName,
                vulkanVersion = dto.vulkanVersion,
            )
        }
    }
}

class RemoteVadAsrEngine(
    private val client: NativeWorkerClient,
) : VadAsrEngine {
    private val activeRequestId = AtomicLong(-1L)

    override suspend fun transcribe(request: VadAsrRequest): Result<List<RecognizedSpeechSegment>> {
        val payload = workerJson.encodeToString(
            WorkerVadAsrPayload.serializer(),
            WorkerVadAsrPayload(
                vadModelPath = request.vadModelPath,
                asrModelPath = request.asrModelPath,
                tokensPath = request.tokensPath,
                modelKind = request.modelKind,
                sourceLanguageCode = request.sourceLanguage.code,
                pcm16MonoPath = request.pcm16MonoPath,
                sampleRate = request.sampleRate,
                numThreads = request.numThreads,
            ),
        )
        return try {
            client.execute(
                command = NativeWorkerProtocol.MSG_RUN_VAD_ASR,
                payloadJson = payload,
                onRequestIdAssigned = { activeRequestId.set(it) },
            ).mapCatching { raw ->
                val dto = workerJson.decodeFromString(WorkerAsrSegmentsResult.serializer(), raw)
                dto.segments.map { RecognizedSpeechSegment(it.startMs, it.endMs, it.text, it.tokens, it.timestampsSec) }
            }
        } finally {
            activeRequestId.set(-1L)
        }
    }

    override fun cancel() {
        val id = activeRequestId.get()
        if (id > 0L) client.cancel(id)
    }
}

class RemoteLlmTranslationGateway(
    private val client: NativeWorkerClient,
) : NativeLlmTranslationGateway {
    private val activeRequestId = AtomicLong(-1L)

    override suspend fun translateBatch(request: NativeTranslateRequest): Result<List<String>> {
        if (request.sourceTexts.isEmpty()) return Result.success(emptyList())
        val payload = workerJson.encodeToString(
            WorkerTranslatePayload.serializer(),
            WorkerTranslatePayload(
                modelPath = request.modelPath,
                sourceLanguageCode = request.sourceLanguage.code,
                targetLanguageName = request.targetLanguageName,
                sourceTexts = request.sourceTexts,
                numThreads = request.numThreads,
                useGpu = request.useGpu,
            ),
        )
        return try {
            client.execute(
                command = NativeWorkerProtocol.MSG_TRANSLATE_BATCH,
                payloadJson = payload,
                onRequestIdAssigned = { activeRequestId.set(it) },
            ).mapCatching { raw ->
                workerJson.decodeFromString(WorkerTranslateResult.serializer(), raw).translations
            }
        } finally {
            activeRequestId.set(-1L)
        }
    }

    override fun cancel() {
        val id = activeRequestId.get()
        if (id > 0L) client.cancel(id)
    }
}

class RemoteTtsEngine(
    private val client: NativeWorkerClient,
) : TtsEngine {
    private val activeRequestId = AtomicLong(-1L)

    private fun TtsSynthesizeRequest.toWorkerPayload(): WorkerTtsPayload {
        val p = modelPaths
        return WorkerTtsPayload(
            engineKindName = p.engineKind.name,
            modelDir = p.modelDir,
            modelFile = p.modelFile,
            tokensFile = p.tokensFile,
            lexiconFile = p.lexiconFile,
            voicesFile = p.voicesFile,
            espeakDataDir = p.espeakDataDir,
            codecFile = p.codecFile,
            text = text,
            outputWavPath = outputWavPath,
            speed = speed,
            noiseScale = noiseScale,
            noiseScaleW = noiseScaleW,
            pitchSemitones = pitchSemitones,
            temperature = temperature,
            topK = topK,
            topP = topP,
            repetitionPenalty = repetitionPenalty,
            useRefCodes = useRefCodes,
            nanoSteps = nanoSteps,
            nanoCfg = nanoCfg,
            nanoSway = nanoSway,
            speakerId = speakerId,
            voiceKey = voiceKey,
            referenceAudioPath = referenceAudioPath,
            cloningDir = cloningDir,
            numThreads = numThreads,
            useGpu = useGpu,
            allowSpinning = allowSpinning,
            avoidPrimeCore = avoidPrimeCore,
        )
    }

    override suspend fun synthesizeToWave(request: TtsSynthesizeRequest): Result<TtsSynthesisResult> {
        val payload = workerJson.encodeToString(
            WorkerTtsPayload.serializer(),
            request.toWorkerPayload(),
        )
        return try {
            client.execute(
                command = NativeWorkerProtocol.MSG_TTS_SYNTHESIZE,
                payloadJson = payload,
                onRequestIdAssigned = { activeRequestId.set(it) },
            ).mapCatching { raw ->
                val dto = workerJson.decodeFromString(WorkerTtsResult.serializer(), raw)
                TtsSynthesisResult(
                    wavPath = dto.wavPath,
                    sampleRate = dto.sampleRate,
                    durationMs = dto.durationMs,
                    activeBackend = dto.activeBackend,
                )
            }
        } finally {
            activeRequestId.set(-1L)
        }
    }

    override suspend fun synthesizeBatchToWaves(
        requests: List<TtsSynthesizeRequest>,
        onItemDone: ((index: Int, total: Int, result: TtsSynthesisResult) -> Unit)?,
    ): Result<List<TtsSynthesisResult>> {
        if (requests.isEmpty()) return Result.success(emptyList())
        val payload = workerJson.encodeToString(
            WorkerTtsBatchPayload.serializer(),
            WorkerTtsBatchPayload(items = requests.map { it.toWorkerPayload() }),
        )
        return try {
            client.execute(
                command = NativeWorkerProtocol.MSG_TTS_SYNTHESIZE_BATCH,
                payloadJson = payload,
                onRequestIdAssigned = { activeRequestId.set(it) },
            ).mapCatching { raw ->
                val dto = workerJson.decodeFromString(WorkerTtsBatchResult.serializer(), raw)
                dto.results.mapIndexed { idx, r ->
                    val res = TtsSynthesisResult(
                        wavPath = r.wavPath,
                        sampleRate = r.sampleRate,
                        durationMs = r.durationMs,
                        activeBackend = r.activeBackend,
                    )
                    onItemDone?.invoke(idx, dto.results.size, res)
                    res
                }
            }
        } finally {
            activeRequestId.set(-1L)
        }
    }

    override suspend fun enrollNanoClonedVoice(request: NanoVoiceCloneRequest): Result<ClonedNanoVoiceInfo> {
        val payload = workerJson.encodeToString(
            WorkerEnrollNanoVoicePayload.serializer(),
            WorkerEnrollNanoVoicePayload(
                modelDir = request.modelDir,
                audioFilePath = request.audioFilePath,
                voiceName = request.voiceName,
                gender = request.gender,
                cloningDir = request.cloningDir,
                numThreads = request.numThreads,
                denoise = request.denoise,
            ),
        )
        return try {
            client.execute(
                command = NativeWorkerProtocol.MSG_ENROLL_NANO_VOICE,
                payloadJson = payload,
                onRequestIdAssigned = { activeRequestId.set(it) },
            ).mapCatching { raw ->
                val dto = workerJson.decodeFromString(WorkerEnrollNanoVoiceResult.serializer(), raw)
                ClonedNanoVoiceInfo(
                    id = dto.id,
                    name = dto.name,
                    gender = dto.gender,
                    description = dto.description,
                    createdAtEpochMs = dto.createdAtEpochMs,
                )
            }
        } finally {
            activeRequestId.set(-1L)
        }
    }

    override fun cancel() {
        val id = activeRequestId.get()
        if (id > 0L) client.cancel(id)
    }

    override fun release() {
        client.releaseTtsModel()
    }
}

class RemoteVocalSeparatorGateway(
    private val client: NativeWorkerClient,
) : VocalSeparatorGateway {
    private val activeRequestId = AtomicLong(-1L)

    override suspend fun separateStems(
        modelPath: String,
        inputWavPath: String,
        outputDir: String,
        numThreads: Int,
    ): Result<VocalSeparationResult> {
        val payload = workerJson.encodeToString(
            WorkerSeparateStemsPayload.serializer(),
            WorkerSeparateStemsPayload(
                modelPath = modelPath,
                inputWavPath = inputWavPath,
                outputDir = outputDir,
                numThreads = numThreads,
            ),
        )
        return try {
            client.execute(
                command = NativeWorkerProtocol.MSG_SEPARATE_STEMS,
                payloadJson = payload,
                onRequestIdAssigned = { activeRequestId.set(it) },
            ).mapCatching { raw ->
                val dto = workerJson.decodeFromString(WorkerSeparateStemsResult.serializer(), raw)
                VocalSeparationResult(
                    vocalsWavPath = dto.vocalsWavPath,
                    accompanimentWavPath = dto.accompanimentWavPath,
                    backendLabel = dto.backendLabel,
                )
            }
        } finally {
            activeRequestId.set(-1L)
        }
    }

    override fun cancel() {
        val id = activeRequestId.get()
        if (id > 0L) client.cancel(id)
    }
}
