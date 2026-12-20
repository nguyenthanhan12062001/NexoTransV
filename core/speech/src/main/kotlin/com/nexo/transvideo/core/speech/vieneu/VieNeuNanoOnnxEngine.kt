package com.nexo.transvideo.core.speech.vieneu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.util.Log
import com.nexo.transvideo.nativebridge.NativeNexoBridge
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class VieNeuNanoConfig(
  @SerialName("sample_rate") val sampleRate: Int = 24_000,
  @SerialName("flow_fps") val flowFps: Float = 15.625f,
  @SerialName("latent_dim") val latentDim: Int = 24,
  @SerialName("latent_scale") val latentScale: Float = 0.25f,
  @SerialName("group") val group: Int = 6,
  @SerialName("n_style") val nStyle: Int = 50,
  @SerialName("style_dim") val styleDim: Int = 256,
  @SerialName("bos_id") val bosId: Long = 1L,
  @SerialName("eos_id") val eosId: Long = 2L,
  @SerialName("pad_id") val padId: Long = 0L,
  @SerialName("cfg_default") val cfgDefault: Float = 3.0f,
  @SerialName("steps_default") val stepsDefault: Int = 16,
  @SerialName("ref_max_frames") val refMaxFrames: Int = 140,
  @SerialName("latent_mean") val latentMean: List<Float> = emptyList(),
  @SerialName("latent_std") val latentStd: List<Float> = emptyList(),
  @SerialName("emotion_tags") val emotionTags: Map<String, String> = emptyMap(),
  val vocab: Map<String, Long> = emptyMap(),
)

/**
 * Pure Kotlin + ONNX Runtime engine for VieNeu-TTS v3 Nano (24 kHz Flow-Matching)
 * including torch-free offline Voice Cloning reference enrollment.
 */
class VieNeuNanoOnnxEngine(
  private val modelDir: File,
  numThreads: Int = 4,
) {
  companion object {
    private const val TAG = "VieNeuNanoOnnxEngine"
    const val SAMPLE_RATE = 24_000
    const val DEFAULT_STEPS = 16
    const val DEFAULT_CFG = 3.0f
    const val DEFAULT_SWAY = 0.0f
    const val REF_SECONDS = 5.0f
    const val MAX_REF_SECONDS = 30.0f
    private const val MAX_CHUNK_SECONDS = 15.0f
    private const val MIN_FRAMES = 2
    private val json = Json { ignoreUnknownKeys = true }
  }

  private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
  private val epConfig: VieNeuOrtSessionConfig.ActiveEpConfig = VieNeuOrtSessionConfig.create(
    numThreads = numThreads,
    allowSpinning = true,
    useOrtDirectBytes = true,
    preferXnnpack = true,
  )
  private val sessionOptions: OrtSession.SessionOptions = epConfig.options
  val backendSummary: String

  private val inferenceLock = Any()
  private val cancelFlag = AtomicBoolean(false)
  @Volatile private var released = false

  private val config: VieNeuNanoConfig
  val sampleRate: Int
  val defaultSteps: Int
  val defaultCfg: Float
  private val latentDim: Int
  private val group: Int
  private val channelGroupDim: Int
  private val refMaxFrames: Int
  private val fps: Float
  private val nStyle: Int
  private val styleDim: Int
  private val bos: Long
  private val eos: Long
  private val vocab: Map<String, Long>
  private val emotionMap: Map<String, String>

  private val nullSpk: FloatArray
  private val nullStyle: FloatArray
  private val latMean: FloatArray?
  private val latStd: FloatArray?
  private val latScale: Float
  private val nullCtxFlat: FloatArray
  private val nullMask = arrayOf(booleanArrayOf(true, true))

  private val textSession: OrtSession
  private val durSession: OrtSession
  private val veSession: OrtSession
  private val decSession: OrtSession

  val defaultVoiceName: String?
  val presetVoices: Map<String, VieNeuVoiceData>

  init {
    val configFile = File(modelDir, "config.json")
    require(configFile.isFile) { "Thiếu tệp config.json trong thư mục VieNeu v3 Nano." }
    config = json.decodeFromString<VieNeuNanoConfig>(configFile.readText(Charsets.UTF_8))

    sampleRate = config.sampleRate
    defaultSteps = config.stepsDefault.coerceAtLeast(1)
    defaultCfg = config.cfgDefault
    latentDim = config.latentDim.coerceAtLeast(1)
    group = config.group.coerceAtLeast(1)
    channelGroupDim = latentDim * group // 24 * 6 = 144
    refMaxFrames = config.refMaxFrames.coerceAtLeast(1)
    fps = config.flowFps
    nStyle = config.nStyle.coerceAtLeast(1)
    styleDim = config.styleDim.coerceAtLeast(1)
    bos = config.bosId
    eos = config.eosId
    vocab = config.vocab
    emotionMap = config.emotionTags

    val constantsFile = File(modelDir, "constants.npz")
    require(constantsFile.isFile) { "Thiếu tệp constants.npz trong thư mục VieNeu v3 Nano." }
    val npz = NpzArchive.readFloatArrays(constantsFile)

    nullSpk = npz["null_spk"]?.data ?: FloatArray(VieNeuVoiceStore.SPEAKER_EMB_DIM)
    nullStyle = npz["null_style"]?.data ?: FloatArray(nStyle * styleDim)
    latMean = npz["latent_mean"]?.data ?: config.latentMean.takeIf { it.size == latentDim }?.toFloatArray()
    latStd = npz["latent_std"]?.data ?: config.latentStd.takeIf { it.size == latentDim }?.toFloatArray()
    latScale = npz["latent_scale"]?.data?.firstOrNull() ?: config.latentScale

    val textModel = VieNeuModelFiles.resolveVariant(modelDir, "text_encoder", minBytes = 1L)
    val durModel = VieNeuModelFiles.resolveVariant(modelDir, "duration_predictor", minBytes = 1L)
    val veModel = VieNeuModelFiles.resolveVariant(modelDir, "vector_estimator", minBytes = 1L)
    val decModel = VieNeuModelFiles.resolveVariant(modelDir, "codec_decoder", minBytes = 1L)
    require(textModel != null && durModel != null && veModel != null && decModel != null) {
      "Thiếu một hoặc nhiều mô hình ONNX cốt lõi của VieNeu v3 Nano."
    }

    textSession = env.createSession(textModel.absolutePath, sessionOptions)
    durSession = env.createSession(durModel.absolutePath, sessionOptions)
    veSession = env.createSession(veModel.absolutePath, sessionOptions)
    decSession = env.createSession(decModel.absolutePath, sessionOptions)
    backendSummary = "ONNX ${VieNeuModelFiles.variantLabel(veModel)} · ${epConfig.providerLabel} · 24kHz"

    // Precompute unconditional text encoder context [1, 2, styleDim]
    nullCtxFlat = run {
      val nullIds = longArrayOf(bos, eos)
      var idsT: OnnxTensor? = null
      var styleT: OnnxTensor? = null
      var outRes: OrtSession.Result? = null
      try {
        idsT = OnnxTensor.createTensor(env, LongBuffer.wrap(nullIds), longArrayOf(1L, 2L))
        styleT = OnnxTensor.createTensor(env, FloatBuffer.wrap(nullStyle), longArrayOf(1L, nStyle.toLong(), styleDim.toLong()))
        outRes = textSession.run(mapOf("ids" to idsT, "style" to styleT))
        readTensorFloats(outRes[0] as OnnxTensor)
      } finally {
        runCatching { outRes?.close() }
        runCatching { idsT?.close() }
        runCatching { styleT?.close() }
      }
    }

    val voicesFile = File(modelDir, "voices_v3_nano.json")
    val (defName, loadedPresets) = VieNeuVoiceStore.loadNanoPresets(voicesFile)
    defaultVoiceName = defName
    presetVoices = loadedPresets
  }

  fun resetCancel() {
    cancelFlag.set(false)
  }

  fun cancel() {
    cancelFlag.set(true)
  }

  fun resolvePresetVoice(presetKey: String?, speakerIdFallback: Int): VieNeuVoiceData {
    val resolvedName = VieNeuVoiceStore.resolveNanoVoiceName(presetVoices, presetKey)
    if (resolvedName != null) {
      presetVoices[resolvedName]?.let { return it }
    }
    val ordered = presetVoices.values.toList()
    if (ordered.isNotEmpty() && speakerIdFallback in ordered.indices) {
      return ordered[speakerIdFallback]
    }
    defaultVoiceName?.let { presetVoices[it] }?.let { return it }
    return ordered.firstOrNull()
      ?: error("Không tìm thấy preset giọng đọc trong voices_v3_nano.json.")
  }

  fun encodePhones(phones: String): LongArray {
    var mapped = phones
    for ((tag, ch) in emotionMap) {
      if (mapped.contains(tag)) {
        mapped = mapped.replace(tag, ch)
      }
    }
    val ids = ArrayList<Long>(mapped.length + 2)
    ids.add(bos)
    for (ch in mapped) {
      val idx = vocab[ch.toString()] ?: continue
      ids.add(idx)
    }
    ids.add(eos)
    return ids.toLongArray()
  }

  fun infer(
    phones: String,
    voice: VieNeuVoiceData,
    steps: Int = defaultSteps,
    cfg: Float = defaultCfg,
    sway: Float = DEFAULT_SWAY,
    speed: Float = 1.0f,
    seed: Long = 1234L,
  ): FloatArray = synchronized(inferenceLock) {
    check(!released) { "VieNeuNanoOnnxEngine đã bị giải phóng." }
    if (cancelFlag.get()) throw InterruptedException("Cancelled")
    if (NativeNexoBridge.isLoaded()) {
      runCatching { NativeNexoBridge.nativePinBigCores(4) }
    }

    val ids = encodePhones(phones)
    val len = ids.size
    val maskData = arrayOf(BooleanArray(len) { true })

    var idsT: OnnxTensor? = null
    var styleT: OnnxTensor? = null
    var spkT: OnnxTensor? = null
    var maskT: OnnxTensor? = null
    var ctxT: OnnxTensor? = null
    var nullStyleT: OnnxTensor? = null
    var nullSpkT: OnnxTensor? = null
    var nullCtxT: OnnxTensor? = null
    var nullMaskT: OnnxTensor? = null

    try {
      idsT = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1L, len.toLong()))
      styleT = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(voice.styleTokens),
        longArrayOf(1L, nStyle.toLong(), styleDim.toLong()),
      )
      spkT = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(voice.speakerEmb),
        longArrayOf(1L, VieNeuVoiceStore.SPEAKER_EMB_DIM.toLong()),
      )
      maskT = OnnxTensor.createTensor(env, maskData)

      // 1. Text encoder
      val ctxFlat: FloatArray = textSession.run(mapOf("ids" to idsT, "style" to styleT)).use { res ->
        readTensorFloats(res[0] as OnnxTensor)
      }
      ctxT = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(ctxFlat),
        longArrayOf(1L, len.toLong(), styleDim.toLong()),
      )

      if (cancelFlag.get()) throw InterruptedException("Cancelled")

      // 2. Duration predictor (output shape is [1])
      val logSeconds: Float = durSession.run(
        mapOf("ctx" to ctxT, "ctx_mask" to maskT, "spk" to spkT),
      ).use { res ->
        (res[0] as OnnxTensor).floatBuffer.get(0)
      }

      val secs = minOf(exp(logSeconds) / maxOf(speed, 1e-3f), MAX_CHUNK_SECONDS)
      val tFrames = maxOf(MIN_FRAMES, (secs * fps).roundToInt())
      val latentSize = channelGroupDim * tFrames

      val rng = Random(seed)
      val currentX = FloatArray(latentSize) { rng.nextGaussian().toFloat() }
      val vBuf = FloatArray(latentSize)
      val vuBuf = FloatArray(latentSize)

      val nSteps = maxOf(1, steps)
      val tg = FloatArray(nSteps + 1)
      for (i in 0..nSteps) {
        val u = i.toDouble() / nSteps.toDouble()
        tg[i] = (u + sway.toDouble() * (cos(PI / 2.0 * u) - 1.0 + u)).toFloat()
      }

      if (cfg > 0f) {
        nullStyleT = OnnxTensor.createTensor(
          env,
          FloatBuffer.wrap(nullStyle),
          longArrayOf(1L, nStyle.toLong(), styleDim.toLong()),
        )
        nullSpkT = OnnxTensor.createTensor(
          env,
          FloatBuffer.wrap(nullSpk),
          longArrayOf(1L, VieNeuVoiceStore.SPEAKER_EMB_DIM.toLong()),
        )
        nullCtxT = OnnxTensor.createTensor(
          env,
          FloatBuffer.wrap(nullCtxFlat),
          longArrayOf(1L, 2L, styleDim.toLong()),
        )
        nullMaskT = OnnxTensor.createTensor(env, nullMask)
      }

      // 3. Flow-matching Euler loop (reuse feed maps across steps to avoid repeated allocations)
      val tArr = FloatArray(1)
      val veFeeds = LinkedHashMap<String, OnnxTensor>(6)
      veFeeds["ctx"] = ctxT
      veFeeds["ctx_mask"] = maskT
      veFeeds["spk"] = spkT
      veFeeds["style"] = styleT
      val veNullFeeds = if (cfg > 0f && nullCtxT != null && nullMaskT != null && nullSpkT != null && nullStyleT != null) {
        LinkedHashMap<String, OnnxTensor>(6).apply {
          put("ctx", nullCtxT)
          put("ctx_mask", nullMaskT)
          put("spk", nullSpkT)
          put("style", nullStyleT)
        }
      } else {
        null
      }

      val xShape = longArrayOf(1L, channelGroupDim.toLong(), tFrames.toLong())
      val tShape = longArrayOf(1L)
      for (stepIdx in 0 until nSteps) {
        if (cancelFlag.get()) throw InterruptedException("Cancelled")
        tArr[0] = tg[stepIdx]
        var xT: OnnxTensor? = null
        var tT: OnnxTensor? = null
        try {
          xT = OnnxTensor.createTensor(env, FloatBuffer.wrap(currentX), xShape)
          tT = OnnxTensor.createTensor(env, FloatBuffer.wrap(tArr), tShape)
          veFeeds["x"] = xT
          veFeeds["t"] = tT

          veSession.run(veFeeds).use { res ->
            val fb = (res[0] as OnnxTensor).floatBuffer
            fb.get(vBuf, 0, latentSize)
          }

          val dt = tg[stepIdx + 1] - tg[stepIdx]
          if (veNullFeeds != null) {
            if (cancelFlag.get()) throw InterruptedException("Cancelled")
            veNullFeeds["x"] = xT
            veNullFeeds["t"] = tT
            veSession.run(veNullFeeds).use { res ->
              val fb = (res[0] as OnnxTensor).floatBuffer
              fb.get(vuBuf, 0, latentSize)
            }
            for (k in 0 until latentSize) {
              val guided = vuBuf[k] + cfg * (vBuf[k] - vuBuf[k])
              currentX[k] += dt * guided
            }
          } else {
            for (k in 0 until latentSize) {
              currentX[k] += dt * vBuf[k]
            }
          }
        } finally {
          runCatching { tT?.close() }
          runCatching { xT?.close() }
        }
      }

      if (cancelFlag.get()) throw InterruptedException("Cancelled")

      // 4. Codec decoder [1, 144, T] -> [1, 1, N]
      val rawWav: FloatArray = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(currentX),
        longArrayOf(1L, channelGroupDim.toLong(), tFrames.toLong()),
      ).use { finalXTensor ->
        decSession.run(mapOf("x" to finalXTensor)).use { res ->
          readTensorFloats(res[0] as OnnxTensor)
        }
      }

      for (i in rawWav.indices) {
        rawWav[i] = rawWav[i].coerceIn(-1f, 1f)
      }
      return@synchronized VieNeuAudioDsp.trimAndFade(rawWav, sampleRate)
    } finally {
      runCatching { nullMaskT?.close() }
      runCatching { nullCtxT?.close() }
      runCatching { nullSpkT?.close() }
      runCatching { nullStyleT?.close() }
      runCatching { ctxT?.close() }
      runCatching { maskT?.close() }
      runCatching { spkT?.close() }
      runCatching { styleT?.close() }
      runCatching { idsT?.close() }
    }
  }

  /**
   * Torch-free offline voice cloning enrollment: extracts `(speakerEmb [192], styleTokens [50 * 256])`
   * from decoded mono PCM, opening cloning ONNX graphs lazily and closing them immediately in `finally`.
   */
  fun prepareReference(
    decoded: DecodedMonoAudio,
    denoise: Boolean = true,
    refSeconds: Float = REF_SECONDS,
    maxSeconds: Float = MAX_REF_SECONDS,
  ): Pair<FloatArray, FloatArray> = synchronized(inferenceLock) {
    check(!released) { "VieNeuNanoOnnxEngine đã bị giải phóng." }
    val mean = latMean ?: error("constants.npz thiếu latent_mean cho Voice Cloning.")
    val std = latStd ?: error("constants.npz thiếu latent_std cho Voice Cloning.")

    val spkFile = File(modelDir, "speaker_encoder.onnx")
    val codecEncFile = File(modelDir, "codec_encoder.onnx")
    val refEncFile = File(modelDir, "reference_encoder.onnx")
    require(spkFile.isFile && codecEncFile.isFile && refEncFile.isFile) {
      "Thiếu mô hình nhân bản giọng (speaker_encoder / codec_encoder / reference_encoder)."
    }

    var wav = decoded.samples
    var sr = decoded.sampleRate
    val capSamples = (maxSeconds * sr).toInt()
    if (capSamples > 0 && wav.size > capSamples) {
      wav = wav.copyOfRange(0, capSamples)
    }

    val denoiserFile = File(modelDir, "denoiser.onnx")
    if (denoise && denoiserFile.isFile && denoiserFile.length() > 4096L) {
      runCatching {
        OnnxDenoiserRunner(denoiserFile, env = env, sessionOptions = sessionOptions).use { denoiser ->
          wav = denoiser.denoise(wav, sr)
          sr = OnnxDenoiserRunner.WAV_RATE
        }
      }.onFailure { err ->
        Log.w(TAG, "Denoiser skipped due to runtime error: ${err.message}", err)
      }
    }

    var sSpk: OrtSession? = null
    var sCodecEnc: OrtSession? = null
    var sRef: OrtSession? = null

    try {
      // 1. Speaker embedding (192-d x-vector via 80-mel Kaldi fbank @ 16 kHz)
      val (fbankFlat, nFbankFrames) = KaldiFbank.extractSpeakerFbank(wav, sr, meanNorm = true)
      sSpk = env.createSession(spkFile.absolutePath, sessionOptions)
      val spkInName = sSpk.inputNames.firstOrNull() ?: "input"
      val speakerEmb: FloatArray = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(fbankFlat),
        longArrayOf(1L, nFbankFrames.toLong(), KaldiFbank.NUM_MELS.toLong()),
      ).use { inT ->
        sSpk.run(mapOf(spkInName to inT)).use { res ->
          readTensorFloats(res[0] as OnnxTensor)
        }
      }
      require(speakerEmb.size == VieNeuVoiceStore.SPEAKER_EMB_DIM) {
        "Speaker embedding không hợp lệ: ${speakerEmb.size}"
      }
      runCatching { sSpk.close() }
      sSpk = null

      // 2. Codec latent mu [1, 24, T_codec] from first refSeconds @ 24 kHz
      val wav24 = if (sr == sampleRate) wav else VieNeuAudioDsp.resample(wav, sr, sampleRate)
      val refLen = min(wav24.size, (sampleRate * refSeconds).toInt()).coerceAtLeast(256)
      val m24 = if (wav24.size == refLen) wav24 else wav24.copyOfRange(0, refLen)

      sCodecEnc = env.createSession(codecEncFile.absolutePath, sessionOptions)
      val codecInName = sCodecEnc.inputNames.firstOrNull() ?: "wav"
      val muTensorData: Pair<FloatArray, LongArray> = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(m24),
        longArrayOf(1L, 1L, m24.size.toLong()),
      ).use { wavT ->
        sCodecEnc.run(mapOf(codecInName to wavT)).use { res ->
          val outT = res[0] as OnnxTensor
          readTensorFloats(outT) to outT.info.shape
        }
      }
      runCatching { sCodecEnc.close() }
      sCodecEnc = null

      val (muFlat, muShape) = muTensorData
      require(muShape.size == 3 && muShape[1].toInt() == latentDim) {
        "Shape latent codec_encoder không hợp lệ: ${muShape.contentToString()}"
      }
      val tRaw = muShape[2].toInt()

      val padT = if (tRaw % group == 0) tRaw else tRaw + (group - tRaw % group)
      val groupedFrames = padT / group
      val maxCrop = min((refSeconds * fps).toInt(), refMaxFrames).coerceAtLeast(1)
      val outFrames = min(groupedFrames, maxCrop)
      val groupedFlat = FloatArray(channelGroupDim * outFrames)

      for (c in 0 until latentDim) {
        val mVal = mean[c]
        val sVal = std[c].takeIf { kotlin.math.abs(it) > 1e-8f } ?: 1f
        val muRowOffset = c * tRaw
        for (gf in 0 until outFrames) {
          for (gIdx in 0 until group) {
            val tIdx = gf * group + gIdx
            val rawVal = if (tIdx < tRaw) muFlat[muRowOffset + tIdx] else 0f
            val normVal = (rawVal - mVal) / sVal * latScale
            val outCh = c * group + gIdx
            groupedFlat[outCh * outFrames + gf] = normVal
          }
        }
      }

      // 3. Reference encoder -> style [1, 50, 256]
      sRef = env.createSession(refEncFile.absolutePath, sessionOptions)
      val refMaskData = arrayOf(BooleanArray(outFrames) { true })
      val styleTokens: FloatArray = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(groupedFlat),
        longArrayOf(1L, channelGroupDim.toLong(), outFrames.toLong()),
      ).use { refT ->
        OnnxTensor.createTensor(env, refMaskData).use { maskT ->
          sRef.run(mapOf("ref" to refT, "ref_mask" to maskT)).use { res ->
            readTensorFloats(res[0] as OnnxTensor)
          }
        }
      }

      require(styleTokens.size == nStyle * styleDim) {
        "Style tokens không hợp lệ: ${styleTokens.size} != ${nStyle * styleDim}"
      }
      return@synchronized speakerEmb to styleTokens
    } finally {
      runCatching { sRef?.close() }
      runCatching { sCodecEnc?.close() }
      runCatching { sSpk?.close() }
    }
  }

  fun release() {
    if (released) return
    released = true
    cancelFlag.set(true)
    synchronized(inferenceLock) {
      runCatching { textSession.close() }
      runCatching { durSession.close() }
      runCatching { veSession.close() }
      runCatching { decSession.close() }
      runCatching { sessionOptions.close() }
    }
  }

  private fun readTensorFloats(tensor: OnnxTensor): FloatArray {
    val buf = tensor.floatBuffer
    val arr = FloatArray(buf.remaining())
    buf.get(arr)
    return arr
  }
}
