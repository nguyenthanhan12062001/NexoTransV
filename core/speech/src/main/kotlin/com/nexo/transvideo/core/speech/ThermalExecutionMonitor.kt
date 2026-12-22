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
    val avoidPrimeCore: Boolean = false,
)

/**
 * Prevents repeated ORT session rebuilds when thermal status oscillates near a threshold.
 * Escalations (stricter thread/spinning/core policy) apply immediately; relaxations require
 * [relaxConfirmations] consecutive cooler observations.
 */
class ThermalHysteresisTracker(
    private val relaxConfirmations: Int = 2,
) {
    private var activePolicy: ThermalExecutionPolicy? = null
    private var pendingRelax: ThermalExecutionPolicy? = null
    private var pendingRelaxCount: Int = 0

    fun shouldRebuildEngine(current: ThermalExecutionPolicy, next: ThermalExecutionPolicy): Boolean =
        current.threads != next.threads ||
            current.allowSpinning != next.allowSpinning ||
            current.avoidPrimeCore != next.avoidPrimeCore

    fun update(candidate: ThermalExecutionPolicy): ThermalExecutionPolicy {
        val current = activePolicy
        if (current == null) {
            activePolicy = candidate
            pendingRelax = null
            pendingRelaxCount = 0
            return candidate
        }
        if (!shouldRebuildEngine(current, candidate)) {
            pendingRelax = null
            pendingRelaxCount = 0
            // Keep fresher cooldown/label without triggering a rebuild.
            activePolicy = candidate
            return candidate
        }
        val isStricter = candidate.threads < current.threads ||
            (!candidate.allowSpinning && current.allowSpinning) ||
            (candidate.avoidPrimeCore && !current.avoidPrimeCore)
        if (isStricter) {
            activePolicy = candidate
            pendingRelax = null
            pendingRelaxCount = 0
            return candidate
        }
        val pending = pendingRelax
        if (pending != null && !shouldRebuildEngine(pending, candidate)) {
            pendingRelaxCount++
        } else {
            pendingRelax = candidate
            pendingRelaxCount = 1
        }
        if (pendingRelaxCount >= relaxConfirmations.coerceAtLeast(1)) {
            activePolicy = candidate
            pendingRelax = null
            pendingRelaxCount = 0
            return candidate
        }
        return current.copy(cooldownMs = candidate.cooldownMs, label = candidate.label)
    }

    fun reset() {
        activePolicy = null
        pendingRelax = null
        pendingRelaxCount = 0
    }
}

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
                avoidPrimeCore = true,
            )
            thermalStatus >= STATUS_SEVERE -> ThermalExecutionPolicy(
                threads = minOf(safeBase, 2),
                allowSpinning = false,
                cooldownMs = 600L,
                label = "Nhiệt cao",
                avoidPrimeCore = true,
            )
            thermalStatus >= STATUS_MODERATE -> ThermalExecutionPolicy(
                threads = minOf(safeBase, 3),
                allowSpinning = false,
                cooldownMs = 200L,
                label = "Ấm",
                avoidPrimeCore = true,
            )
            thermalStatus == STATUS_LIGHT -> ThermalExecutionPolicy(
                threads = safeBase,
                allowSpinning = true,
                cooldownMs = 0L,
                label = "Bình thường",
                avoidPrimeCore = false,
            )
            else -> ThermalExecutionPolicy(
                threads = safeBase,
                allowSpinning = true,
                cooldownMs = 0L,
                label = "Mát",
                avoidPrimeCore = false,
            )
        }
    }
}
