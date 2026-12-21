package com.nexo.transvideo.feature.dubbing.impl

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.ExtractedAudioResult
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.VideoMetadata
import com.nexo.transvideo.core.media.edit.EditPlan
import com.nexo.transvideo.core.media.edit.ThumbStripResult
import com.nexo.transvideo.core.media.edit.TimelineAudioResult
import com.nexo.transvideo.core.media.edit.TimelineVideoResult
import com.nexo.transvideo.core.media.edit.VideoEditGateway
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VideoClip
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Batch1StorageAndAudioMixTest {

    @Test
    fun b08_saveProjectCreatesBackupAndRecoversWhenPrimaryJsonCorrupted() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rootDir = File(context.filesDir, "b08_${System.nanoTime()}").apply { mkdirs() }
        val storage = JsonProjectStorage(rootDir)

        val v1 = DubbingProject(
            id = "p_safe",
            title = "Version 1",
            sourceUriString = "file:///v.mp4",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 5_000L,
        )
        val v2 = v1.copy(title = "Version 2", updatedAtEpochMs = v1.updatedAtEpochMs + 100L)
        storage.saveProject(v1)
        storage.saveProject(v2)

        val projDir = storage.projectDir(v1.id)
        val bakFile = File(projDir, "project.json.bak")
        assertTrue("Expected project.json.bak to exist after second save", bakFile.exists())

        // Simulate abrupt corruption of project.json
        File(projDir, "project.json").writeText("{corrupted-json", Charsets.UTF_8)

        val loaded = storage.loadAllProjects()
        assertEquals("Project must survive corrupted primary JSON via .bak", 1, loaded.size)
        assertEquals("p_safe", loaded.single().id)
        assertEquals("Version 1", loaded.single().title)
    }

    @Test
    fun b08_corruptProjectWithoutBackupIsReportedInsteadOfSilentlyDropped() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rootDir = File(context.filesDir, "b08_nobak_${System.nanoTime()}").apply { mkdirs() }
        val storage = JsonProjectStorage(rootDir)
        val badDir = File(rootDir, "broken_proj").apply { mkdirs() }
        File(badDir, "project.json").writeText("{{{not json", Charsets.UTF_8)

        val loaded = storage.loadAllProjects()
        assertTrue(loaded.isEmpty())
        val corrupt = storage.lastCorruptProjects
        assertEquals(1, corrupt.size)
        assertEquals("broken_proj", corrupt.single().projectId)
    }

    @Test
    fun b03_saveProjectEditPreservesStemsAndExportEditedVideoOnlyRemixesDubbedAudio() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rootDir = File(context.filesDir, "b03_${System.nanoTime()}").apply { mkdirs() }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
            override val main: CoroutineDispatcher = dispatcher
        }
        val storage = JsonProjectStorage(rootDir)
        val projDir = storage.projectDir("p_b03")
        val origMix = File(projDir, "audio/original_mix.wav").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(128) { 1 })
        }
        val segWav = File(projDir, "tts/seg_0.wav").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(128) { 2 })
        }
        val vocStem = File(projDir, "stems/vocals.wav").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(128) { 3 })
        }
        val accStem = File(projDir, "stems/accompaniment.wav").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(128) { 4 })
        }
        File(projDir, "dubbed_mix.wav").writeBytes(ByteArray(128) { 5 })

        val proj = DubbingProject(
            id = "p_b03",
            title = "DubbedProject",
            sourceUriString = "file:///v.mp4",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 5_000L,
            stage = ProjectStage.COMPLETED,
            vocalsStemPath = vocStem.absolutePath,
            accompanimentStemPath = accStem.absolutePath,
            videoClips = listOf(VideoClip("c1", "o1", MAIN_SOURCE_ID, 0L, 5_000L)),
            segments = listOf(
                DubSegment(
                    id = "s1",
                    index = 0,
                    startMs = 500L,
                    endMs = 2_000L,
                    sourceText = "你好",
                    translatedText = "Xin chào",
                    synthesizedAudioPath = segWav.absolutePath,
                ),
            ),
        )
        storage.saveProject(proj)

        var mixCalledWithPlacements = 0
        var lastRenderVideoAudioOverride: String? = null
        val fakeMedia = object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String) =
                Result.success(VideoMetadata(5_000L, 1280, 720, true))
            override suspend fun extractAudio(videoUriString: String, workDir: String, onProgress: (Float) -> Unit) =
                Result.success(ExtractedAudioResult("", origMix.absolutePath, 16_000, 5_000L, emptyList()))
            override suspend fun extractThumbnail(videoUriString: String, timeMs: Long, outputJpegPath: String, targetHeightPx: Int) =
                Result.success(outputJpegPath)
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
            ): Result<String> {
                mixCalledWithPlacements = placements.size
                File(outputWavPath).apply { parentFile?.mkdirs(); writeBytes(ByteArray(128) { 7 }) }
                return Result.success(outputWavPath)
            }
            override suspend fun remuxVideoWithAudio(videoUriString: String, mixedAudioWavPath: String, outputMp4Path: String, onProgress: (Float) -> Unit) =
                Result.success(outputMp4Path)
            override suspend fun exportVideoToGallery(mp4Path: String, displayName: String) = Result.success(mp4Path)
            override fun cancel() {}
        }
        val fakeGateway = object : VideoEditGateway {
            override suspend fun renderAudio(plan: EditPlan, onProgress: (Float, String) -> Unit): Result<TimelineAudioResult> {
                File(plan.audio.outputWavPath).apply { parentFile?.mkdirs(); writeBytes(ByteArray(128) { 6 }) }
                return Result.success(TimelineAudioResult(plan.audio.outputWavPath, 5_000L, 48_000, 2, "fake"))
            }
            override suspend fun renderVideo(plan: EditPlan, onProgress: (Float, String) -> Unit): Result<TimelineVideoResult> {
                lastRenderVideoAudioOverride = plan.video.audioWavOverridePath
                File(plan.video.outputMp4Path).apply { parentFile?.mkdirs(); writeBytes(ByteArray(16) { 1 }) }
                return Result.success(TimelineVideoResult(plan.video.outputMp4Path, 5_000L, "fake"))
            }
            override suspend fun mixDub(plan: EditPlan, outputWavPath: String, onProgress: (Float, String) -> Unit) =
                Result.failure<TimelineAudioResult>(UnsupportedOperationException())
            override suspend fun extractThumbStrip(sourceId: String, uriString: String, timesUs: LongArray, maxWidthPx: Int, outDir: String) =
                Result.success(ThumbStripResult(outDir, emptyList()))
            override fun cancel() {}
        }

        val repo = DefaultDubbingRepository(
            context = context,
            storage = storage,
            mediaProcessor = fakeMedia,
            vadAsrEngine = dummyAsr(),
            translationEngine = dummyTranslator(),
            ttsEngine = dummyTts(),
            hardwareProbe = dummyProbe(),
            modelCatalog = FakeModelCatalogRepository(ready = true),
            dispatchers = dispatchers,
            pipelineNotifier = NoOpPipelineLifecycleNotifier,
            backgroundScope = CoroutineScope(SupervisorJob() + dispatcher),
            videoEditGateway = fakeGateway,
        )
        repo.refreshProjects()
        advanceUntilIdle()

        val saved = repo.saveProjectEdit(
            projectId = proj.id,
            videoClips = proj.videoClips,
            markers = listOf(TimelineMarker("m1", 1_000L, "Beat")),
        )
        assertTrue(saved.isSuccess)
        assertTrue("Source vocals stem must NOT be deleted on edit", vocStem.exists())
        assertTrue("Source accompaniment stem must NOT be deleted on edit", accStem.exists())
        assertEquals(vocStem.absolutePath, saved.getOrThrow().vocalsStemPath)

        val exported = repo.exportEditedVideoOnly(proj.id)
        assertTrue(exported.isSuccess)
        assertEquals("Expected dubbed segment placement to be remixed", 1, mixCalledWithPlacements)
        assertNotNull("Expected exportEditedVideoOnly to preserve dubbed mix WAV", lastRenderVideoAudioOverride)
    }

    @Test
    fun b09_phase2DubbingOnEditedTimeline_rendersTimelineAudioFirstAsMixBase() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rootDir = File(context.filesDir, "b09_${System.nanoTime()}").apply { mkdirs() }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
            override val main: CoroutineDispatcher = dispatcher
        }
        val storage = JsonProjectStorage(rootDir)
        val projDir = storage.projectDir("p_b09")
        val origMix = File(projDir, "audio/original_mix.wav").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(128) { 1 })
        }
        val proj = DubbingProject(
            id = "p_b09",
            title = "EditedTimelineDub",
            sourceUriString = "file:///v.mp4",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 5_000L,
            stage = ProjectStage.REVIEW_READY,
            videoClips = listOf(VideoClip("c1", "o1", MAIN_SOURCE_ID, 10_000L, 15_000L)),
            musicTracks = listOf(AudioOverlayTrack("bgm1", "file:///bgm.mp3", "BGM", 0L, 5_000L, 0.5f)),
            segments = listOf(
                DubSegment(
                    id = "s1",
                    index = 0,
                    startMs = 500L,
                    endMs = 2_000L,
                    sourceText = "你好",
                    translatedText = "Xin chào",
                ),
            ),
        )
        storage.saveProject(proj)

        var renderedAudioPlan: EditPlan? = null
        var mixBaseWavPassed: String? = null
        val fakeMedia = object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String) =
                Result.success(VideoMetadata(20_000L, 1280, 720, true))
            override suspend fun extractAudio(videoUriString: String, workDir: String, onProgress: (Float) -> Unit) =
                Result.success(ExtractedAudioResult("", origMix.absolutePath, 16_000, 20_000L, emptyList()))
            override suspend fun extractThumbnail(videoUriString: String, timeMs: Long, outputJpegPath: String, targetHeightPx: Int) =
                Result.success(outputJpegPath)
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
            ): Result<String> {
                mixBaseWavPassed = originalWavPath
                File(outputWavPath).apply { parentFile?.mkdirs(); writeBytes(ByteArray(128) { 9 }) }
                return Result.success(outputWavPath)
            }
            override suspend fun remuxVideoWithAudio(videoUriString: String, mixedAudioWavPath: String, outputMp4Path: String, onProgress: (Float) -> Unit) =
                Result.success(outputMp4Path)
            override suspend fun exportVideoToGallery(mp4Path: String, displayName: String) = Result.success(mp4Path)
            override fun cancel() {}
        }
        val fakeGateway = object : VideoEditGateway {
            override suspend fun renderAudio(plan: EditPlan, onProgress: (Float, String) -> Unit): Result<TimelineAudioResult> {
                renderedAudioPlan = plan
                val out = File(plan.audio.outputWavPath).apply { parentFile?.mkdirs(); writeBytes(ByteArray(128) { 8 }) }
                return Result.success(TimelineAudioResult(out.absolutePath, 5_000L, 48_000, 2, "fake"))
            }
            override suspend fun renderVideo(plan: EditPlan, onProgress: (Float, String) -> Unit): Result<TimelineVideoResult> {
                File(plan.video.outputMp4Path).apply { parentFile?.mkdirs(); writeBytes(ByteArray(16) { 1 }) }
                return Result.success(TimelineVideoResult(plan.video.outputMp4Path, 5_000L, "fake"))
            }
            override suspend fun mixDub(plan: EditPlan, outputWavPath: String, onProgress: (Float, String) -> Unit) =
                Result.failure<TimelineAudioResult>(UnsupportedOperationException())
            override suspend fun extractThumbStrip(sourceId: String, uriString: String, timesUs: LongArray, maxWidthPx: Int, outDir: String) =
                Result.success(ThumbStripResult(outDir, emptyList()))
            override fun cancel() {}
        }

        val repo = DefaultDubbingRepository(
            context = context,
            storage = storage,
            mediaProcessor = fakeMedia,
            vadAsrEngine = dummyAsr(),
            translationEngine = dummyTranslator(),
            ttsEngine = dummyTts(),
            hardwareProbe = dummyProbe(),
            modelCatalog = readyTtsCatalog(File(projDir, "fake_tts")),
            dispatchers = dispatchers,
            pipelineNotifier = NoOpPipelineLifecycleNotifier,
            backgroundScope = CoroutineScope(SupervisorJob() + dispatcher),
            videoEditGateway = fakeGateway,
        )
        repo.refreshProjects()
        advanceUntilIdle()

        val res = repo.runPhase2DubAndRemux(proj.id)
        assertTrue("Phase2 failed: ${res.exceptionOrNull()}", res.isSuccess)
        assertNotNull("Expected renderAudio() to build edited timeline base WAV", renderedAudioPlan)
        assertEquals(1, renderedAudioPlan?.musicTracks?.size)
        assertEquals(renderedAudioPlan?.audio?.outputWavPath, mixBaseWavPassed)
    }

    private fun dummyAsr() = object : VadAsrEngine {
        override suspend fun transcribe(request: VadAsrRequest) = Result.success(emptyList<RecognizedSpeechSegment>())
        override fun cancel() {}
    }

    private fun dummyTranslator() = object : TranslationEngine {
        override suspend fun translateBatch(request: TranslationBatchRequest, onProgress: (Int, Int) -> Unit) =
            Result.success(emptyList<String>())
        override fun cancel() {}
    }

    private fun dummyTts() = object : TtsEngine {
        override suspend fun synthesizeToWave(request: TtsSynthesizeRequest): Result<TtsSynthesisResult> {
            File(request.outputWavPath).apply { parentFile?.mkdirs(); writeBytes(ByteArray(128) { 2 }) }
            return Result.success(TtsSynthesisResult(request.outputWavPath, 24_000, 1_000L, "fake"))
        }
        override fun release() {}
        override fun cancel() {}
    }

    private fun dummyProbe() = object : HardwareProbeGateway {
        override suspend fun probe() = Result.success(HardwareCapability())
    }

    private fun readyTtsCatalog(modelDir: File): ModelCatalogRepository {
        modelDir.mkdirs()
        val modelFile = File(modelDir, "model.onnx").apply { writeBytes(ByteArray(16) { 1 }) }
        return object : ModelCatalogRepository {
            override val modelPacks: StateFlow<List<ModelPack>> = MutableStateFlow(emptyList())
            override val readiness: StateFlow<ModelReadiness> = MutableStateFlow(
                ModelReadiness(true, true, true, true)
            )
            override val hardwareCapability: StateFlow<HardwareCapability> = MutableStateFlow(HardwareCapability())
            override suspend fun refreshState() = Unit
            override suspend fun probeHardware() = Unit
            override suspend fun downloadPack(packId: String): Result<Unit> = Result.success(Unit)
            override fun cancelDownload(packId: String) = Unit
            override suspend fun deletePack(packId: String): Result<Unit> = Result.success(Unit)
            override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage): Result<ResolvedPhase1Models> =
                Result.failure(IllegalStateException("unused"))
            override suspend fun resolveTtsModels(preferredKind: TtsEngineKind): Result<TtsModelPaths> =
                Result.success(
                    TtsModelPaths(
                        engineKind = preferredKind,
                        modelDir = modelDir.absolutePath,
                        modelFile = modelFile.absolutePath,
                    )
                )
        }
    }
}
