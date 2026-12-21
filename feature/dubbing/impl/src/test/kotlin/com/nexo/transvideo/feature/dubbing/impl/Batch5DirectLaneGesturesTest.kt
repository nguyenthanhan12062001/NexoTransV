package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.dubbing.impl.studio.timeline.MultiTrackTimeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w480dp-h960dp-port")
class Batch5DirectLaneGesturesTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `ViewModel supports dynamic zoom and atomic undoable direct edits for overlay music and effect lanes`() = runTest(testDispatcher) {
        val ov = OverlayItem(id = "ov1", kind = OverlayKind.TEXT, text = "Title", startMs = 2_000L, endMs = 6_000L)
        val music = AudioOverlayTrack(
            id = "m1",
            uriString = "content://audio/bgm",
            displayName = "BGM",
            startMs = 2_000L,
            durationMs = 8_000L,
            trimOffsetMs = 1_000L,
            sourceDurationMs = 20_000L,
        )
        val fx = EffectInstance(id = "fx1", effectId = "glow", startMs = 1_000L, endMs = 5_000L, intensity = 0.6f)
        val project = DubbingProject(
            id = "p_b5",
            title = "Batch5Project",
            sourceUriString = "content://video/b5",
            sourceLanguage = SourceLanguage.CHINESE,
            durationMs = 600_000L, // 10 minutes
            stage = ProjectStage.REVIEW_READY,
            videoClips = listOf(VideoClip(id = "c1", originId = "c1", srcStartMs = 0L, srcEndMs = 600_000L)),
            overlays = listOf(ov),
            musicTracks = listOf(music),
            effectClips = listOf(fx),
        )
        val repo = EditFakeDubbingRepository(listOf(project))
        val vm = DubbingStudioViewModel("p_b5", repo, FakeModelCatalogRepository(ready = true))
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        // 1. Dynamic CapCut zoom range
        vm.onEvent(DubbingStudioUiEvent.ChangeZoom(20f))
        advanceUntilIdle()
        assertEquals(TimelineMapper.MAX_PX_PER_SEC, vm.uiState.value.pxPerSec, 0.01f)

        vm.onEvent(DubbingStudioUiEvent.ChangeZoom(0.001f))
        advanceUntilIdle()
        assertTrue(
            "Expected long project to zoom out below 18 px/sec, got ${vm.uiState.value.pxPerSec}",
            vm.uiState.value.pxPerSec < TimelineMapper.DEFAULT_MIN_PX_PER_SEC,
        )

        // 2. Overlay preview move/trim -> single atomic commit -> undo restores original
        vm.onEvent(DubbingStudioUiEvent.PreviewMoveOverlay("ov1", 5_000L))
        advanceUntilIdle()
        assertEquals(5_000L, vm.uiState.value.displayOverlays.single().startMs)
        assertEquals(2_000L, repo.projects.value.first().overlays.single().startMs)

        vm.onEvent(DubbingStudioUiEvent.PreviewTrimOverlay("ov1", 4_000L, 10_000L))
        advanceUntilIdle()
        assertEquals(4_000L, vm.uiState.value.displayOverlays.single().startMs)
        assertEquals(10_000L, vm.uiState.value.displayOverlays.single().endMs)

        vm.onEvent(DubbingStudioUiEvent.CommitOverlayEdit)
        advanceUntilIdle()
        assertEquals(4_000L, repo.projects.value.first().overlays.single().startMs)
        assertEquals(10_000L, repo.projects.value.first().overlays.single().endMs)
        assertTrue(vm.uiState.value.canUndo)

        vm.onEvent(DubbingStudioUiEvent.UndoEdit)
        advanceUntilIdle()
        assertEquals(2_000L, repo.projects.value.first().overlays.single().startMs)
        assertEquals(6_000L, repo.projects.value.first().overlays.single().endMs)

        // 3. Music preview trim start -> updates trimOffsetMs -> commit -> undo
        vm.onEvent(DubbingStudioUiEvent.PreviewTrimMusicStart("m1", 3_500L))
        advanceUntilIdle()
        assertEquals(3_500L, vm.uiState.value.displayMusicTracks.single().startMs)
        assertEquals(2_500L, vm.uiState.value.displayMusicTracks.single().trimOffsetMs)

        vm.onEvent(DubbingStudioUiEvent.CommitMusicEdit)
        advanceUntilIdle()
        assertEquals(3_500L, repo.projects.value.first().musicTracks.single().startMs)
        assertEquals(2_500L, repo.projects.value.first().musicTracks.single().trimOffsetMs)

        vm.onEvent(DubbingStudioUiEvent.UndoEdit)
        advanceUntilIdle()
        assertEquals(2_000L, repo.projects.value.first().musicTracks.single().startMs)
        assertEquals(1_000L, repo.projects.value.first().musicTracks.single().trimOffsetMs)

        // 4. Effect select + preview trim -> commit -> undo
        vm.onEvent(DubbingStudioUiEvent.SelectEffectClip("fx1"))
        advanceUntilIdle()
        assertEquals("fx1", vm.uiState.value.selectedEffectId)

        vm.onEvent(DubbingStudioUiEvent.PreviewTrimEffectClip("fx1", 2_000L, 7_500L))
        advanceUntilIdle()
        assertEquals(2_000L, vm.uiState.value.displayEffectClips.single().startMs)
        assertEquals(7_500L, vm.uiState.value.displayEffectClips.single().endMs)

        vm.onEvent(DubbingStudioUiEvent.CommitEffectEdit)
        advanceUntilIdle()
        assertEquals(2_000L, repo.projects.value.first().effectClips.single().startMs)
        assertEquals(7_500L, repo.projects.value.first().effectClips.single().endMs)

        vm.onEvent(DubbingStudioUiEvent.UndoEdit)
        advanceUntilIdle()
        assertEquals(1_000L, repo.projects.value.first().effectClips.single().startMs)
        assertEquals(5_000L, repo.projects.value.first().effectClips.single().endMs)

        collector.cancel()
    }

    @Test
    fun `MultiTrackTimeline renders interactive trim handles on text music and effects lanes when selected in edit mode`() {
        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    MultiTrackTimeline(
                        durationMs = 10_000L,
                        playheadMs = 4_000L,
                        pxPerSec = 80f,
                        waveform = List(40) { 0.5f },
                        segments = emptyList(),
                        selectedSegmentId = null,
                        thumbnails = emptyMap(),
                        showSubtitleLane = false,
                        laneHeight = 40.dp,
                        onRequestThumbnail = {},
                        onScrubTo = {},
                        onSelectSegment = {},
                        onZoomChange = {},
                        videoClips = listOf(VideoClip(id = "c1", originId = "c1", srcStartMs = 0L, srcEndMs = 10_000L)),
                        isEditMode = true,
                        overlays = listOf(OverlayItem(id = "ov1", kind = OverlayKind.TEXT, text = "Title", startMs = 2_000L, endMs = 6_000L)),
                        selectedOverlayId = "ov1",
                        musicTracks = listOf(
                            AudioOverlayTrack(id = "m1", uriString = "content://m/1", displayName = "BGM", startMs = 2_000L, durationMs = 4_000L),
                        ),
                        selectedMusicTrackId = "m1",
                        effectClips = listOf(EffectInstance(id = "fx1", effectId = "neon_glow", startMs = 2_000L, endMs = 6_000L)),
                        selectedEffectId = "fx1",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("timeline_lane_text", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_lane_effects", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_lane_music", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("overlay_trim_left_handle", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("overlay_trim_right_handle", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("effect_trim_left_handle", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("effect_trim_right_handle", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("music_trim_left_handle", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("music_trim_right_handle", useUnmergedTree = true).assertIsDisplayed()
    }
}
