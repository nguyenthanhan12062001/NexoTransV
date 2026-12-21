package com.nexo.transvideo.core.media.edit

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.nexo.transvideo.core.common.AnimationEval
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.ColorWheelValue
import com.nexo.transvideo.core.model.ColorWheels
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.LayerMask
import com.nexo.transvideo.core.model.MaskShape
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.media.edit.Media3EffectFactory.toModelFloatKeyframes
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.cos
import kotlin.math.sin

/**
 * Immutable frame render state pushed atomically from UI/playback to the single persistent
 * [DynamicStudioGlEffect] shader program. Updating this NEVER recreates ExoPlayer,
 * VideoFrameProcessor, or EGL surfaces — eliminating black flashes during editing.
 */
data class StudioGlFrameState(
    val cropLeft: Float = 0f,
    val cropTop: Float = 0f,
    val cropRight: Float = 1f,
    val cropBottom: Float = 1f,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val baseRotationDeg: Float = 0f,
    val posX: Float = 0.5f,
    val posY: Float = 0.5f,
    val scale: Float = 1f,
    val transformRotationDeg: Float = 0f,
    val opacity: Float = 1f,
    val colorMatrix: FloatArray? = null,
    val vignette: Float = 0f,
    val grain: Float = 0f,
    val sharpen: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val fade: Float = 0f,
    val wheelShadow: FloatArray = FloatArray(4),
    val wheelMid: FloatArray = FloatArray(4),
    val wheelHigh: FloatArray = FloatArray(4),
    val curveLutRgba: ByteArray? = null,
    val maskShape: Int = 0, // 0=NONE, 1=LINEAR, 2=MIRROR, 3=CIRCLE, 4=RECT, 5=ROUNDED
    val maskCenterX: Float = 0.5f,
    val maskCenterY: Float = 0.5f,
    val maskWidth: Float = 0.6f,
    val maskHeight: Float = 0.6f,
    val maskCorner: Float = 0.08f,
    val maskRotRad: Float = 0f,
    val maskFeather: Float = 0.05f,
    val maskInvert: Boolean = false,
    val chromaEnabled: Boolean = false,
    val chromaR: Float = 0f,
    val chromaG: Float = 1f,
    val chromaB: Float = 0f,
    val chromaStrength: Float = 0.35f,
    val chromaSpill: Float = 0.2f,
    val effectIds: IntArray = IntArray(4),
    val effectIntensities: FloatArray = FloatArray(4),
    val effectSpeeds: FloatArray = FloatArray(4) { 1f },
    val effectTimeSec: Float = 0f,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StudioGlFrameState) return false
        return cropLeft == other.cropLeft &&
            cropTop == other.cropTop &&
            cropRight == other.cropRight &&
            cropBottom == other.cropBottom &&
            flipH == other.flipH &&
            flipV == other.flipV &&
            baseRotationDeg == other.baseRotationDeg &&
            posX == other.posX &&
            posY == other.posY &&
            scale == other.scale &&
            transformRotationDeg == other.transformRotationDeg &&
            opacity == other.opacity &&
            ((colorMatrix == null && other.colorMatrix == null) ||
                (colorMatrix != null && other.colorMatrix != null && colorMatrix.contentEquals(other.colorMatrix))) &&
            vignette == other.vignette &&
            grain == other.grain &&
            sharpen == other.sharpen &&
            temperature == other.temperature &&
            tint == other.tint &&
            fade == other.fade &&
            wheelShadow.contentEquals(other.wheelShadow) &&
            wheelMid.contentEquals(other.wheelMid) &&
            wheelHigh.contentEquals(other.wheelHigh) &&
            ((curveLutRgba == null && other.curveLutRgba == null) ||
                (curveLutRgba != null && other.curveLutRgba != null && curveLutRgba.contentEquals(other.curveLutRgba))) &&
            maskShape == other.maskShape &&
            maskCenterX == other.maskCenterX &&
            maskCenterY == other.maskCenterY &&
            maskWidth == other.maskWidth &&
            maskHeight == other.maskHeight &&
            maskCorner == other.maskCorner &&
            maskRotRad == other.maskRotRad &&
            maskFeather == other.maskFeather &&
            maskInvert == other.maskInvert &&
            chromaEnabled == other.chromaEnabled &&
            chromaR == other.chromaR &&
            chromaG == other.chromaG &&
            chromaB == other.chromaB &&
            chromaStrength == other.chromaStrength &&
            chromaSpill == other.chromaSpill &&
            effectIds.contentEquals(other.effectIds) &&
            effectIntensities.contentEquals(other.effectIntensities) &&
            effectSpeeds.contentEquals(other.effectSpeeds) &&
            effectTimeSec == other.effectTimeSec
    }

    override fun hashCode(): Int {
        var result = cropLeft.hashCode()
        result = 31 * result + posX.hashCode()
        result = 31 * result + posY.hashCode()
        result = 31 * result + scale.hashCode()
        result = 31 * result + wheelShadow.contentHashCode()
        result = 31 * result + wheelMid.contentHashCode()
        result = 31 * result + wheelHigh.contentHashCode()
        result = 31 * result + (curveLutRgba?.contentHashCode() ?: 0)
        result = 31 * result + effectIds.contentHashCode()
        result = 31 * result + effectIntensities.contentHashCode()
        result = 31 * result + effectTimeSec.hashCode()
        return result
    }

    companion object {
        val IDENTITY = StudioGlFrameState()

        const val MAX_STACKED_EFFECTS = 4

        /**
         * Canonical effect ID mapping aligned with C++ `frame_compositor.cpp:effectIdToIndex`.
         */
        fun effectIdToIndex(effectId: String): Int = when (effectId) {
            "blur_gaussian" -> 1
            "blur_radial" -> 2
            "vignette" -> 3
            "sharpen" -> 4
            "zoom_pulse" -> 5
            "camera_shake" -> 6
            "glitch_rgb" -> 7
            "scanline" -> 8
            "vhs" -> 9
            "film_grain" -> 10
            "sepia_old" -> 11
            "duotone" -> 12
            "light_leak" -> 13
            "flash_white" -> 14
            "neon_glow" -> 15
            "pixelate" -> 16
            "mirror_split" -> 17
            "kaleidoscope" -> 18
            "wave_distort" -> 19
            "chromatic" -> 20
            "rgb_split" -> 21
            "motion_blur" -> 22
            "noise_static" -> 23
            "light_bloom" -> 24
            "fisheye_distort" -> 25
            else -> 0
        }

        private fun maskShapeToIndex(shape: MaskShape): Int = when (shape) {
            MaskShape.NONE -> 0
            MaskShape.LINEAR, MaskShape.SPLIT -> 1
            MaskShape.MIRROR -> 2
            MaskShape.CIRCLE, MaskShape.HEART, MaskShape.STAR -> 3
            MaskShape.RECTANGLE, MaskShape.FILMSTRIP, MaskShape.DRAW -> 4
        }

        private fun maskShapeNameToIndex(shape: String): Int = when (shape.uppercase()) {
            "LINEAR" -> 1
            "MIRROR" -> 2
            "CIRCLE", "HEART", "STAR" -> 3
            "RECT", "ROUNDED", "ROUNDED_RECT" -> 4
            else -> 0
        }

        /**
         * Evaluates live preview state for a [VideoClip] + stacked [EffectInstance] list at [timelineMs].
         */
        fun fromClipAndEffects(
            clip: VideoClip?,
            clipStartTimelineMs: Long,
            effects: List<EffectInstance>,
            timelineMs: Long,
            overlays: List<OverlayItem> = emptyList(),
        ): StudioGlFrameState {
            val ids = IntArray(MAX_STACKED_EFFECTS)
            val intensities = FloatArray(MAX_STACKED_EFFECTS)
            val speeds = FloatArray(MAX_STACKED_EFFECTS) { 1f }
            var slot = 0
            for (eff in effects) {
                if (!eff.enabled) continue
                if (eff.clipId != null && clip != null && eff.clipId != clip.id) continue
                if (timelineMs < eff.startMs || timelineMs > eff.endMs) continue
                val idx = effectIdToIndex(eff.effectId)
                if (idx == 0) continue
                val localMs = (timelineMs - eff.startMs).coerceAtLeast(0L)
                val evaluatedIntensity = if (eff.intensityKeyframes.isNotEmpty()) {
                    AnimationEval.evalFloat(eff.intensity, eff.intensityKeyframes, localMs)
                } else {
                    eff.intensity
                }.coerceIn(0f, 1f)
                if (evaluatedIntensity <= 0.005f) continue
                ids[slot] = idx
                intensities[slot] = evaluatedIntensity
                speeds[slot] = eff.speed.coerceIn(0.1f, 4f)
                slot++
                if (slot >= MAX_STACKED_EFFECTS) break
            }

            if (clip == null) {
                return StudioGlFrameState(
                    effectIds = ids,
                    effectIntensities = intensities,
                    effectSpeeds = speeds,
                    effectTimeSec = timelineMs / 1000f,
                )
            }

            val localClipMs = (timelineMs - clipStartTimelineMs).coerceAtLeast(0L)
            val posX = AnimationEval.evalFloat(clip.posX, clip.keyframesX, localClipMs).coerceIn(-0.5f, 1.5f)
            val posY = AnimationEval.evalFloat(clip.posY, clip.keyframesY, localClipMs).coerceIn(-0.5f, 1.5f)
            val scale = AnimationEval.evalFloat(clip.scale, clip.keyframesScale, localClipMs).coerceIn(0.25f, 5f)
            val rotDeg = AnimationEval.evalFloat(clip.transformRotationDeg, clip.keyframesRotation, localClipMs)
            val opacity = AnimationEval.evalFloat(clip.opacity, clip.keyframesOpacity, localClipMs).coerceIn(0f, 1f)

            val planFilter = EditPlanFilter(
                preset = clip.filter.preset.name,
                intensity = clip.filter.intensity,
                brightness = clip.filter.brightness,
                contrast = clip.filter.contrast,
                saturation = clip.filter.saturation,
            )
            val activeAdjOverlays = overlays
                .filter {
                    it.kind == OverlayKind.ADJUSTMENT &&
                        it.adjustments != null &&
                        !it.adjustments!!.isIdentity() &&
                        it.opacity > 0.001f &&
                        timelineMs in it.startMs..it.endMs.coerceAtLeast(it.startMs + 1L)
                }
                .sortedBy { it.zIndex }
            val mergedAdj = activeAdjOverlays.fold(clip.adjustments) { acc, ov ->
                mergeAdjustmentLayer(acc, ov.adjustments!!, ov.opacity.coerceIn(0f, 1f))
            }
            val adj = mergedAdj?.takeUnless { it.isIdentity() }
            val planAdj = adj?.let {
                EditPlanColorAdjustments(
                    exposure = it.exposure,
                    brightness = it.brightness,
                    contrast = it.contrast,
                    saturation = it.saturation,
                    vibrance = it.vibrance,
                    highlights = it.highlights,
                    shadows = it.shadows,
                    whites = it.whites,
                    blacks = it.blacks,
                    temperature = it.temperature,
                    tint = it.tint,
                    fade = it.fade,
                    sharpen = it.sharpen,
                    vignette = it.vignette,
                    grain = it.grain,
                    wheels = EditPlanColorWheels(
                        shadows = EditPlanColorWheel(it.wheels.shadows.r, it.wheels.shadows.g, it.wheels.shadows.b, it.wheels.shadows.luminance),
                        midtones = EditPlanColorWheel(it.wheels.midtones.r, it.wheels.midtones.g, it.wheels.midtones.b, it.wheels.midtones.luminance),
                        highlights = EditPlanColorWheel(it.wheels.highlights.r, it.wheels.highlights.g, it.wheels.highlights.b, it.wheels.highlights.luminance),
                    ),
                    curves = EditPlanToneCurves(
                        lumaPoints = it.curves.lumaPoints,
                        redPoints = it.curves.redPoints,
                        greenPoints = it.curves.greenPoints,
                        bluePoints = it.curves.bluePoints,
                    ),
                )
            }
            val colorMat = Media3EffectFactory.buildColorMatrixForFilterAndAdjustments(planFilter, planAdj)
            val mask: LayerMask? = clip.mask?.takeIf { it.isActive() }
            val chroma = clip.chromaKey?.takeIf { it.enabled }
            val keyArgb = chroma?.keyColorArgb ?: 0xFF00FF00.toInt()
            val crop = clip.crop?.takeIf { it.isValid() }
            val curveLut = planAdj?.curves?.takeUnless { ToneCurveLut.isIdentity(it) }?.let {
                ToneCurveLut.buildRgbaBytes(it)
            }

            return StudioGlFrameState(
                cropLeft = crop?.left ?: 0f,
                cropTop = crop?.top ?: 0f,
                cropRight = crop?.right ?: 1f,
                cropBottom = crop?.bottom ?: 1f,
                flipH = clip.flipH,
                flipV = clip.flipV,
                baseRotationDeg = clip.rotationDegrees.toFloat(),
                posX = posX,
                posY = posY,
                scale = scale,
                transformRotationDeg = rotDeg,
                opacity = opacity,
                colorMatrix = colorMat,
                vignette = adj?.vignette ?: 0f,
                grain = adj?.grain ?: 0f,
                sharpen = adj?.sharpen ?: 0f,
                temperature = adj?.temperature ?: 0f,
                tint = adj?.tint ?: 0f,
                fade = adj?.fade ?: 0f,
                wheelShadow = planAdj?.wheels?.shadows?.let { floatArrayOf(it.r, it.g, it.b, it.luminance) } ?: FloatArray(4),
                wheelMid = planAdj?.wheels?.midtones?.let { floatArrayOf(it.r, it.g, it.b, it.luminance) } ?: FloatArray(4),
                wheelHigh = planAdj?.wheels?.highlights?.let { floatArrayOf(it.r, it.g, it.b, it.luminance) } ?: FloatArray(4),
                curveLutRgba = curveLut,
                maskShape = if (mask != null) maskShapeToIndex(mask.shape) else 0,
                maskCenterX = mask?.centerX ?: 0.5f,
                maskCenterY = mask?.centerY ?: 0.5f,
                maskWidth = mask?.width ?: 0.6f,
                maskHeight = mask?.height ?: 0.6f,
                maskCorner = mask?.cornerRadius ?: 0.08f,
                maskRotRad = Math.toRadians((mask?.rotationDeg ?: 0f).toDouble()).toFloat(),
                maskFeather = mask?.feather ?: 0.05f,
                maskInvert = mask?.invert ?: false,
                chromaEnabled = chroma != null,
                chromaR = ((keyArgb shr 16) and 0xFF) / 255f,
                chromaG = ((keyArgb shr 8) and 0xFF) / 255f,
                chromaB = (keyArgb and 0xFF) / 255f,
                chromaStrength = chroma?.strength ?: 0.35f,
                chromaSpill = chroma?.edgeSpill ?: 0.2f,
                effectIds = ids,
                effectIntensities = intensities,
                effectSpeeds = speeds,
                effectTimeSec = timelineMs / 1000f,
            )
        }

        private fun mergeAdjustmentLayer(
            base: ColorAdjustments?,
            layer: ColorAdjustments,
            opacity: Float,
        ): ColorAdjustments {
            val b = base ?: ColorAdjustments()
            val w = opacity.coerceIn(0f, 1f)
            fun blendWheel(bw: ColorWheelValue, lw: ColorWheelValue) = ColorWheelValue(
                r = (bw.r + lw.r * w).coerceIn(-1f, 1f),
                g = (bw.g + lw.g * w).coerceIn(-1f, 1f),
                b = (bw.b + lw.b * w).coerceIn(-1f, 1f),
                luminance = (bw.luminance + lw.luminance * w).coerceIn(-1f, 1f),
            )
            return b.copy(
                exposure = (b.exposure + layer.exposure * w).coerceIn(-2f, 2f),
                brightness = (b.brightness + layer.brightness * w).coerceIn(-1f, 1f),
                contrast = (b.contrast + layer.contrast * w).coerceIn(-1f, 1f),
                saturation = (b.saturation + layer.saturation * w).coerceIn(-1f, 1f),
                vibrance = (b.vibrance + layer.vibrance * w).coerceIn(-1f, 1f),
                highlights = (b.highlights + layer.highlights * w).coerceIn(-1f, 1f),
                shadows = (b.shadows + layer.shadows * w).coerceIn(-1f, 1f),
                whites = (b.whites + layer.whites * w).coerceIn(-1f, 1f),
                blacks = (b.blacks + layer.blacks * w).coerceIn(-1f, 1f),
                temperature = (b.temperature + layer.temperature * w).coerceIn(-1f, 1f),
                tint = (b.tint + layer.tint * w).coerceIn(-1f, 1f),
                fade = (b.fade + layer.fade * w).coerceIn(0f, 1f),
                sharpen = (b.sharpen + layer.sharpen * w).coerceIn(0f, 1f),
                vignette = (b.vignette + layer.vignette * w).coerceIn(0f, 1f),
                grain = (b.grain + layer.grain * w).coerceIn(0f, 1f),
                wheels = ColorWheels(
                    shadows = blendWheel(b.wheels.shadows, layer.wheels.shadows),
                    midtones = blendWheel(b.wheels.midtones, layer.wheels.midtones),
                    highlights = blendWheel(b.wheels.highlights, layer.wheels.highlights),
                ),
                curves = if (layer.curves != b.curves && w > 0.25f) layer.curves else b.curves,
            )
        }

        /**
         * Evaluates export state for an [EditPlan] at [timelineUs].
         */
        fun fromPlanAtTimeUs(plan: EditPlan, timelineUs: Long): StudioGlFrameState {
            val timelineMs = (timelineUs / 1_000L).coerceAtLeast(0L)
            var cursorUs = 0L
            var activeClip: EditPlanClip? = null
            var activeClipStartUs = 0L
            for (clip in plan.clips) {
                val durUs = if (clip.freezeAtSrcUs != null && clip.freezeHoldUs > 0L) {
                    clip.freezeHoldUs.coerceAtLeast(100_000L)
                } else {
                    val srcDur = (clip.srcEndUs - clip.srcStartUs).coerceAtLeast(1_000L)
                    (srcDur / Media3EffectFactory.resolveEffectiveSpeed(clip).toDouble()).toLong().coerceAtLeast(1_000L)
                }
                if (timelineUs in cursorUs..(cursorUs + durUs) || clip == plan.clips.last()) {
                    activeClip = clip
                    activeClipStartUs = cursorUs
                    break
                }
                cursorUs += durUs
            }

            val ids = IntArray(MAX_STACKED_EFFECTS)
            val intensities = FloatArray(MAX_STACKED_EFFECTS)
            val speeds = FloatArray(MAX_STACKED_EFFECTS) { 1f }
            var slot = 0
            for (eff in plan.effects) {
                if (!eff.enabled) continue
                if (eff.clipId != null && activeClip != null && eff.clipId != activeClip.id) continue
                if (timelineUs < eff.timelineStartUs || timelineUs > eff.timelineEndUs) continue
                val idx = effectIdToIndex(eff.effectId)
                if (idx == 0) continue
                val localMs = ((timelineUs - eff.timelineStartUs) / 1_000L).coerceAtLeast(0L)
                val kfs = eff.intensityKeyframes.toModelFloatKeyframes()
                val evaluatedIntensity = if (kfs.isNotEmpty()) {
                    AnimationEval.evalFloat(eff.intensity, kfs, localMs)
                } else {
                    eff.intensity
                }.coerceIn(0f, 1f)
                if (evaluatedIntensity <= 0.005f) continue
                ids[slot] = idx
                intensities[slot] = evaluatedIntensity
                speeds[slot] = eff.speed.coerceIn(0.1f, 4f)
                slot++
                if (slot >= MAX_STACKED_EFFECTS) break
            }

            if (activeClip == null) {
                return StudioGlFrameState(
                    effectIds = ids,
                    effectIntensities = intensities,
                    effectSpeeds = speeds,
                    effectTimeSec = timelineMs / 1000f,
                )
            }

            val localClipMs = ((timelineUs - activeClipStartUs) / 1_000L).coerceAtLeast(0L)
            val posX = AnimationEval.evalFloat(activeClip.posX, activeClip.keyframesX.toModelFloatKeyframes(), localClipMs).coerceIn(-0.5f, 1.5f)
            val posY = AnimationEval.evalFloat(activeClip.posY, activeClip.keyframesY.toModelFloatKeyframes(), localClipMs).coerceIn(-0.5f, 1.5f)
            val scale = AnimationEval.evalFloat(activeClip.scale, activeClip.keyframesScale.toModelFloatKeyframes(), localClipMs).coerceIn(0.25f, 5f)
            val rotDeg = AnimationEval.evalFloat(activeClip.transformRotationDeg, activeClip.keyframesRotation.toModelFloatKeyframes(), localClipMs)
            val opacity = AnimationEval.evalFloat(activeClip.opacity, activeClip.keyframesOpacity.toModelFloatKeyframes(), localClipMs).coerceIn(0f, 1f)

            val adj = activeClip.adjustments
            val mask = activeClip.mask
            val chroma = activeClip.chromaKey?.takeIf { it.enabled }
            val keyArgb = (chroma?.keyColorArgb ?: 0xFF00FF00L).toInt()
            val colorMat = Media3EffectFactory.buildColorMatrixForFilterAndAdjustments(activeClip.filter, adj)
            val curveLut = adj?.curves?.takeUnless { ToneCurveLut.isIdentity(it) }?.let {
                ToneCurveLut.buildRgbaBytes(it)
            }

            return StudioGlFrameState(
                cropLeft = activeClip.crop?.left ?: 0f,
                cropTop = activeClip.crop?.top ?: 0f,
                cropRight = activeClip.crop?.right ?: 1f,
                cropBottom = activeClip.crop?.bottom ?: 1f,
                flipH = activeClip.flipH,
                flipV = activeClip.flipV,
                baseRotationDeg = activeClip.rotationDeg.toFloat(),
                posX = posX,
                posY = posY,
                scale = scale,
                transformRotationDeg = rotDeg,
                opacity = opacity,
                colorMatrix = colorMat,
                vignette = adj?.vignette ?: 0f,
                grain = adj?.grain ?: 0f,
                sharpen = adj?.sharpen ?: 0f,
                temperature = adj?.temperature ?: 0f,
                tint = adj?.tint ?: 0f,
                fade = adj?.fade ?: 0f,
                wheelShadow = adj?.wheels?.shadows?.let { floatArrayOf(it.r, it.g, it.b, it.luminance) } ?: FloatArray(4),
                wheelMid = adj?.wheels?.midtones?.let { floatArrayOf(it.r, it.g, it.b, it.luminance) } ?: FloatArray(4),
                wheelHigh = adj?.wheels?.highlights?.let { floatArrayOf(it.r, it.g, it.b, it.luminance) } ?: FloatArray(4),
                curveLutRgba = curveLut,
                maskShape = if (mask != null) maskShapeNameToIndex(mask.shape) else 0,
                maskCenterX = mask?.centerX ?: 0.5f,
                maskCenterY = mask?.centerY ?: 0.5f,
                maskWidth = mask?.width ?: 0.6f,
                maskHeight = mask?.height ?: 0.6f,
                maskCorner = mask?.cornerRadius ?: 0.08f,
                maskRotRad = Math.toRadians((mask?.rotationDeg ?: 0f).toDouble()).toFloat(),
                maskFeather = mask?.feather ?: 0.05f,
                maskInvert = mask?.invert ?: false,
                chromaEnabled = chroma != null,
                chromaR = ((keyArgb shr 16) and 0xFF) / 255f,
                chromaG = ((keyArgb shr 8) and 0xFF) / 255f,
                chromaB = (keyArgb and 0xFF) / 255f,
                chromaStrength = chroma?.strength ?: 0.35f,
                chromaSpill = chroma?.edgeSpill ?: 0.2f,
                effectIds = ids,
                effectIntensities = intensities,
                effectSpeeds = speeds,
                effectTimeSec = timelineMs / 1000f,
            )
        }
    }
}

/**
 * Persistent zero-flash live preview GL effect attached ONCE to ExoPlayer.
 * Reads [stateRef] directly on the GL thread during every frame draw.
 */
@OptIn(UnstableApi::class)
class DynamicStudioGlEffect(
    private val stateProvider: (presentationTimeUs: Long) -> StudioGlFrameState,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        StudioVfxShaderProgram(useHdr = useHdr, stateProvider = stateProvider)

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    companion object {
        fun forLivePreview(stateRef: AtomicReference<StudioGlFrameState>): DynamicStudioGlEffect =
            DynamicStudioGlEffect { stateRef.get() }

        /**
         * Returns the persistent live preview effect typed as Media3 [Effect] so callers without
         * a direct `media3-effect` dependency can pass it directly to `ExoPlayer.setVideoEffects`.
         */
        fun forLivePreviewEffect(stateRef: AtomicReference<StudioGlFrameState>): Effect =
            DynamicStudioGlEffect { stateRef.get() }

        fun forExportPlan(plan: EditPlan): DynamicStudioGlEffect =
            DynamicStudioGlEffect { ptsUs -> StudioGlFrameState.fromPlanAtTimeUs(plan, ptsUs) }
    }
}

@OptIn(UnstableApi::class)
private class StudioVfxShaderProgram(
    useHdr: Boolean,
    private val stateProvider: (Long) -> StudioGlFrameState,
) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {

    private var glProgram: GlProgram? = null
    private var curveTexId: Int = 0
    private var lastCurveLut: ByteArray? = null
    private var outputWidth = 1
    private var outputHeight = 1
    private val identityMat = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        outputWidth = inputWidth.coerceAtLeast(1)
        outputHeight = inputHeight.coerceAtLeast(1)
        if (glProgram == null) {
            try {
                glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER).apply {
                    setBufferAttribute(
                        "aFramePosition",
                        GlUtil.getNormalizedCoordinateBounds(),
                        GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
                    )
                }
            } catch (e: IOException) {
                throw VideoFrameProcessingException(e)
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }
        if (curveTexId == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            curveTexId = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, curveTexId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val idBytes = ToneCurveLut.buildRgbaBytes(EditPlanToneCurves())
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, ToneCurveLut.LUT_WIDTH, 1, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(idBytes),
            )
            lastCurveLut = null
        }
        return Size(outputWidth, outputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        val program = glProgram ?: return
        val st = stateProvider(presentationTimeUs)
        try {
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.setFloatsUniform("uTexelStep", floatArrayOf(1f / outputWidth, 1f / outputHeight))
            program.setFloatsUniform("uCrop", floatArrayOf(st.cropLeft, st.cropTop, st.cropRight, st.cropBottom))
            program.setFloatsUniform("uFlip", floatArrayOf(if (st.flipH) -1f else 1f, if (st.flipV) -1f else 1f))
            program.setFloatsUniform("uTransformPos", floatArrayOf(st.posX - 0.5f, st.posY - 0.5f))
            program.setFloatUniform("uTransformScale", st.scale.coerceIn(0.25f, 5f))
            val totalRad = Math.toRadians((st.baseRotationDeg + st.transformRotationDeg).toDouble())
            program.setFloatsUniform("uTransformRot", floatArrayOf(cos(totalRad).toFloat(), sin(totalRad).toFloat()))
            program.setFloatUniform("uOpacity", st.opacity.coerceIn(0f, 1f))

            val cm = st.colorMatrix
            program.setIntUniform("uHasColorMat", if (cm != null) 1 else 0)
            program.setFloatsUniform("uColorMat", cm ?: identityMat)
            program.setFloatUniform("uVignette", st.vignette.coerceIn(0f, 1f))
            program.setFloatUniform("uGrain", st.grain.coerceIn(0f, 1f))
            program.setFloatUniform("uSharpen", st.sharpen.coerceIn(0f, 1.5f))
            program.setFloatUniform("uTemperature", st.temperature.coerceIn(-1f, 1f))
            program.setFloatUniform("uTint", st.tint.coerceIn(-1f, 1f))
            program.setFloatUniform("uFade", st.fade.coerceIn(0f, 1f))
            program.setFloatsUniform("uWheelShadow", st.wheelShadow)
            program.setFloatsUniform("uWheelMid", st.wheelMid)
            program.setFloatsUniform("uWheelHigh", st.wheelHigh)

            val curveBytes = st.curveLutRgba
            if (curveBytes != null && curveBytes.size == ToneCurveLut.RGBA_BYTES && curveTexId != 0) {
                if (lastCurveLut == null || !curveBytes.contentEquals(lastCurveLut)) {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, curveTexId)
                    GLES20.glTexSubImage2D(
                        GLES20.GL_TEXTURE_2D, 0, 0, 0, ToneCurveLut.LUT_WIDTH, 1,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(curveBytes),
                    )
                    lastCurveLut = curveBytes.copyOf()
                }
                program.setIntUniform("uHasCurveLut", 1)
            } else {
                program.setIntUniform("uHasCurveLut", 0)
            }
            program.setSamplerTexIdUniform("uCurveLutTex", curveTexId, 1)

            program.setIntUniform("uMaskShape", st.maskShape)
            program.setFloatsUniform("uMaskCenter", floatArrayOf(st.maskCenterX, st.maskCenterY))
            program.setFloatsUniform("uMaskSize", floatArrayOf(st.maskWidth, st.maskHeight))
            program.setFloatsUniform("uMaskParams", floatArrayOf(st.maskCorner, st.maskRotRad, st.maskFeather, if (st.maskInvert) 1f else 0f))

            program.setIntUniform("uChromaEnabled", if (st.chromaEnabled) 1 else 0)
            program.setFloatsUniform("uChromaColor", floatArrayOf(st.chromaR, st.chromaG, st.chromaB))
            program.setFloatsUniform("uChromaParams", floatArrayOf(st.chromaStrength, st.chromaSpill))

            program.setIntUniform("uEffId0", st.effectIds.getOrElse(0) { 0 })
            program.setIntUniform("uEffId1", st.effectIds.getOrElse(1) { 0 })
            program.setIntUniform("uEffId2", st.effectIds.getOrElse(2) { 0 })
            program.setIntUniform("uEffId3", st.effectIds.getOrElse(3) { 0 })
            program.setFloatsUniform("uEffInt", st.effectIntensities)
            program.setFloatsUniform("uEffSpd", st.effectSpeeds)
            program.setFloatUniform("uTimeSec", st.effectTimeSec)

            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            if (curveTexId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(curveTexId), 0)
                curveTexId = 0
                lastCurveLut = null
            }
            glProgram?.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        } finally {
            glProgram = null
        }
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aFramePosition;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aFramePosition;
                vTexCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
            }
        """

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform vec2 uTexelStep;
            uniform vec4 uCrop;
            uniform vec2 uFlip;
            uniform vec2 uTransformPos;
            uniform float uTransformScale;
            uniform vec2 uTransformRot;
            uniform float uOpacity;
            uniform int uHasColorMat;
            uniform mat4 uColorMat;
            uniform float uVignette;
            uniform float uGrain;
            uniform float uSharpen;
            uniform float uTemperature;
            uniform float uTint;
            uniform float uFade;
            uniform vec4 uWheelShadow;
            uniform vec4 uWheelMid;
            uniform vec4 uWheelHigh;
            uniform sampler2D uCurveLutTex;
            uniform int uHasCurveLut;
            uniform int uMaskShape;
            uniform vec2 uMaskCenter;
            uniform vec2 uMaskSize;
            uniform vec4 uMaskParams;
            uniform int uChromaEnabled;
            uniform vec3 uChromaColor;
            uniform vec2 uChromaParams;
            uniform int uEffId0;
            uniform int uEffId1;
            uniform int uEffId2;
            uniform int uEffId3;
            uniform vec4 uEffInt;
            uniform vec4 uEffSpd;
            uniform float uTimeSec;
            varying vec2 vTexCoord;

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            vec2 applyVfxUv(vec2 uv, int effId, float amt, float t) {
                if (effId == 0 || amt <= 0.005) return uv;
                if (effId == 5) { // zoom_pulse
                    float z = 1.0 + sin(t * 4.2) * 0.10 * amt;
                    return (uv - vec2(0.5)) / z + vec2(0.5);
                }
                if (effId == 6) { // camera_shake
                    vec2 off = vec2(sin(t * 31.0), cos(t * 27.0)) * 0.018 * amt;
                    return uv + off;
                }
                if (effId == 16) { // pixelate
                    float blocks = mix(160.0, 22.0, clamp(amt, 0.0, 1.0));
                    return floor(uv * blocks) / blocks;
                }
                if (effId == 17) { // mirror_split
                    return vec2(abs(uv.x - 0.5) * 2.0, uv.y);
                }
                if (effId == 18) { // kaleidoscope
                    vec2 p = uv - vec2(0.5);
                    float r = length(p);
                    float seg = 6.2831853 / max(3.0, floor(mix(4.0, 8.0, amt)));
                    float a = abs(mod(atan(p.y, p.x) + seg * 0.5, seg) - seg * 0.5);
                    return vec2(cos(a), sin(a)) * r + vec2(0.5);
                }
                if (effId == 19) { // wave_distort
                    return vec2(uv.x + sin(uv.y * 22.0 + t * 5.0) * 0.025 * amt, uv.y);
                }
                if (effId == 25) { // fisheye_distort
                    vec2 p = uv * 2.0 - 1.0;
                    float r = length(p);
                    float k = 0.65 * amt;
                    float rn = r * (1.0 + k * r * r) / (1.0 + k);
                    return (p / max(r, 0.0001) * rn) * 0.5 + 0.5;
                }
                if (effId == 7) { // glitch_rgb stripe jitter
                    float stripe = floor(uv.y * 20.0);
                    float j = step(0.84 - amt * 0.25, hash12(vec2(stripe, floor(t * 18.0))));
                    uv.x += (hash12(vec2(stripe + 3.0, floor(t * 24.0))) - 0.5) * 0.09 * amt * j;
                    return uv;
                }
                return uv;
            }

            vec3 applySpatialVfx(vec2 uv, vec3 cur, int effId, float amt, float t) {
                if (effId == 0 || amt <= 0.005) return cur;
                if (effId == 1) { // blur_gaussian
                    vec2 d = uTexelStep * (1.5 + amt * 4.5);
                    return (cur * 4.0 +
                        texture2D(uTexSampler, clamp(uv + vec2(d.x, 0.0), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - vec2(d.x, 0.0), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv + vec2(0.0, d.y), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - vec2(0.0, d.y), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv + d, 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - d, 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv + vec2(d.x, -d.y), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv + vec2(-d.x, d.y), 0.0, 1.0)).rgb) / 12.0;
                }
                if (effId == 2) { // blur_radial
                    vec2 dir = (uv - vec2(0.5)) * (0.02 * amt);
                    return (cur +
                        texture2D(uTexSampler, clamp(uv - dir, 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - dir * 2.0, 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - dir * 3.0, 0.0, 1.0)).rgb) * 0.25;
                }
                if (effId == 22) { // motion_blur
                    vec2 dir = vec2(0.018 * amt, 0.004 * amt * sin(t * 6.0));
                    return (cur +
                        texture2D(uTexSampler, clamp(uv + dir, 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - dir, 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv + dir * 2.0, 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - dir * 2.0, 0.0, 1.0)).rgb) * 0.2;
                }
                if (effId == 7 || effId == 20 || effId == 21) { // glitch_rgb / chromatic / rgb_split
                    float shift = (effId == 20 ? 0.012 : (effId == 21 ? 0.026 : 0.020)) * amt;
                    float wave = (effId == 7) ? sin(t * 40.0 + uv.y * 18.0) : 1.0;
                    cur.r = texture2D(uTexSampler, clamp(uv + vec2(shift * wave, 0.0), 0.0, 1.0)).r;
                    cur.b = texture2D(uTexSampler, clamp(uv - vec2(shift * wave, 0.0), 0.0, 1.0)).b;
                    return cur;
                }
                if (effId == 9) { // vhs
                    float shift = 0.009 * amt;
                    cur.r = texture2D(uTexSampler, clamp(uv + vec2(shift, 0.0), 0.0, 1.0)).r;
                    cur.b = texture2D(uTexSampler, clamp(uv - vec2(shift, 0.0), 0.0, 1.0)).b;
                    float line = sin(uv.y * 420.0 + t * 12.0) * 0.045 * amt;
                    return cur + vec3(line);
                }
                if (effId == 4) { // sharpen
                    vec2 d = uTexelStep;
                    vec3 n = (
                        texture2D(uTexSampler, clamp(uv + vec2(d.x, 0.0), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - vec2(d.x, 0.0), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv + vec2(0.0, d.y), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - vec2(0.0, d.y), 0.0, 1.0)).rgb
                    ) * 0.25;
                    return cur + (cur - n) * amt * 1.1;
                }
                return cur;
            }

            vec3 applyColorVfx(vec2 uv, vec3 c, int effId, float amt, float t) {
                if (effId == 0 || amt <= 0.005) return c;
                if (effId == 3) { // vignette
                    float d = length(uv - vec2(0.5));
                    return c * (1.0 - smoothstep(0.32, 0.85, d) * amt * 0.78);
                }
                if (effId == 8) { // scanline
                    float s = 0.82 + 0.18 * sin(uv.y * 560.0 + t * 8.0);
                    return c * mix(1.0, s, amt);
                }
                if (effId == 10) { // film_grain
                    float g = (hash12(uv * 512.0 + t * 37.0) - 0.5) * 0.16 * amt;
                    return c + vec3(g);
                }
                if (effId == 23) { // noise_static
                    float n = (hash12(uv * 640.0 + vec2(t * 91.0, t * 53.0)) - 0.5) * 0.42 * amt;
                    return mix(c, c + vec3(n), amt);
                }
                if (effId == 11) { // sepia_old
                    vec3 sep = vec3(
                        dot(c, vec3(0.393, 0.769, 0.189)),
                        dot(c, vec3(0.349, 0.686, 0.168)),
                        dot(c, vec3(0.272, 0.534, 0.131))
                    );
                    return mix(c, sep, amt);
                }
                if (effId == 12) { // duotone
                    float g = dot(c, vec3(0.299, 0.587, 0.114));
                    vec3 duo = mix(vec3(0.16, 0.08, 0.36), vec3(0.18, 0.84, 0.76), g);
                    return mix(c, duo, amt);
                }
                if (effId == 13) { // light_leak
                    float leak = smoothstep(0.2, 1.0, 1.0 - uv.x + 0.3 * sin(t * 1.6));
                    return c + vec3(1.0, 0.45, 0.18) * leak * 0.45 * amt;
                }
                if (effId == 14) { // flash_white
                    float pulse = pow(0.5 + 0.5 * sin(t * 9.0), 4.0);
                    return mix(c, vec3(1.0), pulse * 0.68 * amt);
                }
                if (effId == 15) { // neon_glow
                    float lum = dot(c, vec3(0.299, 0.587, 0.114));
                    return c + vec3(0.48, 0.36, 1.0) * smoothstep(0.52, 0.95, lum) * 0.60 * amt;
                }
                if (effId == 24) { // light_bloom
                    float lum = dot(c, vec3(0.299, 0.587, 0.114));
                    vec3 warmGlow = vec3(1.0, 0.92, 0.78) * smoothstep(0.45, 0.95, lum) * 0.55 * amt;
                    return c + warmGlow;
                }
                return c;
            }

            float evalMaskAlpha(vec2 uv) {
                if (uMaskShape == 0) return 1.0;
                vec2 p = uv - uMaskCenter;
                float c = cos(-uMaskParams.y);
                float s = sin(-uMaskParams.y);
                p = vec2(p.x * c - p.y * s, p.x * s + p.y * c);
                vec2 hs = max(uMaskSize * 0.5, vec2(0.02));
                float d = 0.0;
                if (uMaskShape == 1) { // LINEAR
                    d = p.y;
                } else if (uMaskShape == 2) { // MIRROR
                    d = abs(p.y) - hs.y;
                } else if (uMaskShape == 3) { // CIRCLE
                    d = length(p / hs) - 1.0;
                } else { // RECT
                    vec2 q = abs(p) - hs + uMaskParams.x;
                    d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uMaskParams.x;
                }
                float f = max(uMaskParams.z, 0.002);
                float a = 1.0 - smoothstep(-f, f, d);
                return uMaskParams.w > 0.5 ? (1.0 - a) : a;
            }

            void main() {
                // Free continuous transform (pan/pinch/rotate) relative to center
                vec2 tp = vTexCoord - vec2(0.5) - vec2(uTransformPos.x, -uTransformPos.y);
                tp = vec2(
                    tp.x * uTransformRot.x + tp.y * uTransformRot.y,
                    -tp.x * uTransformRot.y + tp.y * uTransformRot.x
                );
                tp = tp / max(uTransformScale, 0.05) * uFlip + vec2(0.5);

                if (tp.x < 0.0 || tp.x > 1.0 || tp.y < 0.0 || tp.y > 1.0) {
                    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                    return;
                }

                // Map into cropped UV region
                vec2 uv = vec2(
                    mix(uCrop.x, uCrop.z, tp.x),
                    mix(1.0 - uCrop.w, 1.0 - uCrop.y, tp.y)
                );

                // Apply UV distortion VFX chain (up to 4 stacked effects)
                uv = applyVfxUv(uv, uEffId0, uEffInt.x, uTimeSec * uEffSpd.x);
                uv = applyVfxUv(uv, uEffId1, uEffInt.y, uTimeSec * uEffSpd.y);
                uv = applyVfxUv(uv, uEffId2, uEffInt.z, uTimeSec * uEffSpd.z);
                uv = applyVfxUv(uv, uEffId3, uEffInt.w, uTimeSec * uEffSpd.w);
                uv = clamp(uv, 0.0, 1.0);

                vec4 base = texture2D(uTexSampler, uv);
                vec3 col = base.rgb;

                // Apply spatial sampling VFX chain
                col = applySpatialVfx(uv, col, uEffId0, uEffInt.x, uTimeSec * uEffSpd.x);
                col = applySpatialVfx(uv, col, uEffId1, uEffInt.y, uTimeSec * uEffSpd.y);
                col = applySpatialVfx(uv, col, uEffId2, uEffInt.z, uTimeSec * uEffSpd.z);
                col = applySpatialVfx(uv, col, uEffId3, uEffInt.w, uTimeSec * uEffSpd.w);

                // Color matrix (filter preset + base adjustments)
                if (uHasColorMat == 1) {
                    col = (uColorMat * vec4(col, 1.0)).rgb;
                }

                // Extra scalar grading
                if (abs(uTemperature) > 0.005) {
                    col.r += uTemperature * 0.14;
                    col.b -= uTemperature * 0.14;
                }
                if (abs(uTint) > 0.005) {
                    col.g += uTint * 0.10;
                }
                if (uFade > 0.005) {
                    col = mix(col, vec3(0.08), uFade * 0.6);
                }
                // 3-way Color Wheels (matching C++ frame_compositor.cpp)
                float wLuma = dot(col, vec3(0.299, 0.587, 0.114));
                float wHighMask = smoothstep(0.45, 0.95, wLuma);
                float wShadMask = 1.0 - smoothstep(0.05, 0.55, wLuma);
                float wMidMask = clamp(1.0 - wHighMask - wShadMask, 0.0, 1.0);
                col += (uWheelShadow.rgb + vec3(uWheelShadow.a)) * wShadMask * 0.25;
                col += (uWheelMid.rgb + vec3(uWheelMid.a)) * wMidMask * 0.25;
                col += (uWheelHigh.rgb + vec3(uWheelHigh.a)) * wHighMask * 0.25;
                // Tone Curves 256x1 RGBA LUT (matching C++ frame_compositor.cpp)
                if (uHasCurveLut == 1) {
                    vec3 cl = clamp(col, 0.0, 1.0);
                    col = vec3(
                        texture2D(uCurveLutTex, vec2(cl.r, 0.5)).r,
                        texture2D(uCurveLutTex, vec2(cl.g, 0.5)).g,
                        texture2D(uCurveLutTex, vec2(cl.b, 0.5)).b
                    );
                }
                if (uSharpen > 0.01) {
                    vec2 d = uTexelStep;
                    vec3 n = (
                        texture2D(uTexSampler, clamp(uv + vec2(d.x, 0.0), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - vec2(d.x, 0.0), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv + vec2(0.0, d.y), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - vec2(0.0, d.y), 0.0, 1.0)).rgb
                    ) * 0.25;
                    col += (col - n) * uSharpen;
                }

                // Apply color VFX chain
                col = applyColorVfx(vTexCoord, col, uEffId0, uEffInt.x, uTimeSec * uEffSpd.x);
                col = applyColorVfx(vTexCoord, col, uEffId1, uEffInt.y, uTimeSec * uEffSpd.y);
                col = applyColorVfx(vTexCoord, col, uEffId2, uEffInt.z, uTimeSec * uEffSpd.z);
                col = applyColorVfx(vTexCoord, col, uEffId3, uEffInt.w, uTimeSec * uEffSpd.w);

                if (uVignette > 0.005) {
                    float vd = length(vTexCoord - vec2(0.5));
                    col *= (1.0 - smoothstep(0.35, 0.85, vd) * uVignette * 0.75);
                }
                if (uGrain > 0.005) {
                    float gr = (hash12(vTexCoord * 512.0 + uTimeSec * 23.0) - 0.5) * 0.14 * uGrain;
                    col += vec3(gr);
                }

                float alpha = uOpacity * evalMaskAlpha(vTexCoord);
                if (uChromaEnabled == 1) {
                    float dist = length(col - uChromaColor);
                    float keyMask = smoothstep(uChromaParams.x * 0.7, uChromaParams.x * 1.2 + 0.05, dist);
                    alpha *= keyMask;
                    col.g = mix(col.g, min(col.g, max(col.r, col.b)), uChromaParams.y * (1.0 - keyMask));
                }

                col = clamp(col, 0.0, 1.0) * clamp(alpha, 0.0, 1.0);
                gl_FragColor = vec4(col, 1.0);
            }
        """
    }
}
