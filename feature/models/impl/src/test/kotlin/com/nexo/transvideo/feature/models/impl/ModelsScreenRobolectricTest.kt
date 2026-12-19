package com.nexo.transvideo.feature.models.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.TtsModelPaths
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ModelsScreenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeModelRepo : ModelCatalogRepository {
        override val modelPacks: MutableStateFlow<List<ModelPack>> =
            MutableStateFlow(ModelCatalogDefaults.initialCatalog())
        override val readiness: MutableStateFlow<ModelReadiness> =
            MutableStateFlow(ModelReadiness(false, false, false, false))
        override val hardwareCapability: StateFlow<HardwareCapability> =
            MutableStateFlow(HardwareCapability(8, 4, 4, true, "Vulkan 1.3", "1.3.0"))

        override suspend fun refreshState() = Unit
        override suspend fun probeHardware() = Unit
        override suspend fun downloadPack(packId: String): Result<Unit> {
            modelPacks.value = modelPacks.value.map {
                if (it.id == packId) it.copy(installState = ModelInstallState.INSTALLED, downloadProgress = 1f)
                else it
            }
            return Result.success(Unit)
        }
        override fun cancelDownload(packId: String) = Unit
        override suspend fun deletePack(packId: String): Result<Unit> = Result.success(Unit)
        override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage): Result<ResolvedPhase1Models> =
            Result.failure(IllegalStateException("unused"))
        override suspend fun resolveTtsModels(preferredKind: TtsEngineKind): Result<TtsModelPaths> =
            Result.failure(IllegalStateException("unused"))
    }

    @Test
    fun `switching categories and downloading model updates UI state`() {
        val repo = FakeModelRepo()
        val vm = ModelsViewModel(repo)

        composeRule.setContent {
            MaterialTheme {
                ModelsScreen(viewModel = vm, onBack = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("model_card_${ModelCatalogDefaults.PACK_ASR_SENSEVOICE_MULTI}")
            .assertIsDisplayed()

        composeRule.onNodeWithTag("category_translation").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("download_${ModelCatalogDefaults.PACK_MT_HYMT_1_8B}")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("delete_${ModelCatalogDefaults.PACK_MT_HYMT_1_8B}")
            .assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land")
    fun `tts category shows download buttons for piper packs and import button for vieneu gguf`() {
        val repo = FakeModelRepo()
        val vm = ModelsViewModel(repo)

        composeRule.setContent {
            MaterialTheme {
                ModelsScreen(viewModel = vm, onBack = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("category_tts").performClick()
        composeRule.waitForIdle()

        val listNode = composeRule.onNodeWithTag("models_pack_list")
        val expectedTags = listOf(
            "download_${ModelCatalogDefaults.PACK_TTS_PIPER_VI}",
            "download_${ModelCatalogDefaults.PACK_TTS_PIPER_VI_VIVOS}",
            "download_${ModelCatalogDefaults.PACK_TTS_VIENEU_NANO}",
            "download_${ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO_ONNX}",
            "import_${ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO}",
        )
        expectedTags.forEach { tag ->
            listNode.performScrollToNode(hasTestTag(tag))
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
        }
    }
}
