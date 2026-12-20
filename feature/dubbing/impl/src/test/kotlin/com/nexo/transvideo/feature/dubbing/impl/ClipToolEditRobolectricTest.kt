package com.nexo.transvideo.feature.dubbing.impl

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.nexo.transvideo.core.model.CanvasAspect
import com.nexo.transvideo.core.model.CanvasFit
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.NormalizedRect
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.NexoLightColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.dubbing.impl.repository.EditPlanBuilder
import com.nexo.transvideo.feature.dubbing.impl.studio.computeCenteredCropForAspect
import com.nexo.transvideo.feature.dubbing.impl.studio.formatSpeedBadge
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land")
class ClipToolEditRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    private fun sampleProject(withSegment: Boolean = true) = DubbingProject(
        id = "p_e2",
        title = "E2_Clip",
        sourceUriString = "",
        sourceLanguage = SourceLanguage.CHINESE,
        width = 1280,
        height = 720,
        durationMs = 10_000L,
        stage = if (withSegment) ProjectStage.REVIEW_READY else ProjectStage.CREATED,
        segments = if (withSegment) {
            listOf(
                DubSegment(
                    id = "s0",
                    index = 0,
                    startMs = 500L,
                    endMs = 3_000L,
                    sourceText = "你好",
                    translatedText = "Xin chào",
                ),
            )
        } else {
            emptyList()
        },
    )

    private fun TestScope.observe(vm: DubbingStudioViewModel) =
        backgroundScope.launch { vm.uiState.collect() }

    @Test
    fun `speed slider previews coalesce into single undo entry and update editRevision`() {
        Dispatchers.setMain(testDispatcher)
        try {
            runTest(testDispatcher) {
                val repo = EditFakeDubbingRepository(listOf(sampleProject()))
                val vm = DubbingStudioViewModel("p_e2", repo, FakeModelCatalogRepository(ready = true))
                observe(vm)
                advanceUntilIdle()

                vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
                vm.onEvent(DubbingStudioUiEvent.PreviewClipSpeed(VIRTUAL_MAIN_CLIP_ID, 1.25f))
                vm.onEvent(DubbingStudioUiEvent.PreviewClipSpeed(VIRTUAL_MAIN_CLIP_ID, 1.75f))
                vm.onEvent(DubbingStudioUiEvent.PreviewClipSpeed(VIRTUAL_MAIN_CLIP_ID, 2.0f))
                advanceUntilIdle()

                // Not persisted yet during drag preview
                assertEquals(0, repo.savedEditCount)
                assertEquals(2.0f, vm.uiState.value.selectedClip!!.speed, 0.001f)

                // Commit on release → single save, single undo entry
                vm.onEvent(DubbingStudioUiEvent.CommitClipPropertyEdit)
                advanceUntilIdle()
                assertEquals(1, repo.savedEditCount)
                assertEquals(1, repo.projects.value.first().editRevision)
                assertEquals(2.0f, repo.projects.value.first().videoClips.first().speed, 0.001f)
                assertEquals(5_000L, repo.projects.value.first().durationMs)
                assertTrue(vm.uiState.value.canUndo)

                // One undo reverts all preview steps back to 1.0x
                vm.onEvent(DubbingStudioUiEvent.UndoEdit)
                advanceUntilIdle()
                assertEquals(1.0f, repo.projects.value.first().videoClips.first().speed, 0.001f)
                assertEquals(10_000L, repo.projects.value.first().durationMs)
                assertFalse(vm.uiState.value.canUndo)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `volume fades rotate flip freeze crop and canvas edit ops persist cleanly`() {
        Dispatchers.setMain(testDispatcher)
        try {
            runTest(testDispatcher) {
                val repo = EditFakeDubbingRepository(listOf(sampleProject()))
                val vm = DubbingStudioViewModel("p_e2", repo, FakeModelCatalogRepository(ready = true))
                observe(vm)
                advanceUntilIdle()

                vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
                vm.onEvent(DubbingStudioUiEvent.PreviewClipVolume(VIRTUAL_MAIN_CLIP_ID, 1.5f))
                vm.onEvent(DubbingStudioUiEvent.PreviewClipFades(VIRTUAL_MAIN_CLIP_ID, 500L, 800L))
                vm.onEvent(DubbingStudioUiEvent.CommitClipPropertyEdit)
                advanceUntilIdle()

                vm.onEvent(DubbingStudioUiEvent.RotateSelectedClip)
                advanceUntilIdle()
                vm.onEvent(DubbingStudioUiEvent.ToggleFlipSelectedClipH)
                advanceUntilIdle()
                vm.onEvent(DubbingStudioUiEvent.ToggleFreezeSelectedClip)
                advanceUntilIdle()

                val clip = repo.projects.value.first().videoClips.first()
                assertEquals(1.5f, clip.volume, 0.001f)
                assertEquals(500L, clip.fadeInMs)
                assertEquals(800L, clip.fadeOutMs)
                assertEquals(90, clip.rotationDegrees)
                assertTrue(clip.flipH)
                assertTrue(clip.freezeFrame)

                // EditPlanBuilder maps freezeFrame
                val plan = EditPlanBuilder.build(repo.projects.value.first(), "/tmp/out.mp4")
                assertNotNull(plan.clips.first().freezeAtSrcUs)
                assertEquals(10_000_000L, plan.clips.first().freezeHoldUs)

                // Crop preset & canvas
                val crop = computeCenteredCropForAspect(sourceAspect = 16f / 9f, targetAspect = 1f)
                assertTrue(crop.isValid())
                vm.onEvent(DubbingStudioUiEvent.SetClipCrop(clip.id, crop))
                advanceUntilIdle()
                val targetCanvas = CanvasSpec(CanvasAspect.RATIO_9_16, CanvasFit.COVER, 0xFF5A5D66.toInt())
                vm.onEvent(DubbingStudioUiEvent.SetCanvasSpec(targetCanvas))
                advanceUntilIdle()

                val updated = repo.projects.value.first()
                assertEquals(crop, updated.videoClips.first().crop)
                assertEquals(targetCanvas, updated.canvas)
                assertEquals("2x", formatSpeedBadge(2.0f))
                assertEquals("0.5x", formatSpeedBadge(0.5f))
                assertEquals("1.25x", formatSpeedBadge(1.25f))
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `docked panel opens speed and crop tools and updates undo in dark theme`() {
        val repo = EditFakeDubbingRepository(listOf(sampleProject()))
        val vm = DubbingStudioViewModel("p_e2", repo, FakeModelCatalogRepository(ready = true))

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

        // Switch to EDIT mode Level 0 → Ratio & Bg tools visible
        composeRule.onNodeWithTag("edit_mode_edit_tab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rail_edit_canvas").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_docked_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("clip_tool_canvas_RATIO_9_16").performClick()
        composeRule.waitForIdle()
        assertEquals(CanvasAspect.RATIO_9_16, repo.projects.value.first().canvas.aspect)

        // Select clip → Level 1 rail, Speed tool opens docked panel & applies 2x
        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rail_edit_speed").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_docked_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("clip_tool_speed_chip_2x").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("clip_tool_speed_warning").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("edit_undo").assertIsEnabled()

        // Crop tool shows draggable overlay with 4 corner handles
        composeRule.onNodeWithTag("rail_edit_crop").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_crop_overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("crop_handle_tl").assertIsDisplayed()
        composeRule.onNodeWithTag("crop_handle_br").assertIsDisplayed()
    }

    @Test
    fun `back handler closes docked panel before clearing clip selection in light theme`() {
        val repo = EditFakeDubbingRepository(listOf(sampleProject(withSegment = false)))
        val vm = DubbingStudioViewModel("p_e2", repo, FakeModelCatalogRepository(ready = true))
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

        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        vm.onEvent(DubbingStudioUiEvent.OpenClipTool(ClipTool.VOLUME))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_docked_panel").assertIsDisplayed()

        // 1st back → closes panel only
        composeRule.runOnIdle { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        assertNull(vm.uiState.value.activeClipTool)
        assertEquals(VIRTUAL_MAIN_CLIP_ID, vm.uiState.value.selectedClipId)
        assertFalse(navigatedBack)

        // 2nd back → deselects clip
        composeRule.runOnIdle { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        assertNull(vm.uiState.value.selectedClipId)
        assertFalse(navigatedBack)

        // 3rd back → leaves Studio
        composeRule.runOnIdle { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        assertTrue(navigatedBack)
    }
}
