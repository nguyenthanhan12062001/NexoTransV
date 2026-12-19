package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.PronunciationDictEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryJsonCodecTest {

    private val samplePronunciationJson = """
        [
            {
                "id": "preset_api",
                "source": "API",
                "replacement": "ây pi ai"
            },
            {
                "id": "preset_ai",
                "source": "AI",
                "replacement": "ây ai",
                "caseSensitive": true
            },
            {
                "id": "preset_pdf",
                "source": "PDF",
                "replacement": "pi đi ép"
            },
            {
                "id": "preset_tphcm",
                "source": "TP.HCM",
                "replacement": "thành phố Hồ Chí Minh"
            },
            {
                "id": "preset_vnd",
                "source": "VNĐ",
                "replacement": "Việt Nam đồng"
            },
            {
                "id": "preset_nexotts",
                "source": "NexoTTS",
                "replacement": "nếch xô ti ti ét"
            }
        ]
    """.trimIndent()

    @Test
    fun `decodes sample nexotts pronunciation dict JSON accurately`() {
        val decoded = DictionaryJsonCodec.decodePronunciationDict(samplePronunciationJson).getOrThrow()
        assertEquals(6, decoded.size)
        assertEquals(PronunciationDictEntry("preset_api", "API", "ây pi ai", false), decoded[0])
        assertEquals(PronunciationDictEntry("preset_ai", "AI", "ây ai", true), decoded[1])
        assertEquals(PronunciationDictEntry("preset_pdf", "PDF", "pi đi ép", false), decoded[2])
        assertEquals(PronunciationDictEntry("preset_tphcm", "TP.HCM", "thành phố Hồ Chí Minh", false), decoded[3])
        assertEquals(PronunciationDictEntry("preset_vnd", "VNĐ", "Việt Nam đồng", false), decoded[4])
        assertEquals(PronunciationDictEntry("preset_nexotts", "NexoTTS", "nếch xô ti ti ét", false), decoded[5])
    }

    @Test
    fun `round trips pronunciation dict and glossary JSON`() {
        val pron = listOf(
            PronunciationDictEntry("p1", "API", "ây pi ai", false),
            PronunciationDictEntry("p2", "AI", "ây ai", true),
            PronunciationDictEntry("p3", "A \"quoted\"\\term", "đọc \"chuẩn\"", false),
        )
        val encodedPron = DictionaryJsonCodec.encodePronunciationDict(pron)
        assertFalse(encodedPron.contains("\"caseSensitive\": false"))
        val decodedPron = DictionaryJsonCodec.decodePronunciationDict(encodedPron).getOrThrow()
        assertEquals(pron, decodedPron)

        val glossary = listOf(
            DubbingGlossaryEntry("你好", "Xin chào"),
            DubbingGlossaryEntry("人工智能", "Trí tuệ nhân tạo"),
        )
        val encodedGlossary = DictionaryJsonCodec.encodeGlossary(glossary)
        val decodedGlossary = DictionaryJsonCodec.decodeGlossary(encodedGlossary).getOrThrow()
        assertEquals(glossary, decodedGlossary)
    }

    @Test
    fun `decodeAuto detects pronunciation dictionary vs glossary`() {
        val autoPron = DictionaryJsonCodec.decodeAuto(samplePronunciationJson).getOrThrow()
        assertTrue(autoPron is ImportedDictionary.Pronunciation)
        assertEquals(6, (autoPron as ImportedDictionary.Pronunciation).entries.size)

        val glossaryJson = """[{"sourceTerm":"API","targetTerm":"Giao diện lập trình"}]"""
        val autoGlossary = DictionaryJsonCodec.decodeAuto(glossaryJson).getOrThrow()
        assertTrue(autoGlossary is ImportedDictionary.Glossary)
        assertEquals(
            listOf(DubbingGlossaryEntry("API", "Giao diện lập trình")),
            (autoGlossary as ImportedDictionary.Glossary).entries,
        )
    }

    @Test
    fun `merge deduplicates case-insensitively when caseSensitive is false and preserves caseSensitive rules`() {
        val existing = listOf(
            PronunciationDictEntry("1", "API", "old", false),
            PronunciationDictEntry("2", "AI", "ây ai", true),
        )
        val incoming = listOf(
            PronunciationDictEntry("3", "api", "ây pi ai", false),
            PronunciationDictEntry("4", "ai", "ai đó", true),
        )
        val merged = DictionaryJsonCodec.mergePronunciationDict(existing, incoming)
        assertEquals(3, merged.size)
        assertEquals("ây pi ai", merged.first { it.source.equals("api", true) && !it.caseSensitive }.replacement)
        assertEquals("ây ai", merged.first { it.source == "AI" }.replacement)
        assertEquals("ai đó", merged.first { it.source == "ai" }.replacement)

        val mergedGlossary = DictionaryJsonCodec.mergeGlossary(
            existing = listOf(DubbingGlossaryEntry("GPU", "Card đồ họa")),
            incoming = listOf(
                DubbingGlossaryEntry("gpu", "Bộ xử lý đồ họa"),
                DubbingGlossaryEntry("TTS", "Tổng hợp giọng nói"),
            ),
        )
        assertEquals(2, mergedGlossary.size)
        assertEquals("Bộ xử lý đồ họa", mergedGlossary[0].targetTerm)
        assertEquals("Tổng hợp giọng nói", mergedGlossary[1].targetTerm)
    }

    @Test
    fun `normalizer applies pronunciation rules respecting case sensitivity and word boundaries`() {
        val rules = DictionaryJsonCodec.decodePronunciationDict(samplePronunciationJson).getOrThrow()

        val result = VietnameseTtsNormalizer.normalize(
            raw = "Công nghệ AI và ai cũng dùng API, PDF ở TP.HCM bằng VNĐ trên NexoTTS.",
            pronunciationRules = rules,
        )

        assertTrue(result.contains("ây ai"))
        // lowercase "ai" must NOT be replaced because preset_ai has caseSensitive = true
        assertTrue(result.contains("và ai cũng"))
        assertTrue(result.contains("ây pi ai"))
        assertTrue(result.contains("pi đi ép"))
        assertTrue(result.contains("thành phố Hồ Chí Minh"))
        assertTrue(result.contains("Việt Nam đồng"))
        assertTrue(result.contains("nếch xô ti ti ét"))
    }
}
