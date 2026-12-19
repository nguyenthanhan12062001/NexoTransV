package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.speech.TtsVoiceOption
import com.nexo.transvideo.feature.dubbing.impl.studio.VoicePickerSection
import com.nexo.transvideo.feature.dubbing.impl.studio.filterAndSortVoices
import com.nexo.transvideo.feature.settings.api.AppSettings
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import com.nexo.transvideo.feature.settings.api.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land")
class VoiceFavoritesTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `filterAndSortVoices places favorites first and preserves relative order`() {
        val voices = listOf(
            TtsVoiceOption(TtsVoiceCatalog.PACK_PIPER_VIVOS, TtsEngineKind.PIPER, 0, "vivos_0", "VIVOS #0"),
            TtsVoiceOption(TtsVoiceCatalog.PACK_PIPER_VIVOS, TtsEngineKind.PIPER, 1, "vivos_1", "VIVOS #1"),
            TtsVoiceOption(TtsVoiceCatalog.PACK_PIPER_VIVOS, TtsEngineKind.PIPER, 2, "vivos_2", "VIVOS #2"),
            TtsVoiceOption(TtsVoiceCatalog.PACK_PIPER_VIVOS, TtsEngineKind.PIPER, 3, "vivos_3", "VIVOS #3"),
        )
        val favorites = setOf(
            TtsVoiceCatalog.favoriteId(TtsVoiceCatalog.PACK_PIPER_VIVOS, "vivos_1"),
            TtsVoiceCatalog.favoriteId(TtsVoiceCatalog.PACK_PIPER_VIVOS, "vivos_3"),
        )

        val prioritized = filterAndSortVoices(
            voices = voices,
            query = "",
            genderFilter = "",
            regionFilter = "",
            favoritesOnly = false,
            favoriteVoiceIds = favorites,
        )
        assertEquals(listOf("vivos_1", "vivos_3", "vivos_0", "vivos_2"), prioritized.map { it.voiceKey })

        val onlyFav = filterAndSortVoices(
            voices = voices,
            query = "",
            genderFilter = "",
            regionFilter = "",
            favoritesOnly = true,
            favoriteVoiceIds = favorites,
        )
        assertEquals(listOf("vivos_1", "vivos_3"), onlyFav.map { it.voiceKey })
    }

    @Test
    fun `VoicePickerSection toggles favorite callback and filters to favorites`() {
        val toggled = mutableListOf<String>()
        val favId = TtsVoiceCatalog.favoriteId(TtsVoiceCatalog.PACK_PIPER_VIVOS, "vivos_5")

        composeRule.setContent {
            MaterialTheme {
                VoicePickerSection(
                    installedPackIds = setOf(TtsVoiceCatalog.PACK_PIPER_VIVOS),
                    selectedEngine = TtsEngineKind.PIPER,
                    selectedPackId = TtsVoiceCatalog.PACK_PIPER_VIVOS,
                    selectedSpeakerId = 0,
                    selectedVoiceKey = "vivos_0",
                    onSelectVoice = {},
                    favoriteVoiceIds = setOf(favId),
                    onToggleFavoriteVoice = { toggled += it },
                    onManageModels = {},
                    testTagPrefix = "vp_test",
                )
            }
        }
        composeRule.waitForIdle()

        // Favorite voice appears at the top and is immediately displayed.
        composeRule.onNodeWithTag("vp_test_voice_vivos_5").assertIsDisplayed()
        composeRule.onNodeWithTag("vp_test_fav_vivos_5").performClick()
        assertEquals(listOf(favId), toggled)

        // Filtering to favorites keeps only vivos_5 visible.
        composeRule.onNodeWithTag("vp_test_filter_favorites").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vp_test_voice_vivos_5").assertIsDisplayed()
        composeRule.onNodeWithTag("vp_test_voice_vivos_0").assertDoesNotExist()
    }

    @Test
    fun `DubbingStudioViewModel toggles favorite voice through SettingsRepository`() {
        val settingsRepo = InMemorySettingsRepository()
        val vm = DubbingStudioViewModel(
            projectId = "p_fav",
            dubbingRepository = FakeDubbingRepository(emptyList()),
            modelCatalogRepository = FakeModelCatalogRepository(ready = true),
            settingsRepository = settingsRepo,
        )
        val favId = TtsVoiceCatalog.favoriteId(TtsVoiceCatalog.PACK_VIENEU_ONNX, "Ngọc Huyền")

        vm.onEvent(DubbingStudioUiEvent.ToggleFavoriteVoice(favId))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            favId in settingsRepo.settings.value.favoriteVoiceIds
        }

        vm.onEvent(DubbingStudioUiEvent.ToggleFavoriteVoice(favId))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            favId !in settingsRepo.settings.value.favoriteVoiceIds
        }
    }

    private class InMemorySettingsRepository : SettingsRepository {
        private val _settings = MutableStateFlow(AppSettings())
        override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

        override suspend fun setThemeMode(mode: ThemeMode) = Unit
        override suspend fun setDefaultSourceLanguage(language: SourceLanguage) = Unit
        override suspend fun setDefaultTtsEngine(engine: TtsEngineKind) = Unit
        override suspend fun setUseGpuIfAvailable(enabled: Boolean) = Unit
        override suspend fun setAutoDucking(enabled: Boolean) = Unit
        override suspend fun setExportSrt(enabled: Boolean) = Unit
        override suspend fun setMaxSpeedCap(speedCap: Float) = Unit
        override suspend fun toggleFavoriteVoice(voiceId: String) {
            _settings.update { cur ->
                val next = if (voiceId in cur.favoriteVoiceIds) {
                    cur.favoriteVoiceIds - voiceId
                } else {
                    cur.favoriteVoiceIds + voiceId
                }
                cur.copy(favoriteVoiceIds = next)
            }
        }
        override suspend fun resetDefaults() {
            _settings.value = AppSettings()
        }
        override fun getCacheSizeBytes(): Long = 0L
        override suspend fun clearCache(): Result<Long> = Result.success(0L)
    }
}
