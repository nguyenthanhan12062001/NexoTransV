package com.nexo.transvideo.core.media.edit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.OverlaySettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.StaticOverlaySettings
import com.nexo.transvideo.core.common.AnimationEval
import com.nexo.transvideo.core.model.AnimPresetKind
import com.nexo.transvideo.core.model.AnimSpec
import com.nexo.transvideo.core.model.CanvasAspect
import com.nexo.transvideo.core.model.CanvasFit
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EasingSpec
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.VideoClip
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Shared Media3 GL Effect & AudioProcessor builder used by both live ExoPlayer preview
 * (`StudioPlayerSync`) and export fallback (`Media3VideoEditEngine`), ensuring WYSIWYG parity
 * across filters, color grading, crop, rotate/flip, speed, aspect ratio, overlays, and clip fades.
 */
@OptIn(UnstableApi::class)
object Media3EffectFactory {

    /**
     * Builds GPU video effects for ExoPlayer live preview of the current [clip] and [canvas].
     * Returns an empty list if there are no visual transforms/filters beyond identity.
     */
    fun buildPreviewEffects(
        clip: VideoClip?,
        canvas: CanvasSpec,
    ): List<Effect> {
        val effects = mutableListOf<Effect>()
        if (clip != null) {
            clip.crop?.takeIf { it.isValid() && (it.left > 0.002f || it.top > 0.002f || it.right < 0.998f || it.bottom < 0.998f) }
                ?.let { crop ->
                    effects += Crop(
                        (crop.left * 2f - 1f).coerceIn(-1f, 0.99f),
                        (crop.right * 2f - 1f).coerceIn(-0.99f, 1f),
                        (1f - crop.bottom * 2f).coerceIn(-1f, 0.99f),
                        (1f - crop.top * 2f).coerceIn(-0.99f, 1f),
                    )
                }

            val normRot = ((clip.rotationDegrees % 360) + 360) % 360
            val sx = if (clip.flipH) -1f else 1f
            val sy = if (clip.flipV) -1f else 1f
            if (normRot != 0 || sx < 0f || sy < 0f) {
                effects += ScaleAndRotateTransformation.Builder()
                    .setScale(sx, sy)
                    .setRotationDegrees(-normRot.toFloat())
                    .build()
            }

            val planFilter = EditPlanFilter(
                preset = clip.filter.preset.name,
                intensity = clip.filter.intensity,
                brightness = clip.filter.brightness,
                contrast = clip.filter.contrast,
                saturation = clip.filter.saturation,
            )
            val planAdj = clip.adjustments?.takeUnless { it.isIdentity() }?.toPlanAdjustments()
            buildColorMatrixForFilterAndAdjustments(planFilter, planAdj)?.let { matrix ->
                effects += StaticRgbMatrix(matrix)
            }
        }

        resolveCanvasAspectRatio(canvas)?.let { ratio ->
            val layout = if (canvas.fit == CanvasFit.COVER) {
                Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            } else {
                Presentation.LAYOUT_SCALE_TO_FIT
            }
            effects += Presentation.createForAspectRatio(ratio, layout)
        }
        return effects
    }

    /**
     * Builds per-clip Media3 video effects for [Media3VideoEditEngine] export.
     */
    fun planUsesDynamicShader(plan: EditPlan): Boolean =
        plan.effects.any { it.enabled } ||
            plan.clips.any {
                it.mask != null ||
                    it.chromaKey?.enabled == true ||
                    it.posX != 0.5f ||
                    it.posY != 0.5f ||
                    it.scale != 1f ||
                    it.transformRotationDeg != 0f ||
                    it.opacity < 0.999f ||
                    it.keyframesX.isNotEmpty() ||
                    it.keyframesY.isNotEmpty() ||
                    it.keyframesScale.isNotEmpty() ||
                    it.keyframesRotation.isNotEmpty() ||
                    it.keyframesOpacity.isNotEmpty() ||
                    (it.adjustments?.let { adj ->
                        adj.vignette > 0.005f || adj.grain > 0.005f || adj.sharpen > 0.01f ||
                            abs(adj.temperature) > 0.005f || abs(adj.tint) > 0.005f || adj.fade > 0.005f ||
                            abs(adj.wheels.shadows.r) > 1e-4f || abs(adj.wheels.shadows.g) > 1e-4f ||
                            abs(adj.wheels.shadows.b) > 1e-4f || abs(adj.wheels.shadows.luminance) > 1e-4f ||
                            abs(adj.wheels.midtones.r) > 1e-4f || abs(adj.wheels.midtones.g) > 1e-4f ||
                            abs(adj.wheels.midtones.b) > 1e-4f || abs(adj.wheels.midtones.luminance) > 1e-4f ||
                            abs(adj.wheels.highlights.r) > 1e-4f || abs(adj.wheels.highlights.g) > 1e-4f ||
                            abs(adj.wheels.highlights.b) > 1e-4f || abs(adj.wheels.highlights.luminance) > 1e-4f ||
                            !ToneCurveLut.isIdentity(adj.curves)
                    } == true)
            }

    /**
     * Builds per-clip Media3 video effects for [Media3VideoEditEngine] export.
     */
    fun buildClipVideoEffects(
        clip: EditPlanClip,
        skipVisualsForUnifiedShader: Boolean = false,
    ): List<Effect> {
        val effects = mutableListOf<Effect>()
        if (!skipVisualsForUnifiedShader) {
            clip.crop?.takeIf {
                it.right > it.left && it.bottom > it.top &&
                    (it.left > 0.002f || it.top > 0.002f || it.right < 0.998f || it.bottom < 0.998f)
            }?.let { crop ->
                val ndcLeft = (crop.left * 2f - 1f).coerceIn(-1f, 0.99f)
                val ndcRight = (crop.right * 2f - 1f).coerceIn((ndcLeft + 0.01f).coerceAtMost(1f), 1f)
                val ndcBottom = (1f - crop.bottom * 2f).coerceIn(-1f, 0.99f)
                val ndcTop = (1f - crop.top * 2f).coerceIn((ndcBottom + 0.01f).coerceAtMost(1f), 1f)
                effects += Crop(ndcLeft, ndcRight, ndcBottom, ndcTop)
            }

            val normRot = ((clip.rotationDeg % 360) + 360) % 360
            val sx = if (clip.flipH) -1f else 1f
            val sy = if (clip.flipV) -1f else 1f
            if (normRot != 0 || sx < 0f || sy < 0f) {
                effects += ScaleAndRotateTransformation.Builder()
                    .setScale(sx, sy)
                    .setRotationDegrees(-normRot.toFloat())
                    .build()
            }

            buildColorMatrixForFilterAndAdjustments(clip.filter, clip.adjustments)?.let { matrix ->
                effects += StaticRgbMatrix(matrix)
            }
        }

        val isFreezeHold = clip.freezeAtSrcUs != null && clip.freezeHoldUs > 0L
        if (!isFreezeHold) {
            val safeSpeed = resolveEffectiveSpeed(clip)
            if (abs(safeSpeed - 1f) > 0.01f) {
                effects += SpeedChangeEffect(safeSpeed)
            }
        }
        return effects
    }

    internal fun resolveEffectiveSpeed(clip: EditPlanClip): Float {
        val baked = clip.speedCurve?.bakedSpeeds
        if (baked != null && baked.size >= 2) {
            val avgInv = baked.sumOf { 1.0 / it.toDouble().coerceIn(0.1, 10.0) } / baked.size.toDouble()
            if (avgInv > 0.0) {
                return (1.0 / avgInv).toFloat().coerceIn(0.1f, 10f)
            }
        }
        return clip.speed.coerceIn(0.1f, 10f)
    }

    /**
     * Builds composition-level effects (canvas target resolution/fit + time-gated animated overlays).
     * Bitmaps created for [BitmapOverlay] are appended to [createdBitmaps] so the caller recycles them
     * after Transformer finishes or aborts.
     */
    fun buildCompositionVideoEffects(
        plan: EditPlan,
        createdBitmaps: MutableList<Bitmap>,
    ): List<Effect> {
        val effects = mutableListOf<Effect>()
        val targetW = plan.canvas.width.coerceAtLeast(2)
        val targetH = plan.canvas.height.coerceAtLeast(2)
        val layout = if (plan.canvas.fit.equals("COVER", ignoreCase = true)) {
            Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
        } else {
            Presentation.LAYOUT_SCALE_TO_FIT
        }
        if (planUsesDynamicShader(plan)) {
            effects += DynamicStudioGlEffect.forExportPlan(plan)
        }
        effects += Presentation.createForWidthAndHeight(targetW, targetH, layout)

        if (plan.overlays.isNotEmpty()) {
            val emptyPlaceholder = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            var placeholderUsed = false
            val textureOverlays = plan.overlays.mapNotNull { ov ->
                val bmp = loadOverlayBitmap(ov) ?: return@mapNotNull null
                createdBitmaps += bmp
                placeholderUsed = true
                AnimatedPlanBitmapOverlay(
                    overlay = ov,
                    activeBitmap = bmp,
                    transparentBitmap = emptyPlaceholder,
                )
            }
            if (placeholderUsed) {
                createdBitmaps += emptyPlaceholder
                effects += OverlayEffect(textureOverlays)
            } else {
                emptyPlaceholder.recycle()
            }
        }
        return effects
    }

    /**
     * Builds per-clip Media3 audio processors (speed via [SonicAudioProcessor], keyframed gain + fade-in/out).
     */
    fun buildClipAudioProcessors(clip: EditPlanClip): List<AudioProcessor> {
        if (clip.freezeAtSrcUs != null && clip.freezeHoldUs > 0L) {
            return emptyList()
        }
        val processors = mutableListOf<AudioProcessor>()
        val safeSpeed = resolveEffectiveSpeed(clip)
        if (abs(safeSpeed - 1f) > 0.01f) {
            processors += SonicAudioProcessor().apply { setSpeed(safeSpeed) }
        }
        val srcDurUs = (clip.srcEndUs - clip.srcStartUs).coerceAtLeast(1_000L)
        val timelineDurUs = (srcDurUs / safeSpeed.toDouble()).toLong().coerceAtLeast(1_000L)
        val vol = clip.volume.coerceIn(0f, 2f)
        if (abs(vol - 1f) > 0.01f || clip.fadeInUs > 0L || clip.fadeOutUs > 0L || clip.volumeKeyframes.isNotEmpty()) {
            processors += ClipGainFadeAudioProcessor(
                volume = vol,
                fadeInUs = clip.fadeInUs.coerceAtLeast(0L),
                fadeOutUs = clip.fadeOutUs.coerceAtLeast(0L),
                clipDurationUs = timelineDurUs,
                volumeKeyframes = clip.volumeKeyframes.toModelFloatKeyframes(),
            )
        }
        return processors
    }

    /**
     * Computes a column-major 4x4 RGBA color transformation matrix for [filter] + [adjustments],
     * or returns `null` when the resulting matrix is equivalent to identity.
     */
    internal fun buildColorMatrixForFilterAndAdjustments(
        filter: EditPlanFilter,
        adjustments: EditPlanColorAdjustments?,
    ): FloatArray? {
        var mat = identityMatrix4()

        val intensity = filter.intensity.coerceIn(0f, 1f)
        if (!filter.preset.equals("NONE", ignoreCase = true) && intensity > 0.005f) {
            val presetMat = presetMatrix4(filter.preset.uppercase())
            val blended = lerpMatrix4(identityMatrix4(), presetMat, intensity)
            mat = mulMatrix4(blended, mat)
        }

        if (abs(filter.saturation - 1f) > 0.005f) {
            mat = mulMatrix4(saturationMatrix4(filter.saturation.coerceIn(0f, 2.5f)), mat)
        }
        if (abs(filter.contrast - 1f) > 0.005f) {
            mat = mulMatrix4(contrastMatrix4(filter.contrast.coerceIn(0.4f, 2f)), mat)
        }
        if (abs(filter.brightness) > 0.005f) {
            mat = mulMatrix4(offsetMatrix4(filter.brightness, filter.brightness, filter.brightness), mat)
        }

        if (adjustments != null) {
            if (abs(adjustments.exposure) > 0.005f) {
                val expScale = 2f.pow(adjustments.exposure.coerceIn(-2f, 2f))
                mat = mulMatrix4(scaleMatrix4(expScale, expScale, expScale), mat)
            }
            val totalSat = (1f + adjustments.saturation + adjustments.vibrance * 0.5f).coerceIn(0f, 2.5f)
            if (abs(totalSat - 1f) > 0.005f) {
                mat = mulMatrix4(saturationMatrix4(totalSat), mat)
            }
            val adjContrast = (1f + adjustments.contrast).coerceIn(0.3f, 2.2f)
            if (abs(adjContrast - 1f) > 0.005f) {
                mat = mulMatrix4(contrastMatrix4(adjContrast), mat)
            }
            if (abs(adjustments.temperature) > 0.005f || abs(adjustments.tint) > 0.005f) {
                val temp = adjustments.temperature.coerceIn(-1f, 1f)
                val tint = adjustments.tint.coerceIn(-1f, 1f)
                val rScale = (1f + temp * 0.18f + tint * 0.06f).coerceIn(0.5f, 1.5f)
                val gScale = (1f - tint * 0.16f).coerceIn(0.5f, 1.5f)
                val bScale = (1f - temp * 0.18f + tint * 0.06f).coerceIn(0.5f, 1.5f)
                mat = mulMatrix4(scaleMatrix4(rScale, gScale, bScale), mat)
            }
            val toneOffset = (
                adjustments.brightness * 0.5f +
                    adjustments.shadows * 0.18f -
                    adjustments.highlights * 0.10f +
                    adjustments.whites * 0.12f +
                    adjustments.blacks * 0.12f
                ).coerceIn(-0.6f, 0.6f)
            if (abs(toneOffset) > 0.005f) {
                mat = mulMatrix4(offsetMatrix4(toneOffset, toneOffset, toneOffset), mat)
            }
            if (adjustments.fade > 0.005f) {
                val f = adjustments.fade.coerceIn(0f, 1f)
                val scale = 1f - 0.18f * f
                val lift = 0.14f * f
                mat = mulMatrix4(offsetMatrix4(lift, lift, lift), mulMatrix4(scaleMatrix4(scale, scale, scale), mat))
            }
        }

        return if (isNearIdentity(mat)) null else mat
    }

    private fun resolveCanvasAspectRatio(canvas: CanvasSpec): Float? = when (canvas.aspect) {
        CanvasAspect.ORIGINAL -> null
        CanvasAspect.RATIO_9_16 -> 9f / 16f
        CanvasAspect.RATIO_16_9 -> 16f / 9f
        CanvasAspect.RATIO_1_1 -> 1f
        CanvasAspect.RATIO_4_5 -> 4f / 5f
    }

    private fun loadOverlayBitmap(ov: EditPlanOverlay): Bitmap? {
        val path = ov.bitmapPath?.takeIf { it.isNotBlank() } ?: return null
        val file = File(path)
        if (!file.exists()) return null
        return runCatching {
            if (ov.bitmapWidth > 0 && ov.bitmapHeight > 0 && path.endsWith(".rgba", ignoreCase = true)) {
                val expectedBytes = ov.bitmapWidth * ov.bitmapHeight * 4
                val raw = file.readBytes()
                if (raw.size >= expectedBytes) {
                    Bitmap.createBitmap(ov.bitmapWidth, ov.bitmapHeight, Bitmap.Config.ARGB_8888).apply {
                        copyPixelsFromBuffer(ByteBuffer.wrap(raw, 0, expectedBytes))
                    }
                } else {
                    null
                }
            } else {
                BitmapFactory.decodeFile(path)
            }
        }.getOrNull()
    }

    private fun ColorAdjustments.toPlanAdjustments(): EditPlanColorAdjustments = EditPlanColorAdjustments(
        exposure = exposure,
        brightness = brightness,
        contrast = contrast,
        saturation = saturation,
        vibrance = vibrance,
        highlights = highlights,
        shadows = shadows,
        whites = whites,
        blacks = blacks,
        temperature = temperature,
        tint = tint,
        fade = fade,
        sharpen = sharpen,
        vignette = vignette,
        grain = grain,
        wheels = EditPlanColorWheels(
            shadows = EditPlanColorWheel(wheels.shadows.r, wheels.shadows.g, wheels.shadows.b, wheels.shadows.luminance),
            midtones = EditPlanColorWheel(wheels.midtones.r, wheels.midtones.g, wheels.midtones.b, wheels.midtones.luminance),
            highlights = EditPlanColorWheel(wheels.highlights.r, wheels.highlights.g, wheels.highlights.b, wheels.highlights.luminance),
        ),
        curves = EditPlanToneCurves(
            lumaPoints = curves.lumaPoints,
            redPoints = curves.redPoints,
            greenPoints = curves.greenPoints,
            bluePoints = curves.bluePoints,
        ),
    )

    private class StaticRgbMatrix(private val matrix: FloatArray) : RgbMatrix {
        override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray = matrix
    }

    private class AnimatedPlanBitmapOverlay(
        private val overlay: EditPlanOverlay,
        private val activeBitmap: Bitmap,
        private val transparentBitmap: Bitmap,
    ) : BitmapOverlay() {

        private val kfsX = overlay.keyframesX.toModelKeyframes()
        private val kfsY = overlay.keyframesY.toModelKeyframes()
        private val kfsScale = overlay.keyframesScale.toModelKeyframes()
        private val kfsRot = overlay.keyframesRotation.toModelKeyframes()
        private val kfsOpacity = overlay.keyframesOpacity.toModelKeyframes()
        private val animIn = overlay.animIn?.toModelAnim()
        private val animOut = overlay.animOut?.toModelAnim()
        private val animLoop = overlay.animLoop?.toModelAnim()

        private val durationMs = ((overlay.timelineEndUs - overlay.timelineStartUs) / 1_000L).coerceAtLeast(1L)

        override fun getBitmap(presentationTimeUs: Long): Bitmap =
            if (presentationTimeUs in overlay.timelineStartUs..overlay.timelineEndUs) {
                activeBitmap
            } else {
                transparentBitmap
            }

        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
            if (presentationTimeUs !in overlay.timelineStartUs..overlay.timelineEndUs) {
                return StaticOverlaySettings.Builder()
                    .setAlphaScale(0f)
                    .build()
            }
            val localMs = ((presentationTimeUs - overlay.timelineStartUs) / 1_000L).coerceIn(0L, durationMs)
            val anim = AnimationEval.evalPresetAnimation(
                localMs = localMs,
                durationMs = durationMs,
                animIn = animIn,
                animOut = animOut,
                animLoop = animLoop,
            )
            val x = (AnimationEval.evalFloat(overlay.centerX, kfsX, localMs) + anim.offsetX).coerceIn(0f, 1f)
            val y = (AnimationEval.evalFloat(overlay.centerY, kfsY, localMs) + anim.offsetY).coerceIn(0f, 1f)
            val scale = (AnimationEval.evalFloat(overlay.scale, kfsScale, localMs) * anim.scale).coerceIn(0.1f, 6f)
            val rot = AnimationEval.evalFloat(overlay.rotationDeg, kfsRot, localMs) + anim.rotationDeg
            val alpha = (AnimationEval.evalFloat(overlay.opacity, kfsOpacity, localMs) * anim.opacity).coerceIn(0f, 1f)

            val ndcX = x * 2f - 1f
            val ndcY = 1f - y * 2f
            return StaticOverlaySettings.Builder()
                .setAlphaScale(alpha)
                .setBackgroundFrameAnchor(ndcX, ndcY)
                .setOverlayFrameAnchor(0f, 0f)
                .setScale(scale, scale)
                .setRotationDegrees(-rot)
                .build()
        }

        private fun List<EditPlanKeyframe>.toModelKeyframes(): List<FloatKeyframe> =
            map {
                FloatKeyframe(
                    tMs = (it.tUs / 1_000L).coerceAtLeast(0L),
                    value = it.value,
                    easing = EasingSpec(runCatching { EasingKind.valueOf(it.easing) }.getOrDefault(EasingKind.LINEAR)),
                )
            }

        private fun EditPlanAnimSpec.toModelAnim(): AnimSpec = AnimSpec(
            kind = runCatching { AnimPresetKind.valueOf(kind) }.getOrDefault(AnimPresetKind.NONE),
            durationMs = (durationUs / 1_000L).coerceAtLeast(0L),
        )
    }

    private class ClipGainFadeAudioProcessor(
        private val volume: Float,
        private val fadeInUs: Long,
        private val fadeOutUs: Long,
        private val clipDurationUs: Long,
        private val volumeKeyframes: List<FloatKeyframe> = emptyList(),
    ) : BaseAudioProcessor() {

        private var processedFrames = 0L

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount in 1..2) {
                inputAudioFormat
            } else {
                AudioProcessor.AudioFormat.NOT_SET
            }
        }

        override fun onFlush() {
            processedFrames = 0L
        }

        override fun onReset() {
            processedFrames = 0L
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            val remaining = inputBuffer.remaining()
            if (remaining == 0) return

            val outBuf = replaceOutputBuffer(remaining).order(ByteOrder.LITTLE_ENDIAN)
            val inBuf = inputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN)
            inputBuffer.position(inputBuffer.limit())

            val ch = inputAudioFormat.channelCount.coerceIn(1, 2)
            val sr = inputAudioFormat.sampleRate.coerceAtLeast(1)
            val frames = remaining / (2 * ch)

            for (f in 0 until frames) {
                val frameUs = (processedFrames * 1_000_000L) / sr
                var gain = if (volumeKeyframes.isNotEmpty()) {
                    AnimationEval.evalFloat(volume, volumeKeyframes, frameUs / 1_000L).coerceIn(0f, 2f)
                } else {
                    volume
                }
                if (fadeInUs > 0L && frameUs < fadeInUs) {
                    gain *= (frameUs.toFloat() / fadeInUs.toFloat()).coerceIn(0f, 1f)
                }
                if (fadeOutUs > 0L && clipDurationUs > 0L) {
                    val remUs = (clipDurationUs - frameUs).coerceAtLeast(0L)
                    if (remUs < fadeOutUs) {
                        gain *= (remUs.toFloat() / fadeOutUs.toFloat()).coerceIn(0f, 1f)
                    }
                }
                for (c in 0 until ch) {
                    val sample = inBuf.short.toFloat() / 32_768f
                    val out = (sample * gain).coerceIn(-1f, 1f)
                    outBuf.putShort((out * 32_767f).roundToInt().toShort())
                }
                processedFrames++
            }
            outBuf.flip()
        }
    }

    internal fun List<EditPlanKeyframe>.toModelFloatKeyframes(): List<FloatKeyframe> =
        sortedBy { it.tUs }.map {
            FloatKeyframe(
                tMs = (it.tUs / 1_000L).coerceAtLeast(0L),
                value = it.value,
                easing = EasingSpec(runCatching { EasingKind.valueOf(it.easing) }.getOrDefault(EasingKind.LINEAR)),
            )
        }

    private fun presetMatrix4(preset: String): FloatArray = when (preset) {
        "WARM" -> colMatrix4(
            1.12f, 0.02f, 0.0f, 0.02f,
            0.03f, 1.02f, 0.0f, 0.01f,
            0.0f, 0.0f, 0.86f, -0.02f,
        )
        "COOL" -> colMatrix4(
            0.90f, 0.0f, 0.02f, -0.01f,
            0.02f, 1.01f, 0.04f, 0.0f,
            0.04f, 0.04f, 1.15f, 0.02f,
        )
        "BW" -> mulMatrix4(contrastMatrix4(1.12f), saturationMatrix4(0f))
        "VIVID" -> mulMatrix4(contrastMatrix4(1.12f), saturationMatrix4(1.38f))
        "CINEMA" -> colMatrix4(
            1.06f, -0.02f, -0.02f, -0.02f,
            0.0f, 1.02f, 0.02f, -0.01f,
            -0.02f, 0.03f, 1.08f, 0.02f,
        )
        "VINTAGE" -> colMatrix4(
            0.92f, 0.14f, 0.06f, 0.05f,
            0.10f, 0.86f, 0.08f, 0.04f,
            0.04f, 0.06f, 0.68f, 0.03f,
        )
        "TEAL_ORANGE" -> colMatrix4(
            1.14f, 0.04f, -0.06f, 0.01f,
            -0.02f, 1.02f, 0.08f, 0.0f,
            -0.08f, 0.06f, 1.14f, 0.01f,
        )
        "FILM_FADE" -> mulMatrix4(
            offsetMatrix4(0.06f, 0.055f, 0.06f),
            mulMatrix4(contrastMatrix4(0.86f), saturationMatrix4(0.85f)),
        )
        "NOIR" -> mulMatrix4(contrastMatrix4(1.30f), saturationMatrix4(0f))
        "PASTEL" -> mulMatrix4(
            offsetMatrix4(0.07f, 0.065f, 0.07f),
            mulMatrix4(contrastMatrix4(0.88f), saturationMatrix4(1.12f)),
        )
        "GOLDEN_HOUR" -> colMatrix4(
            1.18f, 0.06f, -0.02f, 0.03f,
            0.04f, 1.04f, -0.02f, 0.015f,
            0.0f, 0.0f, 0.78f, -0.02f,
        )
        "CYBERPUNK" -> colMatrix4(
            1.16f, -0.04f, 0.12f, 0.01f,
            -0.04f, 0.96f, 0.12f, 0.0f,
            0.12f, 0.06f, 1.22f, 0.02f,
        )
        "FOREST" -> colMatrix4(
            0.88f, 0.02f, 0.0f, -0.01f,
            0.04f, 1.14f, 0.02f, 0.01f,
            0.0f, 0.04f, 0.92f, -0.01f,
        )
        "SUNSET" -> colMatrix4(
            1.20f, 0.04f, 0.04f, 0.03f,
            0.02f, 0.94f, 0.04f, 0.0f,
            0.04f, 0.0f, 0.88f, 0.01f,
        )
        "MONO_SOFT" -> mulMatrix4(
            offsetMatrix4(0.04f, 0.04f, 0.04f),
            mulMatrix4(contrastMatrix4(0.92f), saturationMatrix4(0f)),
        )
        "CRISP_HD" -> mulMatrix4(contrastMatrix4(1.16f), saturationMatrix4(1.14f))
        else -> identityMatrix4()
    }

    private fun identityMatrix4(): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun colMatrix4(
        rr: Float, rg: Float, rb: Float, ro: Float,
        gr: Float, gg: Float, gb: Float, go: Float,
        br: Float, bg: Float, bb: Float, bo: Float,
    ): FloatArray = floatArrayOf(
        rr, gr, br, 0f,
        rg, gg, bg, 0f,
        rb, gb, bb, 0f,
        ro, go, bo, 1f,
    )

    private fun scaleMatrix4(sx: Float, sy: Float, sz: Float): FloatArray = colMatrix4(
        sx, 0f, 0f, 0f,
        0f, sy, 0f, 0f,
        0f, 0f, sz, 0f,
    )

    private fun offsetMatrix4(or: Float, og: Float, ob: Float): FloatArray = colMatrix4(
        1f, 0f, 0f, or,
        0f, 1f, 0f, og,
        0f, 0f, 1f, ob,
    )

    private fun contrastMatrix4(c: Float): FloatArray {
        val t = 0.5f * (1f - c)
        return colMatrix4(
            c, 0f, 0f, t,
            0f, c, 0f, t,
            0f, 0f, c, t,
        )
    }

    private fun saturationMatrix4(s: Float): FloatArray {
        val inv = 1f - s
        val lr = 0.2126f * inv
        val lg = 0.7152f * inv
        val lb = 0.0722f * inv
        return colMatrix4(
            lr + s, lg, lb, 0f,
            lr, lg + s, lb, 0f,
            lr, lg, lb + s, 0f,
        )
    }

    private fun lerpMatrix4(a: FloatArray, b: FloatArray, t: Float): FloatArray {
        val f = t.coerceIn(0f, 1f)
        return FloatArray(16) { i -> a[i] + (b[i] - a[i]) * f }
    }

    private fun mulMatrix4(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (col in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) {
                    sum += a[k * 4 + row] * b[col * 4 + k]
                }
                out[col * 4 + row] = sum
            }
        }
        return out
    }

    private fun isNearIdentity(m: FloatArray): Boolean {
        val id = identityMatrix4()
        for (i in 0 until 16) {
            if (abs(m[i] - id[i]) > 1e-3f) return false
        }
        return true
    }
}
