package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.DubSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SrtCodecTest {

    @Test
    fun `parseSrt handles BOM, CRLF, dot millis, optional index, and multi-line cues`() {
        val raw = "\uFEFF" +
            "2\r\n" +
            "00:00:05.250 --> 00:00:08.500\r\n" +
            "Xin chào bạn\r\n" +
            "Hôm nay thế nào?\r\n" +
            "\r\n" +
            "00:00:01,000 --> 00:00:03,400\r\n" +
            "Dòng đầu tiên\r\n" +
            "\r\n" +
            "3\r\n" +
            "bad timestamp --> nope\r\n" +
            "Bị bỏ qua\r\n" +
            "\r\n" +
            "4\r\n" +
            "00:00:09,000 --> 00:00:08,000\r\n" +
            "Thời gian đảo ngược\r\n"

        val parsed = SrtCodec.parseSrt(raw, projectId = "p1")
        assertEquals(2, parsed.size)

        // Sorted chronologically by startMs
        assertEquals(1_000L, parsed[0].startMs)
        assertEquals(3_400L, parsed[0].endMs)
        assertEquals("Dòng đầu tiên", parsed[0].translatedText)
        assertEquals("", parsed[0].sourceText)
        assertEquals("p1_imp_0_1000", parsed[0].id)

        assertEquals(5_250L, parsed[1].startMs)
        assertEquals(8_500L, parsed[1].endMs)
        assertEquals("Xin chào bạn\nHôm nay thế nào?", parsed[1].translatedText)
        assertEquals(1, parsed[1].index)
    }

    @Test
    fun `toSourceSrt exports original text and round-trips through parseSrt`() {
        val segments = listOf(
            DubSegment(
                id = "s0",
                index = 0,
                startMs = 0L,
                endMs = 2_100L,
                sourceText = "你好世界",
                translatedText = "",
            ),
            DubSegment(
                id = "s1",
                index = 1,
                startMs = 2_500L,
                endMs = 4_800L,
                sourceText = "欢迎来到这里",
                translatedText = "",
                isMuted = true,
            ),
            DubSegment(
                id = "s2",
                index = 2,
                startMs = 5_000L,
                endMs = 7_300L,
                sourceText = "",
                translatedText = "Fallback text",
            ),
        )

        val srt = SrtExporter.toSourceSrt(segments)
        assertTrue(srt.contains("00:00:00,000 --> 00:00:02,100"))
        assertTrue(srt.contains("你好世界"))
        assertTrue(!srt.contains("欢迎来到这里"))
        assertTrue(srt.contains("Fallback text"))

        val roundTripped = SrtCodec.parseSrt(srt, projectId = "p2")
        assertEquals(2, roundTripped.size)
        assertEquals(0L, roundTripped[0].startMs)
        assertEquals(2_100L, roundTripped[0].endMs)
        assertEquals("你好世界", roundTripped[0].translatedText)
        assertEquals(5_000L, roundTripped[1].startMs)
        assertEquals(7_300L, roundTripped[1].endMs)
        assertEquals("Fallback text", roundTripped[1].translatedText)
    }

    @Test
    fun `parseSrt returns empty list for blank or invalid input`() {
        assertTrue(SrtCodec.parseSrt("   \n\n  ", "p").isEmpty())
        assertTrue(SrtCodec.parseSrt("hello world\nno timestamps", "p").isEmpty())
    }
}
