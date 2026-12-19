package com.nexo.transvideo.core.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class OcrFrameBox(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val confidence: Float,
)

data class OcrTextLineRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/**
 * Pure-Kotlin PaddleOCR PP-OCRv4 (DBNet det + CRNN CTC rec) helper & ONNX Runtime engine.
 * Works fully offline without Google Play Services.
 */
class PaddleOcrOnnxEngine {

    private val cancelled = AtomicBoolean(false)
    private val lock = Any()

    private var env: OrtEnvironment? = null
    private var detSession: OrtSession? = null
    private var recSession: OrtSession? = null
    private var cachedDetPath: String? = null
    private var cachedRecPath: String? = null
    private var cachedKeysPath: String? = null
    private var cachedKeys: List<String> = emptyList()

    fun cancel() {
        cancelled.set(true)
    }

    fun resetCancel() {
        cancelled.set(false)
    }

    fun release() = synchronized(lock) {
        runCatching { detSession?.close() }
        runCatching { recSession?.close() }
        detSession = null
        recSession = null
        cachedDetPath = null
        cachedRecPath = null
        cachedKeysPath = null
        cachedKeys = emptyList()
    }

    /**
     * Recognizes text lines in an ARGB pixel buffer cropped to the bottom subtitle band.
     */
    fun recognizeSubtitleBand(
        models: OcrModelPaths,
        argbPixels: IntArray,
        width: Int,
        height: Int,
        numThreads: Int = 2,
    ): Result<Pair<String, Float>> = synchronized(lock) {
        runCatching {
            if (cancelled.get()) error("Đã hủy nhận dạng OCR.")
            require(width > 0 && height > 0 && argbPixels.size >= width * height) {
                "Dữ liệu ảnh OCR không hợp lệ."
            }
            ensureSessionsLocked(models, numThreads)
            val det = detSession ?: error("Không thể khởi tạo phiên DBNet OCR.")
            val rec = recSession ?: error("Không thể khởi tạo phiên CRNN OCR.")
            val keys = cachedKeys
            val ortEnv = env ?: error("ORT Environment chưa sẵn sàng.")

            // 1. Run DBNet text detection on resized CHW float tensor (multiples of 32).
            val (detW, detH) = PaddleOcrHelpers.computeDetResize(width, height, maxSide = 640)
            val detInput = PaddleOcrHelpers.argbToDetTensor(argbPixels, width, height, detW, detH)
            val boxes = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(detInput),
                longArrayOf(1, 3, detH.toLong(), detW.toLong()),
            ).use { tensor ->
                val inputName = det.inputNames.first()
                det.run(mapOf(inputName to tensor)).use { result ->
                    val raw = result[0].value
                    val probMap = PaddleOcrHelpers.flattenDetProbMap(raw, detH, detW)
                    PaddleOcrHelpers.extractTextLineRects(
                        probMap = probMap,
                        mapW = detW,
                        mapH = detH,
                        origW = width,
                        origH = height,
                    )
                }
            }

            if (boxes.isEmpty()) return@runCatching "" to 0f

            // 2. Sort top-to-bottom, left-to-right and recognize each detected subtitle line.
            val sortedBoxes = boxes.sortedWith(compareBy({ it.top / 16 }, { it.left }))
            val lineTexts = ArrayList<String>(sortedBoxes.size)
            var confSum = 0f
            var confCount = 0

            for (box in sortedBoxes) {
                if (cancelled.get()) error("Đã hủy nhận dạng OCR.")
                val boxW = (box.right - box.left).coerceAtLeast(1)
                val boxH = (box.bottom - box.top).coerceAtLeast(1)
                val recH = 48
                val recW = ((boxW.toFloat() / boxH.toFloat()) * recH)
                    .toInt()
                    .coerceIn(48, 640)
                val recInput = PaddleOcrHelpers.cropArgbToRecTensor(
                    argbPixels = argbPixels,
                    srcW = width,
                    srcH = height,
                    rect = box,
                    dstW = recW,
                    dstH = recH,
                )
                OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(recInput),
                    longArrayOf(1, 3, recH.toLong(), recW.toLong()),
                ).use { tensor ->
                    val inputName = rec.inputNames.first()
                    rec.run(mapOf(inputName to tensor)).use { result ->
                        val (text, conf) = PaddleOcrHelpers.decodeCtcFromOutput(result[0].value, keys)
                        if (text.isNotBlank() && conf >= 0.45f) {
                            lineTexts.add(text.trim())
                            confSum += conf
                            confCount++
                        }
                    }
                }
            }

            if (lineTexts.isEmpty() || confCount == 0) {
                "" to 0f
            } else {
                lineTexts.joinToString(" ") to (confSum / confCount.toFloat())
            }
        }
    }

    private fun ensureSessionsLocked(models: OcrModelPaths, numThreads: Int) {
        val detFile = File(models.detModelPath)
        val recFile = File(models.recModelPath)
        val keysFile = File(models.keysPath)
        require(detFile.isFile && recFile.isFile && keysFile.isFile) {
            "Thiếu file model PaddleOCR v4 (det/rec/keys)."
        }
        val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
        if (cachedDetPath != detFile.absolutePath || detSession == null) {
            runCatching { detSession?.close() }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads.coerceIn(1, 4))
            }
            detSession = ortEnv.createSession(detFile.absolutePath, opts)
            cachedDetPath = detFile.absolutePath
        }
        if (cachedRecPath != recFile.absolutePath || recSession == null) {
            runCatching { recSession?.close() }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads.coerceIn(1, 4))
            }
            recSession = ortEnv.createSession(recFile.absolutePath, opts)
            cachedRecPath = recFile.absolutePath
        }
        if (cachedKeysPath != keysFile.absolutePath || cachedKeys.isEmpty()) {
            cachedKeys = PaddleOcrHelpers.loadKeys(keysFile.readText(Charsets.UTF_8))
            cachedKeysPath = keysFile.absolutePath
        }
    }
}

/**
 * Pure JVM helper algorithms for PaddleOCR v4 (unit-testable without Android runtime).
 */
object PaddleOcrHelpers {

    private val DET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val DET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /**
     * Loads `ppocr_keys_v1.txt` where index 0 is CTC blank, 1..N are dictionary chars,
     * and the final fallback slot is space `" "`.
     */
    fun loadKeys(rawText: String): List<String> {
        val lines = rawText.lineSequence()
            .map { it.trimEnd('\r') }
            .filter { it.isNotEmpty() }
            .toList()
        return buildList(lines.size + 2) {
            add("") // index 0 = CTC blank
            addAll(lines)
            add(" ") // PaddleOCR trailing space token
        }
    }

    /**
     * Greedy CTC decoding over logits/probabilities `[T][C]`.
     */
    fun decodeCtcMatrix(timeSteps: Array<FloatArray>, keys: List<String>): Pair<String, Float> {
        if (timeSteps.isEmpty() || keys.isEmpty()) return "" to 0f
        val sb = StringBuilder()
        var prevIdx = 0
        var confSum = 0f
        var charCount = 0

        for (probs in timeSteps) {
            if (probs.isEmpty()) continue
            var bestIdx = 0
            var bestVal = probs[0]
            for (c in 1 until probs.size) {
                if (probs[c] > bestVal) {
                    bestVal = probs[c]
                    bestIdx = c
                }
            }
            if (bestIdx != 0 && bestIdx != prevIdx && bestIdx < keys.size) {
                sb.append(keys[bestIdx])
                confSum += bestVal.coerceIn(0f, 1f)
                charCount++
            }
            prevIdx = bestIdx
        }

        val text = sb.toString().trim()
        val avgConf = if (charCount > 0) confSum / charCount.toFloat() else 0f
        return text to avgConf
    }

    @Suppress("UNCHECKED_CAST")
    fun decodeCtcFromOutput(value: Any?, keys: List<String>): Pair<String, Float> {
        val batch = value as? Array<*> ?: return "" to 0f
        val matrix = batch.firstOrNull() as? Array<FloatArray> ?: return "" to 0f
        return decodeCtcMatrix(matrix, keys)
    }

    fun computeDetResize(srcW: Int, srcH: Int, maxSide: Int = 640): Pair<Int, Int> {
        val scale = if (max(srcW, srcH) > maxSide) {
            maxSide.toFloat() / max(srcW, srcH).toFloat()
        } else {
            1f
        }
        val rawW = (srcW * scale).toInt().coerceAtLeast(32)
        val rawH = (srcH * scale).toInt().coerceAtLeast(32)
        val alignedW = ((rawW + 15) / 32 * 32).coerceAtLeast(32)
        val alignedH = ((rawH + 15) / 32 * 32).coerceAtLeast(32)
        return alignedW to alignedH
    }

    /**
     * Converts ARGB pixels into normalized CHW float tensor (BGR order matching PaddleOCR).
     */
    fun argbToDetTensor(
        argbPixels: IntArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
    ): FloatArray {
        val plane = dstW * dstH
        val out = FloatArray(3 * plane)
        for (y in 0 until dstH) {
            val sy = ((y.toLong() * srcH) / dstH).toInt().coerceIn(0, srcH - 1)
            for (x in 0 until dstW) {
                val sx = ((x.toLong() * srcW) / dstW).toInt().coerceIn(0, srcW - 1)
                val px = argbPixels[sy * srcW + sx]
                val r = ((px shr 16) and 0xFF) / 255f
                val g = ((px shr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                val idx = y * dstW + x
                out[idx] = (b - DET_MEAN[0]) / DET_STD[0]
                out[plane + idx] = (g - DET_MEAN[1]) / DET_STD[1]
                out[2 * plane + idx] = (r - DET_MEAN[2]) / DET_STD[2]
            }
        }
        return out
    }

    /**
     * Crops a line rectangle from ARGB pixels into normalized CHW tensor `[-1, 1]` for CRNN.
     */
    fun cropArgbToRecTensor(
        argbPixels: IntArray,
        srcW: Int,
        srcH: Int,
        rect: OcrTextLineRect,
        dstW: Int,
        dstH: Int,
    ): FloatArray {
        val plane = dstW * dstH
        val out = FloatArray(3 * plane)
        val cropW = (rect.right - rect.left).coerceAtLeast(1)
        val cropH = (rect.bottom - rect.top).coerceAtLeast(1)
        for (y in 0 until dstH) {
            val sy = (rect.top + (y.toLong() * cropH) / dstH).toInt().coerceIn(0, srcH - 1)
            for (x in 0 until dstW) {
                val sx = (rect.left + (x.toLong() * cropW) / dstW).toInt().coerceIn(0, srcW - 1)
                val px = argbPixels[sy * srcW + sx]
                val r = ((px shr 16) and 0xFF) / 255f
                val g = ((px shr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                val idx = y * dstW + x
                out[idx] = (b - 0.5f) / 0.5f
                out[plane + idx] = (g - 0.5f) / 0.5f
                out[2 * plane + idx] = (r - 0.5f) / 0.5f
            }
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    fun flattenDetProbMap(value: Any?, mapH: Int, mapW: Int): FloatArray {
        val out = FloatArray(mapH * mapW)
        val b0 = (value as? Array<*>)?.firstOrNull() as? Array<*> ?: return out
        val c0 = b0.firstOrNull() as? Array<FloatArray> ?: return out
        val rows = min(mapH, c0.size)
        for (y in 0 until rows) {
            val row = c0[y]
            val cols = min(mapW, row.size)
            System.arraycopy(row, 0, out, y * mapW, cols)
        }
        return out
    }

    /**
     * Connected-component bounding box extraction over DBNet probability map.
     */
    fun extractTextLineRects(
        probMap: FloatArray,
        mapW: Int,
        mapH: Int,
        origW: Int,
        origH: Int,
        threshold: Float = 0.30f,
        maxBoxes: Int = 4,
    ): List<OcrTextLineRect> {
        val visited = BooleanArray(mapW * mapH)
        val rects = ArrayList<OcrTextLineRect>()
        val queue = IntArray(mapW * mapH)
        val scaleX = origW.toFloat() / mapW.toFloat()
        val scaleY = origH.toFloat() / mapH.toFloat()

        for (y in 0 until mapH) {
            for (x in 0 until mapW) {
                val start = y * mapW + x
                if (visited[start] || probMap[start] < threshold) continue

                var head = 0
                var tail = 0
                queue[tail++] = start
                visited[start] = true
                var minX = x
                var maxX = x
                var minY = y
                var maxY = y
                var count = 0

                while (head < tail) {
                    val idx = queue[head++]
                    val cx = idx % mapW
                    val cy = idx / mapW
                    count++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    if (cx > 0 && !visited[idx - 1] && probMap[idx - 1] >= threshold) {
                        visited[idx - 1] = true; queue[tail++] = idx - 1
                    }
                    if (cx + 1 < mapW && !visited[idx + 1] && probMap[idx + 1] >= threshold) {
                        visited[idx + 1] = true; queue[tail++] = idx + 1
                    }
                    if (cy > 0 && !visited[idx - mapW] && probMap[idx - mapW] >= threshold) {
                        visited[idx - mapW] = true; queue[tail++] = idx - mapW
                    }
                    if (cy + 1 < mapH && !visited[idx + mapW] && probMap[idx + mapW] >= threshold) {
                        visited[idx + mapW] = true; queue[tail++] = idx + mapW
                    }
                }

                val boxW = maxX - minX + 1
                val boxH = maxY - minY + 1
                if (count < 24 || boxW < 8 || boxH < 4) continue

                // Slight DBNet unclip padding around detected text line.
                val padX = (boxH * 0.45f).toInt().coerceAtLeast(3)
                val padY = (boxH * 0.35f).toInt().coerceAtLeast(3)
                val left = ((minX - padX) * scaleX).toInt().coerceIn(0, origW - 1)
                val top = ((minY - padY) * scaleY).toInt().coerceIn(0, origH - 1)
                val right = ((maxX + padX + 1) * scaleX).toInt().coerceIn(left + 1, origW)
                val bottom = ((maxY + padY + 1) * scaleY).toInt().coerceIn(top + 1, origH)
                rects.add(OcrTextLineRect(left, top, right, bottom))
            }
        }

        return rects
            .sortedByDescending { (it.right - it.left) * (it.bottom - it.top) }
            .take(maxBoxes)
    }

    /**
     * Computes a compact mean-absolute luminance difference score (0..255) for frame deduplication.
     */
    fun computeFrameSignature(argbPixels: IntArray, width: Int, height: Int, gridW: Int = 24, gridH: Int = 8): IntArray {
        val sig = IntArray(gridW * gridH)
        if (width <= 0 || height <= 0 || argbPixels.isEmpty()) return sig
        for (gy in 0 until gridH) {
            val y = ((gy.toLong() * height) / gridH).toInt().coerceIn(0, height - 1)
            for (gx in 0 until gridW) {
                val x = ((gx.toLong() * width) / gridW).toInt().coerceIn(0, width - 1)
                val px = argbPixels[y * width + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                sig[gy * gridW + gx] = (r * 3 + g * 6 + b) / 10
            }
        }
        return sig
    }

    fun signatureDiff(a: IntArray, b: IntArray): Float {
        if (a.isEmpty() || a.size != b.size) return 255f
        var sum = 0L
        for (i in a.indices) {
            sum += abs(a[i] - b[i])
        }
        return sum.toFloat() / a.size.toFloat()
    }

    /**
     * Merges consecutive frame-level OCR observations with matching/similar text into timed cues.
     */
    fun mergeFrameObservations(
        observations: List<Triple<Long, String, Float>>,
        sampleIntervalMs: Long = 1_000L,
        minSimilarity: Float = 0.78f,
    ): List<OcrFrameBox> {
        val cleaned = observations
            .map { Triple(it.first, it.second.trim(), it.third) }
            .filter { it.second.isNotBlank() }
            .sortedBy { it.first }
        if (cleaned.isEmpty()) return emptyList()

        val result = ArrayList<OcrFrameBox>()
        var currStart = cleaned.first().first
        var currEnd = currStart + sampleIntervalMs
        var bestText = cleaned.first().second
        var bestConf = cleaned.first().third
        var confSum = bestConf
        var count = 1

        for (i in 1 until cleaned.size) {
            val (ts, text, conf) = cleaned[i]
            val gap = ts - currEnd
            val sim = normalizedTextSimilarity(bestText, text)
            if (gap <= sampleIntervalMs / 2L && sim >= minSimilarity) {
                currEnd = ts + sampleIntervalMs
                confSum += conf
                count++
                if (conf > bestConf || (conf >= bestConf * 0.95f && text.length > bestText.length)) {
                    bestText = text
                    bestConf = conf
                }
            } else {
                result.add(OcrFrameBox(currStart, currEnd, bestText, confSum / count.toFloat()))
                currStart = ts
                currEnd = ts + sampleIntervalMs
                bestText = text
                bestConf = conf
                confSum = conf
                count = 1
            }
        }
        result.add(OcrFrameBox(currStart, currEnd, bestText, confSum / count.toFloat()))
        return result
    }

    fun normalizedTextSimilarity(a: String, b: String): Float {
        val sa = a.filterNot { it.isWhitespace() }
        val sb = b.filterNot { it.isWhitespace() }
        if (sa == sb) return 1f
        if (sa.isEmpty() || sb.isEmpty()) return 0f
        val dp = IntArray(sb.length + 1) { it }
        for (i in 1..sa.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..sb.length) {
                val temp = dp[j]
                val cost = if (sa[i - 1] == sb[j - 1]) 0 else 1
                dp[j] = min(min(dp[j] + 1, dp[j - 1] + 1), prev + cost)
                prev = temp
            }
        }
        val dist = dp[sb.length]
        return 1f - dist.toFloat() / max(sa.length, sb.length).toFloat()
    }
}
