package com.nexo.transvideo.feature.dubbing.impl.studio.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.SpeedCurve
import com.nexo.transvideo.core.model.SpeedCurvePreset
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeedCurveExtrasSection(
    clip: VideoClip,
    enabled: Boolean,
    onSetSpeedCurve: (SpeedCurve?) -> Unit,
    onSetReversed: (Boolean) -> Unit,
    onSetSmoothSlowMo: (Boolean) -> Unit,
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text(
        text = stringResource(R.string.dubbing_edit_speed_curve_title),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FilterChip(
            selected = clip.speedCurve == null,
            enabled = enabled,
            onClick = { onSetSpeedCurve(null) },
            label = { Text(stringResource(R.string.dubbing_edit_filter_none), maxLines = 1) },
            shape = NexoShapes.Control,
            modifier = Modifier.testTag("speed_curve_NONE"),
        )
        SpeedCurvePreset.entries.filterNot { it == SpeedCurvePreset.CUSTOM }.forEach { preset ->
            FilterChip(
                selected = clip.speedCurve?.preset == preset,
                enabled = enabled,
                onClick = { onSetSpeedCurve(SpeedCurve.forPreset(preset)) },
                label = { Text(preset.displayNameVi, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("speed_curve_${preset.name}"),
            )
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = stringResource(R.string.dubbing_edit_reverse_toggle), style = MaterialTheme.typography.bodySmall)
        Switch(
            checked = clip.reversed,
            enabled = enabled,
            onCheckedChange = onSetReversed,
            modifier = Modifier.testTag("speed_reverse_switch"),
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = stringResource(R.string.dubbing_edit_smooth_slowmo), style = MaterialTheme.typography.bodySmall)
        Switch(
            checked = clip.smoothSlowMo,
            enabled = enabled,
            onCheckedChange = onSetSmoothSlowMo,
            modifier = Modifier.testTag("speed_smooth_slowmo_switch"),
        )
    }
}

@Composable
internal fun ColorGradingPanelContent(
    clip: VideoClip,
    enabled: Boolean,
    onSetAdjustments: (ColorAdjustments?) -> Unit,
    onImportLutClick: () -> Unit,
) {
    val adj = clip.adjustments ?: ColorAdjustments()

    GradeSlider("Phơi sáng (Exposure)", adj.exposure, -1f..1f, enabled, "grade_exposure") {
        onSetAdjustments(adj.copy(exposure = it))
    }
    GradeSlider("Nhiệt độ màu (Temp)", adj.temperature, -1f..1f, enabled, "grade_temp") {
        onSetAdjustments(adj.copy(temperature = it))
    }
    GradeSlider("Sắc thái (Tint)", adj.tint, -1f..1f, enabled, "grade_tint") {
        onSetAdjustments(adj.copy(tint = it))
    }
    GradeSlider("Tương phản (Contrast)", adj.contrast, -1f..1f, enabled, "grade_contrast") {
        onSetAdjustments(adj.copy(contrast = it))
    }
    GradeSlider("Bão hòa (Saturation)", adj.saturation, -1f..1f, enabled, "grade_saturation") {
        onSetAdjustments(adj.copy(saturation = it))
    }
    GradeSlider("Viền tối (Vignette)", adj.vignette, 0f..1f, enabled, "grade_vignette") {
        onSetAdjustments(adj.copy(vignette = it))
    }
    GradeSlider("Mờ phim (Fade)", adj.fade, 0f..1f, enabled, "grade_fade") {
        onSetAdjustments(adj.copy(fade = it))
    }
    GradeSlider("Hạt phim (Grain)", adj.grain, 0f..1f, enabled, "grade_grain") {
        onSetAdjustments(adj.copy(grain = it))
    }
    GradeSlider("Tăng nét (Sharpen)", adj.sharpen, 0f..1f, enabled, "grade_sharpen") {
        onSetAdjustments(adj.copy(sharpen = it))
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    NexoTonalButton(
        onClick = onImportLutClick,
        enabled = enabled,
        shape = NexoShapes.Control,
        modifier = Modifier.fillMaxWidth().testTag("grade_import_lut_button"),
    ) {
        Text(
            text = adj.lutRef?.name?.takeIf { it.isNotBlank() }?.let {
                stringResource(R.string.dubbing_edit_lut_active, it)
            } ?: stringResource(R.string.dubbing_edit_lut_import),
            maxLines = 1,
        )
    }

    if (!adj.isIdentity()) {
        TextButton(
            onClick = { onSetAdjustments(null) },
            enabled = enabled,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("grade_reset_button"),
        ) {
            Text(stringResource(R.string.dubbing_edit_filter_reset))
        }
    }
}

@Composable
private fun GradeSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    testTag: String,
    onValueChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = String.format(Locale.US, "%+.2f", value),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Slider(
        value = value.coerceIn(range.start, range.endInclusive),
        onValueChange = onValueChange,
        valueRange = range,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag(testTag),
    )
}
