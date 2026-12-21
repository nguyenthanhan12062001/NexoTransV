package com.nexo.transvideo.core.media.edit

import kotlin.math.abs

enum class EditEngineKind {
    NATIVE,
    MEDIA3_FALLBACK,
}

enum class CapabilityWarningCode {
    MEDIA3_FALLBACK_NO_TRANSITIONS,
    MEDIA3_FALLBACK_NO_REVERSE,
    MEDIA3_FALLBACK_NO_LUT_3D,
    MEDIA3_FALLBACK_NO_MOV_CONTAINER,
    UNSUPPORTED_ADJUSTMENT_LAYER,
    UNSUPPORTED_PIP_VIDEO_LAYER,
    UNSUPPORTED_OPTICAL_FLOW_SLOWMO,
    SHADER_COLOR_WHEEL_DEGRADED,
}

data class CapabilityWarning(
    val code: CapabilityWarningCode,
    val detail: String,
)

data class ExportCapabilityReport(
    val engine: EditEngineKind,
    val supportsNativeTransitions: Boolean,
    val supportsReverse: Boolean,
    val supportsCubeLut3d: Boolean,
    val supportsMovContainer: Boolean,
    val supportsMixDub: Boolean,
    val supportsThumbStrip: Boolean,
    val supportsAdjustmentLayer: Boolean,
    val supportsPipVideoLayer: Boolean,
    val supportsOpticalFlowSlowMo: Boolean,
    val warnings: List<CapabilityWarning>,
) {
    val hasWarnings: Boolean get() = warnings.isNotEmpty()
}

/**
 * Pure JVM capability assessor declaring what the active export engine actually supports
 * for a given [EditPlan] (M06). Used to show a transparent pre-export warning when the
 * selected route degrades or skips features present in the project.
 */
object EditEngineCapabilities {

    fun assess(
        plan: EditPlan,
        sdkInt: Int,
        nativeAvailable: Boolean,
    ): ExportCapabilityReport {
        val route = RoutingVideoEditGateway.chooseRoute(plan, sdkInt, nativeAvailable)
        val engine = if (route == EditRouteDecision.NATIVE) {
            EditEngineKind.NATIVE
        } else {
            EditEngineKind.MEDIA3_FALLBACK
        }
        val isNative = engine == EditEngineKind.NATIVE
        val warnings = mutableListOf<CapabilityWarning>()

        if (!isNative) {
            val hasVisualTransition = plan.clips.any {
                !it.transitionIn.kind.equals("NONE", ignoreCase = true) && it.transitionIn.durationUs > 0L
            }
            if (hasVisualTransition) {
                warnings += CapabilityWarning(
                    code = CapabilityWarningCode.MEDIA3_FALLBACK_NO_TRANSITIONS,
                    detail = "Chuyển cảnh hình ảnh sẽ bị bỏ qua trên chế độ dự phòng Media3 (vẫn giữ chuyển âm mượt).",
                )
            }

            if (plan.clips.any { it.reversed }) {
                warnings += CapabilityWarning(
                    code = CapabilityWarningCode.MEDIA3_FALLBACK_NO_REVERSE,
                    detail = "Phát ngược (Reverse) không được hỗ trợ trên chế độ dự phòng Media3.",
                )
            }

            if (plan.clips.any { !it.adjustments?.lutPath.isNullOrBlank() }) {
                warnings += CapabilityWarning(
                    code = CapabilityWarningCode.MEDIA3_FALLBACK_NO_LUT_3D,
                    detail = "Tệp màu 3D LUT (.cube) chỉ được áp dụng đầy đủ bởi bộ xuất Native GLES.",
                )
            }

            if (plan.video.container.equals("MOV", ignoreCase = true)) {
                warnings += CapabilityWarning(
                    code = CapabilityWarningCode.MEDIA3_FALLBACK_NO_MOV_CONTAINER,
                    detail = "Chế độ dự phòng Media3 sẽ xuất định dạng MP4 thay vì MOV.",
                )
            }

            if (plan.overlays.any { it.kind.equals("ADJUSTMENT", ignoreCase = true) }) {
                warnings += CapabilityWarning(
                    code = CapabilityWarningCode.UNSUPPORTED_ADJUSTMENT_LAYER,
                    detail = "Lớp điều chỉnh (Adjustment Layer) chỉ được render trên bộ xuất Native GLES.",
                )
            }

            if (plan.overlays.any { it.kind.equals("PIP_VIDEO", ignoreCase = true) }) {
                warnings += CapabilityWarning(
                    code = CapabilityWarningCode.UNSUPPORTED_PIP_VIDEO_LAYER,
                    detail = "Lớp video phủ (PIP) chỉ được render đầy đủ trên bộ xuất Native GLES.",
                )
            }
        }

        if (plan.clips.any { it.smoothSlowMo || it.speedCurve?.smoothSlowMo == true }) {
            warnings += CapabilityWarning(
                code = CapabilityWarningCode.UNSUPPORTED_OPTICAL_FLOW_SLOWMO,
                detail = "Nội suy khung hình quang học (Slow-mo mượt) chưa được hỗ trợ; tốc độ vẫn dùng nội suy đường cong thông thường.",
            )
        }

        val usesWheelsOrCurves = plan.clips.any { clip ->
            val adj = clip.adjustments ?: return@any false
            val hasWheels = !isWheelIdentity(adj.wheels.shadows) ||
                !isWheelIdentity(adj.wheels.midtones) ||
                !isWheelIdentity(adj.wheels.highlights)
            hasWheels || !ToneCurveLut.isIdentity(adj.curves)
        }
        // Only warn if Media3 fallback runs without dynamic shader (e.g., older branch); currently
        // Media3EffectFactory.planUsesDynamicShader enables DynamicStudioGlEffect for wheels/curves.
        if (!isNative && usesWheelsOrCurves && !planUsesWheelsOrCurvesInShader(plan)) {
            warnings += CapabilityWarning(
                code = CapabilityWarningCode.SHADER_COLOR_WHEEL_DEGRADED,
                detail = "Bánh xe màu và đường cong sáng sẽ bị suy giảm trên chế độ dự phòng Media3.",
            )
        }

        return ExportCapabilityReport(
            engine = engine,
            supportsNativeTransitions = isNative,
            supportsReverse = isNative,
            supportsCubeLut3d = isNative,
            supportsMovContainer = isNative,
            supportsMixDub = isNative,
            supportsThumbStrip = isNative,
            supportsAdjustmentLayer = isNative,
            supportsPipVideoLayer = isNative,
            supportsOpticalFlowSlowMo = false,
            warnings = warnings,
        )
    }

    private fun isWheelIdentity(w: EditPlanColorWheel): Boolean =
        abs(w.r) <= 1e-4f && abs(w.g) <= 1e-4f && abs(w.b) <= 1e-4f && abs(w.luminance) <= 1e-4f

    private fun planUsesWheelsOrCurvesInShader(plan: EditPlan): Boolean =
        plan.clips.any { clip ->
            val adj = clip.adjustments ?: return@any false
            !isWheelIdentity(adj.wheels.shadows) ||
                !isWheelIdentity(adj.wheels.midtones) ||
                !isWheelIdentity(adj.wheels.highlights) ||
                !ToneCurveLut.isIdentity(adj.curves)
        }
}
