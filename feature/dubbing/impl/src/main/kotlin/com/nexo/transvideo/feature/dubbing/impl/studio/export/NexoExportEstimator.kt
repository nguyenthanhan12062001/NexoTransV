package com.nexo.transvideo.feature.dubbing.impl.studio.export

import android.os.Build
import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.media.edit.EditEngineCapabilities
import com.nexo.transvideo.core.media.edit.ExportCapabilityReport
import com.nexo.transvideo.core.media.edit.NativeEditBridge
import com.nexo.transvideo.core.model.CanvasAspect
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ExportCodec
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.feature.dubbing.impl.repository.EditPlanBuilder
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

internal data class NexoExportMetrics(
    val durationMs: Long,
    val resolutionLabel: String,
    val fpsLabel: String,
    val aspectLabel: String,
    val bitrateMbps: Double,
    val estimatedSizeMb: Double,
    val actualFileSizeMb: Double?,
    val capabilityReport: ExportCapabilityReport,
)

internal object NexoExportEstimator {

    fun computeMetrics(
        project: DubbingProject,
        clips: List<VideoClip>,
        sdkInt: Int = Build.VERSION.SDK_INT,
        nativeAvailable: Boolean = NativeEditBridge.isLoaded(),
    ): NexoExportMetrics {
        val durationMs = TimelineMapper.totalDurationMs(clips, project.durationMs).coerceAtLeast(1_000L)
        val cfg = project.exportConfig
        val sourceHeight = project.height.takeIf { it > 0 } ?: 1080
        val effectiveHeight = if (cfg.maxHeight > 0) cfg.maxHeight else sourceHeight
        val effectiveFps = if (cfg.fps > 0) cfg.fps else 30

        val bitrateKbps = estimateBitrateKbps(
            config = cfg,
            effectiveHeight = effectiveHeight,
            effectiveFps = effectiveFps,
        )
        val estimatedSizeMb = estimateFileSizeMb(
            durationMs = durationMs,
            videoBitrateKbps = bitrateKbps,
        )

        val resolutionLabel = when (cfg.maxHeight) {
            0 -> "${sourceHeight}p"
            1440 -> "2K"
            2160 -> "4K"
            else -> "${cfg.maxHeight}p"
        }
        val fpsLabel = "${effectiveFps}fps"
        val aspectLabel = when (project.canvas.aspect) {
            CanvasAspect.ORIGINAL -> {
                if (project.width > 0 && project.height > 0) {
                    val ratio = project.width.toFloat() / project.height.toFloat()
                    when {
                        ratio > 1.55f -> "16:9"
                        ratio < 0.72f -> "9:16"
                        kotlin.math.abs(ratio - 1f) < 0.1f -> "1:1"
                        else -> "${project.width}×${project.height}"
                    }
                } else {
                    "16:9"
                }
            }
            CanvasAspect.RATIO_16_9 -> "16:9"
            CanvasAspect.RATIO_9_16 -> "9:16"
            CanvasAspect.RATIO_1_1 -> "1:1"
            CanvasAspect.RATIO_4_5 -> "4:5"
        }

        val plan = EditPlanBuilder.build(project = project, outputMp4Path = "")
        val report = EditEngineCapabilities.assess(
            plan = plan,
            sdkInt = sdkInt,
            nativeAvailable = nativeAvailable,
        )

        val actualMb = project.outputVideoPath
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.length() > 0L }
            ?.let { it.length().toDouble() / (1024.0 * 1024.0) }

        return NexoExportMetrics(
            durationMs = durationMs,
            resolutionLabel = resolutionLabel,
            fpsLabel = fpsLabel,
            aspectLabel = aspectLabel,
            bitrateMbps = bitrateKbps / 1000.0,
            estimatedSizeMb = estimatedSizeMb,
            actualFileSizeMb = actualMb,
            capabilityReport = report,
        )
    }

    fun estimateBitrateKbps(
        config: VideoExportConfig,
        effectiveHeight: Int,
        effectiveFps: Int,
    ): Int {
        if (config.videoBitrateKbps > 0) {
            val codecFactor = if (config.codec == ExportCodec.HEVC) 0.70 else 1.0
            return (config.videoBitrateKbps * codecFactor).roundToInt().coerceAtLeast(1_500)
        }
        val base = when {
            effectiveHeight <= 480 -> 3_500
            effectiveHeight <= 720 -> 6_500
            effectiveHeight <= 1080 -> 12_000
            effectiveHeight <= 1440 -> 22_000
            else -> 36_000
        }
        val fpsScale = when {
            effectiveFps >= 55 -> 1.35
            effectiveFps <= 25 -> 0.88
            else -> 1.0
        }
        val codecScale = if (config.codec == ExportCodec.HEVC) 0.65 else 1.0
        return (base * fpsScale * codecScale).roundToInt().coerceAtLeast(1_500)
    }

    fun estimateFileSizeMb(
        durationMs: Long,
        videoBitrateKbps: Int,
        audioBitrateKbps: Int = 192,
    ): Double {
        val seconds = durationMs.coerceAtLeast(1_000L) / 1000.0
        val totalKbps = (videoBitrateKbps + audioBitrateKbps).coerceAtLeast(500)
        return (seconds * totalKbps) / 8.0 / 1024.0
    }

    fun formatDuration(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L)
    }
}
