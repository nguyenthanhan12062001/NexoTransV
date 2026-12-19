package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.ipc.NativeWorkerClient
import com.nexo.transvideo.core.speech.ipc.NativeWorkerProtocol
import com.nexo.transvideo.core.speech.ipc.RemoteHardwareProbeGateway
import com.nexo.transvideo.core.speech.ipc.RemoteLlmTranslationGateway
import com.nexo.transvideo.core.speech.ipc.RemoteTtsEngine
import com.nexo.transvideo.core.speech.ipc.RemoteVadAsrEngine
import com.nexo.transvideo.core.speech.ipc.WorkerAsrSegmentDto
import com.nexo.transvideo.core.speech.ipc.WorkerAsrSegmentsResult
import com.nexo.transvideo.core.speech.ipc.WorkerHardwareResult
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
