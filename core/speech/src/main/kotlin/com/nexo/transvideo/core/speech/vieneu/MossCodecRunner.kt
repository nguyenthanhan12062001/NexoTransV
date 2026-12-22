package com.nexo.transvideo.core.speech.vieneu

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class CodecBrowserMetaRoot(
  @SerialName("streaming_decode") val streamingDecode: StreamingDecodeMeta? = null,
)

@Serializable
private data class StreamingDecodeMeta(
  @SerialName("transformer_offsets") val transformerOffsets: List<TransformerOffsetMeta> = emptyList(),
  @SerialName("attention_caches") val attentionCaches: List<AttentionCacheMeta> = emptyList(),
)

@Serializable
private data class TransformerOffsetMeta(
  @SerialName("input_name") val inputName: String,
  @SerialName("output_name") val outputName: String,
  val shape: List<Int> = emptyList(),
)

@Serializable
private data class AttentionCacheMeta(
  @SerialName("offset_input_name") val offsetInputName: String,
  @SerialName("offset_output_name") val offsetOutputName: String,
  @SerialName("cached_keys_input_name") val cachedKeysInputName: String,
  @SerialName("cached_keys_output_name") val cachedKeysOutputName: String,
  @SerialName("cached_values_input_name") val cachedValuesInputName: String,
  @SerialName("cached_values_output_name") val cachedValuesOutputName: String,
  @SerialName("cached_positions_input_name") val cachedPositionsInputName: String,
  @SerialName("cached_positions_output_name") val cachedPositionsOutputName: String,
  @SerialName("offset_shape") val offsetShape: List<Int> = emptyList(),
  @SerialName("cache_shape") val cacheShape: List<Int> = emptyList(),
  @SerialName("positions_shape") val positionsShape: List<Int> = emptyList(),
)

/**
 * Torch-free ONNX wrapper for MOSS Audio Tokenizer Nano (48 kHz, 16-VQ codec).
 *
 * Uses `moss_audio_tokenizer_decode_step.onnx` in `_DECODE_WINDOW = 25`-frame chunks when
 * present alongside `codec_browser_onnx_meta.json` (which keeps memory ~6x smaller than
 * `decode_full.onnx` with bit-exact waveform output), falling back to `decode_full.onnx`.
 * `moss_audio_tokenizer_encode.onnx` is opened lazily only during Voice Cloning enrollment and
 * immediately closed to minimize RAM footprint.
 */
class MossCodecRunner(
  private val codecDir: File,
  private val env: OrtEnvironment,
  private val sessionOptions: OrtSession.SessionOptions,
) : AutoCloseable {

  companion object {
    const val SAMPLE_RATE = 48_000
    const val DECODE_WINDOW = 25
    private const val BUNDLED_META_RESOURCE = "vieneu/codec_browser_onnx_meta.json"
    private val json = Json { ignoreUnknownKeys = true }
  }

  private class IntArrayBuf(var data: IntArray, var shape: LongArray)
  private class FloatArrayBuf(var data: FloatArray, var shape: LongArray)

  private class StreamingDecodeState(
    val intStates: MutableMap<String, IntArrayBuf> = LinkedHashMap(),
    val floatStates: MutableMap<String, FloatArrayBuf> = LinkedHashMap(),
    var prevResult: OrtSession.Result? = null,
    val carriedTensors: MutableMap<String, OnnxTensor> = LinkedHashMap(),
  ) : AutoCloseable {
    override fun close() {
      carriedTensors.clear()
      val r = prevResult
      prevResult = null
      runCatching { r?.close() }
    }
  }

  private val streamMeta: StreamingDecodeMeta?
  private val decodeStepSession: OrtSession?
  private val decodeFullSession: OrtSession?
  private val encodeFile: File

  val supportsStreamingDecode: Boolean
    get() = decodeStepSession != null && streamMeta != null

  val codecVariantLabel: String

  init {
    val stepFile = VieNeuModelFiles.resolveVariant(codecDir, "moss_audio_tokenizer_decode_step")
    val fullFile = VieNeuModelFiles.resolveVariant(codecDir, "moss_audio_tokenizer_decode_full")
    encodeFile = VieNeuModelFiles.resolveVariant(codecDir, "moss_audio_tokenizer_encode")
      ?: File(codecDir, "moss_audio_tokenizer_encode.onnx")

    streamMeta = loadStreamingMeta(File(codecDir, "codec_browser_onnx_meta.json"))

    decodeStepSession = if (stepFile != null && streamMeta != null) {
      env.createSession(stepFile.absolutePath, sessionOptions)
    } else {
      null
    }

    // Load full decoder only if streaming step decoder is unavailable, or keep both optional.
    decodeFullSession = if (decodeStepSession == null && fullFile != null) {
      env.createSession(fullFile.absolutePath, sessionOptions)
    } else {
      null
    }

    val chosen = if (decodeStepSession != null) stepFile else fullFile
    codecVariantLabel = chosen?.let { VieNeuModelFiles.variantLabel(it) } ?: "FP32"

    require(decodeStepSession != null || decodeFullSession != null) {
      "Thiếu mô hình giải mã MOSS 48kHz (moss_audio_tokenizer_decode_step.onnx hoặc decode_full.onnx)."
    }
  }

  fun decodeCodes(codes: List<IntArray>, nVq: Int): FloatArray {
    if (codes.isEmpty()) return FloatArray(0)
    val stepSess = decodeStepSession
    val meta = streamMeta
    if (stepSess != null && meta != null) {
      return newStreamingState(meta).use { state ->
        val chunks = ArrayList<FloatArray>((codes.size + DECODE_WINDOW - 1) / DECODE_WINDOW)
        var totalLen = 0
        var offset = 0
        while (offset < codes.size) {
          val end = minOf(offset + DECODE_WINDOW, codes.size)
          val wav = runDecodeStep(stepSess, meta, codes.subList(offset, end), nVq, state)
          chunks.add(wav)
          totalLen += wav.size
          offset = end
        }
        val out = FloatArray(totalLen)
        var cursor = 0
        for (c in chunks) {
          c.copyInto(out, cursor)
          cursor += c.size
        }
        out
      }
    }

    val fullSess = decodeFullSession ?: error("MOSS decoder session unavailable.")
    return runDecodeFull(fullSess, codes, nVq)
  }

  /**
   * Decodes streaming groups incrementally using [decodeStepSession], maintaining zero-copy
   * `OnnxTensor` state across calls within one utterance. Always close the returned decoder.
   */
  fun openStreamDecoder(): StreamDecoder? {
    val stepSess = decodeStepSession ?: return null
    val meta = streamMeta ?: return null
    val state = newStreamingState(meta)
    val createdTensors = ArrayList<OnnxTensor>(64)
    val feeds = LinkedHashMap<String, OnnxTensor>(64)
    val lenArr = IntArray(1)
    return object : StreamDecoder {
      override fun decodeNext(frames: List<IntArray>, nVq: Int): FloatArray {
        if (frames.isEmpty()) return FloatArray(0)
        return runDecodeStep(stepSess, meta, frames, nVq, state, createdTensors, feeds, lenArr)
      }

      override fun close() {
        state.close()
      }
    }
  }

  interface StreamDecoder : AutoCloseable {
    fun decodeNext(frames: List<IntArray>, nVq: Int): FloatArray
    override fun close() {}
  }

  /**
   * Encodes mono [wav] into `(T, nVq)` MOSS reference codes (with trailing zero-pad frame
   * handling to prevent the codebook-0 = 455 artifact from issue #198).
   */
  fun encodeReferenceAudio(wav: FloatArray, sr: Int, nVq: Int = 16): List<IntArray> {
    require(encodeFile.isFile && encodeFile.length() > 4096L) {
      "Thiếu tệp moss_audio_tokenizer_encode.onnx để trích xuất reference codes."
    }
    val resampled = if (sr == SAMPLE_RATE) wav else VieNeuAudioDsp.resample(wav, sr, SAMPLE_RATE)
    val padded = VieNeuTurboUtils.padToCodecFrame(resampled, SAMPLE_RATE)
    val nFrames = (padded.size / VieNeuTurboUtils.CODEC_SAMPLES_PER_FRAME).coerceAtLeast(1)

    // Duplicate mono to stereo [1, 2, waveform_length]
    val stereo = FloatArray(padded.size * 2)
    padded.copyInto(stereo, 0)
    padded.copyInto(stereo, padded.size)

    var encSess: OrtSession? = null
    var wavT: OnnxTensor? = null
    var lenT: OnnxTensor? = null
    try {
      encSess = env.createSession(encodeFile.absolutePath, sessionOptions)
      wavT = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(stereo),
        longArrayOf(1L, 2L, padded.size.toLong()),
      )
      lenT = OnnxTensor.createTensor(
        env,
        IntBuffer.wrap(intArrayOf(padded.size)),
        longArrayOf(1L),
      )

      val inNames = encSess.inputNames
      val wavKey = if ("waveform" in inNames) "waveform" else inNames.first()
      val lenKey = if ("input_lengths" in inNames) "input_lengths" else inNames.last()

      return encSess.run(mapOf(wavKey to wavT, lenKey to lenT)).use { res ->
        val outTensor = (res["audio_codes"].orElse(null) as? OnnxTensor) ?: (res[0] as OnnxTensor)
        val shape = outTensor.info.shape
        require(shape.size == 3) { "Unexpected MOSS encode output shape: ${shape.contentToString()}" }
        val tOut = shape[1].toInt()
        val cVq = shape[2].toInt().coerceAtMost(nVq)
        val keepFrames = minOf(nFrames, tOut)
        val flat = readInts(outTensor)

        List(keepFrames) { f ->
          val base = f * shape[2].toInt()
          IntArray(nVq) { ch -> if (ch < cVq) flat[base + ch] else 0 }
        }
      }
    } finally {
      runCatching { lenT?.close() }
      runCatching { wavT?.close() }
      runCatching { encSess?.close() }
    }
  }

  private fun runDecodeStep(
    sess: OrtSession,
    meta: StreamingDecodeMeta,
    frames: List<IntArray>,
    nVq: Int,
    state: StreamingDecodeState,
    createdTensors: ArrayList<OnnxTensor> = ArrayList(64),
    feeds: LinkedHashMap<String, OnnxTensor> = LinkedHashMap(64),
    lenArr: IntArray = IntArray(1),
  ): FloatArray {
    val kFrames = frames.size
    val flatCodes = IntArray(kFrames * nVq)
    for (i in 0 until kFrames) {
      val row = frames[i]
      val base = i * nVq
      for (ch in 0 until nVq) {
        flatCodes[base + ch] = if (ch < row.size) row[ch] else 0
      }
    }

    createdTensors.clear()
    feeds.clear()
    lenArr[0] = kFrames

    val oldRes = state.prevResult
    var newRes: OrtSession.Result? = null
    try {
      val codesT = OnnxTensor.createTensor(
        env,
        IntBuffer.wrap(flatCodes),
        longArrayOf(1L, kFrames.toLong(), nVq.toLong()),
      )
      createdTensors.add(codesT)
      feeds["audio_codes"] = codesT

      val lenT = OnnxTensor.createTensor(env, IntBuffer.wrap(lenArr), longArrayOf(1L))
      createdTensors.add(lenT)
      feeds["audio_code_lengths"] = lenT

      if (oldRes != null && state.carriedTensors.isNotEmpty()) {
        // Zero-copy handoff: reuse OnnxTensors owned by oldRes without adding to createdTensors.
        for ((name, t) in state.carriedTensors) {
          feeds[name] = t
        }
      } else {
        for ((name, buf) in state.intStates) {
          val t = OnnxTensor.createTensor(env, IntBuffer.wrap(buf.data), buf.shape)
          createdTensors.add(t)
          feeds[name] = t
        }
        for ((name, buf) in state.floatStates) {
          val t = OnnxTensor.createTensor(env, FloatBuffer.wrap(buf.data), buf.shape)
          createdTensors.add(t)
          feeds[name] = t
        }
      }

      newRes = sess.run(feeds)
      // Strictly after sess.run completes, release oldRes and map newRes outputs for the next step.
      state.carriedTensors.clear()
      for (tMeta in meta.transformerOffsets) {
        state.carriedTensors[tMeta.inputName] = newRes[tMeta.outputName].get() as OnnxTensor
      }
      for (aMeta in meta.attentionCaches) {
        state.carriedTensors[aMeta.offsetInputName] = newRes[aMeta.offsetOutputName].get() as OnnxTensor
        state.carriedTensors[aMeta.cachedKeysInputName] = newRes[aMeta.cachedKeysOutputName].get() as OnnxTensor
        state.carriedTensors[aMeta.cachedValuesInputName] = newRes[aMeta.cachedValuesOutputName].get() as OnnxTensor
        state.carriedTensors[aMeta.cachedPositionsInputName] = newRes[aMeta.cachedPositionsOutputName].get() as OnnxTensor
      }
      state.prevResult = newRes
      val audioTensor = newRes["audio"].get() as OnnxTensor
      val lengthsTensor = newRes["audio_lengths"].get() as OnnxTensor
      val validLen = readFirstInt(lengthsTensor)
      val wav = extractMeanAudio(audioTensor, validLen)
      newRes = null // Ownership transferred to state.prevResult
      return wav
    } catch (t: Throwable) {
      state.carriedTensors.clear()
      state.prevResult = null
      runCatching { newRes?.close() }
      throw t
    } finally {
      for (t in createdTensors) {
        runCatching { t.close() }
      }
      if (oldRes != null) {
        runCatching { oldRes.close() }
      }
    }
  }

  private fun runDecodeFull(
    sess: OrtSession,
    codes: List<IntArray>,
    nVq: Int,
  ): FloatArray {
    val tFrames = codes.size
    val flatCodes = IntArray(tFrames * nVq)
    for (i in 0 until tFrames) {
      val row = codes[i]
      val base = i * nVq
      for (ch in 0 until nVq) {
        flatCodes[base + ch] = if (ch < row.size) row[ch] else 0
      }
    }

    var codesT: OnnxTensor? = null
    var lenT: OnnxTensor? = null
    try {
      codesT = OnnxTensor.createTensor(
        env,
        IntBuffer.wrap(flatCodes),
        longArrayOf(1L, tFrames.toLong(), nVq.toLong()),
      )
      lenT = OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(tFrames)), longArrayOf(1L))
      return sess.run(mapOf("audio_codes" to codesT, "audio_code_lengths" to lenT)).use { res ->
        val audioTensor = (res["audio"].orElse(null) as? OnnxTensor) ?: (res[0] as OnnxTensor)
        val lenTensor = res["audio_lengths"].orElse(null) as? OnnxTensor
        val validLen = lenTensor?.let { readFirstInt(it) } ?: audioTensor.info.shape.last().toInt()
        extractMeanAudio(audioTensor, validLen)
      }
    } finally {
      runCatching { lenT?.close() }
      runCatching { codesT?.close() }
    }
  }

  private fun extractMeanAudio(audioTensor: OnnxTensor, validLengthHint: Int): FloatArray {
    val shape = audioTensor.info.shape
    val fb = audioTensor.floatBuffer
    val raw = FloatArray(fb.remaining())
    fb.get(raw)

    if (shape.size == 3) {
      val channels = shape[1].toInt().coerceAtLeast(1)
      val totalSamples = shape[2].toInt()
      val validLen = validLengthHint.coerceIn(0, totalSamples)
      if (channels == 1) {
        return raw.copyOf(validLen)
      }
      val out = FloatArray(validLen)
      val invC = 1.0f / channels.toFloat()
      for (c in 0 until channels) {
        val rowOff = c * totalSamples
        for (i in 0 until validLen) {
          out[i] += raw[rowOff + i] * invC
        }
      }
      return out
    }
    if (shape.size == 2) {
      val validLen = validLengthHint.coerceIn(0, shape[1].toInt())
      return raw.copyOf(validLen)
    }
    return raw.copyOf(validLengthHint.coerceIn(0, raw.size))
  }

  private fun newStreamingState(meta: StreamingDecodeMeta): StreamingDecodeState {
    val st = StreamingDecodeState()
    for (t in meta.transformerOffsets) {
      val shape = t.shape.map { it.toLong() }.toLongArray()
      val len = shape.fold(1) { acc, d -> acc * d.toInt() }
      st.intStates[t.inputName] = IntArrayBuf(IntArray(len), shape)
    }
    for (a in meta.attentionCaches) {
      val offShape = a.offsetShape.map { it.toLong() }.toLongArray()
      val offLen = offShape.fold(1) { acc, d -> acc * d.toInt() }
      st.intStates[a.offsetInputName] = IntArrayBuf(IntArray(offLen), offShape)

      val cacheShape = a.cacheShape.map { it.toLong() }.toLongArray()
      val cacheLen = cacheShape.fold(1) { acc, d -> acc * d.toInt() }
      st.floatStates[a.cachedKeysInputName] = FloatArrayBuf(FloatArray(cacheLen), cacheShape)
      st.floatStates[a.cachedValuesInputName] = FloatArrayBuf(FloatArray(cacheLen), cacheShape)

      val posShape = a.positionsShape.map { it.toLong() }.toLongArray()
      val posLen = posShape.fold(1) { acc, d -> acc * d.toInt() }
      st.intStates[a.cachedPositionsInputName] = IntArrayBuf(IntArray(posLen) { -1 }, posShape)
    }
    return st
  }

  private fun readIntBuf(t: OnnxTensor): IntArrayBuf {
    return IntArrayBuf(readInts(t), t.info.shape)
  }

  private fun readInts(t: OnnxTensor): IntArray {
    return if (t.info.type == OnnxJavaType.INT64) {
      val lb = t.longBuffer
      val arr = IntArray(lb.remaining())
      for (i in arr.indices) arr[i] = lb.get().toInt()
      arr
    } else {
      val ib = t.intBuffer
      val arr = IntArray(ib.remaining())
      ib.get(arr)
      arr
    }
  }

  private fun readFirstInt(t: OnnxTensor): Int {
    return if (t.info.type == OnnxJavaType.INT64) {
      t.longBuffer.get(0).toInt()
    } else {
      t.intBuffer.get(0)
    }
  }

  private fun readFloatBuf(t: OnnxTensor): FloatArrayBuf {
    val fb = t.floatBuffer
    val arr = FloatArray(fb.remaining())
    fb.get(arr)
    return FloatArrayBuf(arr, t.info.shape)
  }

  private fun loadStreamingMeta(localFile: File): StreamingDecodeMeta? {
    val raw = if (localFile.isFile && localFile.length() > 0L) {
      localFile.readText(Charsets.UTF_8)
    } else {
      MossCodecRunner::class.java.classLoader
        ?.getResourceAsStream(BUNDLED_META_RESOURCE)
        ?.use { it.bufferedReader(Charsets.UTF_8).readText() }
        ?: return null
    }
    return runCatching { json.decodeFromString<CodecBrowserMetaRoot>(raw).streamingDecode }.getOrNull()
  }

  override fun close() {
    runCatching { decodeStepSession?.close() }
    runCatching { decodeFullSession?.close() }
  }
}
