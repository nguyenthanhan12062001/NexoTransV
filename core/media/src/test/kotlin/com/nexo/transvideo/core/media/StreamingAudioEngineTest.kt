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

    @Test
    fun `mixMonoTracksStreaming applies smooth fade-out when truncated clip hits maxDurationMs`() {
        val orig = createConstantMonoWav(tempFolder.newFile("orig_silent.wav"), 16_000, 1_500L, 0)
        val dub = createConstantMonoWav(tempFolder.newFile("dub_long.wav"), 16_000, 1_000L, 16_000)
        val mixed = File(tempFolder.root, "mixed_fade.wav")

        StreamingAudioEngine.mixMonoTracksStreaming(
            originalWav = orig,
            placements = listOf(
                AudioTimelinePlacement(
                    wavPath = dub.absolutePath,
                    startMs = 200L,
                    maxDurationMs = 500L, // truncates 1000ms clip at 500ms (endFrame = 11200)
                    dubVolume = 1.0f,
                )
            ),
            originalVolume = 0f,
            autoDucking = false,
            outputWav = mixed,
        )

        val bytes = mixed.readBytes()
        val bb = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray(bytes.size.minus(44) / 2) { bb.short }

        val midFrame = (450L * 16L).toInt()
        val lastClipFrame = (700L * 16L).toInt() - 1
        assertTrue("Expected near full amplitude in middle, got ${samples[midFrame]}", samples[midFrame] > 14_000)
        assertTrue("Expected smooth fade-out near zero at truncation end, got ${samples[lastClipFrame]}", abs(samples[lastClipFrame].toInt()) < 500)
    }

    @Test
    fun `mixStereoTracksStreaming preserves stereo channels and skips ducking for accompaniment stem`() {
        val totalFrames = 16_000 // 1 second @ 16kHz
        val stem = tempFolder.newFile("accompaniment_stereo.wav")
        BufferedOutputStream(FileOutputStream(stem)).use { bos ->
            WavFileUtil.writeStereoWavHeader(bos, 16_000, totalFrames * 4L)
            val bb = ByteBuffer.allocate(totalFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(totalFrames) {
                bb.putShort(10_000) // Left
                bb.putShort(4_000)  // Right
            }
            bos.write(bb.array())
        }
        val dub = createConstantMonoWav(tempFolder.newFile("dub_center.wav"), 16_000, 400L, 6_000)
        val out = File(tempFolder.root, "mixed_stereo.wav")

        StreamingAudioEngine.mixStereoTracksStreaming(
            originalWav = stem,
            placements = listOf(AudioTimelinePlacement(dub.absolutePath, startMs = 200L, maxDurationMs = 400L, dubVolume = 1.0f)),
            originalVolume = 1.0f,
            autoDucking = true,
            outputWav = out,
            isAccompanimentStem = true,
        )

        val outInfo = WavFileUtil.readHeader(out)
        assertEquals(2, outInfo.channels)
        val bytes = out.readBytes()
        val bb = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        val checkFrame = 400 * 16 // middle of dub clip (10000L + 6000dub = ~16000L, 4000R + 6000dub = ~10000R)
        bb.position(checkFrame * 4)
        val l = bb.short.toInt()
        val r = bb.short.toInt()
        assertTrue("Expected unducked L~16000, got $l", abs(l - 16_000) < 400)
        assertTrue("Expected unducked R~10000, got $r", abs(r - 10_000) < 400)
    }

    @Test
    fun `mixMonoTracksStreaming normalizes quiet dub clip loudness when enabled`() {
        val orig = createConstantMonoWav(tempFolder.newFile("orig_norm.wav"), 16_000, 1_000L, 0)
        val quietDub = createConstantMonoWav(tempFolder.newFile("dub_quiet.wav"), 16_000, 500L, 2_000)
        val out = File(tempFolder.root, "mixed_norm.wav")

        StreamingAudioEngine.mixMonoTracksStreaming(
            originalWav = orig,
            placements = listOf(AudioTimelinePlacement(quietDub.absolutePath, startMs = 200L, maxDurationMs = 500L, dubVolume = 1.0f)),
            originalVolume = 0f,
            autoDucking = false,
            outputWav = out,
            normalizeDubClips = true,
        )

        val bytes = out.readBytes()
        val bb = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray(bytes.size.minus(44) / 2) { bb.short }
        val midSample = abs(samples[450 * 16].toInt())
        assertTrue("Expected boosted RMS loudness (>4000), got $midSample", midSample > 4_000)
    }

    @Test
    fun `mixStereoTracksStreaming blends optional vocals stem at requested volume`() {
        val totalFrames = 16_000
        val accomp = tempFolder.newFile("accomp_3stem.wav")
        val vocals = tempFolder.newFile("vocals_3stem.wav")
        BufferedOutputStream(FileOutputStream(accomp)).use { bos ->
            WavFileUtil.writeStereoWavHeader(bos, 16_000, totalFrames * 4L)
            val bb = ByteBuffer.allocate(totalFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(totalFrames) {
                bb.putShort(4_000)
                bb.putShort(4_000)
            }
            bos.write(bb.array())
        }
        BufferedOutputStream(FileOutputStream(vocals)).use { bos ->
            WavFileUtil.writeStereoWavHeader(bos, 16_000, totalFrames * 4L)
            val bb = ByteBuffer.allocate(totalFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(totalFrames) {
                bb.putShort(10_000)
                bb.putShort(10_000)
            }
            bos.write(bb.array())
        }
        val dub = createConstantMonoWav(tempFolder.newFile("dub_3stem.wav"), 16_000, 400L, 6_000)
        val out = File(tempFolder.root, "mixed_3stem.wav")

        StreamingAudioEngine.mixStereoTracksStreaming(
            originalWav = accomp,
            placements = listOf(AudioTimelinePlacement(dub.absolutePath, startMs = 200L, maxDurationMs = 400L, dubVolume = 1.0f)),
            originalVolume = 0.5f,
            autoDucking = false,
            outputWav = out,
            isAccompanimentStem = true,
            vocalsStemWav = vocals,
            vocalsStemVolume = 0.3f,
        )

        val bytes = out.readBytes()
        val bb = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        // Frame 400ms (6400): accomp 0.5*4000=2000 + vocals 0.3*10000=3000 + dub 6000 = 11000
        bb.position(400 * 16 * 4)
        val l = bb.short.toInt()
        val r = bb.short.toInt()
        assertTrue("Expected 3-stem L~11000, got $l", abs(l - 11_000) < 500)
        assertTrue("Expected 3-stem R~11000, got $r", abs(r - 11_000) < 500)
    }

    @Test
    fun `resampleWavToPcm16kMono converts stereo 44kHz wav to 16kHz mono pcm`() {
        val srcRate = 44_100
        val totalFrames = srcRate // 1.0s
        val wav = tempFolder.newFile("vocals_44k.wav")
        BufferedOutputStream(FileOutputStream(wav)).use { bos ->
            WavFileUtil.writeStereoWavHeader(bos, srcRate, totalFrames * 4L)
            val bb = ByteBuffer.allocate(totalFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(totalFrames) {
                bb.putShort(5_000)
                bb.putShort(5_000)
            }
            bos.write(bb.array())
        }
        val pcmOut = File(tempFolder.root, "vocals_16k.pcm")
        val samplesWritten = StreamingAudioEngine.resampleWavToPcm16kMono(wav, pcmOut)

        assertTrue("Expected ~16000 samples for 1s 16kHz mono PCM, got $samplesWritten", samplesWritten in 15_000L..17_000L)
        assertEquals(samplesWritten * 2L, pcmOut.length())
    }
}
