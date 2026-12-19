package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.TtsModelPaths
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "vi-w960dp-h540dp-land")
class DubbingHomeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `home renders drafts, settings button, and navigates to studio`() {
        val sample = DubbingProject(
            id = "proj_1",
            title = "Demo_China_Clip",
            sourceUriString = "content://media/video/1",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 42_000L,
            stage = ProjectStage.REVIEW_READY,
            segments = listOf(
                DubSegment("s1", 0, 0L, 2_000L, "你好", "Xin chào"),
            ),
        )
        val dubbingRepo = FakeDubbingRepository(listOf(sample))
        val modelRepo = FakeModelCatalogRepository(ready = true)
        val vm = DubbingHomeViewModel(dubbingRepo, modelRepo)
        var openedStudioId: String? = null
        var openedSettings = false

        composeRule.setContent {
            MaterialTheme {
                DubbingHomeScreen(
                    viewModel = vm,
                    onOpenStudio = { openedStudioId = it },
                    onOpenSettings = { openedSettings = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("brand_logo_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("create_project_button").assertIsDisplayed()
        composeRule.onNodeWithTag("import_saf_button").assertIsDisplayed()
        composeRule.onNodeWithTag("project_card_proj_1").assertIsDisplayed()

        // Source language & model readiness moved out of Home into Settings
        composeRule.onNodeWithTag("manage_models_button").assertDoesNotExist()
        composeRule.onNodeWithTag("lang_chip_en").assertDoesNotExist()

        composeRule.onNodeWithTag("home_settings_button")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(true, openedSettings)

        composeRule.onNodeWithTag("project_card_proj_1").performClick()
        composeRule.waitForIdle()
        assertEquals("proj_1", openedStudioId)

        composeRule.onNodeWithTag("battery_optimization_button")
            .performScrollTo()
            .assertIsDisplayed()
    }
}

internal class FakeDubbingRepository(
    initialProjects: List<DubbingProject> = emptyList(),
    private val phase1Result: Result<DubbingProject>? = null,
) : DubbingRepository {
    override val projects = MutableStateFlow(initialProjects)
    override val pronunciationDict = MutableStateFlow<List<PronunciationDictEntry>>(emptyList())
    private val progress = MutableStateFlow<PipelineProgress?>(null)
    private val waveform = MutableStateFlow(List(120) { 0.4f })

    override fun observeProject(projectId: String): Flow<DubbingProject?> =
        projects.map { list -> list.firstOrNull { it.id == projectId } }

    override fun observeProgress(projectId: String): Flow<PipelineProgress?> = progress
    override fun observeWaveform(projectId: String): Flow<List<Float>> = waveform
    override suspend fun refreshProjects() = Unit

    fun setProgress(value: PipelineProgress?) {
        progress.value = value
    }

    override suspend fun createProjectFromVideo(
        videoUriString: String,
        title: String,
        sourceLanguage: SourceLanguage,
    ): Result<DubbingProject> = Result.failure(IllegalStateException("unused"))

    override suspend fun runPhase1AnalyzeAndTranslate(projectId: String): Result<DubbingProject> =
        phase1Result ?: Result.success(projects.value.first { it.id == projectId })

    override suspend fun updateSegment(
        projectId: String,
        segmentId: String,
        translatedText: String,
        isMuted: Boolean,
    ): Result<DubbingProject> {
        var updatedProj: DubbingProject? = null
        projects.value = projects.value.map { proj ->
            if (proj.id != projectId) proj
            else {
                proj.copy(
                    segments = proj.segments.map { seg ->
                        if (seg.id == segmentId) seg.copy(translatedText = translatedText, isMuted = isMuted)
                        else seg
                    }
                ).also { updatedProj = it }
            }
        }
        return Result.success(updatedProj!!)
    }

    override suspend fun mergeWithNextSegment(projectId: String, segmentId: String): Result<DubbingProject> =
        Result.success(projects.value.first { it.id == projectId })

    override suspend fun previewSegmentTts(projectId: String, segmentId: String): Result<String> =
        Result.failure(IllegalStateException("No audio hardware in Robolectric"))

    override suspend fun updateAudioConfig(
        projectId: String,
        config: DubbingAudioConfig,
    ): Result<DubbingProject> {
        var updatedProj: DubbingProject? = null
        projects.value = projects.value.map { proj ->
            if (proj.id != projectId) proj else proj.copy(audioConfig = config).also { updatedProj = it }
        }
        return Result.success(updatedProj!!)
    }

    override suspend fun runPhase2DubAndRemux(projectId: String): Result<DubbingProject> =
        Result.success(projects.value.first { it.id == projectId })

    override suspend fun exportToGallery(projectId: String): Result<String> = Result.success("content://gallery/1")

    override suspend fun deleteProject(projectId: String): Result<Unit> {
        projects.value = projects.value.filterNot { it.id == projectId }
        return Result.success(Unit)
    }

    override suspend fun updateSegmentSpeaker(
        projectId: String,
        segmentId: String,
        speakerLabel: String,
    ): Result<DubbingProject> {
        var updatedProj: DubbingProject? = null
        projects.value = projects.value.map { proj ->
            if (proj.id != projectId) proj
            else proj.copy(
                segments = proj.segments.map { seg ->
                    if (seg.id == segmentId) seg.copy(speakerLabel = speakerLabel) else seg
                }
            ).also { updatedProj = it }
        }
        return Result.success(updatedProj!!)
    }

    override suspend fun updateSpeakerVoiceProfile(
        projectId: String,
        profile: SpeakerVoiceProfile,
    ): Result<DubbingProject> {
        var updatedProj: DubbingProject? = null
        projects.value = projects.value.map { proj ->
            if (proj.id != projectId) proj
            else {
                val others = proj.speakerProfiles.filterNot { it.speakerLabel == profile.speakerLabel }
                proj.copy(speakerProfiles = others + profile).also { updatedProj = it }
            }
        }
        return Result.success(updatedProj!!)
    }

    override suspend fun updateGlossary(
        projectId: String,
        glossary: List<DubbingGlossaryEntry>,
    ): Result<DubbingProject> {
        var updatedProj: DubbingProject? = null
        projects.value = projects.value.map { proj ->
            if (proj.id != projectId) proj else proj.copy(glossary = glossary).also { updatedProj = it }
        }
        return Result.success(updatedProj!!)
    }

    override suspend fun updatePronunciationDict(
        entries: List<PronunciationDictEntry>,
    ): Result<List<PronunciationDictEntry>> {
        pronunciationDict.value = entries
        return Result.success(entries)
    }

    override suspend fun exportSrtToDevice(
        projectId: String,
        bilingual: Boolean?,
    ): Result<String> = Result.success("Movies/NexoTransV/$projectId.srt")

    override fun cancelActivePipeline(projectId: String) = Unit
}

internal class FakeModelCatalogRepository(
    ready: Boolean = true,
) : ModelCatalogRepository {
    override val modelPacks: StateFlow<List<ModelPack>> = MutableStateFlow(emptyList())
    override val readiness: StateFlow<ModelReadiness> = MutableStateFlow(
        ModelReadiness(ready, ready, ready, ready)
    )
    override val hardwareCapability: StateFlow<HardwareCapability> = MutableStateFlow(HardwareCapability())

    override suspend fun refreshState() = Unit
    override suspend fun probeHardware() = Unit
    override suspend fun downloadPack(packId: String): Result<Unit> = Result.success(Unit)
    override fun cancelDownload(packId: String) = Unit
    override suspend fun deletePack(packId: String): Result<Unit> = Result.success(Unit)
    override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage): Result<ResolvedPhase1Models> =
        Result.failure(IllegalStateException("unused"))
    override suspend fun resolveTtsModels(preferredKind: TtsEngineKind): Result<TtsModelPaths> =
        Result.failure(IllegalStateException("unused"))
}
