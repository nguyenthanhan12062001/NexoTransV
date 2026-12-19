package com.nexo.transvideo.core.common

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
}
