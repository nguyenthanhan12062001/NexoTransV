package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "vi-w412dp-h915dp-port")
class PortraitStudioRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleProject() = DubbingProject(
        id = "p_portrait",
        title = "Video_Doc",
        sourceUriString = "",
        sourceLanguage = SourceLanguage.CHINESE,
        durationMs = 15_000L,
        stage = ProjectStage.REVIEW_READY,
        segments = listOf(
            DubSegment(
                id = "s0",
                index = 0,
                startMs = 500L,
                endMs = 3_000L,
                sourceText = "你好",
                translatedText = "Xin chào chế độ dọc",
            ),
        ),
    )

    @Test
    fun `portrait dubbing and separated video editor expose dedicated CTAs bottom drawers and dismissible header banner`() {
        val repo = EditFakeDubbingRepository(listOf(sampleProject()))
        val vm = DubbingStudioViewModel("p_portrait", repo, FakeModelCatalogRepository(ready = true))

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

        // Portrait Dubbing Studio keeps its dedicated dub/export button and orientation toggle
        composeRule.onNodeWithTag("studio_dub_export_button").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_orientation_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_open_editor_button").assertIsDisplayed()

        // Switch to dedicated CapCut Video Editor
        composeRule.onNodeWithTag("studio_open_editor_button").performClick()
        composeRule.waitForIdle()

        // Editor always shows dedicated Xuất video CTA even when project already has dubbed segments
        composeRule.onNodeWithTag("studio_export_video_button").assertIsDisplayed()
        composeRule.onNodeWithTag("rail_edit_canvas").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_docked_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_docked_panel_close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_docked_panel").assertDoesNotExist()

        // Dubbing workflow shortcuts remain accessible inside the Video Editor bottom toolbar
        composeRule.onNodeWithTag("edit_mode_dub_tab").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("studio_subtitle_export_button").performScrollTo().assertIsDisplayed()

        // Trigger edit revision bump → slim header banner appears with working dismiss button
        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        vm.onEvent(DubbingStudioUiEvent.ScrubTo(5_000L))
        vm.onEvent(DubbingStudioUiEvent.SplitClipAtPlayhead)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("edit_changed_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_changed_banner_dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("edit_changed_banner").assertDoesNotExist()
    }
}
