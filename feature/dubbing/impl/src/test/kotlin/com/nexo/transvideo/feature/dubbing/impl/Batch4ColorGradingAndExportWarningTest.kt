package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.TransitionKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.dubbing.impl.studio.panels.ColorGradingPanelContent
import com.nexo.transvideo.feature.dubbing.impl.studio.panels.SpeedCurveExtrasSection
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
import org.junit.Assert.assertNotNull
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
class Batch4ColorGradingAndExportWarningTest {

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

    @Test
    fun `M04 smoothSlowMo toggle is hidden for normal clip and disable button clears legacy flag`() {
        var disabledTo: Boolean? = null
        val clip = VideoClip(id = "c1", sourceId = "main", originId = "c1", srcStartMs = 0L, srcEndMs = 4_000L, smoothSlowMo = false)
        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    Column {
                        SpeedCurveExtrasSection(
                            clip = clip,
                            enabled = true,
                            onSetSpeedCurve = {},
                            onSetReversed = {},
                            onSetSmoothSlowMo = { disabledTo = it },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("speed_smooth_slowmo_switch").assertDoesNotExist()
        composeRule.onNodeWithTag("speed_smooth_slowmo_disable_button").assertDoesNotExist()
        assertNull(disabledTo)
    }

    @Test
    fun `M04 legacy smoothSlowMo clip shows disable button that sets flag to false`() {
        var disabledTo: Boolean? = null
        val legacyClip = VideoClip(id = "c_old", sourceId = "main", originId = "c_old", srcStartMs = 0L, srcEndMs = 4_000L, smoothSlowMo = true)
        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    Column {
                        SpeedCurveExtrasSection(
                            clip = legacyClip,
                            enabled = true,
                            onSetSpeedCurve = {},
                            onSetReversed = {},
                            onSetSmoothSlowMo = { disabledTo = it },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("speed_smooth_slowmo_switch").assertDoesNotExist()
        composeRule.onNodeWithTag("speed_smooth_slowmo_disable_button").assertIsDisplayed().performClick()
        assertEquals(false, disabledTo)
    }

    @Test
    fun `M05 color grading tabs expose basic sliders, interactive wheels, and tone curves`() {
        var latestAdjustments: ColorAdjustments? = null
        val clip = VideoClip(id = "c1", sourceId = "main", originId = "c1", srcStartMs = 0L, srcEndMs = 4_000L)
        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        ColorGradingPanelContent(
                            clip = clip,
                            enabled = true,
                            onSetAdjustments = { latestAdjustments = it },
                            onImportLutClick = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Default BASIC tab
        composeRule.onNodeWithTag("grade_tab_basic").assertIsDisplayed()
        composeRule.onNodeWithTag("grade_exposure").assertIsDisplayed()

        // WHEELS tab
        composeRule.onNodeWithTag("grade_tab_wheels").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("grade_wheel_shadows").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("grade_wheel_midtones").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("grade_wheel_highlights").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("grade_wheel_luma_shadows")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.4f) }
        composeRule.waitForIdle()
        assertNotNull(latestAdjustments)
        assertEquals(0.4f, latestAdjustments!!.wheels.shadows.luminance, 0.05f)

        // CURVES tab
        composeRule.onNodeWithTag("grade_tab_curves").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("grade_curve_ch_LUMA").assertIsDisplayed()
        composeRule.onNodeWithTag("grade_curve_ch_RED").assertIsDisplayed()
        composeRule.onNodeWithTag("grade_curve_ch_GREEN").assertIsDisplayed()
        composeRule.onNodeWithTag("grade_curve_ch_BLUE").assertIsDisplayed()
        composeRule.onNodeWithTag("grade_curve_canvas").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("grade_curve_reset_channel").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("grade_curve_reset_all").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `M06 ExportEditedVideo warns on Media3 fallback transitions, supports dismiss and confirm`() = runTest(testDispatcher) {
        val project = DubbingProject(
            id = "p_m06",
            title = "TransitionProject",
            sourceUriString = "content://video/m06",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 8_000L,
            stage = ProjectStage.REVIEW_READY,
            videoClips = listOf(
                VideoClip(id = "c1", sourceId = "main", originId = "c1", srcStartMs = 0L, srcEndMs = 4_000L),
                VideoClip(
                    id = "c2",
                    sourceId = "main",
                    originId = "c2",
                    srcStartMs = 4_000L,
                    srcEndMs = 8_000L,
                    transitionIn = ClipTransition(kind = TransitionKind.CROSSFADE, durationMs = 500L),
                ),
            ),
        )
        val repo = EditFakeDubbingRepository(listOf(project))
        val vm = DubbingStudioViewModel("p_m06", repo, FakeModelCatalogRepository(ready = true))
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onEvent(DubbingStudioUiEvent.ExportEditedVideo)
        advanceUntilIdle()
        val warning = vm.uiState.value.pendingExportWarning
        assertNotNull("Expected export capability warning when Media3 fallback lacks transitions", warning)
        assertTrue(warning!!.hasWarnings)
        assertFalse("Export must not start until warning confirmed", repo.exportedCount > 0)

        vm.onEvent(DubbingStudioUiEvent.DismissExportWarning)
        advanceUntilIdle()
        assertNull(vm.uiState.value.pendingExportWarning)
        assertEquals(0, repo.exportedCount)

        vm.onEvent(DubbingStudioUiEvent.ExportEditedVideo)
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.pendingExportWarning)

        vm.onEvent(DubbingStudioUiEvent.ConfirmExportWithWarnings)
        advanceUntilIdle()
        assertNull(vm.uiState.value.pendingExportWarning)
        assertEquals(1, repo.exportedCount)
        collector.cancel()
    }
}
