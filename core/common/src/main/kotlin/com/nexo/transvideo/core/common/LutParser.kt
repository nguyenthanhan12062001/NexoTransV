package com.nexo.transvideo.core.common

/**
 * Pure-Kotlin parser and validator for 3D LUT files (`.cube` and `.3dl`).
 * Supports standard cube dimensions 17, 33, and 65 (capped safely for mobile GPU memory).
 */
object LutParser {

    data class ParsedLut3D(
        val title: String,
        val size: Int,
        val dataRgb: FloatArray,
    )

    private val ALLOWED_SIZES = setOf(2, 4, 8, 17, 33, 65)

    fun parseCube(content: String, fallbackName: String = "Custom LUT"): Result<ParsedLut3D> = runCatching {
        var title = fallbackName
        var size = 0
        val values = mutableListOf<Float>()

        for (rawLine in content.lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("TITLE", ignoreCase = true) -> {
                    title = line.substringAfter(' ').trim().trim('"').ifBlank { fallbackName }
                }
                line.startsWith("LUT_3D_SIZE", ignoreCase = true) -> {
                    size = line.substringAfter(' ').trim().toIntOrNull()
                        ?: error("Invalid LUT_3D_SIZE: $line")
                    require(size in ALLOWED_SIZES) { "Unsupported LUT_3D_SIZE: $size (supported: 17, 33, 65)" }
                }
                line.startsWith("DOMAIN_MIN", ignoreCase = true) ||
                    line.startsWith("DOMAIN_MAX", ignoreCase = true) ||
                    line.startsWith("LUT_1D_SIZE", ignoreCase = true) -> Unit
                else -> {
                    val parts = line.split(Regex("\\s+"))
                    require(parts.size >= 3) { "Malformed LUT row: $line" }
                    val r = parts[0].toFloatOrNull() ?: error("Invalid float in LUT: ${parts[0]}")
                    val g = parts[1].toFloatOrNull() ?: error("Invalid float in LUT: ${parts[1]}")
                    val b = parts[2].toFloatOrNull() ?: error("Invalid float in LUT: ${parts[2]}")
                    values.add(r.coerceIn(0f, 1f))
                    values.add(g.coerceIn(0f, 1f))
                    values.add(b.coerceIn(0f, 1f))
                }
            }
        }
        require(size > 0) { "Missing LUT_3D_SIZE header" }
        val expected = size * size * size * 3
        require(values.size == expected) { "Expected $expected RGB floats for size $size, got ${values.size}" }
        ParsedLut3D(title = title, size = size, dataRgb = values.toFloatArray())
    }

    fun parse3dl(content: String, fallbackName: String = "Custom 3DL"): Result<ParsedLut3D> = runCatching {
        val dataLines = content.lineSequence()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .toList()
        require(dataLines.size >= 2) { "3DL file is too short" }
        val header = dataLines.first().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
        val size = header.size.takeIf { it in ALLOWED_SIZES } ?: 0
        val startIdx = if (size > 0) 1 else 0
        val rgb = mutableListOf<Float>()
        var maxVal = 1f
        for (i in startIdx until dataLines.size) {
            val parts = dataLines[i].split(Regex("\\s+"))
            if (parts.size < 3) continue
            val r = parts[0].toFloatOrNull() ?: error("Invalid 3DL value: ${parts[0]}")
            val g = parts[1].toFloatOrNull() ?: error("Invalid 3DL value: ${parts[1]}")
            val b = parts[2].toFloatOrNull() ?: error("Invalid 3DL value: ${parts[2]}")
            maxVal = maxOf(maxVal, r, g, b)
            rgb.add(r)
            rgb.add(g)
            rgb.add(b)
        }
        val inferredSize = if (size > 0) size else kotlin.math.cbrt((rgb.size / 3).toDouble()).toInt()
        require(inferredSize in ALLOWED_SIZES) { "Unsupported 3DL cube size: $inferredSize" }
        require(rgb.size == inferredSize * inferredSize * inferredSize * 3) {
            "3DL entry count mismatch for size $inferredSize"
        }
        val scale = if (maxVal > 1f) (if (maxVal > 1024f) 4095f else 1023f) else 1f
        val normalized = FloatArray(rgb.size) { idx -> (rgb[idx] / scale).coerceIn(0f, 1f) }
        ParsedLut3D(title = fallbackName, size = inferredSize, dataRgb = normalized)
    }

    fun parseByExtension(fileName: String, content: String): Result<ParsedLut3D> =
        if (fileName.endsWith(".3dl", ignoreCase = true)) {
            parse3dl(content, fileName.substringBeforeLast('.'))
        } else {
            parseCube(content, fileName.substringBeforeLast('.'))
        }
}
