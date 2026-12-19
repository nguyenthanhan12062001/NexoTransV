package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.PronunciationDictEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VietnameseTtsNormalizerTest {

    @Test
    fun `normalizes years percentages units and currencies into spoken Vietnamese`() {
        assertEquals(
            "Năm hai nghìn không trăm hai mươi tư, tăng mười lăm phần trăm.",
            VietnameseTtsNormalizer.normalize("Năm 2024, tăng 15%."),
        )
        assertEquals(
            "Đi khoảng mười ki lô mét với giá hai mươi lăm đô la Mỹ.",
            VietnameseTtsNormalizer.normalize("Đi khoảng 10 km với giá \$25."),
        )
        assertEquals(
            "Tốc độ sáu mươi ki lô mét trên giờ, nặng hai phẩy năm ki lô gam.",
            VietnameseTtsNormalizer.normalize("Tốc độ 60 km/h, nặng 2,5 kg."),
        )
    }

    @Test
    fun `expands abbreviations and keeps natural pauses`() {
        val out = VietnameseTtsNormalizer.normalize("VD: ở TP.HCM, thời tiết nóng... rất nóng!")
        assertTrue(out.contains("ví dụ"))
        assertTrue(out.contains("thành phố Hồ Chí Minh"))
        assertTrue(out.contains("..."))
    }

    @Test
    fun `applyPronunciationRulesOnly preserves numbers units quotes and protected tags`() {
        val rules = listOf(
            PronunciationDictEntry(id = "1", source = "API", replacement = "ây pi ai"),
            PronunciationDictEntry(id = "2", source = "emotion_1", replacement = "sai"),
        )
        val raw = "<|emotion_1|> Giá 1.000đ, \"25°C\", 10–20% qua API và <en>API</en>."
        val out = VietnameseTtsNormalizer.applyPronunciationRulesOnly(raw, rules)
        assertEquals(
            "<|emotion_1|> Giá 1.000đ, \"25°C\", 10–20% qua ây pi ai và <en>API</en>.",
            out,
        )
    }
}
