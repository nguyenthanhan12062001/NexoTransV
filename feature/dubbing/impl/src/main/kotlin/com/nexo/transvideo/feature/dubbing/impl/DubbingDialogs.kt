package com.nexo.transvideo.feature.dubbing.impl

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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.VocalMixMode
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.studio.sheets.StudioRightSheet
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SegmentEditDialog(
    segment: DubSegment,
    availableSpeakers: List<String> = listOf("SPK_0", "SPK_1"),
    canMergeWithNext: Boolean,
    isAuditioning: Boolean,
    isSaving: Boolean = false,
    onDismiss: () -> Unit,
    onAuditionTts: () -> Unit,
    onMergeWithNext: () -> Unit,
    onSelectSpeaker: (String) -> Unit = {},
    onSave: (translatedText: String, isMuted: Boolean) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var draftText by remember(segment.id) { mutableStateOf(segment.translatedText) }
    var hasLocalTextEdit by remember(segment.id) { mutableStateOf(false) }
    var muted by remember(segment.id) { mutableStateOf(segment.isMuted) }
    var selectedSpeaker by remember(segment.id) { mutableStateOf(segment.speakerLabel) }
    val estimatedMs = remember(draftText) { AnchorTimeAligner.estimateVietnameseTtsDurationMs(draftText) }
    val slotMs = segment.durationMs
    val speakerOptions = remember(availableSpeakers, segment.speakerLabel) {
        (availableSpeakers + segment.speakerLabel + listOf("SPK_0", "SPK_1")).distinct().sorted()
    }

    LaunchedEffect(segment.id, segment.translatedText) {
        if (!hasLocalTextEdit) {
            draftText = segment.translatedText
        }
    }

    fun submitSave() {
        if (isSaving) return
        focusManager.clearFocus()
        onSave(draftText.trim(), muted)
    }

    StudioRightSheet(
        title = stringResource(
            R.string.dubbing_dialog_edit_title,
            segment.index + 1,
            formatRange(segment.startMs, segment.endMs),
        ),
        subtitle = stringResource(
            R.string.dubbing_dialog_estimate,
            estimatedMs / 1000f,
            slotMs / 1000f,
        ),
        sheetTestTag = "segment_edit_dialog",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss, enabled = !isSaving, modifier = Modifier.height(48.dp)) {
                Text(stringResource(R.string.dubbing_cancel))
            }
            Spacer(Modifier.width(8.dp))
            NexoPrimaryFillButton(
                onClick = { submitSave() },
                loading = isSaving,
                enabled = !isSaving,
                modifier = Modifier.testTag("edit_segment_save_button"),
            ) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = stringResource(R.string.dubbing_save_cd),
                    modifier = Modifier.size(18.dp),
                )
                Text(stringResource(R.string.dubbing_save_edit))
            }
        },
    ) {
        NexoCard(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentPadding = PaddingValues(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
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

        OutlinedTextField(
            value = draftText,
            onValueChange = {
                hasLocalTextEdit = true
                draftText = it
            },
            label = { Text(stringResource(R.string.dubbing_dialog_translated_label)) },
            minLines = 3,
            maxLines = 6,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = { submitSave() }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .onPreviewKeyEvent { keyEvent ->
                    if ((keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter) &&
                        !keyEvent.isShiftPressed
                    ) {
                        if (keyEvent.type == KeyEventType.KeyDown) {
                            submitSave()
                        }
                        true
                    } else {
                        false
                    }
                }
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
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.dubbing_dialog_mute_label),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Switch(
                checked = muted,
                onCheckedChange = { muted = it },
                modifier = Modifier.testTag("edit_segment_mute_switch"),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NexoTonalButton(
                onClick = onAuditionTts,
                enabled = !isAuditioning && draftText.isNotBlank(),
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .weight(1f)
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
                Text(stringResource(R.string.dubbing_dialog_audition))
            }

            if (canMergeWithNext) {
                NexoTonalButton(
                    onClick = onMergeWithNext,
                    shape = NexoShapes.Control,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("edit_segment_merge_button"),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.MergeType,
                        contentDescription = stringResource(R.string.dubbing_dialog_merge_cd),
                        modifier = Modifier.size(18.dp),
                    )
                    Text(stringResource(R.string.dubbing_dialog_merge))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioSettingsDialog(
    initialConfig: DubbingAudioConfig,
    ocrModelInstalled: Boolean = false,
    onOpenModelsManager: () -> Unit = {},
    onDismiss: () -> Unit,
    onSave: (DubbingAudioConfig) -> Unit,
) {
    var dubVol by remember(initialConfig) { mutableFloatStateOf(initialConfig.dubVolume) }
    var origVol by remember(initialConfig) { mutableFloatStateOf(initialConfig.originalVolume) }
    var origVocalsVol by remember(initialConfig) { mutableFloatStateOf(initialConfig.originalVocalsVolume) }
    var vocalMixMode by remember(initialConfig) {
        mutableStateOf(
            if (initialConfig.vocalMixMode == VocalMixMode.AUTO_DUCK && initialConfig.enableVocalSeparation) {
                VocalMixMode.KEEP_ACCOMPANIMENT
            } else {
                initialConfig.vocalMixMode
            }
        )
    }
    var maxSpeed by remember(initialConfig) { mutableFloatStateOf(initialConfig.maxSpeedCap) }
    var autoDuck by remember(initialConfig) { mutableStateOf(initialConfig.autoDucking) }
    var useGpu by remember(initialConfig) { mutableStateOf(initialConfig.useGpuIfAvailable) }
    var useOcr by remember(initialConfig) { mutableStateOf(initialConfig.enableHardcodedSubtitleOcr) }
    var autoTranslate by remember(initialConfig) { mutableStateOf(initialConfig.autoTranslateAfterExtract) }

    StudioRightSheet(
        title = stringResource(R.string.dubbing_audio_ai_title),
        sheetTestTag = "audio_settings_dialog",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text(stringResource(R.string.dubbing_cancel))
            }
            Spacer(Modifier.width(8.dp))
            NexoPrimaryFillButton(
                onClick = {
                    onSave(
                        initialConfig.copy(
                            dubVolume = dubVol,
                            originalVolume = origVol,
                            originalVocalsVolume = if (vocalMixMode == VocalMixMode.THREE_STEM_MIX) origVocalsVol else 0f,
                            vocalMixMode = vocalMixMode,
                            enableVocalSeparation = vocalMixMode != VocalMixMode.AUTO_DUCK,
                            autoDucking = autoDuck,
                            maxSpeedCap = maxSpeed,
                            useGpuIfAvailable = useGpu,
                            enableHardcodedSubtitleOcr = useOcr,
                            autoTranslateAfterExtract = autoTranslate,
                        )
                    )
                },
                modifier = Modifier.testTag("audio_settings_save_button"),
            ) {
                Text(stringResource(R.string.dubbing_apply))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.dubbing_audio_group_mix),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(R.string.dubbing_audio_vocal_mode_label),
            style = MaterialTheme.typography.labelMedium,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(
                VocalMixMode.AUTO_DUCK to R.string.dubbing_audio_vocal_mode_auto_duck,
                VocalMixMode.KEEP_ACCOMPANIMENT to R.string.dubbing_audio_vocal_mode_accompaniment,
                VocalMixMode.THREE_STEM_MIX to R.string.dubbing_audio_vocal_mode_three_stem,
            ).forEach { (mode, labelRes) ->
                FilterChip(
                    selected = vocalMixMode == mode,
                    onClick = { vocalMixMode = mode },
                    label = { Text(stringResource(labelRes), style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("audio_vocal_mode_${mode.name.lowercase(Locale.US)}"),
                )
            }
        }
        if (vocalMixMode != VocalMixMode.AUTO_DUCK) {
            Text(
                text = stringResource(R.string.dubbing_audio_vocal_mode_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(R.string.dubbing_audio_dub_vol, (dubVol * 100).toInt()),
            style = MaterialTheme.typography.labelMedium,
        )
        Slider(value = dubVol, onValueChange = { dubVol = it }, valueRange = 0.2f..1.5f)

        Text(
            text = stringResource(
                if (vocalMixMode == VocalMixMode.AUTO_DUCK) R.string.dubbing_audio_orig_vol
                else R.string.dubbing_audio_bgm_vol,
                (origVol * 100).toInt(),
            ),
            style = MaterialTheme.typography.labelMedium,
        )
        Slider(value = origVol, onValueChange = { origVol = it }, valueRange = 0.0f..1.0f)

        if (vocalMixMode == VocalMixMode.THREE_STEM_MIX) {
            Text(
                text = stringResource(R.string.dubbing_audio_orig_vocals_vol, (origVocalsVol * 100).toInt()),
                style = MaterialTheme.typography.labelMedium,
            )
            Slider(
                value = origVocalsVol,
                onValueChange = { origVocalsVol = it },
                valueRange = 0.0f..1.0f,
                modifier = Modifier.testTag("audio_orig_vocals_slider"),
            )
        }

        Text(
            text = stringResource(R.string.dubbing_audio_speed_cap, maxSpeed),
            style = MaterialTheme.typography.labelMedium,
        )
        Slider(value = maxSpeed, onValueChange = { maxSpeed = it }, valueRange = 1.0f..1.55f)

        if (vocalMixMode == VocalMixMode.AUTO_DUCK) {
            SheetToggleRow(
                label = stringResource(R.string.dubbing_audio_ducking),
                checked = autoDuck,
                onCheckedChange = { autoDuck = it },
                testTag = "audio_ducking_switch",
            )
        }

        Text(
            text = stringResource(R.string.dubbing_audio_group_ai),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
        )
        SheetToggleRow(
            label = stringResource(R.string.dubbing_audio_gpu),
            checked = useGpu,
            onCheckedChange = { useGpu = it },
            testTag = "audio_gpu_switch",
        )
        SheetToggleRow(
            label = stringResource(R.string.dubbing_auto_translate_toggle),
            checked = autoTranslate,
            onCheckedChange = { autoTranslate = it },
            testTag = "audio_auto_translate_switch",
        )

        NexoCard(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentPadding = PaddingValues(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            SheetToggleRow(
                label = stringResource(R.string.dubbing_audio_ocr_title),
                checked = useOcr,
                onCheckedChange = { useOcr = it },
                testTag = "audio_ocr_switch",
            )
            Text(
                text = stringResource(
                    if (ocrModelInstalled) R.string.dubbing_audio_ocr_ready
                    else R.string.dubbing_audio_ocr_missing
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (ocrModelInstalled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!ocrModelInstalled) {
                NexoTonalButton(
                    onClick = onOpenModelsManager,
                    shape = NexoShapes.Control,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("audio_ocr_download_button"),
                ) {
                    Text(
                        stringResource(R.string.dubbing_audio_ocr_download),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier,
        )
    }
}

private fun formatRange(startMs: Long, endMs: Long): String {
    fun fmt(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L)
    }
    return "${fmt(startMs)} – ${fmt(endMs)}"
}
