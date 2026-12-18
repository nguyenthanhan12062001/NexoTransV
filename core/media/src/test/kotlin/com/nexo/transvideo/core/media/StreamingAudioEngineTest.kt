package com.nexo.transvideo.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class StreamingAudioEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createConstantMonoWav(file: File, sampleRate: Int, durationMs: Long, amplitude: Short): File {
        val totalFrames = ((sampleRate * durationMs) / 1000L).toInt()
        val dataBytes = totalFrames * 2L
        BufferedOutputStream(FileOutputStream(file)).use { bos ->
            WavFileUtil.writeMonoWavHeader(bos, sampleRate, dataBytes)
            val bb = ByteBuffer.allocate(totalFrames * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(totalFrames) { bb.putShort(amplitude) }
            bos.write(bb.array())
        }
        return file
    }

    @Test
    fun `timeStretchMonoWav shortens duration when speed exceeds 1x`() {
        val input = createConstantMonoWav(tempFolder.newFile("in.wav"), 16_000, 2_000L, 4000)
        val output = File(tempFolder.root, "stretched.wav")

        StreamingAudioEngine.timeStretchMonoWav(input, output, 1.35f)
        val outInfo = WavFileUtil.readHeader(output)

        assertTrue("Expected shortened duration, got ${outInfo.durationMs}", outInfo.durationMs in 1350L..1650L)
    }

    @Test
    fun `mixMonoTracksStreaming places dubbed clip at exact anchor and ducks original`() {
        val orig = createConstantMonoWav(tempFolder.newFile("orig.wav"), 16_000, 2_000L, 10_000)
        val dub = createConstantMonoWav(tempFolder.newFile("dub.wav"), 16_000, 500L, 8_000)
        val mixed = File(tempFolder.root, "mixed.wav")

        StreamingAudioEngine.mixMonoTracksStreaming(
            originalWav = orig,
            placements = listOf(
                AudioTimelinePlacement(
                    wavPath = dub.absolutePath,
                    startMs = 1_000L,
                    maxDurationMs = 500L,
                    dubVolume = 1.0f,
                )
            ),
            originalVolume = 0.5f,
            autoDucking = true,
            outputWav = mixed,
        )

        val info = WavFileUtil.readHeader(mixed)
        assertEquals(2_000L, info.durationMs)

        val bytes = mixed.readBytes()
        val bb = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray(bytes.size.minus(44) / 2) { bb.short }

        // At 0.2s (frame 3200): outside dub clip -> originalVolume 0.5 * 10000 = ~5000
        assertTrue("Outside speech expected ~5000, got ${samples[3200]}", abs(samples[3200] - 5000) < 300)
        // At 1.25s (frame 20000): middle of dub clip -> ducked orig (0.5 * 0.25 * 10000 = 1250) + dub (8000) = ~9250
        assertTrue("During speech expected ~9250, got ${samples[20000]}", abs(samples[20000] - 9250) < 500)
    }
}
