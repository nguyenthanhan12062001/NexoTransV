package com.nexo.tts.feature.studio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.tts.core.model.CloneTuningPreset
import com.nexo.tts.core.model.ModelInstallStatus
import com.nexo.tts.core.model.VieNeuDialect
import com.nexo.tts.core.model.VoiceProfile
import com.nexo.tts.core.nativetts.AudioSampleQualityReport
import com.nexo.tts.core.nativetts.SampleQualityGrade
import com.nexo.tts.core.nativetts.VoiceRecorderState
import com.nexo.tts.core.nativetts.VoiceSampleRecorder
import com.nexo.tts.core.ui.R
import com.nexo.tts.core.ui.components.NexoFilterPill
import com.nexo.tts.core.ui.components.NexoVoiceAvatar
import com.nexo.tts.core.ui.components.formatDurationMs
import com.nexo.tts.core.ui.components.formatFileSize
import com.nexo.tts.core.ui.theme.LocalNexoColors
import com.nexo.tts.core.ui.theme.NexoMonoTextStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MODEL_ID_VIENEU_NANO = "vieneu-v3-nano"
private const val MODEL_ID_VIENEU_TURBO_ONNX = "vieneu-v3-turbo-onnx-fp32"

private enum class CloneWorkspaceTab { VOICES, CREATE }

private data class SelectedAudioMeta(
  val uri: Uri,
  val displayName: String,
  val sizeBytes: Long?,
  val durationMs: Long?,
)

@Composable
fun VoiceCloningScreen(
  viewModel: StudioViewModel,
  onNavigateBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onNavigateBack)

  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val snackbarHostState = remember { SnackbarHostState() }

  val nanoInstalled = state.modelStates[MODEL_ID_VIENEU_NANO]?.status == ModelInstallStatus.INSTALLED
  val turboInstalled = state.modelStates[MODEL_ID_VIENEU_TURBO_ONNX]?.status == ModelInstallStatus.INSTALLED

  var activeTab by rememberSaveable {
    mutableStateOf(if (state.clonedVoices.isNotEmpty()) CloneWorkspaceTab.VOICES else CloneWorkspaceTab.CREATE)
  }
  var inspectedCloneId by rememberSaveable {
    mutableStateOf(
      state.selectedVoice.takeIf { it.isCloned }?.id ?: state.clonedVoices.firstOrNull()?.id,
    )
  }
  var wasEnrolling by remember { mutableStateOf(false) }

  var selectedAudio by remember { mutableStateOf<SelectedAudioMeta?>(null) }
  var extraAudioSamples by remember { mutableStateOf<List<SelectedAudioMeta>>(emptyList()) }
  var voiceName by remember { mutableStateOf("") }
  var selectedGender by remember { mutableStateOf("Nữ") }
  var selectedDialect by remember { mutableStateOf(VieNeuDialect.AUTO) }
  var selectedEngineModelId by remember(nanoInstalled, turboInstalled) {
    mutableStateOf(
      when {
        nanoInstalled -> MODEL_ID_VIENEU_NANO
        turboInstalled -> MODEL_ID_VIENEU_TURBO_ONNX
        else -> MODEL_ID_VIENEU_NANO
      },
    )
  }
  var enableDenoise by remember { mutableStateOf(false) }
  var trimStartSec by remember { mutableStateOf(0f) }
  var trimEndSec by remember { mutableStateOf(0f) }
  var renamingVoice by remember { mutableStateOf<VoiceProfile?>(null) }
  var renameDraft by remember { mutableStateOf("") }
  var pendingExportVoice by remember { mutableStateOf<VoiceProfile?>(null) }

  val recorder = remember { VoiceSampleRecorder() }
  val recorderState by recorder.state.collectAsStateWithLifecycle()

  DisposableEffect(Unit) {
    onDispose {
      recorder.cancelAndRelease()
      viewModel.stopPlayback()
    }
  }

  val applySelectedAudio: (SelectedAudioMeta, String?) -> Unit = { meta, fallbackName ->
    selectedAudio = meta
    val totalSec = ((meta.durationMs ?: 0L) / 1000f).coerceAtLeast(0f)
    val defaultCap = if (selectedEngineModelId == MODEL_ID_VIENEU_NANO) 5f else 8f
    trimStartSec = 0f
    trimEndSec = if (totalSec > 1.2f) minOf(totalSec, defaultCap) else totalSec
    if (voiceName.isBlank()) {
      voiceName = fallbackName ?: meta.displayName.substringBeforeLast('.').take(28)
    }
  }

  val micPermissionDeniedMsg = stringResource(R.string.clone_mic_permission_denied)

  val beginMicRecording: () -> Unit = {
    viewModel.stopPlayback()
    val outFile = viewModel.allocateRecordingCacheFile()
    recorder.startRecording(
      context = context,
      outputFile = outFile,
      onCompleted = { recordedFile ->
        val uri = Uri.fromFile(recordedFile)
        val meta = inspectAudioMeta(context, uri)
        val stamp = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        applySelectedAudio(meta, "Bản thu $stamp")
      },
      onError = { errMsg ->
        viewModel.showNotice(errMsg)
      },
    )
  }

  val micPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted ->
    if (granted) {
      beginMicRecording()
    } else {
      viewModel.showNotice(micPermissionDeniedMsg)
    }
  }

  val onToggleMicRecord: () -> Unit = {
    if (recorderState.isRecording) {
      recorder.stopRecording()
    } else {
      val granted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO,
      ) == PackageManager.PERMISSION_GRANTED
      if (granted) {
        beginMicRecording()
      } else {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
      }
    }
  }

  val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) {
      val meta = inspectAudioMeta(context, uri)
      applySelectedAudio(meta, null)
    }
  }

  val extraAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && extraAudioSamples.size < 3) {
      val meta = inspectAudioMeta(context, uri)
      if (extraAudioSamples.none { it.uri == uri }) {
        extraAudioSamples = extraAudioSamples + meta
      }
    }
  }

  val exportedNoticeTemplate = stringResource(R.string.clone_exported_notice)
  val importedNoticeTemplate = stringResource(R.string.clone_imported_notice)

  val exportCloneLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("application/json"),
  ) { uri ->
    val target = pendingExportVoice
    pendingExportVoice = null
    if (uri != null && target != null) {
      viewModel.exportClonedVoice(target, uri, exportedNoticeTemplate)
    }
  }

  val importCloneLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) {
      viewModel.importClonedVoice(uri, importedNoticeTemplate)
    }
  }

  LaunchedEffect(selectedAudio?.uri, trimStartSec, trimEndSec) {
    val cur = selectedAudio
    if (cur == null) {
      viewModel.clearSampleQualityReport()
    } else {
      viewModel.analyzeSampleQuality(cur.uri, trimStartSec, trimEndSec)
    }
  }

  // Keep inspectedCloneId valid and auto-switch to Voices tab after enrolling a new clone
  LaunchedEffect(state.isEnrollingVoice, state.clonedVoices, state.selectedVoice.id) {
    if (wasEnrolling && !state.isEnrollingVoice && state.selectedVoice.isCloned) {
      inspectedCloneId = state.selectedVoice.id
      activeTab = CloneWorkspaceTab.VOICES
      selectedAudio = null
      extraAudioSamples = emptyList()
      voiceName = ""
      trimStartSec = 0f
      trimEndSec = 0f
      viewModel.clearSampleQualityReport()
    }
    wasEnrolling = state.isEnrollingVoice

    if (inspectedCloneId == null || state.clonedVoices.none { it.id == inspectedCloneId }) {
      inspectedCloneId = state.selectedVoice.takeIf { it.isCloned }?.id
        ?: state.clonedVoices.firstOrNull()?.id
    }
  }

  LaunchedEffect(state.snackbarMessage) {
    state.snackbarMessage?.let {
      snackbarHostState.showSnackbar(it)
      viewModel.clearSnackbar()
    }
  }

  val inspectedClone = state.clonedVoices.firstOrNull { it.id == inspectedCloneId }
    ?: state.clonedVoices.firstOrNull()
  val enrolledTemplate = stringResource(R.string.clone_enrolled_notice)
  val renamedTemplate = stringResource(R.string.clone_renamed_notice)
  val missingModelNotice = stringResource(R.string.clone_missing_model_notice)

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    snackbarHost = { SnackbarHost(snackbarHostState) },
    containerColor = MaterialTheme.colorScheme.background,
  ) { innerPadding ->
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(innerPadding),
      contentAlignment = Alignment.TopCenter,
    ) {
      val isWide = maxWidth >= 780.dp
      Column(
        modifier = Modifier
          .widthIn(max = if (isWide) 980.dp else 820.dp)
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        // Header
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          IconButton(
            onClick = onNavigateBack,
            modifier = Modifier.testTag("clone_back_button"),
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
          }
          Text(
            text = stringResource(R.string.title_voice_cloning),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
          )
          OutlinedButton(
            onClick = { importCloneLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
            modifier = Modifier
              .heightIn(min = 42.dp)
              .testTag("clone_import_json_button"),
          ) {
            Icon(Icons.Filled.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.clone_import_json_cta), maxLines = 1)
          }
        }

        // Dedicated 2-tab workspace switch
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          NexoFilterPill(
            label = stringResource(R.string.clone_tab_voices, state.clonedVoices.size),
            selected = activeTab == CloneWorkspaceTab.VOICES,
            onClick = { activeTab = CloneWorkspaceTab.VOICES },
            modifier = Modifier.testTag("clone_tab_voices"),
          )
          NexoFilterPill(
            label = stringResource(R.string.clone_tab_create),
            selected = activeTab == CloneWorkspaceTab.CREATE,
            onClick = { activeTab = CloneWorkspaceTab.CREATE },
            modifier = Modifier.testTag("clone_tab_create"),
          )
        }

        if (state.isEnrollingVoice) {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
          ) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = stringResource(R.string.clone_enrolling_progress),
                style = MaterialTheme.typography.bodyMedium,
              )
              LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
          }
        }

        when (activeTab) {
          CloneWorkspaceTab.VOICES -> {
            if (state.clonedVoices.isEmpty()) {
              Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                  horizontalAlignment = Alignment.CenterHorizontally,
                  verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                  Text(
                    text = stringResource(R.string.clone_empty_list),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                  )
                  Button(
                    onClick = { activeTab = CloneWorkspaceTab.CREATE },
                    modifier = Modifier
                      .heightIn(min = 48.dp)
                      .testTag("clone_empty_create_cta"),
                  ) {
                    Text(stringResource(R.string.clone_tab_create))
                  }
                }
              }
            } else if (isWide && inspectedClone != null) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top,
              ) {
                SavedClonedVoicesList(
                  voices = state.clonedVoices,
                  inspectedId = inspectedClone.id,
                  activeStudioVoiceId = state.selectedVoice.id,
                  onSelectClone = { inspectedCloneId = it.id },
                  onExportClone = { target ->
                    pendingExportVoice = target
                    exportCloneLauncher.launch(viewModel.suggestedClonedVoiceExportFileName(target))
                  },
                  onRenameClone = { target ->
                    renamingVoice = target
                    renameDraft = stripCloneSuffix(target.name)
                  },
                  onDeleteClone = viewModel::deleteClonedVoice,
                  modifier = Modifier.weight(0.42f),
                )
                VoiceCloneTuningPanel(
                  voice = inspectedClone,
                  synthesisState = state.synthesisState,
                  playback = state.playback,
                  onUpdateTuning = { viewModel.updateClonedVoiceTuning(inspectedClone, it) },
                  onPreviewVoice = { sample, tuning ->
                    viewModel.previewClonedVoice(inspectedClone, sample, tuning)
                  },
                  onStopPreview = { viewModel.cancelSynthesis() },
                  onUseInStudio = { tuning ->
                    viewModel.updateClonedVoiceTuning(inspectedClone, tuning)
                    viewModel.onSelectVoice(inspectedClone.copy(dialect = tuning.dialect, cloneTuning = tuning))
                    onNavigateBack()
                  },
                  modifier = Modifier.weight(0.58f),
                )
              }
            } else {
              SavedClonedVoicesList(
                voices = state.clonedVoices,
                inspectedId = inspectedClone?.id,
                activeStudioVoiceId = state.selectedVoice.id,
                onSelectClone = { inspectedCloneId = it.id },
                onExportClone = { target ->
                  pendingExportVoice = target
                  exportCloneLauncher.launch(viewModel.suggestedClonedVoiceExportFileName(target))
                },
                onRenameClone = { target ->
                  renamingVoice = target
                  renameDraft = stripCloneSuffix(target.name)
                },
                onDeleteClone = viewModel::deleteClonedVoice,
              )
              if (inspectedClone != null) {
                VoiceCloneTuningPanel(
                  voice = inspectedClone,
                  synthesisState = state.synthesisState,
                  playback = state.playback,
                  onUpdateTuning = { viewModel.updateClonedVoiceTuning(inspectedClone, it) },
                  onPreviewVoice = { sample, tuning ->
                    viewModel.previewClonedVoice(inspectedClone, sample, tuning)
                  },
                  onStopPreview = { viewModel.cancelSynthesis() },
                  onUseInStudio = { tuning ->
                    viewModel.updateClonedVoiceTuning(inspectedClone, tuning)
                    viewModel.onSelectVoice(inspectedClone.copy(dialect = tuning.dialect, cloneTuning = tuning))
                    onNavigateBack()
                  },
                )
              }
            }
          }

          CloneWorkspaceTab.CREATE -> {
            CreateCloneTabContent(
              selectedAudio = selectedAudio,
              extraAudioSamples = extraAudioSamples,
              sampleQualityReport = state.sampleQualityReport,
              isAnalyzingSample = state.isAnalyzingSample,
              recorderState = recorderState,
              isPreviewPlaying = state.playback.isPlaying,
              trimStartSec = trimStartSec,
              trimEndSec = trimEndSec,
              voiceName = voiceName,
              selectedGender = selectedGender,
              selectedDialect = selectedDialect,
              selectedEngineModelId = selectedEngineModelId,
              enableDenoise = enableDenoise,
              nanoInstalled = nanoInstalled,
              turboInstalled = turboInstalled,
              isEnrollingVoice = state.isEnrollingVoice,
              onPickAudio = { audioPicker.launch(arrayOf("audio/*")) },
              onAddExtraSample = { extraAudioPicker.launch(arrayOf("audio/*")) },
              onRemoveExtraSample = { target ->
                extraAudioSamples = extraAudioSamples.filterNot { it.uri == target.uri }
              },
              onToggleMicRecord = onToggleMicRecord,
              onTrimRangeChange = { start, end ->
                trimStartSec = start
                trimEndSec = end
              },
              onTogglePreviewSegment = { meta ->
                if (state.playback.isPlaying) {
                  viewModel.stopPlayback()
                } else {
                  viewModel.previewAudioSampleSegment(
                    context = context,
                    uri = meta.uri,
                    startSec = trimStartSec,
                    endSec = trimEndSec,
                    title = meta.displayName,
                  )
                }
              },
              onVoiceNameChange = { voiceName = it },
              onSelectGender = { selectedGender = it },
              onSelectDialect = { selectedDialect = it },
              onSelectEngine = { selectedEngineModelId = it },
              onToggleDenoise = { enableDenoise = it },
              onClearSelection = {
                viewModel.stopPlayback()
                viewModel.clearSampleQualityReport()
                selectedAudio = null
                extraAudioSamples = emptyList()
                trimStartSec = 0f
                trimEndSec = 0f
              },
              onCreateClone = { meta ->
                viewModel.stopPlayback()
                viewModel.enrollClonedVoice(
                  voiceName = voiceName,
                  gender = selectedGender,
                  audioUri = meta.uri,
                  denoise = enableDenoise,
                  successTemplate = enrolledTemplate,
                  missingModelMessage = missingModelNotice,
                  targetModelId = selectedEngineModelId,
                  dialect = selectedDialect,
                  trimStartSec = trimStartSec,
                  trimEndSec = trimEndSec,
                  extraAudioUris = extraAudioSamples.map { it.uri },
                )
              },
            )
          }
        }

        Spacer(Modifier.height(12.dp))
      }
    }
  }

  renamingVoice?.let { target ->
    AlertDialog(
      onDismissRequest = { renamingVoice = null },
      title = { Text(stringResource(R.string.clone_rename_title)) },
      text = {
        OutlinedTextField(
          value = renameDraft,
          onValueChange = { renameDraft = it.take(40) },
          label = { Text(stringResource(R.string.clone_name_label)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("clone_rename_input"),
        )
      },
      confirmButton = {
        Button(
          onClick = {
            viewModel.renameClonedVoice(target, renameDraft, renamedTemplate)
            renamingVoice = null
          },
          enabled = renameDraft.isNotBlank(),
          modifier = Modifier.testTag("clone_rename_confirm"),
        ) {
          Text(stringResource(R.string.action_save))
        }
      },
      dismissButton = {
        TextButton(onClick = { renamingVoice = null }) {
          Text(stringResource(R.string.action_cancel))
        }
      },
    )
  }
}

@Composable
private fun SavedClonedVoicesList(
  voices: List<VoiceProfile>,
  inspectedId: String?,
  activeStudioVoiceId: String,
  onSelectClone: (VoiceProfile) -> Unit,
  onExportClone: (VoiceProfile) -> Unit,
  onRenameClone: (VoiceProfile) -> Unit,
  onDeleteClone: (VoiceProfile) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    voices.forEach { voice ->
      val isInspected = voice.id == inspectedId
      val isStudioActive = voice.id == activeStudioVoiceId
      val preset = voice.cloneTuning?.preset ?: CloneTuningPreset.ORIGINAL_PROSODY
      val dialectLabel = stringResource(dialectLabelRes(voice.cloneTuning?.dialect ?: voice.dialect))
      val engineLabel = stringResource(engineBadgeRes(voice.engine))
      val presetLabel = stringResource(clonePresetLabelRes(preset))

      Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isInspected) {
          MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
        } else {
          MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
          width = if (isInspected) 1.5.dp else 1.dp,
          color = if (isInspected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier
          .fillMaxWidth()
          .clickable { onSelectClone(voice) }
          .testTag("clone_saved_card_${voice.id}"),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          NexoVoiceAvatar(
            name = voice.name,
            isOnline = false,
            isCloned = true,
            size = 42.dp,
          )
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            Text(
              text = voice.name,
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = "$engineLabel · $dialectLabel",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = presetLabel,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          if (isStudioActive) {
            Icon(
              imageVector = Icons.Filled.CheckCircle,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(20.dp),
            )
          }
          IconButton(
            onClick = { onExportClone(voice) },
            modifier = Modifier.testTag("clone_export_${voice.id}"),
          ) {
            Icon(
              imageVector = Icons.Filled.FileDownload,
              contentDescription = stringResource(R.string.clone_export_json_cd),
              tint = MaterialTheme.colorScheme.primary,
            )
          }
          IconButton(
            onClick = { onRenameClone(voice) },
            modifier = Modifier.testTag("clone_rename_${voice.id}"),
          ) {
            Icon(
              imageVector = Icons.Outlined.Edit,
              contentDescription = stringResource(R.string.cd_rename_clone),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          IconButton(
            onClick = { onDeleteClone(voice) },
            modifier = Modifier.testTag("clone_delete_${voice.id}"),
          ) {
            Icon(
              imageVector = Icons.Outlined.DeleteOutline,
              contentDescription = stringResource(R.string.action_delete),
              tint = MaterialTheme.colorScheme.error,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun CreateCloneTabContent(
  selectedAudio: SelectedAudioMeta?,
  extraAudioSamples: List<SelectedAudioMeta>,
  sampleQualityReport: AudioSampleQualityReport?,
  isAnalyzingSample: Boolean,
  recorderState: VoiceRecorderState,
  isPreviewPlaying: Boolean,
  trimStartSec: Float,
  trimEndSec: Float,
  voiceName: String,
  selectedGender: String,
  selectedDialect: VieNeuDialect,
  selectedEngineModelId: String,
  enableDenoise: Boolean,
  nanoInstalled: Boolean,
  turboInstalled: Boolean,
  isEnrollingVoice: Boolean,
  onPickAudio: () -> Unit,
  onAddExtraSample: () -> Unit,
  onRemoveExtraSample: (SelectedAudioMeta) -> Unit,
  onToggleMicRecord: () -> Unit,
  onTrimRangeChange: (Float, Float) -> Unit,
  onTogglePreviewSegment: (SelectedAudioMeta) -> Unit,
  onVoiceNameChange: (String) -> Unit,
  onSelectGender: (String) -> Unit,
  onSelectDialect: (VieNeuDialect) -> Unit,
  onSelectEngine: (String) -> Unit,
  onToggleDenoise: (Boolean) -> Unit,
  onClearSelection: () -> Unit,
  onCreateClone: (SelectedAudioMeta) -> Unit,
) {
  // Glowing acoustic hero section
  Surface(
    shape = RoundedCornerShape(22.dp),
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(
      width = if (recorderState.isRecording) 1.5.dp else 1.dp,
      color = if (recorderState.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant,
    ),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 20.dp, vertical = 22.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Box(
        modifier = Modifier
          .size(88.dp)
          .background(
            brush = Brush.radialGradient(
              colors = listOf(
                (if (recorderState.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary).copy(alpha = 0.28f),
                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.12f),
                Color.Transparent,
              ),
            ),
            shape = CircleShape,
          ),
        contentAlignment = Alignment.Center,
      ) {
        Surface(
          shape = CircleShape,
          color = MaterialTheme.colorScheme.surfaceContainerHigh,
          border = BorderStroke(
            1.5.dp,
            (if (recorderState.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary).copy(alpha = 0.7f),
          ),
          modifier = Modifier.size(60.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = if (recorderState.isRecording) Icons.Filled.Stop else Icons.Filled.Mic,
              contentDescription = null,
              tint = if (recorderState.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(28.dp),
            )
          }
        }
      }

      Text(
        text = stringResource(R.string.clone_hero_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
      )
      Text(
        text = if (recorderState.isRecording) {
          stringResource(R.string.clone_recording_hint)
        } else {
          stringResource(R.string.clone_hero_desc)
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (recorderState.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )

      if (recorderState.isRecording) {
        LinearProgressIndicator(
          progress = { recorderState.amplitude.coerceIn(0.05f, 1f) },
          color = MaterialTheme.colorScheme.error,
          modifier = Modifier.fillMaxWidth(),
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Button(
          onClick = onToggleMicRecord,
          enabled = !isEnrollingVoice,
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(
            containerColor = if (recorderState.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            contentColor = if (recorderState.isRecording) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
          ),
          modifier = Modifier
            .weight(1f)
            .heightIn(min = 52.dp)
            .testTag("clone_record_mic_cta"),
        ) {
          Icon(
            imageVector = if (recorderState.isRecording) Icons.Filled.Stop else Icons.Filled.Mic,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(
            text = if (recorderState.isRecording) {
              stringResource(R.string.clone_record_stop_cta, formatDurationMs(recorderState.elapsedMs))
            } else {
              stringResource(R.string.clone_record_cta)
            },
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        OutlinedButton(
          onClick = onPickAudio,
          enabled = !isEnrollingVoice && !recorderState.isRecording,
          shape = RoundedCornerShape(14.dp),
          modifier = Modifier
            .weight(1f)
            .heightIn(min = 52.dp)
            .testTag("clone_pick_file_cta"),
        ) {
          Icon(Icons.Outlined.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(
            text = stringResource(R.string.clone_pick_file_cta),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
  }

  selectedAudio?.let { meta ->
    val totalDurationSec = ((meta.durationMs ?: 0L) / 1000f).coerceAtLeast(0f)
    Surface(
      shape = RoundedCornerShape(18.dp),
      color = MaterialTheme.colorScheme.surface,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
            imageVector = Icons.Filled.AudioFile,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
          )
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.clone_selected_file_label),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
              text = meta.displayName,
              style = MaterialTheme.typography.titleSmall,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            val infoParts = buildList {
              meta.durationMs?.takeIf { it > 0L }?.let { add(formatDurationMs(it)) }
              meta.sizeBytes?.takeIf { it > 0L }?.let { add(formatFileSize(it)) }
            }
            if (infoParts.isNotEmpty()) {
              Text(
                text = infoParts.joinToString(" · "),
                style = NexoMonoTextStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }

        if (totalDurationSec > 1.2f) {
          val safeStart = trimStartSec.coerceIn(0f, (totalDurationSec - 0.5f).coerceAtLeast(0f))
          val safeEnd = trimEndSec.coerceIn(safeStart + 0.5f, totalDurationSec)
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  Icon(
                    imageVector = Icons.Filled.ContentCut,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                  )
                  Text(
                    text = stringResource(R.string.clone_trim_title),
                    style = MaterialTheme.typography.labelLarge,
                  )
                }
                Text(
                  text = stringResource(
                    R.string.clone_trim_range_format,
                    safeStart,
                    safeEnd,
                    (safeEnd - safeStart).coerceAtLeast(0f),
                  ),
                  style = NexoMonoTextStyle,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
              RangeSlider(
                value = safeStart..safeEnd,
                onValueChange = { range ->
                  val newStart = range.start.coerceIn(0f, (totalDurationSec - 0.5f).coerceAtLeast(0f))
                  val newEnd = range.endInclusive.coerceIn(newStart + 0.5f, totalDurationSec)
                  onTrimRangeChange(newStart, newEnd)
                },
                valueRange = 0f..totalDurationSec,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("clone_trim_range_slider"),
              )
              OutlinedButton(
                onClick = { onTogglePreviewSegment(meta) },
                modifier = Modifier
                  .fillMaxWidth()
                  .heightIn(min = 44.dp)
                  .testTag("clone_trim_preview_button"),
              ) {
                Icon(
                  imageVector = if (isPreviewPlaying) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                  text = stringResource(
                    if (isPreviewPlaying) R.string.clone_trim_preview_stop else R.string.clone_trim_preview_play,
                  ),
                )
              }
            }
          }
        }

        // Real-time DSP Sample Quality Meter
        if (isAnalyzingSample) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = stringResource(R.string.clone_quality_analyzing),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        } else if (sampleQualityReport != null) {
          val (badgeColor, titleRes) = when (sampleQualityReport.grade) {
            SampleQualityGrade.GOOD -> LocalNexoColors.current.success to R.string.clone_quality_good
            SampleQualityGrade.FAIR -> MaterialTheme.colorScheme.tertiary to R.string.clone_quality_fair
            SampleQualityGrade.POOR -> MaterialTheme.colorScheme.error to R.string.clone_quality_poor
          }
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = badgeColor.copy(alpha = 0.12f),
            border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("clone_sample_quality_card"),
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Icon(
                  imageVector = if (sampleQualityReport.grade == SampleQualityGrade.GOOD) {
                    Icons.Filled.CheckCircle
                  } else {
                    Icons.Filled.WarningAmber
                  },
                  contentDescription = null,
                  tint = badgeColor,
                  modifier = Modifier.size(16.dp),
                )
                Text(
                  text = stringResource(titleRes),
                  style = MaterialTheme.typography.labelLarge,
                  color = badgeColor,
                  fontWeight = FontWeight.SemiBold,
                )
              }
              Text(
                text = stringResource(
                  R.string.clone_quality_metrics,
                  sampleQualityReport.activeSpeechSec,
                  sampleQualityReport.estimatedSnrDb,
                ),
                style = NexoMonoTextStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              sampleQualityReport.warnings.forEach { warn ->
                Text(
                  text = "• $warn",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurface,
                )
              }
            }
          }
        }

        // Multi-sample embedding averaging (up to 3 extra samples)
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = stringResource(R.string.clone_extra_samples_title, extraAudioSamples.size),
              style = MaterialTheme.typography.labelLarge,
            )
            Text(
              text = stringResource(R.string.clone_extra_samples_hint),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            extraAudioSamples.forEach { extra ->
              Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Icon(
                  imageVector = Icons.Filled.AudioFile,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(16.dp),
                )
                Text(
                  text = extra.displayName,
                  style = MaterialTheme.typography.bodySmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onRemoveExtraSample(extra) }) {
                  Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.action_delete),
                    modifier = Modifier.size(16.dp),
                  )
                }
              }
            }
            if (extraAudioSamples.size < 3) {
              OutlinedButton(
                onClick = onAddExtraSample,
                enabled = !isEnrollingVoice,
                modifier = Modifier
                  .fillMaxWidth()
                  .heightIn(min = 44.dp)
                  .testTag("clone_add_extra_sample_button"),
              ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.clone_extra_samples_add))
              }
            }
          }
        }

        OutlinedTextField(
          value = voiceName,
          onValueChange = onVoiceNameChange,
          label = { Text(stringResource(R.string.clone_name_label)) },
          placeholder = { Text(stringResource(R.string.clone_name_hint)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("clone_name_input"),
        )

        Text(
          text = stringResource(R.string.clone_gender_label),
          style = MaterialTheme.typography.labelLarge,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          NexoFilterPill(
            label = stringResource(R.string.picker_filter_female),
            selected = selectedGender == "Nữ",
            onClick = { onSelectGender("Nữ") },
          )
          NexoFilterPill(
            label = stringResource(R.string.picker_filter_male),
            selected = selectedGender == "Nam",
            onClick = { onSelectGender("Nam") },
          )
          NexoFilterPill(
            label = stringResource(R.string.clone_gender_neutral),
            selected = selectedGender == "Trung tính",
            onClick = { onSelectGender("Trung tính") },
          )
        }

        Text(
          text = stringResource(R.string.clone_engine_label),
          style = MaterialTheme.typography.labelLarge,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          CloneEngineOptionCard(
            title = stringResource(R.string.clone_engine_nano_title),
            description = stringResource(R.string.clone_engine_nano_desc),
            recommendedBadge = stringResource(R.string.clone_engine_recommended_badge),
            isInstalled = nanoInstalled,
            isSelected = selectedEngineModelId == MODEL_ID_VIENEU_NANO,
            onClick = { onSelectEngine(MODEL_ID_VIENEU_NANO) },
            testTag = "clone_engine_nano_card",
          )
          CloneEngineOptionCard(
            title = stringResource(R.string.clone_engine_turbo_title),
            description = stringResource(R.string.clone_engine_turbo_desc),
            recommendedBadge = null,
            isInstalled = turboInstalled,
            isSelected = selectedEngineModelId == MODEL_ID_VIENEU_TURBO_ONNX,
            onClick = { onSelectEngine(MODEL_ID_VIENEU_TURBO_ONNX) },
            testTag = "clone_engine_turbo_card",
          )
        }

        if (selectedEngineModelId == MODEL_ID_VIENEU_TURBO_ONNX) {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalAlignment = Alignment.Top,
            ) {
              Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = stringResource(R.string.clone_turbo_accent_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
            }
          }
        }

        VieNeuDialectSelector(
          selected = selectedDialect,
          onSelect = onSelectDialect,
        )

        Row(
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onToggleDenoise(!enableDenoise) }
            .padding(vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(
            modifier = Modifier
              .weight(1f)
              .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            Text(
              text = stringResource(R.string.clone_denoise_label),
              style = MaterialTheme.typography.bodyMedium,
            )
            Text(
              text = stringResource(R.string.clone_denoise_hint),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Switch(
            checked = enableDenoise,
            onCheckedChange = onToggleDenoise,
            modifier = Modifier.testTag("clone_denoise_switch"),
          )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          OutlinedButton(
            onClick = onClearSelection,
            modifier = Modifier.heightIn(min = 48.dp),
          ) {
            Text(stringResource(R.string.action_cancel))
          }
          Button(
            onClick = { onCreateClone(meta) },
            enabled = voiceName.isNotBlank() && !isEnrollingVoice,
            colors = ButtonDefaults.buttonColors(
              containerColor = MaterialTheme.colorScheme.primary,
              contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = Modifier
              .weight(1f)
              .heightIn(min = 48.dp)
              .testTag("clone_create_cta"),
          ) {
            Text(stringResource(R.string.clone_create_cta))
          }
        }
      }
    }
  }
}

@Composable
private fun CloneEngineOptionCard(
  title: String,
  description: String,
  recommendedBadge: String?,
  isInstalled: Boolean,
  isSelected: Boolean,
  onClick: () -> Unit,
  testTag: String,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = if (isSelected) {
      MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    } else {
      MaterialTheme.colorScheme.surfaceContainerLow
    },
    border = BorderStroke(
      width = if (isSelected) 1.5.dp else 1.dp,
      color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
    ),
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 56.dp)
      .clickable(onClick = onClick)
      .testTag(testTag),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.weight(1f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (recommendedBadge != null) {
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
          ) {
            Text(
              text = recommendedBadge,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
          }
        }
        Text(
          text = stringResource(if (isInstalled) R.string.clone_engine_ready else R.string.clone_engine_missing),
          style = MaterialTheme.typography.labelSmall,
          color = if (isInstalled) LocalNexoColors.current.success else MaterialTheme.colorScheme.error,
        )
      }
      Text(
        text = description,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

private fun inspectAudioMeta(context: Context, uri: Uri): SelectedAudioMeta {
  var displayName = uri.lastPathSegment ?: "sample.wav"
  var sizeBytes: Long? = null
  runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
      ?.use { cursor ->
        if (cursor.moveToFirst()) {
          val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (nameIdx >= 0) {
            cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
          }
          val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
          if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
            sizeBytes = cursor.getLong(sizeIdx)
          }
        }
      }
  }
  val durationMs = runCatching {
    val retriever = MediaMetadataRetriever()
    try {
      retriever.setDataSource(context, uri)
      retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
    } finally {
      retriever.release()
    }
  }.getOrNull()

  return SelectedAudioMeta(
    uri = uri,
    displayName = displayName,
    sizeBytes = sizeBytes,
    durationMs = durationMs,
  )
}

private fun stripCloneSuffix(displayName: String): String =
  displayName
    .removeSuffix(" (Nano Clone)")
    .removeSuffix(" (Turbo Clone)")
    .trim()
