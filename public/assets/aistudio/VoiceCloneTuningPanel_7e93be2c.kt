package com.nexo.tts.feature.studio

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.tts.core.model.CloneTuningPreset
import com.nexo.tts.core.model.ClonedVoiceTuning
import com.nexo.tts.core.model.EngineType
import com.nexo.tts.core.model.SynthesisState
import com.nexo.tts.core.model.VieNeuDialect
import com.nexo.tts.core.model.VoiceProfile
import com.nexo.tts.core.nativetts.PlaybackUiState
import com.nexo.tts.core.ui.R
import com.nexo.tts.core.ui.components.VoiceParameterSliderRow
import com.nexo.tts.core.ui.theme.LocalNexoColors
import java.util.Locale

internal fun clonePresetLabelRes(preset: CloneTuningPreset): Int = when (preset) {
  CloneTuningPreset.ORIGINAL_PROSODY -> R.string.clone_preset_original
  CloneTuningPreset.BALANCED -> R.string.clone_preset_balanced
  CloneTuningPreset.CLEAR_STABLE -> R.string.clone_preset_clear
  CloneTuningPreset.CUSTOM -> R.string.clone_preset_custom
}

internal fun clonePresetDescRes(preset: CloneTuningPreset): Int = when (preset) {
  CloneTuningPreset.ORIGINAL_PROSODY -> R.string.clone_preset_original_desc
  CloneTuningPreset.BALANCED -> R.string.clone_preset_balanced_desc
  CloneTuningPreset.CLEAR_STABLE -> R.string.clone_preset_clear_desc
  CloneTuningPreset.CUSTOM -> R.string.clone_preset_custom_desc
}

internal fun dialectLabelRes(dialect: VieNeuDialect): Int = when (dialect) {
  VieNeuDialect.AUTO -> R.string.dialect_auto
  VieNeuDialect.NORTH -> R.string.dialect_north
  VieNeuDialect.CENTRAL -> R.string.dialect_central
  VieNeuDialect.SOUTH -> R.string.dialect_south
}

internal fun engineBadgeRes(engine: EngineType): Int = when (engine) {
  EngineType.VIENEU_TURBO_ONNX -> R.string.clone_engine_badge_turbo
  else -> R.string.clone_engine_badge_nano
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceCloneTuningPanel(
  voice: VoiceProfile,
  synthesisState: SynthesisState,
  playback: PlaybackUiState,
  onUpdateTuning: (ClonedVoiceTuning) -> Unit,
  onPreviewVoice: (sampleText: String, tuning: ClonedVoiceTuning) -> Unit,
  onStopPreview: () -> Unit,
  onUseInStudio: (ClonedVoiceTuning) -> Unit,
  modifier: Modifier = Modifier,
) {
  val tuning = voice.cloneTuning ?: ClonedVoiceTuning.forPreset(
    preset = CloneTuningPreset.ORIGINAL_PROSODY,
    engine = voice.engine,
    dialect = voice.dialect,
  )
  val defaultSample = stringResource(R.string.clone_test_default_sample)
  var sampleText by rememberSaveable { mutableStateOf(defaultSample) }

  val isBusy = synthesisState is SynthesisState.Preparing ||
    synthesisState is SynthesisState.Processing ||
    synthesisState is SynthesisState.Finalizing
  val isNano = voice.engine == EngineType.VIENEU_NANO

  Surface(
    shape = RoundedCornerShape(18.dp),
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = modifier
      .fillMaxWidth()
      .testTag("clone_tuning_panel"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Filled.Tune,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.clone_tuning_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = "${voice.name} · ${stringResource(engineBadgeRes(voice.engine))}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = LocalNexoColors.current.success.copy(alpha = 0.14f),
        ) {
          Text(
            text = stringResource(R.string.clone_tuning_saved_hint),
            style = MaterialTheme.typography.labelSmall,
            color = LocalNexoColors.current.success,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
      }

      // Engine prosody behavior note
      Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isNano) {
          MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        } else {
          MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        },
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
            text = stringResource(
              if (isNano) R.string.clone_prosody_note_nano else R.string.clone_prosody_note_turbo,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
      }

      // Tuning presets
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = stringResource(R.string.clone_preset_label),
          style = MaterialTheme.typography.labelLarge,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          val selectablePresets = listOf(
            CloneTuningPreset.ORIGINAL_PROSODY,
            CloneTuningPreset.BALANCED,
            CloneTuningPreset.CLEAR_STABLE,
          )
          selectablePresets.forEach { preset ->
            FilterChip(
              selected = tuning.preset == preset,
              onClick = {
                onUpdateTuning(
                  ClonedVoiceTuning.forPreset(
                    preset = preset,
                    engine = voice.engine,
                    dialect = tuning.dialect,
                  ),
                )
              },
              label = { Text(stringResource(clonePresetLabelRes(preset))) },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("clone_preset_${preset.name.lowercase(Locale.ROOT)}"),
            )
          }
          if (tuning.preset == CloneTuningPreset.CUSTOM) {
            FilterChip(
              selected = true,
              onClick = {},
              label = { Text(stringResource(R.string.clone_preset_custom)) },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("clone_preset_custom"),
            )
          }
        }
        Text(
          text = stringResource(clonePresetDescRes(tuning.preset)),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

      // Engine-specific tuning controls
      VoiceParameterSliderRow(
        label = stringResource(R.string.control_speed),
        valueText = String.format(Locale.US, "%.2fx", tuning.speed),
        value = tuning.speed,
        valueRange = 0.5f..2.0f,
        step = 0.1f,
        onValueChange = {
          onUpdateTuning(tuning.copy(preset = CloneTuningPreset.CUSTOM, speed = it))
        },
      )

      if (isNano) {
        Text(
          text = stringResource(R.string.control_steps),
          style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          listOf(
            8 to R.string.control_steps_fast,
            16 to R.string.control_steps_balanced,
            24 to R.string.control_steps_high,
          ).forEach { (stepValue, labelRes) ->
            FilterChip(
              selected = tuning.steps == stepValue,
              onClick = {
                onUpdateTuning(tuning.copy(preset = CloneTuningPreset.CUSTOM, steps = stepValue))
              },
              label = { Text(stringResource(labelRes)) },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("clone_steps_chip_$stepValue"),
            )
          }
        }

        VoiceParameterSliderRow(
          label = stringResource(R.string.control_cfg),
          valueText = String.format(Locale.US, "%.1f", tuning.cfg),
          value = tuning.cfg,
          valueRange = 0.0f..5.0f,
          step = 0.5f,
          onValueChange = {
            onUpdateTuning(tuning.copy(preset = CloneTuningPreset.CUSTOM, cfg = it))
          },
        )

        VoiceParameterSliderRow(
          label = stringResource(R.string.control_sway),
          valueText = String.format(Locale.US, "%.2f", tuning.sway),
          value = tuning.sway,
          valueRange = -1.0f..1.0f,
          step = 0.25f,
          onValueChange = {
            onUpdateTuning(tuning.copy(preset = CloneTuningPreset.CUSTOM, sway = it))
          },
        )
      } else {
        VoiceParameterSliderRow(
          label = stringResource(R.string.control_noise_scale),
          valueText = String.format(Locale.US, "%.2f", tuning.noiseScale),
          value = tuning.noiseScale,
          valueRange = 0.1f..1.0f,
          step = 0.05f,
          onValueChange = {
            onUpdateTuning(tuning.copy(preset = CloneTuningPreset.CUSTOM, noiseScale = it))
          },
        )

        VieNeuTurboAdvancedSamplingSection(
          topK = tuning.topK,
          topP = tuning.topP,
          repetitionPenalty = tuning.repetitionPenalty,
          useRefCodes = tuning.useRefCodes,
          onTopKChange = {
            onUpdateTuning(tuning.copy(preset = CloneTuningPreset.CUSTOM, topK = it))
          },
          onTopPChange = {
            onUpdateTuning(tuning.copy(preset = CloneTuningPreset.CUSTOM, topP = it))
          },
          onRepetitionPenaltyChange = {
            onUpdateTuning(tuning.copy(preset = CloneTuningPreset.CUSTOM, repetitionPenalty = it))
          },
          onUseRefCodesChange = {
            onUpdateTuning(tuning.copy(preset = CloneTuningPreset.CUSTOM, useRefCodes = it))
          },
        )
      }

      VieNeuSeedVariationRow(
        seed = tuning.seed,
        onSeedChange = { newSeed ->
          onUpdateTuning(tuning.copy(seed = newSeed))
        },
      )

      VieNeuDialectSelector(
        selected = tuning.dialect,
        onSelect = { newDialect ->
          onUpdateTuning(tuning.copy(dialect = newDialect))
        },
      )

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

      // Live test sandbox
      Text(
        text = stringResource(R.string.clone_test_title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
      )

      OutlinedTextField(
        value = sampleText,
        onValueChange = { sampleText = it },
        minLines = 2,
        maxLines = 4,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("clone_test_sample_input"),
      )

      if (isBusy) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
          val statusLabel = when (synthesisState) {
            is SynthesisState.Processing -> stringResource(
              R.string.studio_generating_progress,
              synthesisState.completedChunks,
              synthesisState.totalChunks.coerceAtLeast(1),
              synthesisState.activeBackend,
            )
            SynthesisState.Finalizing -> stringResource(R.string.studio_finalizing)
            else -> stringResource(R.string.studio_preparing)
          }
          Text(
            text = statusLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
          )
        }
      } else if (synthesisState is SynthesisState.Failed) {
        Text(
          text = synthesisState.message,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.error,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        OutlinedButton(
          onClick = {
            if (isBusy || playback.isPlaying) {
              onStopPreview()
            } else {
              onPreviewVoice(sampleText, tuning)
            }
          },
          enabled = isBusy || playback.isPlaying || sampleText.isNotBlank(),
          modifier = Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .testTag("clone_test_play_button"),
        ) {
          Icon(
            imageVector = if (isBusy || playback.isPlaying) Icons.Filled.Stop else Icons.Filled.PlayArrow,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(
            text = stringResource(
              if (isBusy || playback.isPlaying) R.string.clone_test_stop_cta else R.string.clone_test_play_cta,
            ),
          )
        }

        Button(
          onClick = { onUseInStudio(tuning) },
          colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
          ),
          modifier = Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .testTag("clone_use_in_studio_button"),
        ) {
          Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.clone_use_in_studio_cta))
        }
      }
    }
  }
}
