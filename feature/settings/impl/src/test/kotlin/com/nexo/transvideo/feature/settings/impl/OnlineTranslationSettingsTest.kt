package com.nexo.transvideo.feature.settings.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.OnlineGeminiModelOption
import com.nexo.transvideo.core.model.OnlineKiloModelOption
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import com.nexo.transvideo.core.model.SavedWorkflowPreset
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TranslationStylePreset
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.WorkflowOnlineProvider
import com.nexo.transvideo.core.model.WorkflowPresetConfig
import com.nexo.transvideo.core.model.WorkflowTranslationMode
import com.nexo.transvideo.core.translate.GeminiModelCatalogGateway
import com.nexo.transvideo.core.translate.KiloModelCatalogGateway
import com.nexo.transvideo.feature.settings.api.AppAboutInfo
import com.nexo.transvideo.feature.settings.api.AppSettings
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import com.nexo.transvideo.feature.settings.api.ThemeMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "vi-w960dp-h540dp-land")
class OnlineTranslationSettingsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `DataStoreSettingsRepository encrypts gemini api key and persists online config and style`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Main
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
        }
        val ds = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempFolder.newFolder("ds_online"), "settings_online.preferences_pb") },
        )
        val repo = DataStoreSettingsRepository(
            context = context,
            dispatchers = dispatchers,
            dataStore = ds,
            scope = scope,
        )

        assertFalse(repo.settings.first().hasGeminiApiKey)
        assertEquals("", repo.getGeminiApiKey())

        repo.setGeminiApiKey("AIzaSyTestSecretKey12345")
        val afterKey = withTimeout(3_000L) { repo.settings.first { it.hasGeminiApiKey } }
        assertTrue(afterKey.hasGeminiApiKey)
        assertEquals("AIzaSyTestSecretKey12345", repo.getGeminiApiKey())

        val models = listOf(
            OnlineGeminiModelOption(modelId = "gemini-2.5-flash-lite", displayName = "Gemini 2.5 Flash-Lite", isFreeTierFriendly = true),
            OnlineGeminiModelOption(modelId = "gemini-2.5-flash", displayName = "Gemini 2.5 Flash", isFreeTierFriendly = true),
        )
        repo.setTranslationProvider(TranslationProvider.GEMINI_API)
        repo.setCachedGeminiModels(models)
        repo.setGeminiModelId("gemini-2.5-flash")
        repo.setTranslationStylePreset(TranslationStylePreset.HISTORICAL)
        repo.setCustomStyleInstruction("Xưng ta - ngươi, gọn lời")

        val updated = withTimeout(3_000L) {
            repo.settings.first {
                it.onlineTranslation.provider == TranslationProvider.GEMINI_API &&
                    it.onlineTranslation.geminiModelId == "gemini-2.5-flash" &&
                    it.onlineTranslation.stylePreset == TranslationStylePreset.HISTORICAL &&
                    it.onlineTranslation.customStyleInstruction == "Xưng ta - ngươi, gọn lời"
            }
        }
        assertEquals(2, updated.onlineTranslation.cachedGeminiModels.size)

        repo.setGeminiApiKey("")
        val cleared = withTimeout(3_000L) { repo.settings.first { !it.hasGeminiApiKey } }
        assertFalse(cleared.hasGeminiApiKey)
        assertEquals("", repo.getGeminiApiKey())
        scope.cancel()
    }

    @Test
    fun `SettingsScreen groups offline and online models, loads free Gemini models, customizes style, and disables Firebase Beta`() {
        val repo = InMemoryOnlineSettingsRepository()
        val fakeGateway = object : GeminiModelCatalogGateway {
            override suspend fun fetchAvailableModels(
                apiKey: String,
                freeOnly: Boolean,
            ): Result<List<OnlineGeminiModelOption>> = Result.success(
                listOf(
                    OnlineGeminiModelOption(modelId = "gemini-2.5-flash-lite", displayName = "Gemini 2.5 Flash-Lite", isFreeTierFriendly = true),
                    OnlineGeminiModelOption(modelId = "gemini-2.5-flash", displayName = "Gemini 2.5 Flash", isFreeTierFriendly = true),
                )
            )
        }
        val vm = SettingsViewModel(
            settingsRepository = repo,
            aboutInfo = AppAboutInfo("NexoTransV", "Nguyen Thanh An", "2.1.0", 20),
            geminiModelCatalogGateway = fakeGateway,
        )

        composeRule.setContent {
            MaterialTheme {
                SettingsScreen(
                    viewModel = vm,
                    onBack = {},
                    modelReadiness = ModelReadiness(true, true, false, true),
                    onManageModels = {},
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Offline & Online sections visible
        composeRule.onNodeWithTag("settings_offline_models_group").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_online_models_group").performScrollTo().assertIsDisplayed()

        // 2. Enter Gemini API Key & Load free models
        composeRule.onNodeWithTag("settings_gemini_api_key_input")
            .performScrollTo()
            .performTextInput("AIzaSyDemoKey")
        composeRule.onNodeWithTag("settings_gemini_load_models_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(repo.settings.value.hasGeminiApiKey)
        assertEquals(2, repo.settings.value.onlineTranslation.cachedGeminiModels.size)
        assertEquals("gemini-2.5-flash-lite", repo.settings.value.onlineTranslation.geminiModelId)

        // 3. Scroll lower so style controls sit comfortably above any bottom snackbar, then customize style
        composeRule.onNodeWithTag("settings_firebase_ai_beta_card")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("settings_firebase_ai_beta_badge")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("settings_firebase_ai_beta_switch")
            .performScrollTo()
            .assertIsNotEnabled()

        composeRule.onNodeWithTag("settings_style_historical")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(TranslationStylePreset.HISTORICAL, repo.settings.value.onlineTranslation.stylePreset)

        composeRule.onNodeWithTag("settings_style_custom_input")
            .performScrollTo()
            .performTextInput("Giữ khẩu ngữ tự nhiên")
        composeRule.waitForIdle()
        assertEquals("Giữ khẩu ngữ tự nhiên", repo.settings.value.onlineTranslation.customStyleInstruction)
    }

    @Test
    fun `DataStoreSettingsRepository persists Kilo Free config and workflow preset CRUD`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Main
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
        }
        val ds = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempFolder.newFolder("ds_kilo_wf"), "settings_kilo_wf.preferences_pb") },
        )
        val repo = DataStoreSettingsRepository(
            context = context,
            dispatchers = dispatchers,
            dataStore = ds,
            scope = scope,
        )

        val kiloModels = listOf(
            OnlineKiloModelOption("kilo-auto/free", "Kilo Auto Free", "Auto-selected free model"),
            OnlineKiloModelOption("z-ai/glm-5:free", "GLM-5 Free", "Free general model"),
        )
        repo.setTranslationProvider(TranslationProvider.KILO_FREE)
        repo.setCachedKiloModels(kiloModels)
        repo.setKiloModelId("z-ai/glm-5:free")

        val afterKilo = withTimeout(3_000L) {
            repo.settings.first {
                it.onlineTranslation.provider == TranslationProvider.KILO_FREE &&
                    it.onlineTranslation.kiloModelId == "z-ai/glm-5:free" &&
                    it.onlineTranslation.cachedKiloModels.size == 2
            }
        }
        assertEquals(OnlineTranslationConfig.KILO_CATALOG_SOURCE, afterKilo.onlineTranslation.kiloCatalogSource)

        val customPreset = SavedWorkflowPreset(
            id = "custom_review_1",
            name = "Review Anime",
            description = "Kilo Free + Nano",
            isBuiltIn = false,
            config = WorkflowPresetConfig(
                sourceLanguage = SourceLanguage.JAPANESE,
                translationMode = WorkflowTranslationMode.ONLINE,
                onlineProvider = WorkflowOnlineProvider.KILO_FREE,
                kiloModelId = "z-ai/glm-5:free",
                stylePreset = TranslationStylePreset.STORYTELLING,
                ttsEngineKind = TtsEngineKind.VIENEU_NANO,
                exportSrt = true,
                exportSrtBilingual = true,
            ),
        )
        repo.saveWorkflowPreset(customPreset)
        val saved = withTimeout(3_000L) {
            repo.settings.first { it.savedWorkflowPresets.any { p -> p.id == "custom_review_1" } }
        }
        assertEquals("Review Anime", saved.savedWorkflowPresets.first { it.id == "custom_review_1" }.name)

        repo.renameWorkflowPreset("custom_review_1", "Review Anime Pro")
        val renamed = withTimeout(3_000L) {
            repo.settings.first { it.savedWorkflowPresets.firstOrNull { p -> p.id == "custom_review_1" }?.name == "Review Anime Pro" }
        }
        assertEquals("Review Anime Pro", renamed.savedWorkflowPresets.first { it.id == "custom_review_1" }.name)

        repo.applyWorkflowPreset(customPreset.config, presetId = customPreset.id)
        val applied = withTimeout(3_000L) {
            repo.settings.first {
                it.activeWorkflowPresetId == "custom_review_1" &&
                    it.defaultSourceLanguage == SourceLanguage.JAPANESE &&
                    it.defaultAudioConfig.ttsEngineKind == TtsEngineKind.VIENEU_NANO &&
                    it.defaultAudioConfig.exportSrtBilingual
            }
        }
        assertEquals(TranslationProvider.KILO_FREE, applied.onlineTranslation.provider)

        repo.deleteWorkflowPreset("custom_review_1")
        val deleted = withTimeout(3_000L) {
            repo.settings.first { it.savedWorkflowPresets.none { p -> p.id == "custom_review_1" } }
        }
        assertEquals(null, deleted.activeWorkflowPresetId)
        scope.cancel()
    }

    @Test
    fun `SettingsScreen supports Kilo Free keyless model refresh and workflow setup entry`() {
        val repo = InMemoryOnlineSettingsRepository()
        var workflowOpened = false
        val fakeKiloGateway = object : KiloModelCatalogGateway {
            override suspend fun fetchFreeModels(): Result<List<OnlineKiloModelOption>> = Result.success(
                listOf(
                    OnlineKiloModelOption("kilo-auto/free", "Kilo Auto Free", "Auto free"),
                    OnlineKiloModelOption("z-ai/glm-5:free", "GLM-5 Free", "GLM-5"),
                )
            )
        }
        val vm = SettingsViewModel(
            settingsRepository = repo,
            aboutInfo = AppAboutInfo("NexoTransV", "Nguyen Thanh An", "2.1.0", 21),
            kiloModelCatalogGateway = fakeKiloGateway,
        )

        composeRule.setContent {
            MaterialTheme {
                SettingsScreen(
                    viewModel = vm,
                    onBack = {},
                    modelReadiness = ModelReadiness(true, true, false, true),
                    onManageModels = {},
                    onOpenWorkflowSetup = { workflowOpened = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_workflow_setup_button").performScrollTo().performClick()
        assertTrue(workflowOpened)

        composeRule.onNodeWithTag("settings_provider_kilo_free").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(TranslationProvider.KILO_FREE, repo.settings.value.onlineTranslation.provider)

        composeRule.onNodeWithTag("settings_kilo_load_models_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(2, repo.settings.value.onlineTranslation.cachedKiloModels.size)
    }

    @Test
    fun `SettingsViewModel silently auto-refreshes stale Kilo catalog and sanitizes retired model`() {
        val repo = InMemoryOnlineSettingsRepository()
        runBlocking {
            repo.setKiloModelId("retired/old-model:free")
        }
        var fetchCalls = 0
        val fakeKiloGateway = object : KiloModelCatalogGateway {
            override suspend fun fetchFreeModels(): Result<List<OnlineKiloModelOption>> {
                fetchCalls++
                return Result.success(
                    listOf(
                        OnlineKiloModelOption("kilo-auto/free", "Kilo Auto Free", "Auto free"),
                        OnlineKiloModelOption("deepseek/deepseek-v3:free", "DeepSeek V3 Free", "DeepSeek"),
                    )
                )
            }
        }
        val vm = SettingsViewModel(
            settingsRepository = repo,
            aboutInfo = AppAboutInfo("NexoTransV", "Nguyen Thanh An", "2.1.0", 21),
            kiloModelCatalogGateway = fakeKiloGateway,
        )
        composeRule.setContent {
            MaterialTheme {
                SettingsScreen(
                    viewModel = vm,
                    onBack = {},
                    modelReadiness = ModelReadiness(true, true, false, true),
                    onManageModels = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, fetchCalls)
        assertEquals(2, repo.settings.value.onlineTranslation.cachedKiloModels.size)
        assertEquals(
            OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID,
            repo.settings.value.onlineTranslation.kiloModelId,
        )
    }

    private class InMemoryOnlineSettingsRepository : SettingsRepository {
        override val settings = MutableStateFlow(AppSettings())
        private var savedKey: String = ""

        override suspend fun setThemeMode(mode: ThemeMode) {
            settings.update { it.copy(themeMode = mode) }
        }

        override suspend fun setDefaultSourceLanguage(language: SourceLanguage) {
            settings.update { it.copy(defaultSourceLanguage = language) }
        }

        override suspend fun setDefaultTtsEngine(engine: TtsEngineKind) {
            settings.update { it.copy(defaultAudioConfig = it.defaultAudioConfig.copy(ttsEngineKind = engine)) }
        }

        override suspend fun setUseGpuIfAvailable(enabled: Boolean) {
            settings.update { it.copy(defaultAudioConfig = it.defaultAudioConfig.copy(useGpuIfAvailable = enabled)) }
        }

        override suspend fun setAutoDucking(enabled: Boolean) {
            settings.update { it.copy(defaultAudioConfig = it.defaultAudioConfig.copy(autoDucking = enabled)) }
        }

        override suspend fun setExportSrt(enabled: Boolean) {
            settings.update { it.copy(defaultAudioConfig = it.defaultAudioConfig.copy(exportSrt = enabled)) }
        }

        override suspend fun setExportSrtBilingual(enabled: Boolean) {
            settings.update { it.copy(defaultAudioConfig = it.defaultAudioConfig.copy(exportSrtBilingual = enabled)) }
        }

        override suspend fun setMaxSpeedCap(speedCap: Float) {
            settings.update { it.copy(defaultAudioConfig = it.defaultAudioConfig.copy(maxSpeedCap = speedCap)) }
        }

        override suspend fun setTranslationProvider(provider: TranslationProvider) {
            settings.update { it.copy(onlineTranslation = it.onlineTranslation.copy(provider = provider)) }
        }

        override suspend fun setGeminiModelId(modelId: String) {
            settings.update { it.copy(onlineTranslation = it.onlineTranslation.copy(geminiModelId = modelId)) }
        }

        override suspend fun setOnlyFreeGeminiModels(enabled: Boolean) {
            settings.update { it.copy(onlineTranslation = it.onlineTranslation.copy(onlyFreeModels = enabled)) }
        }

        override suspend fun setFallbackToOfflineOnError(enabled: Boolean) {
            settings.update { it.copy(onlineTranslation = it.onlineTranslation.copy(fallbackToOfflineOnError = enabled)) }
        }

        override suspend fun setCachedGeminiModels(models: List<OnlineGeminiModelOption>) {
            settings.update { it.copy(onlineTranslation = it.onlineTranslation.copy(cachedGeminiModels = models)) }
        }

        override suspend fun setTranslationStylePreset(preset: TranslationStylePreset) {
            settings.update { it.copy(onlineTranslation = it.onlineTranslation.copy(stylePreset = preset)) }
        }

        override suspend fun setCustomStyleInstruction(instruction: String) {
            settings.update { it.copy(onlineTranslation = it.onlineTranslation.copy(customStyleInstruction = instruction)) }
        }

        override suspend fun setGeminiApiKey(apiKey: String) {
            savedKey = apiKey.trim()
            settings.update {
                it.copy(
                    hasGeminiApiKey = savedKey.isNotEmpty(),
                    onlineTranslation = if (savedKey.isEmpty() && it.onlineTranslation.provider == TranslationProvider.GEMINI_API) {
                        it.onlineTranslation.copy(provider = TranslationProvider.OFFLINE_LLAMA, cachedGeminiModels = emptyList())
                    } else {
                        it.onlineTranslation
                    },
                )
            }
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
                        kiloCatalogUpdatedAtEpochMs = if (models.isEmpty()) 0L else System.currentTimeMillis(),
                    )
                )
            }
        }

        override suspend fun getGeminiApiKey(): String = savedKey

        override suspend fun resetDefaults() {
            settings.value = AppSettings(hasGeminiApiKey = savedKey.isNotEmpty(), onlineTranslation = OnlineTranslationConfig())
        }

        override fun getCacheSizeBytes(): Long = 0L

        override suspend fun clearCache(): Result<Long> = Result.success(0L)
    }
}
