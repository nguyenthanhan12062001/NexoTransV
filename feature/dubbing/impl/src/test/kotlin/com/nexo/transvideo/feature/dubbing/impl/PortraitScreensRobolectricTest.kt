package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.OnlineKiloModelOption
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SavedWorkflowPreset
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.WorkflowPresetConfig
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.dubbing.impl.workflow.WorkflowSetupScreen
import com.nexo.transvideo.feature.dubbing.impl.workflow.WorkflowSetupViewModel
import com.nexo.transvideo.feature.settings.api.AppSettings
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import com.nexo.transvideo.feature.settings.api.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "vi-w412dp-h915dp-port")
class PortraitScreensRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `portrait home stacks controls above full width projects grid`() {
        val sample = DubbingProject(
            id = "proj_p1",
            title = "Demo_Portrait_Clip",
            sourceUriString = "content://media/video/1",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 42_000L,
            stage = ProjectStage.REVIEW_READY,
            segments = listOf(DubSegment("s1", 0, 0L, 2_000L, "你好", "Xin chào")),
        )
        val vm = DubbingHomeViewModel(
            dubbingRepository = FakeDubbingRepository(listOf(sample)),
            modelCatalogRepository = FakeModelCatalogRepository(ready = true),
        )

        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    DubbingHomeScreen(
                        viewModel = vm,
                        onOpenStudio = {},
                        onOpenSettings = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("brand_logo_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("home_settings_button").assertIsDisplayed()
        composeRule.onNodeWithTag("create_project_button").assertIsDisplayed()
        composeRule.onNodeWithTag("import_saf_button").assertIsDisplayed()
        composeRule.onNodeWithTag("project_card_proj_p1").assertIsDisplayed()

        val createBounds = composeRule.onNodeWithTag("create_project_button").getUnclippedBoundsInRoot()
        val cardBounds = composeRule.onNodeWithTag("project_card_proj_p1").getUnclippedBoundsInRoot()
        assertTrue("Expected full-width create button, got ${createBounds.width}", createBounds.width > 250.dp)
        assertTrue("Expected readable project card width, got ${cardBounds.width}", cardBounds.width > 140.dp)
        assertTrue("Expected projects below action buttons", cardBounds.top > createBounds.bottom)
    }

    @Test
    fun `portrait workflow setup keeps buttons single line and detail full width when models missing`() {
        val vm = WorkflowSetupViewModel(
            projectId = null,
            settingsRepository = NoOpSettingsRepository(),
            modelCatalogRepository = FakeModelCatalogRepository(ready = false),
        )

        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    WorkflowSetupScreen(
                        viewModel = vm,
                        onBack = {},
                        onOpenModelsManager = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val savePreset = composeRule.onNodeWithTag("wf_save_preset_button").assertIsDisplayed()
        val stepper = composeRule.onNodeWithTag("wf_stage_stepper").assertIsDisplayed()
        val stage1 = composeRule.onNodeWithTag("wf_stage1_content").assertIsDisplayed()
        val modelsBtn = composeRule.onNodeWithTag("wf_footer_models_btn").assertIsDisplayed()
        val saveDefault = composeRule.onNodeWithTag("wf_save_default_button").assertIsDisplayed()
        val applyBtn = composeRule.onNodeWithTag("wf_apply_button").assertIsDisplayed()

        val savePresetBounds = savePreset.getUnclippedBoundsInRoot()
        val stepperBounds = stepper.getUnclippedBoundsInRoot()
        val stage1Bounds = stage1.getUnclippedBoundsInRoot()
        val modelsBtnBounds = modelsBtn.getUnclippedBoundsInRoot()
        val saveDefaultBounds = saveDefault.getUnclippedBoundsInRoot()
        val applyBounds = applyBtn.getUnclippedBoundsInRoot()

        assertTrue("Save preset button should stay single line: $savePresetBounds", savePresetBounds.width >= 56.dp && savePresetBounds.height <= 64.dp)
        assertTrue("Stage detail should sit below horizontal stepper", stage1Bounds.top >= stepperBounds.bottom - 2.dp)
        assertTrue("Stage detail should span portrait width: ${stage1Bounds.width}", stage1Bounds.width > 300.dp)
        assertTrue("Models button should stay single line: $modelsBtnBounds", modelsBtnBounds.width > 100.dp && modelsBtnBounds.height <= 64.dp)
        assertTrue("Save default button should stay single line: $saveDefaultBounds", saveDefaultBounds.width > 100.dp && saveDefaultBounds.height <= 64.dp)
        assertTrue("Apply button should span portrait width: $applyBounds", applyBounds.width > 250.dp && applyBounds.height <= 64.dp)
    }

    private class NoOpSettingsRepository : SettingsRepository {
        override val settings = MutableStateFlow(AppSettings())
        override suspend fun setThemeMode(mode: ThemeMode) = Unit
        override suspend fun setDefaultSourceLanguage(language: SourceLanguage) = Unit
        override suspend fun setDefaultTtsEngine(engine: TtsEngineKind) = Unit
        override suspend fun setDefaultAudioConfig(config: DubbingAudioConfig) = Unit
        override suspend fun setUseGpuIfAvailable(enabled: Boolean) = Unit
        override suspend fun setAutoDucking(enabled: Boolean) = Unit
        override suspend fun setExportSrt(enabled: Boolean) = Unit
        override suspend fun setExportSrtBilingual(enabled: Boolean) = Unit
        override suspend fun setMaxSpeedCap(speedCap: Float) = Unit
        override suspend fun setTranslationProvider(provider: TranslationProvider) = Unit
        override suspend fun setKiloModelId(modelId: String) = Unit
        override suspend fun setCachedKiloModels(models: List<OnlineKiloModelOption>, catalogSource: String) = Unit
        override suspend fun setGeminiApiKey(apiKey: String) = Unit
        override suspend fun getGeminiApiKey(): String = ""
        override suspend fun saveWorkflowPreset(preset: SavedWorkflowPreset) = Unit
        override suspend fun renameWorkflowPreset(presetId: String, newName: String) = Unit
        override suspend fun deleteWorkflowPreset(presetId: String) = Unit
        override suspend fun applyWorkflowPreset(config: WorkflowPresetConfig, presetId: String?) = Unit
        override suspend fun resetDefaults() = Unit
        override fun getCacheSizeBytes(): Long = 0L
        override suspend fun clearCache(): Result<Long> = Result.success(0L)
    }
}
