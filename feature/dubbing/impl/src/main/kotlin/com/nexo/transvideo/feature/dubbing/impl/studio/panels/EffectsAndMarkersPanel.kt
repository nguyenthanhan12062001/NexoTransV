package com.nexo.transvideo.feature.dubbing.impl.studio.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import com.nexo.transvideo.core.model.BuiltInEditCatalog
import com.nexo.transvideo.core.model.EffectCategory
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EffectsAndMarkersPanelContent(
    effects: List<EffectInstance>,
    markers: List<TimelineMarker>,
    mainTrackMagnet: Boolean,
    playheadMs: Long,
    totalDurationMs: Long,
    enabled: Boolean,
    onAddEffect: (effectId: String, intensity: Float) -> Unit,
    onDeleteEffect: (String) -> Unit,
    onAddMarkerAtPlayhead: () -> Unit,
    onDeleteMarker: (String) -> Unit,
    onToggleMainTrackMagnet: (Boolean) -> Unit,
    onSplitAllAtPlayhead: () -> Unit,
) {
    var selectedCategory by remember { mutableStateOf<EffectCategory?>(null) }
    var intensity by remember { mutableFloatStateOf(0.75f) }

    Text(
        text = stringResource(R.string.dubbing_edit_effects_title),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FilterChip(
            selected = selectedCategory == null,
            enabled = enabled,
            onClick = { selectedCategory = null },
            label = { Text(stringResource(R.string.dubbing_edit_cat_all), maxLines = 1) },
            shape = NexoShapes.Control,
            modifier = Modifier.testTag("effect_cat_ALL"),
        )
        EffectCategory.entries.forEach { cat ->
            FilterChip(
                selected = selectedCategory == cat,
                enabled = enabled,
                onClick = { selectedCategory = cat },
                label = { Text(cat.displayNameVi, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("effect_cat_${cat.name}"),
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_effect_intensity),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "${(intensity * 100).toInt()}%",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Slider(
        value = intensity,
        onValueChange = { intensity = it },
        valueRange = 0.1f..1f,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("effect_intensity_slider"),
    )

    val filtered = remember(selectedCategory) {
        if (selectedCategory == null) BuiltInEditCatalog.videoEffects
        else BuiltInEditCatalog.videoEffects.filter { it.third == selectedCategory }
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        filtered.forEach { (id, nameVi, _) ->
            FilterChip(
                selected = effects.any { it.effectId == id },
                enabled = enabled,
                onClick = { onAddEffect(id, intensity) },
                label = { Text(nameVi, maxLines = 1) },
                leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp)) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("effect_add_$id"),
            )
        }
    }

    if (effects.isNotEmpty()) {
        Text(
            text = stringResource(R.string.dubbing_edit_effects_active, effects.size),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            effects.forEach { eff ->
                val name = BuiltInEditCatalog.videoEffects.firstOrNull { it.first == eff.effectId }?.second ?: eff.effectId
                FilterChip(
                    selected = true,
                    enabled = enabled,
                    onClick = { onDeleteEffect(eff.id) },
                    label = { Text("$name (${eff.startMs / 1000}s–${(eff.endMs.coerceAtMost(totalDurationMs)) / 1000}s)", maxLines = 1) },
                    trailingIcon = { Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(14.dp)) },
                    shape = NexoShapes.Control,
                    modifier = Modifier.testTag("effect_active_${eff.id}"),
                )
            }
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    Text(
        text = stringResource(R.string.dubbing_edit_smart_timeline_title),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_magnet_toggle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Switch(
            checked = mainTrackMagnet,
            enabled = enabled,
            onCheckedChange = onToggleMainTrackMagnet,
            modifier = Modifier.testTag("smart_magnet_switch"),
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NexoTonalButton(
            onClick = onAddMarkerAtPlayhead,
            enabled = enabled,
            shape = NexoShapes.Control,
            modifier = Modifier.weight(1f).testTag("smart_add_marker_button"),
        ) {
            Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.dubbing_edit_add_marker, playheadMs / 1000f), maxLines = 1)
        }
        NexoTonalButton(
            onClick = onSplitAllAtPlayhead,
            enabled = enabled,
            shape = NexoShapes.Control,
            modifier = Modifier.weight(1f).testTag("smart_split_all_button"),
        ) {
            Icon(Icons.Default.ContentCut, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.dubbing_edit_split_all), maxLines = 1)
        }
    }

    if (markers.isNotEmpty()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            markers.forEach { m ->
                FilterChip(
                    selected = false,
                    enabled = enabled,
                    onClick = { onDeleteMarker(m.id) },
                    label = { Text("${m.label.ifBlank { "Mốc" }} ${String.format("%.1fs", m.tMs / 1000f)}", maxLines = 1) },
                    trailingIcon = { Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(14.dp)) },
                    shape = NexoShapes.Control,
                    modifier = Modifier.testTag("marker_chip_${m.id}"),
                )
            }
        }
    }
}
