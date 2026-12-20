package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.media.edit.EditPlan
import com.nexo.transvideo.core.media.edit.EditPlanAudio
import com.nexo.transvideo.core.media.edit.EditPlanVideo
import com.nexo.transvideo.core.media.edit.EditStatus
import com.nexo.transvideo.core.media.edit.TimelineAudioResult
import com.nexo.transvideo.core.media.edit.VideoEditException
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.ipc.NativeWorkerClient
import com.nexo.transvideo.core.speech.ipc.NativeWorkerProtocol
import com.nexo.transvideo.core.speech.ipc.RemoteHardwareProbeGateway
import com.nexo.transvideo.core.speech.ipc.RemoteLlmTranslationGateway
import com.nexo.transvideo.core.speech.ipc.RemoteTtsEngine
import com.nexo.transvideo.core.speech.ipc.RemoteVadAsrEngine
import com.nexo.transvideo.core.speech.ipc.RemoteVideoEditGateway
import com.nexo.transvideo.core.speech.ipc.RemoteVocalSeparatorGateway
import com.nexo.transvideo.core.speech.ipc.WorkerAsrSegmentDto
import com.nexo.transvideo.core.speech.ipc.WorkerAsrSegmentsResult
import com.nexo.transvideo.core.speech.ipc.WorkerEditAudioResult
import com.nexo.transvideo.core.speech.ipc.WorkerEditThumbStripResult
import com.nexo.transvideo.core.speech.ipc.WorkerEditVideoResult
import com.nexo.transvideo.core.speech.ipc.WorkerHardwareResult
import com.nexo.transvideo.core.speech.ipc.WorkerSeparateStemsResult
import com.nexo.transvideo.core.speech.ipc.WorkerTranslateResult
import com.nexo.transvideo.core.speech.ipc.WorkerTtsResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteNativeGatewaysTest {

    private val json = Json { encodeDefaults = true }

    @Test
    fun `remote hardware probe parses IPC response`() = runTest {
        val fake = FakeNativeWorkerClient { command, _, _ ->
            assertEquals(NativeWorkerProtocol.MSG_PROBE_HARDWARE, command)
            Result.success(
                json.encodeToString(
                    WorkerHardwareResult.serializer(),
                    WorkerHardwareResult(8, 4, 4, true, "Adreno 740", "1.3"),
                )
            )
        }
        val cap = RemoteHardwareProbeGateway(fake).probe().getOrThrow()
        assertEquals(8, cap.totalCores)
        assertEquals("Adreno 740", cap.gpuName)
        assertTrue(cap.gpuSupported)
    }

    @Test
    fun `remote vad asr returns segments and forwards cancel with active requestId`() = runTest {
        val gate = CompletableDeferred<Result<String>>()
        val fake = FakeNativeWorkerClient { command, _, _ ->
            assertEquals(NativeWorkerProtocol.MSG_RUN_VAD_ASR, command)
            gate.await()
        }
        val engine = RemoteVadAsrEngine(fake)
        val job = launch {
            engine.transcribe(
                VadAsrRequest(
                    vadModelPath = "/tmp/vad.onnx",
                    asrModelPath = "/tmp/asr.onnx",
                    tokensPath = "/tmp/tokens.txt",
                    pcm16MonoPath = "/tmp/in.pcm",
                )
            )
        }
        testScheduler.runCurrent()
        engine.cancel()
        assertEquals(listOf(42L), fake.cancelledIds)

        gate.complete(
            Result.success(
                json.encodeToString(
                    WorkerAsrSegmentsResult.serializer(),
                    WorkerAsrSegmentsResult(listOf(WorkerAsrSegmentDto(0L, 1_500L, "你好"))),
                )
            )
        )
        job.join()
    }

    @Test
    fun `remote translator propagates process crash message`() = runTest {
        val fake = FakeNativeWorkerClient { _, _, _ ->
            Result.failure(IllegalStateException(NativeWorkerProtocol.CRASH_ERROR_MESSAGE))
        }
        val res = RemoteLlmTranslationGateway(fake).translateBatch(
            NativeTranslateRequest(
                modelPath = "/tmp/mt.gguf",
                sourceLanguage = SourceLanguage.CHINESE,
                sourceTexts = listOf("你好"),
            )
        )
        assertTrue(res.isFailure)
        assertEquals(NativeWorkerProtocol.CRASH_ERROR_MESSAGE, res.exceptionOrNull()?.message)
    }

    @Test
    fun `remote tts synthesizes and forwards release command`() = runTest {
        val fake = FakeNativeWorkerClient { command, _, _ ->
            assertEquals(NativeWorkerProtocol.MSG_TTS_SYNTHESIZE, command)
            Result.success(
                json.encodeToString(
                    WorkerTtsResult.serializer(),
                    WorkerTtsResult("/tmp/out.wav", 22_050, 1_234L, "Piper"),
                )
            )
        }
        val tts = RemoteTtsEngine(fake)
        val out = tts.synthesizeToWave(
            TtsSynthesizeRequest(
                modelPaths = TtsModelPaths(TtsEngineKind.PIPER, "/tmp", "/tmp/vi.onnx"),
                text = "Xin chào",
                outputWavPath = "/tmp/out.wav",
            )
        ).getOrThrow()
        assertEquals(1_234L, out.durationMs)
        assertEquals("Piper", out.activeBackend)

        tts.release()
        assertEquals(1, fake.releaseCount)
    }

    @Test
    fun `remote translator returns translated batch`() = runTest {
        val fake = FakeNativeWorkerClient { command, payload, _ ->
            assertEquals(NativeWorkerProtocol.MSG_TRANSLATE_BATCH, command)
            assertTrue(payload.contains("__CONCISE__:Tiếng Việt"))
            Result.success(
                json.encodeToString(
                    WorkerTranslateResult.serializer(),
                    WorkerTranslateResult(listOf("Đi nhanh!")),
                )
            )
        }
        val res = RemoteLlmTranslationGateway(fake).translateBatch(
            NativeTranslateRequest(
                modelPath = "/tmp/mt.gguf",
                sourceLanguage = SourceLanguage.CHINESE,
                targetLanguageName = "__CONCISE__:Tiếng Việt",
                sourceTexts = listOf("快点走吧"),
            )
        ).getOrThrow()
        assertEquals(listOf("Đi nhanh!"), res)
    }

    @Test
    fun `remote vocal separator sends MSG_SEPARATE_STEMS parses result and forwards cancel`() = runTest {
        val gate = CompletableDeferred<Result<String>>()
        val fake = FakeNativeWorkerClient { command, payload, _ ->
            assertEquals(NativeWorkerProtocol.MSG_SEPARATE_STEMS, command)
            assertTrue(payload.contains("/tmp/spleeter"))
            gate.await()
        }
        val gateway = RemoteVocalSeparatorGateway(fake)
        var result: VocalSeparationResult? = null
        val job = launch {
            result = gateway.separateStems(
                modelPath = "/tmp/spleeter",
                inputWavPath = "/tmp/orig.wav",
                outputDir = "/tmp/stems",
                numThreads = 4,
            ).getOrThrow()
        }
        testScheduler.runCurrent()
        gateway.cancel()
        assertEquals(listOf(42L), fake.cancelledIds)

        gate.complete(
            Result.success(
                json.encodeToString(
                    WorkerSeparateStemsResult.serializer(),
                    WorkerSeparateStemsResult(
                        vocalsWavPath = "/tmp/stems/vocals.wav",
                        accompanimentWavPath = "/tmp/stems/accompaniment.wav",
                        backendLabel = "Spleeter ORT",
                    ),
                )
            )
        )
        job.join()
        assertEquals("/tmp/stems/vocals.wav", result?.vocalsWavPath)
        assertEquals("/tmp/stems/accompaniment.wav", result?.accompanimentWavPath)
        assertEquals("Spleeter ORT", result?.backendLabel)
    }

    @Test
    fun `remote video edit dispatches IPC 9 to 12 and forwards cancel`() = runTest {
        val gate = CompletableDeferred<Result<String>>()
        val commands = mutableListOf<Int>()
        val fake = FakeNativeWorkerClient { command, _, _ ->
            commands.add(command)
            when (command) {
                NativeWorkerProtocol.MSG_EDIT_RENDER_AUDIO -> gate.await()
                NativeWorkerProtocol.MSG_EDIT_RENDER_VIDEO -> Result.success(
                    json.encodeToString(
                        WorkerEditVideoResult.serializer(),
                        WorkerEditVideoResult("/tmp/out.mp4", 2_000L, "nexo_edit"),
                    )
                )
                NativeWorkerProtocol.MSG_EDIT_MIX_DUB -> Result.success(
                    json.encodeToString(
                        WorkerEditAudioResult.serializer(),
                        WorkerEditAudioResult("/tmp/dub.wav", 2_000L, 48_000, 2, "nexo_edit"),
                    )
                )
                NativeWorkerProtocol.MSG_EDIT_THUMB_STRIP -> Result.success(
                    json.encodeToString(
                        WorkerEditThumbStripResult.serializer(),
                        WorkerEditThumbStripResult("/tmp/thumbs", listOf("/tmp/thumbs/0.jpg")),
                    )
                )
                else -> Result.failure(IllegalArgumentException("Unexpected command $command"))
            }
        }
        val gateway = RemoteVideoEditGateway(fake)
        val plan = EditPlan(
            audio = EditPlanAudio(outputWavPath = "/tmp/tl.wav"),
            video = EditPlanVideo(outputMp4Path = "/tmp/out.mp4"),
            expectedDurationUs = 2_000_000L,
        )

        var audioOut: TimelineAudioResult? = null
        val job = launch {
            audioOut = gateway.renderAudio(plan).getOrThrow()
        }
        testScheduler.runCurrent()
        gateway.cancel()
        assertEquals(listOf(42L), fake.cancelledIds)

        gate.complete(
            Result.success(
                json.encodeToString(
                    WorkerEditAudioResult.serializer(),
                    WorkerEditAudioResult("/tmp/tl.wav", 2_000L, 48_000, 2, "nexo_edit"),
                )
            )
        )
        job.join()
        assertEquals("/tmp/tl.wav", audioOut?.outputWavPath)
        assertEquals("/tmp/out.mp4", gateway.renderVideo(plan).getOrThrow().outputMp4Path)
        assertEquals("/tmp/dub.wav", gateway.mixDub(plan, "/tmp/dub.wav").getOrThrow().outputWavPath)
        assertEquals(
            listOf("/tmp/thumbs/0.jpg"),
            gateway.extractThumbStrip("main", "content://v/1", longArrayOf(0L), 160, "/tmp/thumbs").getOrThrow().framePaths,
        )
        assertEquals(
            listOf(
                NativeWorkerProtocol.MSG_EDIT_RENDER_AUDIO,
                NativeWorkerProtocol.MSG_EDIT_RENDER_VIDEO,
                NativeWorkerProtocol.MSG_EDIT_MIX_DUB,
                NativeWorkerProtocol.MSG_EDIT_THUMB_STRIP,
            ),
            commands,
        )
    }

    @Test
    fun `remote video edit preserves VideoEditException status prefix across IPC`() = runTest {
        val fake = FakeNativeWorkerClient { _, _, _ ->
            Result.failure(IllegalStateException("CANCELLED:user cancelled"))
        }
        val res = RemoteVideoEditGateway(fake).renderVideo(EditPlan())
        assertTrue(res.isFailure)
        val ex = res.exceptionOrNull() as VideoEditException
        assertEquals(EditStatus.CANCELLED, ex.status)
    }

    private class FakeNativeWorkerClient(
        private val assignedId: Long = 42L,
        private val handler: suspend (Int, String, ((Float, String) -> Unit)?) -> Result<String>,
    ) : NativeWorkerClient {
        val cancelledIds = mutableListOf<Long>()
        var releaseCount = 0

        override suspend fun execute(
            command: Int,
            payloadJson: String,
            onProgress: ((Float, String) -> Unit)?,
            onRequestIdAssigned: ((Long) -> Unit)?,
        ): Result<String> {
            onRequestIdAssigned?.invoke(assignedId)
            return handler(command, payloadJson, onProgress)
        }

        override fun cancel(requestId: Long) {
            cancelledIds.add(requestId)
        }

        override fun releaseTtsModel() {
            releaseCount++
        }
    }
}
