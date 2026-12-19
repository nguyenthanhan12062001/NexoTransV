package com.nexo.transvideo.core.common

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MajorUpgradesTest {

    @Test
    fun `SubtitleOcrAligner prefers OCR text on overlap and keeps missed high-confidence OCR cues`() {
        val asr = listOf(
            TimedSpeechCue(1_000L, 3_000L, "你好李明"), // noisy ASR
            TimedSpeechCue(5_000L, 6_000L, "走吧"),
        )
        val ocr = listOf(
            OcrSubtitleCue(950L, 3_100L, "你好，黎明", confidence = 0.95f),
            OcrSubtitleCue(8_000L, 9_000L, "快点回来", confidence = 0.9f),
            OcrSubtitleCue(10_000L, 11_000L, "noise", confidence = 0.3f), // ignored low confidence
        )
        val aligned = SubtitleOcrAligner.alignAsrWithOcr(asr, ocr)
        assertEquals(3, aligned.size)
        assertEquals("你好，黎明", aligned[0].text)
        assertEquals(950L, aligned[0].startMs)
        assertEquals(3_100L, aligned[0].endMs)
        assertEquals("走吧", aligned[1].text)
        assertEquals("快点回来", aligned[2].text)
    }

    @Test
    fun `TranslationContextCodec roundtrips metadata cleanly and strips prefix`() {
        val encoded = TranslationContextCodec.encodeLineWithContext(
            sourceText = "你好世界",
            context = TranslationContextCodec.LineContext(
                maxSyllables = 6,
                prevContext = "大家好",
                nextContext = "我们走吧",
                glossary = listOf("黎明" to "Lê Minh"),
            ),
        )
        assertTrue(encoded.startsWith(TranslationContextCodec.CONTEXT_MARKER))
        assertTrue(encoded.contains("MAX_SYL=6"))
        assertTrue(encoded.contains("PREV=大家好"))
        assertTrue(encoded.contains("NEXT=我们走吧"))
        assertTrue(encoded.contains("GLOSS=黎明=>Lê Minh"))
        assertEquals("你好世界", TranslationContextCodec.stripContextPrefix(encoded))
    }

    @Test
    fun `StreamingDubPipeline overlaps producer and consumer preserving index order`() = runTest {
        val consumed = mutableListOf<Pair<Int, String>>()
        StreamingDubPipeline.runOverlapping(
            inputs = listOf("a", "b", "c"),
            bufferCapacity = 2,
            produce = { it.uppercase() },
            consume = { idx, _, out -> consumed.add(idx to out) },
        )
        assertEquals(listOf(0 to "A", 1 to "B", 2 to "C"), consumed)
    }

    @Test
    fun `AnchorTimeAligner computeSyllableBudget scales with slot duration`() {
        val shortBudget = AnchorTimeAligner.computeSyllableBudget(slotMs = 1_000L, msPerSyllable = 225.0, maxSpeedCap = 1.0f)
        val longBudget = AnchorTimeAligner.computeSyllableBudget(slotMs = 4_000L, msPerSyllable = 225.0, maxSpeedCap = 1.0f)
        assertTrue("Expected shortBudget < longBudget ($shortBudget vs $longBudget)", shortBudget < longBudget)
        assertTrue(shortBudget in 2..10)
    }
}
