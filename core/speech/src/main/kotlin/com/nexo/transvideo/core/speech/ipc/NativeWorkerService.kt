package com.nexo.transvideo.core.speech.ipc

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.net.Uri
import android.os.Messenger
import android.util.Log
import com.nexo.transvideo.core.common.DefaultDispatcherProvider
import com.nexo.transvideo.core.media.AndroidMediaProcessor
import com.nexo.transvideo.core.media.edit.EditPlan
import com.nexo.transvideo.core.media.edit.NativeVideoEditEngine
import com.nexo.transvideo.core.media.edit.VideoEditException
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.NanoVoiceCloneRequest
import com.nexo.transvideo.core.speech.NativeHardwareProbeGateway
import com.nexo.transvideo.core.speech.NativeLlmTranslationGatewayImpl
import com.nexo.transvideo.core.speech.NativeTranslateRequest
import com.nexo.transvideo.core.speech.NativeTtsEngine
import com.nexo.transvideo.core.speech.NativeVadAsrEngine
import com.nexo.transvideo.core.speech.SpleeterOnnxEngine
import com.nexo.transvideo.core.speech.ThermalExecutionMonitor
import com.nexo.transvideo.core.speech.TtsModelPaths
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.core.speech.VadAsrRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Isolated worker service hosted in android:process=":native".
 * Runs all JNI/native AI inference (hardware probe, Silero VAD + Sherpa ASR, llama.cpp LLM, TTS)
 * so native exit(), std::terminate, or OOM never kills the UI process.
 */
class NativeWorkerService : Service() {

    private val tag = "NativeWorkerService"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val dispatchers = DefaultDispatcherProvider()
    private val workerScope = CoroutineScope(SupervisorJob() + dispatchers.io)

    private val hardwareProbe by lazy { NativeHardwareProbeGateway(dispatchers) }
    private val vadAsrEngine by lazy { NativeVadAsrEngine(dispatchers) }
    private val llmGateway by lazy { NativeLlmTranslationGatewayImpl(dispatchers) }
    private val ttsEngine by lazy { NativeTtsEngine(dispatchers, applicationContext) }
    private val vocalSeparator by lazy { SpleeterOnnxEngine() }
    private val mediaProcessor by lazy { AndroidMediaProcessor(applicationContext, dispatchers) }
    private val videoEditEngine by lazy {
        NativeVideoEditEngine(
            dispatchers = dispatchers,
            fdProvider = { uriStr ->
                runCatching {
                    contentResolver.openFileDescriptor(Uri.parse(uriStr), "r")?.detachFd()
                }.getOrNull()
            },
            audioOverrideMuxer = { videoOnlyMp4Path, wavPath, outMp4Path, onMuxProgress ->
                mediaProcessor.remuxVideoWithAudio(
                    videoUriString = Uri.fromFile(File(videoOnlyMp4Path)).toString(),
                    mixedAudioWavPath = wavPath,
                    outputMp4Path = outMp4Path,
                    onProgress = onMuxProgress,
                )
            },
        )
    }

    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<Long>()

    private val incomingHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val data = msg.data ?: Bundle.EMPTY
            val requestId = data.getLong(NativeWorkerProtocol.KEY_REQUEST_ID, -1L)
            val replyTo = msg.replyTo
            val payloadJson = data.getString(NativeWorkerProtocol.KEY_PAYLOAD_JSON).orEmpty()

            when (msg.what) {
                NativeWorkerProtocol.MSG_PROBE_HARDWARE -> {
                    dispatchRequest(requestId, replyTo) {
                        val cap = hardwareProbe.probe().getOrThrow()
                        json.encodeToString(
                            WorkerHardwareResult.serializer(),
                            WorkerHardwareResult(
                                totalCores = cap.totalCores,
                                bigCores = cap.bigCores,
                                recommendedThreads = cap.recommendedThreads,
                                gpuSupported = cap.gpuSupported,
                                gpuName = cap.gpuName,
                                vulkanVersion = cap.vulkanVersion,
                            ),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_RUN_VAD_ASR -> {
                    dispatchRequest(requestId, replyTo) {
                        val payload = json.decodeFromString(WorkerVadAsrPayload.serializer(), payloadJson)
                        sendProgress(replyTo, requestId, 0.1f, "Đang chạy Silero VAD & ASR trong tiến trình riêng...")
                        val lang = SourceLanguage.entries.firstOrNull { it.code == payload.sourceLanguageCode }
                            ?: SourceLanguage.CHINESE
                        val segments = vadAsrEngine.transcribe(
                            VadAsrRequest(
                                vadModelPath = payload.vadModelPath,
                                asrModelPath = payload.asrModelPath,
                                tokensPath = payload.tokensPath,
                                modelKind = payload.modelKind,
                                sourceLanguage = lang,
                                pcm16MonoPath = payload.pcm16MonoPath,
                                sampleRate = payload.sampleRate,
                                numThreads = payload.numThreads,
                            )
                        ).getOrThrow()
                        json.encodeToString(
                            WorkerAsrSegmentsResult.serializer(),
                            WorkerAsrSegmentsResult(
                                segments = segments.map {
                                    WorkerAsrSegmentDto(it.startMs, it.endMs, it.text, it.tokens, it.timestampsSec)
                                }
                            ),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_TRANSLATE_BATCH -> {
                    dispatchRequest(requestId, replyTo) {
                        val payload = json.decodeFromString(WorkerTranslatePayload.serializer(), payloadJson)
                        sendProgress(replyTo, requestId, 0.1f, "Đang dịch offline trong tiến trình riêng...")
                        val lang = SourceLanguage.entries.firstOrNull { it.code == payload.sourceLanguageCode }
                            ?: SourceLanguage.CHINESE
                        val translations = llmGateway.translateBatch(
                            NativeTranslateRequest(
                                modelPath = payload.modelPath,
                                sourceLanguage = lang,
                                targetLanguageName = payload.targetLanguageName,
                                sourceTexts = payload.sourceTexts,
                                numThreads = payload.numThreads,
                                useGpu = payload.useGpu,
                            )
                        ).getOrThrow()
                        json.encodeToString(
                            WorkerTranslateResult.serializer(),
                            WorkerTranslateResult(translations = translations),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_TTS_SYNTHESIZE -> {
                    dispatchRequest(requestId, replyTo) {
                        val payload = json.decodeFromString(WorkerTtsPayload.serializer(), payloadJson)
                        val thermalStatus = ThermalExecutionMonitor.currentThermalStatus(this@NativeWorkerService)
                        val thermalPolicy = ThermalExecutionMonitor.computeAdaptivePolicy(
                            thermalStatus = thermalStatus,
                            baseThreads = payload.numThreads,
                        )
                        if (thermalPolicy.cooldownMs > 0L) {
                            sendProgress(
                                replyTo,
                                requestId,
                                0.05f,
                                "Máy đang ${thermalPolicy.label.lowercase()}, hạ tải (${thermalPolicy.threads} luồng)...",
                            )
                            delay(thermalPolicy.cooldownMs)
                        } else {
                            sendProgress(replyTo, requestId, 0.1f, "Đang tổng hợp giọng nói trong tiến trình riêng...")
                        }
                        val kind = TtsEngineKind.entries.firstOrNull { it.name == payload.engineKindName }
                            ?: TtsEngineKind.PIPER
                        val result = ttsEngine.synthesizeToWave(
                            toTtsRequest(payload, thermalPolicy)
                        ).getOrThrow()
                        json.encodeToString(
                            WorkerTtsResult.serializer(),
                            WorkerTtsResult(
                                wavPath = result.wavPath,
                                sampleRate = result.sampleRate,
                                durationMs = result.durationMs,
                                activeBackend = result.activeBackend,
                            ),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_TTS_SYNTHESIZE_BATCH -> {
                    dispatchRequest(requestId, replyTo) {
                        val batch = json.decodeFromString(WorkerTtsBatchPayload.serializer(), payloadJson)
                        if (batch.items.isEmpty()) {
                            return@dispatchRequest json.encodeToString(
                                WorkerTtsBatchResult.serializer(),
                                WorkerTtsBatchResult(emptyList()),
                            )
                        }
                        val thermalStatus = ThermalExecutionMonitor.currentThermalStatus(this@NativeWorkerService)
                        val thermalPolicy = ThermalExecutionMonitor.computeAdaptivePolicy(
                            thermalStatus = thermalStatus,
                            baseThreads = batch.items.first().numThreads,
                        )
                        if (thermalPolicy.cooldownMs > 0L) {
                            sendProgress(
                                replyTo,
                                requestId,
                                0.05f,
                                "Máy đang ${thermalPolicy.label.lowercase()}, hạ tải batch (${thermalPolicy.threads} luồng)...",
                            )
                            delay(thermalPolicy.cooldownMs)
                        } else {
                            sendProgress(replyTo, requestId, 0.05f, "Đang tổng hợp batch ${batch.items.size} câu...")
                        }
                        val requests = batch.items.map { item -> toTtsRequest(item, thermalPolicy) }
                        val results = ttsEngine.synthesizeBatchToWaves(requests) { idx, total, _ ->
                            val frac = ((idx + 1).toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f)
                            sendProgress(replyTo, requestId, frac, "Đã tổng hợp ${idx + 1}/$total câu...")
                        }.getOrThrow()
                        json.encodeToString(
                            WorkerTtsBatchResult.serializer(),
                            WorkerTtsBatchResult(
                                results = results.map { r ->
                                    WorkerTtsResult(
                                        wavPath = r.wavPath,
                                        sampleRate = r.sampleRate,
                                        durationMs = r.durationMs,
                                        activeBackend = r.activeBackend,
                                    )
                                },
                            ),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_ENROLL_NANO_VOICE -> {
                    dispatchRequest(requestId, replyTo) {
                        val payload = json.decodeFromString(WorkerEnrollNanoVoicePayload.serializer(), payloadJson)
                        sendProgress(replyTo, requestId, 0.2f, "Đang trích xuất đặc trưng giọng VieNeu Nano...")
                        val info = ttsEngine.enrollNanoClonedVoice(
                            NanoVoiceCloneRequest(
                                modelDir = payload.modelDir,
                                audioFilePath = payload.audioFilePath,
                                voiceName = payload.voiceName,
                                gender = payload.gender,
                                cloningDir = payload.cloningDir,
                                numThreads = payload.numThreads,
                                denoise = payload.denoise,
                            )
                        ).getOrThrow()
                        json.encodeToString(
                            WorkerEnrollNanoVoiceResult.serializer(),
                            WorkerEnrollNanoVoiceResult(
                                id = info.id,
                                name = info.name,
                                gender = info.gender,
                                description = info.description,
                                createdAtEpochMs = info.createdAtEpochMs,
                            ),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_SEPARATE_STEMS -> {
                    dispatchRequest(requestId, replyTo) {
                        val payload = json.decodeFromString(WorkerSeparateStemsPayload.serializer(), payloadJson)
                        sendProgress(replyTo, requestId, 0.1f, "Đang tách giọng & nhạc nền bằng Direct-ORT Spleeter...")
                        val res = vocalSeparator.separateStems(
                            modelPath = payload.modelPath,
                            inputWavPath = payload.inputWavPath,
                            outputDir = payload.outputDir,
                            numThreads = payload.numThreads,
                        ).getOrThrow()
                        json.encodeToString(
                            WorkerSeparateStemsResult.serializer(),
                            WorkerSeparateStemsResult(
                                vocalsWavPath = res.vocalsWavPath,
                                accompanimentWavPath = res.accompanimentWavPath,
                                backendLabel = res.backendLabel,
                            ),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_EDIT_RENDER_AUDIO -> {
                    dispatchRequest(requestId, replyTo) {
                        val payload = json.decodeFromString(WorkerEditPlanPayload.serializer(), payloadJson)
                        val plan = json.decodeFromString(EditPlan.serializer(), payload.planJson)
                        val res = videoEditEngine.renderAudio(plan) { frac, stage ->
                            sendProgress(replyTo, requestId, frac, stage)
                        }.getOrElse { throw encodeEditError(it) }
                        json.encodeToString(
                            WorkerEditAudioResult.serializer(),
                            WorkerEditAudioResult(
                                outputWavPath = res.outputWavPath,
                                durationMs = res.durationMs,
                                sampleRate = res.sampleRate,
                                channels = res.channels,
                                backendLabel = res.backendLabel,
                            ),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_EDIT_RENDER_VIDEO -> {
                    dispatchRequest(requestId, replyTo) {
                        val payload = json.decodeFromString(WorkerEditPlanPayload.serializer(), payloadJson)
                        val plan = json.decodeFromString(EditPlan.serializer(), payload.planJson)
                        val res = videoEditEngine.renderVideo(plan) { frac, stage ->
                            sendProgress(replyTo, requestId, frac, stage)
                        }.getOrElse { throw encodeEditError(it) }
                        json.encodeToString(
                            WorkerEditVideoResult.serializer(),
                            WorkerEditVideoResult(
                                outputMp4Path = res.outputMp4Path,
                                durationMs = res.durationMs,
                                backendLabel = res.backendLabel,
                            ),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_EDIT_MIX_DUB -> {
                    dispatchRequest(requestId, replyTo) {
                        val payload = json.decodeFromString(WorkerEditPlanPayload.serializer(), payloadJson)
                        val plan = json.decodeFromString(EditPlan.serializer(), payload.planJson)
                        val res = videoEditEngine.mixDub(plan, payload.outputPath) { frac, stage ->
                            sendProgress(replyTo, requestId, frac, stage)
                        }.getOrElse { throw encodeEditError(it) }
                        json.encodeToString(
                            WorkerEditAudioResult.serializer(),
                            WorkerEditAudioResult(
                                outputWavPath = res.outputWavPath,
                                durationMs = res.durationMs,
                                sampleRate = res.sampleRate,
                                channels = res.channels,
                                backendLabel = res.backendLabel,
                            ),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_EDIT_THUMB_STRIP -> {
                    dispatchRequest(requestId, replyTo) {
                        val payload = json.decodeFromString(WorkerEditThumbStripPayload.serializer(), payloadJson)
                        val res = videoEditEngine.extractThumbStrip(
                            sourceId = payload.sourceId,
                            uriString = payload.uriString,
                            timesUs = payload.timesUs.toLongArray(),
                            maxWidthPx = payload.maxWidthPx,
                            outDir = payload.outDir,
                        ).getOrElse { throw encodeEditError(it) }
                        json.encodeToString(
                            WorkerEditThumbStripResult.serializer(),
                            WorkerEditThumbStripResult(
                                outputDir = res.outputDir,
                                framePaths = res.framePaths,
                            ),
                        )
                    }
                }

                NativeWorkerProtocol.MSG_TTS_RELEASE -> {
                    workerScope.launch {
                        runCatching { ttsEngine.release() }
                        runCatching { vocalSeparator.release() }
                    }
                }

                NativeWorkerProtocol.MSG_CANCEL -> {
                    cancelRequest(requestId)
                }

                else -> {
                    Log.w(tag, "Unknown IPC message: ${msg.what}")
                }
            }
        }
    }

    private val incomingMessenger = Messenger(incomingHandler)

    override fun onBind(intent: Intent?): IBinder = incomingMessenger.binder

    override fun onDestroy() {
        cancelAll()
        runCatching { ttsEngine.release() }
        runCatching { vocalSeparator.release() }
        workerScope.cancel()
        super.onDestroy()
    }

    private fun dispatchRequest(
        requestId: Long,
        replyTo: Messenger?,
        block: suspend () -> String,
    ) {
        if (requestId <= 0L) {
            sendError(replyTo, requestId, "Yêu cầu IPC không hợp lệ.", isCancelled = false)
            return
        }
        cancelledIds.remove(requestId)
        val job = workerScope.launch {
            try {
                val resultJson = block()
                if (cancelledIds.contains(requestId)) {
                    sendError(replyTo, requestId, "Đã hủy tác vụ native.", isCancelled = true)
                } else {
                    sendResult(replyTo, requestId, resultJson)
                }
            } catch (_: CancellationException) {
                sendError(replyTo, requestId, "Đã hủy tác vụ native.", isCancelled = true)
            } catch (t: Throwable) {
                val isCancel = cancelledIds.contains(requestId)
                val msg = t.message?.takeIf { it.isNotBlank() }
                    ?: if (isCancel) "Đã hủy tác vụ native." else "Lỗi native worker."
                sendError(replyTo, requestId, msg, isCancelled = isCancel)
            } finally {
                activeJobs.remove(requestId)
                cancelledIds.remove(requestId)
            }
        }
        activeJobs[requestId] = job
    }

    private fun cancelRequest(requestId: Long) {
        if (requestId <= 0L) {
            cancelAll()
            return
        }
        cancelledIds.add(requestId)
        activeJobs[requestId]?.cancel()
        runCatching { vadAsrEngine.cancel() }
        runCatching { llmGateway.cancel() }
        runCatching { ttsEngine.cancel() }
        runCatching { vocalSeparator.cancel() }
        runCatching { videoEditEngine.cancel() }
        runCatching { mediaProcessor.cancel() }
    }

    private fun cancelAll() {
        activeJobs.keys.forEach { cancelledIds.add(it) }
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        runCatching { vadAsrEngine.cancel() }
        runCatching { llmGateway.cancel() }
        runCatching { ttsEngine.cancel() }
        runCatching { vocalSeparator.cancel() }
        runCatching { videoEditEngine.cancel() }
        runCatching { mediaProcessor.cancel() }
    }

    private fun toTtsRequest(
        payload: WorkerTtsPayload,
        thermalPolicy: com.nexo.transvideo.core.speech.ThermalExecutionPolicy,
    ): TtsSynthesizeRequest {
        val kind = TtsEngineKind.entries.firstOrNull { it.name == payload.engineKindName }
            ?: TtsEngineKind.PIPER
        return TtsSynthesizeRequest(
            modelPaths = TtsModelPaths(
                engineKind = kind,
                modelDir = payload.modelDir,
                modelFile = payload.modelFile,
                tokensFile = payload.tokensFile,
                lexiconFile = payload.lexiconFile,
                voicesFile = payload.voicesFile,
                espeakDataDir = payload.espeakDataDir,
                codecFile = payload.codecFile,
            ),
            text = payload.text,
            outputWavPath = payload.outputWavPath,
            speed = payload.speed,
            noiseScale = payload.noiseScale,
            noiseScaleW = payload.noiseScaleW,
            pitchSemitones = payload.pitchSemitones,
            temperature = payload.temperature,
            topK = payload.topK,
            topP = payload.topP,
            repetitionPenalty = payload.repetitionPenalty,
            useRefCodes = payload.useRefCodes,
            nanoSteps = payload.nanoSteps,
            nanoCfg = payload.nanoCfg,
            nanoSway = payload.nanoSway,
            speakerId = payload.speakerId,
            voiceKey = payload.voiceKey,
            referenceAudioPath = payload.referenceAudioPath,
            cloningDir = payload.cloningDir,
            numThreads = thermalPolicy.threads,
            useGpu = payload.useGpu,
            allowSpinning = thermalPolicy.allowSpinning,
            avoidPrimeCore = thermalPolicy.avoidPrimeCore,
        )
    }

    private fun encodeEditError(err: Throwable): Throwable =
        if (err is VideoEditException) {
            IllegalStateException("${err.status.name}:${err.message}", err)
        } else {
            err
        }

    private fun sendProgress(replyTo: Messenger?, requestId: Long, fraction: Float, message: String) {
        if (replyTo == null) return
        val msg = Message.obtain(null, NativeWorkerProtocol.MSG_PROGRESS).apply {
            data = Bundle().apply {
                putLong(NativeWorkerProtocol.KEY_REQUEST_ID, requestId)
                putFloat(NativeWorkerProtocol.KEY_PROGRESS_FRACTION, fraction)
                putString(NativeWorkerProtocol.KEY_PROGRESS_MESSAGE, message)
            }
        }
        safeSend(replyTo, msg)
    }

    private fun sendResult(replyTo: Messenger?, requestId: Long, payloadJson: String) {
        if (replyTo == null) return
        val msg = Message.obtain(null, NativeWorkerProtocol.MSG_RESULT).apply {
            data = Bundle().apply {
                putLong(NativeWorkerProtocol.KEY_REQUEST_ID, requestId)
                putString(NativeWorkerProtocol.KEY_PAYLOAD_JSON, payloadJson)
            }
        }
        safeSend(replyTo, msg)
    }

    private fun sendError(replyTo: Messenger?, requestId: Long, errorMessage: String, isCancelled: Boolean) {
        if (replyTo == null) return
        val msg = Message.obtain(null, NativeWorkerProtocol.MSG_ERROR).apply {
            data = Bundle().apply {
                putLong(NativeWorkerProtocol.KEY_REQUEST_ID, requestId)
                putString(NativeWorkerProtocol.KEY_ERROR_MESSAGE, errorMessage)
                putBoolean(NativeWorkerProtocol.KEY_IS_CANCELLED, isCancelled)
            }
        }
        safeSend(replyTo, msg)
    }

    private fun safeSend(replyTo: Messenger, msg: Message) {
        try {
            replyTo.send(msg)
        } catch (t: Throwable) {
            Log.w(tag, "Failed sending IPC reply: ${t.message}")
        }
    }
}
