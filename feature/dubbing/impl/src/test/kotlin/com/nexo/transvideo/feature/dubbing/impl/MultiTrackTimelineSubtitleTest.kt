package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.SubtitleLane
import androidx.compose.material3.MaterialTheme
import com.nexo.transvideo.feature.dubbing.impl.studio.timeline.MultiTrackTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w840dp-h390dp-land")
class MultiTrackTimelineSubtitleTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `timeline shows vertical scroll container and pinned delete buttons for both subtitle lanes`() {
        val cleared = mutableListOf<SubtitleLane>()
        val original = listOf(
            DubSegment(id = "o1", index = 0, startMs = 0L, endMs = 2_000L, sourceText = "你好", translatedText = ""),
        )
        val imported = listOf(
            DubSegment(id = "i1", index = 0, startMs = 0L, endMs = 2_000L, sourceText = "", translatedText = "Xin chào"),
        )

        composeRule.setContent {
            MaterialTheme {
                MultiTrackTimeline(
                    durationMs = 20_000L,
                    playheadMs = 5_000L,
                    pxPerSec = 56f,
                    waveform = listOf(0.2f, 0.7f, 0.4f, 0.8f),
                    segments = original,
                    importedSegments = imported,
                    showImportedSubtitleLane = true,
                    selectedSegmentId = null,
                    thumbnails = emptyMap(),
                    showSubtitleLane = true,
                    laneHeight = 36.dp,
                    maxViewportHeight = 140.dp,
                    onRequestThumbnail = {},
                    onScrubTo = {},
                    onSelectSegment = {},
                    onZoomChange = {},
                    onClearSubtitleLane = { cleared += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("timeline_vertical_scroll").assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_ruler").assertIsDisplayed()

        // Both pinned right delete-all buttons are reachable by vertical scrolling and emit the right lane
        composeRule.onNodeWithTag("timeline_clear_orig_sub_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithTag("timeline_clear_imported_sub_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        assertEquals(listOf(SubtitleLane.ORIGINAL, SubtitleLane.IMPORTED), cleared)
    }

    @Test
    fun `AudioSettingsDialog toggles and persists autoTranslateAfterExtract`() {
        var savedConfig: DubbingAudioConfig? = null

        composeRule.setContent {
            MaterialTheme {
                AudioSettingsDialog(
                    initialConfig = DubbingAudioConfig(autoTranslateAfterExtract = true),
                    onDismiss = {},
                    onSave = { savedConfig = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("audio_auto_translate_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithTag("audio_settings_save_button")
            .performClick()

        assertFalse(savedConfig?.autoTranslateAfterExtract ?: true)
    }
}
