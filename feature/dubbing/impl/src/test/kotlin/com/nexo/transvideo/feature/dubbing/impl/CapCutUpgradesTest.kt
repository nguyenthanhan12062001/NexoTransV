package com.nexo.transvideo.feature.dubbing.impl

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.ExtractedAudioResult
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.VideoMetadata
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.RecognizedSpeechSegment
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.TtsSynthesisResult
import com.nexo.transvideo.core.speech.TtsSynthesizeRequest
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.VadAsrRequest
import com.nexo.transvideo.core.translate.TranslationBatchRequest
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.dubbing.api.NoOpPipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import com.nexo.transvideo.feature.dubbing.impl.studio.MusicPanelContent
import com.nexo.transvideo.feature.dubbing.impl.studio.TextOverlayPanelContent
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land")
class CapCutUpgradesTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `detectMusicBeatMarkers extracts beat markers offset by track startMs and undo preserves markers`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rootDir = File(context.filesDir, "capcut_test_${System.nanoTime()}").apply { mkdirs() }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
            override val main: CoroutineDispatcher = dispatcher
        }
        val sr = 16_000
        val pcm = FloatArray(sr * 3) // 3s audio with strong impulses at 0.5s, 1.0s, 1.5s, 2.0s
        listOf(8_000, 16_000, 24_000, 32_000).forEach { idx ->
            for (k in 0 until 400) pcm[idx + k] = 0.9f
        }
        val fakeMedia = object : MediaProcessor {
            override suspend fun readVideoMetadata(videoUriString: String) =
                Result.success(VideoMetadata(10_000L, 1280, 720, true))
            override suspend fun extractAudio(videoUriString: String, workDir: String, onProgress: (Float) -> Unit) =
                Result.failure<ExtractedAudioResult>(UnsupportedOperationException())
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
            override suspend fun exportVideoToGallery(mp4Path: String, displayName: String) = Result.success(mp4Path)
            override suspend fun decodeAudioTo16kMonoSamples(audioUriString: String, maxDurationMs: Long) =
                Result.success(pcm)
            override fun cancel() {}
        }

        val storage = JsonProjectStorage(rootDir)
        val proj = DubbingProject(
            id = "p_beat",
            title = "BeatProject",
            sourceUriString = "file:///tmp/v.mp4",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 10_000L,
            videoClips = listOf(VideoClip("c1", "o1", srcStartMs = 0L, srcEndMs = 10_000L)),
            musicTracks = listOf(
                AudioOverlayTrack(
                    id = "mus1",
                    uriString = "file:///tmp/bgm.mp3",
                    displayName = "BGM",
                    startMs = 1_000L,
                    durationMs = 3_000L,
                )
            ),
            stage = ProjectStage.CREATED,
        )
        storage.saveProject(proj)

        val repoScope = CoroutineScope(SupervisorJob() + dispatcher)
        val repo = DefaultDubbingRepository(
            context = context,
            storage = storage,
            mediaProcessor = fakeMedia,
            vadAsrEngine = object : VadAsrEngine {
                override suspend fun transcribe(request: VadAsrRequest): Result<List<RecognizedSpeechSegment>> =
                    Result.success(emptyList())
                override fun cancel() {}
            },
            translationEngine = object : TranslationEngine {
                override suspend fun translateBatch(
                    request: TranslationBatchRequest,
                    onProgress: (Int, Int) -> Unit,
                ): Result<List<String>> = Result.success(emptyList())
                override fun cancel() {}
            },
            ttsEngine = object : TtsEngine {
                override suspend fun synthesizeToWave(request: TtsSynthesizeRequest) =
                    Result.failure<TtsSynthesisResult>(UnsupportedOperationException())
                override fun release() {}
                override fun cancel() {}
            },
            hardwareProbe = object : HardwareProbeGateway {
                override suspend fun probe() = Result.success(HardwareCapability())
            },
            modelCatalog = FakeModelCatalogRepository(ready = true),
            dispatchers = dispatchers,
            pipelineNotifier = NoOpPipelineLifecycleNotifier,
            backgroundScope = repoScope,
        )

        repo.refreshProjects()
        advanceUntilIdle()

        val afterBeats = repo.detectMusicBeatMarkers("p_beat", "mus1").getOrThrow()
        assertTrue("Expected detected beat markers", afterBeats.markers.isNotEmpty())
        assertTrue("All beat markers must be offset by track.startMs", afterBeats.markers.all { it.tMs >= 1_000L })

        // Verify restoreEditSnapshot preserves markers, effectClips, and mainTrackMagnet
        val targetMarker = TimelineMarker(id = "mk_saved", tMs = 2_500L, label = "Saved")
        val targetEffect = EffectInstance(id = "fx1", effectId = "shake", startMs = 0L, endMs = 2_000L)
        val restored = repo.restoreEditSnapshot(
            projectId = "p_beat",
            snapshot = ProjectEditSnapshot(
                videoClips = proj.videoClips,
                mediaSources = proj.mediaSources,
                segments = proj.segments,
                importedSegments = proj.importedSegments,
                canvas = proj.canvas,
                overlays = proj.overlays,
                musicTracks = proj.musicTracks,
                exportConfig = proj.exportConfig,
                markers = listOf(targetMarker),
                effectClips = listOf(targetEffect),
                mainTrackMagnet = false,
            ),
        ).getOrThrow()
        assertEquals(listOf(targetMarker), restored.markers)
        assertEquals(listOf(targetEffect), restored.effectClips)
        assertFalse(restored.mainTrackMagnet)
        repoScope.cancel()
        rootDir.deleteRecursively()
    }

    @Test
    fun `ToggleOverlayKeyframeAtPlayhead records and removes X Y Scale Rotation keyframes`() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                val initialOverlay = OverlayItem(
                    id = "ov1",
                    kind = OverlayKind.TEXT,
                    text = "Title",
                    startMs = 0L,
                    endMs = 4_000L,
                    x = 0.35f,
                    y = 0.65f,
                    scale = 1.4f,
                    rotationDegrees = 15f,
                )
                val proj = DubbingProject(
                    id = "p_kf",
                    title = "KfProject",
                    sourceUriString = "file:///tmp/v.mp4",
                    sourceLanguage = SourceLanguage.CHINESE,
                    durationMs = 5_000L,
                    overlays = listOf(initialOverlay),
                )
                val repo = EditFakeDubbingRepository(listOf(proj))
                val vm = DubbingStudioViewModel("p_kf", repo, FakeModelCatalogRepository(ready = true))
                backgroundScope.launch { vm.uiState.collect() }
                advanceUntilIdle()

                vm.onEvent(DubbingStudioUiEvent.ScrubTo(1_200L))
                vm.onEvent(DubbingStudioUiEvent.ToggleOverlayKeyframeAtPlayhead(initialOverlay))
                advanceUntilIdle()

                val withKf = repo.projects.value.first().overlays.single()
                assertEquals(listOf(FloatKeyframe(1_200L, 0.35f)), withKf.keyframesX)
                assertEquals(listOf(FloatKeyframe(1_200L, 0.65f)), withKf.keyframesY)
                assertEquals(listOf(FloatKeyframe(1_200L, 1.4f)), withKf.keyframesScale)
                assertEquals(listOf(FloatKeyframe(1_200L, 15f)), withKf.keyframesRotation)

                // Toggle again within 50ms removes all 4 keyframes
                vm.onEvent(DubbingStudioUiEvent.ToggleOverlayKeyframeAtPlayhead(withKf))
                advanceUntilIdle()
                val cleared = repo.projects.value.first().overlays.single()
                assertTrue(cleared.keyframesX.isEmpty())
                assertTrue(cleared.keyframesScale.isEmpty())
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `MusicPanelContent and TextOverlayPanelContent expose detect beats, fades, and keyframe toggle`() {
        var detectCalledId: String? = null
        var toggledOverlayId: String? = null
        var overlay by mutableStateOf(
            OverlayItem(id = "ov1", kind = OverlayKind.TEXT, text = "Hello", startMs = 0L, endMs = 3_000L)
        )
        val track = AudioOverlayTrack(
            id = "m1",
            uriString = "file:///tmp/music.mp3",
            displayName = "Track 1",
            durationMs = 5_000L,
            fadeInMs = 1_000L,
            fadeOutMs = 1_500L,
        )

        composeRule.setContent {
            MaterialTheme(colorScheme = NexoDarkColorScheme) {
                ProvideNexoColors(isDark = true) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        TextOverlayPanelContent(
                            overlays = listOf(overlay),
                            selectedOverlayId = overlay.id,
                            totalDurationMs = 5_000L,
                            enabled = true,
                            onSelectOverlay = {},
                            onAddTextOverlay = {},
                            onUpdateOverlay = { overlay = it },
                            onDeleteOverlay = {},
                            playheadMs = 500L,
                            onToggleKeyframeAtPlayhead = { toggledOverlayId = it.id },
                        )
                        MusicPanelContent(
                            musicTracks = listOf(track),
                            selectedTrackId = track.id,
                            enabled = true,
                            onSelectTrack = {},
                            onAddMusicClick = {},
                            onUpdateTrack = {},
                            onDeleteTrack = {},
                            isDetectingBeats = false,
                            onDetectBeats = { detectCalledId = it },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("text_toggle_keyframe_button").performScrollTo().assertIsDisplayed().performClick()
        assertEquals("ov1", toggledOverlayId)

        composeRule.onNodeWithTag("music_fade_in_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("music_fade_out_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("music_detect_beats_button").performScrollTo().assertIsDisplayed().performClick()
        assertEquals("m1", detectCalledId)
    }
}
