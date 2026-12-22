package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.OverlayKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.studio.panels.ColorGradingPanelContent
import com.nexo.transvideo.feature.dubbing.impl.studio.panels.LayerBlendModeSection
import com.nexo.transvideo.feature.dubbing.impl.studio.panels.LayerMaskAndChromaSections
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val BentoViolet = Color(0xFF7C5CFF)
private val BentoTeal = Color(0xFF2DD4BF)
private val BentoAmber = Color(0xFFF59E0B)
private val PIP_SPEED_PRESETS = listOf(0.5f, 1.0f, 1.5f, 2.0f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OverlayToolsPanel(
    overlays: List<OverlayItem>,
    selectedOverlayId: String?,
    totalDurationMs: Long,
    playheadMs: Long,
    enabled: Boolean,
    onSelectOverlay: (String?) -> Unit,
    onAddMediaOverlayClick: () -> Unit,
    onAddAdjustmentOverlay: () -> Unit,
    onAddTextOverlay: () -> Unit,
    onAddSticker: (String) -> Unit,
    onUpdateOverlay: (OverlayItem) -> Unit,
    onDeleteOverlay: (String) -> Unit,
    onSplitOverlayAtPlayhead: (String) -> Unit,
    onBringOverlayForward: (String) -> Unit,
    onSendOverlayBackward: (String) -> Unit,
    onPromoteOverlayToMainTrack: (String) -> Unit,
    onToggleKeyframeAtPlayhead: (OverlayItem) -> Unit,
    onImportLutClick: () -> Unit,
    onAutoAlignOverlayToMain: (String) -> Unit = {},
) {
    val isDark = NexoTheme.colors.isDark
    val cardBg = if (isDark) Color(0xFF161B26) else Color(0xFFFFFFFF)
    val elevatedBg = if (isDark) Color(0xFF1D2433) else Color(0xFFEDF1F7)
    val hairlineBorder = if (isDark) Color(0xFF283145) else Color(0xFFD5DCE8)
    val ordered = overlays.sortedByDescending { it.zIndex }
    val active = ordered.firstOrNull { it.id == selectedOverlayId } ?: ordered.firstOrNull()

    if (overlays.isEmpty()) {
        OverlayBentoEmptyCard(
            cardBg = cardBg,
            hairlineBorder = hairlineBorder,
            enabled = enabled,
            onAddMediaOverlayClick = onAddMediaOverlayClick,
            onAddAdjustmentOverlay = onAddAdjustmentOverlay,
            onAddTextOverlay = onAddTextOverlay,
        )
        return
    }

    // Two-column Bento quick-add grid
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OverlayBentoActionTile(
            title = stringResource(R.string.overlay_add_media),
            icon = Icons.Default.AddPhotoAlternate,
            gradientColors = listOf(BentoViolet, BentoTeal),
            cardBg = cardBg,
            hairlineBorder = hairlineBorder,
            enabled = enabled,
            onClick = onAddMediaOverlayClick,
            modifier = Modifier
                .weight(1f)
                .testTag("overlay_add_media_btn"),
        )
        OverlayBentoActionTile(
            title = stringResource(R.string.overlay_add_adjustment),
            icon = Icons.Default.Palette,
            gradientColors = listOf(BentoAmber, BentoViolet),
            cardBg = cardBg,
            hairlineBorder = hairlineBorder,
            enabled = enabled,
            onClick = onAddAdjustmentOverlay,
            modifier = Modifier
                .weight(1f)
                .testTag("overlay_add_adjustment_btn"),
        )
    }

    // Active overlay layer chips
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ordered.forEach { item ->
            val kindLabel = overlayKindLabel(item.kind)
            val title = item.text.trim().ifBlank { kindLabel }.take(12)
            FilterChip(
                selected = item.id == active?.id,
                enabled = enabled,
                onClick = { onSelectOverlay(item.id) },
                label = {
                    Text(
                        text = "L${item.zIndex + 1} · $title",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("overlay_item_chip_${item.id}"),
            )
        }
    }

    if (active == null) return

    // Hero Inspector Header Card
    val canSplit = playheadMs >= active.startMs + 200L && playheadMs <= active.endMs - 200L
    val relMs = (playheadMs - active.startMs).coerceAtLeast(0L)
    val hasKf = active.keyframesScale.any { abs(it.tMs - relMs) <= 50L }
    val minZ = overlays.minOfOrNull { it.zIndex } ?: active.zIndex
    val maxZ = overlays.maxOfOrNull { it.zIndex } ?: active.zIndex

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    colors = if (isDark) {
                        listOf(Color(0xFF1D2433), Color(0xFF161B26))
                    } else {
                        listOf(Color(0xFFEDF1F7), Color(0xFFFFFFFF))
                    },
                ),
            )
            .border(1.dp, hairlineBorder, RoundedCornerShape(20.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Brush.linearGradient(listOf(BentoViolet, BentoTeal))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Layers,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column {
                    Text(
                        text = active.text.ifBlank { overlayKindLabel(active.kind) },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "%s%s • %.1fs",
                            if (active.anchor != null) "⚓ " else "",
                            stringResource(R.string.overlay_layer_label, active.zIndex + 1),
                            ((active.endMs - active.startMs).coerceAtLeast(0L)) / 1000f,
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = BentoTeal,
                    )
                }
            }
            IconButton(
                onClick = { onDeleteOverlay(active.id) },
                enabled = enabled,
                modifier = Modifier.testTag("overlay_delete_btn"),
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(R.string.dubbing_preview_overlay_delete),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }

        // Action pills: Layer Up/Down, Promote, Split, Keyframe
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = false,
                enabled = enabled && active.zIndex < maxZ,
                onClick = { onBringOverlayForward(active.id) },
                leadingIcon = { Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = { Text(stringResource(R.string.overlay_layer_up), maxLines = 1) },
                modifier = Modifier.testTag("overlay_layer_up_btn"),
            )
            FilterChip(
                selected = false,
                enabled = enabled && active.zIndex > minZ,
                onClick = { onSendOverlayBackward(active.id) },
                leadingIcon = { Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = { Text(stringResource(R.string.overlay_layer_down), maxLines = 1) },
                modifier = Modifier.testTag("overlay_layer_down_btn"),
            )
            if (active.kind == OverlayKind.BITMAP || active.kind == OverlayKind.PIP_VIDEO) {
                FilterChip(
                    selected = active.anchor != null,
                    enabled = enabled,
                    onClick = { onAutoAlignOverlayToMain(active.id) },
                    leadingIcon = { Icon(Icons.Default.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    label = { Text(stringResource(R.string.overlay_auto_align), maxLines = 1) },
                    modifier = Modifier.testTag("overlay_auto_align_btn"),
                )
                FilterChip(
                    selected = false,
                    enabled = enabled,
                    onClick = { onPromoteOverlayToMainTrack(active.id) },
                    leadingIcon = { Icon(Icons.Default.CallMade, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    label = { Text(stringResource(R.string.overlay_to_main_track), maxLines = 1) },
                    modifier = Modifier.testTag("overlay_to_main_track_btn"),
                )
            }
            FilterChip(
                selected = false,
                enabled = enabled && canSplit,
                onClick = { onSplitOverlayAtPlayhead(active.id) },
                leadingIcon = { Icon(Icons.Default.ContentCut, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = { Text(stringResource(R.string.overlay_split), maxLines = 1) },
                modifier = Modifier.testTag("overlay_split_btn"),
            )
            if (active.kind != OverlayKind.ADJUSTMENT) {
                FilterChip(
                    selected = hasKf,
                    enabled = enabled,
                    onClick = { onToggleKeyframeAtPlayhead(active) },
                    leadingIcon = { Icon(Icons.Default.Diamond, contentDescription = null, modifier = Modifier.size(14.dp)) },
                    label = { Text("${active.keyframesScale.size}", fontFamily = FontFamily.Monospace, maxLines = 1) },
                    modifier = Modifier.testTag("overlay_keyframe_btn"),
                )
            }
        }
    }

    when (active.kind) {
        OverlayKind.TEXT, OverlayKind.STICKER, OverlayKind.SUBTITLE -> {
            TextOverlayPanelContent(
                overlays = overlays,
                selectedOverlayId = active.id,
                totalDurationMs = totalDurationMs,
                enabled = enabled,
                onSelectOverlay = onSelectOverlay,
                onAddTextOverlay = onAddTextOverlay,
                onUpdateOverlay = onUpdateOverlay,
                onDeleteOverlay = onDeleteOverlay,
                onAddSticker = onAddSticker,
                playheadMs = playheadMs,
                onToggleKeyframeAtPlayhead = onToggleKeyframeAtPlayhead,
            )
        }
        OverlayKind.PIP_VIDEO -> {
            PipVideoControlsSection(
                overlay = active,
                elevatedBg = elevatedBg,
                hairlineBorder = hairlineBorder,
                enabled = enabled,
                onUpdateOverlay = onUpdateOverlay,
            )
            OpacityAndBlendOverlaySection(
                overlay = active,
                enabled = enabled,
                onUpdateOverlay = onUpdateOverlay,
            )
            HorizontalDivider(color = hairlineBorder)
            Text(
                text = stringResource(R.string.overlay_section_color),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = BentoTeal,
            )
            ColorGradingPanelContent(
                adjustments = active.adjustments,
                enabled = enabled,
                onSetAdjustments = { onUpdateOverlay(active.copy(adjustments = it)) },
                onImportLutClick = onImportLutClick,
            )
            HorizontalDivider(color = hairlineBorder)
            LayerMaskAndChromaSections(
                mask = active.mask,
                chromaKey = active.chromaKey,
                enabled = enabled,
                onUpdateMask = { onUpdateOverlay(active.copy(mask = it)) },
                onUpdateChromaKey = { onUpdateOverlay(active.copy(chromaKey = it)) },
            )
        }
        OverlayKind.BITMAP -> {
            OpacityAndBlendOverlaySection(
                overlay = active,
                enabled = enabled,
                onUpdateOverlay = onUpdateOverlay,
            )
            HorizontalDivider(color = hairlineBorder)
            LayerMaskAndChromaSections(
                mask = active.mask,
                chromaKey = active.chromaKey,
                enabled = enabled,
                onUpdateMask = { onUpdateOverlay(active.copy(mask = it)) },
                onUpdateChromaKey = { onUpdateOverlay(active.copy(chromaKey = it)) },
            )
        }
        OverlayKind.ADJUSTMENT -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.overlay_opacity_pct, (active.opacity.coerceIn(0f, 1f) * 100f).roundToInt()),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Slider(
                value = active.opacity.coerceIn(0f, 1f),
                onValueChange = { onUpdateOverlay(active.copy(opacity = it)) },
                valueRange = 0f..1f,
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("overlay_opacity_slider"),
            )
            HorizontalDivider(color = hairlineBorder)
            ColorGradingPanelContent(
                adjustments = active.adjustments,
                enabled = enabled,
                onSetAdjustments = { onUpdateOverlay(active.copy(adjustments = it)) },
                onImportLutClick = onImportLutClick,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PipVideoControlsSection(
    overlay: OverlayItem,
    elevatedBg: Color,
    hairlineBorder: Color,
    enabled: Boolean,
    onUpdateOverlay: (OverlayItem) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(elevatedBg)
            .border(1.dp, hairlineBorder, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = String.format(Locale.US, stringResource(R.string.overlay_speed_label), overlay.speed),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                color = BentoViolet,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = if (overlay.muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = stringResource(if (overlay.muted) R.string.overlay_unmute else R.string.overlay_mute),
                    tint = if (overlay.muted) MaterialTheme.colorScheme.error else BentoTeal,
                    modifier = Modifier.size(16.dp),
                )
                Switch(
                    checked = !overlay.muted,
                    enabled = enabled,
                    onCheckedChange = { unmuted -> onUpdateOverlay(overlay.copy(muted = !unmuted)) },
                    modifier = Modifier.testTag("overlay_mute_switch"),
                )
            }
        }
        Slider(
            value = overlay.speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED),
            onValueChange = { onUpdateOverlay(overlay.copy(speed = it)) },
            valueRange = VideoClip.MIN_SPEED..VideoClip.MAX_SPEED,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("overlay_speed_slider"),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PIP_SPEED_PRESETS.forEach { preset ->
                val label = formatSpeedBadge(preset)
                FilterChip(
                    selected = abs(overlay.speed - preset) < 0.03f,
                    enabled = enabled,
                    onClick = { onUpdateOverlay(overlay.copy(speed = preset)) },
                    label = { Text(label, fontFamily = FontFamily.Monospace, maxLines = 1) },
                    modifier = Modifier.testTag("overlay_speed_chip_$label"),
                )
            }
        }
        if (!overlay.muted) {
            Text(
                text = stringResource(R.string.overlay_volume_label, (overlay.volume.coerceIn(0f, 2f) * 100f).roundToInt()),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = overlay.volume.coerceIn(0f, 2f),
                onValueChange = { onUpdateOverlay(overlay.copy(volume = it)) },
                valueRange = 0f..2f,
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("overlay_volume_slider"),
            )
        }
    }
}

@Composable
private fun OpacityAndBlendOverlaySection(
    overlay: OverlayItem,
    enabled: Boolean,
    onUpdateOverlay: (OverlayItem) -> Unit,
) {
    Text(
        text = stringResource(R.string.overlay_opacity_pct, (overlay.opacity.coerceIn(0f, 1f) * 100f).roundToInt()),
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Slider(
        value = overlay.opacity.coerceIn(0f, 1f),
        onValueChange = { onUpdateOverlay(overlay.copy(opacity = it)) },
        valueRange = 0f..1f,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("overlay_opacity_slider"),
    )
    LayerBlendModeSection(
        blendMode = overlay.blendMode,
        enabled = enabled,
        onSelectBlendMode = { onUpdateOverlay(overlay.copy(blendMode = it)) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverlayBentoEmptyCard(
    cardBg: Color,
    hairlineBorder: Color,
    enabled: Boolean,
    onAddMediaOverlayClick: () -> Unit,
    onAddAdjustmentOverlay: () -> Unit,
    onAddTextOverlay: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(cardBg)
            .border(1.dp, hairlineBorder, RoundedCornerShape(24.dp))
            .padding(20.dp)
            .testTag("overlay_empty_state_card"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, Brush.linearGradient(listOf(BentoViolet.copy(alpha = 0.45f), BentoTeal.copy(alpha = 0.45f))), CircleShape),
            )
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Brush.linearGradient(listOf(BentoViolet, BentoTeal))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Layers,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
        Text(
            text = stringResource(R.string.overlay_empty_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.overlay_empty_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(
            onClick = onAddMediaOverlayClick,
            enabled = enabled,
            colors = ButtonDefaults.buttonColors(containerColor = BentoViolet, contentColor = Color.White),
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("overlay_empty_add_media_btn"),
        ) {
            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.overlay_add_media), fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = false,
                enabled = enabled,
                onClick = onAddAdjustmentOverlay,
                leadingIcon = { Icon(Icons.Default.Palette, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = { Text(stringResource(R.string.overlay_add_adjustment), maxLines = 1) },
                modifier = Modifier.testTag("overlay_empty_add_adjustment_btn"),
            )
            FilterChip(
                selected = false,
                enabled = enabled,
                onClick = onAddTextOverlay,
                label = { Text(stringResource(R.string.overlay_kind_text), maxLines = 1) },
                modifier = Modifier.testTag("overlay_empty_add_text_btn"),
            )
        }
    }
}

@Composable
private fun OverlayBentoActionTile(
    title: String,
    icon: ImageVector,
    gradientColors: List<Color>,
    cardBg: Color,
    hairlineBorder: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(16.dp))
            .background(cardBg)
            .border(1.dp, hairlineBorder, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Brush.linearGradient(gradientColors)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun overlayKindLabel(kind: OverlayKind): String = when (kind) {
    OverlayKind.BITMAP -> stringResource(R.string.overlay_kind_image)
    OverlayKind.PIP_VIDEO -> stringResource(R.string.overlay_kind_pip)
    OverlayKind.ADJUSTMENT -> stringResource(R.string.overlay_kind_adjustment)
    OverlayKind.TEXT -> stringResource(R.string.overlay_kind_text)
    OverlayKind.STICKER -> stringResource(R.string.overlay_kind_sticker)
    OverlayKind.SUBTITLE -> stringResource(R.string.overlay_kind_text)
}
