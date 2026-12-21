package com.nexo.transvideo.core.model

import kotlinx.serialization.Serializable

/**
 * CapCut-style Phase 0 foundation models: tracks, keyframes, easing, speed curves,
 * blend modes, masks, chroma key, deep color grading, effects, text styling,
 * animations, markers, anchors, export presets, and word-level karaoke timings.
 * All fields have safe defaults so legacy `project.json` files deserialize cleanly.
 */

@Serializable
enum class TrackKind {
    VIDEO,
    OVERLAY,
    TEXT,
    STICKER,
    AUDIO,
    EFFECT,
    SUBTITLE,
}

@Serializable
data class Track(
    val id: String,
    val kind: TrackKind,
    val index: Int = 0,
    val name: String = "",
    val hidden: Boolean = false,
    val locked: Boolean = false,
    val muted: Boolean = false,
)

@Serializable
enum class EasingKind {
    LINEAR,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
    HOLD,
    BEZIER,
}

@Serializable
data class EasingSpec(
    val kind: EasingKind = EasingKind.LINEAR,
    val cp1x: Float = 0.42f,
    val cp1y: Float = 0f,
    val cp2x: Float = 0.58f,
    val cp2y: Float = 1f,
)

@Serializable
data class FloatKeyframe(
    val tMs: Long,
    val value: Float,
    val easing: EasingSpec = EasingSpec(),
)

@Serializable
data class AnimatedFloat(
    val base: Float,
    val keyframes: List<FloatKeyframe> = emptyList(),
)

@Serializable
data class ColorKeyframe(
    val tMs: Long,
    val argb: Int,
    val easing: EasingSpec = EasingSpec(),
)

@Serializable
data class AnimatedColor(
    val baseArgb: Int,
    val keyframes: List<ColorKeyframe> = emptyList(),
)

@Serializable
data class AnimatedTransform(
    val x: AnimatedFloat = AnimatedFloat(0.5f),
    val y: AnimatedFloat = AnimatedFloat(0.5f),
    val scaleX: AnimatedFloat = AnimatedFloat(1f),
    val scaleY: AnimatedFloat = AnimatedFloat(1f),
    val rotationDeg: AnimatedFloat = AnimatedFloat(0f),
)

@Serializable
data class SpeedCurvePoint(
    val tNorm: Float,
    val speed: Float,
)

@Serializable
enum class SpeedCurvePreset(val displayNameVi: String) {
    CUSTOM("Tùy chỉnh"),
    MONTAGE("Montage"),
    HERO("Hero"),
    BULLET("Bullet"),
    JUMP_CUT("Jump Cut"),
    FLASH_IN("Flash In"),
    FLASH_OUT("Flash Out"),
}

@Serializable
data class SpeedCurve(
    val points: List<SpeedCurvePoint> = emptyList(),
    val preset: SpeedCurvePreset = SpeedCurvePreset.CUSTOM,
    val smoothSlowMo: Boolean = false,
) {
    fun isActive(): Boolean = points.size >= 2

    companion object {
        fun forPreset(preset: SpeedCurvePreset): SpeedCurve = when (preset) {
            SpeedCurvePreset.CUSTOM -> SpeedCurve(
                points = listOf(SpeedCurvePoint(0f, 1f), SpeedCurvePoint(1f, 1f)),
                preset = preset,
            )
            SpeedCurvePreset.MONTAGE -> SpeedCurve(
                points = listOf(
                    SpeedCurvePoint(0f, 1.0f),
                    SpeedCurvePoint(0.25f, 3.0f),
                    SpeedCurvePoint(0.5f, 0.5f),
                    SpeedCurvePoint(0.75f, 2.5f),
                    SpeedCurvePoint(1f, 1.0f),
                ),
                preset = preset,
            )
            SpeedCurvePreset.HERO -> SpeedCurve(
                points = listOf(
                    SpeedCurvePoint(0f, 1.5f),
                    SpeedCurvePoint(0.35f, 0.35f),
                    SpeedCurvePoint(0.65f, 0.35f),
                    SpeedCurvePoint(1f, 2.2f),
                ),
                preset = preset,
                smoothSlowMo = true,
            )
            SpeedCurvePreset.BULLET -> SpeedCurve(
                points = listOf(
                    SpeedCurvePoint(0f, 3.5f),
                    SpeedCurvePoint(0.3f, 0.25f),
                    SpeedCurvePoint(0.7f, 0.25f),
                    SpeedCurvePoint(1f, 3.5f),
                ),
                preset = preset,
                smoothSlowMo = true,
            )
            SpeedCurvePreset.JUMP_CUT -> SpeedCurve(
                points = listOf(
                    SpeedCurvePoint(0f, 0.5f),
                    SpeedCurvePoint(0.2f, 4.0f),
                    SpeedCurvePoint(0.4f, 0.5f),
                    SpeedCurvePoint(0.6f, 4.0f),
                    SpeedCurvePoint(0.8f, 0.5f),
                    SpeedCurvePoint(1f, 2.0f),
                ),
                preset = preset,
            )
            SpeedCurvePreset.FLASH_IN -> SpeedCurve(
                points = listOf(
                    SpeedCurvePoint(0f, 4.0f),
                    SpeedCurvePoint(0.35f, 1.0f),
                    SpeedCurvePoint(1f, 0.8f),
                ),
                preset = preset,
            )
            SpeedCurvePreset.FLASH_OUT -> SpeedCurve(
                points = listOf(
                    SpeedCurvePoint(0f, 0.8f),
                    SpeedCurvePoint(0.65f, 1.0f),
                    SpeedCurvePoint(1f, 4.0f),
                ),
                preset = preset,
            )
        }
    }
}

@Serializable
enum class BlendModeKind(val displayNameVi: String) {
    NORMAL("Bình thường"),
    SCREEN("Sáng màn hình"),
    MULTIPLY("Nhân màu"),
    OVERLAY("Phủ chập"),
    ADD("Cộng sáng"),
    SOFT_LIGHT("Ánh sáng dịu"),
    DARKEN("Tối hơn"),
    LIGHTEN("Sáng hơn"),
}

@Serializable
enum class MaskShape(val displayNameVi: String) {
    NONE("Không"),
    LINEAR("Ngang"),
    MIRROR("Gương"),
    CIRCLE("Tròn"),
    RECTANGLE("Chữ nhật"),
    HEART("Tim"),
    STAR("Sao"),
    SPLIT("Chia đôi"),
    FILMSTRIP("Dải phim"),
    DRAW("Vẽ tay"),
}

@Serializable
data class LayerMask(
    val shape: MaskShape = MaskShape.NONE,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val width: Float = 0.6f,
    val height: Float = 0.6f,
    val cornerRadius: Float = 0.08f,
    val rotationDeg: Float = 0f,
    val feather: Float = 0.05f,
    val invert: Boolean = false,
    val drawPathNormalized: List<Float> = emptyList(),
) {
    fun isActive(): Boolean = shape != MaskShape.NONE
}

@Serializable
data class ChromaKeySpec(
    val enabled: Boolean = false,
    val keyColorArgb: Int = 0xFF00FF00.toInt(),
    val strength: Float = 0.35f,
    val shadow: Float = 0.15f,
    val edgeSpill: Float = 0.2f,
)

@Serializable
data class HslBand(
    val hueShift: Float = 0f,
    val saturation: Float = 0f,
    val lightness: Float = 0f,
)

@Serializable
data class ColorWheelValue(
    val r: Float = 0f,
    val g: Float = 0f,
    val b: Float = 0f,
    val luminance: Float = 0f,
)

@Serializable
data class ColorWheels(
    val shadows: ColorWheelValue = ColorWheelValue(),
    val midtones: ColorWheelValue = ColorWheelValue(),
    val highlights: ColorWheelValue = ColorWheelValue(),
)

@Serializable
data class ToneCurves(
    val lumaPoints: List<Float> = listOf(0f, 0f, 0.5f, 0.5f, 1f, 1f),
    val redPoints: List<Float> = listOf(0f, 0f, 1f, 1f),
    val greenPoints: List<Float> = listOf(0f, 0f, 1f, 1f),
    val bluePoints: List<Float> = listOf(0f, 0f, 1f, 1f),
)

@Serializable
data class LutRef(
    val path: String = "",
    val name: String = "",
    val size: Int = 33,
    val intensity: Float = 1f,
)

@Serializable
data class ColorAdjustments(
    val exposure: Float = 0f,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val vibrance: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val whites: Float = 0f,
    val blacks: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val fade: Float = 0f,
    val sharpen: Float = 0f,
    val vignette: Float = 0f,
    val grain: Float = 0f,
    val hslBands: List<HslBand> = emptyList(),
    val wheels: ColorWheels = ColorWheels(),
    val curves: ToneCurves = ToneCurves(),
    val lutRef: LutRef? = null,
) {
    fun isIdentity(): Boolean =
        exposure == 0f && brightness == 0f && contrast == 0f && saturation == 0f &&
            vibrance == 0f && highlights == 0f && shadows == 0f && whites == 0f && blacks == 0f &&
            temperature == 0f && tint == 0f && fade == 0f && sharpen == 0f &&
            vignette == 0f && grain == 0f &&
            hslBands.all { it.hueShift == 0f && it.saturation == 0f && it.lightness == 0f } &&
            wheels == ColorWheels() &&
            curves == ToneCurves() &&
            lutRef == null
}

@Serializable
enum class EffectCategory(val displayNameVi: String) {
    BASIC("Cơ bản"),
    RETRO("Cổ điển"),
    GLITCH("Nhiễu / Glitch"),
    LIGHT("Ánh sáng"),
    DISTORT("Biến dạng"),
}

@Serializable
data class EffectInstance(
    val id: String,
    val effectId: String,
    val startMs: Long = 0L,
    val endMs: Long = 3_000L,
    val intensity: Float = 0.7f,
    val speed: Float = 1.0f,
    val params: Map<String, Float> = emptyMap(),
    val applyToAll: Boolean = true,
    val enabled: Boolean = true,
    val clipId: String? = null,
    val intensityKeyframes: List<FloatKeyframe> = emptyList(),
)

@Serializable
enum class AnimPresetKind(val displayNameVi: String) {
    NONE("Không"),
    FADE("Mờ dần"),
    SLIDE_LEFT("Trượt trái"),
    SLIDE_RIGHT("Trượt phải"),
    SLIDE_UP("Trượt lên"),
    SLIDE_DOWN("Trượt xuống"),
    ZOOM_IN("Phóng vào"),
    ZOOM_OUT("Thu ra"),
    POP("Bật nảy"),
    BOUNCE("Nhún"),
    TYPEWRITER("Gõ chữ"),
    BLUR_IN("Mờ nét"),
    PULSE("Nhịp đập"),
    SHAKE("Rung lắc"),
    FLOAT("Lơ lửng"),
}

@Serializable
data class AnimSpec(
    val kind: AnimPresetKind = AnimPresetKind.NONE,
    val durationMs: Long = 500L,
)

@Serializable
enum class TextAlignKind {
    LEFT,
    CENTER,
    RIGHT,
}

@Serializable
data class TextStyleSpec(
    val fontId: String = "plus_jakarta_sans",
    val strokeColorArgb: Int = 0xFF000000.toInt(),
    val strokeWidthPx: Float = 0f,
    val shadowColorArgb: Int = 0x99000000.toInt(),
    val shadowOffsetX: Float = 0f,
    val shadowOffsetY: Float = 2f,
    val shadowBlurPx: Float = 0f,
    val bgCornerRadiusPx: Float = 12f,
    val gradientEndArgb: Int? = null,
    val align: TextAlignKind = TextAlignKind.CENTER,
    val letterSpacing: Float = 0f,
    val lineHeightMultiplier: Float = 1.15f,
    val bold: Boolean = true,
    val italic: Boolean = false,
    val karaokeEnabled: Boolean = false,
    val karaokeActiveColorArgb: Int = 0xFFFFD54F.toInt(),
)

@Serializable
data class TextTemplatePreset(
    val id: String,
    val nameVi: String,
    val sampleText: String,
    val colorArgb: Int,
    val bgColorArgb: Int,
    val fontSizeSp: Float,
    val style: TextStyleSpec,
    val animIn: AnimSpec = AnimSpec(),
)

@Serializable
data class TimelineAnchor(
    val clipId: String,
    val offsetMs: Long = 0L,
)

@Serializable
data class TimelineMarker(
    val id: String,
    val tMs: Long,
    val label: String = "",
    val colorArgb: Int = 0xFFFFD54F.toInt(),
)

@Serializable
data class WordTiming(
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

@Serializable
enum class ExportPlatformPreset(
    val displayNameVi: String,
    val aspect: CanvasAspect,
    val maxHeight: Int,
    val fps: Int,
    val bitrateKbps: Int,
) {
    CUSTOM("Tùy chỉnh", CanvasAspect.ORIGINAL, 0, 0, 0),
    TIKTOK_9_16("TikTok / Shorts 9:16", CanvasAspect.RATIO_9_16, 1920, 30, 10_000),
    REELS_9_16("Reels 9:16 (60fps)", CanvasAspect.RATIO_9_16, 1920, 60, 14_000),
    YOUTUBE_1080P("YouTube 1080p", CanvasAspect.RATIO_16_9, 1080, 30, 12_000),
    YOUTUBE_4K("YouTube 4K", CanvasAspect.RATIO_16_9, 2160, 60, 35_000),
    SQUARE_1_1("Vuông 1:1", CanvasAspect.RATIO_1_1, 1080, 30, 8_000),
}

object BuiltInEditCatalog {
    val videoEffects: List<Triple<String, String, EffectCategory>> = listOf(
        Triple("blur_gaussian", "Mờ Gaussian", EffectCategory.BASIC),
        Triple("blur_radial", "Mờ tỏa tròn", EffectCategory.BASIC),
        Triple("vignette", "Viền tối", EffectCategory.BASIC),
        Triple("sharpen", "Tăng nét", EffectCategory.BASIC),
        Triple("zoom_pulse", "Nhịp Zoom", EffectCategory.BASIC),
        Triple("camera_shake", "Rung máy", EffectCategory.BASIC),
        Triple("glitch_rgb", "Glitch RGB", EffectCategory.GLITCH),
        Triple("scanline", "Sọc TV", EffectCategory.GLITCH),
        Triple("vhs", "Băng VHS", EffectCategory.RETRO),
        Triple("film_grain", "Hạt phim", EffectCategory.RETRO),
        Triple("sepia_old", "Phim cũ", EffectCategory.RETRO),
        Triple("duotone", "Hai tông màu", EffectCategory.RETRO),
        Triple("light_leak", "Lộ sáng", EffectCategory.LIGHT),
        Triple("flash_white", "Chớp sáng", EffectCategory.LIGHT),
        Triple("neon_glow", "Phát sáng Neon", EffectCategory.LIGHT),
        Triple("pixelate", "Điểm ảnh", EffectCategory.DISTORT),
        Triple("mirror_split", "Gương đôi", EffectCategory.DISTORT),
        Triple("kaleidoscope", "Kính vạn hoa", EffectCategory.DISTORT),
        Triple("wave_distort", "Gợn sóng", EffectCategory.DISTORT),
        Triple("chromatic", "Tách sắc", EffectCategory.DISTORT),
        Triple("rgb_split", "Tách RGB", EffectCategory.GLITCH),
        Triple("motion_blur", "Mờ chuyển động", EffectCategory.BASIC),
        Triple("noise_static", "Nhiễu hạt TV", EffectCategory.GLITCH),
        Triple("light_bloom", "Hào quang sáng", EffectCategory.LIGHT),
        Triple("fisheye_distort", "Mắt cá", EffectCategory.DISTORT),
    )

    val textTemplates: List<TextTemplatePreset> = listOf(
        TextTemplatePreset(
            id = "tiktok_bold",
            nameVi = "TikTok Viền đậm",
            sampleText = "PHỤ ĐỀ NỔI BẬT",
            colorArgb = 0xFFFFFFFF.toInt(),
            bgColorArgb = 0x00000000,
            fontSizeSp = 24f,
            style = TextStyleSpec(fontId = "be_vietnam_pro", strokeColorArgb = 0xFF000000.toInt(), strokeWidthPx = 6f, shadowBlurPx = 6f),
            animIn = AnimSpec(AnimPresetKind.POP, 280L),
        ),
        TextTemplatePreset(
            id = "karaoke_gold",
            nameVi = "Karaoke Vàng",
            sampleText = "Chạy từng chữ mượt mà",
            colorArgb = 0xFFFFFFFF.toInt(),
            bgColorArgb = 0x99000000.toInt(),
            fontSizeSp = 22f,
            style = TextStyleSpec(fontId = "montserrat", strokeWidthPx = 4f, karaokeEnabled = true, karaokeActiveColorArgb = 0xFFFFD54F.toInt()),
            animIn = AnimSpec(AnimPresetKind.FADE, 220L),
        ),
        TextTemplatePreset(
            id = "cinema_clean",
            nameVi = "Điện ảnh tối giản",
            sampleText = "Câu chuyện bắt đầu...",
            colorArgb = 0xFFFFF8E1.toInt(),
            bgColorArgb = 0x00000000,
            fontSizeSp = 20f,
            style = TextStyleSpec(fontId = "merriweather", shadowBlurPx = 8f, shadowOffsetY = 3f, bold = false, letterSpacing = 0.04f),
            animIn = AnimSpec(AnimPresetKind.FADE, 600L),
        ),
        TextTemplatePreset(
            id = "neon_cyber",
            nameVi = "Neon Cyan",
            sampleText = "CÔNG NGHỆ TƯƠNG LAI",
            colorArgb = 0xFF00E5FF.toInt(),
            bgColorArgb = 0xB307101A.toInt(),
            fontSizeSp = 22f,
            style = TextStyleSpec(fontId = "oswald", strokeColorArgb = 0xFF7C4DFF.toInt(), strokeWidthPx = 3f, shadowColorArgb = 0xFF00E5FF.toInt(), shadowBlurPx = 12f),
            animIn = AnimSpec(AnimPresetKind.ZOOM_IN, 350L),
        ),
        TextTemplatePreset(
            id = "lower_third_news",
            nameVi = "Bản tin",
            sampleText = "GÓC NHÌN • HÔM NAY",
            colorArgb = 0xFFFFFFFF.toInt(),
            bgColorArgb = 0xE6C62828.toInt(),
            fontSizeSp = 18f,
            style = TextStyleSpec(fontId = "roboto", bgCornerRadiusPx = 6f, align = TextAlignKind.LEFT),
            animIn = AnimSpec(AnimPresetKind.SLIDE_RIGHT, 350L),
        ),
        TextTemplatePreset(
            id = "warm_quote",
            nameVi = "Trích dẫn",
            sampleText = "“Hãy sống trọn khoảnh khắc”",
            colorArgb = 0xFFFFECB3.toInt(),
            bgColorArgb = 0xB3261A10.toInt(),
            fontSizeSp = 20f,
            style = TextStyleSpec(fontId = "playfair_display", italic = true, bold = false, bgCornerRadiusPx = 18f),
            animIn = AnimSpec(AnimPresetKind.SLIDE_UP, 450L),
        ),
        TextTemplatePreset(
            id = "yellow_box",
            nameVi = "Nhãn vàng đen",
            sampleText = "MẸO HAY MỖI NGÀY",
            colorArgb = 0xFF111111.toInt(),
            bgColorArgb = 0xFFFFD54F.toInt(),
            fontSizeSp = 20f,
            style = TextStyleSpec(fontId = "be_vietnam_pro", bgCornerRadiusPx = 10f),
            animIn = AnimSpec(AnimPresetKind.BOUNCE, 360L),
        ),
        TextTemplatePreset(
            id = "sunset_grad",
            nameVi = "Chuyển sắc hoàng hôn",
            sampleText = "VLOG DU LỊCH",
            colorArgb = 0xFFFFEB3B.toInt(),
            bgColorArgb = 0x00000000,
            fontSizeSp = 26f,
            style = TextStyleSpec(fontId = "montserrat", gradientEndArgb = 0xFFFF4081.toInt(), strokeColorArgb = 0xFF1A1A1A.toInt(), strokeWidthPx = 4f),
            animIn = AnimSpec(AnimPresetKind.ZOOM_IN, 400L),
        ),
        TextTemplatePreset(
            id = "mono_type",
            nameVi = "Máy đánh chữ",
            sampleText = "LOG 01 // 20:45",
            colorArgb = 0xFF80DEEA.toInt(),
            bgColorArgb = 0xCC0D1117.toInt(),
            fontSizeSp = 18f,
            style = TextStyleSpec(fontId = "jetbrains_mono", bgCornerRadiusPx = 6f, align = TextAlignKind.LEFT),
            animIn = AnimSpec(AnimPresetKind.TYPEWRITER, 900L),
        ),
        TextTemplatePreset(
            id = "hand_note",
            nameVi = "Ghi chú mềm",
            sampleText = "Đừng quên nhé!",
            colorArgb = 0xFFFFFFFF.toInt(),
            bgColorArgb = 0xAA6A1B9A.toInt(),
            fontSizeSp = 22f,
            style = TextStyleSpec(fontId = "pacifico", bold = false, bgCornerRadiusPx = 22f),
            animIn = AnimSpec(AnimPresetKind.POP, 320L),
        ),
        TextTemplatePreset(
            id = "story_pill",
            nameVi = "Viên thuốc Story",
            sampleText = "Tập 1 • Mở đầu",
            colorArgb = 0xFF121212.toInt(),
            bgColorArgb = 0xF0FFFFFF.toInt(),
            fontSizeSp = 19f,
            style = TextStyleSpec(fontId = "plus_jakarta_sans", bgCornerRadiusPx = 40f),
            animIn = AnimSpec(AnimPresetKind.SLIDE_DOWN, 320L),
        ),
        TextTemplatePreset(
            id = "alert_red",
            nameVi = "Cảnh báo",
            sampleText = "CHÚ Ý QUAN TRỌNG!",
            colorArgb = 0xFFFFFFFF.toInt(),
            bgColorArgb = 0xE6D32F2F.toInt(),
            fontSizeSp = 22f,
            style = TextStyleSpec(fontId = "oswald", strokeColorArgb = 0xFF3E0000.toInt(), strokeWidthPx = 3f, bgCornerRadiusPx = 8f),
            animIn = AnimSpec(AnimPresetKind.SHAKE, 500L),
        ),
    )

    val builtInStickers: List<Pair<String, String>> = listOf(
        "star" to "⭐",
        "fire" to "🔥",
        "heart" to "❤️",
        "sparkle" to "✨",
        "thumb_up" to "👍",
        "laugh" to "😂",
        "wow" to "😲",
        "music" to "🎵",
        "arrow_right" to "➡️",
        "check" to "✅",
        "warn" to "⚠️",
        "pin" to "📍",
    )
}
