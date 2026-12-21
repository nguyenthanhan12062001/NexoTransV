package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.common.TimelineMapper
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
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.MediaSource
import com.nexo.transvideo.core.model.MediaSourceKind
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.Track
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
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
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.PipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Batch3DurabilityAndImageClipTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ------------------------------------------------------------------
    // B13: Serialized FIFO Edit Queue prevents rapid concurrent overwrite
    // ------------------------------------------------------------------
    @Test
    fun `B13 back-to-back async edits serialize via FIFO queue without losing earlier mutations`() = runTest(testDispatcher) {
        val initial = DubbingProject(
            id = "p_b13",
            title = "RaceTest",
            sourceUriString = "content://video/race",
            durationMs = 10_000L,
            stage = ProjectStage.REVIEW_READY,
        )
        val slowRepo = SlowSavingDubbingRepository(initial, saveDelayMs = 40L)
        val vm = DubbingStudioViewModel("p_b13", slowRepo, FakeModelCatalogRepository(ready = true))
        val uiCollector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        vm.onEvent(DubbingStudioUiEvent.ScrubTo(4_000L))
        advanceUntilIdle()

        // Fire back-to-back async mutations without awaiting between them.
        vm.onEvent(DubbingStudioUiEvent.SplitClipAtPlayhead)
        vm.onEvent(DubbingStudioUiEvent.AddTextOverlay(text = "Xin chao"))
        vm.onEvent(DubbingStudioUiEvent.AddMarkerAtPlayhead)
        advanceUntilIdle()

        val finalProj = slowRepo.projects.value.first()
        assertEquals(2, finalProj.videoClips.size)
        assertEquals(1, finalProj.overlays.size)
        assertEquals(1, finalProj.markers.size)
        assertEquals(3, finalProj.editRevision)
        uiCollector.cancel()
    }

    // ------------------------------------------------------------------
    // B14: Scoped derived artifact invalidation & stems preservation
    // ------------------------------------------------------------------
    @Test
    fun `B14 scoped invalidation preserves stems across clip adds and preserves outputVideoPath on metadata-only edits`() = runBlocking {
        val projectsDir = tempFolder.newFolder("projects_b14")
        val notifier = RecordingNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRealRepo(projectsRoot = projectsDir, notifier = notifier, backgroundScope = backgroundScope)

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/b14",
            title = "B14_Test",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val projectDir = JsonProjectStorage(projectsDir).projectDir(created.id)
        val stemsDir = File(projectDir, "stems").apply { mkdirs() }
        val vocalsStem = File(stemsDir, "vocals.wav").apply { writeBytes(ByteArray(128)) }
        val accompStem = File(stemsDir, "accompaniment.wav").apply { writeBytes(ByteArray(128)) }
        val dubbedMix = File(projectDir, "dubbed_mix.wav").apply { writeBytes(ByteArray(256)) }
        val outVideo = File(projectDir, "dubbed_out.mp4").apply { writeBytes(ByteArray(256)) }

        // Seed completed state with stems + outputVideoPath
        val storageField = DefaultDubbingRepository::class.java.getDeclaredField("storage").apply { isAccessible = true }
        val storage = storageField.get(repo) as JsonProjectStorage
        storage.saveProject(
            created.copy(
                stage = ProjectStage.COMPLETED,
                vocalsStemPath = vocalsStem.absolutePath,
                accompanimentStemPath = accompStem.absolutePath,
                outputVideoPath = outVideo.absolutePath,
            )
        )
        repo.refreshProjects()

        // 1. Metadata-only edit (marker + coverFrameMs + mainTrackMagnet) must preserve outputVideoPath, dubbed_mix.wav, stems, and COMPLETED stage
        val afterMeta = repo.saveProjectEdit(
            projectId = created.id,
            videoClips = created.videoClips,
            markers = listOf(TimelineMarker(id = "m1", tMs = 1_000L, label = "Mark")),
            coverFrameMs = 2_500L,
            mainTrackMagnet = false,
        ).getOrThrow()
        assertEquals(outVideo.absolutePath, afterMeta.outputVideoPath)
        assertEquals(ProjectStage.COMPLETED, afterMeta.stage)
        assertTrue(outVideo.exists())
        assertTrue(dubbedMix.exists())
        assertEquals(vocalsStem.absolutePath, afterMeta.vocalsStemPath)
        assertTrue(vocalsStem.exists() && accompStem.exists())

        // 2. Visual-only edit (overlay) must invalidate outputVideoPath, while preserving dubbed_mix.wav and stems
        val afterOverlay = repo.saveProjectEdit(
            projectId = created.id,
            videoClips = afterMeta.videoClips,
            overlays = listOf(OverlayItem(id = "ov1", kind = OverlayKind.TEXT, text = "Sub", startMs = 0L, endMs = 1_000L)),
        ).getOrThrow()
        assertNull(afterOverlay.outputVideoPath)
        assertFalse(outVideo.exists())
        assertTrue("Expected dubbed_mix.wav preserved after visual overlay edit", dubbedMix.exists())
        assertEquals(vocalsStem.absolutePath, afterOverlay.vocalsStemPath)
        assertTrue(vocalsStem.exists() && accompStem.exists())

        // 3. Adding another clip preserves stems on disk and in model
        val afterAddClip = repo.addMediaSourceAndClip(
            projectId = created.id,
            videoUriString = "content://media/video/b14_part2",
            displayName = "Part2",
            insertAtTimelineMs = null,
        ).getOrThrow()
        assertEquals(2, afterAddClip.videoClips.size)
        assertEquals(vocalsStem.absolutePath, afterAddClip.vocalsStemPath)
        assertEquals(accompStem.absolutePath, afterAddClip.accompanimentStemPath)
        assertTrue(vocalsStem.exists() && accompStem.exists())
        // Adding unmuted clip invalidates dubbed_mix.wav
        assertFalse(dubbedMix.exists())

        backgroundScope.cancel()
    }

    // ------------------------------------------------------------------
    // M02: Background exportEditedVideoOnly + Notifications + Cancel + UI recovery
    // ------------------------------------------------------------------
    @Test
    fun `M02 exportEditedVideoOnly survives UI scope cancellation, notifies lifecycle, and supports cancel via gateway`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val cancelCalls = AtomicInteger(0)
        val projectsDir = tempFolder.newFolder("projects_m02")
        val notifier = RecordingNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val blockingGateway = object : VideoEditGateway {
            override suspend fun renderAudio(plan: EditPlan, onProgress: (Float, String) -> Unit) =
                Result.failure<TimelineAudioResult>(UnsupportedOperationException())

            override suspend fun renderVideo(
                plan: EditPlan,
                onProgress: (Float, String) -> Unit,
            ): Result<TimelineVideoResult> {
                onProgress(0.25f, "Đang render...")
                gate.await()
                if (cancelCalls.get() > 0) {
                    return Result.failure(IllegalStateException("Cancelled by test"))
                }
                return Result.success(TimelineVideoResult(plan.video.outputMp4Path, 10_000L, "FakeNative"))
            }

            override suspend fun mixDub(plan: EditPlan, outputWavPath: String, onProgress: (Float, String) -> Unit) =
                Result.failure<TimelineAudioResult>(UnsupportedOperationException())

            override suspend fun extractThumbStrip(sourceId: String, uriString: String, timesUs: LongArray, maxWidthPx: Int, outDir: String) =
                Result.failure<ThumbStripResult>(UnsupportedOperationException())

            override fun cancel() {
                cancelCalls.incrementAndGet()
            }
        }

        val repo = createRealRepo(
            projectsRoot = projectsDir,
            notifier = notifier,
            backgroundScope = backgroundScope,
            videoEditGateway = blockingGateway,
        )
        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/m02",
            title = "M02_BgExport",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        // Launch export in a disposable UI scope
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val uiJob = uiScope.launch { repo.exportEditedVideoOnly(created.id) }
        withTimeout(5_000L) {
            while (notifier.startedCount == 0) delay(10L)
        }

        // Simulate user leaving Studio screen
        uiScope.cancel()
        uiJob.join()

        // Verify background export still active and ViewModel re-opening Studio recovers isExportingEditedVideo = true
        val reopenedVm = DubbingStudioViewModel(created.id, repo, FakeModelCatalogRepository(ready = true))
        val vmCollector = backgroundScope.launch { reopenedVm.uiState.collect {} }
        withTimeout(5_000L) {
            while (!reopenedVm.uiState.value.isExportingEditedVideo) {
                testDispatcher.scheduler.runCurrent()
                delay(10L)
            }
        }
        assertTrue(reopenedVm.uiState.value.isExportingEditedVideo)

        // Complete export in background -> notification fires and outputVideoPath saves
        gate.complete(Unit)
        withTimeout(5_000L) {
            while (notifier.succeededMessages.isEmpty()) delay(10L)
        }
        val finished = repo.projects.value.first { it.id == created.id }
        assertNotNull(finished.outputVideoPath)
        assertEquals(ProjectStage.COMPLETED, finished.stage)
        vmCollector.cancel()

        // Now test cancel during a second export: must invoke videoEditGateway.cancel(), notify cancelled, and keep COMPLETED (NOT CANCELLED)
        val gate2 = CompletableDeferred<Unit>()
        val cancelGateway = object : VideoEditGateway by blockingGateway {
            override suspend fun renderVideo(plan: EditPlan, onProgress: (Float, String) -> Unit): Result<TimelineVideoResult> {
                onProgress(0.1f, "Đang render 2...")
                gate2.await()
                return Result.failure(IllegalStateException("Cancelled"))
            }
        }
        val repo2 = createRealRepo(
            projectsRoot = tempFolder.newFolder("projects_m02_cancel"),
            notifier = RecordingNotifier(),
            backgroundScope = backgroundScope,
            videoEditGateway = cancelGateway,
        )
        val p2 = repo2.createProjectFromVideo(
            videoUriString = "content://media/video/m02_c",
            title = "M02_Cancel",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        val storageField = DefaultDubbingRepository::class.java.getDeclaredField("storage").apply { isAccessible = true }
        val storage2 = storageField.get(repo2) as JsonProjectStorage
        storage2.saveProject(p2.copy(stage = ProjectStage.COMPLETED, outputVideoPath = "/tmp/old.mp4"))
        repo2.refreshProjects()

        val export2 = launch { repo2.exportEditedVideoOnly(p2.id) }
        withTimeout(5_000L) {
            while (repo2.projects.value.isEmpty() || cancelCalls.get() > 0) delay(5L)
            delay(50L)
        }
        repo2.cancelActivePipeline(p2.id)
        gate2.complete(Unit)
        export2.join()

        assertTrue("Expected videoEditGateway.cancel() to be called", cancelCalls.get() >= 1)
        val afterCancel = repo2.projects.value.first { it.id == p2.id }
        assertEquals(
            "Cancelling video export must preserve valid stage instead of CANCELLED",
            ProjectStage.COMPLETED,
            afterCancel.stage,
        )
        backgroundScope.cancel()
    }

    // ------------------------------------------------------------------
    // M01: End-to-end Image Clip support (add, extend duration, plan, migrate)
    // ------------------------------------------------------------------
    @Test
    fun `M01 adding image clip sets IMAGE source, allows extending beyond 3s, propagates mimeType to EditPlan, and migrates`() = runBlocking {
        val projectsDir = tempFolder.newFolder("projects_m01")
        val notifier = RecordingNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val imageAwareMedia = object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String): Result<VideoMetadata> {
                val isImg = videoUriString.endsWith(".jpg", ignoreCase = true) ||
                    videoUriString.endsWith(".png", ignoreCase = true)
                return if (isImg) {
                    Result.success(
                        VideoMetadata(
                            durationMs = VideoClip.DEFAULT_IMAGE_DURATION_MS,
                            width = 1920,
                            height = 1080,
                            hasAudioTrack = false,
                            isImage = true,
                            mimeType = "image/jpeg",
                        )
                    )
                } else {
                    Result.success(VideoMetadata(durationMs = 5_000L, width = 1280, height = 720, hasAudioTrack = true))
                }
            }
            override suspend fun extractAudio(videoUriString: String, workDir: String, onProgress: (Float) -> Unit) =
                Result.success(ExtractedAudioResult("$workDir/asr.pcm", "$workDir/orig.wav", 48_000, 5_000L, emptyList()))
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
            override suspend fun remuxVideoWithAudio(videoUriString: String, mixedAudioWavPath: String, outputMp4Path: String, onProgress: (Float) -> Unit) =
                Result.success(outputMp4Path)
            override suspend fun exportVideoToGallery(mp4Path: String, displayName: String) =
                Result.success("content://gallery/1")
            override fun cancel() = Unit
        }
        val repo = createRealRepo(
            projectsRoot = projectsDir,
            notifier = notifier,
            backgroundScope = backgroundScope,
            mediaOverride = imageAwareMedia,
        )
        val created = repo.createProjectFromVideo(
            videoUriString = "/tmp/base_video.mp4",
            title = "M01_ImageClip",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val withImage = repo.addMediaSourceAndClip(
            projectId = created.id,
            videoUriString = "/tmp/photo_slide.jpg",
            displayName = "Slide1.jpg",
            insertAtTimelineMs = null,
        ).getOrThrow()

        assertEquals(2, withImage.videoClips.size)
        val imgSrc = withImage.mediaSources.firstOrNull { it.uriString == "/tmp/photo_slide.jpg" }
        assertNotNull("Expected MediaSource entry for added image", imgSrc)
        assertEquals(MediaSourceKind.IMAGE, imgSrc!!.kind)
        assertEquals("image/jpeg", imgSrc.mimeType)
        assertFalse(imgSrc.hasAudio)
        val imgClip = withImage.videoClips.last()
        assertEquals(VideoClip.DEFAULT_IMAGE_DURATION_MS, imgClip.timelineDurationMs)

        // Extend image clip duration from 3s to 10s via Studio ViewModel trim events
        val vm = DubbingStudioViewModel(created.id, repo, FakeModelCatalogRepository(ready = true))
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        withTimeout(3_000L) {
            while (vm.uiState.value.project == null) {
                testDispatcher.scheduler.runCurrent()
                delay(10L)
            }
        }
        vm.onEvent(DubbingStudioUiEvent.PreviewTrimClipEnd(imgClip.id, 10_000L))
        vm.onEvent(DubbingStudioUiEvent.CommitTrim)
        withTimeout(3_000L) {
            while (repo.projects.value.first { it.id == created.id }.durationMs < 15_000L) {
                testDispatcher.scheduler.runCurrent()
                delay(10L)
            }
        }
        collector.cancel()

        val extendedProj = repo.projects.value.first { it.id == created.id }
        val extendedImgClip = extendedProj.videoClips.last()
        assertEquals("Image clip must extend beyond default 3s up to 10s", 10_000L, extendedImgClip.timelineDurationMs)

        // EditPlanBuilder carries image mimeType and extended source durationUs
        val plan = com.nexo.transvideo.feature.dubbing.impl.repository.EditPlanBuilder.build(
            project = extendedProj,
            outputMp4Path = "/tmp/out.mp4",
        )
        val planImgSrc = plan.sources.first { it.id == imgSrc.id }
        assertEquals("image/jpeg", planImgSrc.mimeType)
        assertTrue(
            "Expected EditPlanSource durationUs >= 10s for extended image clip, got ${planImgSrc.durationUs}",
            planImgSrc.durationUs >= 10_000_000L,
        )

        // ProjectSchemaMigrator upgrades legacy image MediaSource with empty duration/hasAudio=true
        val legacyImgProj = extendedProj.copy(
            editSchemaVersion = 1,
            mediaSources = listOf(
                MediaSource(
                    id = "legacy_img",
                    uriString = "/tmp/old.png",
                    mimeType = "image/png",
                    kind = MediaSourceKind.VIDEO,
                    hasAudio = true,
                    durationMs = 0L,
                )
            ),
        )
        val migrated = ProjectSchemaMigrator.migrateToLatest(legacyImgProj)
        val migratedSrc = migrated.mediaSources.first()
        assertEquals(MediaSourceKind.IMAGE, migratedSrc.kind)
        assertFalse(migratedSrc.hasAudio)
        assertTrue(migratedSrc.durationMs >= VideoClip.DEFAULT_IMAGE_DURATION_MS)

        backgroundScope.cancel()
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun createRealRepo(
        projectsRoot: File,
        notifier: RecordingNotifier,
        backgroundScope: CoroutineScope,
        videoEditGateway: VideoEditGateway? = null,
        mediaOverride: MediaProcessor? = null,
    ): DefaultDubbingRepository {
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Default
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
        }
        val media = mediaOverride ?: object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String) =
                Result.success(VideoMetadata(durationMs = 10_000L, width = 1280, height = 720, hasAudioTrack = true))

            override suspend fun extractAudio(videoUriString: String, workDir: String, onProgress: (Float) -> Unit) =
                Result.success(ExtractedAudioResult("$workDir/asr.pcm", "$workDir/orig.wav", 48_000, 10_000L, emptyList()))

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

            override suspend fun remuxVideoWithAudio(videoUriString: String, mixedAudioWavPath: String, outputMp4Path: String, onProgress: (Float) -> Unit) =
                Result.success(outputMp4Path)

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
                Result.success(TtsSynthesisResult(request.outputWavPath, 22_050, 500L, "Piper"))
            override fun cancel() = Unit
            override fun release() = Unit
        }
        val hw = object : HardwareProbeGateway {
            override suspend fun probe() = Result.success(HardwareCapability())
        }
        val cat = object : ModelCatalogRepository {
            override val modelPacks: StateFlow<List<ModelPack>> = MutableStateFlow(emptyList())
            override val readiness: StateFlow<ModelReadiness> = MutableStateFlow(ModelReadiness(true, true, true, true))
            override val hardwareCapability: StateFlow<HardwareCapability> = MutableStateFlow(HardwareCapability())
            override suspend fun refreshState() = Unit
            override suspend fun probeHardware() = Unit
            override suspend fun downloadPack(packId: String) = Result.success(Unit)
            override fun cancelDownload(packId: String) = Unit
            override suspend fun deletePack(packId: String) = Result.success(Unit)
            override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage) =
                Result.success(ResolvedPhase1Models("v", "a", "t", "s", "m"))
            override suspend fun resolveTtsModels(preferredKind: TtsEngineKind) =
                Result.failure<TtsModelPaths>(IllegalStateException("unused"))
        }
        return DefaultDubbingRepository(
            context = RuntimeEnvironment.getApplication(),
            storage = JsonProjectStorage(projectsRoot),
            mediaProcessor = media,
            vadAsrEngine = vad,
            translationEngine = tr,
            ttsEngine = tts,
            hardwareProbe = hw,
            modelCatalog = cat,
            dispatchers = dispatchers,
            pipelineNotifier = notifier,
            backgroundScope = backgroundScope,
            videoEditGateway = videoEditGateway,
        )
    }

    private class SlowSavingDubbingRepository(
        initialProject: DubbingProject,
        private val saveDelayMs: Long,
    ) : DubbingRepository {
        private val _projects = MutableStateFlow(listOf(initialProject))
        override val projects: StateFlow<List<DubbingProject>> = _projects
        override fun observeProject(projectId: String): Flow<DubbingProject?> = _projects.map { l -> l.firstOrNull { it.id == projectId } }
        override fun observeProgress(projectId: String): Flow<PipelineProgress?> = MutableStateFlow(null)
        override fun observeWaveform(projectId: String): Flow<List<Float>> = MutableStateFlow(emptyList())
        override suspend fun refreshProjects() = Unit
        override suspend fun createProjectFromVideo(videoUriString: String, title: String, sourceLanguage: SourceLanguage) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun runPhase1AnalyzeAndTranslate(projectId: String) = Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun updateSegment(projectId: String, segmentId: String, translatedText: String, isMuted: Boolean) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun updateSpeakerVoiceProfile(projectId: String, profile: SpeakerVoiceProfile) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun updateGlossary(projectId: String, glossary: List<DubbingGlossaryEntry>) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun mergeWithNextSegment(projectId: String, segmentId: String) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun previewSegmentTts(projectId: String, segmentId: String) = Result.failure<String>(UnsupportedOperationException())
        override suspend fun updateAudioConfig(projectId: String, config: DubbingAudioConfig) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun runPhase2DubAndRemux(projectId: String) = Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun exportToGallery(projectId: String) = Result.failure<String>(UnsupportedOperationException())
        override suspend fun exportEditedVideoOnly(projectId: String) = Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun deleteProject(projectId: String) = Result.success(Unit)
        override fun cancelActivePipeline(projectId: String) = Unit

        override suspend fun saveProjectEdit(
            projectId: String,
            videoClips: List<VideoClip>,
            mediaSources: List<MediaSource>?,
            segments: List<DubSegment>?,
            importedSegments: List<DubSegment>?,
            canvas: CanvasSpec?,
            overlays: List<OverlayItem>?,
            musicTracks: List<AudioOverlayTrack>?,
            exportConfig: VideoExportConfig?,
            tracks: List<Track>?,
            markers: List<TimelineMarker>?,
            effectClips: List<com.nexo.transvideo.core.model.EffectInstance>?,
            mainTrackMagnet: Boolean?,
            coverFrameMs: Long?,
            subtitleTextStyle: com.nexo.transvideo.core.model.TextStyleSpec?,
            audioConfig: DubbingAudioConfig?,
            speakerProfiles: List<SpeakerVoiceProfile>?,
            glossary: List<DubbingGlossaryEntry>?,
        ): Result<DubbingProject> {
            // Yield across delay so unqueued UI events race on stale snapshots
            delay(saveDelayMs)
            val current = _projects.value.first { it.id == projectId }
            val updated = current.copy(
                videoClips = videoClips,
                mediaSources = mediaSources ?: current.mediaSources,
                segments = segments ?: current.segments,
                importedSegments = importedSegments ?: current.importedSegments,
                canvas = canvas ?: current.canvas,
                overlays = overlays ?: current.overlays,
                musicTracks = musicTracks ?: current.musicTracks,
                exportConfig = exportConfig ?: current.exportConfig,
                tracks = tracks ?: current.tracks,
                markers = markers ?: current.markers,
                effectClips = effectClips ?: current.effectClips,
                mainTrackMagnet = mainTrackMagnet ?: current.mainTrackMagnet,
                coverFrameMs = coverFrameMs ?: current.coverFrameMs,
                subtitleTextStyle = subtitleTextStyle ?: current.subtitleTextStyle,
                audioConfig = audioConfig ?: current.audioConfig,
                speakerProfiles = speakerProfiles ?: current.speakerProfiles,
                glossary = glossary ?: current.glossary,
                durationMs = TimelineMapper.totalDurationMs(videoClips, current.durationMs),
                editRevision = current.editRevision + 1,
            )
            _projects.update { list -> list.map { if (it.id == projectId) updated else it } }
            return Result.success(updated)
        }

        override suspend fun restoreEditSnapshot(projectId: String, snapshot: ProjectEditSnapshot) =
            saveProjectEdit(projectId = projectId, videoClips = snapshot.videoClips)
    }

    private class RecordingNotifier : PipelineLifecycleNotifier {
        @Volatile var startedCount = 0
        val succeededMessages = mutableListOf<String>()
        val failedMessages = mutableListOf<String>()
        @Volatile var cancelledCount = 0
        override fun onPipelineStarted(projectId: String, title: String, stageLabel: String) { startedCount++ }
        override fun onPipelineProgress(projectId: String, title: String, progress: PipelineProgress) = Unit
        override fun onPipelineSucceeded(projectId: String, title: String, summary: String) {
            synchronized(succeededMessages) { succeededMessages.add(summary) }
        }
        override fun onPipelineFailed(projectId: String, title: String, errorMessage: String) {
            synchronized(failedMessages) { failedMessages.add(errorMessage) }
        }
        override fun onPipelineCancelled(projectId: String, title: String) { cancelledCount++ }
    }
}
