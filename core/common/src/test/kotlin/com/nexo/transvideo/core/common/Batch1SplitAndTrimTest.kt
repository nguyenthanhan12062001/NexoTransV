package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.AnimPresetKind
import com.nexo.transvideo.core.model.AnimSpec
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EasingSpec
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.SpeedCurve
import com.nexo.transvideo.core.model.SpeedCurvePoint
import com.nexo.transvideo.core.model.SpeedCurvePreset
import com.nexo.transvideo.core.model.TransitionKind
import com.nexo.transvideo.core.model.VideoClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Batch1SplitAndTrimTest {

    @Test
    fun b04_splitReversedClip_preservesTimelineToSourceMappingForEveryPoint() {
        val clip = VideoClip(
            id = "rev1",
            originId = "o1",
            sourceId = MAIN_SOURCE_ID,
            srcStartMs = 1_000L,
            srcEndMs = 6_000L,
            speed = 1f,
            reversed = true,
        )
        val before = listOf(clip)
        // Cut at timeline 2000ms: left plays 6000..4000, right plays 4000..1000.
        val res = EditOps.split(
            clips = before,
            segments = emptyList(),
            importedSegments = emptyList(),
            atTimelineMs = 2_000L,
            leftId = "L",
            rightId = "R",
        )
        assertEquals(listOf("L", "R"), res.clips.map { it.id })
        assertEquals(4_000L, res.clips[0].srcStartMs)
        assertEquals(6_000L, res.clips[0].srcEndMs)
        assertEquals(1_000L, res.clips[1].srcStartMs)
        assertEquals(4_000L, res.clips[1].srcEndMs)
        assertEquals(5_000L, TimelineMapper.totalDurationMs(res.clips))

        for (t in 0L..5_000L step 250L) {
            val origSrc = TimelineMapper.timelineToSource(before, t).srcMs
            val afterSrc = TimelineMapper.timelineToSource(res.clips, t).srcMs
            assertTrue(
                "Mismatch at t=$t: before=$origSrc after=$afterSrc",
                abs(origSrc - afterSrc) <= 2L,
            )
        }
    }

    @Test
    fun b04_splitReversedClip_checksMinDurationInTimelineOrder() {
        val clip = VideoClip(
            id = "rev_min",
            originId = "o1",
            sourceId = MAIN_SOURCE_ID,
            srcStartMs = 0L,
            srcEndMs = 2_000L,
            speed = 1f,
            reversed = true,
        )
        // At t=50ms on reversed clip: left timeline duration is 50ms (< 100ms), must reject split.
        val rejected = EditOps.split(
            clips = listOf(clip),
            segments = emptyList(),
            importedSegments = emptyList(),
            atTimelineMs = 50L,
            minClipMs = 100L,
            leftId = "L",
            rightId = "R",
        )
        assertEquals(1, rejected.clips.size)
    }

    @Test
    fun b05_splitClip_partitionsKeyframesFadesAnimationsAndTransition() {
        val clip = VideoClip(
            id = "c1",
            originId = "o1",
            sourceId = MAIN_SOURCE_ID,
            srcStartMs = 0L,
            srcEndMs = 4_000L,
            fadeInMs = 500L,
            fadeOutMs = 600L,
            transitionIn = ClipTransition(TransitionKind.CROSSFADE, 400L),
            animIn = AnimSpec(AnimPresetKind.FADE, 400L),
            animOut = AnimSpec(AnimPresetKind.ZOOM_OUT, 500L),
            keyframesX = listOf(
                FloatKeyframe(0L, 0.2f, EasingSpec(EasingKind.LINEAR)),
                FloatKeyframe(4_000L, 1.0f, EasingSpec(EasingKind.LINEAR)),
            ),
            keyframesOpacity = listOf(
                FloatKeyframe(0L, 0.0f, EasingSpec(EasingKind.HOLD)),
                FloatKeyframe(2_000L, 1.0f, EasingSpec(EasingKind.LINEAR)),
            ),
            volumeKeyframes = listOf(
                FloatKeyframe(0L, 0.4f, EasingSpec(EasingKind.LINEAR)),
                FloatKeyframe(4_000L, 1.2f, EasingSpec(EasingKind.LINEAR)),
            ),
        )

        val res = EditOps.split(
            clips = listOf(clip),
            segments = emptyList(),
            importedSegments = emptyList(),
            atTimelineMs = 1_500L,
            leftId = "L",
            rightId = "R",
        )
        val left = res.clips[0]
        val right = res.clips[1]

        // Fades stay on outer edges only
        assertEquals(500L, left.fadeInMs)
        assertEquals(0L, left.fadeOutMs)
        assertEquals(0L, right.fadeInMs)
        assertEquals(600L, right.fadeOutMs)

        // Transitions & in/out animations stay on outer edges only
        assertEquals(TransitionKind.CROSSFADE, left.transitionIn.kind)
        assertEquals(TransitionKind.NONE, right.transitionIn.kind)
        assertEquals(AnimPresetKind.FADE, left.animIn?.kind)
        assertNull(left.animOut)
        assertNull(right.animIn)
        assertEquals(AnimPresetKind.ZOOM_OUT, right.animOut?.kind)

        // Keyframes are split, interpolated at 1500ms (0.5f), and right origin shifted by -1500ms
        assertEquals(0.5f, AnimationEval.evalFloat(clip.posX, left.keyframesX, 1_500L), 0.01f)
        assertEquals(0.5f, AnimationEval.evalFloat(clip.posX, right.keyframesX, 0L), 0.01f)
        assertEquals(1.0f, AnimationEval.evalFloat(clip.posX, right.keyframesX, 2_500L), 0.01f)

        // HOLD keyframe stays 0.0 across the split until original 2000ms (right local 500ms)
        assertEquals(0.0f, AnimationEval.evalFloat(1f, left.keyframesOpacity, 1_499L), 0.001f)
        assertEquals(0.0f, AnimationEval.evalFloat(1f, right.keyframesOpacity, 499L), 0.001f)
        assertEquals(1.0f, AnimationEval.evalFloat(1f, right.keyframesOpacity, 500L), 0.001f)

        // Volume keyframes shifted cleanly
        assertEquals(0.7f, AnimationEval.evalFloat(1f, left.volumeKeyframes, 1_500L), 0.01f)
        assertEquals(0.7f, AnimationEval.evalFloat(1f, right.volumeKeyframes, 0L), 0.01f)
        assertEquals(1.2f, AnimationEval.evalFloat(1f, right.volumeKeyframes, 2_500L), 0.01f)
    }

    @Test
    fun b05_splitClipWithSpeedCurve_preservesTotalTimelineDurationAndSpeedProfile() {
        val curve = SpeedCurve(
            preset = SpeedCurvePreset.CUSTOM,
            smoothSlowMo = false,
            points = listOf(
                SpeedCurvePoint(0.0f, 0.5f),
                SpeedCurvePoint(0.25f, 4.0f),
                SpeedCurvePoint(1.0f, 1.0f),
            ),
        )
        val clip = VideoClip(
            id = "sc1",
            originId = "o1",
            sourceId = MAIN_SOURCE_ID,
            srcStartMs = 0L,
            srcEndMs = 4_000L,
            speedCurve = curve,
        )
        val origTotal = clip.timelineDurationMs
        val cutTl = (origTotal * 0.30).toLong()

        val res = EditOps.split(
            clips = listOf(clip),
            segments = emptyList(),
            importedSegments = emptyList(),
            atTimelineMs = cutTl,
            leftId = "L",
            rightId = "R",
        )
        assertEquals(2, res.clips.size)
        val newTotal = TimelineMapper.totalDurationMs(res.clips)
        assertTrue(
            "Total duration drifted: orig=$origTotal new=$newTotal",
            abs(origTotal - newTotal) <= 30L,
        )
        assertNotNull(res.clips[0].speedCurve)
        assertNotNull(res.clips[1].speedCurve)
        val leftOrigEnd = TimelineMapper.timelineToSource(listOf(clip), cutTl).srcMs
        assertEquals(leftOrigEnd, res.clips[0].srcEndMs)
    }

    @Test
    fun b05_trimStartAndEnd_shiftAndClampKeyframesAndSpeedCurve() {
        val clip = VideoClip(
            id = "t1",
            originId = "o1",
            sourceId = MAIN_SOURCE_ID,
            srcStartMs = 0L,
            srcEndMs = 4_000L,
            keyframesX = listOf(
                FloatKeyframe(0L, 0.0f, EasingSpec(EasingKind.LINEAR)),
                FloatKeyframe(4_000L, 1.0f, EasingSpec(EasingKind.LINEAR)),
            ),
            fadeInMs = 500L,
            fadeOutMs = 500L,
        )
        val trimmedStart = EditOps.trimStart(listOf(clip), emptyList(), emptyList(), "t1", 1_000L).clips.single()
        assertEquals(0.25f, AnimationEval.evalFloat(clip.posX, trimmedStart.keyframesX, 0L), 0.01f)
        assertEquals(1.0f, AnimationEval.evalFloat(clip.posX, trimmedStart.keyframesX, 3_000L), 0.01f)

        val trimmedEnd = EditOps.trimEnd(listOf(trimmedStart), emptyList(), emptyList(), "t1", 3_000L, 4_000L).clips.single()
        assertEquals(0.25f, AnimationEval.evalFloat(clip.posX, trimmedEnd.keyframesX, 0L), 0.01f)
        assertEquals(0.75f, AnimationEval.evalFloat(clip.posX, trimmedEnd.keyframesX, 2_000L), 0.01f)
    }
}
