package com.nexo.transvideo.core.media.edit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil

/**
 * Rasterizes Vietnamese text, sticker, and subtitle overlays on Kotlin side using Android
 * `StaticLayout` so C++ GL compositor receives pure premultiplied RGBA bitmaps without needing
 * HarfBuzz/FreeType inside `libnexo_edit.so`.
 */
object OverlayBitmapRasterizer {

    data class RasterizedOverlay(
        val path: String,
        val width: Int,
        val height: Int,
    )

    fun rasterizeTextToRgba(
        text: String,
        outFile: File,
        maxWidthPx: Int = 960,
        fontSizePx: Float = 42f,
        textColorArgb: Int = 0xFFFFFFFF.toInt(),
        bgColorArgb: Int = 0x80000000.toInt(),
    ): Result<RasterizedOverlay> = runCatching {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "Overlay text must not be blank" }
        val padH = (fontSizePx * 0.45f).toInt().coerceAtLeast(8)
        val padV = (fontSizePx * 0.25f).toInt().coerceAtLeast(6)
        val innerMaxW = (maxWidthPx - padH * 2).coerceAtLeast(64)

        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColorArgb
            textSize = fontSizePx.coerceIn(16f, 160f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val layout = StaticLayout.Builder
            .obtain(clean, 0, clean.length, paint, innerMaxW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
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
                style = Paint.Style.FILL
            }
            val radius = (fontSizePx * 0.25f).coerceAtLeast(6f)
            canvas.drawRoundRect(
                RectF(0f, 0f, alignedW.toFloat(), alignedH.toFloat()),
                radius,
                radius,
                bgPaint,
            )
        }
        canvas.save()
        canvas.translate(((alignedW - innerMaxW) * 0.5f), padV.toFloat())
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

    fun materializePlanOverlays(
        plan: EditPlan,
        overlaysDir: File,
        revision: Int = 0,
    ): EditPlan {
        if (plan.overlays.isEmpty()) return plan
        val canvasMaxW = (plan.canvas.width * 0.88f).toInt().coerceIn(240, 1920)
        val updated = plan.overlays.map { ov ->
            if (!ov.bitmapPath.isNullOrBlank() && File(ov.bitmapPath).exists()) {
                return@map ov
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
