package com.nexo.transvideo.core.media.edit

/**
 * Thin JNI bridge for `libnexo_edit.so`.
 * Native library is optional (built only when `-PnexoEnableNativeBuild=true`).
 */
object NativeEditBridge {
    @Volatile
    private var loadAttempted = false

    @Volatile
    private var loaded = false

    fun isLoaded(): Boolean {
        if (!loadAttempted) {
            synchronized(this) {
                if (!loadAttempted) {
                    loadAttempted = true
                    loaded = try {
                        System.loadLibrary("nexo_edit")
                        true
                    } catch (_: UnsatisfiedLinkError) {
                        false
                    } catch (_: SecurityException) {
                        false
                    }
                }
            }
        }
        return loaded
    }

    external fun nativeCapabilitiesJson(): String
    external fun nativeLastError(): String
    external fun nativeCancel(jobId: Long)
    external fun nativeValidatePlan(planJson: String): Int
    external fun nativeRenderAudio(
        jobId: Long,
        planJson: String,
        outWavPath: String,
        sink: NativeEditSink?,
    ): Int

    external fun nativeRenderVideo(
        jobId: Long,
        planJson: String,
        outMp4Path: String,
        sink: NativeEditSink?,
    ): Int

    external fun nativeMixDub(
        jobId: Long,
        planJson: String,
        outWavPath: String,
        sink: NativeEditSink?,
    ): Int

    external fun nativeProbeMedia(fd: Int): String?
    external fun nativeScanSyncSamples(fd: Int): LongArray?
    external fun nativeExtractThumbStrip(
        jobId: Long,
        sourceId: String,
        fd: Int,
        timesUs: LongArray,
        maxWidthPx: Int,
        outDir: String,
        sink: NativeEditSink?,
    ): Int

    // Optional preview compositor running on a dedicated GL thread (wrapped with fallback in UI).
    external fun nativeCompositorCreate(): Long
    external fun nativeCompositorAttachOutput(handle: Long, surface: android.view.Surface, width: Int, height: Int): Int
    external fun nativeCompositorSetStateJson(handle: Long, stateJson: String): Int
    external fun nativeCompositorRelease(handle: Long)
}
