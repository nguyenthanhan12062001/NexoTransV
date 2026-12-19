package com.nexo.tts.feature.studio

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.tts.core.data.DocumentSessionRepository
import com.nexo.tts.core.data.DocumentTextExtractor
import com.nexo.tts.core.data.LibraryRepository
import com.nexo.tts.core.data.ModelCatalog
import com.nexo.tts.core.data.ModelInstallState
import com.nexo.tts.core.data.ModelRepository
import com.nexo.tts.core.data.OnlineTtsRepository
import com.nexo.tts.core.data.SettingsRepository
import com.nexo.tts.core.data.SynthesisQueueManager
import com.nexo.tts.core.data.UserSettings
import com.nexo.tts.core.model.AudioLibraryItem
import com.nexo.tts.core.model.BatchTextSplitter
import com.nexo.tts.core.model.CloneTuningPreset
import com.nexo.tts.core.model.ClonedVoiceTuning
import com.nexo.tts.core.model.DialogueScriptParser
import com.nexo.tts.core.model.DocumentSession
import com.nexo.tts.core.model.DocumentSourceType
import com.nexo.tts.core.model.EngineType
import com.nexo.tts.core.model.OnlineProviderType
import com.nexo.tts.core.model.PronunciationRule
import com.nexo.tts.core.model.PronunciationRuleApplier
import com.nexo.tts.core.model.SpeechPreset
import com.nexo.tts.core.model.SpeechPresetDefaults
import com.nexo.tts.core.model.SrtFormatter
import com.nexo.tts.core.model.StudioPreviewSelector
import com.nexo.tts.core.model.SubtitleCue
import com.nexo.tts.core.model.SynthesisJob
import com.nexo.tts.core.model.SynthesisState
import com.nexo.tts.core.model.TokenEstimate
import com.nexo.tts.core.model.TokenEstimator
import com.nexo.tts.core.model.TtsSynthesisParams
import com.nexo.tts.core.model.VieNeuDialect
import com.nexo.tts.core.model.VoiceProfile
import com.nexo.tts.core.nativetts.AudioSampleQualityReport
import com.nexo.tts.core.nativetts.AudioStreamPlayer
import com.nexo.tts.core.nativetts.DialogueSynthesisTurn
import com.nexo.tts.core.nativetts.NativeInferenceExecutor
import com.nexo.tts.core.nativetts.PlaybackUiState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class StudioUiState(
  val text: String = "",
  val tokenEstimate: TokenEstimate = TokenEstimator.estimate("", EngineType.PIPER),
  val isOnlineMode: Boolean = false,
  val selectedVoice: VoiceProfile = ModelCatalog.allVoices().first(),
  val params: TtsSynthesisParams = TtsSynthesisParams(),
  val synthesisState: SynthesisState = SynthesisState.Ready,
  val playback: PlaybackUiState = PlaybackUiState(),
  val availableVoices: List<VoiceProfile> = ModelCatalog.allVoices(),
  val clonedVoices: List<VoiceProfile> = emptyList(),
  val maxSpeakerId: Int = 0,
  val modelStates: Map<String, ModelInstallState> = emptyMap(),
  val favoriteVoiceIds: Set<String> = emptySet(),
  val cloningSamples: List<File> = emptyList(),
  val isEnrollingVoice: Boolean = false,
  val sampleQualityReport: AudioSampleQualityReport? = null,
  val isAnalyzingSample: Boolean = false,
  val lastGeneratedSavedToLibrary: Boolean = true,
  val hasLastSubtitles: Boolean = false,
  val snackbarMessage: String? = null,
  val activePronunciationRulesCount: Int = 0,
  val documentSession: DocumentSession? = null,
  val isExtractingDocument: Boolean = false,
  val highlightTagsInEditor: Boolean = true,
  val speechPresets: List<SpeechPreset> = SpeechPresetDefaults.builtIns(),
  val activeSpeechPresetId: String? = null,
  val isActivePresetModified: Boolean = false,
  val hasHiddenBuiltInPresets: Boolean = false,
  val queueJobs: List<SynthesisJob> = emptyList(),
  val queueOnlyWhileCharging: Boolean = false,
  val isQuickPreviewing: Boolean = false,
  val quickPreviewReady: Boolean = false,
)

class StudioViewModel(
  private val settingsRepository: SettingsRepository,
  private val modelRepository: ModelRepository,
  private val libraryRepository: LibraryRepository,
  private val documentTextExtractor: DocumentTextExtractor,
  private val documentSessionRepository: DocumentSessionRepository,
  private val onlineTtsRepository: OnlineTtsRepository,
  private val inferenceExecutor: NativeInferenceExecutor,
  private val audioPlayer: AudioStreamPlayer,
  private val synthesisQueueManager: SynthesisQueueManager,
  private val cacheDir: File,
  private val onSpeechGenerationCompleted: suspend (voiceName: String, durationMs: Long) -> Unit = { _, _ -> },
  private val onVoiceClonedCompleted: suspend (voiceName: String) -> Unit = {},
) : ViewModel() {

  private val textFlow = MutableStateFlow("")
  private val synthesisFlow = MutableStateFlow<SynthesisState>(SynthesisState.Ready)
  private val savedFlagFlow = MutableStateFlow(true)
  private val hasLastSubtitlesFlow = MutableStateFlow(false)
  private val cloningSamplesFlow = MutableStateFlow(modelRepository.listVoiceCloningSamples())
  private val clonedVoicesFlow = MutableStateFlow(modelRepository.listClonedVoices())
  private val isEnrollingVoiceFlow = MutableStateFlow(false)
  private val sampleQualityFlow = MutableStateFlow<AudioSampleQualityReport?>(null)
  private val isAnalyzingSampleFlow = MutableStateFlow(false)
  private val snackbarFlow = MutableStateFlow<String?>(null)
  private val isExtractingDocFlow = MutableStateFlow(false)
  private val isQuickPreviewingFlow = MutableStateFlow(false)
  private val quickPreviewReadyFlow = MutableStateFlow(false)

  private var draftLoaded = false
  private var activeJob: Job? = null
  private var previewJob: Job? = null
  private var qualityJob: Job? = null
  private var latestSettings = UserSettings()
  private var lastSubtitleCues: List<SubtitleCue> = emptyList()
  private var lastPreviewCacheKey: String? = null
  private var lastPreviewCacheFile: File? = null

  private val primaryStateFlow = combine(
    textFlow,
    settingsRepository.settings,
    modelRepository.observeModels(),
    synthesisFlow,
    audioPlayer.state,
  ) { text, settings, models, synth, playback ->
    PrimaryFlows(text, settings, models, synth, playback)
  }

  private val cloningMetaFlow = combine(
    sampleQualityFlow,
    isAnalyzingSampleFlow,
    hasLastSubtitlesFlow,
  ) { report, analyzing, hasSrt ->
    Triple(report, analyzing, hasSrt)
  }

  private val cloningUiFlow = combine(
    clonedVoicesFlow,
    cloningSamplesFlow,
    isEnrollingVoiceFlow,
    savedFlagFlow,
    snackbarFlow,
  ) { clonedVoices, samples, enrolling, savedFlag, snackbar ->
    CloningFlows(clonedVoices, samples, enrolling, savedFlag, snackbar)
  }

  private val studioExtrasFlow = combine(
    documentSessionRepository.session,
    isExtractingDocFlow,
    synthesisQueueManager.jobs,
    isQuickPreviewingFlow,
    quickPreviewReadyFlow,
  ) { session, extracting, queueJobs, previewing, previewReady ->
    StudioExtrasFlows(session, extracting, queueJobs, previewing, previewReady)
  }

  val uiState: StateFlow<StudioUiState> = combine(
    primaryStateFlow,
    cloningUiFlow,
    cloningMetaFlow,
    studioExtrasFlow,
  ) { primary, clone, meta, extras ->
    val settings = primary.settings
    latestSettings = settings
    if (!draftLoaded && settings.autoSaveDraft && settings.draftText.isNotBlank() && primary.text.isEmpty()) {
      draftLoaded = true
      textFlow.value = settings.draftText
    } else {
      draftLoaded = true
    }

    val clonedMapped = clone.clonedVoices.map { it.copy(isFavorite = it.id in settings.favoriteVoiceIds) }
    val catalogMapped = ModelCatalog.allVoices().map { it.copy(isFavorite = it.id in settings.favoriteVoiceIds) }
    val voices = clonedMapped + catalogMapped
    val pool = voices.filter { it.isOnline == settings.isOnlineMode }
    val selected = pool.firstOrNull { it.id == settings.selectedVoiceId }
      ?: pool.firstOrNull()
      ?: voices.first()

    val effectiveText = textFlow.value
    val activeMaxSpeakerId = if (selected.isOnline) {
      0
    } else {
      ModelCatalog.findModel(selected.modelId)?.maxSpeakerId ?: 0
    }
    val visiblePresets = settings.speechPresets.filterNot { it.isHidden }
    val activePreset = visiblePresets.firstOrNull { it.id == settings.activeSpeechPresetId }
    val presetModified = activePreset != null && !activePreset.matchesParams(settings.synthesisParams)
    val hasHiddenBuiltIns = settings.speechPresets.any { it.isBuiltIn && it.isHidden }

    StudioUiState(
      text = effectiveText,
      tokenEstimate = TokenEstimator.estimate(effectiveText, selected.engine, selected.languageCode),
      isOnlineMode = settings.isOnlineMode,
      selectedVoice = selected,
      params = settings.synthesisParams,
      synthesisState = primary.synth,
      playback = primary.playback,
      availableVoices = voices,
      clonedVoices = clonedMapped,
      maxSpeakerId = activeMaxSpeakerId,
      modelStates = primary.models.associateBy { it.spec.id },
      favoriteVoiceIds = settings.favoriteVoiceIds,
      cloningSamples = clone.samples,
      isEnrollingVoice = clone.enrolling,
      sampleQualityReport = meta.first,
      isAnalyzingSample = meta.second,
      lastGeneratedSavedToLibrary = clone.savedFlag,
      hasLastSubtitles = meta.third,
      snackbarMessage = clone.snackbar,
      activePronunciationRulesCount = settings.pronunciationRules.count { it.isEnabled },
      documentSession = extras.session,
      isExtractingDocument = extras.extracting,
      highlightTagsInEditor = settings.highlightTagsInEditor,
      speechPresets = visiblePresets,
      activeSpeechPresetId = activePreset?.id,
      isActivePresetModified = presetModified,
      hasHiddenBuiltInPresets = hasHiddenBuiltIns,
      queueJobs = extras.queueJobs,
      queueOnlyWhileCharging = settings.queueOnlyWhileCharging,
      isQuickPreviewing = extras.previewing,
      quickPreviewReady = extras.previewReady,
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StudioUiState())

  fun onTextChanged(newText: String) {
    val clipped = newText.take(20_000)
    textFlow.value = clipped
    if (latestSettings.autoSaveDraft) {
      viewModelScope.launch(Dispatchers.IO) { settingsRepository.saveDraft(clipped) }
    }
  }

  fun onSelectOnlineMode(online: Boolean) {
    viewModelScope.launch { settingsRepository.setOnlineMode(online) }
  }

  private fun applyTuningToParams(
    base: TtsSynthesisParams,
    voice: VoiceProfile,
    tuning: ClonedVoiceTuning,
  ): TtsSynthesisParams = base.copy(
    speakerId = voice.speakerId,
    voicePresetKey = voice.presetKey,
    speed = tuning.speed,
    steps = tuning.steps,
    cfg = tuning.cfg,
    sway = tuning.sway,
    noiseScale = tuning.noiseScale,
    vieNeuDialect = tuning.dialect,
    seed = tuning.seed,
    turboTopK = tuning.topK,
    turboTopP = tuning.topP,
    turboRepetitionPenalty = tuning.repetitionPenalty,
    turboUseRefCodes = tuning.useRefCodes,
  )

  fun onSelectVoice(voice: VoiceProfile) {
    viewModelScope.launch {
      if (voice.isCloned && latestSettings.isOnlineMode) {
        settingsRepository.setOnlineMode(false)
      }
      settingsRepository.setSelectedVoice(voice.id)
      val tuning = voice.cloneTuning
      val updatedParams = if (tuning != null) {
        applyTuningToParams(latestSettings.synthesisParams, voice, tuning)
      } else {
        latestSettings.synthesisParams.copy(
          speakerId = voice.speakerId,
          voicePresetKey = voice.presetKey,
          vieNeuDialect = voice.dialect,
        )
      }
      settingsRepository.setSynthesisParams(updatedParams)
    }
  }

  fun onToggleFavorite(voiceId: String) {
    viewModelScope.launch { settingsRepository.toggleFavoriteVoice(voiceId) }
  }

  fun onUpdateParams(params: TtsSynthesisParams) {
    viewModelScope.launch { settingsRepository.setSynthesisParams(params) }
  }

  fun updateClonedVoiceTuning(voice: VoiceProfile, tuning: ClonedVoiceTuning) {
    viewModelScope.launch {
      modelRepository.updateClonedVoiceTuning(voice.id, tuning)
      clonedVoicesFlow.value = modelRepository.listClonedVoices()
      if (latestSettings.selectedVoiceId == voice.id) {
        settingsRepository.setSynthesisParams(
          applyTuningToParams(latestSettings.synthesisParams, voice, tuning),
        )
      }
    }
  }

  fun previewClonedVoice(
    voice: VoiceProfile,
    sampleText: String,
    tuning: ClonedVoiceTuning,
  ) {
    val cleanSample = sampleText.trim()
    if (cleanSample.isEmpty()) return
    viewModelScope.launch {
      modelRepository.updateClonedVoiceTuning(voice.id, tuning)
      clonedVoicesFlow.value = modelRepository.listClonedVoices()
      val effectiveParams = applyTuningToParams(latestSettings.synthesisParams, voice, tuning)
      if (latestSettings.isOnlineMode) {
        settingsRepository.setOnlineMode(false)
      }
      settingsRepository.setSelectedVoice(voice.id)
      settingsRepository.setSynthesisParams(effectiveParams)
      generateSpeech(
        sampleTextOverride = cleanSample,
        voiceOverride = voice.copy(dialect = tuning.dialect, cloneTuning = tuning),
        paramsOverride = effectiveParams,
      )
    }
  }

  fun refreshCloningSamples() {
    cloningSamplesFlow.value = modelRepository.listVoiceCloningSamples()
    clonedVoicesFlow.value = modelRepository.listClonedVoices()
  }

  fun analyzeSampleQuality(uri: Uri, trimStartSec: Float = 0f, trimEndSec: Float = 0f) {
    qualityJob?.cancel()
    qualityJob = viewModelScope.launch {
      isAnalyzingSampleFlow.value = true
      try {
        sampleQualityFlow.value = runCatching {
          inferenceExecutor.analyzeAudioSampleQuality(uri, trimStartSec, trimEndSec)
        }.getOrNull()
      } finally {
        isAnalyzingSampleFlow.value = false
      }
    }
  }

  fun clearSampleQualityReport() {
    qualityJob?.cancel()
    sampleQualityFlow.value = null
    isAnalyzingSampleFlow.value = false
  }

  fun enrollClonedVoice(
    voiceName: String,
    gender: String,
    audioUri: Uri,
    denoise: Boolean,
    successTemplate: String,
    missingModelMessage: String,
    targetModelId: String? = null,
    dialect: VieNeuDialect = VieNeuDialect.AUTO,
    refText: String = "",
    trimStartSec: Float = 0f,
    trimEndSec: Float = 0f,
    extraAudioUris: List<Uri> = emptyList(),
  ) {
    val cleanName = voiceName.trim()
    if (cleanName.isEmpty()) return

    val selectedEngine = uiState.value.selectedVoice.engine
    val turboId = "vieneu-v3-turbo-onnx-fp32"
    val nanoId = "vieneu-v3-nano"
    val turboInstalled = modelRepository.isModelInstalled(turboId)
    val nanoInstalled = modelRepository.isModelInstalled(nanoId)

    val resolvedTargetId = when {
      targetModelId == nanoId || targetModelId == turboId -> targetModelId
      selectedEngine == EngineType.VIENEU_NANO && nanoInstalled -> nanoId
      nanoInstalled -> nanoId
      selectedEngine == EngineType.VIENEU_TURBO_ONNX && turboInstalled -> turboId
      turboInstalled -> turboId
      else -> nanoId
    }

    val paths = modelRepository.resolvePaths(resolvedTargetId)
    if (paths == null || !modelRepository.isModelInstalled(resolvedTargetId)) {
      snackbarFlow.value = missingModelMessage
      return
    }
    viewModelScope.launch {
      isEnrollingVoiceFlow.value = true
      try {
        val targetEngine = if (resolvedTargetId == turboId) {
          EngineType.VIENEU_TURBO_ONNX
        } else {
          EngineType.VIENEU_NANO
        }
        val initialTuning = ClonedVoiceTuning.forPreset(
          preset = CloneTuningPreset.ORIGINAL_PROSODY,
          engine = targetEngine,
          dialect = dialect,
        )
        val (newVoiceId, newPresetKey, savedName) = if (resolvedTargetId == turboId) {
          val record = inferenceExecutor.enrollVieNeuTurboVoice(
            modelDir = paths.modelDir,
            audioUri = audioUri,
            voiceName = cleanName,
            gender = gender,
            denoise = denoise,
            cloningDir = modelRepository.voiceCloningRefDir(),
            refText = refText.trim(),
            dialect = dialect,
            tuning = initialTuning,
            trimStartSec = trimStartSec,
            trimEndSec = trimEndSec,
            extraAudioUris = extraAudioUris,
          )
          Triple("clone_turbo_${record.id}", "clone_turbo:${record.id}", record.name)
        } else {
          val record = inferenceExecutor.enrollVieNeuVoice(
            modelDir = paths.modelDir,
            audioUri = audioUri,
            voiceName = cleanName,
            gender = gender,
            denoise = denoise,
            cloningDir = modelRepository.voiceCloningRefDir(),
            dialect = dialect,
            tuning = initialTuning,
            trimStartSec = trimStartSec,
            trimEndSec = trimEndSec,
            extraAudioUris = extraAudioUris,
          )
          Triple("clone_${record.id}", "clone:${record.id}", record.name)
        }
        val refreshed = modelRepository.listClonedVoices()
        clonedVoicesFlow.value = refreshed
        settingsRepository.setOnlineMode(false)
        settingsRepository.setSelectedVoice(newVoiceId)
        settingsRepository.setSynthesisParams(
          latestSettings.synthesisParams.copy(
            speakerId = 0,
            voicePresetKey = newPresetKey,
            speed = initialTuning.speed,
            steps = initialTuning.steps,
            cfg = initialTuning.cfg,
            sway = initialTuning.sway,
            noiseScale = initialTuning.noiseScale,
            vieNeuDialect = initialTuning.dialect,
            seed = initialTuning.seed,
            turboTopK = initialTuning.topK,
            turboTopP = initialTuning.topP,
            turboRepetitionPenalty = initialTuning.repetitionPenalty,
            turboUseRefCodes = initialTuning.useRefCodes,
          ),
        )
        snackbarFlow.value = String.format(successTemplate, savedName)
        if (latestSettings.completionSoundEnabled) {
          onVoiceClonedCompleted(savedName)
        }
      } catch (t: Throwable) {
        if (t is CancellationException) throw t
        snackbarFlow.value = t.message ?: "Voice cloning failed."
      } finally {
        isEnrollingVoiceFlow.value = false
      }
    }
  }

  fun suggestedClonedVoiceExportFileName(voice: VoiceProfile): String =
    modelRepository.suggestedClonedVoiceExportFileName(voice.id, voice.name)

  fun exportClonedVoice(voice: VoiceProfile, destUri: Uri, exportedTemplate: String) {
    viewModelScope.launch {
      modelRepository.exportClonedVoiceToUri(voice.id, destUri)
        .onSuccess { snackbarFlow.value = String.format(exportedTemplate, voice.name) }
        .onFailure { err -> snackbarFlow.value = err.message ?: "Không thể sao lưu giọng clone." }
    }
  }

  fun importClonedVoice(srcUri: Uri, importedTemplate: String) {
    viewModelScope.launch {
      modelRepository.importClonedVoiceFromUri(srcUri)
        .onSuccess { (name, _) ->
          clonedVoicesFlow.value = modelRepository.listClonedVoices()
          snackbarFlow.value = String.format(importedTemplate, name)
        }
        .onFailure { err -> snackbarFlow.value = err.message ?: "Không thể nhập tệp giọng clone." }
    }
  }

  fun renameClonedVoice(
    voice: VoiceProfile,
    newName: String,
    renamedTemplate: String,
  ) {
    val clean = newName.trim()
    if (clean.isEmpty()) return
    viewModelScope.launch {
      val ok = modelRepository.renameClonedVoice(voice.id, clean)
      if (ok) {
        clonedVoicesFlow.value = modelRepository.listClonedVoices()
        snackbarFlow.value = String.format(renamedTemplate, clean)
      }
    }
  }

  fun importGgufReferenceJson(uri: Uri, importedTemplate: String) {
    viewModelScope.launch {
      modelRepository.importGgufReferenceJson(uri)
        .onSuccess { file ->
          settingsRepository.setSynthesisParams(
            latestSettings.synthesisParams.copy(referenceAudioPath = file.absolutePath),
          )
          snackbarFlow.value = String.format(importedTemplate, file.name)
        }
        .onFailure { err ->
          snackbarFlow.value = err.message ?: "Không thể nạp tệp JSON tham chiếu."
        }
    }
  }

  fun clearGgufReferenceJson() {
    viewModelScope.launch {
      settingsRepository.setSynthesisParams(
        latestSettings.synthesisParams.copy(referenceAudioPath = null),
      )
    }
  }

  fun allocateRecordingCacheFile(): File {
    val recDir = File(cacheDir, "clone_recordings").apply { mkdirs() }
    return File(recDir, "mic_sample_${System.currentTimeMillis()}.wav")
  }

  fun previewAudioSampleSegment(
    context: Context,
    uri: Uri,
    startSec: Float,
    endSec: Float,
    title: String,
  ) {
    audioPlayer.playUriSegment(
      context = context,
      uri = uri,
      startMs = (startSec * 1000f).toLong().coerceAtLeast(0L),
      endMs = (endSec * 1000f).toLong().coerceAtLeast(0L),
      title = title,
      subtitle = "Voice Sample",
    )
  }

  fun stopPlayback() {
    audioPlayer.stop()
  }

  fun showNotice(message: String) {
    snackbarFlow.value = message
  }

  fun deleteClonedVoice(voice: VoiceProfile) {
    viewModelScope.launch {
      modelRepository.deleteClonedVoice(voice.id)
      val refreshed = modelRepository.listClonedVoices()
      clonedVoicesFlow.value = refreshed
      if (latestSettings.selectedVoiceId == voice.id) {
        val fallback = ModelCatalog.allVoices().firstOrNull { it.modelId == voice.modelId }
          ?: ModelCatalog.allVoices().firstOrNull { it.modelId == "vieneu-v3-turbo-onnx-fp32" }
          ?: ModelCatalog.allVoices().firstOrNull { it.modelId == "vieneu-v3-nano" }
          ?: ModelCatalog.allVoices().first()
        onSelectVoice(fallback)
      }
    }
  }

  fun importDocumentFromUri(uri: Uri) {
    viewModelScope.launch {
      isExtractingDocFlow.value = true
      try {
        val extracted = documentTextExtractor.extractFromUri(
          uri = uri,
          skipNonContentEpub = latestSettings.skipNonContentEpub,
        ).getOrThrow()
        val session = documentSessionRepository.openDocument(
          title = extracted.title,
          sourceType = extracted.sourceType,
          rawText = extracted.text,
          author = extracted.author,
          coverBytes = extracted.coverBytes,
          extractedChapters = extracted.chapters,
        )
        if (extracted.sourceType == DocumentSourceType.TXT && extracted.text.length <= 12_000) {
          onTextChanged(extracted.text)
        }
        snackbarFlow.value = "${extracted.sourceType.label}: ${session.title} (${session.totalChunks})"
      } catch (t: Throwable) {
        if (t is CancellationException) throw t
        snackbarFlow.value = t.message ?: "Không thể đọc tệp tài liệu."
      } finally {
        isExtractingDocFlow.value = false
      }
    }
  }

  fun loadCurrentTextAsDocument(defaultTitle: String) {
    val current = uiState.value.text.trim()
    if (current.isEmpty()) return
    viewModelScope.launch {
      val firstLine = current.lineSequence().firstOrNull().orEmpty().take(42).ifBlank { defaultTitle }
      val session = documentSessionRepository.openDocument(
        title = firstLine,
        sourceType = DocumentSourceType.EDITOR,
        rawText = current,
      )
      snackbarFlow.value = "${session.title} (${session.totalChunks})"
    }
  }

  // --- S2: Quick Preview (streaming, hash-cached temp file, never saves to Library) ---
  fun quickPreviewCurrentText(selectionStart: Int = 0, selectionEnd: Int = 0) {
    val state = uiState.value
    val snippet = StudioPreviewSelector.selectPreviewText(
      fullText = state.text,
      selectionStart = selectionStart,
      selectionEnd = selectionEnd,
    )
    if (snippet.isBlank()) return

    val activeVoice = state.selectedVoice
    val activeParams = state.params
    val cacheKey = "${activeVoice.id}:${activeParams.hashCode()}:${snippet.hashCode()}"
    val existingCache = lastPreviewCacheFile
    if (lastPreviewCacheKey == cacheKey && existingCache != null && existingCache.isFile) {
      quickPreviewReadyFlow.value = true
      audioPlayer.playFile(existingCache.absolutePath, activeVoice.name, "Preview")
      return
    }

    cancelQuickPreview()
    activeJob?.cancel()
    previewJob = viewModelScope.launch {
      isQuickPreviewingFlow.value = true
      quickPreviewReadyFlow.value = false
      audioPlayer.stop()
      val outFile = File(cacheDir, "studio_quick_preview_${System.currentTimeMillis()}.wav")
      try {
        if (activeVoice.isOnline) {
          val provider = if (activeVoice.id.contains("gcloud")) OnlineProviderType.GOOGLE_CLOUD else OnlineProviderType.OPENAI
          val cfg = latestSettings.onlineConfigs[provider]
          if (cfg == null || cfg.apiKey.isBlank()) {
            snackbarFlow.value = "Missing API key for ${provider.displayName}."
            return@launch
          }
          val applied = PronunciationRuleApplier.apply(snippet, latestSettings.pronunciationRules)
          onlineTtsRepository.synthesizeToAudioFile(
            text = applied,
            voice = activeVoice,
            speed = activeParams.speed,
            config = cfg,
            outputFile = outFile,
          ).getOrThrow()
          audioPlayer.playFile(outFile.absolutePath, activeVoice.name, provider.displayName)
        } else {
          val modelSpec = ModelCatalog.findModel(activeVoice.modelId)?.takeIf { it.isAvailable }
            ?: error("Mô hình '${activeVoice.modelId}' chưa được cài đặt.")
          modelRepository.ensureEngineDependencies(activeVoice.modelId)
          val paths = modelRepository.resolvePaths(activeVoice.modelId)
            ?: error("Mô hình '${activeVoice.modelId}' chưa được cài đặt.")
          val clampedParams = activeParams.copy(
            speakerId = activeParams.speakerId.coerceIn(0, modelSpec.maxSpeakerId),
            voicePresetKey = activeVoice.presetKey ?: activeParams.voicePresetKey,
          )
          inferenceExecutor.synthesizeToWav(
            text = snippet,
            model = modelSpec,
            paths = paths,
            params = clampedParams,
            backendPreference = latestSettings.accelerationBackend,
            outputWavFile = outFile,
            streamToSpeaker = true,
            audioPlayer = audioPlayer,
            pronunciationRules = latestSettings.pronunciationRules,
          )
        }
        lastPreviewCacheFile?.takeIf { it != outFile }?.delete()
        lastPreviewCacheKey = cacheKey
        lastPreviewCacheFile = outFile
        quickPreviewReadyFlow.value = true
      } catch (_: InterruptedException) {
        outFile.delete()
      } catch (t: Throwable) {
        outFile.delete()
        if (t is CancellationException) throw t
        snackbarFlow.value = t.message ?: "Nghe thử thất bại."
      } finally {
        isQuickPreviewingFlow.value = false
      }
    }
  }

  fun cancelQuickPreview() {
    if (previewJob?.isActive == true) {
      inferenceExecutor.cancelCurrent()
      previewJob?.cancel()
    }
    previewJob = null
    isQuickPreviewingFlow.value = false
  }

  // --- S3: Speech Presets (with optional attached voiceId) ---
  fun applySpeechPreset(preset: SpeechPreset) {
    viewModelScope.launch {
      val current = latestSettings.synthesisParams
      val updated = preset.applyTo(current, uiState.value.selectedVoice.engine)
      settingsRepository.setSynthesisParams(updated)
      settingsRepository.setActiveSpeechPresetId(preset.id)
      val attachedVoiceId = preset.voiceId
      if (!attachedVoiceId.isNullOrBlank()) {
        val voice = uiState.value.availableVoices.firstOrNull { it.id == attachedVoiceId }
        if (voice != null) {
          onSelectVoice(voice)
        }
      }
    }
  }

  fun saveNewSpeechPreset(name: String, attachVoice: Boolean, savedTemplate: String) {
    val cleanName = name.trim()
    if (cleanName.isEmpty()) return
    viewModelScope.launch {
      val currentList = latestSettings.speechPresets
      val uniqueName = SpeechPresetDefaults.deduplicateName(cleanName, currentList)
      val params = latestSettings.synthesisParams
      val newPreset = SpeechPreset(
        id = "user_${UUID.randomUUID().toString().take(8)}",
        name = uniqueName,
        isBuiltIn = false,
        voiceId = if (attachVoice) uiState.value.selectedVoice.id else null,
        speed = params.speed,
        volume = params.volume,
        pauseMs = params.pauseMs,
        noiseScale = params.noiseScale,
      )
      settingsRepository.saveSpeechPresets(currentList + newPreset)
      settingsRepository.setActiveSpeechPresetId(newPreset.id)
      snackbarFlow.value = String.format(savedTemplate, uniqueName)
    }
  }

  fun updateActiveSpeechPreset(updatedTemplate: String) {
    val activeId = latestSettings.activeSpeechPresetId ?: return
    val currentList = latestSettings.speechPresets
    val target = currentList.firstOrNull { it.id == activeId && !it.isBuiltIn } ?: return
    viewModelScope.launch {
      val p = latestSettings.synthesisParams
      val updated = currentList.map { item ->
        if (item.id == activeId) {
          item.copy(
            speed = p.speed,
            volume = p.volume,
            pauseMs = p.pauseMs,
            noiseScale = p.noiseScale,
          )
        } else {
          item
        }
      }
      settingsRepository.saveSpeechPresets(updated)
      snackbarFlow.value = String.format(updatedTemplate, target.name)
    }
  }

  fun renameSpeechPreset(presetId: String, newName: String) {
    val clean = newName.trim()
    if (clean.isEmpty()) return
    viewModelScope.launch {
      val currentList = latestSettings.speechPresets
      val updated = currentList.map { if (it.id == presetId && !it.isBuiltIn) it.copy(name = clean) else it }
      settingsRepository.saveSpeechPresets(updated)
    }
  }

  fun deleteOrHideSpeechPreset(presetId: String) {
    viewModelScope.launch {
      val currentList = latestSettings.speechPresets
      val updated = currentList.mapNotNull { item ->
        when {
          item.id != presetId -> item
          item.isBuiltIn -> item.copy(isHidden = true)
          else -> null
        }
      }
      settingsRepository.saveSpeechPresets(updated)
      if (latestSettings.activeSpeechPresetId == presetId) {
        settingsRepository.setActiveSpeechPresetId(null)
      }
    }
  }

  fun restoreDefaultSpeechPresets() {
    viewModelScope.launch {
      val restored = SpeechPresetDefaults.restoreDefaults(latestSettings.speechPresets)
      settingsRepository.saveSpeechPresets(restored)
    }
  }

  // --- T1: Background Synthesis Queue ---
  fun enqueueCurrentText(splitBatches: Boolean, enqueuedNotice: String) {
    val state = uiState.value
    val raw = state.text.trim()
    if (raw.isEmpty()) return
    val voice = state.selectedVoice
    val baseTitle = raw.lineSequence().firstOrNull().orEmpty().take(42).ifBlank { voice.name }
    val parts = if (splitBatches) BatchTextSplitter.split(raw) else listOf(raw)
    if (parts.isEmpty()) return

    val activePresetName = state.speechPresets.firstOrNull { it.id == state.activeSpeechPresetId }?.name
    val effectiveParams = state.params.copy(
      speakerId = voice.speakerId,
      voicePresetKey = voice.presetKey ?: state.params.voicePresetKey,
      vieNeuDialect = voice.dialect ?: state.params.vieNeuDialect,
    )

    viewModelScope.launch {
      val jobs = parts.mapIndexed { idx, partText ->
        val jobTitle = if (parts.size > 1) "$baseTitle (${idx + 1}/${parts.size})" else baseTitle
        SynthesisJob(
          id = UUID.randomUUID().toString().take(8),
          title = jobTitle,
          text = partText,
          voiceId = voice.id,
          voiceName = voice.name,
          modelId = voice.modelId,
          engine = voice.engine,
          languageLabel = voice.languageLabel,
          isOnline = voice.isOnline,
          params = effectiveParams,
          presetName = activePresetName,
        )
      }
      synthesisQueueManager.enqueueAll(jobs)
      snackbarFlow.value = enqueuedNotice
    }
  }

  fun resumeAllPausedQueueJobs() {
    viewModelScope.launch { synthesisQueueManager.resumeAllPaused() }
  }

  fun retryOrResumeQueueJob(jobId: String) {
    viewModelScope.launch { synthesisQueueManager.retryOrResumeJob(jobId) }
  }

  fun cancelQueueJob(jobId: String) {
    viewModelScope.launch { synthesisQueueManager.cancelJob(jobId) }
  }

  fun clearCompletedQueueJobs() {
    viewModelScope.launch { synthesisQueueManager.clearCompleted() }
  }

  fun setQueueOnlyWhileCharging(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setQueueOnlyWhileCharging(enabled) }
  }

  fun generateSpeech(
    sampleTextOverride: String? = null,
    voiceOverride: VoiceProfile? = null,
    paramsOverride: TtsSynthesisParams? = null,
  ) {
    val state = uiState.value
    val activeVoice = voiceOverride ?: state.selectedVoice
    val activeParams = paramsOverride ?: state.params
    val inputText = (sampleTextOverride ?: state.text).trim()
    if (inputText.isEmpty()) return

    cancelQuickPreview()
    quickPreviewReadyFlow.value = false
    activeJob?.cancel()
    activeJob = viewModelScope.launch {
      synthesisFlow.value = SynthesisState.Preparing
      audioPlayer.stop()
      val startMs = System.currentTimeMillis()
      val outFile = File(cacheDir, "studio_preview_${System.currentTimeMillis()}.wav")
      val rules = latestSettings.pronunciationRules

      try {
        if (activeVoice.isOnline) {
          val provider = if (activeVoice.id.contains("gcloud")) {
            OnlineProviderType.GOOGLE_CLOUD
          } else {
            OnlineProviderType.OPENAI
          }
          val cfg = latestSettings.onlineConfigs[provider]
          if (cfg == null || cfg.apiKey.isBlank()) {
            synthesisFlow.value = SynthesisState.Failed(
              message = "Missing API key for ${provider.displayName}.",
              recoverableAction = "configure_online",
            )
            return@launch
          }
          synthesisFlow.value = SynthesisState.Processing(0, 1, provider.displayName)
          val effectiveOnlineText = PronunciationRuleApplier.apply(inputText, rules)
          onlineTtsRepository.synthesizeToAudioFile(
            text = effectiveOnlineText,
            voice = activeVoice,
            speed = activeParams.speed,
            config = cfg,
            outputFile = outFile,
          ).getOrThrow()
          synthesisFlow.value = SynthesisState.Finalizing
          savedFlagFlow.value = sampleTextOverride != null
          val elapsed = System.currentTimeMillis() - startMs
          val tokens = TokenEstimator.estimate(effectiveOnlineText, EngineType.ONLINE).estimatedTokens
          synthesisFlow.value = SynthesisState.Success(
            outputPath = outFile.absolutePath,
            durationMs = 0L,
            tokensProcessed = tokens,
            elapsedMs = elapsed,
            backendUsed = provider.displayName,
          )
          if (sampleTextOverride == null && latestSettings.completionSoundEnabled) {
            onSpeechGenerationCompleted(activeVoice.name, 0L)
            if (latestSettings.autoPlayAfterGenerate) {
              delay(120L)
            }
          }
          if (latestSettings.autoPlayAfterGenerate || sampleTextOverride != null) {
            audioPlayer.playFile(outFile.absolutePath, activeVoice.name, provider.displayName)
          }
        } else {
          val modelSpec = ModelCatalog.findModel(activeVoice.modelId)?.takeIf { it.isAvailable }
          if (modelSpec == null) {
            synthesisFlow.value = SynthesisState.Failed(
              message = "Offline model '${activeVoice.modelId}' is not installed.",
              recoverableAction = "open_models",
            )
            return@launch
          }

          modelRepository.ensureEngineDependencies(activeVoice.modelId)
          val paths = modelRepository.resolvePaths(activeVoice.modelId)
          if (paths == null) {
            synthesisFlow.value = SynthesisState.Failed(
              message = "Offline model '${activeVoice.modelId}' is not installed.",
              recoverableAction = "open_models",
            )
            return@launch
          }

          val clampedParams = activeParams.copy(
            speakerId = activeParams.speakerId.coerceIn(0, modelSpec.maxSpeakerId),
            voicePresetKey = activeVoice.presetKey ?: activeParams.voicePresetKey,
          )
          val shouldStream = clampedParams.streamWhileGenerating && sampleTextOverride == null
          val output = inferenceExecutor.synthesizeToWav(
            text = inputText,
            model = modelSpec,
            paths = paths,
            params = clampedParams,
            backendPreference = latestSettings.accelerationBackend,
            outputWavFile = outFile,
            streamToSpeaker = shouldStream,
            audioPlayer = if (shouldStream) audioPlayer else null,
            pronunciationRules = rules,
            onProgress = { prog ->
              synthesisFlow.value = SynthesisState.Processing(prog.completedChunks, prog.totalChunks, prog.activeBackend)
            },
          )
          synthesisFlow.value = SynthesisState.Finalizing
          lastSubtitleCues = output.subtitleCues
          hasLastSubtitlesFlow.value = output.subtitleCues.isNotEmpty()
          savedFlagFlow.value = sampleTextOverride != null
          val elapsed = System.currentTimeMillis() - startMs
          synthesisFlow.value = SynthesisState.Success(
            outputPath = output.wavFile.absolutePath,
            durationMs = output.durationMs,
            tokensProcessed = output.tokensProcessed,
            elapsedMs = elapsed,
            backendUsed = output.backendUsed,
          )
          if (sampleTextOverride == null && latestSettings.completionSoundEnabled) {
            onSpeechGenerationCompleted(activeVoice.name, output.durationMs)
            if (!shouldStream && latestSettings.autoPlayAfterGenerate) {
              delay(120L)
            }
          }
          if (!shouldStream && (latestSettings.autoPlayAfterGenerate || sampleTextOverride != null)) {
            audioPlayer.playFile(output.wavFile.absolutePath, activeVoice.name, output.backendUsed)
          }
        }
      } catch (_: InterruptedException) {
        synthesisFlow.value = SynthesisState.Cancelled
      } catch (t: Throwable) {
        if (t is CancellationException) throw t
        synthesisFlow.value = SynthesisState.Failed(t.message ?: "Synthesis failed.")
      }
    }
  }

  fun generateDialogueScript(
    scriptTitle: String,
    scriptText: String,
    speakerVoices: Map<String, VoiceProfile>,
    interTurnPauseMs: Int,
    normalizeLoudness: Boolean,
    savedNotice: String,
  ) {
    val parsedLines = DialogueScriptParser.parse(scriptText)
    if (parsedLines.isEmpty()) {
      snackbarFlow.value = "Kịch bản chưa có lời thoại hợp lệ."
      return
    }
    cancelQuickPreview()
    activeJob?.cancel()
    activeJob = viewModelScope.launch {
      synthesisFlow.value = SynthesisState.Preparing
      audioPlayer.stop()
      val startMs = System.currentTimeMillis()
      try {
        val fallbackOffline = uiState.value.availableVoices.firstOrNull {
          !it.isOnline && modelRepository.isModelInstalled(it.modelId)
        } ?: error("Cần cài ít nhất một mô hình giọng Offline để tạo kịch bản hội thoại.")

        val turns = parsedLines.map { line ->
          val assigned = speakerVoices[line.speakerLabel]?.takeIf {
            !it.isOnline && modelRepository.isModelInstalled(it.modelId)
          } ?: fallbackOffline
          val modelSpec = ModelCatalog.findModel(assigned.modelId)?.takeIf { it.isAvailable }
            ?: error("Mô hình '${assigned.modelId}' cho vai '${line.speakerLabel}' chưa cài đặt.")
          modelRepository.ensureEngineDependencies(assigned.modelId)
          val paths = modelRepository.resolvePaths(assigned.modelId)
            ?: error("Thiếu tệp mô hình '${assigned.modelId}' cho vai '${line.speakerLabel}'.")
          val baseParams = latestSettings.synthesisParams
          val lineParams = assigned.cloneTuning?.let { tuning ->
            applyTuningToParams(baseParams, assigned, tuning)
          } ?: baseParams.copy(
            speakerId = assigned.speakerId.coerceIn(0, modelSpec.maxSpeakerId),
            voicePresetKey = assigned.presetKey,
            vieNeuDialect = assigned.dialect,
          )
          DialogueSynthesisTurn(
            speakerLabel = line.speakerLabel,
            text = line.text,
            model = modelSpec,
            paths = paths,
            params = lineParams,
          )
        }

        val id = UUID.randomUUID().toString().take(8)
        val destWav = libraryRepository.allocateOutputFile(id)
        val output = inferenceExecutor.synthesizeMultiSpeakerScript(
          turns = turns,
          backendPreference = latestSettings.accelerationBackend,
          outputWavFile = destWav,
          interTurnPauseMs = interTurnPauseMs,
          normalizeLoudness = normalizeLoudness,
          pronunciationRules = latestSettings.pronunciationRules,
          onProgress = { prog ->
            synthesisFlow.value = SynthesisState.Processing(prog.completedChunks, prog.totalChunks, prog.activeBackend)
          },
        )
        synthesisFlow.value = SynthesisState.Finalizing
        lastSubtitleCues = output.subtitleCues
        hasLastSubtitlesFlow.value = output.subtitleCues.isNotEmpty()
        val srtPath = if (output.subtitleCues.isNotEmpty()) {
          val srtFile = libraryRepository.allocateSrtFile(id)
          srtFile.writeText(SrtFormatter.format(output.subtitleCues), Charsets.UTF_8)
          srtFile.absolutePath
        } else {
          null
        }
        val cleanTitle = scriptTitle.trim().ifBlank { "Hội thoại (${turns.map { it.speakerLabel }.distinct().size} vai)" }
        val item = AudioLibraryItem(
          id = id,
          title = cleanTitle,
          filePath = destWav.absolutePath,
          durationMs = output.durationMs,
          sizeBytes = destWav.length(),
          createdAtEpochMs = System.currentTimeMillis(),
          voiceName = output.backendUsed,
          languageLabel = "Kịch bản đa giọng",
          isOnline = false,
          engine = turns.first().model.engine,
          tokensUsed = output.tokensProcessed,
          srtFilePath = srtPath,
        )
        libraryRepository.addItem(item)
        savedFlagFlow.value = true
        val elapsed = System.currentTimeMillis() - startMs
        synthesisFlow.value = SynthesisState.Success(
          outputPath = destWav.absolutePath,
          durationMs = output.durationMs,
          tokensProcessed = output.tokensProcessed,
          elapsedMs = elapsed,
          backendUsed = output.backendUsed,
        )
        snackbarFlow.value = savedNotice
        if (latestSettings.completionSoundEnabled) {
          onSpeechGenerationCompleted(cleanTitle, output.durationMs)
        }
        audioPlayer.playFile(destWav.absolutePath, cleanTitle, output.backendUsed)
      } catch (_: InterruptedException) {
        synthesisFlow.value = SynthesisState.Cancelled
      } catch (t: Throwable) {
        if (t is CancellationException) throw t
        synthesisFlow.value = SynthesisState.Failed(t.message ?: "Không thể tổng hợp kịch bản hội thoại.")
      }
    }
  }

  fun handleSharedText(sharedText: String, autoSpeak: Boolean) {
    val clean = sharedText.trim()
    if (clean.isEmpty()) return
    onTextChanged(clean)
    if (autoSpeak) {
      viewModelScope.launch {
        delay(120L)
        generateSpeech(sampleTextOverride = clean)
      }
    }
  }

  fun cancelSynthesis() {
    inferenceExecutor.cancelCurrent()
    activeJob?.cancel()
    audioPlayer.stop()
    synthesisFlow.value = SynthesisState.Cancelled
  }

  fun togglePlayPause() = audioPlayer.togglePlayPause()

  fun seekTo(ms: Long) = audioPlayer.seekTo(ms)

  fun exportLatestSrtToUri(context: Context, destUri: Uri, exportedNotice: String) {
    val cues = lastSubtitleCues
    if (cues.isEmpty()) return
    viewModelScope.launch(Dispatchers.IO) {
      runCatching {
        val srtContent = SrtFormatter.format(cues)
        context.contentResolver.openOutputStream(destUri)?.use { out ->
          out.write(srtContent.toByteArray(Charsets.UTF_8))
        } ?: error("Không thể ghi tệp phụ đề SRT.")
      }.onSuccess {
        snackbarFlow.value = exportedNotice
      }.onFailure { err ->
        snackbarFlow.value = err.message ?: "Xuất phụ đề SRT thất bại."
      }
    }
  }

  fun saveLatestToLibrary(savedNotice: String) {
    val result = uiState.value.synthesisState as? SynthesisState.Success ?: return
    val voice = uiState.value.selectedVoice
    val rawTitle = uiState.value.text.trim().lineSequence().firstOrNull().orEmpty().take(42)
      .ifBlank { voice.name }
    val cuesSnapshot = lastSubtitleCues

    viewModelScope.launch(Dispatchers.IO) {
      val id = UUID.randomUUID().toString().take(8)
      val dest = libraryRepository.allocateOutputFile(id)
      val src = File(result.outputPath)
      if (!src.isFile) return@launch
      src.copyTo(dest, overwrite = true)

      val srtPath = if (cuesSnapshot.isNotEmpty()) {
        val srtFile = libraryRepository.allocateSrtFile(id)
        srtFile.writeText(SrtFormatter.format(cuesSnapshot), Charsets.UTF_8)
        srtFile.absolutePath
      } else {
        null
      }

      val item = AudioLibraryItem(
        id = id,
        title = rawTitle,
        filePath = dest.absolutePath,
        durationMs = uiState.value.playback.durationMs.takeIf { it > 0 } ?: result.durationMs,
        sizeBytes = dest.length(),
        createdAtEpochMs = System.currentTimeMillis(),
        voiceName = voice.name,
        languageLabel = voice.languageLabel,
        isOnline = voice.isOnline,
        engine = voice.engine,
        tokensUsed = result.tokensProcessed,
        srtFilePath = srtPath,
      )
      libraryRepository.addItem(item)
      savedFlagFlow.value = true
      snackbarFlow.value = savedNotice
    }
  }

  fun exportTempSrtFile(): File? {
    val cues = lastSubtitleCues
    if (cues.isEmpty()) return null
    return runCatching {
      File(cacheDir, "studio_share_${System.currentTimeMillis()}.srt").apply {
        writeText(SrtFormatter.format(cues), Charsets.UTF_8)
      }
    }.getOrNull()
  }

  fun showSnackbarMessage(msg: String) {
    snackbarFlow.value = msg
  }

  fun clearSnackbar() {
    snackbarFlow.value = null
  }
}

private data class PrimaryFlows(
  val text: String,
  val settings: UserSettings,
  val models: List<ModelInstallState>,
  val synth: SynthesisState,
  val playback: PlaybackUiState,
)

private data class CloningFlows(
  val clonedVoices: List<VoiceProfile>,
  val samples: List<File>,
  val enrolling: Boolean,
  val savedFlag: Boolean,
  val snackbar: String?,
)

private data class StudioExtrasFlows(
  val session: DocumentSession?,
  val extracting: Boolean,
  val queueJobs: List<SynthesisJob>,
  val previewing: Boolean,
  val previewReady: Boolean,
)
