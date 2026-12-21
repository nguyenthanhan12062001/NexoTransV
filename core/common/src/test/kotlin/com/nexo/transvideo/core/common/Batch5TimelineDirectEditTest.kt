package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.TimelineAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch5TimelineDirectEditTest {

    @Test
    fun `dynamic zoom range allows wide zoom-out for long videos and deep zoom-in to 480`() {
        val tenMinMs = 600_000L
        val minLong = TimelineMapper.minPxPerSec(tenMinMs, viewportWidthPx = 900f)
        assertTrue("Expected min px/sec below 18 for 10m video, got $minLong", minLong < TimelineMapper.DEFAULT_MIN_PX_PER_SEC)
        assertEquals(TimelineMapper.ABSOLUTE_MIN_PX_PER_SEC, TimelineMapper.minPxPerSec(3_600_000L, 900f), 0.01f)
        assertEquals(TimelineMapper.DEFAULT_MIN_PX_PER_SEC, TimelineMapper.minPxPerSec(10_000L, 900f), 0.01f)

        assertEquals(TimelineMapper.MAX_PX_PER_SEC, TimelineMapper.clampZoomPxPerSec(999f, tenMinMs), 0.01f)
        assertEquals(minLong, TimelineMapper.clampZoomPxPerSec(0.5f, tenMinMs), 0.01f)
    }

    @Test
    fun `rulerStepMs scales smoothly from 200ms at high zoom to 60s at far zoom out`() {
        assertEquals(200L, TimelineMapper.rulerStepMs(400f))
        assertEquals(500L, TimelineMapper.rulerStepMs(200f))
        assertEquals(1_000L, TimelineMapper.rulerStepMs(100f))
        assertEquals(2_000L, TimelineMapper.rulerStepMs(60f))
        assertEquals(5_000L, TimelineMapper.rulerStepMs(25f))
        assertEquals(10_000L, TimelineMapper.rulerStepMs(12f))
        assertEquals(30_000L, TimelineMapper.rulerStepMs(6f))
        assertEquals(60_000L, TimelineMapper.rulerStepMs(2f))
    }

    @Test
    fun `moveOverlay and trimOverlay shift or slice keyframes and clear anchor`() {
        val ov = OverlayItem(
            id = "ov1",
            kind = OverlayKind.TEXT,
            text = "Hello",
            startMs = 2_000L,
            endMs = 6_000L,
            anchor = TimelineAnchor(clipId = "c1", offsetMs = 500L),
            keyframesX = listOf(FloatKeyframe(tMs = 500L, value = 0.2f), FloatKeyframe(tMs = 3_000L, value = 0.8f)),
            keyframesOpacity = listOf(FloatKeyframe(tMs = 1_000L, value = 0.5f)),
        )

        val moved = EditOps.moveOverlay(listOf(ov), "ov1", newStartMs = 8_000L, maxTimelineMs = 10_000L).single()
        assertEquals(6_000L, moved.startMs)
        assertEquals(10_000L, moved.endMs)
        assertNull(moved.anchor)

        // Extend start left by 1_000ms -> keyframes shift right by 1_000ms so they stay pinned in timeline
        val extended = EditOps.trimOverlay(listOf(ov), "ov1", newStartMs = 1_000L, newEndMs = 6_000L, maxTimelineMs = 10_000L).single()
        assertEquals(1_000L, extended.startMs)
        assertEquals(6_000L, extended.endMs)
        assertNull(extended.anchor)
        assertEquals(listOf(1_500L, 4_000L), extended.keyframesX.map { it.tMs })
        assertEquals(listOf(2_000L), extended.keyframesOpacity.map { it.tMs })

        // Trim start right by 1_000ms and end left by 500ms -> window is [3000, 5500] (dur=2500)
        val trimmed = EditOps.trimOverlay(listOf(ov), "ov1", newStartMs = 3_000L, newEndMs = 5_500L, maxTimelineMs = 10_000L).single()
        assertEquals(3_000L, trimmed.startMs)
        assertEquals(5_500L, trimmed.endMs)
        assertEquals(listOf(0L, 2_000L), trimmed.keyframesX.map { it.tMs })
        assertTrue(trimmed.keyframesX.first().value in 0.2f..0.8f)
        assertTrue(trimmed.keyframesX.all { it.tMs in 0L..2_500L })
        assertTrue(trimmed.keyframesOpacity.all { it.tMs in 0L..2_500L })
    }

    @Test
    fun `trimAudioTrackStart adjusts trimOffsetMs, respects source bounds, clears anchor, and updates keyframes`() {
        val track = AudioOverlayTrack(
            id = "bgm1",
            uriString = "content://audio/1",
            displayName = "Beat",
            startMs = 2_000L,
            durationMs = 4_000L,
            trimOffsetMs = 1_000L,
            sourceDurationMs = 10_000L,
            fadeInMs = 2_500L,
            fadeOutMs = 2_000L,
            anchor = TimelineAnchor(clipId = "c1", offsetMs = 0L),
            keyframesVolume = listOf(FloatKeyframe(tMs = 500L, value = 0.3f), FloatKeyframe(tMs = 2_000L, value = 0.9f)),
        )

        // Trim start right by 1_500ms -> startMs=3500, dur=2500, trimOffset=2500
        val trimmedIn = EditOps.trimAudioTrackStart(listOf(track), "bgm1", newStartMs = 3_500L).single()
        assertEquals(3_500L, trimmedIn.startMs)
        assertEquals(2_500L, trimmedIn.durationMs)
        assertEquals(2_500L, trimmedIn.trimOffsetMs)
        assertNull(trimmedIn.anchor)
        assertTrue(trimmedIn.fadeInMs <= 2_500L)
        assertTrue(trimmedIn.keyframesVolume.all { it.tMs in 0L..2_500L })

        // Extend start left by 2_000ms -> clamped by trimOffsetMs=1_000L so startMs=1000, trimOffset=0, dur=5000
        val extendedOut = EditOps.trimAudioTrackStart(listOf(track), "bgm1", newStartMs = 0L).single()
        assertEquals(1_000L, extendedOut.startMs)
        assertEquals(5_000L, extendedOut.durationMs)
        assertEquals(0L, extendedOut.trimOffsetMs)
        assertEquals(listOf(1_500L, 3_000L), extendedOut.keyframesVolume.map { it.tMs })

        // Trim end shorter clamps fades and slices keyframes
        val trimmedEnd = EditOps.trimAudioTrackEnd(listOf(track), "bgm1", newDurationMs = 1_200L).single()
        assertEquals(1_200L, trimmedEnd.durationMs)
        assertTrue(trimmedEnd.fadeInMs <= 1_200L && trimmedEnd.fadeOutMs <= 1_200L)
        assertTrue(trimmedEnd.keyframesVolume.all { it.tMs in 0L..1_200L })
    }

    @Test
    fun `moveEffectClip and trimEffectClip preserve keyframes and enforce minDurationMs`() {
        val fx = EffectInstance(
            id = "fx1",
            effectId = "glitch_rgb",
            startMs = 2_000L,
            endMs = 5_000L,
            intensity = 0.8f,
            intensityKeyframes = listOf(FloatKeyframe(tMs = 500L, value = 0.4f), FloatKeyframe(tMs = 2_500L, value = 1.0f)),
        )

        val moved = EditOps.moveEffectClip(listOf(fx), "fx1", newStartMs = 9_000L, maxTimelineMs = 10_000L).single()
        assertEquals(7_000L, moved.startMs)
        assertEquals(10_000L, moved.endMs)

        val extended = EditOps.trimEffectClip(listOf(fx), "fx1", newStartMs = 1_000L, newEndMs = 5_000L, maxTimelineMs = 10_000L).single()
        assertEquals(1_000L, extended.startMs)
        assertEquals(5_000L, extended.endMs)
        assertEquals(listOf(1_500L, 3_500L), extended.intensityKeyframes.map { it.tMs })

        val clampedMin = EditOps.trimEffectClip(listOf(fx), "fx1", newStartMs = 4_950L, newEndMs = 5_000L, maxTimelineMs = 10_000L, minDurationMs = 200L).single()
        assertEquals(200L, clampedMin.endMs - clampedMin.startMs)
    }
}
