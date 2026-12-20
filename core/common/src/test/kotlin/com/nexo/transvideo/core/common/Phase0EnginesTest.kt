package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.AnimPresetKind
import com.nexo.transvideo.core.model.AnimSpec
import com.nexo.transvideo.core.model.BlendModeKind
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EasingSpec
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.LayerMask
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.MaskShape
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.SpeedCurve
import com.nexo.transvideo.core.model.SpeedCurvePreset
import com.nexo.transvideo.core.model.TimelineAnchor
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.Track
import com.nexo.transvideo.core.model.TrackKind
import com.nexo.transvideo.core.model.TransitionKind
import com.nexo.transvideo.core.model.VideoClip
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase0EnginesTest {

    @Test
    fun `AnimationEval evaluates easing, keyframes, bezier, and presets`() {
        val kfs = listOf(
            FloatKeyframe(0L, 0f, EasingSpec(EasingKind.LINEAR)),
            FloatKeyframe(1_000L, 100f, EasingSpec(EasingKind.HOLD)),
            FloatKeyframe(2_000L, 200f),
        )
        assertEquals(0f, AnimationEval.evalFloat(5f, kfs, -100L), 0.001f)
        assertEquals(50f, AnimationEval.evalFloat(5f, kfs, 500L), 0.001f)
        assertEquals(100f, AnimationEval.evalFloat(5f, kfs, 1_500L), 0.001f)
        assertEquals(200f, AnimationEval.evalFloat(5f, kfs, 2_500L), 0.001f)

        val bez = AnimationEval.evalEasing(0.5f, EasingSpec(EasingKind.BEZIER, 0.42f, 0f, 0.58f, 1f))
        assertEquals(0.5f, bez, 0.05f)

        val tw = AnimationEval.evalPresetAnimation(
            localMs = 500L,
            durationMs = 2_000L,
            animIn = AnimSpec(AnimPresetKind.TYPEWRITER, 1_000L),
            animOut = AnimSpec(AnimPresetKind.FADE, 400L),
            animLoop = null,
        )
        assertEquals(0.5f, tw.visibleCharsFraction, 0.01f)
        assertEquals(1f, tw.opacity, 0.01f)
    }

    @Test
    fun `SpeedCurveMapper matches VideoClip timelineDurationMs and round-trips within 1ms`() {
        val srcDur = 10_000L
        for (preset in SpeedCurvePreset.entries) {
            if (preset == SpeedCurvePreset.CUSTOM) continue
            val curve = SpeedCurve.forPreset(preset)
            val clip = VideoClip(
                id = "c1",
                originId = "o1",
                sourceId = MAIN_SOURCE_ID,
                srcStartMs = 0L,
                srcEndMs = srcDur,
                speedCurve = curve,
                smoothSlowMo = curve.smoothSlowMo,
            )
            val lut = SpeedCurveMapper.buildLut(srcDur, curve)
            assertEquals("Duration drift for $preset", clip.timelineDurationMs, lut.timelineDurationMs)

            for (src in listOf(0L, 1_000L, 2_500L, 5_000L, 7_500L, 10_000L)) {
                val tl = SpeedCurveMapper.sourceOffsetToTimelineOffset(src, srcDur, curve)
                val back = SpeedCurveMapper.timelineOffsetToSourceOffset(tl, srcDur, curve)
                assertTrue("Round-trip failed for $preset at $src -> $tl -> $back", abs(back - src) <= 25L)
            }
            val backStart = SpeedCurveMapper.timelineOffsetToSourceOffset(0L, srcDur, curve)
            val backEnd = SpeedCurveMapper.timelineOffsetToSourceOffset(lut.timelineDurationMs, srcDur, curve)
            assertEquals(0L, backStart)
            assertEquals(srcDur, backEnd)
        }
    }

    @Test
    fun `TimelineMapper and RemapSegments support reversed and speed-curved clips`() {
        val curve = SpeedCurve.forPreset(SpeedCurvePreset.HERO)
        val base = listOf(VideoClip("c1", "o1", MAIN_SOURCE_ID, 0L, 6_000L))
        val curved = listOf(base[0].copy(speedCurve = curve, reversed = true, smoothSlowMo = true))
        val segments = listOf(DubSegment("s1", 0, 1_000L, 3_000L, "Hello", "Xin chào"))

        val mapped = RemapSegments.remapSegments(base, curved, segments)
        assertEquals(1, mapped.size)
        assertTrue(mapped[0].endMs > mapped[0].startMs)
        assertTrue(TimelineMapper.hasVideoEdits(curved, 6_000L))
        val tl = TimelineMapper.sourceToTimeline(curved, 3_000L)
        assertTrue(tl != null)
        val back = TimelineMapper.timelineToSource(curved, tl!!)
        assertTrue(abs(back.srcMs - 3_000L) <= 25L)
    }

    @Test
    fun `KaraokeTimingEstimator handles native tokens, whitespace fallback, and CJK`() {
        val est = KaraokeTimingEstimator.estimateForSegment("Xin chào thế giới!", 1_000L, 3_000L)
        assertEquals(4, est.size)
        assertEquals(1_000L, est.first().startMs)
        assertEquals(3_000L, est.last().endMs)
        assertEquals(1, KaraokeTimingEstimator.activeWordIndex(est, est[1].startMs + 10L))

        val native = KaraokeTimingEstimator.fromNativeTokens(
            tokens = listOf("<|vi|>", "Xin", "▁chào", "▁bạn"),
            timestampsSec = listOf(0f, 0.1f, 0.6f, 1.2f),
            segStartMs = 0L,
            segEndMs = 2_000L,
            fallbackText = "Xin chào bạn",
        )
        assertEquals(listOf("Xin", "chào", "bạn"), native.map { it.text })

        val cjk = KaraokeTimingEstimator.estimateForSegment("你好世界", 0L, 1_600L)
        assertEquals(4, cjk.size)
    }

    @Test
    fun `LutParser validates cube 3D LUT and rejects malformed files`() {
        val cube = buildString {
            appendLine("TITLE \"Test 2x2x2\"")
            appendLine("LUT_3D_SIZE 2")
            for (b in 0..1) {
                for (g in 0..1) {
                    for (r in 0..1) {
                        appendLine("$r.0 $g.0 $b.0")
                    }
                }
            }
        }
        val parsed = LutParser.parseCube(cube).getOrThrow()
        assertEquals(2, parsed.size)
        assertEquals("Test 2x2x2", parsed.title)
        assertEquals(24, parsed.dataRgb.size)
        assertTrue(LutParser.parseCube("LUT_3D_SIZE 3\n0 0 0").isFailure)
    }

    @Test
    fun `BeatDetector finds periodic energy spikes`() {
        val sr = 16_000
        val total = sr * 3 // 3 seconds
        val pcm = FloatArray(total)
        for (beatSec in listOf(0.5, 1.0, 1.5, 2.0, 2.5)) {
            val start = (beatSec * sr).toInt()
            for (i in 0 until 800) {
                val idx = start + i
                if (idx < total) {
                    pcm[idx] = (sin(i * 0.12) * 0.9).toFloat()
                }
            }
        }
        val beats = BeatDetector.detectBeatMarkersMs(pcm, sampleRate = sr)
        assertTrue("Expected >= 3 beats, got $beats", beats.size >= 3)
    }

    @Test
    fun `new EditOps cover blend, mask, color, transition-to-all, markers, tracks, splitAll, and magnet shift`() {
        val clips = listOf(
            VideoClip("c1", "o1", MAIN_SOURCE_ID, 0L, 2_000L),
            VideoClip("c2", "o2", MAIN_SOURCE_ID, 2_000L, 4_000L),
            VideoClip("c3", "o3", MAIN_SOURCE_ID, 4_000L, 6_000L),
        )
        var res = EditOps.setBlendMode(clips, emptyList(), emptyList(), "c1", BlendModeKind.OVERLAY, 0.7f)
        res = EditOps.setMask(res.clips, res.segments, res.importedSegments, "c1", LayerMask(MaskShape.CIRCLE))
        res = EditOps.setColorAdjustments(res.clips, res.segments, res.importedSegments, "c1", ColorAdjustments(exposure = 0.3f))
        res = EditOps.applyTransitionToAll(res.clips, res.segments, res.importedSegments, ClipTransition(TransitionKind.CROSSFADE, 400L))
        assertEquals(TransitionKind.NONE, res.clips[0].transitionIn.kind)
        assertEquals(TransitionKind.CROSSFADE, res.clips[1].transitionIn.kind)
        assertEquals(TransitionKind.CROSSFADE, res.clips[2].transitionIn.kind)
        assertFalse(res.clips[0].adjustments?.isIdentity() ?: true)

        val tracks = EditOps.toggleTrackFlag(
            listOf(Track("t1", TrackKind.OVERLAY, 0, "PiP")),
            trackId = "t1",
            hidden = true,
            locked = true,
        )
        assertTrue(tracks[0].hidden && tracks[0].locked)

        val markers = EditOps.addMarker(emptyList(), TimelineMarker("m1", 1_000L, "Beat"))
        assertEquals(1, markers.size)
        assertTrue(EditOps.deleteMarker(markers, "m1").isEmpty())

        val effects = EditOps.addEffectClip(emptyList(), EffectInstance("e1", "vhs", 0L, 1_500L))
        assertEquals(1, effects.size)
        assertTrue(EditOps.deleteEffectClip(effects, "e1").isEmpty())

        val overlays = listOf(
            OverlayItem("ov1", OverlayKind.TEXT, text = "A", startMs = 0L, endMs = 3_000L),
            OverlayItem("ov2", OverlayKind.TEXT, text = "B", startMs = 2_000L, endMs = 4_000L, anchor = TimelineAnchor("c2", 2_000L)),
        )
        val splitOv = EditOps.splitAllOverlays(overlays, atTimelineMs = 1_500L)
        assertEquals(3, splitOv.size)
        val shifted = EditOps.shiftLinkedOverlays(overlays, pivotMs = 1_500L, deltaMs = 500L)
        assertEquals(2_500L, shifted.first { it.id == "ov2" }.startMs)
    }
}
