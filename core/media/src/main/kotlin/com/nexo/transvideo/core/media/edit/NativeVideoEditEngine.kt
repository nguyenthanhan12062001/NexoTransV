package com.nexo.transvideo.core.media.edit

import com.nexo.transvideo.core.common.DefaultDispatcherProvider
import com.nexo.transvideo.core.common.DispatcherProvider
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Worker-side implementation backed by `libnexo_edit.so`.
 * Returns [VideoEditException] with [EditStatus.UNSUPPORTED] when native library is absent or a
 * pipeline stage is not yet enabled on the current ABI/phase.
 */
class NativeVideoEditEngine(
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider(),
    private val fdProvider: ((String) -> Int?)? = null,
    private val audioOverrideMuxer: (suspend (videoOnlyMp4Path: String, wavPath: String, outMp4Path: String, onProgress: (Float) -> Unit) -> Result<String>)? = null,
) : VideoEditGateway {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val nextJobId = AtomicLong(1L)

    /**
     * Serializes an [EditPlan] to JSON; if oversized (> 200 KB), writes to a sibling temp file
     * and returns `@file:<path>` only when callers explicitly opt into file transport.
     * In-process JNI calls pass the JSON string directly without Binder 1 MB limits.
     */
    fun encodePlanForTransport(plan: EditPlan, cacheDir: File? = null): String {
        val encoded = json.encodeToString(EditPlan.serializer(), plan)
        if (cacheDir != null && encoded.toByteArray(Charsets.UTF_8).size > 200_000) {
            runCatching {
                cacheDir.mkdirs()
                val tmp = File(cacheDir, "edit_plan_${System.nanoTime()}.json")
                tmp.writeText(encoded, Charsets.UTF_8)
                return "@file:${tmp.absolutePath}"
            }
        }
        return encoded
    }

    @Volatile
    private var activeJobId: Long = 0L

    override suspend fun renderAudio(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineAudioResult> = withContext(dispatchers.io) {
        if (!NativeEditBridge.isLoaded()) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.UNSUPPORTED, "libnexo_edit.so chưa được nạp.")
            )
        }
        val jobId = nextJobId.getAndIncrement()
        activeJobId = jobId
        try {
            val planJson = json.encodeToString(EditPlan.serializer(), plan)
            val statusCode = NativeEditBridge.nativeRenderAudio(
                jobId = jobId,
                planJson = planJson,
                outWavPath = plan.audio.outputWavPath,
                sink = callbackSink(onProgress),
            )
            val status = EditStatus.fromCode(statusCode)
            if (status != EditStatus.OK) {
                return@withContext Result.failure(
                    VideoEditException(status, NativeEditBridge.nativeLastError().ifBlank { status.name })
                )
            }
            Result.success(
                TimelineAudioResult(
                    outputWavPath = plan.audio.outputWavPath,
                    durationMs = plan.expectedDurationUs / 1_000L,
                    sampleRate = plan.audio.sampleRate,
                    channels = plan.audio.channels,
                    backendLabel = "nexo_edit",
                )
            )
        } catch (t: Throwable) {
            Result.failure(VideoEditException(EditStatus.CODEC_ERROR, t.message ?: "Native renderAudio error", t))
        } finally {
            if (activeJobId == jobId) activeJobId = 0L
        }
    }

    override suspend fun renderVideo(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineVideoResult> = withContext(dispatchers.io) {
        if (!NativeEditBridge.isLoaded()) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.UNSUPPORTED, "libnexo_edit.so chưa được nạp.")
            )
        }
        val jobId = nextJobId.getAndIncrement()
        activeJobId = jobId
        try {
            val overrideWav = plan.video.audioWavOverridePath?.takeIf { it.isNotBlank() }
            val muxer = audioOverrideMuxer
            if (overrideWav != null && muxer != null && File(overrideWav).exists()) {
                val outFile = File(plan.video.outputMp4Path)
                val tempVideoOnly = File(outFile.parentFile ?: outFile.absoluteFile.parentFile, "${outFile.nameWithoutExtension}.gltmp.mp4")
                try {
                    val videoOnlyPlan = plan.copy(
                        video = plan.video.copy(
                            outputMp4Path = tempVideoOnly.absolutePath,
                            audioWavOverridePath = null,
                        )
                    )
                    val planJson = json.encodeToString(EditPlan.serializer(), videoOnlyPlan)
                    val statusCode = NativeEditBridge.nativeRenderVideo(
                        jobId = jobId,
                        planJson = planJson,
                        outMp4Path = tempVideoOnly.absolutePath,
                        sink = callbackSink { f, stage -> onProgress(f * 0.85f, stage) },
                    )
                    val status = EditStatus.fromCode(statusCode)
                    if (status != EditStatus.OK) {
                        return@withContext Result.failure(
                            VideoEditException(status, NativeEditBridge.nativeLastError().ifBlank { status.name })
                        )
                    }
                    onProgress(0.86f, "Đang ghép âm thanh vào video GL...")
                    muxer(
                        tempVideoOnly.absolutePath,
                        overrideWav,
                        plan.video.outputMp4Path,
                    ) { muxFrac ->
                        onProgress(0.86f + muxFrac.coerceIn(0f, 1f) * 0.14f, "Đang đóng gói MP4...")
                    }.getOrElse { err ->
                        return@withContext Result.failure(
                            VideoEditException(EditStatus.CODEC_ERROR, err.message ?: "Mux audio override failed", err)
                        )
                    }
                    return@withContext Result.success(
                        TimelineVideoResult(
                            outputMp4Path = plan.video.outputMp4Path,
                            durationMs = plan.expectedDurationUs / 1_000L,
                            backendLabel = "nexo_edit+mux",
                        )
                    )
                } finally {
                    runCatching { if (tempVideoOnly.exists()) tempVideoOnly.delete() }
                }
            }

            val planJson = json.encodeToString(EditPlan.serializer(), plan)
            val statusCode = NativeEditBridge.nativeRenderVideo(
                jobId = jobId,
                planJson = planJson,
                outMp4Path = plan.video.outputMp4Path,
                sink = callbackSink(onProgress),
            )
            val status = EditStatus.fromCode(statusCode)
            if (status != EditStatus.OK) {
                return@withContext Result.failure(
                    VideoEditException(status, NativeEditBridge.nativeLastError().ifBlank { status.name })
                )
            }
            Result.success(
                TimelineVideoResult(
                    outputMp4Path = plan.video.outputMp4Path,
                    durationMs = plan.expectedDurationUs / 1_000L,
                    backendLabel = "nexo_edit",
                )
            )
        } catch (t: Throwable) {
            Result.failure(VideoEditException(EditStatus.CODEC_ERROR, t.message ?: "Native renderVideo error", t))
        } finally {
            if (activeJobId == jobId) activeJobId = 0L
        }
    }

    override suspend fun mixDub(
        plan: EditPlan,
        outputWavPath: String,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineAudioResult> = withContext(dispatchers.io) {
        if (!NativeEditBridge.isLoaded()) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.UNSUPPORTED, "libnexo_edit.so chưa được nạp.")
            )
        }
        val jobId = nextJobId.getAndIncrement()
        activeJobId = jobId
        try {
            val planJson = json.encodeToString(EditPlan.serializer(), plan)
            val statusCode = NativeEditBridge.nativeMixDub(
                jobId = jobId,
                planJson = planJson,
                outWavPath = outputWavPath,
                sink = callbackSink(onProgress),
            )
            val status = EditStatus.fromCode(statusCode)
            if (status != EditStatus.OK) {
                return@withContext Result.failure(
                    VideoEditException(status, NativeEditBridge.nativeLastError().ifBlank { status.name })
                )
            }
            Result.success(
                TimelineAudioResult(
                    outputWavPath = outputWavPath,
                    durationMs = plan.expectedDurationUs / 1_000L,
                    sampleRate = plan.audio.sampleRate,
                    channels = plan.audio.channels,
                    backendLabel = "nexo_edit",
                )
            )
        } catch (t: Throwable) {
            Result.failure(VideoEditException(EditStatus.CODEC_ERROR, t.message ?: "Native mixDub error", t))
        } finally {
            if (activeJobId == jobId) activeJobId = 0L
        }
    }

    override suspend fun extractThumbStrip(
        sourceId: String,
        uriString: String,
        timesUs: LongArray,
        maxWidthPx: Int,
        outDir: String,
    ): Result<ThumbStripResult> = withContext(dispatchers.io) {
        if (!NativeEditBridge.isLoaded()) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.UNSUPPORTED, "libnexo_edit.so chưa được nạp.")
            )
        }
        val fd = fdProvider?.invoke(uriString) ?: -1
        if (fd < 0) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.IO_ERROR, "Không mở được file descriptor cho nguồn $sourceId.")
            )
        }
        val jobId = nextJobId.getAndIncrement()
        activeJobId = jobId
        try {
            val statusCode = NativeEditBridge.nativeExtractThumbStrip(
                jobId = jobId,
                sourceId = sourceId,
                fd = fd,
                timesUs = timesUs,
                maxWidthPx = maxWidthPx,
                outDir = outDir,
                sink = null,
            )
            val status = EditStatus.fromCode(statusCode)
            if (status != EditStatus.OK) {
                return@withContext Result.failure(
                    VideoEditException(status, NativeEditBridge.nativeLastError().ifBlank { status.name })
                )
            }
            val framePaths = timesUs.indices
                .map { i -> File(outDir, "${sourceId}_${i}.bmp") }
                .filter { it.exists() }
                .map { it.absolutePath }
            Result.success(ThumbStripResult(outputDir = outDir, framePaths = framePaths))
        } catch (t: Throwable) {
            Result.failure(VideoEditException(EditStatus.CODEC_ERROR, t.message ?: "Native thumbStrip error", t))
        } finally {
            if (activeJobId == jobId) activeJobId = 0L
        }
    }

    override fun cancel() {
        val id = activeJobId
        if (id > 0L && NativeEditBridge.isLoaded()) {
            runCatching { NativeEditBridge.nativeCancel(id) }
        }
    }

    private fun callbackSink(onProgress: (Float, String) -> Unit): NativeEditSink =
        object : NativeEditSink {
            override fun onProgress(fraction: Float, stage: String) {
                onProgress(fraction, stage)
            }

            override fun isCancelled(): Boolean = activeJobId == 0L
        }
}
