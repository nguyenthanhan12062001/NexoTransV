package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.ExtractedAudioResult
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.VideoMetadata
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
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
import com.nexo.transvideo.feature.dubbing.api.PipelineLifecycleNotifier
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.api.ResolvedPhase1Models
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
@Config(sdk = [36])
class DefaultDubbingRepositoryBackgroundTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `cancelling UI caller scope does not cancel background Phase 1 and emits completion notification`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            onVadTranscribed = { gate.await() },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/sample",
            title = "Video_Background",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val uiJob = uiScope.launch {
            repo.runPhase1AnalyzeAndTranslate(created.id)
        }

        // Wait until VAD/ASR starts and notifier received onPipelineStarted
        withTimeout(5_000L) {
            while (notifier.startedCount == 0) {
                kotlinx.coroutines.delay(10L)
            }
        }

        // Simulate user navigating away from Studio screen (ViewModel scope cancelled)
        uiScope.cancel()
        uiJob.join()

        // Release heavy step and verify background pipeline finishes cleanly and notifies success
        gate.complete(Unit)
        val finished = withTimeout(5_000L) {
            repo.observeProject(created.id).first { it?.stage == ProjectStage.REVIEW_READY }
        }
        assertEquals(ProjectStage.REVIEW_READY, finished?.stage)
        assertEquals(1, finished?.segments?.size)
        assertTrue(notifier.succeededMessages.isNotEmpty())
        assertEquals(0, notifier.failedMessages.size)
        backgroundScope.cancel()
    }

    @Test
    fun `pipeline failure emits failure notification and marks project FAILED`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            translateResult = Result.failure(IllegalStateException("Out of memory during GGUF")),
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/fail",
            title = "Video_Fail",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val res = repo.runPhase1AnalyzeAndTranslate(created.id)
        assertTrue(res.isFailure)
        assertEquals(ProjectStage.FAILED, repo.observeProject(created.id).first()?.stage)
        assertEquals(1, notifier.failedMessages.size)
        assertTrue(notifier.failedMessages.first().contains("Out of memory"))
        backgroundScope.cancel()
    }

    @Test
    fun `step 2 vad asr failure emits failure notification and marks project FAILED`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            vadResult = Result.failure(IllegalStateException("Silero VAD ORT error")),
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/vad_fail",
            title = "Video_Vad_Fail",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val res = repo.runPhase1AnalyzeAndTranslate(created.id)
        assertTrue(res.isFailure)
        val failedProj = repo.observeProject(created.id).first()
        assertEquals(ProjectStage.FAILED, failedProj?.stage)
        assertEquals("Silero VAD ORT error", failedProj?.lastError)
        assertEquals(1, notifier.failedMessages.size)
        assertTrue(notifier.failedMessages.first().contains("Silero VAD ORT error"))
        backgroundScope.cancel()
    }

    @Test
    fun `phase 1 preserves Vietnamese diacritics and supplementary emoji segments`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            vadResult = Result.success(
                listOf(RecognizedSpeechSegment(startMs = 0L, endMs = 2_500L, text = "你好 🎬"))
            ),
            translateResult = Result.success(listOf("Xin chào mọi người 🎬")),
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/unicode",
            title = "Video_Unicode",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val updated = repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()
        assertEquals(ProjectStage.REVIEW_READY, updated.stage)
        assertEquals("Xin chào mọi người 🎬", updated.segments.first().translatedText)
        backgroundScope.cancel()
    }

    @Test
    fun `deleting project while Phase 1 is active cancels cleanly and never resurrects project`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val projectsDir = tempFolder.newFolder("projects_del")
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            projectsRoot = projectsDir,
            onVadTranscribed = { gate.await() },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/delete_race",
            title = "Video_Delete",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val p1Job = launch {
            repo.runPhase1AnalyzeAndTranslate(created.id)
        }
        withTimeout(5_000L) {
            while (notifier.startedCount == 0) {
                kotlinx.coroutines.delay(10L)
            }
        }

        repo.deleteProject(created.id).getOrThrow()
        gate.complete(Unit)
        p1Job.join()

        assertTrue(repo.projects.value.none { it.id == created.id })
        assertTrue(!java.io.File(projectsDir, created.id).exists())
        backgroundScope.cancel()
    }

    @Test
    fun `calling Phase 2 while Phase 1 is running fails cleanly instead of returning Phase 1 result`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            onVadTranscribed = { gate.await() },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/conflict",
            title = "Video_Conflict",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val p1Job = launch { repo.runPhase1AnalyzeAndTranslate(created.id) }
        withTimeout(5_000L) {
            while (notifier.startedCount == 0) {
                kotlinx.coroutines.delay(10L)
            }
        }

        val p2Result = repo.runPhase2DubAndRemux(created.id)
        assertTrue(p2Result.isFailure)
        assertTrue(p2Result.exceptionOrNull()?.message?.contains("phân tích") == true)

        gate.complete(Unit)
        p1Job.join()
        backgroundScope.cancel()
    }

    @Test
    fun `piper speedOverride is not applied twice and tts output is cached across Phase 2 reruns`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stretchSpeeds = mutableListOf<Float>()
        var ttsCalls = 0
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            ttsPaths = TtsModelPaths(
                engineKind = TtsEngineKind.PIPER,
                modelDir = "/tmp",
                modelFile = "/tmp/vi.onnx",
            ),
            onTimeStretch = { stretchSpeeds.add(it) },
            onTtsSynthesize = { req ->
                ttsCalls++
                val f = java.io.File(req.outputWavPath)
                f.parentFile?.mkdirs()
                java.io.BufferedOutputStream(java.io.FileOutputStream(f)).use { bos ->
                    com.nexo.transvideo.core.media.WavFileUtil.writeMonoWavHeader(bos, 16_000, 16_000L * 2L)
                    bos.write(ByteArray(16_000 * 2))
                }
                Result.success(TtsSynthesisResult(req.outputWavPath, 16_000, 1_000L, "Piper"))
            },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/piper",
            title = "Video_Piper",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()

        // Inject speedOverride on segment 0 (slot = 3400ms, synthesized = 1000ms -> should NOT time-stretch)
        val storageField = DefaultDubbingRepository::class.java.getDeclaredField("storage").apply { isAccessible = true }
        val storage = storageField.get(repo) as JsonProjectStorage
        val proj = repo.observeProject(created.id).first()!!
        val withOverride = proj.copy(
            segments = proj.segments.map { it.copy(speedOverride = 1.4f) },
        )
        storage.saveProject(withOverride)
        repo.refreshProjects()

        repo.runPhase2DubAndRemux(created.id).getOrThrow()
        assertEquals(1, ttsCalls)
        assertTrue("Expected no post-TTS stretch for Piper speedOverride, got $stretchSpeeds", stretchSpeeds.isEmpty())

        // Second run with identical text/speed/speaker must hit content cache
        repo.runPhase2DubAndRemux(created.id).getOrThrow()
        assertEquals(1, ttsCalls)
        backgroundScope.cancel()
    }

    @Test
    fun `phase 1 resumes from asr and translation checkpoints without rerunning completed work`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val projectsDir = tempFolder.newFolder("projects_cp")
        var vadCalls = 0
        val translatedInputs = mutableListOf<String>()
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            projectsRoot = projectsDir,
            onVadTranscribed = { vadCalls++ },
            vadResult = Result.success(
                listOf(
                    RecognizedSpeechSegment(0L, 1_500L, "一"),
                    RecognizedSpeechSegment(1_500L, 3_000L, "二"),
                )
            ),
            onTranslate = { texts ->
                translatedInputs.addAll(texts)
                Result.success(texts.map { "VI:$it" })
            },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/cp",
            title = "Video_Checkpoint",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val storage = JsonProjectStorage(projectsDir)
        val audioDir = java.io.File(storage.projectDir(created.id), "audio").apply { mkdirs() }
        val expectedPcmBytes = created.durationMs * 32L
        val pcmFile = java.io.File(audioDir, "asr_16k_mono.pcm")
        java.io.RandomAccessFile(pcmFile, "rw").use { it.setLength(expectedPcmBytes) }
        val wavFile = java.io.File(audioDir, "original_mix.wav")
        java.io.RandomAccessFile(wavFile, "rw").use { it.setLength(1024L) }

        storage.saveAsrCheckpoint(
            created.id,
            AsrCheckpointData(
                sourceUriString = created.sourceUriString,
                durationMs = created.durationMs,
                sourceLanguageCode = created.sourceLanguage.code,
                segments = listOf(
                    AsrCheckpointSegment(0L, 1_500L, "一"),
                    AsrCheckpointSegment(1_500L, 3_000L, "二"),
                ),
                schemaVersion = DefaultDubbingRepository.ASR_CHECKPOINT_SCHEMA_VERSION,
                pcmBytes = expectedPcmBytes,
            ),
        )
        storage.saveTranslationCheckpoint(
            created.id,
            TranslationCheckpointData(
                sourceUriString = created.sourceUriString,
                durationMs = created.durationMs,
                sourceLanguageCode = created.sourceLanguage.code,
                segmentCount = 2,
                translatedByIndex = mapOf(0 to "VI:cached_one"),
            ),
        )

        val finished = repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()
        assertEquals(0, vadCalls)
        assertEquals(listOf("二"), translatedInputs)
        assertEquals("VI:cached_one", finished.segments[0].translatedText)
        assertEquals("VI:二", finished.segments[1].translatedText)
        backgroundScope.cancel()
    }

    @Test
    fun `mergeWithNextSegment Option A drops muted text when merging muted and unmuted, keeps muted when both muted`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            vadResult = Result.success(
                listOf(
                    RecognizedSpeechSegment(0L, 1_000L, "音乐"),
                    RecognizedSpeechSegment(1_000L, 2_000L, "你好"),
                    RecognizedSpeechSegment(2_000L, 3_000L, "笑声"),
                    RecognizedSpeechSegment(3_000L, 4_000L, "掌声"),
                )
            ),
            translateResult = Result.success(listOf("Nhạc nền", "Xin chào", "Tiếng cười", "Vỗ tay")),
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/merge",
            title = "Video_Merge",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        val ready = repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()

        // Mute seg 0, seg 2, seg 3; keep seg 1 unmuted
        repo.updateSegment(created.id, ready.segments[0].id, "Nhạc nền", isMuted = true).getOrThrow()
        repo.updateSegment(created.id, ready.segments[2].id, "Tiếng cười", isMuted = true).getOrThrow()
        val preMerge = repo.updateSegment(created.id, ready.segments[3].id, "Vỗ tay", isMuted = true).getOrThrow()

        // Merge muted (seg 0) + unmuted (seg 1) -> drop muted text & unmute
        val afterFirstMerge = repo.mergeWithNextSegment(created.id, preMerge.segments[0].id).getOrThrow()
        assertEquals(3, afterFirstMerge.segments.size)
        assertEquals("Xin chào", afterFirstMerge.segments[0].translatedText)
        assertEquals("你好", afterFirstMerge.segments[0].sourceText)
        assertEquals(false, afterFirstMerge.segments[0].isMuted)

        // Merge muted (new seg 1) + muted (new seg 2) -> keep both texts & stay muted
        val afterSecondMerge = repo.mergeWithNextSegment(created.id, afterFirstMerge.segments[1].id).getOrThrow()
        assertEquals(2, afterSecondMerge.segments.size)
        assertEquals("Tiếng cười Vỗ tay", afterSecondMerge.segments[1].translatedText)
        assertEquals(true, afterSecondMerge.segments[1].isMuted)
        backgroundScope.cancel()
    }

    @Test
    fun `phase 2 shortens OVERFLOW segments via conciseMode LLM pass and ignores non-shorter output`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val conciseFlags = mutableListOf<Boolean>()
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            vadResult = Result.success(
                listOf(
                    RecognizedSpeechSegment(0L, 1_000L, "快走"),
                    RecognizedSpeechSegment(1_100L, 2_100L, "等等我"),
                )
            ),
            translateResult = Result.success(
                listOf(
                    "Chúng ta phải nhanh chóng rời khỏi đây ngay lập tức",
                    "Làm ơn hãy dừng lại chờ tôi một chút với nhé",
                )
            ),
            onTranslateRequest = { req ->
                conciseFlags.add(req.conciseMode)
                if (req.conciseMode) {
                    // First line is genuinely shorter (accepted); second line is longer (rejected)
                    Result.success(
                        listOf(
                            "Rời khỏi đây ngay",
                            "Làm ơn xin hãy dừng lại chờ tôi thêm một chút thời gian nữa nhé",
                        )
                    )
                } else {
                    Result.success(
                        listOf(
                            "Chúng ta phải nhanh chóng rời khỏi đây ngay lập tức",
                            "Làm ơn hãy dừng lại chờ tôi một chút với nhé",
                        )
                    )
                }
            },
            ttsPaths = TtsModelPaths(TtsEngineKind.PIPER, "/tmp", "/tmp/vi.onnx"),
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/overflow",
            title = "Video_Overflow",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()

        val completed = repo.runPhase2DubAndRemux(created.id).getOrThrow()
        assertTrue("Expected conciseMode=true call in Phase 2", conciseFlags.contains(true))
        assertEquals("Rời khỏi đây ngay", completed.segments[0].translatedText)
        assertEquals("Làm ơn hãy dừng lại chờ tôi một chút với nhé", completed.segments[1].translatedText)
        backgroundScope.cancel()
    }

    @Test
    fun `speaker profiles route distinct speakerId and referenceAudioPath during Phase 2`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val seenTtsRequests = mutableListOf<TtsSynthesizeRequest>()
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            vadResult = Result.success(
                listOf(
                    RecognizedSpeechSegment(0L, 1_500L, "你好"),
                    RecognizedSpeechSegment(1_600L, 3_000L, "再见"),
                )
            ),
            translateResult = Result.success(listOf("Xin chào", "Tạm biệt")),
            ttsPaths = TtsModelPaths(TtsEngineKind.PIPER, "/tmp", "/tmp/vi.onnx"),
            onTtsSynthesize = { req ->
                seenTtsRequests.add(req)
                Result.success(TtsSynthesisResult(req.outputWavPath, 22_050, 900L, "Piper"))
            },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/speakers",
            title = "Video_Speakers",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        val ready = repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()

        repo.updateSegmentSpeaker(created.id, ready.segments[1].id, "SPK_1").getOrThrow()
        repo.updateSpeakerVoiceProfile(
            created.id,
            com.nexo.transvideo.core.model.SpeakerVoiceProfile(
                speakerLabel = "SPK_1",
                displayName = "Nhân vật nữ",
                speakerId = 3,
                referenceAudioPath = "/tmp/ref_female.wav",
            ),
        ).getOrThrow()

        repo.runPhase2DubAndRemux(created.id).getOrThrow()
        assertEquals(2, seenTtsRequests.size)
        assertEquals(0, seenTtsRequests[0].speakerId)
        assertEquals(3, seenTtsRequests[1].speakerId)
        assertEquals("/tmp/ref_female.wav", seenTtsRequests[1].referenceAudioPath)
        backgroundScope.cancel()
    }

    @Test
    fun `untouched SPK_0 placeholder profile does not shadow project default speakerId`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val seenTtsRequests = mutableListOf<TtsSynthesizeRequest>()
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            vadResult = Result.success(
                listOf(RecognizedSpeechSegment(0L, 1_500L, "你好"))
            ),
            translateResult = Result.success(listOf("Xin chào")),
            ttsPaths = TtsModelPaths(TtsEngineKind.PIPER, "/tmp", "/tmp/vi_VN-vivos-x_low.onnx"),
            onTtsSynthesize = { req ->
                seenTtsRequests.add(req)
                Result.success(TtsSynthesisResult(req.outputWavPath, 22_050, 900L, "Piper"))
            },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/shadow",
            title = "Video_Shadow",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()

        // Default voice set to speakerId = 12 with explicit tuning
        val tuning = com.nexo.transvideo.core.model.VoiceTuningParams(
            speed = 1.15f,
            pitchSemitones = 2.0f,
            noiseScale = 0.55f,
            noiseScaleW = 0.9f,
        )
        repo.updateAudioConfig(
            created.id,
            created.audioConfig.copy(
                ttsEngineKind = TtsEngineKind.PIPER,
                ttsPackId = "tts_piper_vi_vivos",
                speakerId = 12,
                voiceKey = "vivos_12",
                voiceTuning = tuning,
            ),
        ).getOrThrow()

        // Save untouched SPK_0 placeholder (no explicit voice override)
        repo.updateSpeakerVoiceProfile(
            created.id,
            com.nexo.transvideo.core.model.SpeakerVoiceProfile(
                speakerLabel = "SPK_0",
                displayName = "SPK_0",
                speakerId = 0,
            ),
        ).getOrThrow()

        repo.runPhase2DubAndRemux(created.id).getOrThrow()
        assertEquals(1, seenTtsRequests.size)
        assertEquals(12, seenTtsRequests[0].speakerId)
        assertEquals("vivos_12", seenTtsRequests[0].voiceKey)
        assertEquals(2.0f, seenTtsRequests[0].pitchSemitones, 0.001f)
        assertEquals(0.55f, seenTtsRequests[0].noiseScale, 0.001f)
        assertEquals(0.9f, seenTtsRequests[0].noiseScaleW, 0.001f)
        backgroundScope.cancel()
    }

    @Test
    fun `previewVoiceTts and previewPronunciationTts cache WAVs and invalidate when tuning changes`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        java.io.File(context.cacheDir, "tts_preview_cache").deleteRecursively()

        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val seenRequests = mutableListOf<TtsSynthesizeRequest>()
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            ttsPaths = TtsModelPaths(TtsEngineKind.PIPER, "/tmp", "/tmp/vi_VN-vivos-x_low.onnx"),
            onTtsSynthesize = { req ->
                seenRequests.add(req)
                val f = java.io.File(req.outputWavPath)
                f.parentFile?.mkdirs()
                java.io.BufferedOutputStream(java.io.FileOutputStream(f)).use { bos ->
                    com.nexo.transvideo.core.media.WavFileUtil.writeMonoWavHeader(bos, 16_000, 160L)
                    bos.write(ByteArray(160))
                }
                Result.success(TtsSynthesisResult(req.outputWavPath, 16_000, 50L, "Piper"))
            },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/preview_cache",
            title = "Video_Cache",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val baseTuning = com.nexo.transvideo.core.model.VoiceTuningParams(
            speed = 1.0f,
            pitchSemitones = 0f,
            temperature = 0.8f,
        )
        val baseConfig = created.audioConfig.copy(
            ttsEngineKind = TtsEngineKind.PIPER,
            ttsPackId = "tts_piper_vi_vivos",
            speakerId = 7,
            voiceKey = "vivos_7",
            voiceTuning = baseTuning,
        )
        val firstPath = repo.previewVoiceTts(
            projectId = created.id,
            packId = "tts_piper_vi_vivos",
            engineKind = TtsEngineKind.PIPER,
            speakerId = 7,
            voiceKey = "vivos_7",
            sampleText = "Xin chào thử giọng",
            audioConfig = baseConfig,
        ).getOrThrow()
        assertEquals(1, seenRequests.size)
        assertTrue(firstPath.contains("tts_preview_cache"))

        // Identical request must return cached file without invoking TTS engine again
        val cachedPath = repo.previewVoiceTts(
            projectId = created.id,
            packId = "tts_piper_vi_vivos",
            engineKind = TtsEngineKind.PIPER,
            speakerId = 7,
            voiceKey = "vivos_7",
            sampleText = "Xin chào thử giọng",
            audioConfig = baseConfig,
        ).getOrThrow()
        assertEquals(firstPath, cachedPath)
        assertEquals(1, seenRequests.size)

        // Changing pitchSemitones must bypass cache and forward new tuning
        val pitchedConfig = baseConfig.copy(voiceTuning = baseTuning.copy(pitchSemitones = 2.5f))
        repo.previewVoiceTts(
            projectId = created.id,
            packId = "tts_piper_vi_vivos",
            engineKind = TtsEngineKind.PIPER,
            speakerId = 7,
            voiceKey = "vivos_7",
            sampleText = "Xin chào thử giọng",
            audioConfig = pitchedConfig,
        ).getOrThrow()
        assertEquals(2, seenRequests.size)
        assertEquals(2.5f, seenRequests[1].pitchSemitones, 0.001f)

        // Pronunciation preview also caches
        val p1 = repo.previewPronunciationTts(
            projectId = created.id,
            sourceText = "API",
            replacementText = "ây pi ai",
            audioConfig = baseConfig,
        ).getOrThrow()
        val p2 = repo.previewPronunciationTts(
            projectId = created.id,
            sourceText = "API",
            replacementText = "ây pi ai",
            audioConfig = baseConfig,
        ).getOrThrow()
        assertEquals(p1, p2)
        assertEquals(3, seenRequests.size)
        assertEquals("ây pi ai", seenRequests[2].text)
        backgroundScope.cancel()
    }

    @Test
    fun `vieNeu turbo skips piper VietnameseTtsNormalizer while applying user pronunciation dict`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        java.io.File(context.cacheDir, "tts_preview_cache").deleteRecursively()

        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val seenRequests = mutableListOf<TtsSynthesizeRequest>()
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            ttsPaths = TtsModelPaths(TtsEngineKind.VIENEU_TURBO, "/tmp", "/tmp/vieneu_prefill.onnx"),
            onTtsSynthesize = { req ->
                seenRequests.add(req)
                val f = java.io.File(req.outputWavPath)
                f.parentFile?.mkdirs()
                java.io.BufferedOutputStream(java.io.FileOutputStream(f)).use { bos ->
                    com.nexo.transvideo.core.media.WavFileUtil.writeMonoWavHeader(bos, 48_000, 160L)
                    bos.write(ByteArray(160))
                }
                Result.success(TtsSynthesisResult(req.outputWavPath, 48_000, 50L, "VieNeu"))
            },
        )

        repo.updatePronunciationDict(
            listOf(
                com.nexo.transvideo.core.model.PronunciationDictEntry(
                    id = "api",
                    source = "API",
                    replacement = "ây pi ai",
                )
            )
        ).getOrThrow()

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/vieneu_norm",
            title = "Video_VieNeu_Norm",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        val config = created.audioConfig.copy(
            ttsEngineKind = TtsEngineKind.VIENEU_TURBO,
            ttsPackId = "tts-vieneu-turbo-onnx-fp32",
            voiceKey = "Hải Đăng",
        )
        repo.previewVoiceTts(
            projectId = created.id,
            packId = "tts-vieneu-turbo-onnx-fp32",
            engineKind = TtsEngineKind.VIENEU_TURBO,
            speakerId = 0,
            voiceKey = "Hải Đăng",
            sampleText = "\"Giá 1.000đ, trời 25°C\" qua API",
            audioConfig = config,
        ).getOrThrow()

        assertEquals(1, seenRequests.size)
        assertEquals("\"Giá 1.000đ, trời 25°C\" qua ây pi ai", seenRequests[0].text)
        backgroundScope.cancel()
    }

    @Test
    fun `glossary and neighbor context are passed to translation engine in Phase 1`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val capturedRequests = mutableListOf<TranslationBatchRequest>()
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            vadResult = Result.success(
                listOf(
                    RecognizedSpeechSegment(0L, 1_500L, "你好"),
                    RecognizedSpeechSegment(1_600L, 3_000L, "黎明来了"),
                )
            ),
            onTranslateRequest = { req ->
                capturedRequests.add(req)
                Result.success(req.sourceTexts.map { "VI:$it" })
            },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/glossary",
            title = "Video_Glossary",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        repo.updateGlossary(
            created.id,
            listOf(com.nexo.transvideo.core.model.DubbingGlossaryEntry("黎明", "Lê Minh")),
        ).getOrThrow()

        repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()
        val ctx = capturedRequests.firstOrNull()?.lineContexts?.getOrNull(1)
        assertTrue("Expected non-null line context", ctx != null)
        assertTrue("Expected prevContext", ctx?.prevContext == "你好")
        assertTrue("Expected glossary entry", ctx?.glossary?.contains("黎明" to "Lê Minh") == true)
        assertTrue("Expected positive syllable budget", (ctx?.maxSyllables ?: 0) > 0)
        backgroundScope.cancel()
    }

    @Test
    fun `concurrent updateSegment and updateSegmentSpeaker on real JsonProjectStorage never crash or drop updates`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val projectsDir = tempFolder.newFolder("projects_concurrent")
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            projectsRoot = projectsDir,
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/concurrent",
            title = "Video_Concurrent",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        val ready = repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()
        val segId = ready.segments.first().id

        val jobs = (1..20).map { i ->
            launch(Dispatchers.IO) {
                if (i % 3 == 0) {
                    val res = repo.updateSegmentSpeaker(created.id, segId, "SPK_${i % 2}")
                    assertTrue("Speaker update $i failed: ${res.exceptionOrNull()}", res.isSuccess)
                } else {
                    val res = repo.updateSegment(created.id, segId, "Bản dịch #$i", isMuted = false)
                    assertTrue("Text update $i failed: ${res.exceptionOrNull()}", res.isSuccess)
                }
            }
        }
        jobs.forEach { it.join() }

        val persisted = JsonProjectStorage(projectsDir).loadAllProjects().firstOrNull { it.id == created.id }
        assertTrue("Expected valid persisted project on disk", persisted != null)
        assertTrue("Expected non-blank translatedText", persisted!!.segments.first().translatedText.startsWith("Bản dịch #"))
        backgroundScope.cancel()
    }

    @Test
    fun `phase 2 groups TTS synthesis by pack while keeping placements strictly chronological and caching hits`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val synthOrder = mutableListOf<String>()
        val resolveCalls = mutableListOf<Pair<TtsEngineKind, String?>>()
        var capturedPlacements: List<AudioTimelinePlacement> = emptyList()
        val packAPaths = TtsModelPaths(TtsEngineKind.PIPER, "/tmp/pack_a", "/tmp/pack_a/vi.onnx")
        val packBPaths = TtsModelPaths(TtsEngineKind.VIENEU_TURBO, "/tmp/pack_b", "/tmp/pack_b/vieneu_prefill.onnx")

        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            vadResult = Result.success(
                listOf(
                    RecognizedSpeechSegment(startMs = 0L, endMs = 2_000L, text = "一"),
                    RecognizedSpeechSegment(startMs = 2_200L, endMs = 4_200L, text = "二"),
                    RecognizedSpeechSegment(startMs = 4_400L, endMs = 6_400L, text = "三"),
                    RecognizedSpeechSegment(startMs = 6_600L, endMs = 8_600L, text = "四"),
                )
            ),
            translateResult = Result.success(listOf("Cau mot", "Cau hai", "Cau ba", "Cau bon")),
            ttsPaths = packAPaths,
            onResolveTtsModels = { kind, packId ->
                resolveCalls.add(kind to packId)
                if (packId == "pack-b" || kind == TtsEngineKind.VIENEU_TURBO) packBPaths else packAPaths
            },
            onTtsSynthesize = { req ->
                synthOrder.add("${req.modelPaths.engineKind.name}:${req.text}")
                // Write a valid minimal mono PCM16 WAV (22050 Hz, 1.0s) so second pass exercises WavFileUtil cache hit.
                val outFile = java.io.File(req.outputWavPath)
                outFile.parentFile?.mkdirs()
                val sampleRate = 22_050
                val dataBytes = sampleRate * 2 // 1000ms of mono PCM16
                val buf = java.nio.ByteBuffer.allocate(44 + dataBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                buf.put("RIFF".toByteArray(Charsets.US_ASCII))
                buf.putInt(36 + dataBytes)
                buf.put("WAVE".toByteArray(Charsets.US_ASCII))
                buf.put("fmt ".toByteArray(Charsets.US_ASCII))
                buf.putInt(16)
                buf.putShort(1) // PCM
                buf.putShort(1) // mono
                buf.putInt(sampleRate)
                buf.putInt(sampleRate * 2)
                buf.putShort(2)
                buf.putShort(16)
                buf.put("data".toByteArray(Charsets.US_ASCII))
                buf.putInt(dataBytes)
                outFile.writeBytes(buf.array())
                Result.success(TtsSynthesisResult(req.outputWavPath, sampleRate, 1_000L, req.modelPaths.engineKind.displayName))
            },
            onMixPlacements = { capturedPlacements = it },
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/group_test",
            title = "Video_Group_Test",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        val ready = repo.runPhase1AnalyzeAndTranslate(created.id).getOrThrow()
        val segs = ready.segments
        assertEquals(4, segs.size)

        // Assign alternating speakers: SPK_A (pack-a / PIPER), SPK_B (pack-b / VIENEU_TURBO)
        repo.updateSegmentSpeaker(created.id, segs[0].id, "SPK_A").getOrThrow()
        repo.updateSegmentSpeaker(created.id, segs[1].id, "SPK_B").getOrThrow()
        repo.updateSegmentSpeaker(created.id, segs[2].id, "SPK_A").getOrThrow()
        repo.updateSegmentSpeaker(created.id, segs[3].id, "SPK_B").getOrThrow()
        repo.updateSpeakerVoiceProfile(
            created.id,
            com.nexo.transvideo.core.model.SpeakerVoiceProfile(
                speakerLabel = "SPK_A",
                displayName = "Speaker A",
                ttsEngineKind = TtsEngineKind.PIPER,
                ttsPackId = "pack-a",
            ),
        ).getOrThrow()
        repo.updateSpeakerVoiceProfile(
            created.id,
            com.nexo.transvideo.core.model.SpeakerVoiceProfile(
                speakerLabel = "SPK_B",
                displayName = "Speaker B",
                ttsEngineKind = TtsEngineKind.VIENEU_TURBO,
                ttsPackId = "pack-b",
            ),
        ).getOrThrow()

        repo.runPhase2DubAndRemux(created.id).getOrThrow()

        // Synthesis must be grouped contiguously by (engineKind, packId): both PIPER first, then both VIENEU_TURBO.
        assertEquals(
            listOf(
                "PIPER:Cau mot",
                "PIPER:Cau ba",
                "VIENEU_TURBO:Cau hai",
                "VIENEU_TURBO:Cau bon",
            ),
            synthOrder,
        )
        // Each non-default (engineKind, packId) is resolved once and cached.
        val packBResolves = resolveCalls.count { it == (TtsEngineKind.VIENEU_TURBO to "pack-b") }
        assertEquals("Expected pack-b to be resolved once", 1, packBResolves)

        // Placements sent to mixer must remain strictly chronological.
        assertEquals(4, capturedPlacements.size)
        assertEquals(listOf(0L, 2_200L, 4_400L, 6_600L), capturedPlacements.map { it.startMs })

        // Second pass with identical inputs must hit the WAV cache on every segment.
        synthOrder.clear()
        val secondRun = repo.runPhase2DubAndRemux(created.id).getOrThrow()
        assertEquals("Expected zero re-synthesis on cache hit", emptyList<String>(), synthOrder)
        assertEquals(4, secondRun.segments.size)
        backgroundScope.cancel()
    }

    @Test
    fun `creating project and adding clips beyond 30 minutes succeeds without duration limit`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ninetyMinutesMs = 90L * 60L * 1000L
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            videoDurationMs = ninetyMinutesMs,
        )

        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/long_90m",
            title = "Long_Movie_90m",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()
        assertEquals(ninetyMinutesMs, created.durationMs)

        val added = repo.addMediaSourceAndClip(
            projectId = created.id,
            videoUriString = "content://media/video/extra_90m",
            displayName = "Part2_90m",
            insertAtTimelineMs = null,
        ).getOrThrow()
        assertEquals(2, added.videoClips.size)
        assertEquals(ninetyMinutesMs * 2L, added.durationMs)
        backgroundScope.cancel()
    }

    @Test
    fun `exportEditedVideoOnly preserves existing dubbed_mix wav as audioWavOverridePath`() = runBlocking {
        val notifier = RecordingLifecycleNotifier()
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val projectsDir = tempFolder.newFolder("projects_audio_preserve")
        var capturedOverridePath: String? = null
        val fakeEditGateway = object : com.nexo.transvideo.core.media.edit.VideoEditGateway {
            override suspend fun renderAudio(
                plan: com.nexo.transvideo.core.media.edit.EditPlan,
                onProgress: (Float, String) -> Unit,
            ) = Result.failure<com.nexo.transvideo.core.media.edit.TimelineAudioResult>(UnsupportedOperationException())

            override suspend fun renderVideo(
                plan: com.nexo.transvideo.core.media.edit.EditPlan,
                onProgress: (Float, String) -> Unit,
            ): Result<com.nexo.transvideo.core.media.edit.TimelineVideoResult> {
                capturedOverridePath = plan.video.audioWavOverridePath
                return Result.success(
                    com.nexo.transvideo.core.media.edit.TimelineVideoResult(
                        outputMp4Path = plan.video.outputMp4Path,
                        durationMs = 10_000L,
                        backendLabel = "FakeEdit",
                    )
                )
            }

            override suspend fun mixDub(
                plan: com.nexo.transvideo.core.media.edit.EditPlan,
                outputWavPath: String,
                onProgress: (Float, String) -> Unit,
            ) = Result.failure<com.nexo.transvideo.core.media.edit.TimelineAudioResult>(UnsupportedOperationException())

            override suspend fun extractThumbStrip(
                sourceId: String,
                uriString: String,
                timesUs: LongArray,
                maxWidthPx: Int,
                outDir: String,
            ) = Result.failure<com.nexo.transvideo.core.media.edit.ThumbStripResult>(UnsupportedOperationException())

            override fun cancel() = Unit
        }
        val repo = createRepo(
            notifier = notifier,
            backgroundScope = backgroundScope,
            projectsRoot = projectsDir,
            videoEditGateway = fakeEditGateway,
        )
        val created = repo.createProjectFromVideo(
            videoUriString = "content://media/video/dubbed_preserve",
            title = "Dubbed_Preserve",
            sourceLanguage = SourceLanguage.CHINESE,
        ).getOrThrow()

        // Simulate completed Phase 2 dubbing mix file (> 44-byte WAV header).
        val dubbedMix = java.io.File(JsonProjectStorage(projectsDir).projectDir(created.id), "dubbed_mix.wav")
        dubbedMix.parentFile?.mkdirs()
        dubbedMix.writeBytes(ByteArray(256))

        repo.exportEditedVideoOnly(created.id).getOrThrow()
        assertEquals(dubbedMix.absolutePath, capturedOverridePath)

        // When dubbed_mix.wav is absent (unedited / cleared), override stays null.
        dubbedMix.delete()
        capturedOverridePath = "sentinel"
        repo.exportEditedVideoOnly(created.id).getOrThrow()
        assertEquals(null, capturedOverridePath)
        backgroundScope.cancel()
    }

    private fun createRepo(
        notifier: RecordingLifecycleNotifier,
        backgroundScope: CoroutineScope,
        projectsRoot: java.io.File = tempFolder.newFolder("projects"),
        onVadTranscribed: suspend () -> Unit = {},
        vadResult: Result<List<RecognizedSpeechSegment>> = Result.success(
            listOf(RecognizedSpeechSegment(startMs = 0L, endMs = 3_000L, text = "大家好"))
        ),
        translateResult: Result<List<String>> = Result.success(listOf("Xin chào mọi người")),
        onTranslate: ((List<String>) -> Result<List<String>>)? = null,
        onTranslateRequest: ((TranslationBatchRequest) -> Result<List<String>>)? = null,
        ttsPaths: TtsModelPaths? = null,
        onTimeStretch: ((Float) -> Unit)? = null,
        onTtsSynthesize: ((TtsSynthesizeRequest) -> Result<TtsSynthesisResult>)? = null,
        onResolveTtsModels: ((TtsEngineKind, String?) -> TtsModelPaths)? = null,
        onMixPlacements: ((List<AudioTimelinePlacement>) -> Unit)? = null,
        videoDurationMs: Long = 10_000L,
        videoEditGateway: com.nexo.transvideo.core.media.edit.VideoEditGateway? = null,
    ): DefaultDubbingRepository {
        val storage = JsonProjectStorage(projectsRoot)
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Default
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
        }
        val media = object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String) =
                Result.success(VideoMetadata(durationMs = videoDurationMs, width = 1280, height = 720, hasAudioTrack = true))

            override suspend fun extractAudio(
                videoUriString: String,
                workDir: String,
                onProgress: (Float) -> Unit,
            ): Result<ExtractedAudioResult> {
                onProgress(1f)
                return Result.success(
                    ExtractedAudioResult(
                        asrPcm16kMonoPath = "$workDir/asr.pcm",
                        mixWavPath = "$workDir/original_mix.wav",
                        mixSampleRate = 48_000,
                        durationMs = 10_000L,
                        waveformPeaks = listOf(0.2f, 0.5f),
                    )
                )
            }

            override suspend fun timeStretchWav(inputWavPath: String, outputWavPath: String, speed: Float): Result<String> {
                onTimeStretch?.invoke(speed)
                return Result.success(outputWavPath)
            }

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
            ): Result<String> {
                onMixPlacements?.invoke(placements)
                return Result.success(outputWavPath)
            }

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
            override suspend fun transcribe(request: VadAsrRequest): Result<List<RecognizedSpeechSegment>> {
                onVadTranscribed()
                return vadResult
            }

            override fun cancel() = Unit
        }
        val translate = object : TranslationEngine {
            override suspend fun translateBatch(
                request: TranslationBatchRequest,
                onProgress: (completed: Int, total: Int) -> Unit,
            ): Result<List<String>> {
                onProgress(request.sourceTexts.size, request.sourceTexts.size)
                return onTranslateRequest?.invoke(request)
                    ?: onTranslate?.invoke(request.sourceTexts)
                    ?: translateResult
            }

            override fun cancel() = Unit
        }
        val tts = object : TtsEngine {
            override suspend fun synthesizeToWave(request: TtsSynthesizeRequest): Result<TtsSynthesisResult> =
                onTtsSynthesize?.invoke(request)
                    ?: Result.success(TtsSynthesisResult(request.outputWavPath, 22_050, 1_500L, "Piper"))

            override fun cancel() = Unit
            override fun release() = Unit
        }
        val hw = object : HardwareProbeGateway {
            override suspend fun probe() = Result.success(HardwareCapability())
        }
        val catalog = object : ModelCatalogRepository {
            override val modelPacks: StateFlow<List<ModelPack>> = MutableStateFlow(emptyList())
            override val readiness: StateFlow<ModelReadiness> = MutableStateFlow(ModelReadiness(true, true, true, true))
            override val hardwareCapability: StateFlow<HardwareCapability> = MutableStateFlow(HardwareCapability())
            override suspend fun refreshState() = Unit
            override suspend fun probeHardware() = Unit
            override suspend fun downloadPack(packId: String) = Result.success(Unit)
            override fun cancelDownload(packId: String) = Unit
            override suspend fun deletePack(packId: String) = Result.success(Unit)
            override suspend fun resolvePhase1Models(sourceLanguage: SourceLanguage) = Result.success(
                ResolvedPhase1Models("vad.onnx", "asr.onnx", "tokens.txt", "sensevoice", "hy-mt.gguf")
            )
            override suspend fun resolveTtsModels(preferredKind: TtsEngineKind): Result<TtsModelPaths> =
                ttsPaths?.let { Result.success(it) }
                    ?: Result.failure(IllegalStateException("unused"))

            override suspend fun resolveTtsModels(
                preferredKind: TtsEngineKind,
                preferredPackId: String?,
            ): Result<TtsModelPaths> =
                onResolveTtsModels?.invoke(preferredKind, preferredPackId)?.let { Result.success(it) }
                    ?: resolveTtsModels(preferredKind)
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
            pipelineNotifier = notifier,
            backgroundScope = backgroundScope,
            videoEditGateway = videoEditGateway,
        )
    }

    private class RecordingLifecycleNotifier : PipelineLifecycleNotifier {
        @Volatile
        var startedCount: Int = 0
        val succeededMessages = mutableListOf<String>()
        val failedMessages = mutableListOf<String>()
        var cancelledCount: Int = 0

        override fun onPipelineStarted(projectId: String, title: String, stageLabel: String) {
            startedCount++
        }

        override fun onPipelineProgress(projectId: String, title: String, progress: PipelineProgress) = Unit

        override fun onPipelineSucceeded(projectId: String, title: String, summary: String) {
            synchronized(succeededMessages) { succeededMessages.add(summary) }
        }

        override fun onPipelineFailed(projectId: String, title: String, errorMessage: String) {
            synchronized(failedMessages) { failedMessages.add(errorMessage) }
        }

        override fun onPipelineCancelled(projectId: String, title: String) {
            cancelledCount++
        }
    }
}
