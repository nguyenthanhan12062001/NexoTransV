package com.nexo.transvideo.core.speech.vieneu

import android.content.Context
import android.system.Os
import android.util.Log
import java.io.File

/**
 * Runtime detection, FastRPC `ADSP_LIBRARY_PATH` setup, and provider-option builder for the
 * Qualcomm QNN Execution Provider (`onnxruntime-android-qnn:1.22.0`) targeting Snapdragon 778G
 * (Hexagon 770 / HTP v68 and Adreno 642L GPU).
 */
object QnnRuntimeHelper {
    private const val TAG = "QnnRuntimeHelper"
    const val HTP_BACKEND_LIB = "libQnnHtp.so"
    const val GPU_BACKEND_LIB = "libQnnGpu.so"
    const val SYSTEM_LIB = "libQnnSystem.so"
    const val DEFAULT_HTP_PERFORMANCE_MODE = "sustained_high_performance"
    const val BURST_HTP_PERFORMANCE_MODE = "burst"

    data class QnnAvailability(
        val backendPath: String,
        val backendLabel: String,
        val isHtp: Boolean,
        val nativeLibDir: String,
    )

    @Volatile
    private var adspConfiguredForDir: String? = null

    /**
     * Checks `nativeLibraryDir` for Qualcomm QNN backend libraries (`libQnnHtp.so` +
     * `libQnnSystem.so` first, then `libQnnGpu.so`) and returns `null` when unavailable.
     */
    fun detectBackend(context: Context?): QnnAvailability? {
        if (context == null) return null
        val nativeLibDir = runCatching { context.applicationInfo?.nativeLibraryDir }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return detectBackendInDir(File(nativeLibDir))
    }

    /**
     * Pure directory probe so unit tests can verify HTP vs GPU vs absent fallback deterministically.
     */
    fun detectBackendInDir(nativeLibDir: File): QnnAvailability? {
        if (!nativeLibDir.isDirectory) return null
        val htpLib = File(nativeLibDir, HTP_BACKEND_LIB)
        val systemLib = File(nativeLibDir, SYSTEM_LIB)
        if (htpLib.isFile && systemLib.isFile) {
            return QnnAvailability(
                backendPath = htpLib.absolutePath,
                backendLabel = "QNN-HTP",
                isHtp = true,
                nativeLibDir = nativeLibDir.absolutePath,
            )
        }
        val gpuLib = File(nativeLibDir, GPU_BACKEND_LIB)
        if (gpuLib.isFile) {
            return QnnAvailability(
                backendPath = gpuLib.absolutePath,
                backendLabel = "QNN-GPU",
                isHtp = false,
                nativeLibDir = nativeLibDir.absolutePath,
            )
        }
        return null
    }

    /**
     * Points `ADSP_LIBRARY_PATH` at [nativeLibDir] so Hexagon FastRPC can locate stub/skel `.so`
     * files extracted on disk (`useLegacyPackaging = true`). No-op if already configured.
     */
    fun ensureAdspLibraryPath(nativeLibDir: String) {
        if (nativeLibDir.isBlank() || adspConfiguredForDir == nativeLibDir) return
        synchronized(this) {
            if (adspConfiguredForDir == nativeLibDir) return
            runCatching {
                val existing = Os.getenv("ADSP_LIBRARY_PATH").orEmpty()
                val newValue = buildAdspLibraryPath(nativeLibDir, existing)
                Os.setenv("ADSP_LIBRARY_PATH", newValue, true)
                adspConfiguredForDir = nativeLibDir
            }.onFailure { err ->
                Log.w(TAG, "Failed to set ADSP_LIBRARY_PATH: ${err.message}")
            }
        }
    }

    fun buildAdspLibraryPath(nativeLibDir: String, existing: String = ""): String {
        val parts = linkedSetOf<String>()
        if (nativeLibDir.isNotBlank()) parts.add(nativeLibDir.trim())
        if (existing.isNotBlank()) {
            existing.split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { parts.add(it) }
        }
        parts.add("/system/lib/rfsa/adsp")
        parts.add("/system/vendor/lib/rfsa/adsp")
        parts.add("/dsp")
        return parts.joinToString(";")
    }

    fun buildProviderOptions(
        backendPath: String,
        isHtp: Boolean = backendPath.contains("Htp", ignoreCase = true),
        performanceMode: String = DEFAULT_HTP_PERFORMANCE_MODE,
        enableFp16: Boolean = true,
    ): Map<String, String> = linkedMapOf<String, String>().apply {
        put("backend_path", backendPath)
        if (isHtp) {
            put("htp_performance_mode", performanceMode)
            if (enableFp16) {
                put("enable_htp_fp16_precision", "1")
            }
        }
    }
}
