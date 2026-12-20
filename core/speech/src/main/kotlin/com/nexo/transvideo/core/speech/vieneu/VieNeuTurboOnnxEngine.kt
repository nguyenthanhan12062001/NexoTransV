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
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class VieNeuTurboConfig(
  @SerialName("n_vq") val nVq: Int = 16,
  @SerialName("hidden_size") val hiddenSize: Int = 768,
  @SerialName("num_hidden_layers") val numHiddenLayers: Int = 12,
  @SerialName("num_key_value_heads") val numKvHeads: Int = 4,
  @SerialName("head_dim") val headDim: Int = 64,
  @SerialName("local_num_hidden_layers") val localNumHiddenLayers: Int = 1,
  @SerialName("local_num_attention_heads") val localNumAttentionHeads: Int = 8,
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
  @SerialName("speaker_encoder_filename") val speakerEncoderFilename: String = "speaker_encoder.onnx",
)

/**
 * Pure Kotlin + ONNX Runtime CPU engine for **VieNeu-TTS v3 Turbo 48 kHz (FP32)**:
 * - Runs `vieneu_prefill.onnx`, `vieneu_decode_step.onnx`, and `vieneu_acoustic_cached.onnx`
 *   using file-path sessions so ORT maps `vieneu_backbone_shared.data` directly.
 * - Executes embeddings, speaker anchor projection (`Linear + LayerNorm`), top-k/top-p sampling
 *   with sliding-window `RepetitionHistory`, frame capping, and babble-guard retries in Kotlin.
 * - Decodes 16-VQ acoustic codes via [MossCodecRunner] (`decode_step` 25-frame streaming windows).
 * - Supports both the 25 curated presets (`voices_v3_turbo.json`) and offline Voice Cloning.
 */
class VieNeuTurboOnnxEngine(
  private val modelDir: File,
  numThreads: Int = 4,
) {
  companion object {
    const val SAMPLE_RATE = 48_000
    const val MAX_REF_SECONDS = 8.0f
    const val DEFAULT_TEMPERATURE = 0.8f
    const val DEFAULT_TOP_K = 25
    const val DEFAULT_TOP_P = 0.95f
    const val DEFAULT_REP_PENALTY = 1.2f
    const val DEFAULT_MAX_NEW_FRAMES = 300
    private const val TAG = "VieNeuTurboOnnx"
    private val json = Json { ignoreUnknownKeys = true }
  }

  private class TensorBuf(
    val data: FloatArray,
    val shape: LongArray,
  )

  private data class VoicePrefixKey(
    val spkHash: Int,
    val spkSize: Int,
    val refHash: Int,
    val refCount: Int,
    val useRefCodes: Boolean,
  )

  private class CachedVoicePrefix(
    val anchor: FloatArray?,
    val refRows: Array<IntArray>?,
    val refEmbeds: FloatArray?,
  )

  private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
  private val epConfig: VieNeuOrtSessionConfig.ActiveEpConfig = VieNeuOrtSessionConfig.create(
    numThreads = numThreads,
    allowSpinning = true,
    useOrtDirectBytes = true,
    preferXnnpack = true,
  )
  private val sessionOptions: OrtSession.SessionOptions = epConfig.options
  private val voicePrefixCache = VoicePrefixCache<VoicePrefixKey, CachedVoicePrefix>(maxEntries = 8)
  val backendSummary: String

  private val inferenceLock = Any()
  private val cancelFlag = AtomicBoolean(false)
  @Volatile private var released = false

  private val config: VieNeuTurboConfig
  val sampleRate: Int
  private val nVq: Int
  private val hiddenSize: Int
  private val numLayers: Int
  private val localLayers: Int
  private val localHeads: Int
  private val localHeadDim: Int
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
  private val speakerEncoderFilename: String

  private val textEmb: FloatArray // [textVocab * hiddenSize]
  private val audioEmb: FloatArray // [nVq * audioVocab * hiddenSize]
  private val xvecW: FloatArray?
  private val xvecB: FloatArray?
  private val xvecLnW: FloatArray?
  private val xvecLnB: FloatArray?
  private val xvecLnEps: Float

  private val tokenizer: VieNeuTurboTokenizer
  private val sessPre: OrtSession
  private val sessDec: OrtSession
  private val sessAc: OrtSession
  private val moss: MossCodecRunner

  val loadedVoices: LoadedTurboVoices

  init {
    val configFile = File(modelDir, "config.json")
    require(configFile.isFile) { "Thiếu tệp config.json trong thư mục VieNeu Turbo ONNX." }
    config = json.decodeFromString<VieNeuTurboConfig>(configFile.readText(Charsets.UTF_8))

    sampleRate = config.audioSampleRate.coerceAtLeast(SAMPLE_RATE)
    nVq = config.nVq.coerceAtLeast(1)
    hiddenSize = config.hiddenSize.coerceAtLeast(1)
    audioPad = config.audioPadTokenId
    tps = config.textPromptStartTokenId
    tpe = config.textPromptEndTokenId
    sgs = config.speechGenerationStartTokenId
    eosSpeech = config.speechGenerationEndTokenId
    refSlot = config.audioRefSlotTokenId
    defaultStyleId = config.defaultStyleTokenId
    useSpeakerEmbedding = config.useSpeakerEmbedding
    spkDim = config.speakerEmbeddingDim.coerceAtLeast(1)
    speakerEncoderFilename = config.speakerEncoderFilename.ifBlank { "speaker_encoder.onnx" }

    val headsFile = File(modelDir, "vieneu_v3_heads.npz")
    require(headsFile.isFile && headsFile.length() > 4096L) {
      "Thiếu tệp trọng số vieneu_v3_heads.npz trong thư mục VieNeu Turbo ONNX."
    }
    val npz = NpzArchive.readFloatArrays(headsFile)
    textEmb = npz["text_emb"]?.data
      ?: error("vieneu_v3_heads.npz thiếu mảng text_emb.")
    audioEmb = npz["audio_emb"]?.data
      ?: error("vieneu_v3_heads.npz thiếu mảng audio_emb.")

    textVocab = (textEmb.size / hiddenSize).coerceAtLeast(config.textVocabSize)
    audioVocab = (audioEmb.size / (nVq * hiddenSize)).coerceAtLeast(config.audioVocabSize)

    if (useSpeakerEmbedding && npz.containsKey("xvec_w")) {
      xvecW = npz["xvec_w"]?.data
      xvecB = npz["xvec_b"]?.data
      xvecLnW = npz["xvec_ln_w"]?.data
      xvecLnB = npz["xvec_ln_b"]?.data
      xvecLnEps = npz["xvec_ln_eps"]?.data?.firstOrNull() ?: 1e-5f
    } else {
      xvecW = null
      xvecB = null
      xvecLnW = null
      xvecLnB = null
      xvecLnEps = 1e-5f
    }

    val tokFile = File(modelDir, "tokenizer.json")
    tokenizer = VieNeuTurboTokenizer.fromFileOrBundled(tokFile)

    val preFile = VieNeuModelFiles.resolveVariant(modelDir, "vieneu_prefill")
    val decFile = VieNeuModelFiles.resolveVariant(modelDir, "vieneu_decode_step")
    val acFile = VieNeuModelFiles.resolveVariant(modelDir, "vieneu_acoustic_cached")
    val sharedData = File(modelDir, "vieneu_backbone_shared.data")
    val usesOrt = preFile != null && VieNeuModelFiles.isOrtFormat(preFile)
    require(preFile != null && decFile != null && acFile != null && (usesOrt || sharedData.isFile)) {
      "Thiếu mô hình ONNX cốt lõi của VieNeu Turbo (prefill/decode_step/acoustic_cached/shared.data)."
    }

    // Load all sessions strictly from absolute path so ORT finds `.data` sidecars on disk.
    sessPre = env.createSession(preFile.absolutePath, sessionOptions)
    sessDec = env.createSession(decFile.absolutePath, sessionOptions)
    sessAc = env.createSession(acFile.absolutePath, sessionOptions)
    moss = MossCodecRunner(modelDir, env, sessionOptions)
    backendSummary = "ONNX ${VieNeuModelFiles.variantLabel(decFile)} · ${epConfig.providerLabel} · MOSS ${moss.codecVariantLabel} 48kHz"

    val detectedDecLayers = sessDec.inputNames.count { it.startsWith("past_k_") }
    numLayers = if (detectedDecLayers > 0) detectedDecLayers else config.numHiddenLayers.coerceAtLeast(1)

    val detectedAcLayers = sessAc.inputNames.count { it.startsWith("past_k_") }
    localLayers = if (detectedAcLayers > 0) detectedAcLayers else config.localNumHiddenLayers.coerceAtLeast(1)
    localHeads = config.localNumAttentionHeads.coerceAtLeast(1)
    localHeadDim = hiddenSize / localHeads

    val voicesFile = File(modelDir, "voices_v3_turbo.json")
    loadedVoices = VieNeuVoiceStore.loadTurboPresets(voicesFile)
  }

  fun resetCancel() {
    cancelFlag.set(false)
  }

  fun cancel() {
    cancelFlag.set(true)
  }

  fun resolvePresetVoice(presetKey: String?, speakerIdFallback: Int): VieNeuTurboVoiceData {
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

  /**
   * Offline Voice Cloning enrollment for VieNeu v3 Turbo 48 kHz:
   * trims/caps reference to `8.0 s` -> optional `denoiser.onnx` @ 44.1 kHz ->
   * lazy `speaker_encoder.onnx` 192-d x-vector -> MOSS `encode.onnx` `(T, 16)` codes.
   */
  fun prepareReference(
    decoded: DecodedMonoAudio,
    denoise: Boolean = true,
    useRefCodes: Boolean = true,
    maxSeconds: Float = MAX_REF_SECONDS,
  ): Pair<FloatArray, List<IntArray>?> = synchronized(inferenceLock) {
    check(!released) { "VieNeuTurboOnnxEngine đã bị giải phóng." }

    var wav = VieNeuAudioDsp.trimEdgeSilence(decoded.samples, decoded.sampleRate, topDb = 30f)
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
        Log.w(TAG, "Denoiser skipped: ${err.message}", err)
      }
    }

    var spkSess: OrtSession? = null
    val speakerEmb: FloatArray = try {
      val spkFile = File(modelDir, speakerEncoderFilename)
      require(spkFile.isFile && spkFile.length() > 4096L) {
        "Thiếu tệp $speakerEncoderFilename để nhân bản giọng VieNeu Turbo."
      }
      val (fbankFlat, nFbankFrames) = KaldiFbank.extractSpeakerFbank(wav, sr, meanNorm = true)
      spkSess = env.createSession(spkFile.absolutePath, sessionOptions)
      val spkInName = spkSess.inputNames.firstOrNull() ?: "input"
      val emb = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(fbankFlat),
        longArrayOf(1L, nFbankFrames.toLong(), KaldiFbank.NUM_MELS.toLong()),
      ).use { inT ->
        spkSess.run(mapOf(spkInName to inT)).use { res ->
          readFloats(res[0] as OnnxTensor)
        }
      }
      require(emb.size == spkDim) { "Speaker embedding không hợp lệ: ${emb.size} != $spkDim" }
      emb
    } finally {
      runCatching { spkSess?.close() }
    }

    val rawCodes = if (useRefCodes) {
      moss.encodeReferenceAudio(wav, sr, nVq)
    } else {
      null
    }
    val refCodes = VieNeuTurboUtils.stripEncoderPadFrame(rawCodes)
    return@synchronized speakerEmb to refCodes
  }

  fun infer(
    phonemes: String,
    voice: VieNeuTurboVoiceData,
    useRefCodes: Boolean = true,
    temperature: Float = DEFAULT_TEMPERATURE,
    topK: Int = DEFAULT_TOP_K,
    topP: Float = DEFAULT_TOP_P,
    repetitionPenalty: Float = DEFAULT_REP_PENALTY,
    repetitionWindow: Int = RepetitionHistory.DEFAULT_REP_WINDOW,
    maxNewFrames: Int = DEFAULT_MAX_NEW_FRAMES,
    frameCap: Boolean = true,
    speed: Float = 1.0f,
    seed: Long = 1234L,
  ): FloatArray = synchronized(inferenceLock) {
    check(!released) { "VieNeuTurboOnnxEngine đã bị giải phóng." }
    if (cancelFlag.get()) throw InterruptedException("Cancelled")
    if (phonemes.isBlank()) return@synchronized FloatArray(0)

    val effectiveCap = if (frameCap) {
      minOf(maxNewFrames, VieNeuTurboUtils.maxExpectedFrames(phonemes)).coerceAtLeast(1)
    } else {
      maxNewFrames.coerceAtLeast(1)
    }

    if (NativeNexoBridge.isLoaded()) {
      runCatching { NativeNexoBridge.nativePinBigCores(4) }
    }

    val cleanRefCodes = if (useRefCodes) VieNeuTurboUtils.stripEncoderPadFrame(voice.codes) else null
    val cachedPrefix = getOrBuildVoicePrefix(voice.speakerEmb, cleanRefCodes, useRefCodes)
    val anchor = cachedPrefix.anchor
    val textRows = buildTextRows(phonemes)
    val textEmbeds = embedRows(textRows, anchor)
    val refEmbeds = cachedPrefix.refEmbeds
    val refLen = cachedPrefix.refRows?.size ?: 0
    val tPrompt = textRows.size + refLen
    val promptEmbeds = if (refEmbeds != null && refEmbeds.isNotEmpty()) {
      FloatArray(tPrompt * hiddenSize).also { merged ->
        textEmbeds.copyInto(merged, 0)
        refEmbeds.copyInto(merged, textEmbeds.size)
      }
    } else {
      textEmbeds
    }

    fun generateWithOptionalPipelinedMoss(attemptSeed: Long): Pair<List<IntArray>, FloatArray> {
      val rng = Random(attemptSeed)
      val streamDecoder = if (moss.supportsStreamingDecode) moss.openStreamDecoder() else null
      if (streamDecoder == null) {
        val frames = generateFramesOnce(
          promptEmbeds = promptEmbeds,
          tPrompt = tPrompt,
          anchor = anchor,
          maxFrames = effectiveCap,
          temperature = temperature,
          topK = topK,
          topP = topP,
          repPen = repetitionPenalty,
          repWindow = repetitionWindow,
          rng = rng,
          onWindowReady = null,
        )
        return frames to if (frames.isEmpty()) FloatArray(0) else moss.decodeCodes(frames, nVq)
      }

      // Producer-consumer pipeline: decode each 25-frame window on a background worker while the
      // backbone generates the next window, overlapping MOSS decoding with AR generation.
      val poison = ArrayList<IntArray>(0)
      val queue = LinkedBlockingQueue<List<IntArray>>()
      val workerErr = AtomicReference<Throwable?>(null)
      val wavChunks = ArrayList<FloatArray>()
      var totalLen = 0
      val executor = Executors.newSingleThreadExecutor()
      val workerFuture = executor.submit {
        try {
          while (true) {
            val batch = queue.take()
            if (batch === poison) break
            if (cancelFlag.get()) continue
            val wav = streamDecoder.decodeNext(batch, nVq)
            if (wav.isNotEmpty()) {
              wavChunks.add(wav)
              totalLen += wav.size
            }
          }
        } catch (t: Throwable) {
          workerErr.compareAndSet(null, t)
        }
      }

      val frames = try {
        generateFramesOnce(
          promptEmbeds = promptEmbeds,
          tPrompt = tPrompt,
          anchor = anchor,
          maxFrames = effectiveCap,
          temperature = temperature,
          topK = topK,
          topP = topP,
          repPen = repetitionPenalty,
          repWindow = repetitionWindow,
          rng = rng,
          onWindowReady = { batch ->
            workerErr.get()?.let { throw it }
            queue.put(batch)
          },
        )
      } finally {
        queue.put(poison)
        runCatching { workerFuture.get() }
        executor.shutdownNow()
      }
      workerErr.get()?.let { throw it }
      if (frames.isEmpty() || totalLen == 0) return frames to FloatArray(0)
      val merged = FloatArray(totalLen)
      var cursor = 0
      for (c in wavChunks) {
        c.copyInto(merged, cursor)
        cursor += c.size
      }
      return frames to merged
    }

    var (bestFrames, bestWav) = generateWithOptionalPipelinedMoss(seed)
    if (bestFrames.isEmpty()) return@synchronized FloatArray(0)

    if (frameCap && bestWav.isNotEmpty()) {
      var bestEval = VieNeuTurboUtils.babbleSuspect(
        wav = bestWav,
        sr = sampleRate,
        phonemes = phonemes,
        capFrames = effectiveCap,
        nFrames = bestFrames.size,
      )
      var tries = 0
      while (bestEval.suspect && tries < VieNeuTurboUtils.BABBLE_MAX_RETRIES) {
        if (cancelFlag.get()) throw InterruptedException("Cancelled")
        tries++
        val (f2, w2) = generateWithOptionalPipelinedMoss(seed + tries * 7919L)
        if (f2.isEmpty()) continue
        val candEval = VieNeuTurboUtils.babbleSuspect(
          wav = w2,
          sr = sampleRate,
          phonemes = phonemes,
          capFrames = effectiveCap,
          nFrames = f2.size,
        )
        if (VieNeuTurboUtils.babblePrefer(candEval, bestEval)) {
          bestFrames = f2
          bestWav = w2
          bestEval = candEval
        }
      }
    }

    for (i in bestWav.indices) {
      bestWav[i] = bestWav[i].coerceIn(-1f, 1f)
    }
    val trimmed = VieNeuAudioDsp.trimAndFade(bestWav, sampleRate)
    return@synchronized if (kotlin.math.abs(speed - 1.0f) >= 0.02f) {
      VieNeuAudioDsp.timeStretch(trimmed, sampleRate, speed)
    } else {
      trimmed
    }
  }

  private fun computeSpeakerAnchor(speakerEmb: FloatArray): FloatArray? {
    if (!useSpeakerEmbedding) return null
    val w = xvecW ?: error("vieneu_v3_heads.npz thiếu xvec_w cho speaker anchor.")
    val b = xvecB ?: error("vieneu_v3_heads.npz thiếu xvec_b cho speaker anchor.")
    val lnW = xvecLnW ?: error("vieneu_v3_heads.npz thiếu xvec_ln_w cho speaker anchor.")
    val lnB = xvecLnB ?: error("vieneu_v3_heads.npz thiếu xvec_ln_b cho speaker anchor.")
    return VieNeuTurboUtils.speakerAnchor(
      speakerEmb = speakerEmb,
      xvecW = w,
      xvecB = b,
      lnW = lnW,
      lnB = lnB,
      lnEps = xvecLnEps,
      hiddenSize = hiddenSize,
      spkDim = spkDim,
    )
  }

  private fun getOrBuildVoicePrefix(
    speakerEmb: FloatArray,
    refCodes: List<IntArray>?,
    useRefCodes: Boolean,
  ): CachedVoicePrefix {
    val refHash = if (refCodes.isNullOrEmpty()) {
      0
    } else {
      var h = 1
      for (row in refCodes) h = 31 * h + row.contentHashCode()
      h
    }
    val key = VoicePrefixKey(
      spkHash = speakerEmb.contentHashCode(),
      spkSize = speakerEmb.size,
      refHash = refHash,
      refCount = refCodes?.size ?: 0,
      useRefCodes = useRefCodes,
    )
    return voicePrefixCache.getOrPut(key) {
      val anchor = computeSpeakerAnchor(speakerEmb)
      if (refCodes.isNullOrEmpty()) {
        CachedVoicePrefix(anchor = anchor, refRows = null, refEmbeds = null)
      } else {
        val refRows = Array(refCodes.size) { idx ->
          val row = IntArray(nVq + 1) { audioPad }
          row[0] = refSlot
          val rc = refCodes[idx]
          val copyCount = minOf(nVq, rc.size)
          for (ch in 0 until copyCount) row[ch + 1] = rc[ch]
          row
        }
        CachedVoicePrefix(
          anchor = anchor,
          refRows = refRows,
          refEmbeds = embedRows(refRows, anchor),
        )
      }
    }
  }

  private fun buildTextRows(phonemes: String): Array<IntArray> {
    val phoneIds = tokenizer.encode(phonemes)
    val textLen = 2 + phoneIds.size + 1
    return Array(textLen) { r ->
      val row = IntArray(nVq + 1) { audioPad }
      row[0] = when {
        r == 0 -> defaultStyleId
        r == 1 -> tps
        r < textLen - 1 -> phoneIds[r - 2]
        else -> tpe
      }
      row
    }
  }

  private fun embedRows(rows: Array<IntArray>, anchor: FloatArray?): FloatArray {
    val tLen = rows.size
    val out = FloatArray(tLen * hiddenSize)
    for (t in 0 until tLen) {
      val row = rows[t]
      val outBase = t * hiddenSize
      val txtId = row[0].coerceIn(0, textVocab - 1)
      textEmb.copyInto(out, outBase, txtId * hiddenSize, (txtId + 1) * hiddenSize)

      for (ch in 0 until nVq) {
        val code = row[ch + 1]
        if (code != audioPad && code in 0 until audioVocab) {
          val aBase = (ch * audioVocab + code) * hiddenSize
          for (h in 0 until hiddenSize) {
            out[outBase + h] += audioEmb[aBase + h]
          }
        }
      }
      if (anchor != null) {
        for (h in 0 until hiddenSize) {
          out[outBase + h] += anchor[h]
        }
      }
    }
    return out
  }

  private fun embedSingleTokenRow(textId: Int, codes: IntArray, anchor: FloatArray?, out: FloatArray) {
    val safeTxt = textId.coerceIn(0, textVocab - 1)
    textEmb.copyInto(out, 0, safeTxt * hiddenSize, (safeTxt + 1) * hiddenSize)
    for (ch in 0 until nVq) {
      val code = codes[ch]
      if (code != audioPad && code in 0 until audioVocab) {
        val aBase = (ch * audioVocab + code) * hiddenSize
        for (h in 0 until hiddenSize) {
          out[h] += audioEmb[aBase + h]
        }
      }
    }
    if (anchor != null) {
      for (h in 0 until hiddenSize) {
        out[h] += anchor[h]
      }
    }
  }

  private fun generateFramesOnce(
    promptEmbeds: FloatArray,
    tPrompt: Int,
    anchor: FloatArray?,
    maxFrames: Int,
    temperature: Float,
    topK: Int,
    topP: Float,
    repPen: Float,
    repWindow: Int,
    rng: Random,
    onWindowReady: ((List<IntArray>) -> Unit)?,
  ): List<IntArray> {
    if (cancelFlag.get()) throw InterruptedException("Cancelled")

    val pastK = ArrayList<TensorBuf>(numLayers)
    val pastV = ArrayList<TensorBuf>(numLayers)
    val hVec = FloatArray(hiddenSize)

    var preT: OnnxTensor? = null
    try {
      preT = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(promptEmbeds),
        longArrayOf(1L, tPrompt.toLong(), hiddenSize.toLong()),
      )
      sessPre.run(mapOf("inputs_embeds" to preT)).use { res ->
        val hiddenT = (res["hidden"].orElse(null) as? OnnxTensor) ?: (res[0] as OnnxTensor)
        val allHidden = readFloats(hiddenT)
        val lastOffset = (tPrompt - 1) * hiddenSize
        allHidden.copyInto(hVec, 0, lastOffset, lastOffset + hiddenSize)

        for (i in 0 until numLayers) {
          val kT = (res["present_k_$i"].orElse(null) as? OnnxTensor) ?: (res[1 + i] as OnnxTensor)
          val vT = (res["present_v_$i"].orElse(null) as? OnnxTensor) ?: (res[1 + numLayers + i] as OnnxTensor)
          pastK.add(readTensorBuf(kT))
          pastV.add(readTensorBuf(vT))
        }
      }
    } finally {
      runCatching { preT?.close() }
    }

    val useRep = kotlin.math.abs(repPen - 1.0f) > 1e-6f
    val hist = if (useRep) RepetitionHistory(nVq, repWindow) else null
    val frames = ArrayList<IntArray>(minOf(maxFrames, 128))
    val audioLogitsBuf = FloatArray(audioVocab)
    val singleEmbedBuf = FloatArray(hiddenSize)
    val sgsBase = sgs.coerceIn(0, textVocab - 1) * hiddenSize
    val emptyAcShape = longArrayOf(1L, localHeads.toLong(), 0L, localHeadDim.toLong())
    val emptyAcFloat = FloatArray(0)

    // Pre-allocated scratch collections & buffers reused across every frame/channel to curb GC churn.
    val decCreated = ArrayList<OnnxTensor>(2 + numLayers * 2)
    val decFeeds = LinkedHashMap<String, OnnxTensor>(2 + numLayers * 2)
    val decPosArr = LongArray(1)
    val acFirstEmb = FloatArray(2 * hiddenSize)
    val acSlot0 = FloatArray(hiddenSize)
    val acSlotHidden = FloatArray(hiddenSize)
    val acStepTok = FloatArray(hiddenSize)
    val acPosArr = LongArray(1)
    val acInitPosArr = longArrayOf(0L, 1L)
    val acCreated = ArrayList<OnnxTensor>(2 + localLayers * 2)
    val acFeeds = LinkedHashMap<String, OnnxTensor>(2 + localLayers * 2)
    val acPastK = ArrayList<TensorBuf>(localLayers)
    val acPastV = ArrayList<TensorBuf>(localLayers)

    var lastFlushed = 0
    val window = MossCodecRunner.DECODE_WINDOW

    for (t in 0 until maxFrames) {
      if (cancelFlag.get()) throw InterruptedException("Cancelled")

      val (codes, eos) = runAcousticFrame(
        condH = hVec,
        sgsEmbOffset = sgsBase,
        emptyAcFloat = emptyAcFloat,
        emptyAcShape = emptyAcShape,
        logitsBuf = audioLogitsBuf,
        temperature = temperature,
        topK = topK,
        topP = topP,
        repPen = repPen,
        hist = hist,
        rng = rng,
        firstEmb = acFirstEmb,
        slot0 = acSlot0,
        slotHidden = acSlotHidden,
        stepTok = acStepTok,
        posArr = acPosArr,
        initPosArr = acInitPosArr,
        createdTensors = acCreated,
        feeds = acFeeds,
        acPastK = acPastK,
        acPastV = acPastV,
      )
      frames.add(codes)
      if (onWindowReady != null && (frames.size - lastFlushed >= window)) {
        onWindowReady(ArrayList(frames.subList(lastFlushed, frames.size)))
        lastFlushed = frames.size
      }
      if (eos || t == maxFrames - 1) {
        break
      }

      embedSingleTokenRow(sgs, codes, anchor, singleEmbedBuf)

      decCreated.clear()
      decFeeds.clear()
      decPosArr[0] = (tPrompt + t).toLong()
      try {
        val embT = OnnxTensor.createTensor(
          env,
          FloatBuffer.wrap(singleEmbedBuf),
          longArrayOf(1L, 1L, hiddenSize.toLong()),
        )
        decCreated.add(embT)
        decFeeds["inputs_embeds"] = embT

        val posT = OnnxTensor.createTensor(
          env,
          LongBuffer.wrap(decPosArr),
          longArrayOf(1L, 1L),
        )
        decCreated.add(posT)
        decFeeds["position_ids"] = posT

        for (i in 0 until numLayers) {
          val kT = OnnxTensor.createTensor(env, FloatBuffer.wrap(pastK[i].data), pastK[i].shape)
          val vT = OnnxTensor.createTensor(env, FloatBuffer.wrap(pastV[i].data), pastV[i].shape)
          decCreated.add(kT)
          decCreated.add(vT)
          decFeeds["past_k_$i"] = kT
          decFeeds["past_v_$i"] = vT
        }

        sessDec.run(decFeeds).use { res ->
          val hiddenT = (res["hidden"].orElse(null) as? OnnxTensor) ?: (res[0] as OnnxTensor)
          hiddenT.floatBuffer.get(hVec, 0, hiddenSize)

          for (i in 0 until numLayers) {
            val kOut = (res["present_k_$i"].orElse(null) as? OnnxTensor) ?: (res[1 + i] as OnnxTensor)
            val vOut = (res["present_v_$i"].orElse(null) as? OnnxTensor) ?: (res[1 + numLayers + i] as OnnxTensor)
            pastK[i] = readTensorBuf(kOut)
            pastV[i] = readTensorBuf(vOut)
          }
        }
      } finally {
        for (tensor in decCreated) {
          runCatching { tensor.close() }
        }
      }
    }

    if (onWindowReady != null && lastFlushed < frames.size) {
      onWindowReady(ArrayList(frames.subList(lastFlushed, frames.size)))
    }
    return frames
  }

  private fun runAcousticFrame(
    condH: FloatArray,
    sgsEmbOffset: Int,
    emptyAcFloat: FloatArray,
    emptyAcShape: LongArray,
    logitsBuf: FloatArray,
    temperature: Float,
    topK: Int,
    topP: Float,
    repPen: Float,
    hist: RepetitionHistory?,
    rng: Random,
    firstEmb: FloatArray,
    slot0: FloatArray,
    slotHidden: FloatArray,
    stepTok: FloatArray,
    posArr: LongArray,
    initPosArr: LongArray,
    createdTensors: ArrayList<OnnxTensor>,
    feeds: LinkedHashMap<String, OnnxTensor>,
    acPastK: ArrayList<TensorBuf>,
    acPastV: ArrayList<TensorBuf>,
  ): Pair<IntArray, Boolean> {
    val codes = IntArray(nVq)
    acPastK.clear()
    acPastV.clear()

    // First call: [condH, text_emb[sgs]] -> [1, 2, H]
    condH.copyInto(firstEmb, 0, 0, hiddenSize)
    textEmb.copyInto(firstEmb, hiddenSize, sgsEmbOffset, sgsEmbOffset + hiddenSize)

    createdTensors.clear()
    feeds.clear()
    try {
      val tokT = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(firstEmb),
        longArrayOf(1L, 2L, hiddenSize.toLong()),
      )
      createdTensors.add(tokT)
      feeds["token_emb"] = tokT

      val posT = OnnxTensor.createTensor(
        env,
        LongBuffer.wrap(initPosArr),
        longArrayOf(1L, 2L),
      )
      createdTensors.add(posT)
      feeds["position_ids"] = posT

      for (i in 0 until localLayers) {
        val kT = OnnxTensor.createTensor(env, FloatBuffer.wrap(emptyAcFloat), emptyAcShape)
        val vT = OnnxTensor.createTensor(env, FloatBuffer.wrap(emptyAcFloat), emptyAcShape)
        createdTensors.add(kT)
        createdTensors.add(vT)
        feeds["past_k_$i"] = kT
        feeds["past_v_$i"] = vT
      }

      sessAc.run(feeds).use { res ->
        val outFb = ((res["hidden"].orElse(null) as? OnnxTensor) ?: (res[0] as OnnxTensor)).floatBuffer
        outFb.get(slot0, 0, hiddenSize)
        outFb.get(slotHidden, 0, hiddenSize)

        for (i in 0 until localLayers) {
          val kOut = (res["present_k_$i"].orElse(null) as? OnnxTensor) ?: (res[1 + i] as OnnxTensor)
          val vOut = (res["present_v_$i"].orElse(null) as? OnnxTensor) ?: (res[1 + localLayers + i] as OnnxTensor)
          acPastK.add(readTensorBuf(kOut))
          acPastV.add(readTensorBuf(vOut))
        }
      }
    } finally {
      for (t in createdTensors) runCatching { t.close() }
    }

    val eos = VieNeuFastMath.isEosSpeech(textEmb, slot0, textVocab, hiddenSize, eosSpeech)
    codes[0] = sampleAudioChannel(0, slotHidden, logitsBuf, temperature, topK, topP, repPen, hist, rng)

    // Subsequent channels ch = 1..nVq-1: token_emb = audio_emb[ch-1][codes[ch-1]] -> [1, 1, H]
    for (ch in 1 until nVq) {
      val prevCode = codes[ch - 1].coerceIn(0, audioVocab - 1)
      val embBase = ((ch - 1) * audioVocab + prevCode) * hiddenSize
      audioEmb.copyInto(stepTok, 0, embBase, embBase + hiddenSize)

      createdTensors.clear()
      feeds.clear()
      posArr[0] = (ch + 1).toLong()
      try {
        val tokT = OnnxTensor.createTensor(
          env,
          FloatBuffer.wrap(stepTok),
          longArrayOf(1L, 1L, hiddenSize.toLong()),
        )
        createdTensors.add(tokT)
        feeds["token_emb"] = tokT

        val posT = OnnxTensor.createTensor(
          env,
          LongBuffer.wrap(posArr),
          longArrayOf(1L, 1L),
        )
        createdTensors.add(posT)
        feeds["position_ids"] = posT

        for (i in 0 until localLayers) {
          val kT = OnnxTensor.createTensor(env, FloatBuffer.wrap(acPastK[i].data), acPastK[i].shape)
          val vT = OnnxTensor.createTensor(env, FloatBuffer.wrap(acPastV[i].data), acPastV[i].shape)
          createdTensors.add(kT)
          createdTensors.add(vT)
          feeds["past_k_$i"] = kT
          feeds["past_v_$i"] = vT
        }

        sessAc.run(feeds).use { res ->
          val hTensor = (res["hidden"].orElse(null) as? OnnxTensor) ?: (res[0] as OnnxTensor)
          hTensor.floatBuffer.get(slotHidden, 0, hiddenSize)

          for (i in 0 until localLayers) {
            val kOut = (res["present_k_$i"].orElse(null) as? OnnxTensor) ?: (res[1 + i] as OnnxTensor)
            val vOut = (res["present_v_$i"].orElse(null) as? OnnxTensor) ?: (res[1 + localLayers + i] as OnnxTensor)
            acPastK[i] = readTensorBuf(kOut)
            acPastV[i] = readTensorBuf(vOut)
          }
        }
      } finally {
        for (t in createdTensors) runCatching { t.close() }
      }

      codes[ch] = sampleAudioChannel(ch, slotHidden, logitsBuf, temperature, topK, topP, repPen, hist, rng)
    }

    return codes to eos
  }

  private fun sampleAudioChannel(
    ch: Int,
    vec: FloatArray,
    logitsBuf: FloatArray,
    temperature: Float,
    topK: Int,
    topP: Float,
    repPen: Float,
    hist: RepetitionHistory?,
    rng: Random,
  ): Int {
    val chBase = ch * audioVocab * hiddenSize
    VieNeuFastMath.matVecDot(
      weights = audioEmb,
      baseOffset = chBase,
      vec = vec,
      rows = audioVocab,
      cols = hiddenSize,
      out = logitsBuf,
    )
    val chanHist = hist?.get(ch)
    val code = VieNeuTurboUtils.sampleLogits(
      rawLogits = logitsBuf,
      temperature = temperature,
      topK = topK,
      topP = topP,
      repPen = repPen,
      prevCodes = chanHist?.uniqueCodes(),
      rng = rng,
    )
    chanHist?.add(code)
    return code
  }

  private fun readFloats(tensor: OnnxTensor): FloatArray {
    val fb = tensor.floatBuffer
    val arr = FloatArray(fb.remaining())
    fb.get(arr)
    return arr
  }

  private fun readTensorBuf(tensor: OnnxTensor): TensorBuf =
    TensorBuf(data = readFloats(tensor), shape = tensor.info.shape)

  fun release() {
    if (released) return
    released = true
    cancelFlag.set(true)
    synchronized(inferenceLock) {
      runCatching { moss.close() }
      runCatching { sessAc.close() }
      runCatching { sessDec.close() }
      runCatching { sessPre.close() }
      runCatching { sessionOptions.close() }
    }
  }
}
