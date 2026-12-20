package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.SourceLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrSegmentRefinerTest {

    @Test
    fun `merges adjacent incomplete VAD fragments separated by short pause`() {
        val cues = listOf(
            TimedSpeechCue(0L, 1_500L, "我们今天去"),
            TimedSpeechCue(1_750L, 3_200L, "超市买点东西。"),
            TimedSpeechCue(3_350L, 4_500L, "好吗？"),
        )
        val refined = AsrSegmentRefiner.refine(cues)
        assertEquals(2, refined.size)
        assertEquals("我们今天去超市买点东西。", refined[0].text)
        assertEquals(0L, refined[0].startMs)
        assertEquals(3_200L, refined[0].endMs)
        assertEquals("好吗？", refined[1].text)
    }

    @Test
    fun `splits overly long cue at internal sentence punctuation`() {
        val longCue = TimedSpeechCue(
            startMs = 0L,
            endMs = 12_000L,
            text = "今天天气真好，我们一起出去散步吧！顺便去公园拍几张照片留个纪念，晚上再一起去吃火锅。",
        )
        val refined = AsrSegmentRefiner.refine(listOf(longCue))
        assertTrue("Expected cue split into >= 2 segments, got ${refined.size}", refined.size >= 2)
        assertEquals(0L, refined.first().startMs)
        assertEquals(12_000L, refined.last().endMs)
    }

    @Test
    fun `keeps distinct non-punctuated utterances separated by longer pause`() {
        val cues = listOf(
            TimedSpeechCue(0L, 1_000L, "你好朋友"),
            TimedSpeechCue(1_350L, 2_200L, "我先走了"),
        )
        val refined = AsrSegmentRefiner.refine(cues)
        assertEquals(2, refined.size)
        assertEquals("你好朋友", refined[0].text)
        assertEquals("我先走了", refined[1].text)
    }

    @Test
    fun `does not split moderate English sentence at CJK threshold`() {
        val text = "We should check the timing carefully before starting the final dubbing export."
        val cues = listOf(TimedSpeechCue(0L, 4_500L, text))
        val refined = AsrSegmentRefiner.refine(cues, sourceLanguage = SourceLanguage.ENGLISH)
        assertEquals(1, refined.size)
        assertEquals(text, refined[0].text)
    }

    @Test
    fun `merges adjacent Japanese kana fragments without inserting space`() {
        val cues = listOf(
            TimedSpeechCue(0L, 1_200L, "こんにちは"),
            TimedSpeechCue(1_400L, 2_500L, "ありがとう。"),
        )
        val refined = AsrSegmentRefiner.refine(cues, sourceLanguage = SourceLanguage.JAPANESE)
        assertEquals(1, refined.size)
        assertEquals("こんにちはありがとう。", refined[0].text)
    }
}
