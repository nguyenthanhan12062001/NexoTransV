package com.nexo.transvideo.feature.dubbing.impl

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

internal fun formatTimeTenths(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSec = safe / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    val tenths = (safe % 1000L) / 100L
    return String.format(Locale.US, "%d:%02d.%d", mins, secs, tenths)
}

internal fun formatTimeCompact(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

internal suspend fun decodeBitmapFile(path: String?, maxSampleSize: Int = 1): Bitmap? =
    withContext(Dispatchers.IO) {
        if (path.isNullOrBlank()) return@withContext null
        val file = File(path)
        if (!file.exists() || file.length() <= 0L) return@withContext null
        runCatching {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = maxSampleSize.coerceAtLeast(1)
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }
