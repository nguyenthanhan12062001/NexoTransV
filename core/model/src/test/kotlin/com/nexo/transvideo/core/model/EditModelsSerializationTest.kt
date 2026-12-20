package com.nexo.transvideo.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditModelsSerializationTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `legacy DubbingProject JSON without edit fields deserializes with safe defaults`() {
        val legacyJson = """
            {
              "id": "p1",
              "title": "Demo",
              "sourceUriString": "content://media/video/1",
              "durationMs": 12000
            }
        """.trimIndent()

        val project = json.decodeFromString(DubbingProject.serializer(), legacyJson)
        assertEquals("p1", project.id)
        assertTrue(project.videoClips.isEmpty())
        assertTrue(project.mediaSources.isEmpty())
        assertEquals(CanvasAspect.ORIGINAL, project.canvas.aspect)
        assertEquals(CanvasFit.CONTAIN, project.canvas.fit)
        assertEquals(VideoExportMode.AUTO, project.exportConfig.mode)
        assertTrue(project.overlays.isEmpty())
        assertEquals(0, project.editRevision)
        assertEquals("content://media/video/1", project.resolveSourceUri())
        assertEquals("content://media/video/1", project.resolveSourceUri(MAIN_SOURCE_ID))
        assertNull(project.resolveSourceUri("extra_1"))
    }

    @Test
    fun `resolveSourceUri finds secondary media source and round-trips edit fields`() {
        val project = DubbingProject(
            id = "p2",
            title = "Edited",
            sourceUriString = "content://main/1",
            durationMs = 10_000L,
            mediaSources = listOf(
                MediaSource(id = "extra_1", uriString = "content://extra/2", durationMs = 4_000L)
            ),
            videoClips = listOf(
                VideoClip(
                    id = "c1",
                    originId = "o1",
                    sourceId = MAIN_SOURCE_ID,
                    srcStartMs = 0L,
                    srcEndMs = 6_000L,
                    speed = 1.5f,
                    crop = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f),
                ),
                VideoClip(
                    id = "c2",
                    originId = "o2",
                    sourceId = "extra_1",
                    srcStartMs = 500L,
                    srcEndMs = 3_500L,
                ),
            ),
            canvas = CanvasSpec(aspect = CanvasAspect.RATIO_9_16, fit = CanvasFit.COVER),
            editRevision = 3,
        )

        val encoded = json.encodeToString(DubbingProject.serializer(), project)
        val decoded = json.decodeFromString(DubbingProject.serializer(), encoded)
        assertEquals(project, decoded)
        assertEquals("content://main/1", decoded.resolveSourceUri(MAIN_SOURCE_ID))
        assertEquals("content://extra/2", decoded.resolveSourceUri("extra_1"))
        assertEquals(4_000L, decoded.videoClips[0].timelineDurationMs)
    }

    @Test
    fun `round-trips E3 filter, transition, music track, overlay colors, and burn-in config`() {
        val project = DubbingProject(
            id = "p_e3",
            title = "E3_Ser",
            sourceUriString = "content://main/e3",
            durationMs = 8_000L,
            videoClips = listOf(
                VideoClip(
                    id = "c1",
                    originId = "o1",
                    srcStartMs = 0L,
                    srcEndMs = 8_000L,
                    filter = ClipFilter(FilterPreset.CINEMA, brightness = 0.1f, contrast = 1.2f, saturation = 0.85f),
                    transitionIn = ClipTransition(TransitionKind.CROSSFADE, durationMs = 600L),
                ),
            ),
            overlays = listOf(
                OverlayItem(
                    id = "ov1",
                    kind = OverlayKind.TEXT,
                    text = "Tiêu đề",
                    startMs = 500L,
                    endMs = 3_500L,
                    colorArgb = 0xFFFFE066.toInt(),
                    bgColorArgb = 0x99101018.toInt(),
                ),
            ),
            musicTracks = listOf(
                AudioOverlayTrack(
                    id = "m1",
                    uriString = "content://media/audio/9",
                    displayName = "BGM.mp3",
                    startMs = 0L,
                    durationMs = 6_000L,
                    volume = 0.45f,
                    fadeInMs = 300L,
                    fadeOutMs = 500L,
                ),
            ),
            exportConfig = VideoExportConfig(
                mode = VideoExportMode.REENCODE,
                maxHeight = 1080,
                fps = 60,
                codec = ExportCodec.HEVC,
                burnInSubtitles = true,
                burnInBilingual = true,
            ),
        )

        val encoded = json.encodeToString(DubbingProject.serializer(), project)
        val decoded = json.decodeFromString(DubbingProject.serializer(), encoded)
        assertEquals(project, decoded)
        assertEquals(false, decoded.videoClips[0].filter.isIdentity())
        assertEquals(true, decoded.videoClips[0].transitionIn.isEnabled())
        assertEquals(true, ClipFilter().isIdentity())
    }
}
