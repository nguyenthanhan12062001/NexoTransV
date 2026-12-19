package com.nexo.transvideo

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.ExtractedSubtitleFrameCue
import com.nexo.transvideo.core.media.HardcodedSubtitleOcrGateway
import com.nexo.transvideo.core.speech.PaddleOcrHelpers
import com.nexo.transvideo.core.speech.PaddleOcrOnnxEngine
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import kotlinx.coroutines.withContext

/**
 * Extracts hardcoded (burned-in) subtitles from the bottom band of video frames
 * using the offline PaddleOCR PP-OCRv4 ONNX pack.
 */
class PaddleOcrSubtitleGateway(
    private val context: Context,
    private val modelCatalog: ModelCatalogRepository,
    private val dispatchers: DispatcherProvider,
    private val engine: PaddleOcrOnnxEngine = PaddleOcrOnnxEngine(),
) : HardcodedSubtitleOcrGateway {

    override val isAvailable: Boolean
        get() = modelCatalog.modelPacks.value.any {
            it.category == com.nexo.transvideo.core.model.ModelCategory.OCR &&
                it.installState == com.nexo.transvideo.core.model.ModelInstallState.INSTALLED
        }

    override suspend fun extractSubtitleCues(
        videoUriString: String,
        durationMs: Long,
        onProgress: (Float) -> Unit,
    ): Result<List<ExtractedSubtitleFrameCue>> = withContext(dispatchers.io) {
        val models = modelCatalog.resolveOcrModels().getOrElse {
            return@withContext Result.failure(it)
        }
        val safeDurationMs = durationMs.coerceAtLeast(0L)
        if (safeDurationMs <= 0L) {
            return@withContext Result.success(emptyList())
        }

        val sampleIntervalMs = if (safeDurationMs > 180_000L) 1_500L else 1_000L
        val retriever = MediaMetadataRetriever()
        engine.resetCancel()

        runCatching {
            retriever.setDataSource(context, Uri.parse(videoUriString))
            val observations = ArrayList<Triple<Long, String, Float>>()
            var prevSignature: IntArray? = null
            var lastText = ""
            var lastConf = 0f

            var tsMs = 0L
            while (tsMs < safeDurationMs) {
                var fullFrame: Bitmap? = null
                var cropFrame: Bitmap? = null
                try {
                    fullFrame = retriever.getFrameAtTime(
                        tsMs * 1_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    )
                    if (fullFrame != null) {
                        val cropTop = (fullFrame.height * 0.68f).toInt().coerceIn(0, fullFrame.height - 1)
                        val cropH = (fullFrame.height - cropTop).coerceAtLeast(1)
                        val cropW = fullFrame.width.coerceAtLeast(1)
                        cropFrame = Bitmap.createBitmap(fullFrame, 0, cropTop, cropW, cropH)

                        val maxW = 640
                        val scaled = if (cropFrame.width > maxW) {
                            val newH = ((cropFrame.height.toFloat() / cropFrame.width) * maxW).toInt().coerceAtLeast(32)
                            Bitmap.createScaledBitmap(cropFrame, maxW, newH, true).also {
                                cropFrame?.recycle()
                            }
                        } else {
                            cropFrame
                        }
                        cropFrame = scaled

                        val w = scaled.width
                        val h = scaled.height
                        val pixels = IntArray(w * h)
                        scaled.getPixels(pixels, 0, w, 0, 0, w, h)

                        val signature = PaddleOcrHelpers.computeFrameSignature(pixels, w, h)
                        val diff = prevSignature?.let { PaddleOcrHelpers.signatureDiff(it, signature) } ?: 255f
                        if (diff < 6.0f && prevSignature != null) {
                            if (lastText.isNotBlank()) {
                                observations.add(Triple(tsMs, lastText, lastConf))
                            }
                        } else {
                            prevSignature = signature
                            val recognized = engine.recognizeSubtitleBand(
                                models = models,
                                argbPixels = pixels,
                                width = w,
                                height = h,
                                numThreads = 2,
                            ).getOrNull()
                            lastText = recognized?.first.orEmpty()
                            lastConf = recognized?.second ?: 0f
                            if (lastText.isNotBlank()) {
                                observations.add(Triple(tsMs, lastText, lastConf))
                            }
                        }
                    }
                } finally {
                    cropFrame?.recycle()
                    if (fullFrame != null && fullFrame !== cropFrame) {
                        fullFrame.recycle()
                    }
                }

                tsMs += sampleIntervalMs
                onProgress((tsMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0f, 1f))
            }

            PaddleOcrHelpers.mergeFrameObservations(
                observations = observations,
                sampleIntervalMs = sampleIntervalMs,
            ).map { box ->
                ExtractedSubtitleFrameCue(
                    startMs = box.startMs,
                    endMs = box.endMs.coerceAtMost(safeDurationMs),
                    text = box.text,
                    confidence = box.confidence,
                )
            }
        }.also {
            runCatching { retriever.release() }
        }
    }
}
