package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.ExtractedAudioResult
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.VideoMetadata
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.RecognizedSpeechSegment
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsModelPaths
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.VadAsrRequest
import com.nexo.transvideo.core.translate.TranslationBatchRequest
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.feature.dubbing.api.PipelineLifecycleNotifier
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultDubbingRepositoryBackgroundTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `cancelling UI caller scope does not cancel background Phase 1 and emits completion notification`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            onVadTranscribed = { gate.await() },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/sample",
            title = "Video_Background",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val uiJob = uiScope.launch {
            repo.runPhase1AnalyzeAndTranslate(created.id)
        }

        // Wait until VAD/ASR starts and notifier received onPipelineStarted
        withTimeout(5_000L) {
            while (notifier.startedCount == 0) {
                kotlinx.coroutines.delay(10L)
            }
        }

        // Simulate user navigating away from Studio screen (ViewModel scope cancelled)
        uiScope.cancel()
        uiJob.join()

        // Release heavy step and verify background pipeline finishes cleanly and notifies success
        gate.complete(Unit)
        val finished = withTimeout(5_000L) {
            repo.observeProject(created.id).first { it?.stage == ProjectStage.REVIEW_READY }
        }
        assertEquals(ProjectStage.REVIEW_READY, finished?.stage)
        assertEquals(1, finished?.segments?.size)
        assertTrue(notifier.succeededMessages.isNotEmpty())
        assertEquals(0, notifier.failedMessages.size)
        backgroundScope.cancel()
    }

    @Test
    fun `pipeline failure emits failure notification and marks project FAILED`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            translateResult = Result.failure(IllegalStateException("Out of memory during GGUF")),
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/fail",
            title = "Video_Fail",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val res = repo.runPhase1AnalyzeAndTranslate(created.id)
        assertTrue(res.isFailure)
        assertEquals(ProjectStage.FAILED, repo.observeProject(created.id).first()?.stage)
        assertEquals(1, notifier.failedMessages.size)
        assertTrue(notifier.failedMessages.first().contains("Out of memory"))
        backgroundScope.cancel()
    }

    @Test
    fun `step 2 vad asr failure emits failure notification and marks project FAILED`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            vadResult = Result.failure(IllegalStateException("Silero VAD ORT error")),
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/vad_fail",
            title = "Video_Vad_Fail",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val res = repo.runPhase1AnalyzeAndTranslate(created.id)
        assertTrue(res.isFailure)
        val failedProj = repo.observeProject(created.id).first()
        assertEquals(ProjectStage.FAILED, failedProj?.stage)
        assertEquals("Silero VAD ORT error", failedProj?.lastError)
        assertEquals(1, notifier.failedMessages.size)
        assertTrue(notifier.failedMessages.first().contains("Silero VAD ORT error"))
        backgroundScope.cancel()
    }

    @Test
    fun `phase 1 preserves Vietnamese diacritics and supplementary emoji segments`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            vadResult = Result.success(
                listOf(RecognizedSpeechSegment(startMs = 0L, endMs = 2_500L, text = "你好 🎬"))
            ),
            translateResult = Result.success(listOf("Xin chào mọi người 🎬")),
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/unicode",
            title = "Video_Unicode",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val updated = repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()
        assertEquals(ProjectStage.REVIEW_READY, updated.stage)
        assertEquals("Xin chào mọi người 🎬", updated.segments.first().translatedText)
        backgroundScope.cancel()
    }

    private fun createRepo(
        notifier: RecordingLifecycleNotifier,
        backgroundScope: CoroutineScope,
        onVadTranscribed: suspend () -> Unit = {},
        vadResult: Result<List<RecognizedSpeechSegment>> = Result.success(
            listOf(RecognizedSpeechSegment(startMs = 0L, endMs = 3_000L, text = "大家好"))
        ),
        translateResult: Result<List<String>> = Result.success(listOf("Xin chào mọi người")),
    ): DefaultDubbingRepository {
        val storage = JsonProjectStorage(tempFolder.newFolder("projects"))
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Default
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
        }
        val media = object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String) =
                Result.success(VideoMetadata(durationMs = 10_000L, width = 1280, height = 720, hasAudioTrack = true))

            override suspend fun extractAudio(
                videoUriString: String,
                workDir: String,
                onProgress: (Float) -> Unit,
            ): Result<ExtractedAudioResult> {
                onProgress(1f)
                return Result.success(
                    ExtractedAudioResult(
                        asrPcm16kMonoPath = "$workDir/asr.pcm",
                        mixWavPath = "$workDir/original_mix.wav",
                        mixSampleRate = 48_000,
                        durationMs = 10_000L,
                        waveformPeaks = listOf(0.2f, 0.5f),
                    )
                )
            }

            override suspend fun timeStretchWav(inputWavPath: String, outputWavPath: String, speed: Float) =
                Result.success(outputWavPath)

            override suspend fun mixDubbedTrack(
                originalWavPath: String,
                placements: List<AudioTimelinePlacement>,
                originalVolume: Float,
                autoDucking: Boolean,
                outputWavPath: String,
                onProgress: (Float) -> Unit,
            ) = Result.success(outputWavPath)

            override suspend fun remuxVideoWithAudio(
                videoUriString: String,
                mixedAudioWavPath: String,
                outputMp4Path: String,
                onProgress: (Float) -> Unit,
            ) = Result.success(outputMp4Path)

            override suspend fun exportVideoToGallery(mp4Path: String, displayName: String) =
                Result.success("content://gallery/1")

            override fun cancel() = Unit
        }
        val vadAsr = object : VadAsrEngine {
            override suspend fun transcribe(request: VadAsrRequest): Result<List<RecognizedSpeechSegment>> {
                onVadTranscribed()
                return vadResult
            }

            override fun cancel() = Unit
        }
        val translate = object : TranslationEngine {
            override suspend fun translateBatch(
                request: TranslationBatchRequest,
                onProgress: (completed: Int, total: Int) -> Unit,
            ): Result<List<String>> {
                onProgress(request.sourceTexts.size, request.sourceTexts.size)
                return translateResult
            }

            override fun cancel() = Unit
        }
        val tts = object : TtsEngine {
            override suspend fun synthesizeToWave(request: TtsSynthesizeRequest) =
                Result.success(TtsSynthesisResult(request.outputWavPath, 22_050, 1_500L, "Piper"))

            override fun cancel() = Unit
            override fun release() = Unit
        }
        val hw = object : HardwareProbeGateway {
            override suspend fun probe() = Result.success(HardwareCapability())
        }
        val catalog = object : ModelCatalogRepository {
            override val modelPacks: StateFlow<List<ModelPack>> = MutableStateFlow(emptyList())
            override val readiness: StateFlow<ModelReadiness> = MutableStateFlow(ModelReadiness(true, true, true, true))
            override val hardwareCapability: StateFlow<HardwareCapability> = MutableStateFlow(HardwareCapability())
            override suspend fun refreshState() = Unit
            override suspend fun probeHardware() = Unit
            override suspend fun downloadPack(packId: String) = Result.success(Unit)
            override fun cancelDownload(packId: String) = Unit
            override suspend fun deletePack(packId: String) = Result.success(Unit)
            override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage) = Result.success(
                ResolvedPhase1Models("vad.onnx", "asr.onnx", "tokens.txt", "sensevoice", "hy-mt.gguf")
            )
            override suspend fun resolveTtsModels(preferredKind: TtsEngineKind) = Result.failure<TtsModelPaths>(
                IllegalStateException("unused")
            )
        }
        return DefaultDubbingRepository(
            context = RuntimeEnvironment.getApplication(),
            storage = storage,
            mediaProcessor = media,
            vadAsrEngine = vadAsr,
            translationEngine = translate,
            ttsEngine = tts,
            hardwareProbe = hw,
            modelCatalog = catalog,
            dispatchers = dispatchers,
            pipelineNotifier = notifier,
            backgroundScope = backgroundScope,
        )
    }

    private class RecordingLifecycleNotifier : PipelineLifecycleNotifier {
        @Volatile
        var startedCount: Int = 0
        val succeededMessages = mutableListOf<String>()
        val failedMessages = mutableListOf<String>()
        var cancelledCount: Int = 0

        override fun onPipelineStarted(projectId: String, title: String, stageLabel: String) {
            startedCount++
        }

        override fun onPipelineProgress(projectId: String, title: String, progress: PipelineProgress) = Unit

        override fun onPipelineSucceeded(projectId: String, title: String, summary: String) {
            synchronized(succeededMessages) { succeededMessages.add(summary) }
        }

        override fun onPipelineFailed(projectId: String, title: String, errorMessage: String) {
            synchronized(failedMessages) { failedMessages.add(errorMessage) }
        }

        override fun onPipelineCancelled(projectId: String, title: String) {
            cancelledCount++
        }
    }
}
