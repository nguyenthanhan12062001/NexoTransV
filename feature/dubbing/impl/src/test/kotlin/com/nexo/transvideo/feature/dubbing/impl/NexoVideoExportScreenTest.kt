package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ExportCodec
import com.nexo.transvideo.core.model.ExportContainer
import com.nexo.transvideo.core.model.ExportPlatformPreset
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.core.model.VideoExportMode
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.NexoLightColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.dubbing.impl.studio.export.NexoExportEstimator
import com.nexo.transvideo.feature.dubbing.impl.studio.export.NexoVideoExportScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w480dp-h960dp-port")
class NexoVideoExportScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun sampleProject(
        exportConfig: VideoExportConfig = VideoExportConfig(),
        segments: List<DubSegment> = listOf(
            DubSegment(id = "s0", index = 0, startMs = 0L, endMs = 3_000L, sourceText = "Hello", translatedText = "Xin chào"),
        ),
    ) = DubbingProject(
        id = "p_export",
        title = "Nexo_Reel_Demo",
        sourceUriString = "content://video/demo",
        sourceLanguage = SourceLanguage.ENGLISH,
        durationMs = 30_000L,
        width = 1080,
        height = 1920,
        stage = ProjectStage.REVIEW_READY,
        segments = segments,
        exportConfig = exportConfig,
        videoClips = listOf(
            VideoClip(id = "c1", originId = "c1", sourceId = "main", srcStartMs = 0L, srcEndMs = 30_000L),
        ),
    )

    @Test
    fun `NexoExportEstimator scales bitrate and estimated size by resolution and codec`() {
        val proj1080 = sampleProject(VideoExportConfig(maxHeight = 1080, fps = 30, codec = ExportCodec.H264))
        val proj4k = sampleProject(VideoExportConfig(maxHeight = 2160, fps = 60, codec = ExportCodec.H264))
        val projHevc = sampleProject(VideoExportConfig(maxHeight = 1080, fps = 30, codec = ExportCodec.HEVC))

        val m1080 = NexoExportEstimator.computeMetrics(proj1080, proj1080.videoClips, sdkInt = 34, nativeAvailable = true)
        val m4k = NexoExportEstimator.computeMetrics(proj4k, proj4k.videoClips, sdkInt = 34, nativeAvailable = true)
        val mHevc = NexoExportEstimator.computeMetrics(projHevc, projHevc.videoClips, sdkInt = 34, nativeAvailable = true)

        assertEquals("1080p", m1080.resolutionLabel)
        assertEquals("4K", m4k.resolutionLabel)
        assertEquals("9:16", m1080.aspectLabel)
        assertTrue(m4k.estimatedSizeMb > m1080.estimatedSizeMb * 2.0)
        assertTrue(mHevc.estimatedSizeMb < m1080.estimatedSizeMb)
        assertEquals("01:05", NexoExportEstimator.formatDuration(65_000L))
    }

    @Test
    fun `NexoVideoExportScreen dark mode configure state dispatches presets, options, and start export`() {
        val project = sampleProject()
        var appliedPreset: ExportPlatformPreset? = null
        var updatedConfig: VideoExportConfig? = null
        var startedCount = 0

        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    NexoVideoExportScreen(
                        project = project,
                        clips = project.videoClips,
                        thumbnails = emptyMap(),
                        sourceThumbnails = emptyMap(),
                        showHevcOption = true,
                        isExportingEditedVideo = false,
                        progress = null,
                        exportCompletedSuccess = false,
                        exportedGalleryUri = null,
                        onApplyPlatformPreset = { appliedPreset = it },
                        onUpdateExportConfig = { updatedConfig = it },
                        onStartExport = { startedCount++ },
                        onExportAudioOnly = {},
                        onMinimize = {},
                        onCancel = {},
                        onShareVideo = {},
                        onSaveGallery = {},
                        onShareSrt = {},
                        onClose = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nexo_export_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("export_hero_card").assertIsDisplayed()
        composeRule.onNodeWithTag("export_engine_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("export_estimated_size_text").assertIsDisplayed()
        composeRule.onNodeWithTag("export_readiness_card").assertIsDisplayed()
        composeRule.onNodeWithTag("export_screen_start_button").assertIsDisplayed()
        composeRule.onNodeWithTag("export_screen_audio_only_button").assertIsDisplayed()

        composeRule.onNodeWithTag("nexo_export_preset_YOUTUBE_4K").performScrollTo().performClick()
        assertEquals(ExportPlatformPreset.YOUTUBE_4K, appliedPreset)

        composeRule.onNodeWithTag("nexo_export_height_1080").performScrollTo().performClick()
        assertEquals(1080, updatedConfig?.maxHeight)

        composeRule.onNodeWithTag("nexo_export_fps_60").performScrollTo().performClick()
        assertEquals(60, updatedConfig?.fps)

        composeRule.onNodeWithTag("nexo_export_codec_HEVC").performScrollTo().performClick()
        assertEquals(ExportCodec.HEVC, updatedConfig?.codec)

        composeRule.onNodeWithTag("nexo_export_container_MOV").performScrollTo().performClick()
        assertEquals(ExportContainer.MOV, updatedConfig?.container)

        composeRule.onNodeWithTag("nexo_export_mode_REENCODE").performScrollTo().performClick()
        assertEquals(VideoExportMode.REENCODE, updatedConfig?.mode)

        composeRule.onNodeWithTag("export_screen_start_button").performClick()
        assertEquals(1, startedCount)
    }

    @Test
    fun `NexoVideoExportScreen light mode rendering and completed states expose expected panels`() {
        val project = sampleProject()
        var shareClicks = 0
        var doneClicks = 0
        var isExporting by androidx.compose.runtime.mutableStateOf(true)
        var progressState by androidx.compose.runtime.mutableStateOf<PipelineProgress?>(
            PipelineProgress(
                phase = PipelinePhase.AUDIO_MIX_REMUX,
                fraction = 0.62f,
                message = "Đang kết xuất Nexo",
                backendLabel = "VideoEdit",
            ),
        )
        var completedState by androidx.compose.runtime.mutableStateOf(false)
        var galleryUriState by androidx.compose.runtime.mutableStateOf<String?>(null)

        composeRule.setContent {
            ProvideNexoColors(isDark = false) {
                MaterialTheme(colorScheme = NexoLightColorScheme) {
                    NexoVideoExportScreen(
                        project = project,
                        clips = project.videoClips,
                        thumbnails = emptyMap(),
                        sourceThumbnails = emptyMap(),
                        showHevcOption = false,
                        isExportingEditedVideo = isExporting,
                        progress = progressState,
                        exportCompletedSuccess = completedState,
                        exportedGalleryUri = galleryUriState,
                        onApplyPlatformPreset = {},
                        onUpdateExportConfig = {},
                        onStartExport = {},
                        onExportAudioOnly = {},
                        onMinimize = {},
                        onCancel = {},
                        onShareVideo = { shareClicks++ },
                        onSaveGallery = {},
                        onShareSrt = {},
                        onClose = { doneClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nexo_render_progress_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("export_screen_minimize_button").assertIsDisplayed()
        composeRule.onNodeWithTag("export_screen_cancel_button").assertIsDisplayed()
        composeRule.onNodeWithTag("export_screen_start_button").assertDoesNotExist()

        isExporting = false
        progressState = null
        completedState = true
        galleryUriState = "content://media/external/video/media/42"
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nexo_export_completed_panel").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("export_screen_share_video_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("export_screen_done_button").performScrollTo().performClick()
        assertEquals(1, shareClicks)
        assertEquals(1, doneClicks)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w960dp-h540dp-land")
    fun `NexoVideoExportScreen landscape two-pane layout keeps start CTA visible`() {
        val project = sampleProject()
        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    NexoVideoExportScreen(
                        project = project,
                        clips = project.videoClips,
                        thumbnails = emptyMap(),
                        sourceThumbnails = emptyMap(),
                        showHevcOption = true,
                        isExportingEditedVideo = false,
                        progress = null,
                        exportCompletedSuccess = false,
                        exportedGalleryUri = null,
                        onApplyPlatformPreset = {},
                        onUpdateExportConfig = {},
                        onStartExport = {},
                        onExportAudioOnly = {},
                        onMinimize = {},
                        onCancel = {},
                        onShareVideo = {},
                        onSaveGallery = {},
                        onShareSrt = {},
                        onClose = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("export_hero_card").assertIsDisplayed()
        composeRule.onNodeWithTag("export_screen_start_button").assertIsDisplayed()
    }

    @Test
    fun `ViewModel OpenExportScreen and tapping studio_export_video_button opens NexoVideoExportScreen`() = runTest(testDispatcher) {
        val project = sampleProject()
        val repo = EditFakeDubbingRepository(listOf(project))
        val vm = DubbingStudioViewModel("p_export", repo, FakeModelCatalogRepository(ready = true))
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isExportScreenOpen)
        vm.onEvent(DubbingStudioUiEvent.SetStudioMode(StudioMode.EDIT))
        advanceUntilIdle()

        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    DubbingStudioScreen(
                        viewModel = vm,
                        onBack = {},
                        onOpenModelsManager = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("studio_export_video_button").assertIsDisplayed().performClick()
        advanceUntilIdle()
        composeRule.waitForIdle()

        assertTrue(vm.uiState.value.isExportScreenOpen)
        composeRule.onNodeWithTag("nexo_export_screen").assertIsDisplayed()

        // Updating config resets completion banner flags cleanly
        vm.onEvent(DubbingStudioUiEvent.ApplyExportPlatformPreset(ExportPlatformPreset.TIKTOK_9_16))
        advanceUntilIdle()
        assertFalse(vm.uiState.value.exportCompletedSuccess)
        assertNull(vm.uiState.value.exportedGalleryUri)

        composeRule.onNodeWithTag("export_screen_back_button").performClick()
        advanceUntilIdle()
        composeRule.waitForIdle()

        assertFalse(vm.uiState.value.isExportScreenOpen)
        composeRule.onNodeWithTag("nexo_export_screen").assertDoesNotExist()
        collector.cancel()
    }
}
