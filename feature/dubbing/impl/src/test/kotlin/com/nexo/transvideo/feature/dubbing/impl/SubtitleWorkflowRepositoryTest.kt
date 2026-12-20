package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.ExtractedAudioResult
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.VideoMetadata
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.SubtitleLane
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
import com.nexo.transvideo.feature.dubbing.api.NoOpPipelineLifecycleNotifier
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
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
class SubtitleWorkflowRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `autoTranslateAfterExtract false pauses at SUBTITLES_READY and resumes without re-running ASR`() = runBlocking {
        var asrCalls = 0
        var translateCalls = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            backgroundScope = scope,
            onVad = { asrCalls++ },
            onTranslate = { req ->
                translateCalls++
                Result.success(req.sourceTexts.map { "Bản dịch: $it" })
            },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/pause",
            title = "PauseDemo",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        repo.updateAudioConfig(
            created.id,
            created.audioConfig.copy(autoTranslateAfterExtract = false),
        ).getOrThrow()

        val paused = repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()
        assertEquals(ProjectStage.SUBTITLES_READY, paused.stage)
        assertEquals(1, asrCalls)
        assertEquals(0, translateCalls)
        assertEquals(1, paused.segments.size)
        assertEquals("你好", paused.segments.first().sourceText)
        assertEquals("", paused.segments.first().translatedText)

        // Continue translating extracted subtitles without re-running ASR
        val translated = repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()
        assertEquals(ProjectStage.REVIEW_READY, translated.stage)
        assertEquals(1, asrCalls)
        assertEquals(1, translateCalls)
        assertEquals("Bản dịch: 你好", translated.segments.first().translatedText)
        scope.cancel()
    }

    @Test
    fun `import clears only targeted lane and prioritizes imported subtitles on continue and dub`() = runBlocking {
        val ttsTexts = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            backgroundScope = scope,
            onTts = { req ->
                ttsTexts.add(req.text)
                Result.success(TtsSynthesisResult(req.outputWavPath, 22_050, 1_200L, "Piper"))
            },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/dual",
            title = "DualLaneDemo",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        repo.updateAudioConfig(
            created.id,
            created.audioConfig.copy(autoTranslateAfterExtract = false),
        ).getOrThrow()
        repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()

        val srt = """
            1
            00:00:00,000 --> 00:00:02,000
            Phụ đề tự dịch dòng 1
        """.trimIndent()
        val withBoth = repo.importSubtitlesFromSrt(created.id, srt).getOrThrow()
        assertEquals(1, withBoth.segments.size)
        assertEquals(1, withBoth.importedSegments.size)

        // Priority rule on commitPrimarySubtitleLane when BOTH lanes still exist
        val committed = repo.commitPrimarySubtitleLane(created.id).getOrThrow()
        assertEquals(ProjectStage.REVIEW_READY, committed.stage)
        assertEquals(1, committed.segments.size)
        assertEquals("Phụ đề tự dịch dòng 1", committed.segments.first().translatedText)
        assertTrue(committed.importedSegments.isEmpty())

        // Re-import and clear only imported lane -> original remains untouched
        val withBothAgain = repo.importSubtitlesFromSrt(created.id, srt).getOrThrow()
        assertEquals(1, withBothAgain.importedSegments.size)
        val afterClearImported = repo.clearSubtitleLane(created.id, SubtitleLane.IMPORTED).getOrThrow()
        assertEquals(1, afterClearImported.segments.size)
        assertTrue(afterClearImported.importedSegments.isEmpty())

        // Re-import and go straight to Phase 2 dubbing -> imported lane wins automatically
        val newerSrt = """
            1
            00:00:00,000 --> 00:00:02,200
            Ưu tiên bản nhập mới
        """.trimIndent()
        repo.importSubtitlesFromSrt(created.id, newerSrt).getOrThrow()
        val dubbed = repo.runPhase2DubAndRemux(created.id).getOrThrow()
        assertEquals(ProjectStage.COMPLETED, dubbed.stage)
        assertEquals("Ưu tiên bản nhập mới", dubbed.segments.first().translatedText)
        assertTrue(dubbed.importedSegments.isEmpty())
        assertTrue(ttsTexts.any { it.contains("Ưu tiên bản nhập mới") })

        // Clearing ORIGINAL lane clears segments only
        val afterClearOrig = repo.clearSubtitleLane(created.id, SubtitleLane.ORIGINAL).getOrThrow()
        assertTrue(afterClearOrig.segments.isEmpty())
        scope.cancel()
    }

    private fun createRepo(
        backgroundScope: CoroutineScope,
        onVad: () -> Unit = {},
        onTranslate: (TranslationBatchRequest) -> Result<List<String>> = { req ->
            Result.success(req.sourceTexts.map { "Xin chào" })
        },
        onTts: (TtsSynthesizeRequest) -> Result<TtsSynthesisResult> = { req ->
            Result.success(TtsSynthesisResult(req.outputWavPath, 22_050, 1_200L, "Piper"))
        },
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
            ) = Result.success(
                ExtractedAudioResult(
                    asrPcm16kMonoPath = "$workDir/asr.pcm",
                    mixWavPath = "$workDir/original_mix.wav",
                    mixSampleRate = 48_000,
                    durationMs = 10_000L,
                    waveformPeaks = listOf(0.2f, 0.5f),
                )
            )

            override suspend fun timeStretchWav(inputWavPath: String, outputWavPath: String, speed: Float) =
                Result.success(outputWavPath)

            override suspend fun mixDubbedTrack(
                originalWavPath: String,
                placements: List<AudioTimelinePlacement>,
                originalVolume: Float,
                autoDucking: Boolean,
                outputWavPath: String,
                isAccompanimentStem: Boolean,
                vocalsStemWavPath: String?,
                vocalsStemVolume: Float,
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
                onVad()
                return Result.success(listOf(RecognizedSpeechSegment(0L, 2_000L, "你好")))
            }

            override fun cancel() = Unit
        }
        val translate = object : TranslationEngine {
            override suspend fun translateBatch(
                request: TranslationBatchRequest,
                onProgress: (Int, Int) -> Unit,
            ): Result<List<String>> = onTranslate(request)

            override fun cancel() = Unit
        }
        val tts = object : TtsEngine {
            override suspend fun synthesizeToWave(request: TtsSynthesizeRequest) = onTts(request)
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
            override suspend fun resolveTtsModels(preferredKind: TtsEngineKind) = Result.success(
                TtsModelPaths(
                    engineKind = TtsEngineKind.PIPER,
                    modelDir = "tts",
                    modelFile = "tts/model.onnx",
                    tokensFile = "tts/tokens.txt",
                    espeakDataDir = "tts/espeak",
                )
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
            pipelineNotifier = NoOpPipelineLifecycleNotifier,
            backgroundScope = backgroundScope,
        )
    }
}
