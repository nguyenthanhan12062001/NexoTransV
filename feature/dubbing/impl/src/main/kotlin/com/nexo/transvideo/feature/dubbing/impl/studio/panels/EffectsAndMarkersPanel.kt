package com.nexo.transvideo.feature.dubbing.impl.studio.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.BuiltInEditCatalog
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EffectCategory
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R
import java.util.Locale
import kotlin.math.abs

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
    onUpdateEffect: (EffectInstance) -> Unit = {},
    onToggleEffectEnabled: (String) -> Unit = {},
    onReplaceEffect: (effectId: String, newEffectTypeId: String) -> Unit = { _, _ -> },
    onToggleEffectKeyframe: (effectId: String, easing: EasingKind) -> Unit = { _, _ -> },
) {
    var selectedCategory by remember { mutableStateOf<EffectCategory?>(null) }
    var intensity by remember { mutableFloatStateOf(0.75f) }
    var replacingEffectId by remember { mutableStateOf<String?>(null) }
    var expandedEffectId by remember { mutableStateOf<String?>(null) }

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

    if (replacingEffectId != null) {
        Text(
            text = "Chọn hiệu ứng thay thế:",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = Color(0xFF2DD4BF),
        )
    }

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
                selected = effects.any { it.effectId == id && it.enabled },
                enabled = enabled,
                onClick = {
                    val targetReplace = replacingEffectId
                    if (targetReplace != null) {
                        onReplaceEffect(targetReplace, id)
                        replacingEffectId = null
                    } else {
                        onAddEffect(id, intensity)
                    }
                },
                label = { Text(nameVi, maxLines = 1) },
                leadingIcon = {
                    Icon(
                        if (replacingEffectId != null) Icons.Default.SwapHoriz else Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("effect_add_$id"),
            )
        }
    }

    if (effects.isNotEmpty()) {
        val maxDurSec = (totalDurationMs / 1000f).coerceAtLeast(1f)
        Text(
            text = stringResource(R.string.dubbing_edit_effects_active, effects.size),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            effects.forEach { eff ->
                val name = BuiltInEditCatalog.videoEffects.firstOrNull { it.first == eff.effectId }?.second ?: eff.effectId
                val isExpanded = expandedEffectId == eff.id
                Surface(
                    onClick = { expandedEffectId = if (isExpanded) null else eff.id },
                    shape = RoundedCornerShape(14.dp),
                    color = if (eff.enabled) Color(0xFF1D2433) else Color(0xFF141821),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            1.dp,
                            if (replacingEffectId == eff.id) Color(0xFF2DD4BF) else Color(0xFF283145),
                            RoundedCornerShape(14.dp),
                        )
                        .testTag("effect_active_${eff.id}"),
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = name,
                                    color = if (eff.enabled) Color.White else Color(0xFF64748B),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                )
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "%.1fs – %.1fs • %d%% • %d KF",
                                        eff.startMs / 1000f,
                                        (eff.endMs.coerceAtMost(totalDurationMs.coerceAtLeast(eff.endMs))) / 1000f,
                                        (eff.intensity * 100).toInt(),
                                        eff.intensityKeyframes.size,
                                    ),
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp,
                                )
                            }
                            Switch(
                                checked = eff.enabled,
                                enabled = enabled,
                                onCheckedChange = { onToggleEffectEnabled(eff.id) },
                                modifier = Modifier.testTag("effect_toggle_${eff.id}"),
                            )
                            IconButton(
                                onClick = { replacingEffectId = if (replacingEffectId == eff.id) null else eff.id },
                                enabled = enabled,
                                modifier = Modifier.testTag("effect_replace_${eff.id}"),
                            ) {
                                Icon(Icons.Default.SwapHoriz, contentDescription = "Thay thế", tint = Color(0xFF2DD4BF))
                            }
                            IconButton(
                                onClick = { onDeleteEffect(eff.id) },
                                enabled = enabled,
                                modifier = Modifier.testTag("effect_delete_${eff.id}"),
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Xóa", tint = MaterialTheme.colorScheme.error)
                            }
                        }

                        if (isExpanded) {
                            Text(
                                text = "Cường độ: ${(eff.intensity * 100).toInt()}% • Tốc độ: ${String.format(Locale.US, "%.1fx", eff.speed)}",
                                color = Color(0xFFCBD5E1),
                                fontSize = 11.sp,
                            )
                            Slider(
                                value = eff.intensity.coerceIn(0f, 1f),
                                onValueChange = { onUpdateEffect(eff.copy(intensity = it)) },
                                valueRange = 0f..1f,
                                enabled = enabled,
                            )
                            Slider(
                                value = eff.speed.coerceIn(0.2f, 3f),
                                onValueChange = { onUpdateEffect(eff.copy(speed = it)) },
                                valueRange = 0.2f..3f,
                                enabled = enabled,
                            )
                            Text(
                                text = String.format(Locale.US, "Bắt đầu: %.1fs | Kết thúc: %.1fs", eff.startMs / 1000f, eff.endMs / 1000f),
                                color = Color(0xFFCBD5E1),
                                fontSize = 11.sp,
                            )
                            Slider(
                                value = (eff.startMs / 1000f).coerceIn(0f, maxDurSec),
                                onValueChange = { sec ->
                                    val s = (sec * 1000f).toLong().coerceAtMost((eff.endMs - 200L).coerceAtLeast(0L))
                                    onUpdateEffect(eff.copy(startMs = s))
                                },
                                valueRange = 0f..maxDurSec,
                                enabled = enabled,
                            )
                            Slider(
                                value = (eff.endMs / 1000f).coerceIn(0.2f, maxDurSec),
                                onValueChange = { sec ->
                                    val e = (sec * 1000f).toLong().coerceAtLeast(eff.startMs + 200L)
                                    onUpdateEffect(eff.copy(endMs = e))
                                },
                                valueRange = 0.2f..maxDurSec,
                                enabled = enabled,
                            )

                            val relMs = (playheadMs - eff.startMs).coerceAtLeast(0L)
                            val hasKf = eff.intensityKeyframes.any { abs(it.tMs - relMs) <= 50L }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                FilterChip(
                                    selected = hasKf,
                                    enabled = enabled,
                                    onClick = { onToggleEffectKeyframe(eff.id, EasingKind.EASE_IN_OUT) },
                                    label = { Text(if (hasKf) "◆ Xóa KF mượt" else "◇ + KF mượt", fontSize = 11.sp) },
                                    modifier = Modifier.testTag("effect_kf_smooth_${eff.id}"),
                                )
                                FilterChip(
                                    selected = false,
                                    enabled = enabled,
                                    onClick = { onToggleEffectKeyframe(eff.id, EasingKind.HOLD) },
                                    label = { Text("◇ + KF bậc thang", fontSize = 11.sp) },
                                    modifier = Modifier.testTag("effect_kf_hold_${eff.id}"),
                                )
                            }
                        }
                    }
                }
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
