package com.nexo.transvideo.feature.dubbing.impl.studio.panels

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
import com.nexo.transvideo.core.model.AnimPresetKind
import com.nexo.transvideo.core.model.AnimSpec
import com.nexo.transvideo.core.model.BuiltInEditCatalog
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.TextAlignKind
import com.nexo.transvideo.core.model.TextStyleSpec
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R

private val BUNDLED_FONTS = listOf(
    "be_vietnam_pro" to "Be Vietnam Pro",
    "plus_jakarta_sans" to "Jakarta Sans",
    "montserrat" to "Montserrat",
    "oswald" to "Oswald",
    "merriweather" to "Merriweather",
    "playfair_display" to "Playfair",
    "pacifico" to "Pacifico",
    "roboto" to "Roboto",
    "jetbrains_mono" to "JetBrains Mono",
)

private val QUICK_ANIM_IN = listOf(
    AnimPresetKind.NONE,
    AnimPresetKind.FADE,
    AnimPresetKind.POP,
    AnimPresetKind.BOUNCE,
    AnimPresetKind.SLIDE_UP,
    AnimPresetKind.ZOOM_IN,
    AnimPresetKind.TYPEWRITER,
    AnimPresetKind.SHAKE,
)

private val QUICK_ANIM_LOOP = listOf(
    AnimPresetKind.NONE,
    AnimPresetKind.PULSE,
    AnimPresetKind.FLOAT,
    AnimPresetKind.SHAKE,
)

private val STROKE_COLORS = listOf(
    "black" to 0xFF000000.toInt(),
    "white" to 0xFFFFFFFF.toInt(),
    "gold" to 0xFFFFD54F.toInt(),
    "red" to 0xFFE53935.toInt(),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TextStyleTemplatesSection(
    active: OverlayItem,
    enabled: Boolean,
    onUpdateOverlay: (OverlayItem) -> Unit,
    onAddSticker: (String) -> Unit,
) {
    val style = active.textStyle ?: TextStyleSpec()

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    Text(
        text = stringResource(R.string.dubbing_edit_text_templates),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BuiltInEditCatalog.textTemplates.forEach { tpl ->
            FilterChip(
                selected = style.fontId == tpl.style.fontId && active.bgColorArgb == tpl.bgColorArgb && style.strokeWidthPx == tpl.style.strokeWidthPx,
                enabled = enabled,
                onClick = {
                    onUpdateOverlay(
                        active.copy(
                            colorArgb = tpl.colorArgb,
                            bgColorArgb = tpl.bgColorArgb,
                            fontSizeSp = tpl.fontSizeSp,
                            textStyle = tpl.style,
                            animIn = tpl.animIn,
                        )
                    )
                },
                label = { Text(tpl.nameVi, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("text_template_${tpl.id}"),
            )
        }
    }

    Text(
        text = stringResource(R.string.dubbing_edit_text_fonts),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BUNDLED_FONTS.forEach { (fontId, label) ->
            FilterChip(
                selected = style.fontId == fontId,
                enabled = enabled,
                onClick = { onUpdateOverlay(active.copy(textStyle = style.copy(fontId = fontId))) },
                label = { Text(label, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("text_font_$fontId"),
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_text_stroke, style.strokeWidthPx.toInt()),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            STROKE_COLORS.forEach { (key, argb) ->
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            width = if (style.strokeColorArgb == argb) 2.dp else 1.dp,
                            color = if (style.strokeColorArgb == argb) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            shape = CircleShape,
                        )
                        .clickable(enabled = enabled) {
                            onUpdateOverlay(active.copy(textStyle = style.copy(strokeColorArgb = argb)))
                        }
                        .testTag("text_stroke_color_$key"),
                )
            }
        }
    }
    Slider(
        value = style.strokeWidthPx.coerceIn(0f, 12f),
        onValueChange = { w -> onUpdateOverlay(active.copy(textStyle = style.copy(strokeWidthPx = w))) },
        valueRange = 0f..12f,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("text_stroke_width_slider"),
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = style.bold,
            enabled = enabled,
            onClick = { onUpdateOverlay(active.copy(textStyle = style.copy(bold = !style.bold))) },
            label = { Text("B", fontWeight = FontWeight.Bold) },
            shape = NexoShapes.Control,
            modifier = Modifier.testTag("text_style_bold"),
        )
        FilterChip(
            selected = style.italic,
            enabled = enabled,
            onClick = { onUpdateOverlay(active.copy(textStyle = style.copy(italic = !style.italic))) },
            label = { Text("I") },
            shape = NexoShapes.Control,
            modifier = Modifier.testTag("text_style_italic"),
        )
        TextAlignKind.entries.forEach { align ->
            FilterChip(
                selected = style.align == align,
                enabled = enabled,
                onClick = { onUpdateOverlay(active.copy(textStyle = style.copy(align = align))) },
                label = { Text(align.name.take(1)) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("text_align_${align.name}"),
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_karaoke_toggle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Switch(
            checked = style.karaokeEnabled,
            enabled = enabled,
            onCheckedChange = { onUpdateOverlay(active.copy(textStyle = style.copy(karaokeEnabled = it))) },
            modifier = Modifier.testTag("text_karaoke_switch"),
        )
    }

    Text(
        text = stringResource(R.string.dubbing_edit_anim_in),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        QUICK_ANIM_IN.forEach { kind ->
            FilterChip(
                selected = (active.animIn?.kind ?: AnimPresetKind.NONE) == kind,
                enabled = enabled,
                onClick = { onUpdateOverlay(active.copy(animIn = AnimSpec(kind, 400L))) },
                label = { Text(kind.displayNameVi, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("text_anim_in_${kind.name}"),
            )
        }
    }

    Text(
        text = stringResource(R.string.dubbing_edit_anim_loop),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        QUICK_ANIM_LOOP.forEach { kind ->
            FilterChip(
                selected = (active.animLoop?.kind ?: AnimPresetKind.NONE) == kind,
                enabled = enabled,
                onClick = { onUpdateOverlay(active.copy(animLoop = AnimSpec(kind, 1_200L))) },
                label = { Text(kind.displayNameVi, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("text_anim_loop_${kind.name}"),
            )
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text(
        text = stringResource(R.string.dubbing_edit_stickers_title),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BuiltInEditCatalog.builtInStickers.forEach { (id, emoji) ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(NexoShapes.Control)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(enabled = enabled) { onAddSticker(emoji) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag("sticker_add_$id"),
            ) {
                Text(text = emoji, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
