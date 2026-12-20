package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.ExtractedAudioResult
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.VideoMetadata
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TtsEngineKind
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
import com.nexo.transvideo.feature.dubbing.api.NoOpPipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.impl.studio.RetranslateSelectedDialog
import com.nexo.transvideo.feature.dubbing.impl.studio.SegmentInspector
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import com.nexo.transvideo.feature.settings.api.AppSettings
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import com.nexo.transvideo.feature.settings.api.ThemeMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "vi-w960dp-h540dp-land")
class SelectiveRetranslateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `phase1 works with Gemini Online without offline GGUF and retranslateSegments only updates selected ids with surrounding context`() = runBlocking {
        val capturedRequests = mutableListOf<TranslationBatchRequest>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settingsRepo = FakeOnlineSettingsRepository(
            AppSettings(
                hasGeminiApiKey = true,
                onlineTranslation = OnlineTranslationConfig(
                    provider = TranslationProvider.GEMINI_API,
                    geminiModelId = "gemini-2.5-flash-lite",
                ),
            )
        )
        val repo = createRepo(
            backgroundScope = scope,
            settingsRepository = settingsRepo,
            onTranslate = { req ->
                capturedRequests.add(req)
                if (req.customInstruction != null) {
                    Result.success(req.sourceTexts.map { "DỊCH LẠI HAY HƠN: $it" })
                } else {
                    Result.success(req.sourceTexts.mapIndexed { idx, s -> "Bản đầu #$idx: $s" })
                }
            },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/selective",
            title = "SelectiveDemo",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        // Phase 1 succeeds even though offline translationModelPath is blank!
        val analyzed = repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()
        assertEquals(ProjectStage.REVIEW_READY, analyzed.stage)
        assertEquals(3, analyzed.segments.size)
        val seg0 = analyzed.segments[0]
        val seg1 = analyzed.segments[1]
        val seg2 = analyzed.segments[2]
        assertEquals("Bản đầu #0: 第一句", seg0.translatedText)
        assertEquals("Bản đầu #1: 第二句", seg1.translatedText)
        assertEquals("Bản đầu #2: 第三句", seg2.translatedText)

        // Select ONLY middle segment (seg1) for selective re-translation
        val retranslated = repo.retranslateSegments(
            projectId = created.id,
            segmentIds = setOf(seg1.id),
            providerOverride = TranslationProvider.GEMINI_API,
            customInstruction = "Xưng huynh - đệ",
        ).getOrThrow()

        // Non-selected lines remain completely untouched
        assertEquals("Bản đầu #0: 第一句", retranslated.segments[0].translatedText)
        assertEquals("DỊCH LẠI HAY HƠN: 第二句", retranslated.segments[1].translatedText)
        assertEquals("Bản đầu #2: 第三句", retranslated.segments[2].translatedText)

        // Surrounding lines were passed as read-only context
        val selectiveReq = capturedRequests.last()
        assertEquals(listOf("第二句"), selectiveReq.sourceTexts)
        assertEquals(TranslationProvider.GEMINI_API, selectiveReq.providerOverride)
        assertEquals("Xưng huynh - đệ", selectiveReq.customInstruction)
        assertEquals(listOf("Bản đầu #0: 第一句"), selectiveReq.surroundingContextBefore)
        assertEquals(listOf("Bản đầu #2: 第三句"), selectiveReq.surroundingContextAfter)

        scope.cancel()
    }

    @Test
    fun `long press in SegmentInspector toggles multi-select and shows action bar`() {
        val seg1 = DubSegment(id = "seg-1", index = 0, startMs = 0, endMs = 2000, sourceText = "你好", translatedText = "Xin chào")
        val seg2 = DubSegment(id = "seg-2", index = 1, startMs = 2100, endMs = 4000, sourceText = "谢谢", translatedText = "Cảm ơn", needsReview = true)
        val project = DubbingProject(
            id = "p-1",
            title = "Demo",
            sourceUriString = "content://demo",
            durationMs = 5000L,
            sourceLanguage = SourceLanguage.CHINESE,
            stage = ProjectStage.REVIEW_READY,
            segments = listOf(seg1, seg2),
        )
        var longPressedId: String? = null

        composeRule.setContent {
            MaterialTheme {
                SegmentInspector(
                    state = DubbingStudioUiState(
                        project = project,
                        inspectorTab = InspectorTab.ALL_SEGMENTS,
                        selectedSegmentId = seg1.id,
                        selectedSegmentIdsForRetranslate = setOf(seg2.id),
                    ),
                    project = project,
                    compact = false,
                    onAnalyze = {},
                    onSelectSegment = {},
                    onOpenEditSheet = {},
                    onSaveInlineEdit = { _, _ -> },
                    onUpdateSpeaker = { _, _ -> },
                    onSetSegmentSpeed = { _, _ -> },
                    onAudition = {},
                    onMergeWithNext = {},
                    onToggleMute = {},
                    onToggleMultiSelect = { longPressedId = it.id },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inspector_multiselect_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("inspector_retranslate_selected_button").assertIsDisplayed()
        composeRule.onNodeWithTag("inspector_segment_row_seg-1").performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals("seg-1", longPressedId)
    }

    @Test
    fun `RetranslateSelectedDialog lets user pick provider override and submit one-off note`() {
        var confirmedOverride: TranslationProvider? = null
        var confirmedNote: String? = null
        var showDialog by androidx.compose.runtime.mutableStateOf(false)

        composeRule.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Box(
                    modifier = androidx.compose.ui.Modifier.fillMaxSize()
                ) {
                    androidx.compose.material3.Button(
                        onClick = { showDialog = true },
                        modifier = androidx.compose.ui.Modifier.testTag("open_retranslate_dialog_btn"),
                    ) {
                        androidx.compose.material3.Text("Open")
                    }
                    if (showDialog) {
                        RetranslateSelectedDialog(
                            selectedCount = 2,
                            activeProvider = TranslationProvider.GEMINI_API,
                            hasGeminiApiKey = true,
                            onDismiss = { showDialog = false },
                            onConfirm = { provider, note ->
                                confirmedOverride = provider
                                confirmedNote = note
                                showDialog = false
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("open_retranslate_dialog_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("retranslate_selected_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("retranslate_provider_gemini").performClick()
        composeRule.onNodeWithTag("retranslate_note_input").performTextInput("Ngắn gọn hơn")
        composeRule.onNodeWithTag("retranslate_confirm_button").performClick()
        composeRule.waitForIdle()

        assertEquals(TranslationProvider.GEMINI_API, confirmedOverride)
        assertEquals("Ngắn gọn hơn", confirmedNote)
    }

    private fun createRepo(
        backgroundScope: CoroutineScope,
        settingsRepository: SettingsRepository,
        onTranslate: (TranslationBatchRequest) -> Result<List<String>>,
    ): DefaultDubbingRepository {
        val storage = JsonProjectStorage(tempFolder.newFolder("projects"))
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Default
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
        }
        val media = object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String) =
                Result.success(VideoMetadata(durationMs = 10_000L, width = 1280, height = 720, hasAudioTrack = true))

            override suspend fun extractAudio(
                videoUriString: String,
                workDir: String,
                onProgress: (Float) -> Unit,
            ) = Result.success(
                ExtractedAudioResult(
                    asrPcm16kMonoPath = "$workDir/asr.pcm",
                    mixWavPath = "$workDir/original_mix.wav",
                    mixSampleRate = 48_000,
                    durationMs = 10_000L,
                    waveformPeaks = listOf(0.2f, 0.5f),
                )
            )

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
        val vadAsr = object : VadAsrEngine {
            override suspend fun transcribe(request: VadAsrRequest): Result<List<RecognizedSpeechSegment>> =
                Result.success(
                    listOf(
                        RecognizedSpeechSegment(0L, 1_500L, "第一句"),
                        RecognizedSpeechSegment(1_800L, 3_500L, "第二句"),
                        RecognizedSpeechSegment(3_800L, 5_500L, "第三句"),
                    )
                )

            override fun cancel() = Unit
        }
        val translate = object : TranslationEngine {
            override suspend fun translateBatch(
                request: TranslationBatchRequest,
                onProgress: (Int, Int) -> Unit,
            ): Result<List<String>> = onTranslate(request)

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
        val catalog = object : ModelCatalogRepository {
            override val modelPacks: StateFlow<List<ModelPack>> = MutableStateFlow(emptyList())
            override val readiness: StateFlow<ModelReadiness> =
                MutableStateFlow(ModelReadiness(true, true, false, true))
            override val hardwareCapability: StateFlow<HardwareCapability> = MutableStateFlow(HardwareCapability())
            override suspend fun refreshState() = Unit
            override suspend fun probeHardware() = Unit
            override suspend fun downloadPack(packId: String) = Result.success(Unit)
            override fun cancelDownload(packId: String) = Unit
            override suspend fun deletePack(packId: String) = Result.success(Unit)
            override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage) =
                resolvePhase1Models(sourceLanguage, requireOfflineTranslation = true)

            override suspend fun resolvePhase1Models(
                sourceLanguage: SourceLanguage,
                requireOfflineTranslation: Boolean,
            ): Result<ResolvedPhase1Models> {
                if (requireOfflineTranslation) {
                    return Result.failure(IllegalStateException("Missing offline translator"))
                }
                return Result.success(
                    ResolvedPhase1Models("vad.onnx", "asr.onnx", "tokens.txt", "sensevoice", "")
                )
            }

            override suspend fun resolveTtsModels(preferredKind: TtsEngineKind) = Result.success(
                TtsModelPaths(
                    engineKind = TtsEngineKind.PIPER,
                    modelDir = "tts",
                    modelFile = "tts/model.onnx",
                    tokensFile = "tts/tokens.txt",
                    espeakDataDir = "tts/espeak",
                )
            )
        }
        return DefaultDubbingRepository(
            context = RuntimeEnvironment.getApplication(),
            storage = storage,
            mediaProcessor = media,
            vadAsrEngine = vadAsr,
            translationEngine = translate,
            ttsEngine = tts,
            hardwareProbe = hw,
            modelCatalog = catalog,
            dispatchers = dispatchers,
            pipelineNotifier = NoOpPipelineLifecycleNotifier,
            backgroundScope = backgroundScope,
            settingsRepository = settingsRepository,
        )
    }

    private class FakeOnlineSettingsRepository(initial: AppSettings) : SettingsRepository {
        override val settings = MutableStateFlow(initial)
        override suspend fun setThemeMode(mode: ThemeMode) = Unit
        override suspend fun setDefaultSourceLanguage(language: SourceLanguage) = Unit
        override suspend fun setDefaultTtsEngine(engine: TtsEngineKind) = Unit
        override suspend fun setUseGpuIfAvailable(enabled: Boolean) = Unit
        override suspend fun setAutoDucking(enabled: Boolean) = Unit
        override suspend fun setExportSrt(enabled: Boolean) = Unit
        override suspend fun setExportSrtBilingual(enabled: Boolean) = Unit
        override suspend fun setMaxSpeedCap(speedCap: Float) = Unit
        override suspend fun resetDefaults() = Unit
        override fun getCacheSizeBytes(): Long = 0L
        override suspend fun clearCache(): Result<Long> = Result.success(0L)
        override suspend fun getGeminiApiKey(): String = "AIza-fake-key"
    }
}
