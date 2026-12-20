package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.ExtractedAudioResult
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.VideoMetadata
import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.NanoVoiceCloneRequest
import com.nexo.transvideo.core.speech.RecognizedSpeechSegment
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsModelPaths
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.VadAsrRequest
import com.nexo.transvideo.core.speech.vieneu.VieNeuVoiceStore
import com.nexo.transvideo.core.translate.TranslationBatchRequest
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.dubbing.api.NoOpPipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.impl.studio.sheets.VoicesAndDictSheet
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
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
@Config(sdk = [36])
class NanoVoiceCloningFeatureTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `repository enroll rename delete and preview enforce Nano-only voice cloning`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val seenSynthesis = mutableListOf<TtsSynthesizeRequest>()
        var nanoInstalled = false
        val context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "vieneu_nano_clones").deleteRecursively()

        val fakeTts = object : TtsEngine {
            override suspend fun synthesizeToWave(request: TtsSynthesizeRequest): Result<TtsSynthesisResult> {
                seenSynthesis.add(request)
                File(request.outputWavPath).apply {
                    parentFile?.mkdirs()
                    writeBytes(ByteArray(128))
                }
                return Result.success(TtsSynthesisResult(request.outputWavPath, 24_000, 1_000L, "Nano"))
            }

            override suspend fun enrollNanoClonedVoice(request: NanoVoiceCloneRequest): Result<ClonedNanoVoiceInfo> {
                val rec = VieNeuVoiceStore.saveClonedVoice(
                    cloningDir = File(request.cloningDir),
                    name = request.voiceName,
                    gender = request.gender,
                    speakerEmb = FloatArray(VieNeuVoiceStore.SPEAKER_EMB_DIM) { 0.05f },
                    styleTokens = FloatArray(VieNeuVoiceStore.STYLE_LEN * VieNeuVoiceStore.STYLE_DIM) { 0.02f },
                    description = "Voice Cloning · VieNeu Nano",
                )
                return Result.success(
                    ClonedNanoVoiceInfo(
                        id = rec.id,
                        name = rec.name,
                        gender = rec.gender,
                        description = rec.description,
                        createdAtEpochMs = rec.createdAtEpochMs,
                    )
                )
            }

            override fun cancel() = Unit
            override fun release() = Unit
        }

        val repo = DefaultDubbingRepository(
            context = context,
            storage = JsonProjectStorage(tempFolder.newFolder("projects")),
            mediaProcessor = stubMediaProcessor(),
            vadAsrEngine = stubVad(),
            translationEngine = stubTranslator(),
            ttsEngine = fakeTts,
            hardwareProbe = object : HardwareProbeGateway {
                override suspend fun probe() = Result.success(HardwareCapability())
            },
            modelCatalog = stubCatalog(isNanoInstalled = { nanoInstalled }),
            dispatchers = testDispatchers(),
            pipelineNotifier = NoOpPipelineLifecycleNotifier,
            backgroundScope = scope,
        )

        val audioFile = File(tempFolder.root, "sample.wav").apply { writeBytes(ByteArray(64)) }

        // 1. Fails cleanly when VieNeu Nano pack is NOT installed (even though Turbo/Piper may be available)
        val blocked = repo.enrollNanoClonedVoice(audioFile.absolutePath, "Giọng Của Tôi", "Nam")
        assertTrue(blocked.isFailure)
        assertTrue(blocked.exceptionOrNull()?.message.orEmpty().contains("VieNeu"))

        // 2. Succeeds once VieNeu Nano pack is installed
        nanoInstalled = true
        val created = repo.enrollNanoClonedVoice(audioFile.absolutePath, "Giọng Của Tôi", "Nam").getOrThrow()
        assertEquals("Giọng Của Tôi", created.name)
        assertEquals(1, repo.nanoClonedVoices.value.size)
        assertEquals(created.id, repo.nanoClonedVoices.value.first().id)

        // 3. Assign cloned voice to project and verify preview forwards cloningDir + clone:<id>
        val proj = repo.createProjectFromVideo("content://media/video/clone", "CloneDemo", SourceLanguage.CHINESE).getOrThrow()
        val updatedCfg = proj.audioConfig.copy(
            ttsEngineKind = TtsEngineKind.VIENEU_NANO,
            ttsPackId = TtsVoiceCatalog.PACK_VIENEU_NANO,
            speakerId = 0,
            voiceKey = created.voiceKey,
        )
        repo.updateAudioConfig(proj.id, updatedCfg).getOrThrow()
        repo.previewVoiceTts(
            projectId = proj.id,
            packId = TtsVoiceCatalog.PACK_VIENEU_NANO,
            engineKind = TtsEngineKind.VIENEU_NANO,
            speakerId = 0,
            voiceKey = created.voiceKey,
            sampleText = "Xin chào mọi người",
            audioConfig = updatedCfg,
        ).getOrThrow()
        assertEquals(1, seenSynthesis.size)
        assertEquals(created.voiceKey, seenSynthesis.first().voiceKey)
        assertTrue(seenSynthesis.first().cloningDir.endsWith("vieneu_nano_clones"))

        // 4. Rename updates name while preserving voiceKey
        repo.renameNanoClonedVoice(created.id, "MC Đọc Truyện").getOrThrow()
        assertEquals("MC Đọc Truyện", repo.nanoClonedVoices.value.first().name)
        assertEquals(created.voiceKey, repo.nanoClonedVoices.value.first().voiceKey)

        // 5. Delete removes voice and resets project voiceKey fallback to Nano preset
        repo.deleteNanoClonedVoice(created.id).getOrThrow()
        assertTrue(repo.nanoClonedVoices.value.isEmpty())
        val afterDeleteProj = repo.projects.value.first { it.id == proj.id }
        assertFalse(TtsVoiceCatalog.isClonedVoiceKey(afterDeleteProj.audioConfig.voiceKey))

        scope.cancel()
    }

    @Test
    fun `VoicesAndDictSheet shows clone UI only for VieNeu Nano and supports renaming cloned voices`() {
        val initialClone = ClonedNanoVoiceInfo(
            id = "demo_clone_1",
            name = "Giọng Kể Chuyện",
            gender = "Nam",
            description = "Voice Cloning · VieNeu Nano",
        )
        var clonedList by mutableStateOf(listOf(initialClone))
        var renamedPair: Pair<String, String>? = null
        var deletedId: String? = null

        composeRule.setContent {
            MaterialTheme {
                ProvideNexoColors(isDark = true) {
                    VoicesAndDictSheet(
                        audioConfig = DubbingAudioConfig(
                            ttsEngineKind = TtsEngineKind.VIENEU_NANO,
                            ttsPackId = TtsVoiceCatalog.PACK_VIENEU_NANO,
                            voiceKey = initialClone.voiceKey,
                        ),
                        installedTtsPackIds = setOf(
                            TtsVoiceCatalog.PACK_VIENEU_NANO,
                            TtsVoiceCatalog.PACK_VIENEU_ONNX,
                            TtsVoiceCatalog.PACK_PIPER_VIVOS,
                        ),
                        nanoClonedVoices = clonedList,
                        knownSpeakerLabels = listOf("SPK_0"),
                        initialProfiles = emptyList(),
                        initialPronunciationDict = emptyList(),
                        previewingKey = null,
                        onDismiss = {},
                        onSelectDefaultVoice = { _, _, _, _ -> },
                        onRenameNanoClonedVoice = { id, newName ->
                            renamedPair = id to newName
                            clonedList = clonedList.map { if (it.id == id) it.copy(name = newName) else it }
                        },
                        onDeleteNanoClonedVoice = { id ->
                            deletedId = id
                            clonedList = clonedList.filterNot { it.id == id }
                        },
                        onUpdateVoiceTuning = {},
                        onPreviewVoice = { _, _, _ -> },
                        onPreviewPronunciation = { _, _ -> },
                        onSaveSpeakerProfile = {},
                        onSavePronunciationDict = {},
                        onImportDictionaryJson = { _, _ -> },
                        onManageModels = {},
                        onShowMessage = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // VieNeu Nano tab is active: Clone card/button and cloned voice MUST be visible
        composeRule.onNodeWithTag("default_voice_nano_clone_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("default_voice_nano_clone_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("default_voice_voice_clone:demo_clone_1").performScrollTo().assertIsDisplayed()

        // Rename the cloned Nano voice via Rename dialog
        composeRule.onNodeWithTag("default_voice_rename_clone:demo_clone_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nano_rename_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("nano_rename_name_input").performTextClearance()
        composeRule.onNodeWithTag("nano_rename_name_input").performTextInput("Giọng Mới Của Tôi")
        composeRule.onNodeWithTag("nano_rename_confirm_button").performClick()
        composeRule.waitForIdle()

        assertEquals("demo_clone_1" to "Giọng Mới Của Tôi", renamedPair)
        composeRule.onNodeWithText("Giọng Mới Của Tôi  (Nam)").assertIsDisplayed()

        // Switch to VieNeu Turbo ONNX: Clone button and cloned voice MUST NOT exist!
        composeRule.onNodeWithTag("default_voice_pack_${TtsVoiceCatalog.PACK_VIENEU_ONNX}").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("default_voice_nano_clone_button").assertDoesNotExist()
        composeRule.onNodeWithTag("default_voice_voice_clone:demo_clone_1").assertDoesNotExist()

        // Switch to Piper VIVOS: Clone button and cloned voice MUST NOT exist!
        composeRule.onNodeWithTag("default_voice_pack_${TtsVoiceCatalog.PACK_PIPER_VIVOS}").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("default_voice_nano_clone_button").assertDoesNotExist()
        composeRule.onNodeWithTag("default_voice_voice_clone:demo_clone_1").assertDoesNotExist()

        // Switch back to VieNeu Nano and delete the cloned voice
        composeRule.onNodeWithTag("default_voice_pack_${TtsVoiceCatalog.PACK_VIENEU_NANO}").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("default_voice_delete_clone:demo_clone_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nano_delete_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("nano_delete_confirm_button").performClick()
        composeRule.waitForIdle()

        assertEquals("demo_clone_1", deletedId)
        composeRule.onNodeWithTag("default_voice_voice_clone:demo_clone_1").assertDoesNotExist()
    }

    private fun testDispatchers() = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun stubMediaProcessor() = object : MediaProcessor {
        override suspend fun readVideoMetadata(videoUriString: String) =
            Result.success(VideoMetadata(durationMs = 5_000L, width = 1280, height = 720, hasAudioTrack = true))

        override suspend fun extractAudio(
            videoUriString: String,
            workDir: String,
            onProgress: (Float) -> Unit,
        ) = Result.success(
            ExtractedAudioResult(
                asrPcm16kMonoPath = "$workDir/asr.pcm",
                mixWavPath = "$workDir/original_mix.wav",
                mixSampleRate = 48_000,
                durationMs = 5_000L,
                waveformPeaks = emptyList(),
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

        override suspend fun exportVideoToGallery(mp4Path: String, displayName: String) = Result.success("uri")

        override fun cancel() = Unit
    }

    private fun stubVad() = object : VadAsrEngine {
        override suspend fun transcribe(request: VadAsrRequest) = Result.success(emptyList<RecognizedSpeechSegment>())
        override fun cancel() = Unit
    }

    private fun stubTranslator() = object : TranslationEngine {
        override suspend fun translateBatch(request: TranslationBatchRequest, onProgress: (Int, Int) -> Unit) =
            Result.success(emptyList<String>())
        override fun cancel() = Unit
    }

    private fun stubCatalog(isNanoInstalled: () -> Boolean) = object : ModelCatalogRepository {
        override val modelPacks: StateFlow<List<ModelPack>> = MutableStateFlow(emptyList())
        override val readiness: StateFlow<ModelReadiness> = MutableStateFlow(ModelReadiness(true, true, true, true))
        override val hardwareCapability: StateFlow<HardwareCapability> = MutableStateFlow(HardwareCapability())
        override suspend fun refreshState() = Unit
        override suspend fun probeHardware() = Unit
        override suspend fun downloadPack(packId: String) = Result.success(Unit)
        override suspend fun deletePack(packId: String) = Result.success(Unit)
        override fun cancelDownload(packId: String) = Unit
        override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage) =
            Result.success(ResolvedPhase1Models("v", "a", "t", "sensevoice", "m"))
        override suspend fun resolveTtsModels(preferredKind: TtsEngineKind): Result<TtsModelPaths> =
            resolveTtsModels(preferredKind, null)
        override suspend fun resolveTtsModels(preferredKind: TtsEngineKind, preferredPackId: String?): Result<TtsModelPaths> {
            if (preferredKind == TtsEngineKind.VIENEU_NANO || preferredPackId == TtsVoiceCatalog.PACK_VIENEU_NANO) {
                return if (isNanoInstalled()) {
                    Result.success(
                        TtsModelPaths(
                            engineKind = TtsEngineKind.VIENEU_NANO,
                            modelDir = tempFolder.root.absolutePath,
                            modelFile = File(tempFolder.root, "vector_estimator.onnx").absolutePath,
                        )
                    )
                } else {
                    Result.failure(IllegalStateException("VieNeu Nano not installed"))
                }
            }
            return Result.success(
                TtsModelPaths(
                    engineKind = TtsEngineKind.PIPER,
                    modelDir = tempFolder.root.absolutePath,
                    modelFile = "model.onnx",
                )
            )
        }
    }
}
