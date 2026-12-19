package com.nexo.transvideo.feature.settings.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.feature.settings.api.AppAboutInfo
import com.nexo.transvideo.feature.settings.api.AppSettings
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import com.nexo.transvideo.feature.settings.api.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "vi-w960dp-h540dp-land")
class SettingsScreenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `settings screen switches themes, saves pipeline defaults, clears cache, and displays About`() {
        val repo = FakeSettingsRepository(cacheBytes = 4L * 1024L * 1024L)
        val vm = SettingsViewModel(
            settingsRepository = repo,
            aboutInfo = AppAboutInfo(
                appName = "NexoTransV",
                authorName = "Nguyen Thanh An",
                versionName = "1.0.0",
                versionCode = 1,
            ),
        )
        var navigatedBack = false
        var openedModels = false

        composeRule.setContent {
            MaterialTheme {
                SettingsScreen(
                    viewModel = vm,
                    onBack = { navigatedBack = true },
                    modelReadiness = ModelReadiness(
                        vadReady = true,
                        asrReady = true,
                        translationReady = false,
                        ttsReady = true,
                    ),
                    onManageModels = { openedModels = true },
                )
            }
        }
        composeRule.waitForIdle()

        // Models Hub button moved from Home to Settings
        composeRule.onNodeWithTag("settings_manage_models_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(openedModels)

        // Switch theme modes: Light -> Dark -> System
        composeRule.onNodeWithTag("theme_mode_light").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ThemeMode.LIGHT, repo.settings.value.themeMode)

        composeRule.onNodeWithTag("theme_mode_dark").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ThemeMode.DARK, repo.settings.value.themeMode)

        composeRule.onNodeWithTag("theme_mode_system").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ThemeMode.SYSTEM, repo.settings.value.themeMode)

        // Verify About card displays author Nguyen Thanh An & app description
        composeRule.onNodeWithTag("settings_about_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Tác giả: Nguyen Thanh An").assertIsDisplayed()

        // Verify default source language and bilingual SRT switch
        composeRule.onNodeWithTag("settings_lang_en").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(SourceLanguage.ENGLISH, repo.settings.value.defaultSourceLanguage)

        composeRule.onNodeWithTag("settings_switch_srt_bilingual").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(repo.settings.value.defaultAudioConfig.exportSrtBilingual)

        // Verify default TTS preference switch
        composeRule.onNodeWithTag("settings_tts_vieneu_turbo").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(TtsEngineKind.VIENEU_TURBO, repo.settings.value.defaultAudioConfig.ttsEngineKind)

        // Clear cache action invokes clearCache()
        composeRule.onNodeWithTag("settings_clear_cache_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(repo.cacheCleared)

        composeRule.onNodeWithTag("settings_back_button").performClick()
        composeRule.waitForIdle()
        assertEquals(true, navigatedBack)
    }

    private class FakeSettingsRepository(
        private var cacheBytes: Long = 0L,
    ) : SettingsRepository {
        override val settings = MutableStateFlow(AppSettings())
        var cacheCleared = false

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

        override suspend fun resetDefaults() {
            settings.value = AppSettings()
        }

        override fun getCacheSizeBytes(): Long = cacheBytes

        override suspend fun clearCache(): Result<Long> {
            val freed = cacheBytes
            cacheBytes = 0L
            cacheCleared = true
            return Result.success(freed)
        }
    }
}
