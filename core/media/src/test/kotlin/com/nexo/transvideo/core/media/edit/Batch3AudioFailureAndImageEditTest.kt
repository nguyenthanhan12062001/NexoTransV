package com.nexo.transvideo.core.media.edit

import android.graphics.Bitmap
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AndroidMediaProcessor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Batch3AudioFailureAndImageEditTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Test
    fun `renderAudio propagates decode failure instead of writing silent wav for broken clip`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val engine = Media3VideoEditEngine(context = context, dispatchers = testDispatchers)
        val outWav = File(tempFolder.root, "broken_clip_out.wav")
        val missingFile = File(tempFolder.root, "non_existent_video_file.mp4").absolutePath

        val plan = EditPlan(
            sources = listOf(
                EditPlanSource(
                    id = "main",
                    uriString = missingFile,
                    durationUs = 3_000_000L,
                )
            ),
            clips = listOf(
                EditPlanClip(
                    id = "clip_broken",
                    sourceId = "main",
                    srcStartUs = 0L,
                    srcEndUs = 3_000_000L,
                    volume = 1.0f,
                    muted = false,
                )
            ),
            audio = EditPlanAudio(outputWavPath = outWav.absolutePath),
        )

        val result = engine.renderAudio(plan)
        assertTrue(
            "Expected renderAudio to fail when unmuted clip fails to decode audio, got: $result",
            result.isFailure,
        )
        assertTrue(
            "Expected error message to mention failing clip id or decode error, got: ${result.exceptionOrNull()?.message}",
            result.exceptionOrNull()?.message?.contains("clip_broken") == true,
        )
    }

    @Test
    fun `renderAudio skips decode and succeeds cleanly for muted clip`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val engine = Media3VideoEditEngine(context = context, dispatchers = testDispatchers)
        val outWav = File(tempFolder.root, "muted_clip_out.wav")
        val missingFile = File(tempFolder.root, "ignored_when_muted.mp4").absolutePath

        val plan = EditPlan(
            sources = listOf(
                EditPlanSource(
                    id = "main",
                    uriString = missingFile,
                    durationUs = 2_000_000L,
                )
            ),
            clips = listOf(
                EditPlanClip(
                    id = "clip_muted",
                    sourceId = "main",
                    srcStartUs = 0L,
                    srcEndUs = 2_000_000L,
                    volume = 1.0f,
                    muted = true,
                )
            ),
            audio = EditPlanAudio(outputWavPath = outWav.absolutePath),
        )

        val result = engine.renderAudio(plan)
        assertTrue("Muted clip should legitimately render silence: $result", result.isSuccess)
        assertTrue(outWav.exists() && outWav.length() > 44L)
    }

    @Test
    fun `M01 AndroidMediaProcessor reads image metadata with 3000ms default and extracts image thumbnail`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val processor = AndroidMediaProcessor(context = context, dispatchers = testDispatchers)
        val imgFile = File(tempFolder.root, "sample_photo.png")
        val bmp = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        FileOutputStream(imgFile).use { fos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bmp.recycle()

        val meta = processor.readVideoMetadata(imgFile.absolutePath).getOrThrow()
        assertTrue("Expected isImage=true for PNG source", meta.isImage)
        assertFalse("Image source must have hasAudioTrack=false", meta.hasAudioTrack)
        assertEquals(3_000L, meta.durationMs)
        assertEquals(320, meta.width)
        assertEquals(180, meta.height)
        assertTrue("Expected image/* mimeType, got ${meta.mimeType}", meta.mimeType.startsWith("image/"))

        val thumbOut = File(tempFolder.root, "thumb_from_img.jpg")
        val thumbRes = processor.extractThumbnail(
            videoUriString = imgFile.absolutePath,
            timeMs = 1_500L,
            outputJpegPath = thumbOut.absolutePath,
            targetHeightPx = 120,
        )
        assertTrue("Expected extractThumbnail to succeed for image source: $thumbRes", thumbRes.isSuccess)
        assertTrue(thumbOut.exists() && thumbOut.length() > 0L)
    }

    @Test
    fun `M01 renderAudio writes silent track for image mime source`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val engine = Media3VideoEditEngine(context = context, dispatchers = testDispatchers)
        val outWav = File(tempFolder.root, "image_clip_audio.wav")
        val imgFile = File(tempFolder.root, "missing_only_image_skipped.jpg").absolutePath

        val plan = EditPlan(
            sources = listOf(
                EditPlanSource(
                    id = "img1",
                    uriString = imgFile,
                    mimeType = "image/jpeg",
                    durationUs = 3_000_000L,
                )
            ),
            clips = listOf(
                EditPlanClip(
                    id = "clip_img",
                    sourceId = "img1",
                    srcStartUs = 0L,
                    srcEndUs = 3_000_000L,
                    volume = 1.0f,
                    muted = false,
                )
            ),
            audio = EditPlanAudio(outputWavPath = outWav.absolutePath),
        )

        val result = engine.renderAudio(plan)
        assertTrue("Image source should render silent audio track without decode error: $result", result.isSuccess)
        assertTrue(outWav.exists() && outWav.length() > 44L)
    }
}
