package com.nexo.transvideo.core.speech.vieneu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.Process
import android.util.Log
import com.nexo.transvideo.nativebridge.NativeNexoBridge
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.Random
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class VieNeuFusedConfig(
  @SerialName("n_vq") val nVq: Int = 16,
  @SerialName("hidden_size") val hiddenSize: Int = 768,
  @SerialName("num_hidden_layers") val numHiddenLayers: Int = 12,
  @SerialName("num_key_value_heads") val numKvHeads: Int = 4,
  @SerialName("head_dim") val headDim: Int = 64,
  @SerialName("audio_sample_rate") val audioSampleRate: Int = 48_000,
  @SerialName("audio_pad_token_id") val audioPadTokenId: Int = 1024,
  @SerialName("audio_vocab_size") val audioVocabSize: Int = 1024,
  @SerialName("text_prompt_start_token_id") val textPromptStartTokenId: Int = 3,
  @SerialName("text_prompt_end_token_id") val textPromptEndTokenId: Int = 4,
  @SerialName("speech_generation_start_token_id") val speechGenerationStartTokenId: Int = 5,
  @SerialName("speech_generation_end_token_id") val speechGenerationEndTokenId: Int = 6,
  @SerialName("audio_ref_slot_token_id") val audioRefSlotTokenId: Int = 7,
  @SerialName("default_style_token_id") val defaultStyleTokenId: Int = 16,
  @SerialName("text_vocab_size") val textVocabSize: Int = 419,
  @SerialName("use_speaker_embedding") val useSpeakerEmbedding: Boolean = true,
  @SerialName("speaker_embedding_dim") val speakerEmbeddingDim: Int = 192,
)

/**
 * Pure-JVM tensor packing helpers for `turbo/frame_q8.onnx` matching the verified Netron graph:
 * - Column `0` (`text_token`): IDs in `0..textVocab-1`, text pad = `0` (NEVER `1024`).
 * - Columns `1..16` (`audio_emb_0..15`): codebook IDs `0..1023`, audio pad = `1024`.
 */
internal object FusedPromptPacker {
  const val ROW_WIDTH = 17
  const val AUDIO_PAD_TOKEN = 1024
  const val TEXT_PAD_TOKEN = 0

  fun packPrefillRows(
    phoneIds: IntArray,
    refCodes: List<IntArray>?,
    nVq: Int = 16,
    textVocabSize: Int = 419,
    defaultStyleId: Int = 16,
    tps: Int = 3,
    tpe: Int = 4,
    refSlot: Int = 7,
    audioPad: Int = AUDIO_PAD_TOKEN,
    audioVocab: Int = 1024,
  ): LongArray {
    val width = nVq + 1
    val textLen = 2 + phoneIds.size + 1
    val refLen = refCodes?.size ?: 0
    val totalRows = textLen + refLen
    val out = LongArray(totalRows * width)
    val maxTextId = (textVocabSize - 1).coerceAtLeast(0)

    for (r in 0 until textLen) {
      val base = r * width
      val rawText = when {
        r == 0 -> defaultStyleId
        r == 1 -> tps
        r < textLen - 1 -> phoneIds[r - 2]
        else -> tpe
      }
      out[base] = rawText.coerceIn(TEXT_PAD_TOKEN, maxTextId).toLong()
      for (c in 1 until width) out[base + c] = audioPad.toLong()
    }

    if (refCodes != null) {
      val safeRefSlot = refSlot.coerceIn(TEXT_PAD_TOKEN, maxTextId).toLong()
      for (i in refCodes.indices) {
        val base = (textLen + i) * width
        out[base] = safeRefSlot
        val rc = refCodes[i]
        for (ch in 0 until nVq) {
          val code = if (ch < rc.size) rc[ch] else audioPad
          out[base + 1 + ch] = if (code in 0 until audioVocab) code.toLong() else audioPad.toLong()
        }
      }
    }
    return out
  }

  fun packDecodeStepRow(
    prevCodes: IntArray,
    sgsTokenId: Int = 5,
    nVq: Int = 16,
    textVocabSize: Int = 419,
    audioPad: Int = AUDIO_PAD_TOKEN,
    audioVocab: Int = 1024,
  ): LongArray {
    val width = nVq + 1
    val out = LongArray(width)
    out[0] = sgsTokenId.coerceIn(TEXT_PAD_TOKEN, (textVocabSize - 1).coerceAtLeast(0)).toLong()
    for (ch in 0 until nVq) {
      val code = if (ch < prevCodes.size) prevCodes[ch] else audioPad
      out[1 + ch] = if (code in 0 until audioVocab) code.toLong() else audioPad.toLong()
    }
    return out
  }

  fun buildRepMask(
    history: RepetitionHistory?,
    nVq: Int = 16,
    audioVocab: Int = 1024,
    out: FloatArray = FloatArray(nVq * audioVocab),
  ): FloatArray {
    out.fill(0f)
    if (history == null) return out
    for (ch in 0 until nVq) {
      val base = ch * audioVocab
      for (code in history[ch].uniqueCodes()) {
        if (code in 0 until audioVocab) {
          out[base + code] = 1.0f
        }
      }
    }
    return out
  }
}

/**
 * Single-call-per-frame ONNX Runtime engine for `khanhphan/sonabooks-vieneu-onnx` (`turbo/frame_q8.onnx`).
 *
 * Verified contract:
 * - Reads ONLY `xvec_*` from `vieneu_v3_heads.npz` (skips the ~50 MB `audio_emb` table).
 * - External data shards `frame_q8.data0..data4` stay beside `frame_q8.onnx`.
 * - Inputs: `rows [1,S,17] int64`, `anchor [768] f32`, `rep_mask [16,1024] f32`,
 *   `uniforms [16] f32`, `seqlens_k [1] int32`, `total_seq_len scalar int32`,
 *   `past_key_0..11`/`past_value_0..11 [1,4,P,64] f32`.
 * - Outputs: `codes [16] int64`, `text_token [1] int64` (`6` = EOS), `last_hidden`,
 *   `present_key_0..11`/`present_value_0..11`.
 */
class VieNeuTurboFusedOnnxEngine(
  private val modelDir: File,
  private val numThreads: Int = 4,
  private val allowSpinning: Boolean = true,
  private val avoidPrimeCore: Boolean = false,
  private val appContext: Context? = null,
) : VieNeuTurboInferenceEngine {

  companion object {
    const val FUSED_MODEL_FILE = "frame_q8.onnx"
    private const val TAG = "VieNeuTurboFused"
    private val XVEC_KEYS = setOf("xvec_w", "xvec_b", "xvec_ln_w", "xvec_ln_b", "xvec_ln_eps")
    private val json = Json { ignoreUnknownKeys = true }

    fun hasFusedModel(modelDir: File): Boolean {
      val model = File(modelDir, FUSED_MODEL_FILE)
      return model.isFile && model.length() > 4096L
    }
  }

  private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
  private val epConfig = VieNeuOrtSessionConfig.create(
    numThreads = numThreads,
    allowSpinning = allowSpinning,
    useOrtDirectBytes = true,
    preferXnnpack = true,
  )
  private val sessionOptions: OrtSession.SessionOptions = epConfig.options
  private val mossThreads: Int = minOf(numThreads.coerceAtLeast(1), 2)
  private val qnnMossDir: File = File(modelDir, ".qnn_cache")
  private val mossEpConfig: VieNeuOrtSessionConfig.ActiveEpConfig
  private val mossSessionOptions: OrtSession.SessionOptions

  private val prefixDiskDir = File(modelDir, ".prefix_cache")
  private val anchorCache = VoicePrefixCache<Int, FloatArray>(maxEntries = 16)
  private val inferenceLock = Any()
  private val cancelFlag = java.util.concurrent.atomic.AtomicBoolean(false)
  @Volatile private var released = false
  private var adpfSession: AdpfHintSession = AdpfHintSession.NOOP
  private var adpfTid: Int = -1

  private val config: VieNeuFusedConfig
  override val sampleRate: Int
  override val backendSummary: String
  private val nVq: Int
  private val hiddenSize: Int
  private val numLayers: Int
  private val numKvHeads: Int
  private val headDim: Int
  private val audioPad: Int
  private val audioVocab: Int
  private val textVocab: Int
  private val tps: Int
  private val tpe: Int
  private val sgs: Int
  private val eosSpeech: Int
  private val refSlot: Int
  private val defaultStyleId: Int
  private val useSpeakerEmbedding: Boolean
  private val spkDim: Int

  private val xvecW: FloatArray?
  private val xvecB: FloatArray?
  private val xvecLnW: FloatArray?
  private val xvecLnB: FloatArray?
  private val xvecLnEps: Float

  private val tokenizer: VieNeuTurboTokenizer
  private val sessFrame: OrtSession
  private val moss: MossCodecRunner
  val loadedVoices: LoadedTurboVoices

  init {
    val configFile = File(modelDir, "config.json")
    config = if (configFile.isFile) {
      json.decodeFromString<VieNeuFusedConfig>(configFile.readText(Charsets.UTF_8))
    } else {
      VieNeuFusedConfig()
    }
    sampleRate = config.audioSampleRate.coerceAtLeast(VieNeuTurboOnnxEngine.SAMPLE_RATE)
    nVq = config.nVq.coerceAtLeast(1)
    hiddenSize = config.hiddenSize.coerceAtLeast(1)
    numKvHeads = config.numKvHeads.coerceAtLeast(1)
    headDim = config.headDim.coerceAtLeast(1)
    audioPad = config.audioPadTokenId
    audioVocab = config.audioVocabSize.coerceAtLeast(1)
    textVocab = config.textVocabSize.coerceAtLeast(1)
    tps = config.textPromptStartTokenId
    tpe = config.textPromptEndTokenId
    sgs = config.speechGenerationStartTokenId
    eosSpeech = config.speechGenerationEndTokenId
    refSlot = config.audioRefSlotTokenId
    defaultStyleId = config.defaultStyleTokenId
    useSpeakerEmbedding = config.useSpeakerEmbedding
    spkDim = config.speakerEmbeddingDim.coerceAtLeast(1)

    // Load ONLY xvec_* (~0.6 MB), never allocating the 50 MB audio_emb table.
    val headsFile = File(modelDir, "vieneu_v3_heads.npz")
    val npz = if (useSpeakerEmbedding && headsFile.isFile && headsFile.length() > 4096L) {
      runCatching { NpzArchive.readFloatArraysByKeys(headsFile, XVEC_KEYS) }.getOrDefault(emptyMap())
    } else {
      emptyMap()
    }
    xvecW = npz["xvec_w"]?.data
    xvecB = npz["xvec_b"]?.data
    xvecLnW = npz["xvec_ln_w"]?.data
    xvecLnB = npz["xvec_ln_b"]?.data
    xvecLnEps = npz["xvec_ln_eps"]?.data?.firstOrNull() ?: 1e-5f

    tokenizer = VieNeuTurboTokenizer.fromFileOrBundled(File(modelDir, "tokenizer.json"))
    val frameFile = File(modelDir, FUSED_MODEL_FILE)
    require(frameFile.isFile && frameFile.length() > 4096L) {
      "Thiếu tệp $FUSED_MODEL_FILE trong thư mục VieNeu Turbo Fused Q8."
    }
    sessFrame = env.createSession(frameFile.absolutePath, sessionOptions)
    val detectedLayers = sessFrame.inputNames.count { it.startsWith("past_key_") }
    numLayers = if (detectedLayers > 0) detectedLayers else config.numHiddenLayers.coerceAtLeast(1)

    val (mEp, mRunner) = initMossWithQnnFallback()
    mossEpConfig = mEp
    mossSessionOptions = mEp.options
    moss = mRunner
    backendSummary = "ONNX FUSED-Q8 · ${epConfig.providerLabel} · MOSS ${moss.codecVariantLabel} (${mossEpConfig.providerLabel}) 48kHz"

    loadedVoices = VieNeuVoiceStore.loadTurboPresets(File(modelDir, "voices_v3_turbo.json"))
  }

  override fun resetCancel() {
    cancelFlag.set(false)
  }

  override fun cancel() {
    cancelFlag.set(true)
  }

  override fun resolvePresetVoice(presetKey: String?, speakerIdFallback: Int): VieNeuTurboVoiceData {
    val resolvedName = loadedVoices.resolveName(presetKey)
    if (resolvedName != null) {
      loadedVoices.voices[resolvedName]?.let { return it }
    }
    val ordered = loadedVoices.sortedEntries()
    if (ordered.isNotEmpty() && speakerIdFallback in ordered.indices) {
      return ordered[speakerIdFallback]
    }
    loadedVoices.defaultVoice?.let { loadedVoices.voices[it] }?.let { return it }
    return ordered.firstOrNull()
      ?: error("Không tìm thấy preset giọng đọc trong voices_v3_turbo.json.")
  }

  override fun infer(
    phonemes: String,
    voice: VieNeuTurboVoiceData,
    useRefCodes: Boolean,
    temperature: Float,
    topK: Int,
    topP: Float,
    repetitionPenalty: Float,
    repetitionWindow: Int,
    maxNewFrames: Int,
    frameCap: Boolean,
    speed: Float,
    seed: Long,
  ): FloatArray = synchronized(inferenceLock) {
    check(!released) { "VieNeuTurboFusedOnnxEngine đã bị giải phóng." }
    if (cancelFlag.get()) throw InterruptedException("Cancelled")
    if (phonemes.isBlank()) return@synchronized FloatArray(0)

    val effectiveCap = if (frameCap) {
      minOf(maxNewFrames, VieNeuTurboUtils.maxExpectedFrames(phonemes)).coerceAtLeast(1)
    } else {
      maxNewFrames.coerceAtLeast(1)
    }
    if (NativeNexoBridge.isLoaded()) {
      runCatching { NativeNexoBridge.nativePinCores(numThreads, avoidPrimeCore) }
    }
    val myTid = runCatching { Process.myTid() }.getOrDefault(-1)
    if (myTid > 0 && myTid != adpfTid && appContext != null) {
      runCatching { adpfSession.close() }
      adpfSession = AdpfHintSession.create(appContext, intArrayOf(myTid), 80_000_000L)
      adpfTid = myTid
    }

    val anchor = getOrComputeAnchor(voice.speakerEmb)
    val phoneIds = tokenizer.encode(phonemes)
    val cleanRefCodes = if (useRefCodes) VieNeuTurboUtils.stripEncoderPadFrame(voice.codes) else null
    val prefillRows = FusedPromptPacker.packPrefillRows(
      phoneIds = phoneIds,
      refCodes = cleanRefCodes,
      nVq = nVq,
      textVocabSize = textVocab,
      defaultStyleId = defaultStyleId,
      tps = tps,
      tpe = tpe,
      refSlot = refSlot,
      audioPad = audioPad,
      audioVocab = audioVocab,
    )
    val promptLen = prefillRows.size / (nVq + 1)
    val useRep = kotlin.math.abs(repetitionPenalty - 1.0f) > 1e-6f

    return@synchronized AdpfHintSession.withThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE) {
      var bestFrames = generateFramesOnce(prefillRows, promptLen, anchor, effectiveCap, useRep, repetitionWindow, Random(seed))
      var tries = 0
      while (frameCap && bestFrames.isNotEmpty() && tries < VieNeuTurboUtils.BABBLE_MAX_RETRIES) {
        val preCheck = VieNeuTurboUtils.babbleSuspectFromCodes(phonemes, effectiveCap, bestFrames.size) ?: break
        if (!preCheck.suspect || cancelFlag.get()) break
        tries++
        val cand = generateFramesOnce(prefillRows, promptLen, anchor, effectiveCap, useRep, repetitionWindow, Random(seed + tries * 7919L))
        if (cand.isNotEmpty() && cand.size < bestFrames.size) {
          bestFrames = cand
        }
      }
      if (bestFrames.isEmpty()) return@withThreadPriority FloatArray(0)
      val wav = moss.decodeCodes(bestFrames, nVq)
      for (i in wav.indices) wav[i] = wav[i].coerceIn(-1f, 1f)
      val trimmed = VieNeuAudioDsp.trimAndFade(wav, sampleRate)
      if (kotlin.math.abs(speed - 1.0f) >= 0.02f) {
        VieNeuAudioDsp.timeStretch(trimmed, sampleRate, speed)
      } else {
        trimmed
      }
    }
  }

  private fun generateFramesOnce(
    prefillRows: LongArray,
    promptLen: Int,
    anchor: FloatArray,
    maxFrames: Int,
    useRep: Boolean,
    repWindow: Int,
    rng: Random,
  ): List<IntArray> {
    val hist = if (useRep) RepetitionHistory(nVq, repWindow) else null
    val repMask = FloatArray(nVq * audioVocab)
    val uniforms = FloatArray(nVq)
    val seqlensKArr = IntArray(1)
    val totalSeqArr = IntArray(1)
    val emptyKvShape = longArrayOf(1L, numKvHeads.toLong(), 0L, headDim.toLong())
    val emptyKvFloat = FloatArray(0)
    val frames = ArrayList<IntArray>(minOf(maxFrames, 128))
    val pastK = arrayOfNulls<OnnxTensor>(numLayers)
    val pastV = arrayOfNulls<OnnxTensor>(numLayers)
    var prevResult: OrtSession.Result? = null
    val anchorT = OnnxTensor.createTensor(env, FloatBuffer.wrap(anchor), longArrayOf(hiddenSize.toLong()))

    try {
      var curRows = prefillRows
      var curSeqLen = promptLen
      var totalLen = 0
      for (step in 0 until maxFrames) {
        if (cancelFlag.get()) throw InterruptedException("Cancelled")
        val frameStart = AdpfHintSession.monotonicNanos()
        totalLen += curSeqLen
        seqlensKArr[0] = (totalLen - 1).coerceAtLeast(0)
        totalSeqArr[0] = totalLen
        FusedPromptPacker.buildRepMask(hist, nVq, audioVocab, repMask)
        for (ch in 0 until nVq) uniforms[ch] = rng.nextFloat()

        val oldRes = prevResult
        var newRes: OrtSession.Result? = null
        val created = ArrayList<OnnxTensor>(5 + if (oldRes == null) numLayers * 2 else 0)
        try {
          val feeds = LinkedHashMap<String, OnnxTensor>(6 + numLayers * 2)
          val rowsT = OnnxTensor.createTensor(env, LongBuffer.wrap(curRows), longArrayOf(1L, curSeqLen.toLong(), (nVq + 1).toLong()))
          val repT = OnnxTensor.createTensor(env, FloatBuffer.wrap(repMask), longArrayOf(nVq.toLong(), audioVocab.toLong()))
          val uniT = OnnxTensor.createTensor(env, FloatBuffer.wrap(uniforms), longArrayOf(nVq.toLong()))
          val seqKT = OnnxTensor.createTensor(env, IntBuffer.wrap(seqlensKArr), longArrayOf(1L))
          val totT = OnnxTensor.createTensor(env, IntBuffer.wrap(totalSeqArr), longArrayOf()) // 0-D scalar int32
          created.add(rowsT); created.add(repT); created.add(uniT); created.add(seqKT); created.add(totT)

          feeds["rows"] = rowsT
          feeds["anchor"] = anchorT
          feeds["rep_mask"] = repT
          feeds["uniforms"] = uniT
          feeds["seqlens_k"] = seqKT
          feeds["total_seq_len"] = totT

          for (i in 0 until numLayers) {
            if (oldRes == null) {
              val pk = OnnxTensor.createTensor(env, FloatBuffer.wrap(emptyKvFloat), emptyKvShape)
              val pv = OnnxTensor.createTensor(env, FloatBuffer.wrap(emptyKvFloat), emptyKvShape)
              created.add(pk); created.add(pv)
              feeds["past_key_$i"] = pk
              feeds["past_value_$i"] = pv
            } else {
              feeds["past_key_$i"] = pastK[i]!!
              feeds["past_value_$i"] = pastV[i]!!
            }
          }

          newRes = sessFrame.run(feeds)
          val codesT = (newRes["codes"].orElse(null) as? OnnxTensor) ?: (newRes[0] as OnnxTensor)
          val codesLong = LongArray(nVq)
          codesT.longBuffer.get(codesLong)
          val frameCodes = IntArray(nVq) { ch -> codesLong[ch].toInt() }
          frames.add(frameCodes)
          if (hist != null) {
            for (ch in 0 until nVq) hist[ch].add(frameCodes[ch])
          }

          val textT = (newRes["text_token"].orElse(null) as? OnnxTensor) ?: (newRes[1] as OnnxTensor)
          val textTok = textT.longBuffer.get(0).toInt()
          for (i in 0 until numLayers) {
            pastK[i] = newRes["present_key_$i"].orElse(null) as? OnnxTensor
            pastV[i] = newRes["present_value_$i"].orElse(null) as? OnnxTensor
          }
          prevResult = newRes
          newRes = null

          adpfSession.reportWorkDurationNanos(AdpfHintSession.monotonicNanos() - frameStart)
          if (textTok == eosSpeech || step == maxFrames - 1) break
          curRows = FusedPromptPacker.packDecodeStepRow(frameCodes, sgs, nVq, textVocab, audioPad, audioVocab)
          curSeqLen = 1
        } catch (t: Throwable) {
          runCatching { newRes?.close() }
          throw t
        } finally {
          for (t in created) runCatching { t.close() }
          runCatching { oldRes?.close() }
        }
      }
    } finally {
      val tail = prevResult
      prevResult = null
      runCatching { tail?.close() }
      runCatching { anchorT.close() }
    }
    return frames
  }

  private fun getOrComputeAnchor(speakerEmb: FloatArray): FloatArray {
    val key = speakerEmb.contentHashCode()
    return anchorCache.getOrPut(key) {
      val diskFile = VoicePrefixDiskCache.cacheFile(prefixDiskDir, key, speakerEmb.size, 0, 0, false, hiddenSize)
      val cached = VoicePrefixDiskCache.read(diskFile, hiddenSize, 0)?.anchor
      if (cached != null) return@getOrPut cached
      val computed = if (useSpeakerEmbedding && xvecW != null && xvecB != null && xvecLnW != null && xvecLnB != null) {
        VieNeuTurboUtils.speakerAnchor(speakerEmb, xvecW, xvecB, xvecLnW, xvecLnB, xvecLnEps, hiddenSize, spkDim)
      } else {
        FloatArray(hiddenSize)
      }
      VoicePrefixDiskCache.write(diskFile, VoicePrefixDiskCache.Entry(computed, 0, null))
      computed
    }
  }

  private fun initMossWithQnnFallback(): Pair<VieNeuOrtSessionConfig.ActiveEpConfig, MossCodecRunner> {
    val qnn = QnnRuntimeHelper.detectBackend(appContext)
    if (qnn != null) {
      QnnRuntimeHelper.ensureAdspLibraryPath(qnn.nativeLibDir)
      qnnMossDir.mkdirs()
      val ctxFile = File(qnnMossDir, "moss_decode_step_ctx.onnx")
      val qnnEp = VieNeuOrtSessionConfig.create(
        numThreads = mossThreads,
        allowSpinning = false,
        useOrtDirectBytes = true,
        preferXnnpack = true,
        preferQnn = true,
        qnnBackendPath = qnn.backendPath,
        qnnIsHtp = qnn.isHtp,
        qnnContextFilePath = ctxFile.absolutePath,
        qnnPerformanceMode = if (avoidPrimeCore) {
          QnnRuntimeHelper.DEFAULT_HTP_PERFORMANCE_MODE
        } else {
          QnnRuntimeHelper.BURST_HTP_PERFORMANCE_MODE
        },
        qnnEnableFp16 = true,
      )
      if (qnnEp.providerLabel.startsWith("QNN-")) {
        val runner = runCatching { MossCodecRunner(modelDir, env, qnnEp.options) }
          .onFailure { err ->
            Log.w(TAG, "MOSS QNN init failed (${err.message}); falling back to CPU+XNNPACK.")
            if (ctxFile.isFile && ctxFile.length() < 4096L) runCatching { ctxFile.delete() }
            runCatching { qnnEp.options.close() }
          }.getOrNull()
        if (runner != null) return qnnEp to runner
      } else {
        runCatching { qnnEp.options.close() }
      }
    }
    val cpuEp = VieNeuOrtSessionConfig.create(
      numThreads = mossThreads,
      allowSpinning = false,
      useOrtDirectBytes = true,
      preferXnnpack = true,
    )
    return cpuEp to MossCodecRunner(modelDir, env, cpuEp.options)
  }

  override fun release() {
    if (released) return
    released = true
    cancelFlag.set(true)
    synchronized(inferenceLock) {
      runCatching { adpfSession.close() }
      adpfSession = AdpfHintSession.NOOP
      runCatching { moss.close() }
      runCatching { sessFrame.close() }
      runCatching { mossSessionOptions.close() }
      runCatching { sessionOptions.close() }
    }
  }
}
