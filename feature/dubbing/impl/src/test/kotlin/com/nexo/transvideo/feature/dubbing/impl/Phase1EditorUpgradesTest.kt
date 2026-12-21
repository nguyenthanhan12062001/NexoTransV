package com.nexo.transvideo.feature.dubbing.impl

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ExportContainer
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TextStyleSpec
import com.nexo.transvideo.core.model.Track
import com.nexo.transvideo.core.model.TrackKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.RecognizedSpeechSegment
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.VadAsrRequest
import com.nexo.transvideo.core.translate.TranslationBatchRequest
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.dubbing.api.NoOpPipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import com.nexo.transvideo.feature.dubbing.impl.repository.EditPlanBuilder
import com.nexo.transvideo.feature.dubbing.impl.studio.CapCutBottomToolbar
import com.nexo.transvideo.feature.dubbing.impl.studio.ClipToolPanel
import com.nexo.transvideo.feature.dubbing.impl.studio.sheets.SubtitlesExportSheet
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land")
class Phase1EditorUpgradesTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `EditPlanBuilder maps MOV container, 4K resolution, 24fps, freezeHoldMs, and music keyframes`() {
        val proj = DubbingProject(
            id = "p_plan",
            title = "Plan",
            sourceUriString = "file:///tmp/src.mp4",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 10_000L,
            width = 3840,
            height = 2160,
            videoClips = listOf(
                VideoClip(
                    id = "c1",
                    originId = "o1",
                    sourceId = MAIN_SOURCE_ID,
                    srcStartMs = 0L,
                    srcEndMs = 4_000L,
                    freezeFrame = true,
                    freezeHoldMs = 2_500L,
                    volumeKeyframes = listOf(FloatKeyframe(500L, 0.4f)),
                )
            ),
            musicTracks = listOf(
                AudioOverlayTrack(
                    id = "m1",
                    uriString = "file:///tmp/bgm.mp3",
                    displayName = "BGM",
                    startMs = 0L,
                    durationMs = 2_500L,
                    muted = true,
                    keyframesVolume = listOf(FloatKeyframe(0L, 1f), FloatKeyframe(1_200L, 0.2f)),
                )
            ),
            exportConfig = VideoExportConfig(
                maxHeight = 2160,
                fps = 24,
                container = ExportContainer.MOV,
            ),
        )

        val plan = EditPlanBuilder.build(proj, "/tmp/out.mov")
        assertEquals("MOV", plan.video.container)
        assertEquals(24, plan.video.fps)
        assertEquals(2160, plan.video.maxHeight)
        assertEquals(2_500_000L, plan.clips.single().freezeHoldUs)
        assertEquals(1, plan.clips.single().volumeKeyframes.size)
        assertEquals(0f, plan.musicTracks.single().volume, 0.001f)
        assertEquals(2, plan.musicTracks.single().volumeKeyframes.size)
    }

    @Test
    fun `repository supports MOV export, audio-only WAV export, extractClipAudio, setCoverFrame, and full snapshot restore`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rootDir = File(context.filesDir, "phase1_repo_${System.nanoTime()}").apply { mkdirs() }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
            override val main: CoroutineDispatcher = dispatcher
        }
        val recordedPlans = mutableListOf<EditPlan>()
        val fakeGateway = object : VideoEditGateway {
            override suspend fun renderAudio(plan: EditPlan, onProgress: (Float, String) -> Unit): Result<TimelineAudioResult> {
                recordedPlans += plan
                val out = File(plan.audio.outputWavPath).apply {
                    parentFile?.mkdirs()
                    writeBytes(ByteArray(64) { 1 })
                }
                return Result.success(TimelineAudioResult(out.absolutePath, 4_000L, 48_000, 2, "nexo_edit"))
            }

            override suspend fun renderVideo(plan: EditPlan, onProgress: (Float, String) -> Unit): Result<TimelineVideoResult> {
                recordedPlans += plan
                val out = File(plan.video.outputMp4Path).apply {
                    parentFile?.mkdirs()
                    writeBytes(byteArrayOf(0, 1, 2, 3))
                }
                return Result.success(TimelineVideoResult(out.absolutePath, 4_000L, "nexo_edit"))
            }

            override suspend fun mixDub(plan: EditPlan, outputWavPath: String, onProgress: (Float, String) -> Unit) =
                Result.failure<TimelineAudioResult>(UnsupportedOperationException())

            override suspend fun extractThumbStrip(sourceId: String, uriString: String, timesUs: LongArray, maxWidthPx: Int, outDir: String) =
                Result.success(ThumbStripResult(outDir, emptyList()))

            override fun cancel() {}
        }

        val fakeMedia = object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String) =
                Result.success(VideoMetadata(4_000L, 1280, 720, true))
            override suspend fun extractAudio(videoUriString: String, workDir: String, onProgress: (Float) -> Unit) =
                Result.failure<ExtractedAudioResult>(UnsupportedOperationException())
            override suspend fun extractThumbnail(videoUriString: String, timeMs: Long, outputJpegPath: String, targetHeightPx: Int): Result<String> {
                File(outputJpegPath).apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
                return Result.success(outputJpegPath)
            }
            override suspend fun timeStretchWav(inputWavPath: String, outputWavPath: String, speed: Float) = Result.success(outputWavPath)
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
            override suspend fun exportVideoToGallery(mp4Path: String, displayName: String) = Result.success(mp4Path)
            override fun cancel() {}
        }

        val storage = JsonProjectStorage(rootDir)
        val proj = DubbingProject(
            id = "p_phase1",
            title = "Phase1Proj",
            sourceUriString = "file:///tmp/v.mp4",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 4_000L,
            videoClips = listOf(VideoClip("c1", "o1", MAIN_SOURCE_ID, 0L, 4_000L)),
            exportConfig = VideoExportConfig(container = ExportContainer.MOV),
        )
        storage.saveProject(proj)

        val repoScope = CoroutineScope(SupervisorJob() + dispatcher)
        val repo = DefaultDubbingRepository(
            context = context,
            storage = storage,
            mediaProcessor = fakeMedia,
            vadAsrEngine = object : VadAsrEngine {
                override suspend fun transcribe(request: VadAsrRequest) = Result.success(emptyList<RecognizedSpeechSegment>())
                override fun cancel() {}
            },
            translationEngine = object : TranslationEngine {
                override suspend fun translateBatch(request: TranslationBatchRequest, onProgress: (Int, Int) -> Unit) =
                    Result.success(emptyList<String>())
                override fun cancel() {}
            },
            ttsEngine = object : TtsEngine {
                override suspend fun synthesizeToWave(request: TtsSynthesizeRequest) =
                    Result.failure<TtsSynthesisResult>(UnsupportedOperationException())
                override fun release() {}
                override fun cancel() {}
            },
            hardwareProbe = object : HardwareProbeGateway {
                override suspend fun probe() = Result.success(HardwareCapability())
            },
            modelCatalog = FakeModelCatalogRepository(ready = true),
            dispatchers = dispatchers,
            pipelineNotifier = NoOpPipelineLifecycleNotifier,
            backgroundScope = repoScope,
            videoEditGateway = fakeGateway,
        )
        repo.refreshProjects()
        advanceUntilIdle()

        // 1. MOV export
        val exported = repo.exportEditedVideoOnly("p_phase1").getOrThrow()
        assertTrue(exported.outputVideoPath!!.endsWith(".mov"))

        // 2. Audio-only WAV export
        val audioOut = repo.exportEditedAudioOnly("p_phase1").getOrThrow()
        assertTrue(audioOut.isNotBlank())

        // 3. Extract clip audio
        val afterExtract = repo.extractClipAudio("p_phase1", "c1", linkToClip = true).getOrThrow()
        assertEquals(0f, afterExtract.videoClips.single().volume, 0.001f)
        assertEquals(1, afterExtract.musicTracks.size)
        assertEquals("c1", afterExtract.musicTracks.single().sourceClipId)

        // 4. Cover frame extraction
        val withCover = repo.setCoverFrame("p_phase1", 1_500L).getOrThrow()
        assertEquals(1_500L, withCover.coverFrameMs)
        assertNotNull(withCover.coverImagePath)

        // 5. Full snapshot restore preserves tracks, coverFrameMs, subtitleTextStyle
        val track = Track(id = "ov_t1", kind = TrackKind.OVERLAY, name = "Layer 1", muted = true)
        val subStyle = TextStyleSpec(karaokeEnabled = true)
        val restored = repo.restoreEditSnapshot(
            "p_phase1",
            ProjectEditSnapshot(
                videoClips = withCover.videoClips,
                mediaSources = withCover.mediaSources,
                segments = emptyList(),
                importedSegments = emptyList(),
                canvas = withCover.canvas,
                overlays = emptyList(),
                musicTracks = withCover.musicTracks,
                exportConfig = withCover.exportConfig,
                tracks = listOf(track),
                coverFrameMs = 2_200L,
                subtitleTextStyle = subStyle,
            ),
        ).getOrThrow()
        assertEquals(listOf(track), restored.tracks)
        assertEquals(2_200L, restored.coverFrameMs)
        assertEquals(subStyle, restored.subtitleTextStyle)

        repoScope.cancel()
        rootDir.deleteRecursively()
    }

    @Test
    fun `ViewModel handles multi-clip batch ops, volume keyframes, and freeze hold duration`() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                val c1 = VideoClip("c1", "o1", MAIN_SOURCE_ID, 0L, 3_000L)
                val c2 = VideoClip("c2", "o2", MAIN_SOURCE_ID, 3_000L, 6_000L)
                val proj = DubbingProject(
                    id = "p_vm1",
                    title = "VM",
                    sourceUriString = "file:///tmp/v.mp4",
                    sourceLanguage = SourceLanguage.CHINESE,
                    durationMs = 6_000L,
                    videoClips = listOf(c1, c2),
                )
                val repo = EditFakeDubbingRepository(listOf(proj))
                val vm = DubbingStudioViewModel("p_vm1", repo, FakeModelCatalogRepository(ready = true), initialMode = StudioMode.EDIT)
                backgroundScope.launch { vm.uiState.collect() }
                advanceUntilIdle()

                vm.onEvent(DubbingStudioUiEvent.SelectClip("c1"))
                vm.onEvent(DubbingStudioUiEvent.ScrubTo(1_000L))
                vm.onEvent(DubbingStudioUiEvent.ToggleClipVolumeKeyframeAtPlayhead("c1"))
                advanceUntilIdle()
                assertEquals(1, repo.projects.value.first().videoClips[0].volumeKeyframes.size)

                vm.onEvent(DubbingStudioUiEvent.ToggleFreezeSelectedClip)
                vm.onEvent(DubbingStudioUiEvent.SetClipFreezeHoldMs("c1", 2_000L))
                advanceUntilIdle()
                assertEquals(2_000L, repo.projects.value.first().videoClips[0].freezeHoldMs)

                vm.onEvent(DubbingStudioUiEvent.ToggleClipMultiSelectMode)
                vm.onEvent(DubbingStudioUiEvent.ToggleClipMultiSelect("c2"))
                vm.onEvent(DubbingStudioUiEvent.BatchSetSelectedClipsVolume(0f))
                advanceUntilIdle()
                val clipsAfterMute = repo.projects.value.first().videoClips
                assertEquals(0f, clipsAfterMute[0].volume, 0.001f)
                assertEquals(0f, clipsAfterMute[1].volume, 0.001f)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `SubtitlesExportSheet and CapCutBottomToolbar expose Phase 1 export options, batch bar, extract audio, and cover actions`() {
        var latestConfig = VideoExportConfig()
        var audioExportClicked = false
        var extractAudioClicked = false
        var setCoverClicked = false
        var batchDeleteClicked = false

        composeRule.setContent {
            MaterialTheme(colorScheme = NexoDarkColorScheme) {
                ProvideNexoColors(isDark = true) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        SubtitlesExportSheet(
                            audioConfig = DubbingAudioConfig(),
                            isSubtitleLaneVisible = true,
                            hasOutputVideo = false,
                            hasSegments = true,
                            onToggleSubtitleLane = {},
                            onUpdateAudioConfig = {},
                            onSaveGallery = {},
                            onExportSrtOnly = {},
                            onShareVideo = {},
                            onShareSrt = {},
                            onDismiss = {},
                            exportConfig = latestConfig,
                            onUpdateExportConfig = { latestConfig = it },
                            onExportAudioOnly = { audioExportClicked = true },
                        )
                        CapCutBottomToolbar(
                            studioMode = StudioMode.EDIT,
                            enabled = true,
                            activeSheet = null,
                            hasSelectedClip = true,
                            canSplitClip = true,
                            canDeleteClip = true,
                            activeClipTool = null,
                            isClipFrozen = true,
                            onSelectMode = {},
                            onOpenSheet = {},
                            onEditBackLevel = {},
                            onEditAddClip = {},
                            onEditSplitClip = {},
                            onEditDeleteClip = {},
                            onEditDuplicateClip = {},
                            onEditOpenTool = {},
                            onEditRotateClip = {},
                            onEditFlipClip = {},
                            onEditToggleFreeze = {},
                            isMultiSelectClipsActive = true,
                            selectedClipIdsCount = 2,
                            onBatchDeleteClips = { batchDeleteClicked = true },
                            onEditExtractAudio = { extractAudioClicked = true },
                            onEditSetCoverFrame = { setCoverClicked = true },
                        )
                        ClipToolPanel(
                            tool = ClipTool.SPEED,
                            selectedClip = VideoClip("c1", "o1", MAIN_SOURCE_ID, 0L, 4_000L, freezeFrame = true, freezeHoldMs = 2_000L),
                            sourceAspect = 16f / 9f,
                            canvas = CanvasSpec(),
                            enabled = true,
                            onClose = {},
                            onPreviewSpeed = { _, _ -> },
                            onSetSpeed = { _, _ -> },
                            onPreviewVolume = { _, _ -> },
                            onPreviewFades = { _, _, _ -> },
                            onSetCrop = { _, _ -> },
                            onCommitPropertyEdit = {},
                            onSetCanvas = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("export_height_480").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("export_height_1440").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("export_height_2160").performScrollTo().performClick()
        assertEquals(2160, latestConfig.maxHeight)

        composeRule.onNodeWithTag("export_fps_24").performScrollTo().performClick()
        assertEquals(24, latestConfig.fps)

        composeRule.onNodeWithTag("export_container_MOV").performScrollTo().performClick()
        assertEquals(ExportContainer.MOV, latestConfig.container)

        composeRule.onNodeWithTag("export_audio_only_button").performScrollTo().performClick()
        assertTrue(audioExportClicked)

        composeRule.onNodeWithTag("batch_clip_delete_button").performScrollTo().performClick()
        assertTrue(batchDeleteClicked)

        composeRule.onNodeWithTag("rail_edit_extract_audio").performScrollTo().performClick()
        assertTrue(extractAudioClicked)

        composeRule.onNodeWithTag("rail_edit_set_cover").performScrollTo().performClick()
        assertTrue(setCoverClicked)

        composeRule.onNodeWithTag("freeze_hold_duration_2000").assertExists()
    }
}
