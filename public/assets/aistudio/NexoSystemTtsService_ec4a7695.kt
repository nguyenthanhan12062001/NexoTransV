package com.example.service

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import com.example.NexoTtsApplication
import com.nexo.tts.core.data.ModelCatalog
import com.nexo.tts.core.model.EngineType
import com.nexo.tts.core.model.LocalAccelerationPolicy
import com.nexo.tts.core.model.PronunciationRuleApplier
import com.nexo.tts.core.model.TextChunker
import com.nexo.tts.core.model.VieNeuDialect
import com.nexo.tts.core.model.VoiceProfile
import com.nexo.tts.core.nativetts.NativeAudioSink
import com.nexo.tts.core.nativetts.NativeTtsBridge
import com.nexo.tts.core.nativetts.SeaG2pPhonemizer
import com.nexo.tts.core.nativetts.SeaViNormalizer
import com.nexo.tts.core.nativetts.VieNeuAudioDsp
import com.nexo.tts.core.nativetts.VieNeuChunker
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class NexoSystemTtsService : TextToSpeechService() {
  @Volatile
  private var stopped = false

  override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
    val iso = lang?.lowercase(Locale.ROOT).orEmpty()
    return when {
      iso in setOf("vie", "vi", "eng", "en") -> TextToSpeech.LANG_AVAILABLE
      else -> TextToSpeech.LANG_NOT_SUPPORTED
    }
  }

  override fun onGetLanguage(): Array<String> = arrayOf("vie", "VNM", "")

  override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int =
    onIsLanguageAvailable(lang, country, variant)

  override fun onGetVoices(): List<Voice> {
    val app = applicationContext as? NexoTtsApplication ?: return emptyList()
    val container = app.container
    val installedOffline = (ModelCatalog.allVoices() + container.modelRepository.listClonedVoices())
      .filter { !it.isOnline && container.modelRepository.isModelInstalled(it.modelId) }
    return installedOffline.map { vp ->
      val loc = when (vp.languageCode.lowercase(Locale.ROOT)) {
        "en", "eng" -> Locale.US
        else -> Locale("vi", "VN")
      }
      Voice(
        vp.id,
        loc,
        Voice.QUALITY_HIGH,
        Voice.LATENCY_NORMAL,
        false,
        emptySet(),
      )
    }
  }

  override fun onIsValidVoiceName(voiceName: String?): Int {
    if (voiceName.isNullOrBlank()) return TextToSpeech.ERROR
    val app = applicationContext as? NexoTtsApplication ?: return TextToSpeech.ERROR
    val container = app.container
    val exists = (ModelCatalog.allVoices() + container.modelRepository.listClonedVoices())
      .any { !it.isOnline && it.id == voiceName && container.modelRepository.isModelInstalled(it.modelId) }
    return if (exists) TextToSpeech.SUCCESS else TextToSpeech.ERROR
  }

  override fun onStop() {
    stopped = true
    NativeTtsBridge.nativeCancel()
    val app = applicationContext as? NexoTtsApplication
    app?.container?.inferenceExecutor?.cancelCurrent()
  }

  private fun resolveVoiceForRequest(
    request: SynthesisRequest,
    selectedVoiceId: String,
    installedOffline: List<VoiceProfile>,
  ): VoiceProfile? {
    if (installedOffline.isEmpty()) return null
    val requestedVoiceName = request.voiceName
    if (!requestedVoiceName.isNullOrBlank()) {
      installedOffline.firstOrNull { it.id == requestedVoiceName }?.let { return it }
    }
    val reqLang = request.language?.lowercase(Locale.ROOT).orEmpty()
    val wantsEn = reqLang == "eng" || reqLang == "en"
    val wantsVi = reqLang == "vie" || reqLang == "vi"
    val selected = installedOffline.firstOrNull { it.id == selectedVoiceId }
    if (selected != null) {
      val selIsEn = selected.languageCode.equals("en", ignoreCase = true)
      if ((!wantsEn && !wantsVi) || (wantsEn && selIsEn) || (wantsVi && !selIsEn)) {
        return selected
      }
    }
    if (wantsEn) {
      installedOffline.firstOrNull { it.languageCode.equals("en", ignoreCase = true) }?.let { return it }
    }
    if (wantsVi) {
      installedOffline.firstOrNull { it.languageCode.equals("vi", ignoreCase = true) }?.let { return it }
    }
    return selected ?: installedOffline.firstOrNull()
  }

  override fun onSynthesizeText(request: SynthesisRequest?, callback: SynthesisCallback?) {
    if (request == null || callback == null) return
    stopped = false
    val text = request.charSequenceText?.toString().orEmpty().trim()
    if (text.isEmpty()) {
      callback.done()
      return
    }

    val app = applicationContext as NexoTtsApplication
    val container = app.container
    val settings = runBlocking { container.settingsRepository.settings.first() }
    val installedOffline = (ModelCatalog.allVoices() + container.modelRepository.listClonedVoices())
      .filter { !it.isOnline && container.modelRepository.isModelInstalled(it.modelId) }
    val voice = resolveVoiceForRequest(request, settings.selectedVoiceId, installedOffline)

    if (voice == null) {
      callback.error()
      return
    }

    val modelSpec = ModelCatalog.findModel(voice.modelId)?.takeIf { it.isAvailable }
    if (modelSpec != null) {
      runCatching { container.modelRepository.ensureEngineDependenciesBlocking(voice.modelId) }
    }
    val paths = container.modelRepository.resolvePaths(voice.modelId)
    if (modelSpec == null || paths == null) {
      callback.error()
      return
    }

    val speed = (request.speechRate / 100.0f).coerceIn(0.5f, 2.0f)

    if (modelSpec.engine == EngineType.VIENEU_NANO || modelSpec.engine == EngineType.VIENEU_TURBO_ONNX) {
      val rate = modelSpec.sampleRateHz
      callback.start(rate, AudioFormat.ENCODING_PCM_16BIT, 1)
      val savedTuning = voice.cloneTuning
      val runtimeDialect = when {
        savedTuning != null -> savedTuning.dialect
        settings.synthesisParams.vieNeuDialect != VieNeuDialect.AUTO -> settings.synthesisParams.vieNeuDialect
        else -> voice.dialect
      }
      val runtimeParams = if (savedTuning != null) {
        settings.synthesisParams.copy(
          speed = speed,
          steps = savedTuning.steps,
          cfg = savedTuning.cfg,
          sway = savedTuning.sway,
          noiseScale = savedTuning.noiseScale,
          speakerId = voice.speakerId,
          voicePresetKey = voice.presetKey ?: settings.synthesisParams.voicePresetKey,
          vieNeuDialect = runtimeDialect,
          seed = savedTuning.seed,
          turboTopK = savedTuning.topK,
          turboTopP = savedTuning.topP,
          turboRepetitionPenalty = savedTuning.repetitionPenalty,
          turboUseRefCodes = savedTuning.useRefCodes,
        )
      } else {
        settings.synthesisParams.copy(
          speed = speed,
          speakerId = voice.speakerId,
          voicePresetKey = voice.presetKey ?: settings.synthesisParams.voicePresetKey,
          vieNeuDialect = runtimeDialect,
        )
      }
      val res = runCatching {
        runBlocking {
          val sink: (FloatArray, Int) -> Boolean = { samples, _ ->
            if (stopped) {
              false
            } else {
              val pcmBytes = ByteArray(samples.size * 2)
              val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
              val vol = runtimeParams.volume
              for (s in samples) {
                bb.putShort(((s * vol).coerceIn(-1f, 1f) * Short.MAX_VALUE).roundToInt().toShort())
              }
              val maxChunk = callback.maxBufferSize
              var offset = 0
              while (offset < pcmBytes.size && !stopped) {
                val len = minOf(maxChunk, pcmBytes.size - offset)
                callback.audioAvailable(pcmBytes, offset, len)
                offset += len
              }
              !stopped
            }
          }
          if (modelSpec.engine == EngineType.VIENEU_TURBO_ONNX) {
            container.inferenceExecutor.synthesizeTurboOnnxForSystemService(
              text = text,
              paths = paths,
              params = runtimeParams,
              pronunciationRules = settings.pronunciationRules,
              onChunk = sink,
            )
          } else {
            container.inferenceExecutor.synthesizeVieNeuForSystemService(
              text = text,
              paths = paths,
              params = runtimeParams,
              pronunciationRules = settings.pronunciationRules,
              onChunk = sink,
            )
          }
        }
      }
      if (res.isFailure) callback.error() else callback.done()
      return
    }

    if (!NativeTtsBridge.isLibraryLoaded) {
      callback.error()
      return
    }

    NativeTtsBridge.nativeBeginSession()
    val hw = NativeTtsBridge.probeHardware(applicationContext)
    val useGpu = modelSpec.engine == EngineType.VIENEU_TURBO &&
      LocalAccelerationPolicy.useGpu(settings.accelerationBackend, hw, modelSpec.engine)
    val initialized = NativeTtsBridge.nativeInitModel(
      engineKind = NativeTtsBridge.engineOrdinal(modelSpec.engine),
      modelDir = paths.modelDir.absolutePath,
      modelFile = paths.modelFile.absolutePath,
      tokensFile = paths.tokensFile?.absolutePath.orEmpty(),
      lexiconFile = paths.lexiconSpec ?: paths.lexiconFile?.absolutePath.orEmpty(),
      voicesFile = paths.voicesFile?.absolutePath.orEmpty(),
      espeakDataDir = paths.espeakDataDir?.absolutePath.orEmpty(),
      codecFile = paths.codecFile?.absolutePath.orEmpty(),
      numThreads = hw.recommendedThreads,
      useGpu = useGpu,
      noiseScale = settings.synthesisParams.noiseScale,
      noiseScaleW = settings.synthesisParams.noiseScaleW,
    ) || (useGpu && NativeTtsBridge.nativeInitModel(
      engineKind = NativeTtsBridge.engineOrdinal(modelSpec.engine),
      modelDir = paths.modelDir.absolutePath,
      modelFile = paths.modelFile.absolutePath,
      tokensFile = paths.tokensFile?.absolutePath.orEmpty(),
      lexiconFile = paths.lexiconSpec ?: paths.lexiconFile?.absolutePath.orEmpty(),
      voicesFile = paths.voicesFile?.absolutePath.orEmpty(),
      espeakDataDir = paths.espeakDataDir?.absolutePath.orEmpty(),
      codecFile = paths.codecFile?.absolutePath.orEmpty(),
      numThreads = hw.recommendedThreads,
      useGpu = false,
      noiseScale = settings.synthesisParams.noiseScale,
      noiseScaleW = settings.synthesisParams.noiseScaleW,
    ))

    if (!initialized) {
      callback.error()
      return
    }

    val rate = modelSpec.sampleRateHz
    callback.start(rate, AudioFormat.ENCODING_PCM_16BIT, 1)
    val effectiveText = PronunciationRuleApplier.apply(text, settings.pronunciationRules)
    val chunks = if (modelSpec.engine == EngineType.VIENEU_TURBO) {
      val dictFile = File(paths.modelDir, "sea_g2p.bin")
      val phonemizer = if (dictFile.isFile && dictFile.length() > 32L) {
        runCatching { SeaG2pPhonemizer.load(dictFile) }.getOrNull()
      } else {
        null
      }
      val plan = VieNeuChunker.normalizeToChunksWithGaps(effectiveText, maxChars = 160)
      plan.chunks.mapIndexedNotNull { idx, rawChunk ->
        val prepared = phonemizer?.phonemizeChunk(rawChunk, settings.synthesisParams.vieNeuDialect)
          ?: SeaViNormalizer.normalize(rawChunk)
        prepared.trim().takeIf { it.isNotEmpty() }?.let {
          com.nexo.tts.core.model.TextChunk(
            index = idx,
            text = it,
            estimatedTokens = TextChunker.estimateTextTokens(rawChunk),
          )
        }
      }
    } else {
      TextChunker.splitIntoChunks(effectiveText, languageCode = modelSpec.languageCode)
    }

    for (chunk in chunks) {
      if (stopped) break
      val rc = NativeTtsBridge.nativeSynthesizeChunk(
        text = chunk.text,
        speed = speed,
        noiseScale = settings.synthesisParams.noiseScale,
        speakerId = settings.synthesisParams.speakerId.coerceIn(0, modelSpec.maxSpeakerId),
        referenceAudioPath = settings.synthesisParams.referenceAudioPath.orEmpty(),
        sink = object : NativeAudioSink {
          override fun onPcmChunk(samples: FloatArray, sampleRate: Int): Boolean {
            if (stopped) return false
            val adjusted = if (modelSpec.engine == EngineType.VIENEU_TURBO && abs(speed - 1.0f) >= 0.02f) {
              VieNeuAudioDsp.timeStretch(samples, sampleRate, speed)
            } else {
              samples
            }
            val pcmBytes = ByteArray(adjusted.size * 2)
            val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (s in adjusted) {
              bb.putShort((s.coerceIn(-1f, 1f) * Short.MAX_VALUE).roundToInt().toShort())
            }
            val maxChunk = callback.maxBufferSize
            var offset = 0
            while (offset < pcmBytes.size && !stopped) {
              val len = minOf(maxChunk, pcmBytes.size - offset)
              callback.audioAvailable(pcmBytes, offset, len)
              offset += len
            }
            return !stopped
          }
        },
      )
      if (rc != 0) break
    }
    callback.done()
  }
}
