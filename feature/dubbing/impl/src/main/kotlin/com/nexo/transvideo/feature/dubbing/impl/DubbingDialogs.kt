package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.TtsEngineKind
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SegmentEditDialog(
    segment: DubSegment,
    availableSpeakers: List<String> = listOf("SPK_0", "SPK_1"),
    canMergeWithNext: Boolean,
    isAuditioning: Boolean,
    onDismiss: () -> Unit,
    onAuditionTts: () -> Unit,
    onMergeWithNext: () -> Unit,
    onSelectSpeaker: (String) -> Unit = {},
    onSave: (translatedText: String, isMuted: Boolean) -> Unit,
) {
    var draftText by remember(segment.id) { mutableStateOf(segment.translatedText) }
    var muted by remember(segment.id) { mutableStateOf(segment.isMuted) }
    var selectedSpeaker by remember(segment.id) { mutableStateOf(segment.speakerLabel) }
    val estimatedMs = remember(draftText) { AnchorTimeAligner.estimateVietnameseTtsDurationMs(draftText) }
    val slotMs = segment.durationMs
    val speakerOptions = remember(availableSpeakers, segment.speakerLabel) {
        (availableSpeakers + segment.speakerLabel + listOf("SPK_0", "SPK_1")).distinct().sorted()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 820.dp)
                .testTag("segment_edit_dialog"),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(
                            R.string.dubbing_dialog_edit_title,
                            segment.index + 1,
                            formatRange(segment.startMs, segment.endMs),
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(
                            R.string.dubbing_dialog_estimate,
                            estimatedMs / 1000f,
                            slotMs / 1000f,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (estimatedMs <= slotMs) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                    )
                }

                // Original source sentence
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = stringResource(R.string.dubbing_dialog_source_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = segment.sourceText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    label = { Text(stringResource(R.string.dubbing_dialog_translated_label)) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_segment_text_field"),
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.dubbing_dialog_speaker_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        speakerOptions.forEach { label ->
                            FilterChip(
                                selected = selectedSpeaker == label,
                                onClick = {
                                    selectedSpeaker = label
                                    onSelectSpeaker(label)
                                },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("edit_segment_speaker_$label"),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Switch(
                            checked = muted,
                            onCheckedChange = { muted = it },
                            modifier = Modifier.testTag("edit_segment_mute_switch"),
                        )
                        Text(
                            text = stringResource(R.string.dubbing_dialog_mute_label),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onAuditionTts,
                            enabled = !isAuditioning && draftText.isNotBlank(),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("edit_segment_audition_button"),
                        ) {
                            if (isAuditioning) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(
                                    Icons.Default.PlayArrow,
                                    contentDescription = stringResource(R.string.dubbing_audition_cd),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.dubbing_dialog_audition))
                        }

                        if (canMergeWithNext) {
                            OutlinedButton(
                                onClick = onMergeWithNext,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("edit_segment_merge_button"),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.MergeType,
                                    contentDescription = stringResource(R.string.dubbing_dialog_merge_cd),
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.dubbing_dialog_merge))
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text(stringResource(R.string.dubbing_cancel))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onSave(draftText.trim(), muted) },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("edit_segment_save_button"),
                    ) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = stringResource(R.string.dubbing_save_cd),
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.dubbing_save_edit))
                    }
                }
            }
        }
    }
}

@Composable
fun AudioSettingsDialog(
    initialConfig: DubbingAudioConfig,
    onDismiss: () -> Unit,
    onSave: (DubbingAudioConfig) -> Unit,
) {
    var ttsEngine by remember(initialConfig) { mutableStateOf(initialConfig.ttsEngineKind) }
    var dubVol by remember(initialConfig) { mutableFloatStateOf(initialConfig.dubVolume) }
    var origVol by remember(initialConfig) { mutableFloatStateOf(initialConfig.originalVolume) }
    var maxSpeed by remember(initialConfig) { mutableFloatStateOf(initialConfig.maxSpeedCap) }
    var autoDuck by remember(initialConfig) { mutableStateOf(initialConfig.autoDucking) }
    var useGpu by remember(initialConfig) { mutableStateOf(initialConfig.useGpuIfAvailable) }
    var exportSrt by remember(initialConfig) { mutableStateOf(initialConfig.exportSrt) }
    var enableVocalSep by remember(initialConfig) { mutableStateOf(initialConfig.enableVocalSeparation) }
    var enableDiarization by remember(initialConfig) { mutableStateOf(initialConfig.enableMultiSpeakerDiarization) }
    var enableOcr by remember(initialConfig) { mutableStateOf(initialConfig.enableHardcodedSubtitleOcr) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .widthIn(max = 780.dp)
                .testTag("audio_settings_dialog"),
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
                Text(
                    text = stringResource(R.string.dubbing_audio_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Left column: TTS engine & toggles
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.dubbing_audio_tts_label),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        TtsEngineKind.entries.forEach { kind ->
                            FilterChip(
                                selected = ttsEngine == kind,
                                onClick = { ttsEngine = kind },
                                label = {
                                    Text(
                                        stringResource(kind.toDubbingLabelRes()),
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("tts_engine_${kind.name.lowercase()}"),
                            )
                        }

                        DialogToggleRow(stringResource(R.string.dubbing_audio_ducking), autoDuck) { autoDuck = it }
                        DialogToggleRow(stringResource(R.string.dubbing_audio_gpu), useGpu) { useGpu = it }
                        DialogToggleRow(stringResource(R.string.dubbing_audio_srt), exportSrt) { exportSrt = it }
                        DialogToggleRow(stringResource(R.string.dubbing_audio_vocal_sep), enableVocalSep) { enableVocalSep = it }
                        DialogToggleRow(stringResource(R.string.dubbing_audio_diarization), enableDiarization) { enableDiarization = it }
                        DialogToggleRow(stringResource(R.string.dubbing_audio_ocr), enableOcr) { enableOcr = it }
                    }

                    // Right column: Sliders
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.dubbing_audio_dub_vol, (dubVol * 100).toInt()),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Slider(value = dubVol, onValueChange = { dubVol = it }, valueRange = 0.2f..1.5f)

                        Text(
                            text = stringResource(R.string.dubbing_audio_orig_vol, (origVol * 100).toInt()),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Slider(value = origVol, onValueChange = { origVol = it }, valueRange = 0.0f..1.0f)

                        Text(
                            text = stringResource(R.string.dubbing_audio_speed_cap, maxSpeed),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Slider(value = maxSpeed, onValueChange = { maxSpeed = it }, valueRange = 1.0f..1.55f)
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
                            onSave(
                                initialConfig.copy(
                                    ttsEngineKind = ttsEngine,
                                    dubVolume = dubVol,
                                    originalVolume = origVol,
                                    autoDucking = autoDuck,
                                    maxSpeedCap = maxSpeed,
                                    useGpuIfAvailable = useGpu,
                                    exportSrt = exportSrt,
                                    enableVocalSeparation = enableVocalSep,
                                    enableMultiSpeakerDiarization = enableDiarization,
                                    enableHardcodedSubtitleOcr = enableOcr,
                                )
                            )
                        },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("audio_settings_save_button"),
                    ) {
                        Text(stringResource(R.string.dubbing_apply))
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(end = 8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun ProcessingOverlay(
    progress: PipelineProgress,
    onCancel: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("processing_overlay"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.75f)
                .widthIn(max = 560.dp)
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(progress.phase.toDubbingLabelRes()),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    if (progress.backendLabel.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = progress.backendLabel,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                LinearProgressIndicator(
                    progress = { progress.fraction.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = progress.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("cancel_pipeline_button"),
                    ) {
                        Text(stringResource(R.string.dubbing_cancel))
                    }
                }
            }
        }
    }
}

private fun formatRange(startMs: Long, endMs: Long): String {
    fun fmt(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L)
    }
    return "${fmt(startMs)} - ${fmt(endMs)}"
}
