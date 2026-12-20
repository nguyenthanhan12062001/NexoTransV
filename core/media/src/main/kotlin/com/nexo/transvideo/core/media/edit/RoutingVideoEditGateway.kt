package com.nexo.transvideo.core.media.edit

import android.os.Build

/**
 * Pure routing decision helper + gateway implementing the native-first, Media3-fallback table.
 */
class RoutingVideoEditGateway(
    private val native: VideoEditGateway,
    private val fallback: VideoEditGateway,
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
    private val nativeAvailableProvider: () -> Boolean = { NativeEditBridge.isLoaded() },
) : VideoEditGateway {

    override suspend fun renderAudio(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineAudioResult> {
        val route = chooseRoute(plan, sdkIntProvider(), nativeAvailableProvider())
        if (route == EditRouteDecision.MEDIA3_FALLBACK) {
            return fallback.renderAudio(plan, onProgress)
        }
        val nativeResult = native.renderAudio(plan, onProgress)
        val status = (nativeResult.exceptionOrNull() as? VideoEditException)?.status
        return if (shouldFallback(status)) {
            fallback.renderAudio(plan, onProgress)
        } else {
            nativeResult
        }
    }

    override suspend fun renderVideo(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineVideoResult> {
        val primary = executeRenderVideo(plan, onProgress)
        if (primary.isSuccess) return primary

        val status = (primary.exceptionOrNull() as? VideoEditException)?.status
        val wantsHevc = plan.video.codec.equals("HEVC", ignoreCase = true)
        if (wantsHevc && shouldFallback(status)) {
            onProgress(0.05f, "Encoder HEVC lỗi — đang tự quay về H.264...")
            val h264Plan = plan.copy(
                video = plan.video.copy(
                    codec = "H264",
                    codecName = "",
                )
            )
            return executeRenderVideo(h264Plan, onProgress).map { res ->
                res.copy(backendLabel = "${res.backendLabel}+hevc_fallback_h264")
            }
        }
        return primary
    }

    private suspend fun executeRenderVideo(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineVideoResult> {
        val route = chooseRoute(plan, sdkIntProvider(), nativeAvailableProvider())
        if (route == EditRouteDecision.MEDIA3_FALLBACK) {
            return fallback.renderVideo(plan, onProgress)
        }
        val nativeResult = native.renderVideo(plan, onProgress)
        val status = (nativeResult.exceptionOrNull() as? VideoEditException)?.status
        return if (shouldFallback(status)) {
            fallback.renderVideo(plan, onProgress)
        } else {
            nativeResult
        }
    }

    override suspend fun mixDub(
        plan: EditPlan,
        outputWavPath: String,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineAudioResult> {
        val route = chooseRoute(plan, sdkIntProvider(), nativeAvailableProvider())
        if (route == EditRouteDecision.MEDIA3_FALLBACK) {
            return fallback.mixDub(plan, outputWavPath, onProgress)
        }
        val nativeResult = native.mixDub(plan, outputWavPath, onProgress)
        val status = (nativeResult.exceptionOrNull() as? VideoEditException)?.status
        return if (shouldFallback(status)) {
            fallback.mixDub(plan, outputWavPath, onProgress)
        } else {
            nativeResult
        }
    }

    override suspend fun extractThumbStrip(
        sourceId: String,
        uriString: String,
        timesUs: LongArray,
        maxWidthPx: Int,
        outDir: String,
    ): Result<ThumbStripResult> {
        if (!nativeAvailableProvider() || sdkIntProvider() < MIN_NATIVE_SDK_INT) {
            return fallback.extractThumbStrip(sourceId, uriString, timesUs, maxWidthPx, outDir)
        }
        val nativeResult = native.extractThumbStrip(sourceId, uriString, timesUs, maxWidthPx, outDir)
        val status = (nativeResult.exceptionOrNull() as? VideoEditException)?.status
        return if (shouldFallback(status)) {
            fallback.extractThumbStrip(sourceId, uriString, timesUs, maxWidthPx, outDir)
        } else {
            nativeResult
        }
    }

    override fun cancel() {
        native.cancel()
        fallback.cancel()
    }

    companion object {
        const val MIN_NATIVE_SDK_INT = 26

        fun chooseRoute(
            plan: EditPlan,
            sdkInt: Int,
            nativeAvailable: Boolean,
        ): EditRouteDecision {
            if (!nativeAvailable) return EditRouteDecision.MEDIA3_FALLBACK
            if (sdkInt < MIN_NATIVE_SDK_INT) return EditRouteDecision.MEDIA3_FALLBACK
            if (plan.hasHdrSource()) return EditRouteDecision.MEDIA3_FALLBACK
            return EditRouteDecision.NATIVE
        }

        fun shouldFallback(status: EditStatus?): Boolean =
            status == EditStatus.UNSUPPORTED || status == EditStatus.CODEC_ERROR
    }
}
