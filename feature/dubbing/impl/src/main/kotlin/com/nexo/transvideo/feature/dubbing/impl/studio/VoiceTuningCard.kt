package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VoiceTuningParams
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.feature.dubbing.impl.R
import kotlin.math.roundToInt

/**
 * Model-capability-aware voice settings panel:
 * - Always displays Speed & Pitch (post-DSP duration-preserving pitch shift works on all engines).
 * - Piper VITS (Vais1000 / VIVOS): Expressiveness (`noiseScale`), Rhythm variance (`noiseScaleW`).
 * - VieNeu-TTS v3 Nano (24 kHz Flow-Matching): Steps (8/16/24), CFG (`0.0..5.0`), Sway (`-1.0..1.0`).
 * - VieNeu-TTS v3 Turbo ONNX: Temperature, Top-K, Top-P, Repetition Penalty, `useRefCodes`.
 * - VieNeu-TTS Turbo GGUF: Temperature, Top-K, Top-P.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceTuningCard(
    engineKind: TtsEngineKind,
    packId: String?,
    tuning: VoiceTuningParams,
    onTuningChange: (VoiceTuningParams) -> Unit,
    modifier: Modifier = Modifier,
) {
    val effectivePack = packId?.takeIf { it.isNotBlank() } ?: TtsVoiceCatalog.defaultPackForEngine(engineKind)
    val isVieNeuNano = effectivePack == TtsVoiceCatalog.PACK_VIENEU_NANO || engineKind == TtsEngineKind.VIENEU_NANO
    val isVieNeuOnnx = effectivePack == TtsVoiceCatalog.PACK_VIENEU_ONNX ||
        effectivePack == TtsVoiceCatalog.PACK_VIENEU_ONNX_INT8
    val isVieNeuInt8 = effectivePack == TtsVoiceCatalog.PACK_VIENEU_ONNX_INT8
    val isVieNeuFusedQ8 = effectivePack == TtsVoiceCatalog.PACK_VIENEU_FUSED_Q8
    val isVieNeuGguf = effectivePack == TtsVoiceCatalog.PACK_VIENEU_GGUF
    val isPiper = engineKind == TtsEngineKind.PIPER &&
        !isVieNeuNano && !isVieNeuOnnx && !isVieNeuFusedQ8 && !isVieNeuGguf

    val badgeLabel = when {
        isVieNeuNano -> stringResource(R.string.dubbing_vt_badge_vieneu_nano)
        isVieNeuFusedQ8 -> stringResource(R.string.dubbing_vt_badge_vieneu_fused_q8)
        isVieNeuInt8 -> stringResource(R.string.dubbing_vt_badge_vieneu_int8)
        isVieNeuOnnx -> stringResource(R.string.dubbing_vt_badge_vieneu_onnx)
        isVieNeuGguf -> stringResource(R.string.dubbing_vt_badge_vieneu_gguf)
        else -> stringResource(R.string.dubbing_vt_badge_piper)
    }

    NexoCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentPadding = PaddingValues(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("voice_tuning_card"),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dubbing_vt_title, badgeLabel),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { onTuningChange(VoiceTuningParams()) },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("vt_reset_button"),
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_vt_reset),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }

            // Common: Speed
            TuningSliderRow(
                label = stringResource(R.string.dubbing_vt_speed, tuning.speed),
                value = tuning.speed,
                valueRange = 0.5f..2.0f,
                onValueChange = { raw ->
                    val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(0.5f, 2.0f)
                    onTuningChange(tuning.copy(speed = snapped))
                },
                testTag = "vt_speed_slider",
            )

            // Common: Pitch
            TuningSliderRow(
                label = stringResource(R.string.dubbing_vt_pitch, tuning.pitchSemitones),
                value = tuning.pitchSemitones,
                valueRange = -6f..6f,
                onValueChange = { raw ->
                    val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(-6f, 6f)
                    onTuningChange(tuning.copy(pitchSemitones = snapped))
                },
                testTag = "vt_pitch_slider",
            )

            if (isPiper) {
                TuningSliderRow(
                    label = stringResource(R.string.dubbing_vt_noise_scale, tuning.noiseScale),
                    value = tuning.noiseScale,
                    valueRange = 0.05f..1.5f,
                    onValueChange = { raw ->
                        val snapped = ((raw * 100f).roundToInt() / 100f).coerceIn(0.05f, 1.5f)
                        onTuningChange(tuning.copy(noiseScale = snapped))
                    },
                    testTag = "vt_piper_noise_scale_slider",
                )
                TuningSliderRow(
                    label = stringResource(R.string.dubbing_vt_noise_scale_w, tuning.noiseScaleW),
                    value = tuning.noiseScaleW,
                    valueRange = 0.05f..1.5f,
                    onValueChange = { raw ->
                        val snapped = ((raw * 100f).roundToInt() / 100f).coerceIn(0.05f, 1.5f)
                        onTuningChange(tuning.copy(noiseScaleW = snapped))
                    },
                    testTag = "vt_piper_noise_scale_w_slider",
                )
            }

            if (isVieNeuNano) {
                Text(
                    text = stringResource(R.string.dubbing_vt_nano_steps),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        8 to R.string.dubbing_vt_nano_steps_fast,
                        16 to R.string.dubbing_vt_nano_steps_balanced,
                        24 to R.string.dubbing_vt_nano_steps_high,
                    ).forEach { (stepValue, labelRes) ->
                        FilterChip(
                            selected = tuning.nanoSteps == stepValue,
                            onClick = { onTuningChange(tuning.copy(nanoSteps = stepValue)) },
                            label = {
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("vt_nano_steps_$stepValue"),
                        )
                    }
                }
                TuningSliderRow(
                    label = stringResource(R.string.dubbing_vt_nano_cfg, tuning.nanoCfg),
                    value = tuning.nanoCfg,
                    valueRange = 0.0f..5.0f,
                    onValueChange = { raw ->
                        val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(0.0f, 5.0f)
                        onTuningChange(tuning.copy(nanoCfg = snapped))
                    },
                    testTag = "vt_nano_cfg_slider",
                )
                TuningSliderRow(
                    label = stringResource(R.string.dubbing_vt_nano_sway, tuning.nanoSway),
                    value = tuning.nanoSway,
                    valueRange = -1.0f..1.0f,
                    onValueChange = { raw ->
                        val snapped = ((raw * 4f).roundToInt() / 4f).coerceIn(-1.0f, 1.0f)
                        onTuningChange(tuning.copy(nanoSway = snapped))
                    },
                    testTag = "vt_nano_sway_slider",
                )
            }

            if (isVieNeuOnnx || isVieNeuGguf) {
                TuningSliderRow(
                    label = stringResource(R.string.dubbing_vt_temperature, tuning.temperature),
                    value = tuning.temperature,
                    valueRange = 0.1f..1.35f,
                    onValueChange = { raw ->
                        val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(0.1f, 1.35f)
                        onTuningChange(tuning.copy(temperature = snapped))
                    },
                    testTag = "vt_vieneu_temperature_slider",
                )
                TuningSliderRow(
                    label = stringResource(R.string.dubbing_vt_top_k, tuning.topK),
                    value = tuning.topK.toFloat(),
                    valueRange = 1f..100f,
                    onValueChange = { raw ->
                        onTuningChange(tuning.copy(topK = raw.roundToInt().coerceIn(1, 100)))
                    },
                    testTag = "vt_vieneu_top_k_slider",
                )
                TuningSliderRow(
                    label = stringResource(R.string.dubbing_vt_top_p, tuning.topP),
                    value = tuning.topP,
                    valueRange = 0.5f..1.0f,
                    onValueChange = { raw ->
                        val snapped = ((raw * 100f).roundToInt() / 100f).coerceIn(0.5f, 1.0f)
                        onTuningChange(tuning.copy(topP = snapped))
                    },
                    testTag = "vt_vieneu_top_p_slider",
                )
            }

            if (isVieNeuFusedQ8) {
                Text(
                    text = stringResource(R.string.dubbing_vt_fused_sampling_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vt_vieneu_fused_note"),
                )
            }

            if (isVieNeuOnnx) {
                TuningSliderRow(
                    label = stringResource(R.string.dubbing_vt_rep_penalty, tuning.repetitionPenalty),
                    value = tuning.repetitionPenalty,
                    valueRange = 1.0f..1.6f,
                    onValueChange = { raw ->
                        val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(1.0f, 1.6f)
                        onTuningChange(tuning.copy(repetitionPenalty = snapped))
                    },
                    testTag = "vt_vieneu_rep_penalty_slider",
                )
            }

            if (isVieNeuOnnx || isVieNeuFusedQ8) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_vt_use_ref_codes),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                    )
                    Switch(
                        checked = tuning.useRefCodes,
                        onCheckedChange = { onTuningChange(tuning.copy(useRefCodes = it)) },
                        modifier = Modifier.testTag("vt_vieneu_ref_codes_switch"),
                    )
                }
            }
        }
    }
}

@Composable
private fun TuningSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    testTag: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag),
        )
    }
}
