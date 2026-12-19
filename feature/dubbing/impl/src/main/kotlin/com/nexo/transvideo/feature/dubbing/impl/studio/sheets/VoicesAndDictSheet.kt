package com.nexo.transvideo.feature.dubbing.impl.studio.sheets

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.common.DictionaryJsonCodec
import com.nexo.transvideo.core.common.ImportedDictionary
import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VoiceTuningParams
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.speech.TtsVoiceOption
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.studio.VoicePickerSection
import com.nexo.transvideo.feature.dubbing.impl.studio.VoiceTuningCard
import java.io.File
import java.io.FileOutputStream

private enum class VoicesDictTab {
    DEFAULT_VOICE,
    SPEAKERS,
    PRONUNCIATION,
}

private data class PendingNanoCloneDraft(
    val tempFilePath: String,
    val sourceDisplayName: String,
    val suggestedVoiceName: String,
    val selectAsDefault: Boolean,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoicesAndDictSheet(
    audioConfig: DubbingAudioConfig,
    installedTtsPackIds: Set<String>,
    favoriteVoiceIds: Set<String> = emptySet(),
    nanoClonedVoices: List<ClonedNanoVoiceInfo> = emptyList(),
    isCloningNanoVoice: Boolean = false,
    knownSpeakerLabels: List<String>,
    initialProfiles: List<SpeakerVoiceProfile>,
    initialPronunciationDict: List<PronunciationDictEntry>,
    previewingKey: String?,
    onDismiss: () -> Unit,
    onToggleFavoriteVoice: (String) -> Unit = {},
    onSelectDefaultVoice: (packId: String, engineKind: TtsEngineKind, speakerId: Int, voiceKey: String) -> Unit,
    onCloneNanoVoice: (audioFilePath: String, name: String, gender: String, selectAsDefault: Boolean) -> Unit = { _, _, _, _ -> },
    onRenameNanoClonedVoice: (voiceId: String, newName: String) -> Unit = { _, _ -> },
    onDeleteNanoClonedVoice: (voiceId: String) -> Unit = {},
    onUpdateVoiceTuning: (VoiceTuningParams) -> Unit,
    onPreviewVoice: (voice: TtsVoiceOption, sampleText: String, tuning: VoiceTuningParams) -> Unit,
    onPreviewPronunciation: (entry: PronunciationDictEntry, tuning: VoiceTuningParams) -> Unit,
    onSaveSpeakerProfile: (SpeakerVoiceProfile) -> Unit,
    onSavePronunciationDict: (List<PronunciationDictEntry>) -> Unit,
    onImportDictionaryJson: (rawJson: String, merge: Boolean) -> Unit,
    onManageModels: () -> Unit,
    onShowMessage: (Int) -> Unit,
) {
    val context = LocalContext.current
    var activeTab by remember { mutableStateOf(VoicesDictTab.DEFAULT_VOICE) }
    var draftTuning by remember(audioConfig.voiceTuning) { mutableStateOf(audioConfig.voiceTuning) }
    val defaultSampleText = stringResource(R.string.dubbing_voice_sample_default)
    var sampleText by remember { mutableStateOf(defaultSampleText) }

    val existingProfileLabels = remember(initialProfiles) {
        initialProfiles.map { it.speakerLabel }.toSet()
    }
    val profileList = remember(initialProfiles, knownSpeakerLabels) {
        val byLabel = initialProfiles.associateBy { it.speakerLabel }.toMutableMap()
        val labels = (knownSpeakerLabels + byLabel.keys + listOf("SPK_0")).distinct().sorted()
        mutableStateListOf<SpeakerVoiceProfile>().apply {
            labels.forEachIndexed { idx, label ->
                add(
                    byLabel[label] ?: SpeakerVoiceProfile(
                        speakerLabel = label,
                        displayName = label,
                        speakerId = idx,
                    )
                )
            }
        }
    }
    var expandedSpeakerLabel by remember { mutableStateOf<String?>(null) }

    val pronList = remember(initialPronunciationDict) {
        mutableStateListOf<PronunciationDictEntry>().apply { addAll(initialPronunciationDict) }
    }
    var newPronSource by remember { mutableStateOf("") }
    var newPronReplacement by remember { mutableStateOf("") }
    var newPronCaseSensitive by remember { mutableStateOf(false) }

    var pendingImportJson by remember { mutableStateOf<Pair<String, ImportedDictionary.Pronunciation>?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val raw = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        if (raw.isNullOrBlank()) {
            onShowMessage(R.string.dubbing_msg_dict_err)
            return@rememberLauncherForActivityResult
        }
        DictionaryJsonCodec.decodeAuto(raw)
            .onSuccess { decoded ->
                if (decoded is ImportedDictionary.Pronunciation) {
                    pendingImportJson = raw to decoded
                } else {
                    onShowMessage(R.string.dubbing_dict_pron_only_err)
                }
            }
            .onFailure { onShowMessage(R.string.dubbing_msg_dict_err) }
    }

    var exportPayload by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(exportPayload)
            }
        }.onSuccess {
            onShowMessage(R.string.dubbing_msg_dict_exported)
        }.onFailure {
            onShowMessage(R.string.dubbing_msg_dict_err)
        }
    }

    var cloneSelectAsDefault by remember { mutableStateOf(true) }
    var pendingNanoClone by remember { mutableStateOf<PendingNanoCloneDraft?>(null) }
    var renameTarget by remember { mutableStateOf<ClonedNanoVoiceInfo?>(null) }
    var deleteTarget by remember { mutableStateOf<ClonedNanoVoiceInfo?>(null) }

    val cloneAudioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val copied = copyReferenceAudioToCache(context, uri)
        if (copied == null) {
            onShowMessage(R.string.dubbing_msg_nano_clone_audio_err)
            return@rememberLauncherForActivityResult
        }
        val (tempFile, displayName) = copied
        val suggested = displayName
            .substringBeforeLast('.')
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()
            .ifBlank { "Giọng Nano" }
        pendingNanoClone = PendingNanoCloneDraft(
            tempFilePath = tempFile.absolutePath,
            sourceDisplayName = displayName,
            suggestedVoiceName = suggested,
            selectAsDefault = cloneSelectAsDefault,
        )
    }

    StudioRightSheet(
        title = stringResource(R.string.dubbing_vd_title_pron),
        sheetTestTag = "speaker_glossary_dialog",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text(stringResource(R.string.dubbing_cancel))
            }
            Spacer(Modifier.width(8.dp))
            NexoPrimaryFillButton(
                onClick = {
                    if (draftTuning != audioConfig.voiceTuning) {
                        onUpdateVoiceTuning(draftTuning)
                    }
                    // Save only speaker profiles that already existed or were explicitly customized
                    // so an untouched default SPK_0 placeholder never overrides the project default voice.
                    profileList.forEach { profile ->
                        if (
                            profile.speakerLabel in existingProfileLabels ||
                            profile.hasExplicitVoiceOverride() ||
                            profile.pronounPair.isNotBlank()
                        ) {
                            onSaveSpeakerProfile(profile)
                        }
                    }
                    onSavePronunciationDict(pronList.toList())
                    onDismiss()
                },
                modifier = Modifier.testTag("sg_save_button"),
            ) {
                Text(stringResource(R.string.dubbing_apply))
            }
        },
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = activeTab == VoicesDictTab.DEFAULT_VOICE,
                onClick = { activeTab = VoicesDictTab.DEFAULT_VOICE },
                label = { Text(stringResource(R.string.dubbing_vd_tab_default), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("vd_tab_default"),
            )
            FilterChip(
                selected = activeTab == VoicesDictTab.SPEAKERS,
                onClick = { activeTab = VoicesDictTab.SPEAKERS },
                label = { Text(stringResource(R.string.dubbing_vd_tab_speakers), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("vd_tab_speakers"),
            )
            FilterChip(
                selected = activeTab == VoicesDictTab.PRONUNCIATION,
                onClick = { activeTab = VoicesDictTab.PRONUNCIATION },
                label = { Text(stringResource(R.string.dubbing_vd_tab_pron), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("vd_tab_pron"),
            )
        }

        when (activeTab) {
            VoicesDictTab.DEFAULT_VOICE -> {
                Text(
                    text = stringResource(R.string.dubbing_voice_default_section),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = sampleText,
                    onValueChange = { sampleText = it },
                    label = { Text(stringResource(R.string.dubbing_voice_sample_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("voice_sample_text_input"),
                )
                VoiceTuningCard(
                    engineKind = audioConfig.ttsEngineKind,
                    packId = audioConfig.ttsPackId,
                    tuning = draftTuning,
                    onTuningChange = { draftTuning = it },
                )
                VoicePickerSection(
                    installedPackIds = installedTtsPackIds,
                    selectedEngine = audioConfig.ttsEngineKind,
                    selectedPackId = audioConfig.ttsPackId,
                    selectedSpeakerId = audioConfig.speakerId,
                    selectedVoiceKey = audioConfig.voiceKey,
                    favoriteVoiceIds = favoriteVoiceIds,
                    onToggleFavoriteVoice = onToggleFavoriteVoice,
                    onSelectVoice = { opt ->
                        onSelectDefaultVoice(opt.packId, opt.engineKind, opt.speakerId, opt.voiceKey)
                    },
                    onPreviewVoice = { opt ->
                        val textToSpeak = sampleText.trim().ifBlank { defaultSampleText }
                        onPreviewVoice(opt, textToSpeak, draftTuning)
                    },
                    previewingKey = previewingKey,
                    nanoClonedVoices = nanoClonedVoices,
                    isCloningNanoVoice = isCloningNanoVoice,
                    onRequestCloneNanoVoice = {
                        cloneSelectAsDefault = true
                        cloneAudioPickerLauncher.launch(arrayOf("audio/*"))
                    },
                    onRenameNanoClonedVoice = { voice -> renameTarget = voice },
                    onDeleteNanoClonedVoice = { voice -> deleteTarget = voice },
                    onManageModels = onManageModels,
                    testTagPrefix = "default_voice",
                )
            }

            VoicesDictTab.SPEAKERS -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_sg_speakers_section),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    NexoTonalButton(
                        onClick = {
                            val nextIdx = profileList.size
                            val nextLabel = "SPK_$nextIdx"
                            profileList.add(
                                SpeakerVoiceProfile(
                                    speakerLabel = nextLabel,
                                    displayName = nextLabel,
                                    speakerId = nextIdx,
                                )
                            )
                        },
                        shape = NexoShapes.Control,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("sg_add_speaker_button"),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(stringResource(R.string.dubbing_sg_add_speaker))
                    }
                }

                profileList.forEachIndexed { idx, profile ->
                    val hasOverride = profile.hasExplicitVoiceOverride()
                    val effEngine = if (hasOverride) profile.ttsEngineKind ?: audioConfig.ttsEngineKind else audioConfig.ttsEngineKind
                    val effPack = if (hasOverride) profile.ttsPackId ?: audioConfig.ttsPackId else audioConfig.ttsPackId
                    val effSpeakerId = if (hasOverride) profile.speakerId else audioConfig.speakerId
                    val effVoiceKey = if (hasOverride) profile.voiceKey ?: audioConfig.voiceKey else audioConfig.voiceKey
                    val voiceLabel = TtsVoiceCatalog.resolveDisplayLabel(
                        engineKind = effEngine,
                        packId = effPack,
                        speakerId = effSpeakerId,
                        voiceKey = effVoiceKey,
                        clonedNanoVoices = nanoClonedVoices,
                    )
                    val isExpanded = expandedSpeakerLabel == profile.speakerLabel

                    NexoCard(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentPadding = PaddingValues(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.speakerLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = voiceLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            NexoTonalButton(
                                onClick = {
                                    expandedSpeakerLabel = if (isExpanded) null else profile.speakerLabel
                                },
                                shape = NexoShapes.Control,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("sg_pick_voice_${profile.speakerLabel}"),
                            ) {
                                Text(stringResource(R.string.dubbing_voice_picker_title), style = MaterialTheme.typography.labelSmall)
                            }
                        }

                        if (isExpanded) {
                            VoicePickerSection(
                                installedPackIds = installedTtsPackIds,
                                selectedEngine = effEngine,
                                selectedPackId = effPack,
                                selectedSpeakerId = effSpeakerId,
                                selectedVoiceKey = effVoiceKey,
                                favoriteVoiceIds = favoriteVoiceIds,
                                onToggleFavoriteVoice = onToggleFavoriteVoice,
                                onSelectVoice = { opt ->
                                    profileList[idx] = profile.copy(
                                        ttsEngineKind = opt.engineKind,
                                        ttsPackId = opt.packId,
                                        speakerId = opt.speakerId,
                                        voiceKey = opt.voiceKey,
                                    )
                                },
                                onPreviewVoice = { opt ->
                                    val textToSpeak = sampleText.trim().ifBlank { defaultSampleText }
                                    onPreviewVoice(opt, textToSpeak, draftTuning)
                                },
                                previewingKey = previewingKey,
                                nanoClonedVoices = nanoClonedVoices,
                                isCloningNanoVoice = isCloningNanoVoice,
                                onRequestCloneNanoVoice = {
                                    cloneSelectAsDefault = false
                                    cloneAudioPickerLauncher.launch(arrayOf("audio/*"))
                                },
                                onRenameNanoClonedVoice = { voice -> renameTarget = voice },
                                onDeleteNanoClonedVoice = { voice -> deleteTarget = voice },
                                onManageModels = onManageModels,
                                testTagPrefix = "spk_voice_${profile.speakerLabel}",
                            )
                        }

                        OutlinedTextField(
                            value = profile.pronounPair,
                            onValueChange = { profileList[idx] = profile.copy(pronounPair = it) },
                            label = { Text(stringResource(R.string.dubbing_sg_pronoun_label)) },
                            placeholder = { Text(stringResource(R.string.dubbing_sg_pronoun_hint)) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("sg_speaker_pronoun_${profile.speakerLabel}"),
                        )
                    }
                }
            }

            VoicesDictTab.PRONUNCIATION -> {
                DictionaryIoRow(
                    onImport = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                    onExport = {
                        exportPayload = DictionaryJsonCodec.encodePronunciationDict(pronList.toList())
                        exportLauncher.launch("nexotts_pronunciation_dict.json")
                    },
                    importTag = "dict_import_pron_button",
                    exportTag = "dict_export_pron_button",
                )
                Text(
                    text = stringResource(R.string.dubbing_dict_pron_section),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = newPronSource,
                    onValueChange = { newPronSource = it },
                    label = { Text(stringResource(R.string.dubbing_dict_pron_source)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pron_source_input"),
                )
                OutlinedTextField(
                    value = newPronReplacement,
                    onValueChange = { newPronReplacement = it },
                    label = { Text(stringResource(R.string.dubbing_dict_pron_replacement)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pron_replacement_input"),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Checkbox(
                        checked = newPronCaseSensitive,
                        onCheckedChange = { newPronCaseSensitive = it },
                        modifier = Modifier.testTag("pron_case_checkbox"),
                    )
                    Text(
                        text = stringResource(R.string.dubbing_dict_pron_case),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                NexoTonalButton(
                    onClick = {
                        val src = newPronSource.trim()
                        val rep = newPronReplacement.trim()
                        if (src.isNotEmpty() && rep.isNotEmpty()) {
                            pronList.removeAll { it.source.equals(src, ignoreCase = true) }
                            pronList.add(
                                PronunciationDictEntry(
                                    id = "user_${System.currentTimeMillis()}_${pronList.size}",
                                    source = src,
                                    replacement = rep,
                                    caseSensitive = newPronCaseSensitive,
                                )
                            )
                            newPronSource = ""
                            newPronReplacement = ""
                            newPronCaseSensitive = false
                        }
                    },
                    enabled = newPronSource.isNotBlank() && newPronReplacement.isNotBlank(),
                    shape = NexoShapes.Control,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pron_add_button"),
                ) {
                    Text(stringResource(R.string.dubbing_sg_add_term))
                }
                if (pronList.isEmpty()) {
                    Text(
                        text = stringResource(R.string.dubbing_dict_pron_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        pronList.forEachIndexed { idx, entry ->
                            val rowPreviewKey = "pron:${entry.id}"
                            val isThisPreviewing = previewingKey == rowPreviewKey
                            NexoCard(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentPadding = PaddingValues(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val flag = if (entry.caseSensitive) " [Aa]" else ""
                                    Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
                                        Text(
                                            text = "${entry.source}$flag",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "→ ${entry.replacement}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = { onPreviewPronunciation(entry, draftTuning) },
                                            enabled = previewingKey == null || isThisPreviewing,
                                            modifier = Modifier.testTag("pron_preview_$idx"),
                                        ) {
                                            if (isThisPreviewing) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(18.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                                    contentDescription = stringResource(
                                                        R.string.dubbing_pron_preview_cd,
                                                        entry.source,
                                                    ),
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { pronList.removeAt(idx) },
                                            modifier = Modifier.testTag("pron_remove_$idx"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.DeleteOutline,
                                                contentDescription = stringResource(R.string.dubbing_sg_remove_cd),
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingImportJson?.let { (rawJson, imported) ->
        val count = imported.entries.size
        val typeLabel = stringResource(R.string.dubbing_dict_type_pron)
        AlertDialog(
            onDismissRequest = { pendingImportJson = null },
            title = { Text(stringResource(R.string.dubbing_dict_import_mode_title)) },
            text = { Text(stringResource(R.string.dubbing_dict_import_mode_desc, count, typeLabel)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingImportJson = null
                        onImportDictionaryJson(rawJson, true)
                    },
                    modifier = Modifier.height(48.dp),
                ) {
                    Text(stringResource(R.string.dubbing_dict_merge))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingImportJson = null
                        onImportDictionaryJson(rawJson, false)
                    },
                    modifier = Modifier.height(48.dp),
                ) {
                    Text(stringResource(R.string.dubbing_dict_replace))
                }
            },
        )
    }

    pendingNanoClone?.let { draft ->
        var voiceName by remember(draft.tempFilePath) { mutableStateOf(draft.suggestedVoiceName) }
        var selectedGender by remember(draft.tempFilePath) { mutableStateOf("Đa dạng") }
        AlertDialog(
            onDismissRequest = {
                runCatching { File(draft.tempFilePath).delete() }
                pendingNanoClone = null
            },
            modifier = Modifier.testTag("nano_clone_dialog"),
            title = { Text(stringResource(R.string.dubbing_nano_clone_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.dubbing_nano_clone_dialog_file, draft.sourceDisplayName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    OutlinedTextField(
                        value = voiceName,
                        onValueChange = { voiceName = it },
                        label = { Text(stringResource(R.string.dubbing_nano_clone_name_label)) },
                        placeholder = { Text(stringResource(R.string.dubbing_nano_clone_name_hint)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("nano_clone_name_input"),
                    )
                    Text(
                        text = stringResource(R.string.dubbing_nano_clone_gender_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(
                            "Đa dạng" to R.string.dubbing_nano_clone_gender_any,
                            "Nữ" to R.string.dubbing_voice_filter_female,
                            "Nam" to R.string.dubbing_voice_filter_male,
                        ).forEach { (value, labelRes) ->
                            FilterChip(
                                selected = selectedGender == value,
                                onClick = { selectedGender = value },
                                label = { Text(stringResource(labelRes), style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = voiceName.trim()
                        if (trimmed.isNotEmpty()) {
                            pendingNanoClone = null
                            onCloneNanoVoice(draft.tempFilePath, trimmed, selectedGender, draft.selectAsDefault)
                        }
                    },
                    enabled = voiceName.isNotBlank(),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("nano_clone_confirm_button"),
                ) {
                    Text(stringResource(R.string.dubbing_nano_clone_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        runCatching { File(draft.tempFilePath).delete() }
                        pendingNanoClone = null
                    },
                    modifier = Modifier.height(48.dp),
                ) {
                    Text(stringResource(R.string.dubbing_cancel))
                }
            },
        )
    }

    renameTarget?.let { target ->
        var draftNewName by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            modifier = Modifier.testTag("nano_rename_dialog"),
            title = { Text(stringResource(R.string.dubbing_nano_rename_dialog_title)) },
            text = {
                OutlinedTextField(
                    value = draftNewName,
                    onValueChange = { draftNewName = it },
                    label = { Text(stringResource(R.string.dubbing_nano_clone_name_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("nano_rename_name_input"),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = draftNewName.trim()
                        if (trimmed.isNotEmpty()) {
                            renameTarget = null
                            onRenameNanoClonedVoice(target.id, trimmed)
                        }
                    },
                    enabled = draftNewName.isNotBlank(),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("nano_rename_confirm_button"),
                ) {
                    Text(stringResource(R.string.dubbing_nano_rename_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { renameTarget = null },
                    modifier = Modifier.height(48.dp),
                ) {
                    Text(stringResource(R.string.dubbing_cancel))
                }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            modifier = Modifier.testTag("nano_delete_dialog"),
            title = { Text(stringResource(R.string.dubbing_nano_delete_dialog_title)) },
            text = {
                Text(stringResource(R.string.dubbing_nano_delete_dialog_desc, target.name))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteTarget = null
                        onDeleteNanoClonedVoice(target.id)
                    },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("nano_delete_confirm_button"),
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_nano_delete_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteTarget = null },
                    modifier = Modifier.height(48.dp),
                ) {
                    Text(stringResource(R.string.dubbing_cancel))
                }
            },
        )
    }
}

private fun copyReferenceAudioToCache(context: Context, uri: Uri): Pair<File, String>? {
    val displayName = queryUriDisplayName(context, uri) ?: "voice_sample.wav"
    val ext = displayName.substringAfterLast('.', "").lowercase().takeIf { it.length in 2..5 } ?: "wav"
    val dir = File(context.cacheDir, "clone_import").apply { mkdirs() }
    val outFile = File(dir, "ref_${System.currentTimeMillis()}.$ext")
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output)
            }
        } ?: error("Cannot open audio URI")
        if (outFile.length() <= 0L) {
            outFile.delete()
            error("Empty audio file")
        }
        outFile to displayName
    }.getOrNull()
}

private fun queryUriDisplayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) cursor.getString(idx) else null
        } else {
            null
        }
    }
}.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

@Composable
private fun DictionaryIoRow(
    onImport: () -> Unit,
    onExport: () -> Unit,
    importTag: String,
    exportTag: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NexoTonalButton(
            onClick = onImport,
            shape = NexoShapes.Control,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier
                .weight(1f)
                .testTag(importTag),
        ) {
            Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.dubbing_dict_import), style = MaterialTheme.typography.labelSmall)
        }
        NexoTonalButton(
            onClick = onExport,
            shape = NexoShapes.Control,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier
                .weight(1f)
                .testTag(exportTag),
        ) {
            Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.dubbing_dict_export), style = MaterialTheme.typography.labelSmall)
        }
    }
}
