package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.nexo.transvideo.core.model.BuiltInWorkflowPresets
import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelCategory
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.OnlineKiloModelOption
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.SavedWorkflowPreset
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TranslationStylePreset
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.WorkflowOnlineProvider
import com.nexo.transvideo.core.model.WorkflowPresetConfig
import com.nexo.transvideo.core.model.WorkflowTranslationMode
import com.nexo.transvideo.core.speech.TtsModelPaths
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.translate.KiloModelCatalogGateway
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.impl.workflow.WorkflowSetupScreen
import com.nexo.transvideo.feature.dubbing.impl.workflow.WorkflowSetupViewModel
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import com.nexo.transvideo.feature.settings.api.AppSettings
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import com.nexo.transvideo.feature.settings.api.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "vi-w960dp-h540dp-land")
class WorkflowSetupTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `Stage 2 expandable 3-mode accordion and Smart Auto switch work cleanly`() {
        val settingsRepo = FakeWorkflowSettingsRepository()
        val catalogRepo = FakeWorkflowModelCatalogRepository(
            readiness = ModelReadiness(vadReady = true, asrReady = true, translationReady = false, ttsReady = true),
            installedPackIds = setOf(TtsVoiceCatalog.PACK_PIPER_VAIS1000, TtsVoiceCatalog.PACK_VIENEU_NANO),
        )
        val kiloGateway = object : KiloModelCatalogGateway {
            override suspend fun fetchFreeModels(): Result<List<OnlineKiloModelOption>> = Result.success(
                listOf(
                    OnlineKiloModelOption("kilo-auto/free", "Kilo Auto Free", "Auto free"),
                    OnlineKiloModelOption("z-ai/glm-5:free", "GLM-5 Free", "GLM-5"),
                )
            )
        }
        val vm = WorkflowSetupViewModel(
            projectId = null,
            settingsRepository = settingsRepo,
            modelCatalogRepository = catalogRepo,
            kiloModelCatalogGateway = kiloGateway,
        )

        composeRule.setContent {
            MaterialTheme {
                WorkflowSetupScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenModelsManager = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Navigate to Stage 2
        composeRule.onNodeWithTag("wf_stage_tab_translation").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wf_stage2_content").assertIsDisplayed()

        // Initial default is OFFLINE -> offline panel is expanded, online panel is collapsed
        assertEquals(WorkflowTranslationMode.OFFLINE, vm.uiState.value.draft.translationMode)
        composeRule.onNodeWithTag("wf_stage2_offline_panel").assertIsDisplayed()
        assertFalse(vm.uiState.value.preflight.stage2Ready)

        // Tap Online accordion header -> expands Online config (Kilo Free / Gemini / Firebase Beta)
        composeRule.onNodeWithTag("wf_stage2_mode_online").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(WorkflowTranslationMode.ONLINE, vm.uiState.value.draft.translationMode)
        assertEquals(WorkflowOnlineProvider.KILO_FREE, vm.uiState.value.draft.onlineProvider)
        composeRule.onNodeWithTag("wf_stage2_online_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("wf_stage2_kilo_config").assertIsDisplayed()
        composeRule.onNodeWithTag("wf_stage2_firebase_beta_card").performScrollTo().assertIsDisplayed()
        assertTrue(vm.uiState.value.preflight.stage2Ready)

        // Refresh Kilo Free models without any API key
        composeRule.onNodeWithTag("wf_stage2_kilo_refresh_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(2, vm.uiState.value.cachedKiloModels.size)

        // Toggle Smart Auto switch -> enters AUTO_SMART mode and expands routing panel
        composeRule.onNodeWithTag("wf_stage2_smart_auto_switch").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(WorkflowTranslationMode.AUTO_SMART, vm.uiState.value.draft.translationMode)
        composeRule.onNodeWithTag("wf_stage2_auto_panel").performScrollTo().assertIsDisplayed()
        assertTrue(vm.uiState.value.preflight.stage2Ready)
    }

    @Test
    fun `Stage 3 per-model accordion expands Piper, VieNeu Nano with cloned voices, and VieNeu Turbo settings`() {
        val settingsRepo = FakeWorkflowSettingsRepository()
        val catalogRepo = FakeWorkflowModelCatalogRepository(
            readiness = ModelReadiness(vadReady = true, asrReady = true, translationReady = true, ttsReady = true),
            installedPackIds = setOf(
                TtsVoiceCatalog.PACK_PIPER_VAIS1000,
                TtsVoiceCatalog.PACK_VIENEU_NANO,
                TtsVoiceCatalog.PACK_VIENEU_ONNX,
            ),
        )
        val fakeDubbingRepo = FakeClonedVoicesDubbingRepository(
            clonedVoices = listOf(ClonedNanoVoiceInfo(id = "clone_1", name = "Giọng Kể Chuyện Của Tôi")),
        )
        val vm = WorkflowSetupViewModel(
            projectId = null,
            settingsRepository = settingsRepo,
            modelCatalogRepository = catalogRepo,
            dubbingRepository = fakeDubbingRepo,
        )

        composeRule.setContent {
            MaterialTheme {
                WorkflowSetupScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenModelsManager = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Navigate to Stage 3
        composeRule.onNodeWithTag("wf_stage_tab_voice_tts").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wf_stage3_content").assertIsDisplayed()

        // Tap VieNeu Nano -> expands Nano panel with Nano-only flow steps & includes cloned voice in state
        composeRule.onNodeWithTag("wf_stage3_engine_vieneu_nano").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(TtsEngineKind.VIENEU_NANO, vm.uiState.value.draft.ttsEngineKind)
        composeRule.onNodeWithTag("wf_stage3_panel_vieneu_nano").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("wf_stage3_tuning_vieneu_nano").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("wf_stage3_nano_steps_24").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(24, vm.uiState.value.draft.voiceTuning.nanoSteps)
        assertEquals(1, vm.uiState.value.nanoClonedVoices.size)

        // Tap VieNeu Turbo -> switches expanded accordion to Turbo panel + Turbo-specific tuning
        composeRule.onNodeWithTag("wf_stage3_engine_vieneu_turbo").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(TtsEngineKind.VIENEU_TURBO, vm.uiState.value.draft.ttsEngineKind)
        composeRule.onNodeWithTag("wf_stage3_panel_vieneu_turbo").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("wf_stage3_tuning_vieneu_turbo").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `Built-in preset apply and custom workflow preset save, rename, delete work end to end`() {
        val settingsRepo = FakeWorkflowSettingsRepository()
        val catalogRepo = FakeWorkflowModelCatalogRepository(
            readiness = ModelReadiness(vadReady = true, asrReady = true, translationReady = true, ttsReady = true),
            installedPackIds = setOf(TtsVoiceCatalog.PACK_PIPER_VAIS1000, TtsVoiceCatalog.PACK_VIENEU_NANO),
        )
        val vm = WorkflowSetupViewModel(
            projectId = null,
            settingsRepository = settingsRepo,
            modelCatalogRepository = catalogRepo,
        )

        composeRule.setContent {
            MaterialTheme {
                WorkflowSetupScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenModelsManager = {},
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Apply built-in Kilo Free Fast preset
        composeRule.onNodeWithTag("wf_preset_${BuiltInWorkflowPresets.ID_KILO_FAST}")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(WorkflowTranslationMode.ONLINE, vm.uiState.value.draft.translationMode)
        assertEquals(WorkflowOnlineProvider.KILO_FREE, vm.uiState.value.draft.onlineProvider)
        assertEquals(TtsEngineKind.VIENEU_NANO, vm.uiState.value.draft.ttsEngineKind)

        // 2. Open Save Preset right sheet and save custom preset
        composeRule.onNodeWithTag("wf_save_preset_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wf_save_preset_name_input").performTextInput("Kịch bản Kiếm Hiệp")
        composeRule.onNodeWithTag("wf_save_preset_confirm_btn").performClick()
        composeRule.waitForIdle()

        val savedPresets = settingsRepo.settings.value.savedWorkflowPresets
        assertEquals(1, savedPresets.size)
        val createdId = savedPresets.first().id
        assertEquals("Kịch bản Kiếm Hiệp", savedPresets.first().name)

        // 3. Open Manage Presets sheet -> rename -> delete
        composeRule.onNodeWithTag("wf_manage_presets_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wf_rename_preset_$createdId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wf_rename_preset_input").performTextInput(" V2")
        composeRule.onNodeWithTag("wf_rename_preset_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(settingsRepo.settings.value.savedWorkflowPresets.first().name.contains("V2"))

        composeRule.onNodeWithTag("wf_manage_presets_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wf_delete_preset_$createdId").performClick()
        composeRule.waitForIdle()
        assertTrue(settingsRepo.settings.value.savedWorkflowPresets.isEmpty())

        // 4. Save as default writes provider + audio config to settings repository
        composeRule.onNodeWithTag("wf_save_default_button").performClick()
        composeRule.waitForIdle()
        assertEquals(TranslationProvider.KILO_FREE, settingsRepo.settings.value.onlineTranslation.provider)
        assertEquals(TtsEngineKind.VIENEU_NANO, settingsRepo.settings.value.defaultAudioConfig.ttsEngineKind)
    }

    private class FakeWorkflowSettingsRepository : SettingsRepository {
        override val settings = MutableStateFlow(AppSettings())
        private var savedKey = ""

        override suspend fun setThemeMode(mode: ThemeMode) = Unit
        override suspend fun setDefaultSourceLanguage(language: SourceLanguage) {
            settings.update { it.copy(defaultSourceLanguage = language) }
        }
        override suspend fun setDefaultTtsEngine(engine: TtsEngineKind) {
            settings.update { it.copy(defaultAudioConfig = it.defaultAudioConfig.copy(ttsEngineKind = engine)) }
        }
        override suspend fun setDefaultAudioConfig(config: DubbingAudioConfig) {
            settings.update { it.copy(defaultAudioConfig = config) }
        }
        override suspend fun setUseGpuIfAvailable(enabled: Boolean) = Unit
        override suspend fun setAutoDucking(enabled: Boolean) = Unit
        override suspend fun setExportSrt(enabled: Boolean) = Unit
        override suspend fun setExportSrtBilingual(enabled: Boolean) = Unit
        override suspend fun setMaxSpeedCap(speedCap: Float) = Unit
        override suspend fun setTranslationProvider(provider: TranslationProvider) {
            settings.update { it.copy(onlineTranslation = it.onlineTranslation.copy(provider = provider)) }
        }
        override suspend fun setKiloModelId(modelId: String) {
            settings.update { it.copy(onlineTranslation = it.onlineTranslation.copy(kiloModelId = modelId)) }
        }
        override suspend fun setCachedKiloModels(
            models: List<OnlineKiloModelOption>,
            catalogSource: String,
        ) {
            settings.update {
                it.copy(
                    onlineTranslation = it.onlineTranslation.copy(
                        cachedKiloModels = models,
                        kiloCatalogSource = catalogSource,
                    )
                )
            }
        }
        override suspend fun setGeminiApiKey(apiKey: String) {
            savedKey = apiKey.trim()
            settings.update { it.copy(hasGeminiApiKey = savedKey.isNotEmpty()) }
        }
        override suspend fun getGeminiApiKey(): String = savedKey
        override suspend fun saveWorkflowPreset(preset: SavedWorkflowPreset) {
            settings.update { cur ->
                val list = cur.savedWorkflowPresets.filterNot { it.id == preset.id } + preset
                cur.copy(savedWorkflowPresets = list, activeWorkflowPresetId = preset.id)
            }
        }
        override suspend fun renameWorkflowPreset(presetId: String, newName: String) {
            settings.update { cur ->
                cur.copy(
                    savedWorkflowPresets = cur.savedWorkflowPresets.map {
                        if (it.id == presetId) it.copy(name = newName.trim()) else it
                    }
                )
            }
        }
        override suspend fun deleteWorkflowPreset(presetId: String) {
            settings.update { cur ->
                cur.copy(
                    savedWorkflowPresets = cur.savedWorkflowPresets.filterNot { it.id == presetId },
                    activeWorkflowPresetId = if (cur.activeWorkflowPresetId == presetId) null else cur.activeWorkflowPresetId,
                )
            }
        }
        override suspend fun applyWorkflowPreset(config: WorkflowPresetConfig, presetId: String?) {
            settings.update { cur ->
                cur.copy(
                    defaultSourceLanguage = config.sourceLanguage,
                    defaultAudioConfig = config.toAudioConfig(cur.defaultAudioConfig),
                    onlineTranslation = cur.onlineTranslation.copy(
                        provider = config.toTranslationProvider(),
                        kiloModelId = config.kiloModelId,
                        geminiModelId = config.geminiModelId,
                        stylePreset = config.stylePreset,
                        customStyleInstruction = config.customStyleInstruction,
                        fallbackToOfflineOnError = config.fallbackToOfflineOnError,
                    ),
                    activeWorkflowPresetId = presetId,
                )
            }
        }
        override suspend fun resetDefaults() = Unit
        override fun getCacheSizeBytes(): Long = 0L
        override suspend fun clearCache(): Result<Long> = Result.success(0L)
    }

    private class FakeWorkflowModelCatalogRepository(
        readiness: ModelReadiness,
        installedPackIds: Set<String>,
    ) : ModelCatalogRepository {
        override val modelPacks: StateFlow<List<ModelPack>> = MutableStateFlow(
            installedPackIds.map { id ->
                ModelPack(
                    id = id,
                    title = id,
                    subtitle = "",
                    category = ModelCategory.TTS,
                    supportedLanguages = setOf(SourceLanguage.CHINESE),
                    version = "1.0",
                    sizeMb = 50,
                    files = emptyList(),
                    installState = ModelInstallState.INSTALLED,
                )
            }
        )
        override val readiness: StateFlow<ModelReadiness> = MutableStateFlow(readiness)
        override val hardwareCapability: StateFlow<HardwareCapability> = MutableStateFlow(HardwareCapability())
        override suspend fun refreshState() = Unit
        override suspend fun probeHardware() = Unit
        override suspend fun downloadPack(packId: String) = Result.success(Unit)
        override fun cancelDownload(packId: String) = Unit
        override suspend fun deletePack(packId: String) = Result.success(Unit)
        override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage) =
            Result.success(ResolvedPhase1Models("vad", "asr", "tok", "sensevoice", "mt.gguf"))
        override suspend fun resolveTtsModels(preferredKind: TtsEngineKind) =
            Result.success(TtsModelPaths(preferredKind, "dir", "m.onnx", "t.txt", "espeak"))
    }

    private class FakeClonedVoicesDubbingRepository(
        clonedVoices: List<ClonedNanoVoiceInfo>,
    ) : DubbingRepository {
        override val projects: StateFlow<List<DubbingProject>> = MutableStateFlow(emptyList())
        override val pronunciationDict: StateFlow<List<PronunciationDictEntry>> = MutableStateFlow(emptyList())
        override val nanoClonedVoices: StateFlow<List<ClonedNanoVoiceInfo>> = MutableStateFlow(clonedVoices)

        override suspend fun refreshProjects() = Unit
        override fun observeProject(projectId: String) = MutableStateFlow<DubbingProject?>(null)
        override fun observeProgress(projectId: String) = MutableStateFlow<PipelineProgress?>(null)
        override fun observeWaveform(projectId: String) = MutableStateFlow<List<Float>>(emptyList())
        override suspend fun createProjectFromVideo(
            videoUriString: String,
            title: String,
            sourceLanguage: SourceLanguage,
        ) = Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun deleteProject(projectId: String) = Result.success(Unit)
        override suspend fun runPhase1AnalyzeAndTranslate(projectId: String) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun updateSegment(projectId: String, segmentId: String, translatedText: String, isMuted: Boolean) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun mergeWithNextSegment(projectId: String, segmentId: String) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun previewSegmentTts(projectId: String, segmentId: String) =
            Result.failure<String>(UnsupportedOperationException())
        override suspend fun updateAudioConfig(projectId: String, config: DubbingAudioConfig) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun runPhase2DubAndRemux(projectId: String) =
            Result.failure<DubbingProject>(UnsupportedOperationException())
        override suspend fun exportToGallery(projectId: String) =
            Result.failure<String>(UnsupportedOperationException())
        override fun cancelActivePipeline(projectId: String) = Unit
    }
}
