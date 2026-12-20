package com.nexo.transvideo.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditLayerModelsSerializationTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `legacy minimal DubbingProject json deserializes with safe v2 defaults`() {
        val legacyJson = """
            {
              "id": "proj_legacy",
              "title": "Old Project",
              "sourceUriString": "content://videos/1",
              "durationMs": 5000,
              "segments": [
                {
                  "id": "s1",
                  "index": 0,
                  "startMs": 0,
                  "endMs": 2000,
                  "sourceText": "Hello",
                  "translatedText": "Xin chào"
                }
              ],
              "videoClips": [
                {
                  "id": "c1",
                  "originId": "o1",
                  "srcStartMs": 0,
                  "srcEndMs": 5000
                }
              ]
            }
        """.trimIndent()

        val decoded = json.decodeFromString<DubbingProject>(legacyJson)
        assertEquals("proj_legacy", decoded.id)
        assertTrue(decoded.tracks.isEmpty())
        assertTrue(decoded.markers.isEmpty())
        assertTrue(decoded.effectClips.isEmpty())
        assertTrue(decoded.mainTrackMagnet)
        assertEquals(2, decoded.editSchemaVersion)
        assertTrue(decoded.segments.first().wordTimings.isEmpty())
        val clip = decoded.videoClips.first()
        assertEquals(1f, clip.speed, 0.001f)
        assertFalse(clip.reversed)
        assertEquals(BlendModeKind.NORMAL, clip.blendMode)
        assertEquals(1f, clip.opacity, 0.001f)
    }

    @Test
    fun `full v2 clip, overlay, effects, markers, and word timings round-trip`() {
        val clip = VideoClip(
            id = "c1",
            originId = "o1",
            srcStartMs = 0L,
            srcEndMs = 8_000L,
            speedCurve = SpeedCurve.forPreset(SpeedCurvePreset.HERO),
            reversed = true,
            smoothSlowMo = true,
            blendMode = BlendModeKind.SCREEN,
            opacity = 0.85f,
            mask = LayerMask(shape = MaskShape.HEART, feather = 0.12f, invert = true),
            chromaKey = ChromaKeySpec(enabled = true, strength = 0.42f, shadow = 0.1f, edgeSpill = 0.25f),
            adjustments = ColorAdjustments(exposure = 0.2f, temperature = -0.15f, vignette = 0.3f, lutRef = LutRef("/tmp/a.cube", "Film", 33, 0.8f)),
            volumeKeyframes = listOf(FloatKeyframe(0L, 1f), FloatKeyframe(2000L, 0.3f, EasingSpec(EasingKind.BEZIER))),
            animIn = AnimSpec(AnimPresetKind.ZOOM_IN, 400L),
        )
        val project = DubbingProject(
            id = "proj_v2",
            title = "V2 Edit",
            sourceUriString = "content://videos/2",
            durationMs = 8_000L,
            segments = listOf(
                DubSegment(
                    id = "s1",
                    index = 0,
                    startMs = 0L,
                    endMs = 2_000L,
                    sourceText = "Xin chào bạn",
                    translatedText = "Xin chào bạn",
                    wordTimings = listOf(
                        WordTiming("Xin", 0L, 500L),
                        WordTiming("chào", 500L, 1_100L),
                        WordTiming("bạn", 1_100L, 2_000L),
                    ),
                )
            ),
            videoClips = listOf(clip),
            tracks = listOf(Track("t_vid", TrackKind.VIDEO, 0, "Video", locked = true)),
            markers = listOf(TimelineMarker("m1", 1_500L, "Beat")),
            effectClips = listOf(EffectInstance("e1", "glitch_rgb", 500L, 2_000L, 0.65f)),
            coverFrameMs = 1_200L,
            subtitleTextStyle = TextStyleSpec(fontId = "be_vietnam_pro", karaokeEnabled = true, strokeWidthPx = 5f),
        )

        val encoded = json.encodeToString(project)
        val decoded = json.decodeFromString<DubbingProject>(encoded)
        assertEquals(project, decoded)
        assertNotNull(decoded.videoClips.first().speedCurve)
        assertEquals(20, BuiltInEditCatalog.videoEffects.size)
        assertEquals(12, BuiltInEditCatalog.textTemplates.size)
        assertEquals(12, BuiltInEditCatalog.builtInStickers.size)
    }
}
