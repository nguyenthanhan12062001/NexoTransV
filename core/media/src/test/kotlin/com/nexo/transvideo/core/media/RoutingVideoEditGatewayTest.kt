package com.nexo.transvideo.core.media

import com.nexo.transvideo.core.media.edit.EditPlan
import com.nexo.transvideo.core.media.edit.EditPlanClip
import com.nexo.transvideo.core.media.edit.EditPlanFilter
import com.nexo.transvideo.core.media.edit.EditPlanMusicTrack
import com.nexo.transvideo.core.media.edit.EditPlanSource
import com.nexo.transvideo.core.media.edit.EditPlanTransition
import com.nexo.transvideo.core.media.edit.EditPlanVideo
import com.nexo.transvideo.core.media.edit.EditRouteDecision
import com.nexo.transvideo.core.media.edit.EditStatus
import com.nexo.transvideo.core.media.edit.RoutingVideoEditGateway
import com.nexo.transvideo.core.media.edit.ThumbStripResult
import com.nexo.transvideo.core.media.edit.TimelineAudioResult
import com.nexo.transvideo.core.media.edit.TimelineVideoResult
import com.nexo.transvideo.core.media.edit.VideoEditException
import com.nexo.transvideo.core.media.edit.VideoEditGateway
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingVideoEditGatewayTest {

    private fun samplePlan(isHdr: Boolean = false) = EditPlan(
        sources = listOf(EditPlanSource(id = "main", uriString = "content://video/1", isHdr = isHdr)),
        expectedDurationUs = 3_000_000L,
    )

    @Test
    fun `route table selects fallback when native missing, sdk below 26, or HDR source`() {
        assertEquals(
            EditRouteDecision.MEDIA3_FALLBACK,
            RoutingVideoEditGateway.chooseRoute(samplePlan(), sdkInt = 34, nativeAvailable = false),
        )
        assertEquals(
            EditRouteDecision.MEDIA3_FALLBACK,
            RoutingVideoEditGateway.chooseRoute(samplePlan(), sdkInt = 25, nativeAvailable = true),
        )
        assertEquals(
            EditRouteDecision.MEDIA3_FALLBACK,
            RoutingVideoEditGateway.chooseRoute(samplePlan(isHdr = true), sdkInt = 34, nativeAvailable = true),
        )
        assertEquals(
            EditRouteDecision.NATIVE,
            RoutingVideoEditGateway.chooseRoute(samplePlan(isHdr = false), sdkInt = 26, nativeAvailable = true),
        )
    }

    @Test
    fun `falls back to Media3 once when native returns UNSUPPORTED or CODEC_ERROR`() = runTest {
        val native = FakeGateway(
            videoResult = Result.failure(VideoEditException(EditStatus.UNSUPPORTED, "E0 stub"))
        )
        val fallback = FakeGateway(
            videoResult = Result.success(TimelineVideoResult("/tmp/out.mp4", 3_000L, "media3_fallback"))
        )
        val router = RoutingVideoEditGateway(
            native = native,
            fallback = fallback,
            sdkIntProvider = { 34 },
            nativeAvailableProvider = { true },
        )

        val result = router.renderVideo(samplePlan()).getOrThrow()
        assertEquals("media3_fallback", result.backendLabel)
        assertEquals(1, native.renderVideoCalls)
        assertEquals(1, fallback.renderVideoCalls)
    }

    @Test
    fun `does not fallback when native returns CANCELLED or INVALID_PLAN`() = runTest {
        val native = FakeGateway(
            videoResult = Result.failure(VideoEditException(EditStatus.CANCELLED, "cancelled"))
        )
        val fallback = FakeGateway(
            videoResult = Result.success(TimelineVideoResult("/tmp/out.mp4", 3_000L, "media3_fallback"))
        )
        val router = RoutingVideoEditGateway(
            native = native,
            fallback = fallback,
            sdkIntProvider = { 34 },
            nativeAvailableProvider = { true },
        )

        val result = router.renderVideo(samplePlan())
        assertTrue(result.isFailure)
        assertEquals(EditStatus.CANCELLED, (result.exceptionOrNull() as VideoEditException).status)
        assertEquals(1, native.renderVideoCalls)
        assertEquals(0, fallback.renderVideoCalls)
    }

    @Test
    fun `skips native completely when HDR source is detected`() = runTest {
        val native = FakeGateway(
            videoResult = Result.success(TimelineVideoResult("/tmp/n.mp4", 3_000L, "nexo_edit"))
        )
        val fallback = FakeGateway(
            videoResult = Result.success(TimelineVideoResult("/tmp/m.mp4", 3_000L, "media3_fallback"))
        )
        val router = RoutingVideoEditGateway(
            native = native,
            fallback = fallback,
            sdkIntProvider = { 34 },
            nativeAvailableProvider = { true },
        )

        val result = router.renderVideo(samplePlan(isHdr = true)).getOrThrow()
        assertEquals("media3_fallback", result.backendLabel)
        assertEquals(0, native.renderVideoCalls)
        assertEquals(1, fallback.renderVideoCalls)
    }

    @Test
    fun `automatically retries with H264 when HEVC render fails with CODEC_ERROR`() = runTest {
        val hevcPlan = samplePlan().copy(
            video = EditPlanVideo(outputMp4Path = "/tmp/out.mp4", codec = "HEVC", codecName = "c2.qti.hevc.encoder")
        )
        val seenCodecs = mutableListOf<String>()
        val native = FakeGateway(
            videoResultProvider = { plan ->
                seenCodecs.add(plan.video.codec)
                if (plan.video.codec == "HEVC") {
                    Result.failure(VideoEditException(EditStatus.CODEC_ERROR, "hevc fail"))
                } else {
                    Result.success(TimelineVideoResult("/tmp/out.mp4", 3_000L, "nexo_edit"))
                }
            }
        )
        val fallback = FakeGateway(
            videoResult = Result.failure(VideoEditException(EditStatus.CODEC_ERROR, "fallback hevc fail"))
        )
        val router = RoutingVideoEditGateway(
            native = native,
            fallback = fallback,
            sdkIntProvider = { 34 },
            nativeAvailableProvider = { true },
        )

        val result = router.renderVideo(hevcPlan).getOrThrow()
        assertEquals("nexo_edit+hevc_fallback_h264", result.backendLabel)
        assertEquals(listOf("HEVC", "H264"), seenCodecs)
    }

    @Test
    fun `EditPlan round-trips E3 filters transitions musicTracks and export config`() {
        val plan = EditPlan(
            sources = listOf(EditPlanSource(id = "main", uriString = "file:///tmp/in.mp4")),
            clips = listOf(
                EditPlanClip(
                    id = "c1",
                    sourceId = "main",
                    srcStartUs = 0L,
                    srcEndUs = 4_000_000L,
                    filter = EditPlanFilter(preset = "VIVID", brightness = 0.05f, contrast = 1.15f, saturation = 1.3f),
                    transitionIn = EditPlanTransition(kind = "WIPE_LEFT", durationUs = 400_000L),
                ),
            ),
            musicTracks = listOf(
                EditPlanMusicTrack(id = "m1", uriString = "file:///tmp/bgm.mp3", startUs = 0L, durationUs = 4_000_000L, volume = 0.5f),
            ),
            expectedDurationUs = 4_000_000L,
            video = EditPlanVideo(
                outputMp4Path = "/tmp/out.mp4",
                fps = 60,
                codec = "HEVC",
                maxHeight = 1080,
                mode = "REENCODE",
                burnInSubtitles = true,
                burnInBilingual = true,
            ),
        )
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(EditPlan.serializer(), json.encodeToString(EditPlan.serializer(), plan))
        assertEquals(plan, decoded)
    }

    private class FakeGateway(
        private val videoResult: Result<TimelineVideoResult> = Result.failure(VideoEditException(EditStatus.UNSUPPORTED, "stub")),
        private val videoResultProvider: ((EditPlan) -> Result<TimelineVideoResult>)? = null,
    ) : VideoEditGateway {
        var renderVideoCalls = 0

        override suspend fun renderAudio(
            plan: EditPlan,
            onProgress: (Float, String) -> Unit,
        ): Result<TimelineAudioResult> = Result.failure(VideoEditException(EditStatus.UNSUPPORTED, "stub"))

        override suspend fun renderVideo(
            plan: EditPlan,
            onProgress: (Float, String) -> Unit,
        ): Result<TimelineVideoResult> {
            renderVideoCalls++
            return videoResultProvider?.invoke(plan) ?: videoResult
        }

        override suspend fun mixDub(
            plan: EditPlan,
            outputWavPath: String,
            onProgress: (Float, String) -> Unit,
        ): Result<TimelineAudioResult> = Result.failure(VideoEditException(EditStatus.UNSUPPORTED, "stub"))

        override suspend fun extractThumbStrip(
            sourceId: String,
            uriString: String,
            timesUs: LongArray,
            maxWidthPx: Int,
            outDir: String,
        ): Result<ThumbStripResult> = Result.failure(VideoEditException(EditStatus.UNSUPPORTED, "stub"))

        override fun cancel() {}
    }
}
