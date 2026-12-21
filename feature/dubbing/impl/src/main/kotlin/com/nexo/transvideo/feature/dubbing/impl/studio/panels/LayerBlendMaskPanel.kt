package com.nexo.transvideo.feature.dubbing.impl.studio.panels

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.BlendModeKind
import com.nexo.transvideo.core.model.ChromaKeySpec
import com.nexo.transvideo.core.model.LayerMask
import com.nexo.transvideo.core.model.MaskShape
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R

private val CHROMA_PRESET_COLORS = listOf(
    "green" to 0xFF00FF00.toInt(),
    "blue" to 0xFF0066FF.toInt(),
    "cyan" to 0xFF00E5FF.toInt(),
    "black" to 0xFF000000.toInt(),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayerBlendMaskPanelContent(
    clip: VideoClip,
    selectedOverlay: OverlayItem?,
    playheadMs: Long,
    enabled: Boolean,
    onUpdateBlendOpacity: (BlendModeKind, Float) -> Unit,
    onUpdateMask: (LayerMask?) -> Unit,
    onUpdateChromaKey: (ChromaKeySpec?) -> Unit,
    onToggleKeyframeAtPlayhead: (OverlayItem) -> Unit,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = NexoShapes.Control,
            modifier = Modifier.fillMaxWidth().testTag("layer_sdk_gate_notice"),
        ) {
            Text(
                text = stringResource(R.string.dubbing_edit_sdk26_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(10.dp),
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_opacity_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "${(clip.opacity.coerceIn(0f, 1f) * 100).toInt()}%",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Slider(
        value = clip.opacity.coerceIn(0f, 1f),
        onValueChange = { onUpdateBlendOpacity(clip.blendMode, it) },
        valueRange = 0f..1f,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("layer_opacity_slider"),
    )

    LayerBlendModeSection(
        blendMode = clip.blendMode,
        enabled = enabled,
        onSelectBlendMode = { onUpdateBlendOpacity(it, clip.opacity) },
    )

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    LayerMaskAndChromaSections(
        mask = clip.mask,
        chromaKey = clip.chromaKey,
        enabled = enabled,
        onUpdateMask = onUpdateMask,
        onUpdateChromaKey = onUpdateChromaKey,
    )

    if (selectedOverlay != null) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val hasKf = selectedOverlay.keyframesScale.any { kotlin.math.abs(it.tMs - (playheadMs - selectedOverlay.startMs)) <= 50L }
        NexoTonalButton(
            onClick = { onToggleKeyframeAtPlayhead(selectedOverlay) },
            enabled = enabled,
            shape = NexoShapes.Control,
            modifier = Modifier.fillMaxWidth().testTag("overlay_keyframe_toggle_button"),
        ) {
            Text(
                text = stringResource(
                    if (hasKf) R.string.dubbing_edit_kf_remove else R.string.dubbing_edit_kf_add,
                    selectedOverlay.keyframesScale.size,
                ),
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayerBlendModeSection(
    blendMode: BlendModeKind,
    enabled: Boolean,
    onSelectBlendMode: (BlendModeKind) -> Unit,
) {
    Text(
        text = stringResource(R.string.dubbing_edit_blend_title),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BlendModeKind.entries.forEach { mode ->
            FilterChip(
                selected = blendMode == mode,
                enabled = enabled,
                onClick = { onSelectBlendMode(mode) },
                label = { Text(mode.displayNameVi, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("blend_mode_${mode.name}"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayerMaskAndChromaSections(
    mask: LayerMask?,
    chromaKey: ChromaKeySpec?,
    enabled: Boolean,
    onUpdateMask: (LayerMask?) -> Unit,
    onUpdateChromaKey: (ChromaKeySpec?) -> Unit,
) {
    val safeMask = mask ?: LayerMask()
    Text(
        text = stringResource(R.string.dubbing_edit_mask_title),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MaskShape.entries.forEach { shape ->
            FilterChip(
                selected = safeMask.shape == shape,
                enabled = enabled,
                onClick = {
                    onUpdateMask(if (shape == MaskShape.NONE) null else safeMask.copy(shape = shape))
                },
                label = { Text(shape.displayNameVi, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("mask_shape_${shape.name}"),
            )
        }
    }
    if (safeMask.isActive()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.dubbing_edit_mask_invert),
                style = MaterialTheme.typography.bodySmall,
            )
            Switch(
                checked = safeMask.invert,
                enabled = enabled,
                onCheckedChange = { onUpdateMask(safeMask.copy(invert = it)) },
                modifier = Modifier.testTag("mask_invert_switch"),
            )
        }
        Text(
            text = stringResource(R.string.dubbing_edit_mask_feather, (safeMask.feather * 100).toInt()),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = safeMask.feather.coerceIn(0f, 0.4f),
            onValueChange = { onUpdateMask(safeMask.copy(feather = it)) },
            valueRange = 0f..0.4f,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("mask_feather_slider"),
        )
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    val ck = chromaKey ?: ChromaKeySpec()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_chroma_title),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Switch(
            checked = ck.enabled,
            enabled = enabled,
            onCheckedChange = { onUpdateChromaKey(ck.copy(enabled = it)) },
            modifier = Modifier.testTag("chroma_enable_switch"),
        )
    }
    if (ck.enabled) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CHROMA_PRESET_COLORS.forEach { (key, argb) ->
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            width = if (ck.keyColorArgb == argb) 2.dp else 1.dp,
                            color = if (ck.keyColorArgb == argb) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            shape = CircleShape,
                        )
                        .clickable(enabled = enabled) {
                            onUpdateChromaKey(ck.copy(keyColorArgb = argb))
                        }
                        .testTag("chroma_color_$key"),
                )
            }
        }
        Text(
            text = stringResource(R.string.dubbing_edit_chroma_strength, (ck.strength * 100).toInt()),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = ck.strength.coerceIn(0.05f, 0.9f),
            onValueChange = { onUpdateChromaKey(ck.copy(strength = it)) },
            valueRange = 0.05f..0.9f,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("chroma_strength_slider"),
        )
        Text(
            text = stringResource(R.string.dubbing_edit_chroma_spill, (ck.edgeSpill * 100).toInt()),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = ck.edgeSpill.coerceIn(0f, 1f),
            onValueChange = { onUpdateChromaKey(ck.copy(edgeSpill = it)) },
            valueRange = 0f..1f,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("chroma_spill_slider"),
        )
    }
}
