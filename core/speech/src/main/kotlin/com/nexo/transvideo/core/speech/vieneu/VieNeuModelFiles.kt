package com.nexo.transvideo.core.speech.vieneu

import java.io.File

/**
 * Resolves optimized or quantized ONNX/ORT model artifacts inside a model directory while
 * preserving seamless fallback to the default FP32 `.onnx` filename.
 *
 * Priority: `<base>.ort` -> `<base>.int8.onnx` -> `<base>.fp16.onnx` -> `<base>.onnx`.
 */
object VieNeuModelFiles {

    private val VARIANT_SUFFIXES = listOf(".ort", ".int8.onnx", ".fp16.onnx", ".onnx")

    fun resolveVariant(
        modelDir: File,
        baseName: String,
        minBytes: Long = 4096L,
    ): File? {
        for (suffix in VARIANT_SUFFIXES) {
            val candidate = File(modelDir, "$baseName$suffix")
            if (candidate.isFile && candidate.length() >= minBytes) {
                return candidate
            }
        }
        return null
    }

    fun isOrtFormat(file: File): Boolean =
        file.name.endsWith(".ort", ignoreCase = true)

    fun isQuantizedVariant(file: File): Boolean {
        val lower = file.name.lowercase()
        return lower.endsWith(".int8.onnx") || lower.endsWith(".fp16.onnx")
    }

    fun variantLabel(file: File): String {
        val lower = file.name.lowercase()
        return when {
            lower.endsWith(".ort") -> "ORT"
            lower.endsWith(".int8.onnx") -> "INT8"
            lower.endsWith(".fp16.onnx") -> "FP16"
            else -> "FP32"
        }
    }
}
