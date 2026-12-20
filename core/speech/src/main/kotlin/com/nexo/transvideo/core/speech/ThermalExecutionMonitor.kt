package com.nexo.transvideo.core.speech

import android.content.Context
import android.os.Build
import android.os.PowerManager

/**
 * Thermal-aware execution policy for sustained multi-sentence TTS runs on mobile SoCs.
 * Matches Android `PowerManager.THERMAL_STATUS_*` integer constants so core policy logic
 * remains pure-JVM testable.
 */
data class ThermalExecutionPolicy(
    val threads: Int,
    val allowSpinning: Boolean,
    val cooldownMs: Long,
    val label: String,
)

object ThermalExecutionMonitor {
    const val STATUS_NONE = 0
    const val STATUS_LIGHT = 1
    const val STATUS_MODERATE = 2
    const val STATUS_SEVERE = 3
    const val STATUS_CRITICAL = 4
    const val STATUS_EMERGENCY = 5
    const val STATUS_SHUTDOWN = 6

    fun currentThermalStatus(context: Context?): Int {
        if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return STATUS_NONE
        }
        return runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.currentThermalStatus ?: STATUS_NONE
        }.getOrDefault(STATUS_NONE)
    }

    fun computeAdaptivePolicy(
        thermalStatus: Int,
        baseThreads: Int,
    ): ThermalExecutionPolicy {
        val safeBase = baseThreads.coerceIn(1, 8)
        return when {
            thermalStatus >= STATUS_CRITICAL -> ThermalExecutionPolicy(
                threads = minOf(safeBase, 2),
                allowSpinning = false,
                cooldownMs = 1_500L,
                label = "Quá nhiệt (${thermalStatus})",
            )
            thermalStatus >= STATUS_SEVERE -> ThermalExecutionPolicy(
                threads = minOf(safeBase, 2),
                allowSpinning = false,
                cooldownMs = 600L,
                label = "Nhiệt cao",
            )
            thermalStatus >= STATUS_MODERATE -> ThermalExecutionPolicy(
                threads = minOf(safeBase, 3),
                allowSpinning = false,
                cooldownMs = 200L,
                label = "Ấm",
            )
            thermalStatus == STATUS_LIGHT -> ThermalExecutionPolicy(
                threads = safeBase,
                allowSpinning = true,
                cooldownMs = 0L,
                label = "Bình thường",
            )
            else -> ThermalExecutionPolicy(
                threads = safeBase,
                allowSpinning = true,
                cooldownMs = 0L,
                label = "Mát",
            )
        }
    }
}
