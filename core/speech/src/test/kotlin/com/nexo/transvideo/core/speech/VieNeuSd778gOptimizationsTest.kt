package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.speech.ipc.NativeWorkerProtocol
import com.nexo.transvideo.core.speech.ipc.WorkerTtsBatchPayload
import com.nexo.transvideo.core.speech.ipc.WorkerTtsBatchResult
import com.nexo.transvideo.core.speech.ipc.WorkerTtsPayload
import com.nexo.transvideo.core.speech.ipc.WorkerTtsResult
import com.nexo.transvideo.core.speech.vieneu.AudioPostProcessor
import com.nexo.transvideo.core.speech.vieneu.RepetitionHistory
import com.nexo.transvideo.core.speech.vieneu.SamplingScratch
import com.nexo.transvideo.core.speech.vieneu.VieNeuTurboUtils
import com.nexo.transvideo.core.speech.vieneu.VoicePrefixDiskCache
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VieNeuSd778gOptimizationsTest {

    @Test
    fun `primitive repetition history evicts window entries and matches applyPenalty math`() {
        val hist = RepetitionHistory(nChannels = 2, window = 3)
        val ch = hist[0]
        assertFalse(ch.isNotEmpty())
        ch.add(5)
        ch.add(7)
        ch.add(5)
        assertEquals(2, ch.size)
        assertEquals(setOf(5, 7), ch.uniqueCodes())

        // Pushing code 9 evicts oldest 5, leaving [7, 5, 9]
        ch.add(9)
        assertEquals(3, ch.size)
        assertEquals(setOf(5, 7, 9), ch.uniqueCodes())

        // Pushing code 11 evicts 7, leaving [5, 9, 11]
        ch.add(11)
        assertEquals(setOf(5, 9, 11), ch.uniqueCodes())

        // Apply penalty parity: positive divided, negative multiplied
        val logits = FloatArray(16) { i -> if (i == 5) -2.0f else if (i == 9) 4.0f else 1.0f }
        ch.applyPenalty(logits, repPen = 2.0f)
        assertEquals(-4.0f, logits[5], 1e-6f)
        assertEquals(2.0f, logits[9], 1e-6f)
        assertEquals(0.5f, logits[11], 1e-6f)
        assertEquals(1.0f, logits[7], 1e-6f) // evicted, untouched

        // Dynamic capacity growth for high token IDs + negative fallback
        ch.add(5000)
        ch.add(-3)
        assertTrue(ch.uniqueCodes().contains(5000))
        assertTrue(ch.uniqueCodes().contains(-3))
    }

    @Test
    fun `sampleLogitsWithHistory matches legacy sampleLogits deterministically`() {
        val vSize = 128
        val raw = FloatArray(vSize) { i -> sin(i * 0.27).toFloat() * 3.0f }
        val hist = RepetitionHistory(1, window = 16)
        hist[0].add(3)
        hist[0].add(12)
        hist[0].add(45)
        val scratch = SamplingScratch(maxVocab = vSize, maxTopK = 32)

        val greedyLegacy = VieNeuTurboUtils.sampleLogits(
            rawLogits = raw,
            temperature = 0f,
            topK = 25,
            topP = 0.95f,
            repPen = 1.2f,
            prevCodes = hist[0].uniqueCodes(),
            rng = Random(42L),
        )
        val greedyZeroAlloc = VieNeuTurboUtils.sampleLogitsWithHistory(
            rawLogits = raw,
            temperature = 0f,
            topK = 25,
            topP = 0.95f,
            repPen = 1.2f,
            history = hist[0],
            rng = Random(42L),
            scratch = scratch,
        )
        assertEquals(greedyLegacy, greedyZeroAlloc)

        val rngA = Random(2026L)
        val rngB = Random(2026L)
        for (step in 0 until 20) {
            val a = VieNeuTurboUtils.sampleLogits(raw, 0.8f, 25, 0.95f, 1.2f, hist[0].uniqueCodes(), rngA)
            val b = VieNeuTurboUtils.sampleLogitsWithHistory(raw, 0.8f, 25, 0.95f, 1.2f, hist[0], rngB, scratch)
            assertEquals("Mismatch at step $step", a, b)
        }
    }

    @Test
    fun `thermal policy flags avoidPrimeCore and hysteresis prevents thrashing`() {
        val cool = ThermalExecutionMonitor.computeAdaptivePolicy(ThermalExecutionMonitor.STATUS_NONE, 4)
        val light = ThermalExecutionMonitor.computeAdaptivePolicy(ThermalExecutionMonitor.STATUS_LIGHT, 4)
        val warm = ThermalExecutionMonitor.computeAdaptivePolicy(ThermalExecutionMonitor.STATUS_MODERATE, 4)
        assertFalse(cool.avoidPrimeCore)
        assertFalse(light.avoidPrimeCore)
        assertTrue(warm.avoidPrimeCore)

        val tracker = ThermalHysteresisTracker(relaxConfirmations = 2)
        assertEquals(cool, tracker.update(cool))
        // Escalation applies immediately
        assertEquals(warm, tracker.update(warm))
        // First cool reading holds throttled policy
        val held = tracker.update(cool)
        assertEquals(warm.threads, held.threads)
        assertEquals(warm.avoidPrimeCore, held.avoidPrimeCore)
        // Second consecutive cool reading relaxes
        val relaxed = tracker.update(cool)
        assertEquals(cool.threads, relaxed.threads)
        assertFalse(relaxed.avoidPrimeCore)
    }

    @Test
    fun `babbleSuspectFromCodes flags frame-cap hits before MOSS decode`() {
        val cueHit = VieNeuTurboUtils.babbleSuspectFromCodes("<|emotion_1|>", capFrames = 13, nFrames = 12)
        assertNotNull(cueHit)
        assertTrue(cueHit!!.suspect)

        val shortHit = VieNeuTurboUtils.babbleSuspectFromCodes("xin", capFrames = 13, nFrames = 12)
        assertNotNull(shortHit)
        assertTrue(shortHit!!.suspect)

        val normalShort = VieNeuTurboUtils.babbleSuspectFromCodes("xin", capFrames = 13, nFrames = 6)
        assertNull(normalShort)

        val longSentence = VieNeuTurboUtils.babbleSuspectFromCodes("a b e o u i a", capFrames = 40, nFrames = 39)
        assertNull(longSentence)
    }

    @Test
    fun `voice prefix disk cache roundtrips and rejects corrupt or mismatched entries`() {
        val dir = Files.createTempDirectory("nexo_prefix_cache_test").toFile()
        try {
            val file = VoicePrefixDiskCache.cacheFile(dir, spkHash = 12345, spkSize = 192, refHash = -99, refCount = 2, useRefCodes = true, hiddenSize = 4)
            val anchor = floatArrayOf(1f, -2f, 3.5f, 0.25f)
            val refEmbeds = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f)
            VoicePrefixDiskCache.write(file, VoicePrefixDiskCache.Entry(anchor, refRowsCount = 2, refEmbeds = refEmbeds))

            val read = VoicePrefixDiskCache.read(file, expectedHiddenSize = 4, expectedRefCount = 2)
            assertNotNull(read)
            assertArrayEquals(anchor, read!!.anchor, 1e-6f)
            assertArrayEquals(refEmbeds, read.refEmbeds, 1e-6f)

            // Mismatched dimensions rejected cleanly
            assertNull(VoicePrefixDiskCache.read(file, expectedHiddenSize = 8, expectedRefCount = 2))
            assertNull(VoicePrefixDiskCache.read(file, expectedHiddenSize = 4, expectedRefCount = 3))

            // Corrupt magic rejected cleanly
            val corrupt = File(dir, "corrupt.bin").apply { writeBytes(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)) }
            assertNull(VoicePrefixDiskCache.read(corrupt, expectedHiddenSize = 4, expectedRefCount = 0))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `normalizeLoudnessInPlace matches normalizeLoudness and polish stays bounded`() {
        val sr = 48_000
        val input = FloatArray(sr / 10) { i -> (sin(2.0 * PI * 440.0 * i / sr) * 0.08).toFloat() }
        val expected = AudioPostProcessor.normalizeLoudness(input)
        val inPlace = input.copyOf()
        AudioPostProcessor.normalizeLoudnessInPlace(inPlace)
        assertArrayEquals(expected, inPlace, 1e-6f)

        val polished = SpeechAudioPolish.polish(input, sr, SpeechPolishMode.VIENEU_48K)
        assertEquals(input.size, polished.size)
        assertTrue(polished.all { it.isFinite() && abs(it) <= 1.0f })
        assertEquals(0f, polished.first(), 1e-5f) // Edge fade start
        assertEquals(0f, polished.last(), 1e-5f) // Edge fade end
    }

    @Test
    fun `batch IPC payload and legacy payload deserialize cleanly`() {
        assertEquals(13, NativeWorkerProtocol.MSG_TTS_SYNTHESIZE_BATCH)
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val item = WorkerTtsPayload(
            engineKindName = "VIENEU_TURBO",
            modelDir = "/models/turbo",
            modelFile = "vieneu_prefill.onnx",
            text = "Xin chào",
            outputWavPath = "/tmp/a.wav",
            speed = 1.0f,
            noiseScale = 0.667f,
            speakerId = 0,
            referenceAudioPath = "",
            numThreads = 3,
            useGpu = false,
            allowSpinning = false,
            avoidPrimeCore = true,
        )
        val encodedBatch = json.encodeToString(WorkerTtsBatchPayload.serializer(), WorkerTtsBatchPayload(listOf(item)))
        val decodedBatch = json.decodeFromString(WorkerTtsBatchPayload.serializer(), encodedBatch)
        assertEquals(1, decodedBatch.items.size)
        assertFalse(decodedBatch.items[0].allowSpinning)
        assertTrue(decodedBatch.items[0].avoidPrimeCore)

        val resEncoded = json.encodeToString(
            WorkerTtsBatchResult.serializer(),
            WorkerTtsBatchResult(listOf(WorkerTtsResult("/tmp/a.wav", 48_000, 1200L, "ONNX"))),
        )
        val resDecoded = json.decodeFromString(WorkerTtsBatchResult.serializer(), resEncoded)
        assertEquals(1200L, resDecoded.results.single().durationMs)

        // Legacy JSON missing new defaulted fields deserializes with safe defaults
        val legacyJson = """{"engineKindName":"VIENEU_TURBO","modelDir":"/m","modelFile":"p.onnx","text":"Hi","outputWavPath":"/a.wav","speed":1.0,"noiseScale":0.6,"speakerId":0,"referenceAudioPath":"","numThreads":4,"useGpu":false}"""
        val legacyDecoded = json.decodeFromString(WorkerTtsPayload.serializer(), legacyJson)
        assertTrue(legacyDecoded.allowSpinning)
        assertFalse(legacyDecoded.avoidPrimeCore)
    }

    @Test
    fun `qnn runtime helper detects HTP then GPU then absent and formats options`() {
        val dir = Files.createTempDirectory("nexo_qnn_test").toFile()
        try {
            val helper = com.nexo.transvideo.core.speech.vieneu.QnnRuntimeHelper
            assertNull(helper.detectBackendInDir(dir))

            // GPU fallback when only libQnnGpu.so exists
            File(dir, helper.GPU_BACKEND_LIB).writeBytes(byteArrayOf(1))
            val gpu = helper.detectBackendInDir(dir)
            assertNotNull(gpu)
            assertFalse(gpu!!.isHtp)
            assertEquals("QNN-GPU", gpu.backendLabel)

            // HTP preferred when libQnnHtp.so + libQnnSystem.so are both present
            File(dir, helper.HTP_BACKEND_LIB).writeBytes(byteArrayOf(1))
            File(dir, helper.SYSTEM_LIB).writeBytes(byteArrayOf(1))
            val htp = helper.detectBackendInDir(dir)
            assertNotNull(htp)
            assertTrue(htp!!.isHtp)
            assertEquals("QNN-HTP", htp.backendLabel)

            val htpOpts = helper.buildProviderOptions(htp.backendPath, isHtp = true, performanceMode = "burst", enableFp16 = true)
            assertEquals(htp.backendPath, htpOpts["backend_path"])
            assertEquals("burst", htpOpts["htp_performance_mode"])
            assertEquals("1", htpOpts["enable_htp_fp16_precision"])

            val gpuOpts = helper.buildProviderOptions(gpu.backendPath, isHtp = false)
            assertEquals(gpu.backendPath, gpuOpts["backend_path"])
            assertFalse(gpuOpts.containsKey("htp_performance_mode"))

            val adsp = helper.buildAdspLibraryPath(dir.absolutePath, "/custom/dsp;/dsp")
            assertTrue(adsp.startsWith(dir.absolutePath + ";"))
            assertTrue(adsp.contains("/custom/dsp"))
            assertTrue(adsp.contains("/system/lib/rfsa/adsp"))
            assertEquals(1, adsp.split(';').count { it == "/dsp" })
        } finally {
            dir.deleteRecursively()
        }
    }
}
