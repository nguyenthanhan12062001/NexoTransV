package com.nexo.transvideo.feature.dubbing.impl.workflow

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VoiceTuningParams
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoChip
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.R
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Stage 3 (Voice & Audio):
 * Accordion list for all TTS engine families (Piper VITS, VieNeu Nano 24kHz + Clone, VieNeu Turbo 48kHz).
 * Tapping a model selects it and expands its pack/voice selector and model-specific tuning controls right below.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun WorkflowStage3VoiceContent(
    state: WorkflowSetupUiState,
    onEvent: (WorkflowSetupUiEvent) -> Unit,
    onOpenModelsManager: () -> Unit,
) {
    val draft = state.draft
    val palette = NexoTheme.colors

    val enginePacks: Map<TtsEngineKind, List<String>> = remember {
        mapOf(
            TtsEngineKind.PIPER to listOf(TtsVoiceCatalog.PACK_PIPER_VAIS1000, TtsVoiceCatalog.PACK_PIPER_VIVOS),
            TtsEngineKind.VIENEU_NANO to listOf(TtsVoiceCatalog.PACK_VIENEU_NANO),
            TtsEngineKind.VIENEU_TURBO to listOf(
                TtsVoiceCatalog.PACK_VIENEU_ONNX,
                TtsVoiceCatalog.PACK_VIENEU_ONNX_INT8,
                TtsVoiceCatalog.PACK_VIENEU_FUSED_Q8,
                TtsVoiceCatalog.PACK_VIENEU_GGUF,
            ),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("wf_stage3_content"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TtsEngineKind.entries.forEach { engineKind ->
            val selected = draft.ttsEngineKind == engineKind
            val candidatePacks = enginePacks[engineKind].orEmpty()
            val anyInstalled = candidatePacks.any { it in state.installedTtsPackIds }
            val activePackId = draft.ttsPackId?.takeIf { it in candidatePacks }
                ?: candidatePacks.firstOrNull { it in state.installedTtsPackIds }
                ?: TtsVoiceCatalog.defaultPackForEngine(engineKind)

            Surface(
                shape = NexoShapes.Card,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(
                    width = if (selected) 1.5.dp else 1.dp,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onEvent(WorkflowSetupUiEvent.SelectTtsEngine(engineKind)) }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("wf_stage3_engine_${engineKind.name.lowercase(Locale.US)}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = { onEvent(WorkflowSetupUiEvent.SelectTtsEngine(engineKind)) },
                        )
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = engineKind.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = engineKind.stage3Subtitle(state.nanoClonedVoices.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        NexoChip(
                            text = if (anyInstalled) "Đã tải ✓" else "Chưa tải",
                            colors = if (anyInstalled) palette.activeChip else palette.mutedChip,
                        )
                        Icon(
                            imageVector = if (selected) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    AnimatedVisibility(visible = selected) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
                                .testTag("wf_stage3_panel_${engineKind.name.lowercase(Locale.US)}"),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                            if (!anyInstalled) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Chưa tải gói mô hình cho ${engineKind.displayName}.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    NexoTonalButton(
                                        onClick = onOpenModelsManager,
                                        shape = NexoShapes.Control,
                                        modifier = Modifier.testTag("wf_stage3_download_${engineKind.name.lowercase(Locale.US)}"),
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Text(stringResource(R.string.wf_open_models_hub))
                                    }
                                }
                            }

                            // Pack variant selector (for Piper & VieNeu Turbo)
                            if (candidatePacks.size > 1) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    candidatePacks.forEach { packId ->
                                        val isPackInstalled = packId in state.installedTtsPackIds
                                        val label = TtsVoiceCatalog.shortPackLabel(packId) +
                                            if (isPackInstalled) " ✓" else ""
                                        FilterChip(
                                            selected = activePackId == packId,
                                            onClick = {
                                                val firstVoice = TtsVoiceCatalog.voicesForPack(
                                                    packId,
                                                    state.nanoClonedVoices,
                                                ).firstOrNull()
                                                onEvent(
                                                    WorkflowSetupUiEvent.SelectTtsVoice(
                                                        engine = engineKind,
                                                        packId = packId,
                                                        speakerId = firstVoice?.speakerId ?: 0,
                                                        voiceKey = firstVoice?.voiceKey.orEmpty(),
                                                    )
                                                )
                                            },
                                            label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                                            modifier = Modifier.testTag("wf_stage3_pack_$packId"),
                                        )
                                    }
                                }
                            }

                            // Voice selector dropdown for the selected pack
                            val voices = remember(activePackId, state.nanoClonedVoices) {
                                TtsVoiceCatalog.voicesForPack(activePackId, state.nanoClonedVoices)
                            }
                            var voiceMenuOpen by remember(activePackId) { mutableStateOf(false) }
                            val selectedVoice = voices.firstOrNull {
                                (!draft.voiceKey.isNullOrBlank() && it.voiceKey == draft.voiceKey) ||
                                    it.speakerId == draft.speakerId
                            } ?: voices.firstOrNull()
                            val voiceLabel = selectedVoice?.let { opt ->
                                buildString {
                                    if (opt.isCloned) append("[Clone] ")
                                    append(opt.displayName)
                                    if (opt.gender.isNotBlank() || opt.region.isNotBlank()) {
                                        append(" · ")
                                        append(listOf(opt.gender, opt.region).filter { it.isNotBlank() }.joinToString(" "))
                                    }
                                }
                            } ?: "Mặc định"

                            ExposedDropdownMenuBox(
                                expanded = voiceMenuOpen && voices.isNotEmpty(),
                                onExpandedChange = { if (voices.isNotEmpty()) voiceMenuOpen = it },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                OutlinedTextField(
                                    value = voiceLabel,
                                    onValueChange = {},
                                    readOnly = true,
                                    label = {
                                        Text(
                                            if (engineKind == TtsEngineKind.VIENEU_NANO) {
                                                "Chọn giọng đọc (gồm giọng Clone của Nano)"
                                            } else {
                                                "Chọn giọng đọc mặc định"
                                            }
                                        )
                                    },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = voiceMenuOpen)
                                    },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = voices.isNotEmpty())
                                        .testTag("wf_stage3_voice_dropdown_${engineKind.name.lowercase(Locale.US)}"),
                                )
                                ExposedDropdownMenu(
                                    expanded = voiceMenuOpen && voices.isNotEmpty(),
                                    onDismissRequest = { voiceMenuOpen = false },
                                ) {
                                    voices.take(35).forEach { opt ->
                                        DropdownMenuItem(
                                            text = {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Text(
                                                        text = opt.displayName,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false),
                                                    )
                                                    if (opt.isCloned) {
                                                        NexoChip(text = "Clone", colors = palette.activeChip)
                                                    } else if (opt.gender.isNotBlank()) {
                                                        Text(
                                                            text = listOf(opt.gender, opt.region).filter { it.isNotBlank() }.joinToString(" · "),
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                            },
                                            onClick = {
                                                voiceMenuOpen = false
                                                onEvent(
                                                    WorkflowSetupUiEvent.SelectTtsVoice(
                                                        engine = engineKind,
                                                        packId = activePackId,
                                                        speakerId = opt.speakerId,
                                                        voiceKey = opt.voiceKey,
                                                    )
                                                )
                                            },
                                            modifier = Modifier.testTag("wf_stage3_voice_item_${opt.voiceKey}"),
                                        )
                                    }
                                }
                            }

                            // Model-specific voice tuning parameters
                            ModelSpecificTuningBlock(
                                engineKind = engineKind,
                                packId = activePackId,
                                tuning = draft.voiceTuning,
                                onUpdate = { onEvent(WorkflowSetupUiEvent.UpdateVoiceTuning(it)) },
                            )
                        }
                    }
                }
            }
        }

        // Shared audio mixing & pacing card
        NexoCard(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentPadding = PaddingValues(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("wf_stage3_audio_mix_card"),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Trộn âm & Căn nhịp thời lượng",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }

            Text(
                text = "Giới hạn nén tốc độ khi câu dài",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1.25f, 1.35f, 1.50f).forEach { cap ->
                    FilterChip(
                        selected = kotlin.math.abs(draft.maxSpeedCap - cap) < 0.02f,
                        onClick = { onEvent(WorkflowSetupUiEvent.SetMaxSpeedCap(cap)) },
                        label = { Text("${cap}x") },
                        modifier = Modifier.testTag("wf_stage3_speed_cap_$cap"),
                    )
                }
            }

            WorkflowSliderRow(
                label = "Âm lượng giọng lồng tiếng: ${(draft.dubVolume * 100).roundToInt()}%",
                value = draft.dubVolume,
                valueRange = 0.5f..1.5f,
                onValueChange = { onEvent(WorkflowSetupUiEvent.SetDubVolume(it)) },
            )
            WorkflowSliderRow(
                label = "Âm lượng âm nền gốc: ${(draft.originalVolume * 100).roundToInt()}%",
                value = draft.originalVolume,
                valueRange = 0f..0.8f,
                onValueChange = { onEvent(WorkflowSetupUiEvent.SetOriginalVolume(it)) },
            )
            WorkflowSwitchRow(
                title = "Tự động giảm âm nền gốc (Auto-ducking)",
                subtitle = "Hạ nhẹ âm lượng video gốc tại các đoạn có lời lồng tiếng Việt.",
                checked = draft.autoDucking,
                onCheckedChange = { onEvent(WorkflowSetupUiEvent.SetAutoDucking(it)) },
                testTag = "wf_stage3_ducking_switch",
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelSpecificTuningBlock(
    engineKind: TtsEngineKind,
    packId: String,
    tuning: VoiceTuningParams,
    onUpdate: (VoiceTuningParams) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("wf_stage3_tuning_${engineKind.name.lowercase(Locale.US)}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Tune,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Tinh chỉnh riêng cho ${TtsVoiceCatalog.shortPackLabel(packId).substringBefore(" (")}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }

        WorkflowSliderRow(
            label = String.format(Locale.US, "Tốc độ đọc: %.2fx", tuning.speed),
            value = tuning.speed,
            valueRange = 0.7f..1.4f,
            onValueChange = { onUpdate(tuning.copy(speed = it)) },
        )
        WorkflowSliderRow(
            label = String.format(Locale.US, "Cao độ (Pitch): %+.1f bán cung", tuning.pitchSemitones),
            value = tuning.pitchSemitones,
            valueRange = -4f..4f,
            onValueChange = { onUpdate(tuning.copy(pitchSemitones = it)) },
        )

        when (engineKind) {
            TtsEngineKind.PIPER -> {
                WorkflowSliderRow(
                    label = String.format(Locale.US, "Biểu cảm (noise_scale): %.2f", tuning.noiseScale),
                    value = tuning.noiseScale,
                    valueRange = 0.2f..1.2f,
                    onValueChange = { onUpdate(tuning.copy(noiseScale = it)) },
                )
                WorkflowSliderRow(
                    label = String.format(Locale.US, "Biến thiên nhịp (noise_scale_w): %.2f", tuning.noiseScaleW),
                    value = tuning.noiseScaleW,
                    valueRange = 0.2f..1.2f,
                    onValueChange = { onUpdate(tuning.copy(noiseScaleW = it)) },
                )
            }
            TtsEngineKind.VIENEU_NANO -> {
                Text(
                    text = "Số bước Flow-Matching (Steps)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(8 to "8 (Nhanh)", 16 to "16 (Cân bằng)", 24 to "24 (Mịn nhất)").forEach { (steps, label) ->
                        FilterChip(
                            selected = tuning.nanoSteps == steps,
                            onClick = { onUpdate(tuning.copy(nanoSteps = steps)) },
                            label = { Text(label) },
                            modifier = Modifier.testTag("wf_stage3_nano_steps_$steps"),
                        )
                    }
                }
                WorkflowSliderRow(
                    label = String.format(Locale.US, "Độ bám ngữ điệu (CFG): %.1f", tuning.nanoCfg),
                    value = tuning.nanoCfg,
                    valueRange = 1.0f..6.0f,
                    onValueChange = { onUpdate(tuning.copy(nanoCfg = it)) },
                )
                WorkflowSliderRow(
                    label = String.format(Locale.US, "Phân bổ bước (Sway): %+.2f", tuning.nanoSway),
                    value = tuning.nanoSway,
                    valueRange = -1.0f..1.0f,
                    onValueChange = { onUpdate(tuning.copy(nanoSway = it)) },
                )
            }
            TtsEngineKind.VIENEU_TURBO -> {
                val isFusedQ8 = packId == TtsVoiceCatalog.PACK_VIENEU_FUSED_Q8
                if (isFusedQ8) {
                    Text(
                        text = "Sampling (temp=0.8, top_k=25, top_p=0.95, rep=1.2) đã được cố định sẵn trong graph frame_q8.onnx.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    WorkflowSliderRow(
                        label = String.format(Locale.US, "Nhiệt độ ngữ điệu (temperature): %.2f", tuning.temperature),
                        value = tuning.temperature,
                        valueRange = 0.3f..1.3f,
                        onValueChange = { onUpdate(tuning.copy(temperature = it)) },
                    )
                    WorkflowSliderRow(
                        label = "Đa dạng mẫu (Top-K): ${tuning.topK}",
                        value = tuning.topK.toFloat(),
                        valueRange = 5f..60f,
                        onValueChange = { onUpdate(tuning.copy(topK = it.roundToInt())) },
                    )
                }
                if (packId == TtsVoiceCatalog.PACK_VIENEU_ONNX ||
                    packId == TtsVoiceCatalog.PACK_VIENEU_ONNX_INT8 ||
                    isFusedQ8
                ) {
                    WorkflowSwitchRow(
                        title = "Giữ mã tham chiếu giọng mẫu (Ref Codes)",
                        subtitle = "Bám sát màu giọng gốc của preset VieNeu ONNX.",
                        checked = tuning.useRefCodes,
                        onCheckedChange = { onUpdate(tuning.copy(useRefCodes = it)) },
                        testTag = "wf_stage3_turbo_ref_codes",
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkflowSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun TtsEngineKind.stage3Subtitle(clonedNanoCount: Int): String = when (this) {
    TtsEngineKind.PIPER -> "Hỗ trợ Vais1000 (1 giọng) & VIVOS (65 giọng), siêu nhanh và nhẹ."
    TtsEngineKind.VIENEU_NANO -> if (clonedNanoCount > 0) {
        "11 giọng 24kHz + $clonedNanoCount giọng Clone cá nhân, chỉnh Steps / CFG / Sway."
    } else {
        "11 giọng 24kHz + hỗ trợ nhân bản giọng (Clone), chỉnh Steps / CFG / Sway."
    }
    TtsEngineKind.VIENEU_TURBO -> "25 giọng 48kHz tự nhiên (ONNX / GGUF), chỉnh Temperature / Top-K."
}
