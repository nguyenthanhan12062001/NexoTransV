package com.nexo.tts.feature.studio

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.tts.core.model.TtsSynthesisParams
import com.nexo.tts.core.model.VieNeuDialect
import com.nexo.tts.core.ui.R
import com.nexo.tts.core.ui.components.VoiceParameterSliderRow
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.random.Random

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VieNeuNanoControls(
  params: TtsSynthesisParams,
  onUpdateParams: (TtsSynthesisParams) -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(
      text = stringResource(R.string.control_steps),
      style = MaterialTheme.typography.bodyMedium,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      val stepOptions = listOf(
        8 to R.string.control_steps_fast,
        16 to R.string.control_steps_balanced,
        24 to R.string.control_steps_high,
      )
      stepOptions.forEach { (stepValue, labelRes) ->
        FilterChip(
          selected = params.steps == stepValue,
          onClick = { onUpdateParams(params.copy(steps = stepValue)) },
          label = { Text(stringResource(labelRes)) },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("vieneu_steps_chip_$stepValue"),
        )
      }
    }

    VoiceParameterSliderRow(
      label = stringResource(R.string.control_cfg),
      valueText = String.format(Locale.US, "%.1f", params.cfg),
      value = params.cfg,
      valueRange = 0.0f..5.0f,
      step = 0.5f,
      onValueChange = { onUpdateParams(params.copy(cfg = it)) },
    )

    VoiceParameterSliderRow(
      label = stringResource(R.string.control_sway),
      valueText = String.format(Locale.US, "%.2f", params.sway),
      value = params.sway,
      valueRange = -1.0f..1.0f,
      step = 0.25f,
      onValueChange = { onUpdateParams(params.copy(sway = it)) },
    )

    VieNeuDialectSelector(
      selected = params.vieNeuDialect,
      onSelect = { onUpdateParams(params.copy(vieNeuDialect = it)) },
    )

    VieNeuSeedVariationRow(
      seed = params.seed,
      onSeedChange = { onUpdateParams(params.copy(seed = it)) },
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VieNeuDialectSelector(
  selected: VieNeuDialect,
  onSelect: (VieNeuDialect) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Text(
      text = stringResource(R.string.dialect_label),
      style = MaterialTheme.typography.bodyMedium,
    )
    val options = listOf(
      VieNeuDialect.AUTO to R.string.dialect_auto,
      VieNeuDialect.NORTH to R.string.dialect_north,
      VieNeuDialect.CENTRAL to R.string.dialect_central,
      VieNeuDialect.SOUTH to R.string.dialect_south,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      options.forEach { (dialect, labelRes) ->
        FilterChip(
          selected = selected == dialect,
          onClick = { onSelect(dialect) },
          label = { Text(stringResource(labelRes)) },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("vieneu_dialect_${dialect.name.lowercase(Locale.ROOT)}"),
        )
      }
    }
  }
}

@Composable
internal fun VieNeuSeedVariationRow(
  seed: Long,
  onSeedChange: (Long) -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
      text = stringResource(R.string.control_seed_label, seed),
      style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.weight(1f),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    if (seed != 1234L) {
      IconButton(
        onClick = { onSeedChange(1234L) },
        modifier = Modifier.testTag("vieneu_seed_reset"),
      ) {
        Icon(
          imageVector = Icons.Filled.Refresh,
          contentDescription = stringResource(R.string.action_reset),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(18.dp),
        )
      }
    }
    OutlinedButton(
      onClick = { onSeedChange(Random.nextLong(1L, 999_999L)) },
      modifier = Modifier
        .heightIn(min = 40.dp)
        .testTag("vieneu_seed_randomize"),
    ) {
      Icon(Icons.Filled.Casino, contentDescription = null, modifier = Modifier.size(16.dp))
      Spacer(Modifier.width(6.dp))
      Text(stringResource(R.string.control_seed_randomize), style = MaterialTheme.typography.labelMedium)
    }
  }
}

@Composable
internal fun VieNeuTurboAdvancedSamplingSection(
  topK: Int,
  topP: Float,
  repetitionPenalty: Float,
  useRefCodes: Boolean,
  onTopKChange: (Int) -> Unit,
  onTopPChange: (Float) -> Unit,
  onRepetitionPenaltyChange: (Float) -> Unit,
  onUseRefCodesChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  var expanded by rememberSaveable { mutableStateOf(false) }

  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 48.dp)
          .clickable { expanded = !expanded }
          .padding(horizontal = 12.dp, vertical = 8.dp)
          .testTag("turbo_advanced_toggle"),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = stringResource(R.string.control_turbo_advanced_title),
          style = MaterialTheme.typography.labelLarge,
          modifier = Modifier.weight(1f),
        )
        Text(
          text = "K=$topK · P=${String.format(Locale.US, "%.2f", topP)}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(4.dp))
        Icon(
          imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      AnimatedVisibility(visible = expanded) {
        Column(
          modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          VoiceParameterSliderRow(
            label = stringResource(R.string.control_turbo_top_k),
            valueText = "$topK",
            value = topK.toFloat(),
            valueRange = 5f..80f,
            step = 5f,
            onValueChange = { onTopKChange(it.roundToInt().coerceIn(1, 100)) },
          )
          VoiceParameterSliderRow(
            label = stringResource(R.string.control_turbo_top_p),
            valueText = String.format(Locale.US, "%.2f", topP),
            value = topP,
            valueRange = 0.50f..1.00f,
            step = 0.05f,
            onValueChange = { onTopPChange(it.coerceIn(0.50f, 1.00f)) },
          )
          VoiceParameterSliderRow(
            label = stringResource(R.string.control_turbo_rep_penalty),
            valueText = String.format(Locale.US, "%.2f", repetitionPenalty),
            value = repetitionPenalty,
            valueRange = 1.00f..1.50f,
            step = 0.05f,
            onValueChange = { onRepetitionPenaltyChange(it.coerceIn(1.00f, 1.50f)) },
          )
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .clickable { onUseRefCodesChange(!useRefCodes) }
              .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column(
              modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Text(
                text = stringResource(R.string.control_turbo_use_ref_codes),
                style = MaterialTheme.typography.bodyMedium,
              )
              Text(
                text = stringResource(R.string.control_turbo_use_ref_codes_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Switch(
              checked = useRefCodes,
              onCheckedChange = onUseRefCodesChange,
              modifier = Modifier.testTag("turbo_use_ref_codes_switch"),
            )
          }
        }
      }
    }
  }
}

@Composable
internal fun VieNeuTurboOnnxControls(
  params: TtsSynthesisParams,
  onUpdateParams: (TtsSynthesisParams) -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Surface(
      modifier = Modifier.fillMaxWidth(),
      shape = RoundedCornerShape(12.dp),
      color = MaterialTheme.colorScheme.surfaceContainerLow,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
      Column(
        modifier = Modifier.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(
          text = stringResource(R.string.turbo_onnx_info_label),
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.primary,
        )
        Text(
          text = stringResource(R.string.turbo_onnx_emotion_hint),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    VieNeuDialectSelector(
      selected = params.vieNeuDialect,
      onSelect = { onUpdateParams(params.copy(vieNeuDialect = it)) },
    )

    VoiceParameterSliderRow(
      label = stringResource(R.string.control_noise_scale),
      valueText = String.format(Locale.US, "%.2f", params.noiseScale),
      value = params.noiseScale,
      valueRange = 0.1f..1.0f,
      step = 0.05f,
      onValueChange = { onUpdateParams(params.copy(noiseScale = it)) },
    )

    VieNeuSeedVariationRow(
      seed = params.seed,
      onSeedChange = { onUpdateParams(params.copy(seed = it)) },
    )

    VieNeuTurboAdvancedSamplingSection(
      topK = params.turboTopK,
      topP = params.turboTopP,
      repetitionPenalty = params.turboRepetitionPenalty,
      useRefCodes = params.turboUseRefCodes,
      onTopKChange = { onUpdateParams(params.copy(turboTopK = it)) },
      onTopPChange = { onUpdateParams(params.copy(turboTopP = it)) },
      onRepetitionPenaltyChange = { onUpdateParams(params.copy(turboRepetitionPenalty = it)) },
      onUseRefCodesChange = { onUpdateParams(params.copy(turboUseRefCodes = it)) },
    )
  }
}

@Composable
internal fun VieNeuGgufControls(
  params: TtsSynthesisParams,
  onUpdateParams: (TtsSynthesisParams) -> Unit,
  onPickGgufReferenceJson: () -> Unit,
  onClearGgufReferenceJson: () -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    VieNeuDialectSelector(
      selected = params.vieNeuDialect,
      onSelect = { onUpdateParams(params.copy(vieNeuDialect = it)) },
    )
    VoiceParameterSliderRow(
      label = stringResource(R.string.control_noise_scale),
      valueText = String.format(Locale.US, "%.2f", params.noiseScale),
      value = params.noiseScale,
      valueRange = 0.1f..1.0f,
      step = 0.05f,
      onValueChange = { onUpdateParams(params.copy(noiseScale = it)) },
    )

    val refPath = params.referenceAudioPath?.takeIf { it.endsWith(".json", ignoreCase = true) }
    val refName = refPath?.let { File(it).name }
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
          text = stringResource(R.string.control_gguf_ref_title),
          style = MaterialTheme.typography.labelLarge,
        )
        Text(
          text = refName ?: stringResource(R.string.control_gguf_ref_none),
          style = MaterialTheme.typography.bodySmall,
          color = if (refName != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(
            onClick = onPickGgufReferenceJson,
            modifier = Modifier
              .weight(1f)
              .heightIn(min = 48.dp)
              .testTag("gguf_pick_json_ref_button"),
          ) {
            Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.control_gguf_ref_pick))
          }
          if (refName != null) {
            TextButton(
              onClick = onClearGgufReferenceJson,
              modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("gguf_clear_json_ref_button"),
            ) {
              Icon(Icons.Filled.Clear, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(4.dp))
              Text(stringResource(R.string.control_gguf_ref_clear))
            }
          }
        }
      }
    }
  }
}
