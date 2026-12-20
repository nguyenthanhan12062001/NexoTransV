package com.nexo.transvideo.core.media.edit

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.nexo.transvideo.core.common.DefaultDispatcherProvider
import com.nexo.transvideo.core.common.DispatcherProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Fallback video edit engine backed by Media3 Transformer multi-item composition.
 * Handles basic clip trimming/concatenation and optional audio WAV override without requiring
 * `libnexo_edit.so` (used on older APIs, HDR sources, unsupported ABIs, or E0–E1 phases).
 */
class Media3VideoEditEngine(
    private val context: Context,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider(),
) : VideoEditGateway {

    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var activeTransformer: Transformer? = null

    override suspend fun renderAudio(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineAudioResult> = Result.failure(
        VideoEditException(
            EditStatus.UNSUPPORTED,
            "Media3 fallback chỉ hỗ trợ ghép video; render audio timeline chuyên sâu sẽ kích hoạt ở E1.",
        )
    )

    @OptIn(UnstableApi::class)
    override suspend fun renderVideo(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineVideoResult> = withContext(dispatchers.main) {
        cancelled.set(false)
        if (plan.clips.isEmpty()) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.INVALID_PLAN, "EditPlan không có clip video nào.")
            )
        }
        val outPath = plan.video.outputMp4Path
        if (outPath.isBlank()) {
            return@withContext Result.failure(
                VideoEditException(EditStatus.INVALID_PLAN, "Thiếu đường dẫn xuất MP4.")
            )
        }
        val sourceMap = plan.sources.associateBy { it.id }
        val videoItems = try {
            plan.clips.map { clip ->
                val src = sourceMap[clip.sourceId]
                    ?: throw VideoEditException(EditStatus.INVALID_PLAN, "Thiếu nguồn media: ${clip.sourceId}")
                val startMs = (clip.srcStartUs / 1_000L).coerceAtLeast(0L)
                val endMs = (clip.srcEndUs / 1_000L).coerceAtLeast(startMs + 1L)
                val mediaItem = MediaItem.Builder()
                    .setUri(Uri.parse(src.uriString))
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(startMs)
                            .setEndPositionMs(endMs)
                            .build()
                    )
                    .build()
                EditedMediaItem.Builder(mediaItem)
                    .setRemoveAudio(plan.video.audioWavOverridePath != null || clip.muted)
                    .build()
            }
        } catch (t: Throwable) {
            return@withContext Result.failure(t)
        }

        val outFile = File(outPath)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val videoSeq = EditedMediaItemSequence.withVideoFrom(videoItems)
        val audioOverride = plan.video.audioWavOverridePath?.takeIf { it.isNotBlank() }?.let { File(it) }
        val composition = if (audioOverride != null && audioOverride.exists() && audioOverride.length() > 44L) {
            val audioItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(audioOverride))).build()
            val audioSeq = EditedMediaItemSequence.withAudioFrom(listOf(audioItem))
            Composition.Builder(videoSeq, audioSeq).build()
        } else {
            Composition.Builder(videoSeq).build()
        }

        onProgress(0.05f, "Đang xuất video qua Media3 fallback...")
        runCatching {
            suspendCancellableCoroutine<String> { cont ->
                val transformer = Transformer.Builder(context)
                    .addListener(
                        object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                activeTransformer = null
                                onProgress(1f, "Hoàn tất xuất video.")
                                if (cont.isActive) cont.resume(outFile.absolutePath)
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException,
                            ) {
                                activeTransformer = null
                                if (cont.isActive) {
                                    cont.resumeWith(
                                        Result.failure(
                                            VideoEditException(
                                                EditStatus.CODEC_ERROR,
                                                exportException.message ?: "Lỗi Media3 Transformer.",
                                                exportException,
                                            )
                                        )
                                    )
                                }
                            }
                        }
                    )
                    .build()
                activeTransformer = transformer
                cont.invokeOnCancellation {
                    cancelled.set(true)
                    transformer.cancel()
                    activeTransformer = null
                }
                transformer.start(composition, outFile.absolutePath)
            }
        }.map { path ->
            TimelineVideoResult(
                outputMp4Path = path,
                durationMs = plan.expectedDurationUs / 1_000L,
                backendLabel = "media3_fallback",
            )
        }
    }

    override suspend fun mixDub(
        plan: EditPlan,
        outputWavPath: String,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineAudioResult> = Result.failure(
        VideoEditException(EditStatus.UNSUPPORTED, "Media3 fallback chưa hỗ trợ mixDub.")
    )

    override suspend fun extractThumbStrip(
        sourceId: String,
        uriString: String,
        timesUs: LongArray,
        maxWidthPx: Int,
        outDir: String,
    ): Result<ThumbStripResult> = Result.failure(
        VideoEditException(EditStatus.UNSUPPORTED, "Media3 fallback chưa hỗ trợ extractThumbStrip.")
    )

    override fun cancel() {
        cancelled.set(true)
        activeTransformer?.cancel()
        activeTransformer = null
    }
}
