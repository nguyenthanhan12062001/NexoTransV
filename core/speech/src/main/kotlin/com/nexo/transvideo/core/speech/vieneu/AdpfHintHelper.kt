package com.nexo.transvideo.core.speech.vieneu

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.os.SystemClock

/**
 * Safe wrapper around Android 12+ (API 31) ADPF [PerformanceHintManager].
 * Falls back to a no-op when the OS version is < 31, no [Context] is attached, or the device
 * PowerHAL does not expose hint sessions.
 */
class AdpfHintSession private constructor(
    private val delegate: Any?,
) : AutoCloseable {

    fun reportWorkDurationNanos(actualDurationNanos: Long) {
        if (actualDurationNanos <= 0L) return
        val d = delegate
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d is PerformanceHintManager.Session) {
            runCatching { d.reportActualWorkDuration(actualDurationNanos) }
        }
    }

    fun updateTargetWorkDurationNanos(targetDurationNanos: Long) {
        if (targetDurationNanos <= 0L) return
        val d = delegate
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d is PerformanceHintManager.Session) {
            runCatching { d.updateTargetWorkDuration(targetDurationNanos) }
        }
    }

    override fun close() {
        val d = delegate
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d is PerformanceHintManager.Session) {
            runCatching { d.close() }
        }
    }

    companion object {
        val NOOP = AdpfHintSession(null)

        fun create(
            context: Context?,
            threadIds: IntArray,
            targetWorkDurationNanos: Long,
        ): AdpfHintSession {
            if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S || threadIds.isEmpty()) {
                return NOOP
            }
            val session = runCatching {
                val mgr = context.getSystemService(PerformanceHintManager::class.java) ?: return@runCatching null
                mgr.createHintSession(threadIds, targetWorkDurationNanos.coerceAtLeast(1_000_000L))
            }.getOrNull()
            return if (session != null) AdpfHintSession(session) else NOOP
        }

        fun monotonicNanos(): Long =
            runCatching { SystemClock.elapsedRealtimeNanos() }.getOrElse { System.nanoTime() }

        inline fun <T> withThreadPriority(priority: Int, block: () -> T): T {
            val prev = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
            if (prev != null) {
                runCatching { Process.setThreadPriority(priority) }
            }
            return try {
                block()
            } finally {
                if (prev != null) {
                    runCatching { Process.setThreadPriority(prev) }
                }
            }
        }
    }
}
