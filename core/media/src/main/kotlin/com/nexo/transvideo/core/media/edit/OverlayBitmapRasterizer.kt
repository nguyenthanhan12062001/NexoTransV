package com.nexo.transvideo.core.media.edit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil

/**
 * Rasterizes Vietnamese text, sticker, karaoke, and subtitle overlays on Kotlin side using Android
 * `StaticLayout` so C++ GL compositor receives pure premultiplied RGBA bitmaps without needing
 * HarfBuzz/FreeType inside `libnexo_edit.so`.
 */
object OverlayBitmapRasterizer {

    data class RasterizedOverlay(
        val path: String,
        val width: Int,
        val height: Int,
    )

    data class TextRasterStyle(
        val strokeColorArgb: Int = 0xFF000000.toInt(),
        val strokeWidthPx: Float = 0f,
        val shadowColorArgb: Int = 0x99000000.toInt(),
        val shadowOffsetX: Float = 0f,
        val shadowOffsetY: Float = 2f,
        val shadowBlurPx: Float = 0f,
        val bgCornerRadiusPx: Float = 12f,
        val gradientEndArgb: Int? = null,
        val align: Layout.Alignment = Layout.Alignment.ALIGN_CENTER,
        val letterSpacing: Float = 0f,
        val lineSpacingMultiplier: Float = 1.15f,
        val bold: Boolean = true,
        val italic: Boolean = false,
        val visibleCharsFraction: Float = 1f,
        val highlightStart: Int = -1,
        val highlightEnd: Int = -1,
        val highlightColorArgb: Int = 0xFFFFD54F.toInt(),
        val typeface: Typeface? = null,
    )

    fun rasterizeTextToRgba(
        text: String,
        outFile: File,
        maxWidthPx: Int = 960,
        fontSizePx: Float = 42f,
        textColorArgb: Int = 0xFFFFFFFF.toInt(),
        bgColorArgb: Int = 0x80000000.toInt(),
        style: TextRasterStyle = TextRasterStyle(),
    ): Result<RasterizedOverlay> = runCatching {
        val rawClean = text.trim()
        require(rawClean.isNotEmpty()) { "Overlay text must not be blank" }
        val visibleCount = if (style.visibleCharsFraction < 0.999f) {
            (rawClean.length * style.visibleCharsFraction.coerceIn(0f, 1f)).toInt().coerceAtLeast(1)
        } else {
            rawClean.length
        }
        val clean = rawClean.substring(0, visibleCount)

        val charSequence: CharSequence = if (
            style.highlightStart in 0 until clean.length &&
            style.highlightEnd > style.highlightStart
        ) {
            SpannableString(clean).apply {
                setSpan(
                    ForegroundColorSpan(style.highlightColorArgb),
                    style.highlightStart,
                    style.highlightEnd.coerceAtMost(clean.length),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        } else {
            clean
        }

        val strokeExtra = ceil(style.strokeWidthPx.coerceAtLeast(0f)).toInt()
        val shadowExtra = ceil((style.shadowBlurPx + kotlin.math.max(kotlin.math.abs(style.shadowOffsetX), kotlin.math.abs(style.shadowOffsetY))).coerceAtLeast(0f)).toInt()
        val padH = ((fontSizePx * 0.45f).toInt().coerceAtLeast(8)) + strokeExtra + shadowExtra
        val padV = ((fontSizePx * 0.25f).toInt().coerceAtLeast(6)) + strokeExtra + shadowExtra
        val innerMaxW = (maxWidthPx - padH * 2).coerceAtLeast(64)

        val tfStyle = when {
            style.bold && style.italic -> Typeface.BOLD_ITALIC
            style.bold -> Typeface.BOLD
            style.italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        val resolvedTypeface = Typeface.create(style.typeface ?: Typeface.DEFAULT, tfStyle)

        val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColorArgb
            textSize = fontSizePx.coerceIn(16f, 160f)
            typeface = resolvedTypeface
            letterSpacing = style.letterSpacing.coerceIn(-0.1f, 0.5f)
            if (style.shadowBlurPx > 0.01f) {
                setShadowLayer(style.shadowBlurPx, style.shadowOffsetX, style.shadowOffsetY, style.shadowColorArgb)
            }
        }
        val layout = StaticLayout.Builder
            .obtain(charSequence, 0, charSequence.length, fillPaint, innerMaxW)
            .setAlignment(style.align)
            .setLineSpacing(0f, style.lineSpacingMultiplier.coerceIn(0.8f, 2.0f))
            .setIncludePad(false)
            .build()

        var maxLineW = 0f
        for (i in 0 until layout.lineCount) {
            maxLineW = maxOf(maxLineW, layout.getLineWidth(i))
        }
        val bmpW = (ceil(maxLineW).toInt() + padH * 2).coerceIn(16, maxWidthPx.coerceAtLeast(64))
        val bmpH = (layout.height + padV * 2).coerceIn(16, 1024)
        val alignedW = if (bmpW % 2 == 0) bmpW else bmpW + 1
        val alignedH = if (bmpH % 2 == 0) bmpH else bmpH + 1

        val bitmap = Bitmap.createBitmap(alignedW, alignedH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if ((bgColorArgb ushr 24) > 0) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = bgColorArgb
                this.style = Paint.Style.FILL
            }
            val radius = style.bgCornerRadiusPx.coerceAtLeast(0f)
            canvas.drawRoundRect(
                RectF(0f, 0f, alignedW.toFloat(), alignedH.toFloat()),
                radius,
                radius,
                bgPaint,
            )
        }

        val dx = when (style.align) {
            Layout.Alignment.ALIGN_NORMAL -> padH.toFloat()
            Layout.Alignment.ALIGN_OPPOSITE -> (alignedW - innerMaxW - padH).toFloat()
            else -> ((alignedW - innerMaxW) * 0.5f)
        }

        canvas.save()
        canvas.translate(dx, padV.toFloat())

        if (style.strokeWidthPx > 0.25f) {
            val strokePaint = TextPaint(fillPaint).apply {
                this.style = Paint.Style.STROKE
                strokeWidth = style.strokeWidthPx
                strokeJoin = Paint.Join.ROUND
                color = style.strokeColorArgb
                shader = null
                clearShadowLayer()
            }
            val strokeLayout = StaticLayout.Builder
                .obtain(clean, 0, clean.length, strokePaint, innerMaxW)
                .setAlignment(style.align)
                .setLineSpacing(0f, style.lineSpacingMultiplier.coerceIn(0.8f, 2.0f))
                .setIncludePad(false)
                .build()
            strokeLayout.draw(canvas)
        }

        if (style.gradientEndArgb != null && style.highlightStart < 0) {
            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, layout.height.toFloat().coerceAtLeast(1f),
                textColorArgb, style.gradientEndArgb,
                Shader.TileMode.CLAMP,
            )
        }

        layout.draw(canvas)
        canvas.restore()

        val buffer = ByteBuffer.allocate(alignedW * alignedH * 4)
        bitmap.copyPixelsToBuffer(buffer)
        bitmap.recycle()

        outFile.parentFile?.mkdirs()
        outFile.writeBytes(buffer.array())
        RasterizedOverlay(
            path = outFile.absolutePath,
            width = alignedW,
            height = alignedH,
        )
    }

    fun rasterizeImageToRgba(
        imagePath: String,
        outFile: File,
        maxDimPx: Int = 1280,
    ): Result<RasterizedOverlay> = runCatching {
        val srcFile = File(imagePath)
        require(srcFile.isFile) { "Image overlay file not found: $imagePath" }
        val boundsOpts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(srcFile.absolutePath, boundsOpts)
        val rawW = boundsOpts.outWidth.coerceAtLeast(1)
        val rawH = boundsOpts.outHeight.coerceAtLeast(1)
        var sample = 1
        while ((rawW / sample) > maxDimPx * 2 || (rawH / sample) > maxDimPx * 2) sample *= 2
        val decodeOpts = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = android.graphics.BitmapFactory.decodeFile(srcFile.absolutePath, decodeOpts)
            ?: error("Failed to decode bitmap overlay: $imagePath")
        val orient = runCatching {
            android.media.ExifInterface(srcFile.absolutePath)
                .getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)
        if (orient != android.media.ExifInterface.ORIENTATION_NORMAL && orient != android.media.ExifInterface.ORIENTATION_UNDEFINED) {
            val mat = android.graphics.Matrix()
            when (orient) {
                android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> mat.postScale(-1f, 1f)
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> mat.postRotate(180f)
                android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> mat.postScale(1f, -1f)
                android.media.ExifInterface.ORIENTATION_TRANSPOSE -> { mat.postRotate(90f); mat.postScale(-1f, 1f) }
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> mat.postRotate(90f)
                android.media.ExifInterface.ORIENTATION_TRANSVERSE -> { mat.postRotate(-90f); mat.postScale(-1f, 1f) }
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> mat.postRotate(-90f)
            }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mat, true)
            if (rotated !== bmp) bmp.recycle()
            bmp = rotated
        }
        val longest = maxOf(bmp.width, bmp.height)
        if (longest > maxDimPx) {
            val scale = maxDimPx.toFloat() / longest.toFloat()
            val dstW = ((bmp.width * scale).toInt() / 2 * 2).coerceAtLeast(2)
            val dstH = ((bmp.height * scale).toInt() / 2 * 2).coerceAtLeast(2)
            val scaled = Bitmap.createScaledBitmap(bmp, dstW, dstH, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        val alignedW = (bmp.width + 1) and 1.inv()
        val alignedH = (bmp.height + 1) and 1.inv()
        val finalBmp = if (bmp.width != alignedW || bmp.height != alignedH) {
            val padded = Bitmap.createBitmap(alignedW, alignedH, Bitmap.Config.ARGB_8888)
            val c = Canvas(padded)
            c.drawBitmap(bmp, 0f, 0f, null)
            bmp.recycle()
            padded
        } else if (bmp.config != Bitmap.Config.ARGB_8888) {
            val conv = bmp.copy(Bitmap.Config.ARGB_8888, false)
            bmp.recycle()
            conv
        } else {
            bmp
        }
        val buf = ByteBuffer.allocate(alignedW * alignedH * 4)
        finalBmp.copyPixelsToBuffer(buf)
        finalBmp.recycle()
        outFile.parentFile?.mkdirs()
        outFile.writeBytes(buf.array())
        RasterizedOverlay(path = outFile.absolutePath, width = alignedW, height = alignedH)
    }

    fun materializePlanOverlays(
        plan: EditPlan,
        overlaysDir: File,
        revision: Int = 0,
        typefaceResolver: (String) -> Typeface? = { null },
    ): EditPlan {
        if (plan.overlays.isEmpty()) return plan
        val canvasMaxW = (plan.canvas.width * 0.88f).toInt().coerceIn(240, 1920)
        val updated = plan.overlays.map { ov ->
            if (ov.kind.equals("ADJUSTMENT", ignoreCase = true) || ov.kind.equals("PIP_VIDEO", ignoreCase = true)) {
                return@map ov
            }
            if (!ov.bitmapPath.isNullOrBlank() && File(ov.bitmapPath).exists()) {
                val isRawRgba = ov.bitmapPath.endsWith(".rgba", ignoreCase = true) && ov.bitmapWidth > 0 && ov.bitmapHeight > 0
                if (isRawRgba) return@map ov
                val safeId = ov.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                val outFile = File(overlaysDir, "${safeId}_img_${revision}.rgba")
                val maxDim = maxOf(plan.canvas.width, plan.canvas.height).coerceIn(512, 1920)
                val raster = rasterizeImageToRgba(ov.bitmapPath, outFile, maxDimPx = maxDim).getOrNull()
                return@map if (raster != null) {
                    ov.copy(bitmapPath = raster.path, bitmapWidth = raster.width, bitmapHeight = raster.height)
                } else {
                    ov
                }
            }
            if (ov.content.isBlank()) return@map ov
            val safeId = ov.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val file = File(overlaysDir, "${safeId}_${revision}.rgba")
            val fontPx = (ov.fontSizeSp * (plan.canvas.height.toFloat() / 720f).coerceIn(0.8f, 3f))
                .coerceIn(20f, 128f)
            val raster = rasterizeTextToRgba(
                text = ov.content,
                outFile = file,
                maxWidthPx = canvasMaxW,
                fontSizePx = fontPx,
                textColorArgb = ov.colorArgb.toInt(),
                bgColorArgb = ov.bgColorArgb.toInt(),
                style = TextRasterStyle(
                    strokeColorArgb = ov.strokeColorArgb.toInt(),
                    strokeWidthPx = ov.strokeWidthPx,
                    shadowColorArgb = ov.shadowColorArgb.toInt(),
                    shadowOffsetX = ov.shadowOffsetX,
                    shadowOffsetY = ov.shadowOffsetY,
                    shadowBlurPx = ov.shadowBlurPx,
                    bgCornerRadiusPx = ov.bgCornerRadiusPx,
                    gradientEndArgb = ov.gradientEndArgb?.toInt(),
                    align = when (ov.align) {
                        "LEFT" -> Layout.Alignment.ALIGN_NORMAL
                        "RIGHT" -> Layout.Alignment.ALIGN_OPPOSITE
                        else -> Layout.Alignment.ALIGN_CENTER
                    },
                    letterSpacing = ov.letterSpacing,
                    lineSpacingMultiplier = ov.lineHeightMultiplier,
                    bold = ov.bold,
                    italic = ov.italic,
                    highlightColorArgb = ov.karaokeActiveColorArgb.toInt(),
                    typeface = typefaceResolver(ov.fontId),
                ),
            ).getOrNull()
            if (raster != null) {
                ov.copy(
                    bitmapPath = raster.path,
                    bitmapWidth = raster.width,
                    bitmapHeight = raster.height,
                )
            } else {
                ov
            }
        }
        return plan.copy(overlays = updated)
    }
}
