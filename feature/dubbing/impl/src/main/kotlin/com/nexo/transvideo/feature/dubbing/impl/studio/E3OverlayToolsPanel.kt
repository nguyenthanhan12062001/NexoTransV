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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.common.EditOps
import com.nexo.transvideo.core.media.edit.AudioFxUtil
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.FilterPreset
import com.nexo.transvideo.core.model.FloatKeyframe
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.TransitionKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.studio.panels.TextStyleTemplatesSection
import java.util.Locale
import kotlin.math.abs

private val TEXT_SWATCH_COLORS = listOf(
    "white" to 0xFFFFFFFF.toInt(),
    "yellow" to 0xFFFFE066.toInt(),
    "cyan" to 0xFF5CE1E6.toInt(),
    "black" to 0xFF141418.toInt(),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TextOverlayPanelContent(
    overlays: List<OverlayItem>,
    selectedOverlayId: String?,
    totalDurationMs: Long,
    enabled: Boolean,
    onSelectOverlay: (String?) -> Unit,
    onAddTextOverlay: () -> Unit,
    onUpdateOverlay: (OverlayItem) -> Unit,
    onDeleteOverlay: (String) -> Unit,
    onAddSticker: (String) -> Unit = {},
    playheadMs: Long = 0L,
    onToggleKeyframeAtPlayhead: (OverlayItem) -> Unit = {},
) {
    val active = overlays.firstOrNull { it.id == selectedOverlayId } ?: overlays.firstOrNull()
    val maxDurMs = totalDurationMs.coerceAtLeast(1_000L)

    NexoPrimaryFillButton(
        onClick = onAddTextOverlay,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("clip_tool_text_add"),
    ) {
        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
        Text(stringResource(R.string.dubbing_edit_text_add), maxLines = 1)
    }

    if (overlays.isEmpty()) {
        Text(
            text = stringResource(R.string.dubbing_edit_text_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        overlays.forEach { item ->
            val label = item.text.trim().ifBlank { "#" }.take(12)
            FilterChip(
                selected = item.id == active?.id,
                enabled = enabled,
                onClick = { onSelectOverlay(item.id) },
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("clip_tool_text_chip_${item.id}"),
            )
        }
    }

    if (active != null) {
        OutlinedTextField(
            value = active.text,
            onValueChange = { text -> onUpdateOverlay(active.copy(text = text)) },
            enabled = enabled,
            singleLine = true,
            placeholder = { Text(stringResource(R.string.dubbing_edit_text_hint)) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("clip_tool_text_input"),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TEXT_SWATCH_COLORS.forEach { (key, argb) ->
                val selected = active.colorArgb == argb
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            shape = CircleShape,
                        )
                        .clickable(enabled = enabled) {
                            onUpdateOverlay(active.copy(colorArgb = argb))
                        }
                        .testTag("clip_tool_text_color_$key"),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            IconButton(
                onClick = { onDeleteOverlay(active.id) },
                enabled = enabled,
                modifier = Modifier.testTag("clip_tool_text_delete"),
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(R.string.dubbing_edit_text_delete),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }

        val currentSpanSec = ((active.endMs - active.startMs).coerceIn(500L, maxDurMs)) / 1000f
        Text(
            text = String.format(Locale.US, stringResource(R.string.dubbing_edit_text_duration), currentSpanSec),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = currentSpanSec,
            onValueChange = { sec ->
                val nextEnd = (active.startMs + (sec * 1000f).toLong()).coerceAtMost(maxDurMs)
                onUpdateOverlay(active.copy(endMs = maxOf(active.startMs + 500L, nextEnd)))
            },
            valueRange = 0.5f..(maxDurMs / 1000f).coerceAtLeast(1f),
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("clip_tool_text_duration_slider"),
        )

        val relPlayheadMs = (playheadMs - active.startMs).coerceAtLeast(0L)
        val hasKfAtPlayhead = active.keyframesScale.any { kotlin.math.abs(it.tMs - relPlayheadMs) <= 50L }
        NexoTonalButton(
            onClick = { onToggleKeyframeAtPlayhead(active) },
            enabled = enabled,
            shape = NexoShapes.Control,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("text_toggle_keyframe_button"),
        ) {
            Text(
                text = stringResource(
                    if (hasKfAtPlayhead) R.string.dubbing_edit_kf_remove else R.string.dubbing_edit_kf_add,
                    active.keyframesScale.size,
                ),
                maxLines = 1,
            )
        }

        TextStyleTemplatesSection(
            active = active,
            enabled = enabled,
            onUpdateOverlay = onUpdateOverlay,
            onAddSticker = onAddSticker,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MusicPanelContent(
    musicTracks: List<AudioOverlayTrack>,
    selectedTrackId: String?,
    enabled: Boolean,
    onSelectTrack: (String?) -> Unit,
    onAddMusicClick: () -> Unit,
    onUpdateTrack: (AudioOverlayTrack) -> Unit,
    onDeleteTrack: (String) -> Unit,
    isDetectingBeats: Boolean = false,
    onDetectBeats: (String) -> Unit = {},
    playheadMs: Long = 0L,
    onToggleAnchor: (String) -> Unit = {},
    onSplitTrackAtPlayhead: (String) -> Unit = {},
    onMoveTrack: (String, Long) -> Unit = { _, _ -> },
    onTrimTrackEnd: (String, Long) -> Unit = { _, _ -> },
    totalDurationMs: Long = 60_000L,
) {
    val active = musicTracks.firstOrNull { it.id == selectedTrackId } ?: musicTracks.firstOrNull()

    NexoTonalButton(
        onClick = onAddMusicClick,
        enabled = enabled,
        shape = NexoShapes.Control,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("clip_tool_music_add"),
    ) {
        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
        Text(stringResource(R.string.dubbing_edit_music_add), maxLines = 1)
    }

    if (musicTracks.isEmpty()) {
        Text(
            text = stringResource(R.string.dubbing_edit_music_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        musicTracks.forEachIndexed { index, track ->
            val selected = track.id == active?.id
            Surface(
                onClick = { onSelectTrack(track.id) },
                shape = NexoShapes.Control,
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clip_tool_music_item_${track.id}"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = track.displayName.ifBlank {
                            stringResource(R.string.dubbing_edit_music_default, index + 1)
                        },
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { onDeleteTrack(track.id) },
                        enabled = enabled,
                        modifier = Modifier.testTag("clip_tool_music_delete"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = stringResource(R.string.dubbing_edit_music_delete),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }

    if (active != null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.dubbing_edit_music_volume),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "${(active.volume.coerceIn(0f, 1.5f) * 100f).toInt()}%",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = active.volume.coerceIn(0f, 1.5f),
            onValueChange = { v -> onUpdateTrack(active.copy(volume = v)) },
            valueRange = 0f..1.5f,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("clip_tool_music_volume_slider"),
        )

        val fadeInSec = (active.fadeInMs.coerceIn(0L, 5_000L)) / 1000f
        Text(
            text = String.format(Locale.US, stringResource(R.string.dubbing_edit_music_fade_in), fadeInSec),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = fadeInSec,
            onValueChange = { sec ->
                onUpdateTrack(active.copy(fadeInMs = (sec * 1000f).toLong().coerceIn(0L, 5_000L)))
            },
            valueRange = 0f..5f,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("music_fade_in_slider"),
        )

        val fadeOutSec = (active.fadeOutMs.coerceIn(0L, 5_000L)) / 1000f
        Text(
            text = String.format(Locale.US, stringResource(R.string.dubbing_edit_music_fade_out), fadeOutSec),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = fadeOutSec,
            onValueChange = { sec ->
                onUpdateTrack(active.copy(fadeOutMs = (sec * 1000f).toLong().coerceIn(0L, 5_000L)))
            },
            valueRange = 0f..5f,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("music_fade_out_slider"),
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = active.anchor != null,
                enabled = enabled,
                onClick = { onToggleAnchor(active.id) },
                label = {
                    Text(
                        text = stringResource(
                            if (active.anchor != null) {
                                R.string.dubbing_edit_music_anchor_on
                            } else {
                                R.string.dubbing_edit_music_anchor_off
                            }
                        ),
                        maxLines = 1,
                    )
                },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("music_anchor_toggle_button"),
            )
            FilterChip(
                selected = active.muted,
                enabled = enabled,
                onClick = { onUpdateTrack(active.copy(muted = !active.muted)) },
                label = {
                    Text(
                        text = stringResource(
                            if (active.muted) R.string.dubbing_edit_music_unmute else R.string.dubbing_edit_music_mute
                        ),
                        maxLines = 1,
                    )
                },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("music_mute_toggle_button"),
            )
        }

        val relMusicMs = (playheadMs - active.startMs).coerceAtLeast(0L)
        val hasVolKf = active.keyframesVolume.any { abs(it.tMs - relMusicMs) <= 50L }
        NexoTonalButton(
            onClick = {
                val nextKfs = if (hasVolKf) {
                    EditOps.deleteFloatKeyframe(active.keyframesVolume, relMusicMs, toleranceMs = 50L)
                } else {
                    EditOps.addOrUpdateFloatKeyframe(
                        active.keyframesVolume,
                        FloatKeyframe(tMs = relMusicMs, value = active.volume.coerceIn(0f, 1.5f)),
                        toleranceMs = 50L,
                    )
                }
                onUpdateTrack(active.copy(keyframesVolume = nextKfs))
            },
            enabled = enabled,
            shape = NexoShapes.Control,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("music_volume_keyframe_button"),
        ) {
            Text(
                text = stringResource(
                    if (hasVolKf) R.string.dubbing_edit_clip_kf_remove else R.string.dubbing_edit_clip_kf_add,
                    active.keyframesVolume.size,
                ),
                maxLines = 1,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AudioFxUtil.PRESETS.forEach { (presetId, label) ->
                FilterChip(
                    selected = active.audioEffect.equals(presetId, ignoreCase = true),
                    enabled = enabled,
                    onClick = { onUpdateTrack(active.copy(audioEffect = presetId)) },
                    label = { Text(label, maxLines = 1) },
                    shape = NexoShapes.Control,
                    modifier = Modifier.testTag("music_fx_$presetId"),
                )
            }
        }

        val maxStartSec = (totalDurationMs / 1000f).coerceAtLeast(5f)
        Text(
            text = String.format(Locale.US, "Vị trí bắt đầu: %.2fs", active.startMs / 1000f),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = (active.startMs / 1000f).coerceIn(0f, maxStartSec),
            onValueChange = { sec -> onMoveTrack(active.id, (sec * 1000f).toLong()) },
            valueRange = 0f..maxStartSec,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("music_start_slider"),
        )

        if (active.durationMs > 0L) {
            val maxDurSec = ((if (active.sourceDurationMs > 0L) active.sourceDurationMs - active.trimOffsetMs else totalDurationMs) / 1000f)
                .coerceAtLeast(1f)
            Text(
                text = String.format(Locale.US, "Thời lượng: %.2fs", active.durationMs / 1000f),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = (active.durationMs / 1000f).coerceIn(0.2f, maxDurSec),
                onValueChange = { sec -> onTrimTrackEnd(active.id, (sec * 1000f).toLong()) },
                valueRange = 0.2f..maxDurSec,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag("music_duration_slider"),
            )
        }

        NexoTonalButton(
            onClick = { onSplitTrackAtPlayhead(active.id) },
            enabled = enabled && active.durationMs > 250L &&
                playheadMs > active.startMs + 100L &&
                playheadMs < active.startMs + active.durationMs - 100L,
            shape = NexoShapes.Control,
            modifier = Modifier.fillMaxWidth().testTag("music_split_at_playhead_btn"),
        ) {
            Text(stringResource(R.string.dubbing_edit_music_split_btn), maxLines = 1)
        }

        NexoTonalButton(
            onClick = { onDetectBeats(active.id) },
            enabled = enabled && !isDetectingBeats,
            shape = NexoShapes.Control,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("music_detect_beats_button"),
        ) {
            Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(
                text = stringResource(
                    if (isDetectingBeats) {
                        R.string.dubbing_edit_music_detecting_beats
                    } else {
                        R.string.dubbing_edit_music_detect_beats
                    }
                ),
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilterPanelContent(
    clip: VideoClip,
    enabled: Boolean,
    onPreviewFilter: (ClipFilter) -> Unit,
    onSetFilter: (ClipFilter) -> Unit,
    onCommit: () -> Unit,
) {
    val presets = listOf(
        FilterPreset.NONE to stringResource(R.string.dubbing_edit_filter_none),
        FilterPreset.WARM to stringResource(R.string.dubbing_edit_filter_warm),
        FilterPreset.COOL to stringResource(R.string.dubbing_edit_filter_cool),
        FilterPreset.BW to stringResource(R.string.dubbing_edit_filter_bw),
        FilterPreset.VIVID to stringResource(R.string.dubbing_edit_filter_vivid),
        FilterPreset.CINEMA to stringResource(R.string.dubbing_edit_filter_cinema),
        FilterPreset.VINTAGE to stringResource(R.string.dubbing_edit_filter_vintage),
        FilterPreset.TEAL_ORANGE to "Teal & Orange",
        FilterPreset.FILM_FADE to "Film Fade",
        FilterPreset.NOIR to "Noir",
        FilterPreset.PASTEL to "Pastel",
        FilterPreset.GOLDEN_HOUR to "Golden Hour",
        FilterPreset.CYBERPUNK to "Cyberpunk",
        FilterPreset.FOREST to "Forest",
        FilterPreset.SUNSET to "Sunset",
        FilterPreset.MONO_SOFT to "Mono Soft",
        FilterPreset.CRISP_HD to "Crisp HD",
    )

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        presets.forEach { (preset, label) ->
            FilterChip(
                selected = clip.filter.preset == preset,
                enabled = enabled,
                onClick = { onSetFilter(clip.filter.copy(preset = preset)) },
                label = { Text(label, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("clip_tool_filter_preset_${preset.name}"),
            )
        }
    }

    if (clip.filter.preset != FilterPreset.NONE) {
        FilterSliderRow(
            label = stringResource(R.string.dubbing_edit_filter_intensity),
            valueText = "${(clip.filter.intensity.coerceIn(0f, 1f) * 100f).toInt()}%",
            value = clip.filter.intensity.coerceIn(0f, 1f),
            range = 0f..1f,
            enabled = enabled,
            testTag = "clip_tool_filter_intensity",
            onValueChange = { v -> onPreviewFilter(clip.filter.copy(intensity = v)) },
            onValueChangeFinished = onCommit,
        )
    }

    FilterSliderRow(
        label = stringResource(R.string.dubbing_edit_filter_brightness),
        valueText = String.format(Locale.US, "%+.2f", clip.filter.brightness),
        value = clip.filter.brightness.coerceIn(-0.5f, 0.5f),
        range = -0.5f..0.5f,
        enabled = enabled,
        testTag = "clip_tool_filter_brightness",
        onValueChange = { b -> onPreviewFilter(clip.filter.copy(brightness = b)) },
        onValueChangeFinished = onCommit,
    )
    FilterSliderRow(
        label = stringResource(R.string.dubbing_edit_filter_contrast),
        valueText = String.format(Locale.US, "%.2fx", clip.filter.contrast),
        value = clip.filter.contrast.coerceIn(0.5f, 1.5f),
        range = 0.5f..1.5f,
        enabled = enabled,
        testTag = "clip_tool_filter_contrast",
        onValueChange = { c -> onPreviewFilter(clip.filter.copy(contrast = c)) },
        onValueChangeFinished = onCommit,
    )
    FilterSliderRow(
        label = stringResource(R.string.dubbing_edit_filter_saturation),
        valueText = String.format(Locale.US, "%.2fx", clip.filter.saturation),
        value = clip.filter.saturation.coerceIn(0f, 2f),
        range = 0f..2f,
        enabled = enabled,
        testTag = "clip_tool_filter_saturation",
        onValueChange = { s -> onPreviewFilter(clip.filter.copy(saturation = s)) },
        onValueChangeFinished = onCommit,
    )

    if (!clip.filter.isIdentity()) {
        TextButton(
            onClick = { onSetFilter(ClipFilter()) },
            enabled = enabled,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("clip_tool_filter_reset"),
        ) {
            Text(stringResource(R.string.dubbing_edit_filter_reset))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransitionPanelContent(
    clip: VideoClip,
    enabled: Boolean,
    onSetTransition: (ClipTransition) -> Unit,
    onApplyToAll: (ClipTransition) -> Unit = {},
) {
    val options = listOf(
        TransitionKind.NONE to stringResource(R.string.dubbing_edit_transition_none),
        TransitionKind.CROSSFADE to stringResource(R.string.dubbing_edit_transition_crossfade),
        TransitionKind.DIP_BLACK to "Dip Black",
        TransitionKind.DIP_WHITE to "Dip White",
        TransitionKind.SLIDE_LEFT to stringResource(R.string.dubbing_edit_transition_slide),
        TransitionKind.SLIDE_RIGHT to "Slide Right",
        TransitionKind.SLIDE_UP to "Slide Up",
        TransitionKind.SLIDE_DOWN to "Slide Down",
        TransitionKind.WIPE_LEFT to stringResource(R.string.dubbing_edit_transition_wipe),
        TransitionKind.WIPE_RIGHT to "Wipe Right",
        TransitionKind.CIRCLE_REVEAL to "Circle",
        TransitionKind.HEART_REVEAL to "Heart",
        TransitionKind.ZOOM_IN to "Zoom In",
        TransitionKind.ZOOM_OUT to "Zoom Out",
        TransitionKind.SPIN to "Spin",
        TransitionKind.WHIP_PAN to "Whip Pan",
        TransitionKind.BLUR_DISSOLVE to "Blur",
        TransitionKind.GLITCH_FLASH to "Glitch",
        TransitionKind.LIGHT_FLASH to "Flash",
        TransitionKind.SPLIT_OPEN to "Split Open",
        TransitionKind.PUSH_LEFT to "Push Left",
    )

    if (clip.transitionIn.kind != TransitionKind.NONE) {
        val durSec = (clip.transitionIn.durationMs.coerceIn(100L, 2_000L)) / 1000f
        Text(
            text = String.format(Locale.US, stringResource(R.string.dubbing_edit_transition_duration), durSec),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = durSec,
            onValueChange = { s ->
                onSetTransition(clip.transitionIn.copy(durationMs = (s * 1000f).toLong()))
            },
            valueRange = 0.1f..2.0f,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("clip_tool_transition_duration"),
        )
        NexoTonalButton(
            onClick = { onApplyToAll(clip.transitionIn) },
            enabled = enabled,
            shape = NexoShapes.Control,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("clip_tool_transition_apply_all"),
        ) {
            Text(stringResource(R.string.dubbing_edit_transition_apply_all), maxLines = 1)
        }
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (kind, label) ->
            FilterChip(
                selected = clip.transitionIn.kind == kind,
                enabled = enabled,
                onClick = { onSetTransition(clip.transitionIn.copy(kind = kind)) },
                label = { Text(label, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("clip_tool_transition_${kind.name}"),
            )
        }
    }
}

@Composable
private fun FilterSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    testTag: String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = range,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
    )
}
