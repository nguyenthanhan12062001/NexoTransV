package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProgressLogItem
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land")
class DubbingStudioRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `editing Vietnamese translation before TTS updates project segment and audio settings`() {
        val initialProject = DubbingProject(
            id = "p_studio",
            title = "Short_Review",
            sourceUriString = "",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 15_000L,
            stage = ProjectStage.REVIEW_READY,
            segments = listOf(
                DubSegment(
                    id = "seg_0",
                    index = 0,
                    startMs = 500L,
                    endMs = 3_000L,
                    sourceText = "大家好",
                    translatedText = "Chào tất cả mọi người",
                ),
            ),
        )
        val dubbingRepo = FakeDubbingRepository(listOf(initialProject))
        val modelRepo = FakeModelCatalogRepository(ready = true)
        val vm = DubbingStudioViewModel("p_studio", dubbingRepo, modelRepo)

        composeRule.setContent {
            MaterialTheme {
                DubbingStudioScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenModelsManager = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("timeline_canvas").assertIsDisplayed()
        composeRule.onNodeWithTag("inspector_edit_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("segment_edit_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_segment_text_field")
            .performTextReplacement("Xin chào các bạn nhé")
        composeRule.onNodeWithTag("edit_segment_save_button").performClick()
        composeRule.waitForIdle()

        assertEquals(
            "Xin chào các bạn nhé",
            dubbingRepo.projects.value.first().segments.first().translatedText,
        )
        composeRule.onNodeWithText("Xin chào các bạn nhé").assertIsDisplayed()

        // Open audio settings and switch TTS engine to VieNeu-TTS Turbo
        composeRule.onNodeWithTag("studio_audio_settings_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tts_engine_vieneu_turbo").performScrollTo().performClick()
        composeRule.onNodeWithTag("audio_settings_save_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(
            TtsEngineKind.VIENEU_TURBO,
            dubbingRepo.projects.value.first().audioConfig.ttsEngineKind,
        )

        // Open Speaker & Glossary dialog, add speaker & glossary entry, save
        composeRule.onNodeWithTag("studio_speakers_glossary_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("speaker_glossary_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("sg_add_speaker_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("sg_glossary_source_input").performScrollTo().performTextReplacement("AI")
        composeRule.onNodeWithTag("sg_glossary_target_input").performScrollTo().performTextReplacement("Trí tuệ nhân tạo")
        composeRule.onNodeWithTag("sg_add_term_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("sg_save_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(
            "Trí tuệ nhân tạo",
            dubbingRepo.projects.value.first().glossary.firstOrNull()?.targetTerm,
        )
    }

    @Test
    fun `live processing overlay shows active sentence, minimizes to banner, and reveals completion summary`() {
        val reviewProject = DubbingProject(
            id = "p_live",
            title = "Live_Progress_Clip",
            sourceUriString = "",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 20_000L,
            stage = ProjectStage.REVIEW_READY,
            segments = listOf(
                DubSegment(
                    id = "seg_0",
                    index = 0,
                    startMs = 500L,
                    endMs = 3_000L,
                    sourceText = "大家好",
                    translatedText = "Chào mọi người",
                    speakerLabel = "SPK_0",
                ),
                DubSegment(
                    id = "seg_1",
                    index = 1,
                    startMs = 3_500L,
                    endMs = 6_000L,
                    sourceText = "今天天气很好",
                    translatedText = "Hôm nay thời tiết rất đẹp nhé bạn",
                    speakerLabel = "SPK_1",
                    needsReview = true,
                    qualityNote = "Hơi dài",
                ),
            ),
        )
        val dubbingRepo = FakeDubbingRepository(listOf(reviewProject))
        val modelRepo = FakeModelCatalogRepository(ready = true)
        val vm = DubbingStudioViewModel("p_live", dubbingRepo, modelRepo)

        composeRule.setContent {
            MaterialTheme {
                DubbingStudioScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenModelsManager = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Emit active translation progress with current sentence + live feed log
        dubbingRepo.setProgress(
            PipelineProgress(
                phase = PipelinePhase.TRANSLATE,
                completedItems = 3,
                totalItems = 10,
                fraction = 0.65f,
                backendLabel = "Vulkan + CPU",
                message = "Đang dịch AI câu 4–10 / 10...",
                currentSourceSnippet = "你吃饭了吗？",
                currentTargetSnippet = "Bạn ăn cơm chưa?",
                recentLogs = listOf(
                    ProgressLogItem(
                        title = "Câu #3 • 00:08",
                        detail = "Chúng ta bắt đầu ngay thôi",
                        badge = "✓",
                    ),
                ),
                startedAtEpochMs = System.currentTimeMillis() - 5_000L,
            )
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("processing_overlay").assertIsDisplayed()
        composeRule.onNodeWithText("AI Translate").assertIsDisplayed()
        composeRule.onNodeWithText("65%").assertIsDisplayed()
        composeRule.onNodeWithText("你吃饭了吗？").assertIsDisplayed()
        composeRule.onNodeWithText("Bạn ăn cơm chưa?").assertIsDisplayed()
        composeRule.onNodeWithText("Câu #3 • 00:08").assertIsDisplayed()

        // Minimize to docked banner so timeline remains visible
        composeRule.onNodeWithTag("minimize_processing_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("processing_overlay").assertDoesNotExist()
        composeRule.onNodeWithTag("docked_processing_banner").assertIsDisplayed()

        // Expand back
        composeRule.onNodeWithTag("expand_processing_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("processing_overlay").assertIsDisplayed()

        // Finish progress and trigger Phase 1 analyze completion summary
        dubbingRepo.setProgress(null)
        vm.onEvent(DubbingStudioUiEvent.StartPhase1Analyze)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("completion_summary_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("summary_jump_review_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("completion_summary_banner").assertDoesNotExist()
        assertEquals("seg_1", vm.uiState.value.selectedSegmentId)
    }
}
