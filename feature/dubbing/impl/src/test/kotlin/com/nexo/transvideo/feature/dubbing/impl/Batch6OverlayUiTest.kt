package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.MediaSource
import com.nexo.transvideo.core.model.MediaSourceKind
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.dubbing.impl.studio.CapCutBottomToolbar
import com.nexo.transvideo.feature.dubbing.impl.studio.OverlayToolsPanel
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
import org.junit.Assert.assertNull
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
class Batch6OverlayUiTest {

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
    fun `OverlayToolsPanel renders Studio Bento empty state and triggers CTA callbacks`() {
        var mediaClicks = 0
        var adjClicks = 0
        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    OverlayToolsPanel(
                        overlays = emptyList(),
                        selectedOverlayId = null,
                        totalDurationMs = 10_000L,
                        playheadMs = 1_000L,
                        enabled = true,
                        onSelectOverlay = {},
                        onAddMediaOverlayClick = { mediaClicks++ },
                        onAddAdjustmentOverlay = { adjClicks++ },
                        onAddTextOverlay = {},
                        onAddSticker = {},
                        onUpdateOverlay = {},
                        onDeleteOverlay = {},
                        onSplitOverlayAtPlayhead = {},
                        onBringOverlayForward = {},
                        onSendOverlayBackward = {},
                        onPromoteOverlayToMainTrack = {},
                        onToggleKeyframeAtPlayhead = {},
                        onImportLutClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("overlay_empty_state_card").assertIsDisplayed()
        composeRule.onNodeWithTag("overlay_empty_add_media_btn").performClick()
        composeRule.onNodeWithTag("overlay_empty_add_adjustment_btn").performClick()
        assertEquals(1, mediaClicks)
        assertEquals(1, adjClicks)
    }

    @Test
    fun `OverlayToolsPanel renders PIP speed mute layer controls and CapCutBottomToolbar shows overlay buttons`() {
        val pip = OverlayItem(
            id = "pip1",
            kind = OverlayKind.PIP_VIDEO,
            text = "Reaction",
            sourceId = "s2",
            startMs = 0L,
            endMs = 4_000L,
            zIndex = 0,
            speed = 1.5f,
            volume = 0.8f,
        )
        val adj = OverlayItem(
            id = "adj1",
            kind = OverlayKind.ADJUSTMENT,
            text = "Grade",
            startMs = 0L,
            endMs = 4_000L,
            zIndex = 1,
            adjustments = ColorAdjustments(contrast = 0.2f),
        )
        var openOverlayClicks = 0
        var promotedId: String? = null
        var alignedId: String? = null
        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    androidx.compose.foundation.layout.Column(
                        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                    ) {
                        androidx.compose.foundation.layout.Column(
                            modifier = androidx.compose.ui.Modifier
                                .weight(1f)
                                .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                        ) {
                            OverlayToolsPanel(
                                overlays = listOf(pip, adj),
                                selectedOverlayId = "pip1",
                                totalDurationMs = 10_000L,
                                playheadMs = 2_000L,
                                enabled = true,
                                onSelectOverlay = {},
                                onAddMediaOverlayClick = {},
                                onAddAdjustmentOverlay = {},
                                onAddTextOverlay = {},
                                onAddSticker = {},
                                onUpdateOverlay = {},
                                onDeleteOverlay = {},
                                onSplitOverlayAtPlayhead = {},
                                onBringOverlayForward = {},
                                onSendOverlayBackward = {},
                                onPromoteOverlayToMainTrack = { promotedId = it },
                                onToggleKeyframeAtPlayhead = {},
                                onImportLutClick = {},
                                onAutoAlignOverlayToMain = { alignedId = it },
                            )
                        }
                        CapCutBottomToolbar(
                            studioMode = StudioMode.EDIT,
                            enabled = true,
                            activeSheet = null,
                            hasSelectedClip = false,
                            canSplitClip = false,
                            canDeleteClip = false,
                            activeClipTool = null,
                            isClipFrozen = false,
                            onSelectMode = {},
                            onOpenSheet = {},
                            onEditBackLevel = {},
                            onEditAddClip = {},
                            onEditSplitClip = {},
                            onEditDeleteClip = {},
                            onEditDuplicateClip = {},
                            onEditOpenTool = { if (it == ClipTool.OVERLAY) openOverlayClicks++ },
                            onEditRotateClip = {},
                            onEditFlipClip = {},
                            onEditToggleFreeze = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("overlay_layer_up_btn").assertIsEnabled()
        composeRule.onNodeWithTag("overlay_layer_down_btn").assertIsNotEnabled()
        composeRule.onNodeWithTag("overlay_speed_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("overlay_mute_switch").assertIsDisplayed()
        composeRule.onNodeWithTag("overlay_auto_align_btn").performClick()
        assertEquals("pip1", alignedId)
        composeRule.onNodeWithTag("overlay_to_main_track_btn").performClick()
        assertEquals("pip1", promotedId)

        composeRule.onNodeWithTag("rail_edit_overlay").performClick()
        assertEquals(1, openOverlayClicks)
    }

    @Test
    fun `ViewModel handles AddAdjustmentOverlay, DemoteClipToOverlay, PromoteOverlayToMainTrack, and Undo`() = runTest(testDispatcher) {
        val c1 = VideoClip(id = "c1", originId = "o1", sourceId = "main", srcStartMs = 0L, srcEndMs = 4_000L)
        val c2 = VideoClip(id = "c2", originId = "o2", sourceId = "broll", srcStartMs = 0L, srcEndMs = 3_000L)
        val project = DubbingProject(
            id = "p_b6",
            title = "Batch6Project",
            sourceUriString = "content://video/main",
            sourceLanguage = SourceLanguage.ENGLISH,
            durationMs = 7_000L,
            stage = ProjectStage.REVIEW_READY,
            videoClips = listOf(c1, c2),
            mediaSources = listOf(
                MediaSource(id = "main", uriString = "content://video/main", displayName = "Main", durationMs = 4_000L),
                MediaSource(id = "broll", uriString = "content://video/broll", displayName = "Broll", durationMs = 3_000L, kind = MediaSourceKind.VIDEO),
            ),
        )
        val repo = EditFakeDubbingRepository(listOf(project))
        val vm = DubbingStudioViewModel("p_b6", repo, FakeModelCatalogRepository(ready = true))
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        // 1. Add Adjustment overlay
        vm.onEvent(DubbingStudioUiEvent.AddAdjustmentOverlay)
        advanceUntilIdle()
        val afterAdj = repo.projects.value.first()
        assertEquals(1, afterAdj.overlays.size)
        assertEquals(OverlayKind.ADJUSTMENT, afterAdj.overlays.single().kind)
        assertEquals(ClipTool.OVERLAY, vm.uiState.value.activeClipTool)

        // 2. Select c2 and demote to PIP overlay -> c2 leaves main track and enters overlays with zIndex=1
        vm.onEvent(DubbingStudioUiEvent.SelectClip("c2"))
        advanceUntilIdle()
        vm.onEvent(DubbingStudioUiEvent.DemoteClipToOverlay)
        advanceUntilIdle()

        val afterDemote = repo.projects.value.first()
        assertEquals(1, afterDemote.videoClips.size)
        assertEquals(2, afterDemote.overlays.size)
        val pip = afterDemote.overlays.first { it.kind == OverlayKind.PIP_VIDEO }
        assertEquals(1, pip.zIndex)
        assertNull(vm.uiState.value.selectedClipId)
        assertEquals(ClipTool.OVERLAY, vm.uiState.value.activeClipTool)

        // 3. Bring adjustment overlay above PIP
        val adjId = afterDemote.overlays.first { it.kind == OverlayKind.ADJUSTMENT }.id
        vm.onEvent(DubbingStudioUiEvent.BringOverlayForward(adjId))
        advanceUntilIdle()
        val afterForward = repo.projects.value.first()
        assertTrue(
            afterForward.overlays.first { it.id == adjId }.zIndex >
                afterForward.overlays.first { it.id == pip.id }.zIndex
        )

        // 4. Promote PIP back to main track
        vm.onEvent(DubbingStudioUiEvent.PromoteOverlayToMainTrack(pip.id))
        advanceUntilIdle()
        val afterPromote = repo.projects.value.first()
        assertEquals(2, afterPromote.videoClips.size)
        assertEquals(1, afterPromote.overlays.size)

        // 5. Undo restores PIP in overlays
        vm.onEvent(DubbingStudioUiEvent.UndoEdit)
        advanceUntilIdle()
        assertEquals(1, repo.projects.value.first().videoClips.size)
        assertEquals(2, repo.projects.value.first().overlays.size)

        collector.cancel()
    }

    @Test
    fun `MultiTrackTimeline renders dedicated overlay track below main video track`() {
        val c1 = VideoClip(id = "c1", originId = "o1", sourceId = "main", srcStartMs = 0L, srcEndMs = 5_000L)
        val pip = OverlayItem(id = "pip1", kind = OverlayKind.PIP_VIDEO, sourceId = "broll", startMs = 0L, endMs = 4_000L)
        composeRule.setContent {
            ProvideNexoColors(isDark = true) {
                MaterialTheme(colorScheme = NexoDarkColorScheme) {
                    MultiTrackTimeline(
                        durationMs = 5_000L,
                        playheadMs = 1_000L,
                        pxPerSec = 56f,
                        waveform = emptyList(),
                        segments = emptyList(),
                        selectedSegmentId = null,
                        thumbnails = emptyMap(),
                        showSubtitleLane = false,
                        laneHeight = 40.dp,
                        onRequestThumbnail = {},
                        onScrubTo = {},
                        onSelectSegment = {},
                        onZoomChange = {},
                        videoClips = listOf(c1),
                        selectedClipId = "c1",
                        isEditMode = true,
                        overlays = listOf(pip),
                        selectedOverlayId = "pip1",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("timeline_lane_text").assertIsDisplayed()
        composeRule.onNodeWithTag("video_clip_lane").assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_lane_overlay").assertIsDisplayed()
        val textBounds = composeRule.onNodeWithTag("timeline_lane_text").getUnclippedBoundsInRoot()
        val videoBounds = composeRule.onNodeWithTag("video_clip_lane").getUnclippedBoundsInRoot()
        val overlayBounds = composeRule.onNodeWithTag("timeline_lane_overlay").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected text track bottom (${textBounds.bottom}) to sit above video track top (${videoBounds.top})",
            videoBounds.top >= textBounds.bottom - 1.dp,
        )
        assertTrue(
            "Expected overlay track top (${overlayBounds.top}) to sit below video track bottom (${videoBounds.bottom})",
            overlayBounds.top >= videoBounds.bottom - 1.dp,
        )
    }

    @Test
    fun `Studio duplicate choice dialog duplicates single clip as overlay below and auto-align matches main clip`() =
        runTest(testDispatcher) {
            val c1 = VideoClip(id = "c1", originId = "o1", sourceId = "main", srcStartMs = 0L, srcEndMs = 6_000L)
            val project = DubbingProject(
                id = "p_dup",
                title = "SingleClipDup",
                sourceUriString = "content://video/main",
                sourceLanguage = SourceLanguage.ENGLISH,
                durationMs = 6_000L,
                stage = ProjectStage.REVIEW_READY,
                videoClips = listOf(c1),
                mediaSources = listOf(
                    MediaSource(id = "main", uriString = "content://video/main", displayName = "Main", durationMs = 6_000L),
                ),
            )
            val repo = EditFakeDubbingRepository(listOf(project))
            val vm = DubbingStudioViewModel("p_dup", repo, FakeModelCatalogRepository(ready = true))

            composeRule.setContent {
                ProvideNexoColors(isDark = true) {
                    MaterialTheme(colorScheme = NexoDarkColorScheme) {
                        DubbingStudioScreen(
                            viewModel = vm,
                            onBack = {},
                            onOpenModelsManager = {},
                        )
                    }
                }
            }
            advanceUntilIdle()
            composeRule.waitForIdle()

            // Switch to Edit mode & select main clip c1
            composeRule.onNodeWithTag("edit_mode_edit_tab").performClick()
            advanceUntilIdle()
            vm.onEvent(DubbingStudioUiEvent.SelectClip("c1"))
            advanceUntilIdle()
            composeRule.waitForIdle()

            // Click Duplicate -> opens choice dialog -> pick Duplicate as Overlay
            composeRule.onNodeWithTag("rail_edit_duplicate").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("duplicate_clip_choice_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("duplicate_choice_as_overlay").performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            val afterDup = repo.projects.value.first()
            assertEquals(1, afterDup.videoClips.size)
            val dupOverlay = afterDup.overlays.single()
            assertEquals(OverlayKind.PIP_VIDEO, dupOverlay.kind)
            assertEquals(0L, dupOverlay.startMs)
            assertEquals(6_000L, dupOverlay.endMs)
            assertEquals("c1", dupOverlay.anchor?.clipId)
            assertEquals(1.0f, dupOverlay.scale, 0.001f)
            assertEquals(ClipTool.OVERLAY, vm.uiState.value.activeClipTool)

            // Alter overlay timing/scale and test AutoAlignOverlayToMain
            vm.onEvent(
                DubbingStudioUiEvent.UpdateOverlay(
                    dupOverlay.copy(startMs = 500L, endMs = 2_000L, scale = 0.5f, x = 0.25f, anchor = null),
                ),
            )
            advanceUntilIdle()
            vm.onEvent(DubbingStudioUiEvent.AutoAlignOverlayToMain(dupOverlay.id))
            advanceUntilIdle()
            val afterAlign = repo.projects.value.first().overlays.single()
            assertEquals(0L, afterAlign.startMs)
            assertEquals(6_000L, afterAlign.endMs)
            assertEquals(1.0f, afterAlign.scale, 0.001f)
            assertEquals(0.5f, afterAlign.x, 0.001f)
            assertEquals("c1", afterAlign.anchor?.clipId)
        }
}
