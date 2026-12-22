package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ExportCodec
import com.nexo.transvideo.core.model.FilterPreset
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TransitionKind
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.core.model.VideoExportMode
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.NexoLightColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.dubbing.impl.repository.EditPlanBuilder
import com.nexo.transvideo.feature.dubbing.impl.studio.sheets.SubtitlesExportSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land")
class E3OverlayEffectsRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    private fun sampleProject() = DubbingProject(
        id = "p_e3",
        title = "E3_Project",
        sourceUriString = "file:///tmp/in.mp4",
        sourceLanguage = SourceLanguage.CHINESE,
        width = 1280,
        height = 720,
        durationMs = 10_000L,
        stage = ProjectStage.REVIEW_READY,
        segments = listOf(
            DubSegment(
                id = "s0",
                index = 0,
                startMs = 500L,
                endMs = 3_000L,
                sourceText = "你好世界",
                translatedText = "Xin chào thế giới",
            ),
            DubSegment(
                id = "s1_muted",
                index = 1,
                startMs = 3_500L,
                endMs = 5_000L,
                sourceText = "静音",
                translatedText = "Bỏ qua",
                isMuted = true,
            ),
        ),
    )

    private fun TestScope.observe(vm: DubbingStudioViewModel) =
        backgroundScope.launch { vm.uiState.collect() }

    @Test
    fun `E3 overlays music filters transitions and burn-in config map to EditPlan and support undo redo`() {
        Dispatchers.setMain(testDispatcher)
        try {
            runTest(testDispatcher) {
                val repo = EditFakeDubbingRepository(listOf(sampleProject()))
                val vm = DubbingStudioViewModel("p_e3", repo, FakeModelCatalogRepository(ready = true))
                observe(vm)
                advanceUntilIdle()

                assertFalse(EditPlanBuilder.hasAnyEdits(repo.projects.value.first()))

                // Add, update, and verify Text Overlay
                vm.onEvent(DubbingStudioUiEvent.AddTextOverlay("Xin chào Studio"))
                advanceUntilIdle()
                val addedOverlay = repo.projects.value.first().overlays.single()
                assertEquals("Xin chào Studio", addedOverlay.text)
                assertTrue(EditPlanBuilder.hasAnyEdits(repo.projects.value.first()))

                vm.onEvent(DubbingStudioUiEvent.UpdateOverlay(addedOverlay.copy(text = "Đã sửa chữ", colorArgb = 0xFFFFE066.toInt())))
                advanceUntilIdle()
                assertEquals("Đã sửa chữ", repo.projects.value.first().overlays.single().text)

                // Add & adjust Music Track
                vm.onEvent(DubbingStudioUiEvent.AddMusicTrack("content://audio/bgm", "LoFi Beat", 8_000L))
                advanceUntilIdle()
                val track = repo.projects.value.first().musicTracks.single()
                assertEquals("LoFi Beat", track.displayName)
                vm.onEvent(DubbingStudioUiEvent.UpdateMusicTrack(track.copy(volume = 0.35f)))
                advanceUntilIdle()
                assertEquals(0.35f, repo.projects.value.first().musicTracks.single().volume, 0.001f)

                // Filter preview coalesces into single commit + Transition
                vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
                advanceUntilIdle()
                vm.onEvent(DubbingStudioUiEvent.PreviewClipFilter(VIRTUAL_MAIN_CLIP_ID, ClipFilter(FilterPreset.WARM, brightness = 0.1f)))
                vm.onEvent(DubbingStudioUiEvent.PreviewClipFilter(VIRTUAL_MAIN_CLIP_ID, ClipFilter(FilterPreset.CINEMA, brightness = 0.15f, contrast = 1.2f)))
                advanceUntilIdle()
                assertEquals(FilterPreset.CINEMA, vm.uiState.value.selectedClip!!.filter.preset)
                vm.onEvent(DubbingStudioUiEvent.CommitClipPropertyEdit)
                advanceUntilIdle()
                vm.onEvent(DubbingStudioUiEvent.SetClipTransition(VIRTUAL_MAIN_CLIP_ID, ClipTransition(TransitionKind.CROSSFADE, 700L)))
                advanceUntilIdle()

                // ExportConfig + bilingual Subtitle Burn-in
                vm.onEvent(
                    DubbingStudioUiEvent.UpdateExportConfig(
                        VideoExportConfig(
                            mode = VideoExportMode.REENCODE,
                            maxHeight = 720,
                            fps = 60,
                            codec = ExportCodec.HEVC,
                            burnInSubtitles = true,
                            burnInBilingual = true,
                        )
                    )
                )
                advanceUntilIdle()

                val plan = EditPlanBuilder.build(repo.projects.value.first(), "/tmp/out_e3.mp4")
                assertEquals("CINEMA", plan.clips.single().filter.preset)
                assertEquals("CROSSFADE", plan.clips.single().transitionIn.kind)
                assertEquals(700_000L, plan.clips.single().transitionIn.durationUs)
                assertEquals(1, plan.musicTracks.size)
                assertEquals(0.35f, plan.musicTracks.single().volume, 0.001f)
                assertEquals(720, plan.canvas.height)
                assertEquals(1280, plan.canvas.width)
                assertEquals(60, plan.video.fps)
                assertEquals("HEVC", plan.video.codec)
                assertTrue(plan.video.burnInSubtitles)
                assertTrue(plan.video.burnInBilingual)

                // User overlay + 1 non-muted bilingual subtitle burn-in overlay
                assertEquals(2, plan.overlays.size)
                assertEquals(OverlayKind.TEXT.name, plan.overlays[0].kind)
                assertEquals(OverlayKind.SUBTITLE.name, plan.overlays[1].kind)
                assertEquals("你好世界\nXin chào thế giới", plan.overlays[1].content)

                // Undo rolls back exportConfig change cleanly
                vm.onEvent(DubbingStudioUiEvent.UndoEdit)
                advanceUntilIdle()
                assertFalse(repo.projects.value.first().exportConfig.burnInSubtitles)
                assertTrue(vm.uiState.value.canRedo)

                // Delete music & overlay
                vm.onEvent(DubbingStudioUiEvent.DeleteMusicTrack(track.id))
                advanceUntilIdle()
                vm.onEvent(DubbingStudioUiEvent.DeleteOverlay(addedOverlay.id))
                advanceUntilIdle()
                assertTrue(repo.projects.value.first().musicTracks.isEmpty())
                assertTrue(repo.projects.value.first().overlays.isEmpty())
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `studio edit mode displays E3 rail tools panels preview overlays and timeline lanes in dark theme`() {
        val repo = EditFakeDubbingRepository(listOf(sampleProject()))
        val vm = DubbingStudioViewModel("p_e3", repo, FakeModelCatalogRepository(ready = true))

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

        // Enter EDIT mode Level 0
        composeRule.onNodeWithTag("edit_mode_edit_tab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("timeline_lane_text").assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_lane_overlay").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_lane_music").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("rail_edit_text").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Add & edit text overlay -> live preview overlay appears
        composeRule.onNodeWithTag("clip_tool_text_add").performClick()
        composeRule.waitForIdle()
        val ovId = repo.projects.value.first().overlays.single().id
        composeRule.onNodeWithTag("clip_tool_text_input").performTextReplacement("Mở đầu hay")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_overlay_item_$ovId").assertIsDisplayed()

        // Select clip -> Level 1 Filter & Transition tools
        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rail_edit_filter").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("clip_tool_filter_preset_WARM").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_filter_indicator").assertIsDisplayed()

        composeRule.onNodeWithTag("rail_edit_transition").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("clip_tool_transition_CROSSFADE").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("clip_tool_transition_duration").assertIsDisplayed()
    }

    @Test
    fun `subtitles export sheet gates HEVC option and toggles burn-in switches in light theme`() {
        var configState by mutableStateOf(VideoExportConfig())
        var showHevc by mutableStateOf(false)

        composeRule.setContent {
            ProvideNexoColors(isDark = false) {
                MaterialTheme(colorScheme = NexoLightColorScheme) {
                    SubtitlesExportSheet(
                        audioConfig = DubbingAudioConfig(),
                        isSubtitleLaneVisible = true,
                        hasOutputVideo = true,
                        hasSegments = true,
                        onToggleSubtitleLane = {},
                        onUpdateAudioConfig = {},
                        onSaveGallery = {},
                        onExportSrtOnly = {},
                        onShareVideo = {},
                        onShareSrt = {},
                        onDismiss = {},
                        exportConfig = configState,
                        showHevcOption = showHevc,
                        onUpdateExportConfig = { configState = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("burn_in_subtitles_switch").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("burn_in_bilingual_switch").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("burn_in_subtitles_switch").performClick()
        composeRule.waitForIdle()
        assertTrue(configState.burnInSubtitles)

        composeRule.onNodeWithTag("export_codec_H264").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("export_codec_HEVC").assertDoesNotExist()
        composeRule.onNodeWithTag("export_height_720").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(720, configState.maxHeight)

        // When hardware HEVC is supported, Beta chip renders cleanly
        showHevc = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("burn_in_bilingual_switch").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("export_codec_HEVC").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(ExportCodec.HEVC, configState.codec)
    }
}
