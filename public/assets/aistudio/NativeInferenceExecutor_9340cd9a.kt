package com.nexo.tts.core.nativetts

import android.content.Context
import android.net.Uri
import com.nexo.tts.core.model.AccelerationBackend
import com.nexo.tts.core.model.ClonedVoiceTuning
import com.nexo.tts.core.model.EngineType
import com.nexo.tts.core.model.HardwareCapabilities
import com.nexo.tts.core.model.LocalAccelerationPolicy
import com.nexo.tts.core.model.PronunciationRule
import com.nexo.tts.core.model.PronunciationRuleApplier
import com.nexo.tts.core.model.SpeechPauseParser
import com.nexo.tts.core.model.SpeechTagProcessor
import com.nexo.tts.core.model.SubtitleCue
import com.nexo.tts.core.model.TextChunker
import com.nexo.tts.core.model.TtsModelSpec
import com.nexo.tts.core.model.TtsSynthesisParams
import com.nexo.tts.core.model.VieNeuDialect
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

data class ResolvedModelPaths(
  val modelDir: File,
  val modelFile: File,
  val tokensFile: File?,
  val lexiconFile: File?,
  val voicesFile: File?,
  val espeakDataDir: File?,
  val codecFile: File?,
  val lexiconSpec: String? = lexiconFile?.absolutePath,
)

data class SynthesisProgress(
  val completedChunks: Int,
  val totalChunks: Int,
  val activeBackend: String,
)

data class NativeSynthesisOutput(
  val wavFile: File,
  val durationMs: Long,
  val sampleRateHz: Int,
  val tokensProcessed: Int,
  val backendUsed: String,
  val subtitleCues: List<SubtitleCue> = emptyList(),
)

data class DialogueSynthesisTurn(
  val speakerLabel: String,
  val text: String,
  val model: TtsModelSpec,
  val paths: ResolvedModelPaths,
  val params: TtsSynthesisParams,
)

class NativeInferenceExecutor(private val context: Context) {
  private val inferenceDispatcher = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "nexo-native-inference").apply { priority = Thread.NORM_PRIORITY + 1 }
  }.asCoroutineDispatcher()

  @Volatile
  private var cachedHardware: HardwareCapabilities? = null

  @Volatile
  private var cachedNanoEngine: VieNeuNanoEngine? = null
  private var cachedNanoDir: String? = null
  @Volatile
  private var cachedTurboEngine: VieNeuTurboOnnxEngine? = null
  private var cachedTurboDir: String? = null
  private var cachedPhonemizer: SeaG2pPhonemizer? = null
  private var cachedDictPath: String? = null

  suspend fun probeHardware(): HardwareCapabilities = withContext(inferenceDispatcher) {
    NativeTtsBridge.probeHardware(context).also { cachedHardware = it }
  }

  fun cancelCurrent() {
    NativeTtsBridge.nativeCancel()
    cachedNanoEngine?.cancel()
    cachedTurboEngine?.cancel()
  }

  suspend fun release() = withContext(inferenceDispatcher) {
    releaseNanoLocked()
    releaseTurboLocked()
    NativeTtsBridge.nativeReleaseModel()
  }

  private fun releaseNanoLocked() {
    runCatching { cachedNanoEngine?.release() }
    cachedNanoEngine = null
    cachedNanoDir = null
  }

  private fun releaseTurboLocked() {
    runCatching { cachedTurboEngine?.release() }
    cachedTurboEngine = null
    cachedTurboDir = null
  }

  private fun getOrInitNanoLocked(modelDir: File, threads: Int): Pair<VieNeuNanoEngine, SeaG2pPhonemizer> {
    if (NativeTtsBridge.isLibraryLoaded) {
      NativeTtsBridge.nativeReleaseModel()
    }
    releaseTurboLocked()
    val dirPath = modelDir.absolutePath
    val engine = if (cachedNanoEngine != null && cachedNanoDir == dirPath) {
      cachedNanoEngine!!
    } else {
      releaseNanoLocked()
      VieNeuNanoEngine(modelDir = modelDir, numThreads = threads).also {
        cachedNanoEngine = it
        cachedNanoDir = dirPath
      }
    }
    val phonemizer = getOrInitPhonemizerLocked(modelDir)
    engine.resetCancel()
    return engine to phonemizer
  }

  private fun getOrInitTurboLocked(modelDir: File, threads: Int): Pair<VieNeuTurboOnnxEngine, SeaG2pPhonemizer> {
    if (NativeTtsBridge.isLibraryLoaded) {
      NativeTtsBridge.nativeReleaseModel()
    }
    releaseNanoLocked()
    val dirPath = modelDir.absolutePath
    val engine = if (cachedTurboEngine != null && cachedTurboDir == dirPath) {
      cachedTurboEngine!!
    } else {
      releaseTurboLocked()
      VieNeuTurboOnnxEngine(modelDir = modelDir, numThreads = threads).also {
        cachedTurboEngine = it
        cachedTurboDir = dirPath
      }
    }
    val phonemizer = getOrInitPhonemizerLocked(modelDir)
    engine.resetCancel()
    return engine to phonemizer
  }

  private fun getOrInitPhonemizerLocked(modelDir: File): SeaG2pPhonemizer {
    val dictFile = File(modelDir, "sea_g2p.bin")
    require(dictFile.isFile && dictFile.length() > 32L) {
      "Thiếu tệp từ điển sea_g2p.bin trong thư mục mô hình."
    }
    return if (cachedPhonemizer != null && cachedDictPath == dictFile.absolutePath) {
      cachedPhonemizer!!
    } else {
      SeaG2pPhonemizer.load(dictFile).also {
        cachedPhonemizer = it
        cachedDictPath = dictFile.absolutePath
      }
    }
  }

  private fun resolveVieNeuVoiceLocked(
    nano: VieNeuNanoEngine,
    params: TtsSynthesisParams,
    modelDir: File,
  ): VieNeuVoiceData {
    val cloningDir = File(context.filesDir, "voice_cloning_refs")
    val presetKey = params.voicePresetKey
    if (!presetKey.isNullOrBlank() && presetKey.startsWith("clone:")) {
      return VieNeuVoiceStore.loadClonedVoice(cloningDir, presetKey)
        ?: error("Không tìm thấy giọng nhân bản đã lưu ($presetKey).")
    }

    val refPath = params.referenceAudioPath
    if (!refPath.isNullOrBlank()) {
      val refFile = File(refPath)
      if (refFile.isFile) {
        if (refFile.name.endsWith(VieNeuVoiceStore.CLONE_FILE_SUFFIX)) {
          return VieNeuVoiceStore.loadClonedVoice(refFile.parentFile ?: modelDir, refFile.absolutePath)
            ?: error("Tệp giọng nhân bản không hợp lệ.")
        }
        val decoded = AudioSampleDecoder.decodeAndPreclean(refFile)
        val (spk, style) = nano.prepareReference(decoded, denoise = false)
        return VieNeuVoiceData(
          name = refFile.nameWithoutExtension,
          gender = "Đa dạng",
          description = "Voice Cloning",
          speakerEmb = spk,
          styleTokens = style,
          dialect = params.vieNeuDialect,
        )
      }
    }

    return nano.resolvePresetVoice(presetKey, params.speakerId)
  }

  private fun resolveTurboVoiceLocked(
    turbo: VieNeuTurboOnnxEngine,
    params: TtsSynthesisParams,
    modelDir: File,
  ): VieNeuTurboVoiceData {
    val cloningDir = File(context.filesDir, "voice_cloning_refs")
    val presetKey = params.voicePresetKey
    if (!presetKey.isNullOrBlank() && (presetKey.startsWith("clone_turbo:") || presetKey.startsWith("clone:"))) {
      return VieNeuVoiceStore.loadClonedTurboVoice(cloningDir, presetKey)
        ?: error("Không tìm thấy giọng nhân bản Turbo đã lưu ($presetKey).")
    }

    val refPath = params.referenceAudioPath
    if (!refPath.isNullOrBlank()) {
      val refFile = File(refPath)
      if (refFile.isFile) {
        if (refFile.name.endsWith(VieNeuVoiceStore.TURBO_CLONE_FILE_SUFFIX)) {
          return VieNeuVoiceStore.loadClonedTurboVoice(refFile.parentFile ?: modelDir, refFile.absolutePath)
            ?: error("Tệp giọng nhân bản Turbo không hợp lệ.")
        }
        val decoded = AudioSampleDecoder.decodeAndPreclean(refFile, maxSeconds = 12f)
        val (spk, codes) = turbo.prepareReference(decoded, denoise = false)
        return VieNeuTurboVoiceData(
          name = refFile.nameWithoutExtension,
          gender = "Đa dạng",
          description = "Turbo 48kHz · Voice Cloning",
          speakerEmb = spk,
          codes = codes,
          dialect = params.vieNeuDialect,
        )
      }
    }

    return turbo.resolvePresetVoice(presetKey, params.speakerId)
  }

  suspend fun analyzeAudioSampleQuality(
    audioUri: Uri,
    trimStartSec: Float = 0f,
    trimEndSec: Float = 0f,
  ): AudioSampleQualityReport = withContext(inferenceDispatcher) {
    val raw = AudioSampleDecoder.decodeToMonoFloat(context, audioUri)
    val sliced = raw.sliceSeconds(trimStartSec, trimEndSec)
    AudioPostProcessor.analyzeSampleQuality(sliced)
  }

  suspend fun enrollVieNeuVoice(
    modelDir: File,
    audioUri: Uri,
    voiceName: String,
    gender: String,
    denoise: Boolean,
    cloningDir: File,
    dialect: VieNeuDialect = VieNeuDialect.AUTO,
    tuning: ClonedVoiceTuning? = null,
    trimStartSec: Float = 0f,
    trimEndSec: Float = 0f,
    extraAudioUris: List<Uri> = emptyList(),
  ): ClonedVoiceRecord = withContext(inferenceDispatcher) {
    val hw = cachedHardware ?: NativeTtsBridge.probeHardware(context).also { cachedHardware = it }
    val decoded = AudioSampleDecoder.decodeAndPreclean(
      context = context,
      uri = audioUri,
      trimStartSec = trimStartSec,
      trimEndSec = trimEndSec,
    )
    val (nano, _) = getOrInitNanoLocked(modelDir, hw.recommendedThreads)
    val (primarySpk, style) = nano.prepareReference(decoded, denoise = denoise)
    val allSpk = mutableListOf(primarySpk)
    for (extraUri in extraAudioUris.take(3)) {
      runCatching {
        val extraDecoded = AudioSampleDecoder.decodeAndPreclean(context = context, uri = extraUri)
        val (extraSpk, _) = nano.prepareReference(extraDecoded, denoise = denoise)
        allSpk += extraSpk
      }
    }
    val mergedSpk = VieNeuVoiceStore.averageEmbeddings(allSpk)
    val sampleSuffix = if (allSpk.size > 1) " · ${allSpk.size} mẫu" else ""
    VieNeuVoiceStore.saveClonedVoice(
      cloningDir = cloningDir,
      name = voiceName,
      gender = gender,
      speakerEmb = mergedSpk,
      styleTokens = style,
      description = (if (denoise) "Voice Cloning · Denoise" else "Voice Cloning · Offline") + sampleSuffix,
      dialect = dialect,
      tuning = tuning,
    )
  }

  suspend fun enrollVieNeuTurboVoice(
    modelDir: File,
    audioUri: Uri,
    voiceName: String,
    gender: String,
    denoise: Boolean,
    cloningDir: File,
    refText: String = "",
    dialect: VieNeuDialect = VieNeuDialect.AUTO,
    tuning: ClonedVoiceTuning? = null,
    trimStartSec: Float = 0f,
    trimEndSec: Float = 0f,
    extraAudioUris: List<Uri> = emptyList(),
  ): ClonedTurboVoiceRecord = withContext(inferenceDispatcher) {
    val hw = cachedHardware ?: NativeTtsBridge.probeHardware(context).also { cachedHardware = it }
    val decoded = AudioSampleDecoder.decodeAndPreclean(
      context = context,
      uri = audioUri,
      maxSeconds = 12f,
      trimStartSec = trimStartSec,
      trimEndSec = trimEndSec,
    )
    val (turbo, _) = getOrInitTurboLocked(modelDir, hw.recommendedThreads)
    val (primarySpk, codes) = turbo.prepareReference(decoded, denoise = denoise, useRefCodes = true)
    val allSpk = mutableListOf(primarySpk)
    for (extraUri in extraAudioUris.take(3)) {
      runCatching {
        val extraDecoded = AudioSampleDecoder.decodeAndPreclean(context = context, uri = extraUri, maxSeconds = 12f)
        val (extraSpk, _) = turbo.prepareReference(extraDecoded, denoise = denoise, useRefCodes = false)
        allSpk += extraSpk
      }
    }
    val mergedSpk = VieNeuVoiceStore.averageEmbeddings(allSpk)
    val sampleSuffix = if (allSpk.size > 1) " · ${allSpk.size} mẫu" else ""
    VieNeuVoiceStore.saveClonedTurboVoice(
      cloningDir = cloningDir,
      name = voiceName,
      gender = gender,
      speakerEmb = mergedSpk,
      codes = codes.orEmpty(),
      description = (if (denoise) "Turbo 48kHz · Cloning + Denoise" else "Turbo 48kHz · Voice Cloning") + sampleSuffix,
      refText = refText,
      dialect = dialect,
      tuning = tuning,
    )
  }

  suspend fun synthesizeToWav(
    text: String,
    model: TtsModelSpec,
    paths: ResolvedModelPaths,
    params: TtsSynthesisParams,
    backendPreference: AccelerationBackend,
    outputWavFile: File,
    streamToSpeaker: Boolean,
    audioPlayer: AudioStreamPlayer? = null,
    pronunciationRules: List<PronunciationRule> = emptyList(),
    onProgress: (SynthesisProgress) -> Unit = {},
  ): NativeSynthesisOutput = withContext(inferenceDispatcher) {
    val hw = cachedHardware ?: NativeTtsBridge.probeHardware(context).also { cachedHardware = it }
    val rulesApplied = PronunciationRuleApplier.apply(text, pronunciationRules)
    val strippedForEngine = SpeechTagProcessor.stripUnsupportedTagsForEngine(rulesApplied, model.engine)
    val effectiveText = SpeechTagProcessor.preprocessAppTags(strippedForEngine, model.languageCode)

    if (model.engine == EngineType.VIENEU_NANO) {
      return@withContext synthesizeVieNeuToWavLocked(
        text = effectiveText,
        model = model,
        paths = paths,
        params = params,
        hw = hw,
        outputWavFile = outputWavFile,
        streamToSpeaker = streamToSpeaker,
        audioPlayer = audioPlayer,
        onProgress = onProgress,
      )
    }

    if (model.engine == EngineType.VIENEU_TURBO_ONNX) {
      return@withContext synthesizeTurboOnnxToWavLocked(
        text = effectiveText,
        paths = paths,
        params = params,
        hw = hw,
        outputWavFile = outputWavFile,
        streamToSpeaker = streamToSpeaker,
        audioPlayer = audioPlayer,
        onProgress = onProgress,
      )
    }

    if (!NativeTtsBridge.isLibraryLoaded) {
      throw IllegalStateException("Native C++ library (libnexo_tts.so) is not loaded on this device.")
    }
    releaseNanoLocked()
    releaseTurboLocked()

    val isTurbo = model.engine == EngineType.VIENEU_TURBO
    val rawRefPath = params.referenceAudioPath?.trim().orEmpty()
    if (isTurbo && rawRefPath.isNotEmpty() && !rawRefPath.endsWith(".json", ignoreCase = true)) {
      throw IllegalStateException(
        "VieNeu GGUF chỉ hỗ trợ nhân bản giọng qua tệp .json (ref_codes + ref_text). Hãy chọn VieNeu Nano hoặc Turbo ONNX để nhân bản từ WAV/MP3.",
      )
    }

    val turboPhonemizer: SeaG2pPhonemizer? = if (isTurbo) {
      val codec = paths.codecFile
      if (codec == null || !codec.isFile || codec.length() < 4096L) {
        throw IllegalStateException("Missing MOSS Audio Tokenizer Nano 48kHz codec ONNX file for ${model.name}.")
      }
      val dictFile = File(paths.modelDir, "sea_g2p.bin")
      if (dictFile.isFile && dictFile.length() > 32L) {
        if (cachedPhonemizer != null && cachedDictPath == dictFile.absolutePath) {
          cachedPhonemizer
        } else {
          SeaG2pPhonemizer.load(dictFile).also {
            cachedPhonemizer = it
            cachedDictPath = dictFile.absolutePath
          }
        }
      } else {
        null
      }
    } else {
      null
    }

    val directiveSegments = SpeechTagProcessor.parseSpeechSegments(effectiveText)
    val turboGaps = ArrayList<VieNeuGapType?>()
    val explicitPauseAfterChunkMs = ArrayList<Int>()
    val chunkSpeedMultipliers = ArrayList<Float>()
    val displayTexts = ArrayList<String>()
    val chunks = ArrayList<com.nexo.tts.core.model.TextChunk>()

    for (seg in directiveSegments) {
      if (seg.text.isBlank()) {
        if (explicitPauseAfterChunkMs.isNotEmpty() && seg.pauseAfterMs > 0) {
          explicitPauseAfterChunkMs[explicitPauseAfterChunkMs.lastIndex] += seg.pauseAfterMs
        }
        continue
      }
      if (isTurbo) {
        val turboPlan = VieNeuChunker.normalizeToChunksWithGaps(seg.text, maxChars = 160)
        val startIdx = chunks.size
        turboPlan.chunks.forEachIndexed { idx, rawChunk ->
          val prepared = turboPhonemizer?.phonemizeChunk(rawChunk, params.vieNeuDialect)
            ?: SeaViNormalizer.normalize(rawChunk)
          prepared.trim().takeIf { it.isNotEmpty() }?.let {
            turboGaps.add(turboPlan.gaps.getOrNull(idx))
            explicitPauseAfterChunkMs.add(0)
            chunkSpeedMultipliers.add(seg.speedMultiplier)
            displayTexts.add(rawChunk)
            chunks.add(
              com.nexo.tts.core.model.TextChunk(
                index = chunks.size,
                text = it,
                estimatedTokens = TextChunker.estimateTextTokens(rawChunk),
              ),
            )
          }
        }
        if (chunks.size > startIdx && seg.pauseAfterMs > 0) {
          explicitPauseAfterChunkMs[explicitPauseAfterChunkMs.lastIndex] = seg.pauseAfterMs
        }
      } else {
        val segChunks = TextChunker.splitIntoChunks(seg.text, languageCode = model.languageCode)
        segChunks.forEachIndexed { idx, ch ->
          turboGaps.add(null)
          explicitPauseAfterChunkMs.add(if (idx == segChunks.lastIndex) seg.pauseAfterMs else 0)
          chunkSpeedMultipliers.add(seg.speedMultiplier)
          displayTexts.add(ch.text)
          chunks.add(ch.copy(index = chunks.size))
        }
      }
    }
    if (chunks.isEmpty()) {
      throw IllegalArgumentException("Input text has no readable content.")
    }

    if (model.engine == EngineType.PIPER || model.engine == EngineType.KOKORO) {
      val tokens = paths.tokensFile
      if (tokens == null || !tokens.isFile || tokens.length() <= 0L) {
        throw IllegalStateException("Missing valid tokens.txt for ${model.name}. Please re-download or import tokens.txt.")
      }
      if (paths.espeakDataDir == null && paths.lexiconFile == null) {
        throw IllegalStateException("Missing espeak-ng-data for ${model.name}. Check your internet connection and try again.")
      }
    }

    NativeTtsBridge.nativeBeginSession()

    val wantGpu = isTurbo && LocalAccelerationPolicy.useGpu(backendPreference, hw, model.engine)
    var activeGpu = wantGpu
    var audioEmitted = false

    fun initNative(useGpu: Boolean): Boolean {
      return NativeTtsBridge.nativeInitModel(
        engineKind = NativeTtsBridge.engineOrdinal(model.engine),
        modelDir = paths.modelDir.absolutePath,
        modelFile = paths.modelFile.absolutePath,
        tokensFile = paths.tokensFile?.absolutePath.orEmpty(),
        lexiconFile = paths.lexiconSpec ?: paths.lexiconFile?.absolutePath.orEmpty(),
        voicesFile = paths.voicesFile?.absolutePath.orEmpty(),
        espeakDataDir = paths.espeakDataDir?.absolutePath.orEmpty(),
        codecFile = paths.codecFile?.absolutePath.orEmpty(),
        numThreads = hw.recommendedThreads,
        useGpu = useGpu,
        noiseScale = params.noiseScale,
        noiseScaleW = params.noiseScaleW,
      )
    }

    if (!initNative(activeGpu)) {
      val initError = NativeTtsBridge.nativeLastError()
      if (LocalAccelerationPolicy.retryOnCpu(activeGpu, audioChunkEmitted = false, cancelled = false)) {
        activeGpu = false
        if (!initNative(false)) {
          throw IllegalStateException(NativeTtsBridge.nativeLastError().ifBlank { initError })
        }
      } else {
        throw IllegalStateException(initError.ifBlank { "Unable to initialize offline TTS engine." })
      }
    }

    fun resolveBackendLabel(): String {
      val nativeReported = NativeTtsBridge.nativeActiveBackendName().takeIf { it.isNotBlank() }
      if (isTurbo && nativeReported != null) {
        return nativeReported
      }
      return when {
        isTurbo && activeGpu -> "Vulkan GPU + MOSS 48kHz"
        isTurbo -> "CPU (${hw.recommendedThreads}T) + MOSS 48kHz"
        else -> "CPU (${hw.recommendedThreads} threads)"
      }
    }

    var backendLabel = resolveBackendLabel()
    val pauseScale = if (params.pauseMs <= 0) 0f else (params.pauseMs / 220f).coerceIn(0.35f, 2.5f)
    val wavWriter = WavFileWriter(outputWavFile)
    var detectedSampleRate = model.sampleRateHz
    var totalSamples = 0L
    var totalTokens = 0
    var cancelled = false
    var prevTurboPcm: FloatArray? = null
    val subtitleCues = mutableListOf<SubtitleCue>()

    try {
      for ((idx, chunk) in chunks.withIndex()) {
        onProgress(SynthesisProgress(idx, chunks.size, backendLabel))
        val prevExplicitPause = if (idx > 0) explicitPauseAfterChunkMs.getOrElse(idx - 1) { 0 } else 0
        val gapBeforeThisChunkSec = if (isTurbo && idx > 0 && prevExplicitPause <= 0 && pauseScale > 0f) {
          (turboGaps.getOrNull(idx - 1)?.silenceSec ?: 0.50f) * pauseScale
        } else {
          0f
        }
        var gapEmittedForChunk = false
        var chunkStartSample = totalSamples
        var chunkFirstSampleMarked = false

        val segSpeedMult = chunkSpeedMultipliers.getOrElse(idx) { 1.0f }
        val sink = object : NativeAudioSink {
          override fun onPcmChunk(samples: FloatArray, sampleRate: Int): Boolean {
            detectedSampleRate = sampleRate
            audioEmitted = true
            val desiredStretch = when {
              isTurbo -> (params.speed * segSpeedMult).coerceIn(0.5f, 2.0f)
              else -> segSpeedMult
            }
            val speedAdjusted = if (abs(desiredStretch - 1.0f) >= 0.02f) {
              VieNeuAudioDsp.timeStretch(samples, sampleRate, desiredStretch)
            } else {
              samples
            }
            val leveled = if (params.normalizeLoudness) {
              AudioPostProcessor.normalizeLoudness(speedAdjusted)
            } else {
              speedAdjusted
            }
            val scaled = if (params.volume == 1.0f) leveled else FloatArray(leveled.size) { i ->
              (leveled[i] * params.volume).coerceIn(-1f, 1f)
            }
            if (isTurbo && !gapEmittedForChunk && prevTurboPcm != null && gapBeforeThisChunkSec > 0f) {
              gapEmittedForChunk = true
              val padCount = VieNeuAudioDsp.pausePadSamples(prevTurboPcm!!, scaled, sampleRate, gapBeforeThisChunkSec)
              if (padCount > 0) {
                val silence = FloatArray(padCount)
                wavWriter.appendFloatSamples(silence, sampleRate)
                totalSamples += padCount
                if (streamToSpeaker && audioPlayer != null) {
                  audioPlayer.writeStreamingPcm(silence, sampleRate)
                }
              }
            }
            if (!chunkFirstSampleMarked) {
              chunkStartSample = totalSamples
              chunkFirstSampleMarked = true
            }
            wavWriter.appendFloatSamples(scaled, sampleRate)
            totalSamples += scaled.size
            if (isTurbo) {
              prevTurboPcm = scaled
            }
            if (streamToSpeaker && audioPlayer != null) {
              audioPlayer.writeStreamingPcm(scaled, sampleRate)
            }
            return true
          }
        }

        var rc = NativeTtsBridge.nativeSynthesizeChunk(
          text = chunk.text,
          speed = params.speed,
          noiseScale = params.noiseScale,
          speakerId = params.speakerId,
          referenceAudioPath = params.referenceAudioPath.orEmpty(),
          sink = sink,
        )

        if (rc < 0 && LocalAccelerationPolicy.retryOnCpu(activeGpu, audioEmitted, cancelled = false)) {
          activeGpu = false
          if (initNative(false)) {
            backendLabel = resolveBackendLabel()
            rc = NativeTtsBridge.nativeSynthesizeChunk(
              text = chunk.text,
              speed = params.speed,
              noiseScale = params.noiseScale,
              speakerId = params.speakerId,
              referenceAudioPath = params.referenceAudioPath.orEmpty(),
              sink = sink,
            )
          }
        }

        if (rc == 1) {
          cancelled = true
          throw InterruptedException("Synthesis cancelled by user.")
        }
        if (rc != 0) {
          throw IllegalStateException(NativeTtsBridge.nativeLastError().ifBlank { "Offline TTS synthesis failed." })
        }

        if (chunkFirstSampleMarked && totalSamples > chunkStartSample && detectedSampleRate > 0) {
          subtitleCues += SubtitleCue(
            index = subtitleCues.size + 1,
            startMs = (chunkStartSample * 1000L) / detectedSampleRate,
            endMs = (totalSamples * 1000L) / detectedSampleRate,
            text = displayTexts.getOrElse(idx) { chunk.text },
          )
        }
        totalTokens += chunk.estimatedTokens

        val explicitMs = explicitPauseAfterChunkMs.getOrElse(idx) { 0 }
        val pauseAfterMs = when {
          explicitMs > 0 -> explicitMs
          !isTurbo && idx < chunks.lastIndex && params.pauseMs > 0 -> params.pauseMs
          else -> 0
        }
        if (pauseAfterMs > 0) {
          val silenceSamples = ((detectedSampleRate * pauseAfterMs) / 1000.0).roundToInt()
          if (silenceSamples > 0) {
            val silence = FloatArray(silenceSamples)
            wavWriter.appendFloatSamples(silence, detectedSampleRate)
            totalSamples += silenceSamples
            if (streamToSpeaker && audioPlayer != null) {
              audioPlayer.writeStreamingPcm(silence, detectedSampleRate)
            }
          }
        }
        onProgress(SynthesisProgress(idx + 1, chunks.size, backendLabel))
      }

      wavWriter.finish(detectedSampleRate)
      if (streamToSpeaker) {
        audioPlayer?.finishStreaming()
      }
      val durationMs = if (detectedSampleRate > 0) (totalSamples * 1000L) / detectedSampleRate else 0L
      NativeSynthesisOutput(
        wavFile = outputWavFile,
        durationMs = durationMs,
        sampleRateHz = detectedSampleRate,
        tokensProcessed = totalTokens,
        backendUsed = resolveBackendLabel(),
        subtitleCues = subtitleCues,
      )
    } catch (t: Throwable) {
      wavWriter.abortAndDelete()
      if (streamToSpeaker) {
        audioPlayer?.releaseStreamTrack()
      }
      if (cancelled) throw InterruptedException("Cancelled")
      throw t
    }
  }

  private fun synthesizeVieNeuToWavLocked(
    text: String,
    model: TtsModelSpec,
    paths: ResolvedModelPaths,
    params: TtsSynthesisParams,
    hw: HardwareCapabilities,
    outputWavFile: File,
    streamToSpeaker: Boolean,
    audioPlayer: AudioStreamPlayer?,
    onProgress: (SynthesisProgress) -> Unit,
  ): NativeSynthesisOutput {
    val directiveSegments = SpeechTagProcessor.parseSpeechSegments(text)
    val flatChunks = ArrayList<String>()
    val flatGaps = ArrayList<VieNeuGapType?>()
    val explicitPauseAfterMs = ArrayList<Int>()
    val flatSpeedMultipliers = ArrayList<Float>()
    for (seg in directiveSegments) {
      if (seg.text.isBlank()) {
        if (explicitPauseAfterMs.isNotEmpty() && seg.pauseAfterMs > 0) {
          explicitPauseAfterMs[explicitPauseAfterMs.lastIndex] += seg.pauseAfterMs
        }
        continue
      }
      val subPlan = VieNeuChunker.normalizeToChunksWithGaps(seg.text, maxChars = 140)
      subPlan.chunks.forEachIndexed { idx, ch ->
        flatChunks.add(ch)
        flatGaps.add(if (idx < subPlan.gaps.size) subPlan.gaps[idx] else null)
        explicitPauseAfterMs.add(if (idx == subPlan.chunks.lastIndex) seg.pauseAfterMs else 0)
        flatSpeedMultipliers.add(seg.speedMultiplier)
      }
    }
    if (flatChunks.isEmpty()) {
      throw IllegalArgumentException("Input text has no readable content.")
    }

    val (nano, phonemizer) = getOrInitNanoLocked(paths.modelDir, hw.recommendedThreads)
    val voice = resolveVieNeuVoiceLocked(nano, params, paths.modelDir)
    val effectiveDialect = if (params.vieNeuDialect != VieNeuDialect.AUTO) {
      params.vieNeuDialect
    } else {
      voice.dialect
    }
    val sampleRate = nano.sampleRate
    val backendLabel = "ONNX CPU (${hw.recommendedThreads}T · ${params.steps} steps)"
    val pauseScale = if (params.pauseMs <= 0) 0f else (params.pauseMs / 220f).coerceIn(0.35f, 2.5f)

    val wavWriter = WavFileWriter(outputWavFile)
    var totalSamples = 0L
    var totalTokens = 0
    var prevChunkWav: FloatArray? = null
    val subtitleCues = mutableListOf<SubtitleCue>()

    try {
      for ((idx, chunkText) in flatChunks.withIndex()) {
        onProgress(SynthesisProgress(idx, flatChunks.size, backendLabel))
        val phones = phonemizer.phonemizeChunk(chunkText, effectiveDialect)
        if (phones.isBlank()) {
          onProgress(SynthesisProgress(idx + 1, flatChunks.size, backendLabel))
          continue
        }
        val segSpeedMult = flatSpeedMultipliers.getOrElse(idx) { 1.0f }
        val rawWav = nano.infer(
          phones = phones,
          voice = voice,
          steps = params.steps,
          cfg = params.cfg,
          sway = params.sway,
          speed = params.speed,
          seed = params.seed + idx,
        )
        if (rawWav.isEmpty()) {
          onProgress(SynthesisProgress(idx + 1, flatChunks.size, backendLabel))
          continue
        }
        val speedWav = if (abs(segSpeedMult - 1.0f) >= 0.02f) {
          VieNeuAudioDsp.timeStretch(rawWav, sampleRate, segSpeedMult)
        } else {
          rawWav
        }

        val leveled = if (params.normalizeLoudness) AudioPostProcessor.normalizeLoudness(speedWav) else speedWav
        val scaled = if (params.volume == 1.0f) {
          leveled
        } else {
          FloatArray(leveled.size) { i -> (leveled[i] * params.volume).coerceIn(-1f, 1f) }
        }

        val prev = prevChunkWav
        val prevExplicit = if (idx > 0) explicitPauseAfterMs.getOrElse(idx - 1) { 0 } else 0
        if (prev != null && prevExplicit <= 0 && idx - 1 in flatGaps.indices && pauseScale > 0f) {
          val gap = flatGaps[idx - 1]
          if (gap != null) {
            val basePauseSec = gap.silenceSec * pauseScale
            val padCount = VieNeuAudioDsp.pausePadSamples(prev, scaled, sampleRate, basePauseSec)
            if (padCount > 0) {
              val silence = FloatArray(padCount)
              wavWriter.appendFloatSamples(silence, sampleRate)
              totalSamples += padCount
              if (streamToSpeaker && audioPlayer != null) {
                audioPlayer.writeStreamingPcm(silence, sampleRate)
              }
            }
          }
        }

        val cueStartSample = totalSamples
        wavWriter.appendFloatSamples(scaled, sampleRate)
        totalSamples += scaled.size
        if (streamToSpeaker && audioPlayer != null) {
          audioPlayer.writeStreamingPcm(scaled, sampleRate)
        }
        if (sampleRate > 0) {
          subtitleCues += SubtitleCue(
            index = subtitleCues.size + 1,
            startMs = (cueStartSample * 1000L) / sampleRate,
            endMs = (totalSamples * 1000L) / sampleRate,
            text = chunkText,
          )
        }

        val explicitMs = explicitPauseAfterMs.getOrElse(idx) { 0 }
        if (explicitMs > 0) {
          val silCount = ((sampleRate * explicitMs) / 1000.0).roundToInt()
          if (silCount > 0) {
            val silence = FloatArray(silCount)
            wavWriter.appendFloatSamples(silence, sampleRate)
            totalSamples += silCount
            if (streamToSpeaker && audioPlayer != null) {
              audioPlayer.writeStreamingPcm(silence, sampleRate)
            }
          }
        }

        prevChunkWav = scaled
        totalTokens += TextChunker.estimateTextTokens(chunkText)
        onProgress(SynthesisProgress(idx + 1, flatChunks.size, backendLabel))
      }

      wavWriter.finish(sampleRate)
      if (streamToSpeaker) {
        audioPlayer?.finishStreaming()
      }
      val durationMs = if (sampleRate > 0) (totalSamples * 1000L) / sampleRate else 0L
      return NativeSynthesisOutput(
        wavFile = outputWavFile,
        durationMs = durationMs,
        sampleRateHz = sampleRate,
        tokensProcessed = totalTokens,
        backendUsed = backendLabel,
        subtitleCues = subtitleCues,
      )
    } catch (t: Throwable) {
      wavWriter.abortAndDelete()
      if (streamToSpeaker) {
        audioPlayer?.releaseStreamTrack()
      }
      throw t
    }
  }

  /**
   * Streams 24 kHz float PCM chunks for Android's [android.speech.tts.TextToSpeechService].
   */
  suspend fun synthesizeVieNeuForSystemService(
    text: String,
    paths: ResolvedModelPaths,
    params: TtsSynthesisParams,
    pronunciationRules: List<PronunciationRule> = emptyList(),
    onChunk: (samples: FloatArray, sampleRate: Int) -> Boolean,
  ) = withContext(inferenceDispatcher) {
    val hw = cachedHardware ?: NativeTtsBridge.probeHardware(context).also { cachedHardware = it }
    val effectiveText = PronunciationRuleApplier.apply(text, pronunciationRules)
    val plan = VieNeuChunker.normalizeToChunksWithGaps(effectiveText, maxChars = 140)
    if (plan.chunks.isEmpty()) return@withContext

    val (nano, phonemizer) = getOrInitNanoLocked(paths.modelDir, hw.recommendedThreads)
    val voice = resolveVieNeuVoiceLocked(nano, params, paths.modelDir)
    val effectiveDialect = if (params.vieNeuDialect != VieNeuDialect.AUTO) {
      params.vieNeuDialect
    } else {
      voice.dialect
    }
    val sampleRate = nano.sampleRate
    val pauseScale = if (params.pauseMs <= 0) 0f else (params.pauseMs / 220f).coerceIn(0.35f, 2.5f)
    var prevChunkWav: FloatArray? = null

    for ((idx, chunkText) in plan.chunks.withIndex()) {
      val phones = phonemizer.phonemizeChunk(chunkText, effectiveDialect)
      if (phones.isBlank()) continue
      val rawWav = nano.infer(
        phones = phones,
        voice = voice,
        steps = params.steps,
        cfg = params.cfg,
        sway = params.sway,
        speed = params.speed,
        seed = params.seed + idx,
      )
      if (rawWav.isEmpty()) continue
      val prev = prevChunkWav
      if (prev != null && idx - 1 in plan.gaps.indices && pauseScale > 0f) {
        val pad = VieNeuAudioDsp.pausePadSamples(prev, rawWav, sampleRate, plan.gaps[idx - 1].silenceSec * pauseScale)
        if (pad > 0) {
          if (!onChunk(FloatArray(pad), sampleRate)) break
        }
      }
      prevChunkWav = rawWav
      if (!onChunk(rawWav, sampleRate)) break
    }
  }

  private fun synthesizeTurboOnnxToWavLocked(
    text: String,
    paths: ResolvedModelPaths,
    params: TtsSynthesisParams,
    hw: HardwareCapabilities,
    outputWavFile: File,
    streamToSpeaker: Boolean,
    audioPlayer: AudioStreamPlayer?,
    onProgress: (SynthesisProgress) -> Unit,
  ): NativeSynthesisOutput {
    val directiveSegments = SpeechTagProcessor.parseSpeechSegments(text)
    val flatChunks = ArrayList<String>()
    val flatGaps = ArrayList<VieNeuGapType?>()
    val explicitPauseAfterMs = ArrayList<Int>()
    val flatSpeedMultipliers = ArrayList<Float>()
    for (seg in directiveSegments) {
      if (seg.text.isBlank()) {
        if (explicitPauseAfterMs.isNotEmpty() && seg.pauseAfterMs > 0) {
          explicitPauseAfterMs[explicitPauseAfterMs.lastIndex] += seg.pauseAfterMs
        }
        continue
      }
      val subPlan = VieNeuChunker.normalizeToChunksWithGaps(seg.text, maxChars = 256)
      subPlan.chunks.forEachIndexed { idx, ch ->
        flatChunks.add(ch)
        flatGaps.add(if (idx < subPlan.gaps.size) subPlan.gaps[idx] else null)
        explicitPauseAfterMs.add(if (idx == subPlan.chunks.lastIndex) seg.pauseAfterMs else 0)
        flatSpeedMultipliers.add(seg.speedMultiplier)
      }
    }
    if (flatChunks.isEmpty()) {
      throw IllegalArgumentException("Input text has no readable content.")
    }

    val (turbo, phonemizer) = getOrInitTurboLocked(paths.modelDir, hw.recommendedThreads)
    val voice = resolveTurboVoiceLocked(turbo, params, paths.modelDir)
    val effectiveDialect = if (params.vieNeuDialect != VieNeuDialect.AUTO) {
      params.vieNeuDialect
    } else {
      voice.dialect
    }
    val temperature = noiseScaleToTurboTemperature(params.noiseScale)
    val sampleRate = turbo.sampleRate
    val backendLabel = "ONNX FP32 CPU (${hw.recommendedThreads}T) · MOSS 48kHz"
    val pauseScale = if (params.pauseMs <= 0) 0f else (params.pauseMs / 220f).coerceIn(0.35f, 2.5f)

    val wavWriter = WavFileWriter(outputWavFile)
    var totalSamples = 0L
    var totalTokens = 0
    var prevChunkWav: FloatArray? = null
    val subtitleCues = mutableListOf<SubtitleCue>()

    try {
      for ((idx, chunkText) in flatChunks.withIndex()) {
        onProgress(SynthesisProgress(idx, flatChunks.size, backendLabel))
        val phones = phonemizer.phonemizeChunk(chunkText, effectiveDialect)
        if (phones.isBlank()) {
          onProgress(SynthesisProgress(idx + 1, flatChunks.size, backendLabel))
          continue
        }
        val segSpeedMult = flatSpeedMultipliers.getOrElse(idx) { 1.0f }
        val rawWav = turbo.infer(
          phonemes = phones,
          voice = voice,
          useRefCodes = params.turboUseRefCodes,
          temperature = temperature,
          topK = params.turboTopK.coerceIn(1, 100),
          topP = params.turboTopP.coerceIn(0.5f, 1.0f),
          repetitionPenalty = params.turboRepetitionPenalty.coerceIn(1.0f, 1.6f),
          speed = params.speed,
          seed = params.seed + idx,
        )
        if (rawWav.isEmpty()) {
          onProgress(SynthesisProgress(idx + 1, flatChunks.size, backendLabel))
          continue
        }
        val speedWav = if (abs(segSpeedMult - 1.0f) >= 0.02f) {
          VieNeuAudioDsp.timeStretch(rawWav, sampleRate, segSpeedMult)
        } else {
          rawWav
        }

        val leveled = if (params.normalizeLoudness) AudioPostProcessor.normalizeLoudness(speedWav) else speedWav
        val scaled = if (params.volume == 1.0f) {
          leveled
        } else {
          FloatArray(leveled.size) { i -> (leveled[i] * params.volume).coerceIn(-1f, 1f) }
        }

        val prev = prevChunkWav
        val prevExplicit = if (idx > 0) explicitPauseAfterMs.getOrElse(idx - 1) { 0 } else 0
        if (prev != null && prevExplicit <= 0 && idx - 1 in flatGaps.indices && pauseScale > 0f) {
          val gap = flatGaps[idx - 1]
          if (gap != null) {
            val basePauseSec = gap.silenceSec * pauseScale
            val padCount = VieNeuAudioDsp.pausePadSamples(prev, scaled, sampleRate, basePauseSec)
            if (padCount > 0) {
              val silence = FloatArray(padCount)
              wavWriter.appendFloatSamples(silence, sampleRate)
              totalSamples += padCount
              if (streamToSpeaker && audioPlayer != null) {
                audioPlayer.writeStreamingPcm(silence, sampleRate)
              }
            }
          }
        }

        val cueStartSample = totalSamples
        wavWriter.appendFloatSamples(scaled, sampleRate)
        totalSamples += scaled.size
        if (streamToSpeaker && audioPlayer != null) {
          audioPlayer.writeStreamingPcm(scaled, sampleRate)
        }
        if (sampleRate > 0) {
          subtitleCues += SubtitleCue(
            index = subtitleCues.size + 1,
            startMs = (cueStartSample * 1000L) / sampleRate,
            endMs = (totalSamples * 1000L) / sampleRate,
            text = chunkText,
          )
        }

        val explicitMs = explicitPauseAfterMs.getOrElse(idx) { 0 }
        if (explicitMs > 0) {
          val silCount = ((sampleRate * explicitMs) / 1000.0).roundToInt()
          if (silCount > 0) {
            val silence = FloatArray(silCount)
            wavWriter.appendFloatSamples(silence, sampleRate)
            totalSamples += silCount
            if (streamToSpeaker && audioPlayer != null) {
              audioPlayer.writeStreamingPcm(silence, sampleRate)
            }
          }
        }

        prevChunkWav = scaled
        totalTokens += TextChunker.estimateTextTokens(chunkText)
        onProgress(SynthesisProgress(idx + 1, flatChunks.size, backendLabel))
      }

      wavWriter.finish(sampleRate)
      if (streamToSpeaker) {
        audioPlayer?.finishStreaming()
      }
      val durationMs = if (sampleRate > 0) (totalSamples * 1000L) / sampleRate else 0L
      return NativeSynthesisOutput(
        wavFile = outputWavFile,
        durationMs = durationMs,
        sampleRateHz = sampleRate,
        tokensProcessed = totalTokens,
        backendUsed = backendLabel,
        subtitleCues = subtitleCues,
      )
    } catch (t: Throwable) {
      wavWriter.abortAndDelete()
      if (streamToSpeaker) {
        audioPlayer?.releaseStreamTrack()
      }
      throw t
    }
  }

  /**
   * Streams 48 kHz float PCM chunks for Android's [android.speech.tts.TextToSpeechService]
   * using the VieNeu v3 Turbo FP32 ONNX + MOSS engine.
   */
  suspend fun synthesizeTurboOnnxForSystemService(
    text: String,
    paths: ResolvedModelPaths,
    params: TtsSynthesisParams,
    pronunciationRules: List<PronunciationRule> = emptyList(),
    onChunk: (samples: FloatArray, sampleRate: Int) -> Boolean,
  ) = withContext(inferenceDispatcher) {
    val hw = cachedHardware ?: NativeTtsBridge.probeHardware(context).also { cachedHardware = it }
    val effectiveText = PronunciationRuleApplier.apply(text, pronunciationRules)
    val plan = VieNeuChunker.normalizeToChunksWithGaps(effectiveText, maxChars = 256)
    if (plan.chunks.isEmpty()) return@withContext

    val (turbo, phonemizer) = getOrInitTurboLocked(paths.modelDir, hw.recommendedThreads)
    val voice = resolveTurboVoiceLocked(turbo, params, paths.modelDir)
    val effectiveDialect = if (params.vieNeuDialect != VieNeuDialect.AUTO) {
      params.vieNeuDialect
    } else {
      voice.dialect
    }
    val temperature = noiseScaleToTurboTemperature(params.noiseScale)
    val sampleRate = turbo.sampleRate
    val pauseScale = if (params.pauseMs <= 0) 0f else (params.pauseMs / 220f).coerceIn(0.35f, 2.5f)
    var prevChunkWav: FloatArray? = null

    for ((idx, chunkText) in plan.chunks.withIndex()) {
      val phones = phonemizer.phonemizeChunk(chunkText, effectiveDialect)
      if (phones.isBlank()) continue
      val rawWav = turbo.infer(
        phonemes = phones,
        voice = voice,
        useRefCodes = params.turboUseRefCodes,
        temperature = temperature,
        topK = params.turboTopK.coerceIn(1, 100),
        topP = params.turboTopP.coerceIn(0.5f, 1.0f),
        repetitionPenalty = params.turboRepetitionPenalty.coerceIn(1.0f, 1.6f),
        speed = params.speed,
        seed = params.seed + idx,
      )
      if (rawWav.isEmpty()) continue
      val prev = prevChunkWav
      if (prev != null && idx - 1 in plan.gaps.indices && pauseScale > 0f) {
        val pad = VieNeuAudioDsp.pausePadSamples(prev, rawWav, sampleRate, plan.gaps[idx - 1].silenceSec * pauseScale)
        if (pad > 0) {
          if (!onChunk(FloatArray(pad), sampleRate)) break
        }
      }
      prevChunkWav = rawWav
      if (!onChunk(rawWav, sampleRate)) break
    }
  }

  /**
   * Synthesizes a multi-speaker dialogue script (mixing any installed offline engines/voices)
   * into one unified WAV file with normalized loudness, configurable inter-turn pauses, and SRT cues.
   */
  suspend fun synthesizeMultiSpeakerScript(
    turns: List<DialogueSynthesisTurn>,
    backendPreference: AccelerationBackend,
    outputWavFile: File,
    interTurnPauseMs: Int = 450,
    normalizeLoudness: Boolean = true,
    pronunciationRules: List<PronunciationRule> = emptyList(),
    onProgress: (SynthesisProgress) -> Unit = {},
  ): NativeSynthesisOutput {
    require(turns.isNotEmpty()) { "Kịch bản không có lời thoại nào." }
    val targetSampleRate = turns.maxOf { it.model.sampleRateHz }.coerceAtLeast(16_000)
    val tempFiles = mutableListOf<File>()
    val wavWriter = WavFileWriter(outputWavFile)
    var totalSamples = 0L
    var totalTokens = 0
    val combinedCues = mutableListOf<SubtitleCue>()

    try {
      for ((idx, turn) in turns.withIndex()) {
        val label = "${turn.speakerLabel} (${idx + 1}/${turns.size})"
        onProgress(SynthesisProgress(idx, turns.size, label))
        val tmpWav = File.createTempFile("nexo_turn_${idx}_", ".wav", context.cacheDir)
        tempFiles += tmpWav

        val turnParams = turn.params.copy(normalizeLoudness = normalizeLoudness)
        val turnOut = synthesizeToWav(
          text = turn.text,
          model = turn.model,
          paths = turn.paths,
          params = turnParams,
          backendPreference = backendPreference,
          outputWavFile = tmpWav,
          streamToSpeaker = false,
          audioPlayer = null,
          pronunciationRules = pronunciationRules,
        )

        val decoded = AudioSampleDecoder.decodeToMonoFloat(tmpWav)
        val resampled = AudioPostProcessor.resampleLinear(decoded.samples, decoded.sampleRate, targetSampleRate)
        val finalSamples = if (normalizeLoudness) {
          AudioPostProcessor.normalizeLoudness(resampled)
        } else {
          resampled
        }
        val turnStartSample = totalSamples
        wavWriter.appendFloatSamples(finalSamples, targetSampleRate)
        totalSamples += finalSamples.size
        totalTokens += turnOut.tokensProcessed

        val turnStartMs = (turnStartSample * 1000L) / targetSampleRate
        val turnEndMs = (totalSamples * 1000L) / targetSampleRate
        if (turnOut.subtitleCues.isNotEmpty()) {
          for (cue in turnOut.subtitleCues) {
            combinedCues += SubtitleCue(
              index = combinedCues.size + 1,
              startMs = turnStartMs + cue.startMs,
              endMs = (turnStartMs + cue.endMs).coerceAtMost(turnEndMs.coerceAtLeast(turnStartMs + 80L)),
              text = "${turn.speakerLabel}: ${cue.text}",
            )
          }
        } else {
          combinedCues += SubtitleCue(
            index = combinedCues.size + 1,
            startMs = turnStartMs,
            endMs = turnEndMs,
            text = "${turn.speakerLabel}: ${SpeechPauseParser.stripPauseTags(turn.text)}",
          )
        }

        if (idx < turns.lastIndex && interTurnPauseMs > 0) {
          val silCount = ((targetSampleRate * interTurnPauseMs) / 1000.0).roundToInt()
          if (silCount > 0) {
            wavWriter.appendFloatSamples(FloatArray(silCount), targetSampleRate)
            totalSamples += silCount
          }
        }
        onProgress(SynthesisProgress(idx + 1, turns.size, label))
      }

      wavWriter.finish(targetSampleRate)
      val durationMs = (totalSamples * 1000L) / targetSampleRate
      return NativeSynthesisOutput(
        wavFile = outputWavFile,
        durationMs = durationMs,
        sampleRateHz = targetSampleRate,
        tokensProcessed = totalTokens,
        backendUsed = "Multi-Speaker (${turns.map { it.speakerLabel }.distinct().size} vai)",
        subtitleCues = combinedCues,
      )
    } catch (t: Throwable) {
      wavWriter.abortAndDelete()
      throw t
    } finally {
      tempFiles.forEach { runCatching { it.delete() } }
    }
  }

  private fun noiseScaleToTurboTemperature(noiseScale: Float): Float {
    val clamped = noiseScale.coerceIn(0.1f, 1.0f)
    return if (clamped <= 0.667f) {
      0.45f + ((clamped - 0.1f) / (0.667f - 0.1f)) * (VieNeuTurboOnnxEngine.DEFAULT_TEMPERATURE - 0.45f)
    } else {
      VieNeuTurboOnnxEngine.DEFAULT_TEMPERATURE +
        ((clamped - 0.667f) / (1.0f - 0.667f)) * (1.00f - VieNeuTurboOnnxEngine.DEFAULT_TEMPERATURE)
    }
  }
}
