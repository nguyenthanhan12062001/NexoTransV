package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.ExtractedAudioResult
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.VideoMetadata
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProgressLogItem
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.RecognizedSpeechSegment
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.VadAsrRequest
import com.nexo.transvideo.core.translate.KiloApiException
import com.nexo.transvideo.core.translate.TranslationBatchRequest
import com.nexo.transvideo.core.translate.TranslationEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land")
class DubbingStudioRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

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

        // Verify compact icon action bar buttons are displayed
        composeRule.onNodeWithTag("inspector_audition_button").assertIsDisplayed()
        composeRule.onNodeWithTag("inspector_mute_button").assertIsDisplayed()

        // Collapse and re-expand left tool rail
        composeRule.onNodeWithTag("studio_rail_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_audio_settings_button").assertDoesNotExist()
        composeRule.onNodeWithTag("studio_rail_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_audio_settings_button").assertIsDisplayed()

        // Open audio & AI settings and toggle hardcoded subtitle OCR
        composeRule.onNodeWithTag("studio_audio_settings_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audio_ocr_switch").performScrollTo().performClick()
        composeRule.onNodeWithTag("audio_settings_save_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(true, dubbingRepo.projects.value.first().audioConfig.enableHardcodedSubtitleOcr)

        // Open unified Voices & Dictionaries sheet
        composeRule.onNodeWithTag("studio_speakers_glossary_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("speaker_glossary_dialog").assertIsDisplayed()

        // Default voice tab: verify glossary tab is removed, check model-aware tuning card
        composeRule.onNodeWithTag("vd_tab_glossary").assertDoesNotExist()
        composeRule.onNodeWithTag("vd_tab_default").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("voice_tuning_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vt_piper_noise_scale_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vt_vieneu_temperature_slider").assertDoesNotExist()

        // Switch TTS engine fallback chip to VieNeu-TTS Turbo -> tuning sliders adapt
        composeRule.onNodeWithTag("default_voice_fallback_vieneu_turbo").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(
            TtsEngineKind.VIENEU_TURBO,
            dubbingRepo.projects.value.first().audioConfig.ttsEngineKind,
        )
        composeRule.onNodeWithTag("vt_vieneu_temperature_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vt_piper_noise_scale_slider").assertDoesNotExist()
        val firstVieNeuVoiceKey = com.nexo.transvideo.core.speech.TtsVoiceCatalog
            .voicesForPack(com.nexo.transvideo.core.speech.TtsVoiceCatalog.PACK_VIENEU_ONNX)
            .first().voiceKey
        composeRule.onNodeWithTag("default_voice_preview_$firstVieNeuVoiceKey")
            .performScrollTo()
            .assertIsDisplayed()

        // Speakers tab
        composeRule.onNodeWithTag("vd_tab_speakers").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sg_add_speaker_button").performScrollTo().performClick()

        // Pronunciation dictionary tab
        composeRule.onNodeWithTag("vd_tab_pron").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pron_source_input").performScrollTo().performTextReplacement("API")
        composeRule.onNodeWithTag("pron_replacement_input").performScrollTo().performTextReplacement("ây pi ai")
        composeRule.onNodeWithTag("pron_add_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pron_preview_0").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("sg_save_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(
            "ây pi ai",
            dubbingRepo.pronunciationDict.value.firstOrNull()?.replacement,
        )

        // Open Subtitles & Export sheet and toggle bilingual SRT + export standalone SRT
        composeRule.onNodeWithTag("studio_subtitle_export_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("subtitles_export_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("export_srt_bilingual_switch").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(true, dubbingRepo.projects.value.first().audioConfig.exportSrtBilingual)
        composeRule.onNodeWithTag("export_srt_now_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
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

    @Test
    fun `kilo quota exhaustion reveals quick-switch banner opening workflow setup`() {
        val project = DubbingProject(
            id = "p_quota",
            title = "Quota_Clip",
            sourceUriString = "",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 10_000L,
            stage = ProjectStage.CREATED,
        )
        val failingRepo = FakeDubbingRepository(
            initialProjects = listOf(project),
            phase1Result = Result.failure(
                KiloApiException(
                    httpCode = 429,
                    errorCode = "kilo_free_quota_exhausted",
                    isQuotaExhausted = true,
                    isTransient = false,
                    retryAfterSeconds = 45L,
                    message = "Kilo Free đã hết hạn mức miễn phí trong giờ này.",
                )
            )
        )
        val modelRepo = FakeModelCatalogRepository(ready = true)
        val vm = DubbingStudioViewModel("p_quota", failingRepo, modelRepo)
        var workflowOpened = false

        composeRule.setContent {
            MaterialTheme {
                DubbingStudioScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenModelsManager = {},
                    onOpenWorkflowSetup = { workflowOpened = true },
                )
            }
        }
        composeRule.waitForIdle()

        vm.onEvent(DubbingStudioUiEvent.StartPhase1Analyze)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("kilo_quota_notice_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("quota_banner_retry_button").assertIsDisplayed()
        composeRule.onNodeWithTag("quota_banner_switch_provider_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(workflowOpened)
        composeRule.onNodeWithTag("kilo_quota_notice_banner").assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `inline text edit Enter and dialog Save persist cleanly via real JsonProjectStorage without crashing`() {
        val projectsDir = tempFolder.newFolder("studio_real_edit")
        val storage = JsonProjectStorage(projectsDir)
        val initialProject = DubbingProject(
            id = "p_real_edit",
            title = "Real_Edit_Clip",
            sourceUriString = "",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 12_000L,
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
            ),
        )
        storage.saveProject(initialProject)

        val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val realRepo = createRealRepo(storage, bgScope)
        runBlocking { realRepo.refreshProjects() }
        val modelRepo = FakeModelCatalogRepository(ready = true)
        val vm = DubbingStudioViewModel("p_real_edit", realRepo, modelRepo)

        try {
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

            // 1. Inline edit + IME Done (must commit once without JsonProjectStorage race)
            composeRule.onNodeWithTag("inspector_inline_text_field").performTextReplacement("Chào cả nhà")
            composeRule.onNodeWithTag("inspector_inline_text_field").performImeAction()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                realRepo.projects.value.firstOrNull()?.segments?.firstOrNull()?.translatedText == "Chào cả nhà"
            }
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(1_000L)

            // 2. Inline edit + hardware Enter key
            composeRule.onNodeWithTag("inspector_inline_text_field").performTextReplacement("Chào buổi sáng")
            composeRule.onNodeWithTag("inspector_inline_text_field").performKeyInput {
                pressKey(Key.Enter)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                realRepo.projects.value.firstOrNull()?.segments?.firstOrNull()?.translatedText == "Chào buổi sáng"
            }
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(1_000L)

            // 3. Expand to SegmentEditDialog, toggle speaker + click Save (also verifies no race with speaker update)
            composeRule.onNodeWithTag("inspector_edit_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("segment_edit_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("edit_segment_text_field").performTextReplacement("Hẹn gặp lại nhé")
            composeRule.onNodeWithTag("edit_segment_speaker_SPK_1").performScrollTo().performClick()
            composeRule.onNodeWithTag("edit_segment_save_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                val seg = realRepo.projects.value.firstOrNull()?.segments?.firstOrNull()
                seg?.translatedText == "Hẹn gặp lại nhé" && seg.speakerLabel == "SPK_1"
            }
            composeRule.waitForIdle()
            assertEquals(null, vm.uiState.value.editingSegmentId)
            assertEquals(false, vm.uiState.value.isSavingSegmentEdit)
            composeRule.onNodeWithTag("segment_edit_dialog").assertDoesNotExist()

            // 4. Open SegmentEditDialog again and submit via hardware Enter key
            composeRule.onNodeWithTag("inspector_edit_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("edit_segment_text_field").performTextReplacement("Nhấn Enter để lưu")
            composeRule.onNodeWithTag("edit_segment_text_field").performKeyInput {
                pressKey(Key.Enter)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                realRepo.projects.value.firstOrNull()?.segments?.firstOrNull()?.translatedText == "Nhấn Enter để lưu"
            }
            composeRule.waitForIdle()
            assertEquals(null, vm.uiState.value.editingSegmentId)
            assertEquals(false, vm.uiState.value.isSavingSegmentEdit)

            val persisted = JsonProjectStorage(projectsDir).loadAllProjects().first()
            assertEquals("Nhấn Enter để lưu", persisted.segments.first().translatedText)
            assertEquals("SPK_1", persisted.segments.first().speakerLabel)
        } finally {
            bgScope.cancel()
        }
    }

    @Test
    fun `switching segments while editing inline commits to original segment cleanly without leaking`() {
        val projectsDir = tempFolder.newFolder("studio_switch_seg")
        val storage = JsonProjectStorage(projectsDir)
        val initialProject = DubbingProject(
            id = "p_switch",
            title = "Switch_Clip",
            sourceUriString = "",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 12_000L,
            stage = ProjectStage.REVIEW_READY,
            segments = listOf(
                DubSegment("seg_0", 0, 500L, 3_000L, "你好", "Xin chào", speakerLabel = "SPK_0"),
                DubSegment("seg_1", 1, 3_500L, 6_000L, "再见", "Tạm biệt", speakerLabel = "SPK_0"),
            ),
        )
        storage.saveProject(initialProject)

        val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val realRepo = createRealRepo(storage, bgScope)
        runBlocking { realRepo.refreshProjects() }
        val vm = DubbingStudioViewModel("p_switch", realRepo, FakeModelCatalogRepository(ready = true))

        try {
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

            composeRule.onNodeWithTag("inspector_inline_text_field").performTextReplacement("Chào bạn mới")
            composeRule.waitForIdle()
            // Switch to seg_1 while seg_0 inline field still has uncommitted draft
            vm.onEvent(DubbingStudioUiEvent.SelectSegment("seg_1", seekToSegment = false))
            composeRule.waitForIdle()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                val segs = realRepo.projects.value.firstOrNull()?.segments.orEmpty()
                segs.getOrNull(0)?.translatedText == "Chào bạn mới"
            }
            composeRule.waitForIdle()

            val segs = JsonProjectStorage(projectsDir).loadAllProjects().first().segments
            assertEquals("Chào bạn mới", segs[0].translatedText)
            assertEquals("Tạm biệt", segs[1].translatedText)
        } finally {
            bgScope.cancel()
        }
    }

    private fun createRealRepo(
        storage: JsonProjectStorage,
        backgroundScope: CoroutineScope,
    ): DefaultDubbingRepository {
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
            override val main: CoroutineDispatcher = Dispatchers.Main
        }
        val media = object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String) =
                Result.success(VideoMetadata(12_000L, 1280, 720, true))
            override suspend fun extractAudio(videoUriString: String, workDir: String, onProgress: (Float) -> Unit) =
                Result.success(ExtractedAudioResult("$workDir/asr.pcm", "$workDir/mix.wav", 48_000, 12_000L, listOf(0.5f)))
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
            override suspend fun remuxVideoWithAudio(
                videoUriString: String,
                mixedAudioWavPath: String,
                outputMp4Path: String,
                onProgress: (Float) -> Unit,
            ) = Result.success(outputMp4Path)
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
                Result.success(TtsSynthesisResult(request.outputWavPath, 22_050, 1_000L, "Piper"))
            override fun cancel() = Unit
            override fun release() = Unit
        }
        val hw = object : HardwareProbeGateway {
            override suspend fun probe() = Result.success(HardwareCapability())
        }
        return DefaultDubbingRepository(
            context = RuntimeEnvironment.getApplication(),
            storage = storage,
            mediaProcessor = media,
            vadAsrEngine = vad,
            translationEngine = tr,
            ttsEngine = tts,
            hardwareProbe = hw,
            modelCatalog = FakeModelCatalogRepository(ready = true),
            dispatchers = dispatchers,
            backgroundScope = backgroundScope,
        )
    }
}
