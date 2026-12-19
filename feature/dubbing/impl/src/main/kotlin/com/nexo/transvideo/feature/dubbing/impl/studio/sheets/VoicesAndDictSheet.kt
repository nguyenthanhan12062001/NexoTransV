package com.nexo.transvideo.feature.dubbing.impl.studio.sheets

import android.net.Uri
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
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
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.studio.VoicePickerSection

private enum class VoicesDictTab {
    DEFAULT_VOICE,
    SPEAKERS,
    GLOSSARY,
    PRONUNCIATION,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoicesAndDictSheet(
    audioConfig: DubbingAudioConfig,
    installedTtsPackIds: Set<String>,
    knownSpeakerLabels: List<String>,
    initialProfiles: List<SpeakerVoiceProfile>,
    initialGlossary: List<DubbingGlossaryEntry>,
    initialPronunciationDict: List<PronunciationDictEntry>,
    onDismiss: () -> Unit,
    onSelectDefaultVoice: (packId: String, engineKind: TtsEngineKind, speakerId: Int, voiceKey: String) -> Unit,
    onSaveSpeakerProfile: (SpeakerVoiceProfile) -> Unit,
    onSaveGlossary: (List<DubbingGlossaryEntry>) -> Unit,
    onSavePronunciationDict: (List<PronunciationDictEntry>) -> Unit,
    onImportDictionaryJson: (rawJson: String, merge: Boolean) -> Unit,
    onManageModels: () -> Unit,
    onShowMessage: (Int) -> Unit,
) {
    val context = LocalContext.current
    var activeTab by remember { mutableStateOf(VoicesDictTab.DEFAULT_VOICE) }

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

    val glossaryList = remember(initialGlossary) {
        mutableStateListOf<DubbingGlossaryEntry>().apply { addAll(initialGlossary) }
    }
    var newSourceTerm by remember { mutableStateOf("") }
    var newTargetTerm by remember { mutableStateOf("") }

    val pronList = remember(initialPronunciationDict) {
        mutableStateListOf<PronunciationDictEntry>().apply { addAll(initialPronunciationDict) }
    }
    var newPronSource by remember { mutableStateOf("") }
    var newPronReplacement by remember { mutableStateOf("") }
    var newPronCaseSensitive by remember { mutableStateOf(false) }

    var pendingImportJson by remember { mutableStateOf<Pair<String, ImportedDictionary>?>(null) }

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
            .onSuccess { decoded -> pendingImportJson = raw to decoded }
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

    StudioRightSheet(
        title = stringResource(R.string.dubbing_vd_title),
        sheetTestTag = "speaker_glossary_dialog",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text(stringResource(R.string.dubbing_cancel))
            }
            Spacer(Modifier.width(8.dp))
            NexoPrimaryFillButton(
                onClick = {
                    profileList.forEach { onSaveSpeakerProfile(it) }
                    onSaveGlossary(glossaryList.toList())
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
                selected = activeTab == VoicesDictTab.GLOSSARY,
                onClick = { activeTab = VoicesDictTab.GLOSSARY },
                label = { Text(stringResource(R.string.dubbing_vd_tab_glossary), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("vd_tab_glossary"),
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
                VoicePickerSection(
                    installedPackIds = installedTtsPackIds,
                    selectedEngine = audioConfig.ttsEngineKind,
                    selectedPackId = audioConfig.ttsPackId,
                    selectedSpeakerId = audioConfig.speakerId,
                    selectedVoiceKey = audioConfig.voiceKey,
                    onSelectVoice = { opt ->
                        onSelectDefaultVoice(opt.packId, opt.engineKind, opt.speakerId, opt.voiceKey)
                    },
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
                    val effEngine = profile.ttsEngineKind ?: audioConfig.ttsEngineKind
                    val effPack = profile.ttsPackId ?: audioConfig.ttsPackId
                    val effVoiceKey = profile.voiceKey ?: audioConfig.voiceKey
                    val voiceLabel = TtsVoiceCatalog.resolveDisplayLabel(effEngine, effPack, profile.speakerId, effVoiceKey)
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
                                selectedSpeakerId = profile.speakerId,
                                selectedVoiceKey = effVoiceKey,
                                onSelectVoice = { opt ->
                                    profileList[idx] = profile.copy(
                                        ttsEngineKind = opt.engineKind,
                                        ttsPackId = opt.packId,
                                        speakerId = opt.speakerId,
                                        voiceKey = opt.voiceKey,
                                    )
                                },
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

            VoicesDictTab.GLOSSARY -> {
                DictionaryIoRow(
                    onImport = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                    onExport = {
                        exportPayload = DictionaryJsonCodec.encodeGlossary(glossaryList.toList())
                        exportLauncher.launch("nexotransv_glossary.json")
                    },
                    importTag = "dict_import_glossary_button",
                    exportTag = "dict_export_glossary_button",
                )
                Text(
                    text = stringResource(R.string.dubbing_sg_glossary_section),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = newSourceTerm,
                    onValueChange = { newSourceTerm = it },
                    label = { Text(stringResource(R.string.dubbing_sg_term_source)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sg_glossary_source_input"),
                )
                OutlinedTextField(
                    value = newTargetTerm,
                    onValueChange = { newTargetTerm = it },
                    label = { Text(stringResource(R.string.dubbing_sg_term_target)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sg_glossary_target_input"),
                )
                NexoTonalButton(
                    onClick = {
                        val src = newSourceTerm.trim()
                        val tgt = newTargetTerm.trim()
                        if (src.isNotEmpty() && tgt.isNotEmpty()) {
                            glossaryList.removeAll { it.sourceTerm.equals(src, ignoreCase = true) }
                            glossaryList.add(DubbingGlossaryEntry(src, tgt))
                            newSourceTerm = ""
                            newTargetTerm = ""
                        }
                    },
                    enabled = newSourceTerm.isNotBlank() && newTargetTerm.isNotBlank(),
                    shape = NexoShapes.Control,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sg_add_term_button"),
                ) {
                    Text(stringResource(R.string.dubbing_sg_add_term))
                }
                if (glossaryList.isEmpty()) {
                    Text(
                        text = stringResource(R.string.dubbing_sg_glossary_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    glossaryList.forEachIndexed { idx, entry ->
                        NexoCard(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${entry.sourceTerm} → ${entry.targetTerm}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f).padding(end = 4.dp),
                                )
                                IconButton(
                                    onClick = { glossaryList.removeAt(idx) },
                                    modifier = Modifier.testTag("sg_remove_term_$idx"),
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
                    pronList.forEachIndexed { idx, entry ->
                        NexoCard(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val flag = if (entry.caseSensitive) " [Aa]" else ""
                                Text(
                                    text = "${entry.source}$flag → ${entry.replacement}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f).padding(end = 4.dp),
                                )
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

    pendingImportJson?.let { (rawJson, imported) ->
        val count = when (imported) {
            is ImportedDictionary.Pronunciation -> imported.entries.size
            is ImportedDictionary.Glossary -> imported.entries.size
        }
        val typeLabel = stringResource(
            when (imported) {
                is ImportedDictionary.Pronunciation -> R.string.dubbing_dict_type_pron
                is ImportedDictionary.Glossary -> R.string.dubbing_dict_type_glossary
            }
        )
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
}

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
