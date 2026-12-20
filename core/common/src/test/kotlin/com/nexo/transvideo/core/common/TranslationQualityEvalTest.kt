package com.nexo.transvideo.core.common

import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DurationFitStatus
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TargetLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rule-based quality guard tests and 24-line Zh->Vi dubbing evaluation harness (P3).
 */
class TranslationQualityEvalTest {

    @Test
    fun `flags residual CJK missing numbers blank output and repeated ngram loops`() {
        val cjk = TranslationQualityGuard.evaluate("你好世界", "Xin chào 世界", SourceLanguage.CHINESE, TargetLanguage.VIETNAMESE)
        assertTrue(cjk.needsReview)
        assertTrue(cjk.issues.any { it.contains("Hán") })

        val missingNum = TranslationQualityGuard.evaluate("总共2024元", "Tổng cộng rất nhiều tiền", SourceLanguage.CHINESE, TargetLanguage.VIETNAMESE)
        assertTrue(missingNum.needsReview)
        assertTrue(missingNum.issues.any { it.contains("số") })

        val loop = TranslationQualityGuard.evaluate(
            "快走吧",
            "đi nhanh đi nhanh đi nhanh đi nhanh đi nhanh đi nhanh",
            SourceLanguage.CHINESE,
            TargetLanguage.VIETNAMESE,
        )
        assertTrue(loop.needsReview)
        assertTrue(loop.issues.any { it.contains("Lặp") })

        val blank = TranslationQualityGuard.evaluate("你好", "   ", SourceLanguage.CHINESE, TargetLanguage.VIETNAMESE)
        assertTrue(blank.needsReview)
        assertEquals(0.0f, blank.confidence, 0.01f)

        val enLeak = TranslationQualityGuard.evaluate(
            "我不知道你在说什么",
            "I don't know what you are talking about",
            SourceLanguage.CHINESE,
            TargetLanguage.VIETNAMESE,
        )
        assertTrue(enLeak.needsReview)
        assertTrue(enLeak.issues.any { it.contains("tiếng Anh") })

        val enSame = TranslationQualityGuard.evaluate(
            "Hello there",
            "Hello there",
            SourceLanguage.ENGLISH,
            TargetLanguage.VIETNAMESE,
        )
        assertTrue(enSame.needsReview)

        val shortOk = TranslationQualityGuard.evaluate("好的", "OK", SourceLanguage.CHINESE, TargetLanguage.VIETNAMESE)
        assertFalse(shortOk.needsReview)
    }

    @Test
    fun `flags residual Japanese kana Korean hangul and Thai script`() {
        val ja = TranslationQualityGuard.evaluate("おはようございます", "Chào buổi sáng おはよう", SourceLanguage.JAPANESE, TargetLanguage.VIETNAMESE)
        assertTrue(ja.needsReview)

        val ko = TranslationQualityGuard.evaluate("안녕하세요 친구야", "Xin chào 친구야", SourceLanguage.KOREAN, TargetLanguage.VIETNAMESE)
        assertTrue(ko.needsReview)

        val th = TranslationQualityGuard.evaluate("สวัสดีครับ", "Xin chào ครับ", SourceLanguage.THAI, TargetLanguage.VIETNAMESE)
        assertTrue(th.needsReview)

        val koClean = TranslationQualityGuard.evaluate("안녕하세요", "Xin chào", SourceLanguage.KOREAN, TargetLanguage.VIETNAMESE)
        assertFalse(koClean.needsReview)
    }

    @Test
    fun `evaluates 24-pair Chinese to Vietnamese reference benchmark with zero defects`() {
        val pairs = listOf(
            Triple(2_000L, "你好，最近怎么样？", "Chào bạn, dạo này sao rồi?"),
            Triple(2_200L, "我昨天刚回到北京。", "Hôm qua tôi mới về Bắc Kinh."),
            Triple(1_800L, "别急，我们慢慢说。", "Đừng vội, cứ từ từ nói thôi."),
            Triple(2_500L, "你怎么这么晚才回来？", "Sao giờ này cậu mới về thế?"),
            Triple(2_200L, "这个价格只要199元。", "Cái này chỉ có 199 tệ thôi."),
            Triple(2_000L, "我们下午3点见面吧。", "Chiều nay 3 giờ gặp nhé."),
            Triple(2_600L, "今天天气真不错，适合出门。", "Hôm nay trời đẹp quá, hợp đi chơi."),
            Triple(2_000L, "你吃过午饭了吗？", "Cậu ăn trưa chưa?"),
            Triple(2_400L, "请帮我把门关上。", "Làm ơn đóng cửa giúp tôi."),
            Triple(2_200L, "我完全同意你的看法。", "Tôi hoàn toàn đồng ý với bạn."),
            Triple(2_000L, "这件事情没那么简单。", "Chuyện này đâu đơn giản vậy."),
            Triple(2_400L, "路上小心，到了告诉我。", "Đi đường cẩn thận, tới nơi nhắn nhé."),
            Triple(2_200L, "我想先休息10分钟。", "Tôi muốn nghỉ 10 phút trước."),
            Triple(2_600L, "老板说明天早上要开会。", "Sếp bảo sáng mai phải họp."),
            Triple(2_200L, "谢谢你一直以来的支持。", "Cảm ơn bạn luôn ủng hộ tôi."),
            Triple(2_400L, "这次活动大概有500人。", "Sự kiện này tầm 500 người."),
            Triple(1_800L, "快点，要迟到了！", "Nhanh lên, sắp muộn rồi!"),
            Triple(2_200L, "我真的不知道发生了什么。", "Tôi thực sự không biết chuyện gì."),
            Triple(2_400L, "把手机静音，电影要开始了。", "Tắt chuông đi, phim sắp chiếu rồi."),
            Triple(2_000L, "你确定要这么做吗？", "Cậu chắc chắn làm thế sao?"),
            Triple(2_400L, "明年的目标是增长20%。", "Mục tiêu năm sau tăng 20%."),
            Triple(2_200L, "这道菜味道太棒了！", "Món này ngon tuyệt vời luôn!"),
            Triple(2_400L, "我们已经等了20分钟了。", "Chúng ta đợi 20 phút rồi đấy."),
            Triple(2_000L, "再见，下次再聊。", "Tạm biệt, lần sau nói tiếp nhé."),
        )

        var cursor = 0L
        var reviewCount = 0
        var emptyCount = 0
        var overflowCount = 0
        for ((idx, triple) in pairs.withIndex()) {
            val (durMs, src, dst) = triple
            if (dst.isBlank()) emptyCount++
            val report = TranslationQualityGuard.evaluate(src, dst, SourceLanguage.CHINESE, TargetLanguage.VIETNAMESE)
            if (report.needsReview) reviewCount++
            val seg = DubSegment("eval_$idx", idx, cursor, cursor + durMs, src, dst)
            val fit = AnchorTimeAligner.evaluateSegment(seg, cursor + durMs + 200L, maxSpeedCap = 1.25f)
            if (fit.fitStatus == DurationFitStatus.OVERFLOW) overflowCount++
            cursor += durMs + 200L
        }

        assertEquals("Empty rate must be 0", 0, emptyCount)
        assertEquals("Quality review flag rate on reference set must be 0", 0, reviewCount)
        assertTrue("Overflow count too high: $overflowCount/${pairs.size}", overflowCount <= 2)
    }

    @Test
    fun `context codec encodes and strips PRON metadata cleanly`() {
        val encoded = TranslationContextCodec.encodeLineWithContext(
            "你别走",
            TranslationContextCodec.LineContext(
                maxSyllables = 6,
                prevContext = "Anh đừng đi mà.",
                speakerPronouns = "anh – em",
                glossary = listOf("北京" to "Bắc Kinh"),
            ),
        )
        assertTrue(encoded.contains("PRON=anh – em"))
        assertTrue(encoded.contains("PREV=Anh đừng đi mà."))
        assertEquals("你别走", TranslationContextCodec.stripContextPrefix(encoded))
        assertFalse(TranslationContextCodec.stripContextPrefix(encoded).contains(TranslationContextCodec.CONTEXT_MARKER))
    }
}
