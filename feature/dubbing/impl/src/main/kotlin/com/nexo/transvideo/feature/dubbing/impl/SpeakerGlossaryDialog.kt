package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.TtsEngineKind

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeakerAndGlossaryDialog(
    knownSpeakerLabels: List<String>,
    initialProfiles: List<SpeakerVoiceProfile>,
    initialGlossary: List<DubbingGlossaryEntry>,
    onDismiss: () -> Unit,
    onSaveSpeakerProfile: (SpeakerVoiceProfile) -> Unit,
    onSaveGlossary: (List<DubbingGlossaryEntry>) -> Unit,
) {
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
    val glossaryList = remember(initialGlossary) {
        mutableStateListOf<DubbingGlossaryEntry>().apply { addAll(initialGlossary) }
    }
    var newSourceTerm by remember { mutableStateOf("") }
    var newTargetTerm by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 820.dp)
                .testTag("speaker_glossary_dialog"),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Groups,
                        contentDescription = stringResource(R.string.dubbing_sg_title),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.dubbing_sg_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }

                // Speakers Section
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_sg_speakers_section),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    OutlinedButton(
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
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("sg_add_speaker_button"),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.dubbing_sg_add_speaker))
                    }
                }

                profileList.forEachIndexed { idx, profile ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${profile.speakerLabel} • ${stringResource(R.string.dubbing_sg_speaker_id, profile.speakerId)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            val nextId = (profile.speakerId - 1).coerceAtLeast(0)
                                            profileList[idx] = profile.copy(speakerId = nextId)
                                        },
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("sg_speaker_id_dec_${profile.speakerLabel}"),
                                    ) { Text("-1") }
                                    OutlinedButton(
                                        onClick = {
                                            profileList[idx] = profile.copy(speakerId = profile.speakerId + 1)
                                        },
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("sg_speaker_id_inc_${profile.speakerLabel}"),
                                    ) { Text("+1") }
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                FilterChip(
                                    selected = profile.ttsEngineKind == null,
                                    onClick = { profileList[idx] = profile.copy(ttsEngineKind = null) },
                                    label = { Text(stringResource(R.string.dubbing_sg_speaker_default_tts)) },
                                )
                                TtsEngineKind.entries.forEach { kind ->
                                    FilterChip(
                                        selected = profile.ttsEngineKind == kind,
                                        onClick = { profileList[idx] = profile.copy(ttsEngineKind = kind) },
                                        label = { Text(stringResource(kind.toDubbingLabelRes())) },
                                    )
                                }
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

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Glossary Section
                Text(
                    text = stringResource(R.string.dubbing_sg_glossary_section),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = newSourceTerm,
                        onValueChange = { newSourceTerm = it },
                        label = { Text(stringResource(R.string.dubbing_sg_term_source)) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sg_glossary_source_input"),
                    )
                    OutlinedTextField(
                        value = newTargetTerm,
                        onValueChange = { newTargetTerm = it },
                        label = { Text(stringResource(R.string.dubbing_sg_term_target)) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sg_glossary_target_input"),
                    )
                    Button(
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
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("sg_add_term_button"),
                    ) {
                        Text(stringResource(R.string.dubbing_sg_add_term))
                    }
                }

                if (glossaryList.isEmpty()) {
                    Text(
                        text = stringResource(R.string.dubbing_sg_glossary_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    glossaryList.forEachIndexed { idx, entry ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${entry.sourceTerm} → ${entry.targetTerm}",
                                    style = MaterialTheme.typography.bodyMedium,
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

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                        Text(stringResource(R.string.dubbing_cancel))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            profileList.forEach { onSaveSpeakerProfile(it) }
                            onSaveGlossary(glossaryList.toList())
                            onDismiss()
                        },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("sg_save_button"),
                    ) {
                        Text(stringResource(R.string.dubbing_apply))
                    }
                }
            }
        }
    }
}
