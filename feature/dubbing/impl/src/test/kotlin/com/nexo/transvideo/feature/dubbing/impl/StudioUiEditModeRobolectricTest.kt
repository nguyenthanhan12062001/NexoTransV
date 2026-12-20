package com.nexo.transvideo.feature.dubbing.impl

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.NexoLightColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land")
class StudioUiEditModeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun projectWithSegments(segments: List<DubSegment> = listOf(
        DubSegment(id = "s0", index = 0, startMs = 500L, endMs = 3_000L, sourceText = "你好", translatedText = "Xin chào"),
    )) = DubbingProject(
        id = "p_ui_edit",
        title = "Clip_Test",
        sourceUriString = "",
        sourceLanguage = SourceLanguage.CHINESE,
        durationMs = 12_000L,
        stage = if (segments.isEmpty()) ProjectStage.CREATED else ProjectStage.REVIEW_READY,
        segments = segments,
    )

    @Test
    fun `edit mode switch hides inspector shows undo redo and switches rail levels`() {
        val repo = EditFakeDubbingRepository(listOf(projectWithSegments()))
        val vm = DubbingStudioViewModel("p_ui_edit", repo, FakeModelCatalogRepository(ready = true))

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

        // DUB mode defaults: undo/redo hidden, mode switch visible
        composeRule.onNodeWithTag("edit_mode_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_undo").assertDoesNotExist()
        composeRule.onNodeWithTag("edit_redo").assertDoesNotExist()
        composeRule.onNodeWithTag("inspector_edit_button").assertIsDisplayed()

        // Switch to EDIT mode → Level 0 toolbar, Undo/Redo visible, Inspector hidden, dedicated Xuất video CTA shown
        composeRule.onNodeWithTag("edit_mode_edit_tab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_export_video_button").assertIsDisplayed()
        composeRule.onNodeWithTag("rail_edit_add_clip").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_undo").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("edit_redo").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("inspector_edit_button").assertDoesNotExist()
        composeRule.onNodeWithTag("video_clip_lane").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_add_clip_button").assertIsDisplayed()

        // Select clip → Level 1 toolbar, Chia disabled at playhead 0ms
        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rail_edit_back").assertIsDisplayed()
        composeRule.onNodeWithTag("rail_edit_split").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("clip_trim_start_handle").assertIsDisplayed()

        // Scrub to clip end so right trim handle enters the viewport
        vm.onEvent(DubbingStudioUiEvent.ScrubTo(12_000L))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("clip_trim_end_handle").assertIsDisplayed()

        // Move playhead to middle → Chia enabled
        vm.onEvent(DubbingStudioUiEvent.ScrubTo(5_000L))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rail_edit_split").assertIsEnabled()

        // Split clip → 2 clips, Undo enabled, compact header banner visible & dismissible
        composeRule.onNodeWithTag("rail_edit_split").performClick()
        composeRule.waitForIdle()
        assertEquals(2, repo.projects.value.first().videoClips.size)
        composeRule.onNodeWithTag("edit_undo").assertIsEnabled()
        composeRule.onNodeWithTag("edit_changed_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_changed_banner_dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("edit_changed_banner").assertDoesNotExist()
    }

    @Test
    fun `back handler priority order exits reorder then deselects clip before navigating back`() {
        val repo = EditFakeDubbingRepository(listOf(projectWithSegments(emptyList())))
        val vm = DubbingStudioViewModel("p_ui_edit", repo, FakeModelCatalogRepository(ready = true))
        var navigatedBack = false
        var backDispatcher: OnBackPressedDispatcher? = null

        composeRule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            ProvideNexoColors(isDark = false) {
                MaterialTheme(colorScheme = NexoLightColorScheme) {
                    DubbingStudioScreen(
                        viewModel = vm,
                        onBack = { navigatedBack = true },
                        onOpenModelsManager = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Enter edit mode, select clip, enter reorder mode
        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        vm.onEvent(DubbingStudioUiEvent.EnterReorderMode)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_export_video_button").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_export_edited_video_menu_item").assertDoesNotExist()
        composeRule.onNodeWithTag("studio_share_menu_button").assertDoesNotExist()
        composeRule.onNodeWithTag("reorder_done_button").assertIsDisplayed()

        // 1st back → exit reorder mode only
        composeRule.runOnIdle { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.isReorderMode)
        assertEquals(VIRTUAL_MAIN_CLIP_ID, vm.uiState.value.selectedClipId)
        assertFalse(navigatedBack)

        // 2nd back → clear clip selection (back to rail level 0)
        composeRule.runOnIdle { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        assertNull(vm.uiState.value.selectedClipId)
        assertFalse(navigatedBack)

        // 3rd back → call onBack
        composeRule.runOnIdle { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        assertTrue(navigatedBack)
    }
}
