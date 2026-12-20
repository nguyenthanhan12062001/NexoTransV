package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.ExtractedAudioResult
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.VideoMetadata
import com.nexo.transvideo.core.model.DubSegment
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DubbingSpeedAndCoverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `updateSegmentSpeed clamps to 0_8x through maxSpeedCap clears cached audio and resets on null`() = runBlocking {
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val storage = JsonProjectStorage(tempFolder.newFolder("projects"))
        val repo = createRepo(storage = storage, backgroundScope = backgroundScope)

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/speed",
            title = "Speed_Clip",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        // Seed a segment with a synthesized WAV path
        val seeded = created.copy(
            stage = ProjectStage.REVIEW_READY,
            audioConfig = created.audioConfig.copy(maxSpeedCap = 1.35f),
            segments = listOf(
                DubSegment(
                    id = "seg_0",
                    index = 0,
                    startMs = 0L,
                    endMs = 3_000L,
                    sourceText = "你好",
                    translatedText = "Chào bạn hôm nay thế nào rồi",
                    synthesizedAudioPath = "/tmp/old.wav",
                ),
            ),
        )
        storage.saveProject(seeded)
        repo.refreshProjects()

        // Too slow -> clamped to 0.8f and clears synthesizedAudioPath
        val low = repo.updateSegmentSpeed(created.id, "seg_0", 0.5f).getOrThrow()
        val lowSeg = low.segments.first()
        assertEquals(0.8f, lowSeg.speedOverride ?: -1f, 0.001f)
        assertNull(lowSeg.synthesizedAudioPath)

        // Too fast -> clamped to maxSpeedCap (1.35f)
        val high = repo.updateSegmentSpeed(created.id, "seg_0", 2.0f).getOrThrow()
        assertEquals(1.35f, high.segments.first().speedOverride ?: -1f, 0.001f)

        // Null resets to auto
        val auto = repo.updateSegmentSpeed(created.id, "seg_0", null).getOrThrow()
        assertNull(auto.segments.first().speedOverride)

        backgroundScope.cancel()
    }

    @Test
    fun `createProjectFromVideo extracts coverImagePath best-effort and thumbnailAt caches 2s buckets`() = runBlocking {
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val storage = JsonProjectStorage(tempFolder.newFolder("covers"))
        var extractCount = 0
        val repo = createRepo(
            storage = storage,
            backgroundScope = backgroundScope,
            onExtractThumbnail = { _, outPath ->
                extractCount++
                File(outPath).apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())) }
                Result.success(outPath)
            },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/cover",
            title = "Cover_Clip",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        assertNotNull(created.coverImagePath)
        assertTrue(File(created.coverImagePath!!).exists())

        val callsAfterCreate = extractCount
        val thumbA = repo.thumbnailAt(created.id, 4_100L, targetHeightPx = 120).getOrThrow()
        val thumbB = repo.thumbnailAt(created.id, 5_900L, targetHeightPx = 120).getOrThrow()
        assertEquals(thumbA, thumbB)
        assertEquals(callsAfterCreate + 1, extractCount)

        // Failure on cover extraction should NOT fail project creation
        val failingRepo = createRepo(
            storage = JsonProjectStorage(tempFolder.newFolder("covers_fail")),
            backgroundScope = backgroundScope,
            onExtractThumbnail = { _, _ -> Result.failure(IllegalStateException("codec error")) },
        )
        val fallbackProject = failingRepo.createProjectFromVideo(
            videoUriString = "content://media/video/nocover",
            title = "NoCover_Clip",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        assertNull(fallbackProject.coverImagePath)

        backgroundScope.cancel()
    }

    private fun createRepo(
        storage: JsonProjectStorage,
        backgroundScope: CoroutineScope,
        onExtractThumbnail: (Long, String) -> Result<String> = { _, _ -> Result.failure(UnsupportedOperationException()) },
    ): DefaultDubbingRepository {
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
            override val main: CoroutineDispatcher = Dispatchers.Main
        }
        val media = object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String) =
                Result.success(VideoMetadata(durationMs = 12_000L, width = 1280, height = 720, hasAudioTrack = true))

            override suspend fun extractAudio(
                videoUriString: String,
                workDir: String,
                onProgress: (Float) -> Unit,
            ) = Result.success(
                ExtractedAudioResult("$workDir/asr.pcm", "$workDir/mix.wav", 48_000, 12_000L, listOf(0.5f))
            )

            override suspend fun extractThumbnail(
                videoUriString: String,
                timeMs: Long,
                outputJpegPath: String,
                targetHeightPx: Int,
            ): Result<String> = onExtractThumbnail(timeMs, outputJpegPath)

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
        val vad = object : VadAsrEngine {
            override suspend fun transcribe(request: VadAsrRequest) = Result.success(emptyList<RecognizedSpeechSegment>())
            override fun cancel() = Unit
        }
        val tr = object : TranslationEngine {
            override suspend fun translateBatch(request: TranslationBatchRequest, onProgress: (Int, Int) -> Unit) =
                Result.success(emptyList<String>())
            override fun cancel() = Unit
        }
        val tts = object : TtsEngine {
            override suspend fun synthesizeToWave(request: TtsSynthesizeRequest) =
                Result.success(TtsSynthesisResult(request.outputWavPath, 22_050, 1_000L, "Piper"))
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
            override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage) =
                Result.success(ResolvedPhase1Models("v", "a", "t", "sensevoice", "m"))
            override suspend fun resolveTtsModels(preferredKind: TtsEngineKind): Result<TtsModelPaths> =
                Result.failure(IllegalStateException("unused"))
        }
        val notifier = object : PipelineLifecycleNotifier {
            override fun onPipelineStarted(projectId: String, title: String, stageLabel: String) = Unit
            override fun onPipelineProgress(projectId: String, title: String, progress: PipelineProgress) = Unit
            override fun onPipelineSucceeded(projectId: String, title: String, summary: String) = Unit
            override fun onPipelineFailed(projectId: String, title: String, errorMessage: String) = Unit
            override fun onPipelineCancelled(projectId: String, title: String) = Unit
        }
        return DefaultDubbingRepository(
            context = RuntimeEnvironment.getApplication(),
            storage = storage,
            mediaProcessor = media,
            vadAsrEngine = vad,
            translationEngine = tr,
            ttsEngine = tts,
            hardwareProbe = hw,
            modelCatalog = catalog,
            dispatchers = dispatchers,
            pipelineNotifier = notifier,
            backgroundScope = backgroundScope,
        )
    }
}
