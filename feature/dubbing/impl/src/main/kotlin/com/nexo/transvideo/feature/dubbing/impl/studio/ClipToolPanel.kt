package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.BlendModeKind
import com.nexo.transvideo.core.model.CanvasAspect
import com.nexo.transvideo.core.model.CanvasFit
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.ChromaKeySpec
import com.nexo.transvideo.core.model.ClipFilter
import com.nexo.transvideo.core.model.ClipTransition
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.EasingKind
import com.nexo.transvideo.core.model.EffectInstance
import com.nexo.transvideo.core.model.LayerMask
import com.nexo.transvideo.core.model.NormalizedRect
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.SpeedCurve
import com.nexo.transvideo.core.model.TimelineMarker
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.ClipTool
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.studio.panels.ColorGradingPanelContent
import com.nexo.transvideo.feature.dubbing.impl.studio.panels.EffectsAndMarkersPanelContent
import com.nexo.transvideo.feature.dubbing.impl.studio.panels.LayerBlendMaskPanelContent
import com.nexo.transvideo.feature.dubbing.impl.studio.panels.SpeedCurveExtrasSection
import java.util.Locale
import kotlin.math.abs

private const val CANVAS_BG_BLACK = 0xFF000000.toInt()
private const val CANVAS_BG_WHITE = 0xFFFFFFFF.toInt()
private const val CANVAS_BG_GRAY = 0xFF5A5D66.toInt()

private val SPEED_PRESETS = listOf(0.5f, 1.0f, 1.5f, 2.0f)

@Composable
internal fun ClipToolPanel(
    tool: ClipTool,
    selectedClip: VideoClip?,
    sourceAspect: Float,
    canvas: CanvasSpec,
    enabled: Boolean,
    onClose: () -> Unit,
    onPreviewSpeed: (clipId: String, speed: Float) -> Unit,
    onSetSpeed: (clipId: String, speed: Float) -> Unit,
    onPreviewVolume: (clipId: String, volume: Float) -> Unit,
    onPreviewFades: (clipId: String, fadeInMs: Long, fadeOutMs: Long) -> Unit,
    onSetCrop: (clipId: String, crop: NormalizedRect?) -> Unit,
    onCommitPropertyEdit: () -> Unit,
    onSetCanvas: (CanvasSpec) -> Unit,
    modifier: Modifier = Modifier,
    isBottomSheet: Boolean = false,
    maxDrawerHeight: Dp = 240.dp,
    fallbackClip: VideoClip? = null,
    overlays: List<OverlayItem> = emptyList(),
    selectedOverlayId: String? = null,
    musicTracks: List<AudioOverlayTrack> = emptyList(),
    selectedMusicTrackId: String? = null,
    totalDurationMs: Long = 10_000L,
    onSelectOverlay: (String?) -> Unit = {},
    onAddTextOverlay: () -> Unit = {},
    onUpdateOverlay: (OverlayItem) -> Unit = {},
    onDeleteOverlay: (String) -> Unit = {},
    onSelectMusicTrack: (String?) -> Unit = {},
    onAddMusicClick: () -> Unit = {},
    onUpdateMusicTrack: (AudioOverlayTrack) -> Unit = {},
    onDeleteMusicTrack: (String) -> Unit = {},
    onPreviewFilter: (clipId: String, filter: ClipFilter) -> Unit = { _, _ -> },
    onSetFilter: (clipId: String, filter: ClipFilter) -> Unit = { _, _ -> },
    onSetTransition: (clipId: String, transition: ClipTransition) -> Unit = { _, _ -> },
    onApplyTransitionToAll: (ClipTransition) -> Unit = {},
    onAddSticker: (String) -> Unit = {},
    effects: List<EffectInstance> = emptyList(),
    markers: List<TimelineMarker> = emptyList(),
    mainTrackMagnet: Boolean = true,
    playheadMs: Long = 0L,
    onSetSpeedCurve: (clipId: String, curve: SpeedCurve?) -> Unit = { _, _ -> },
    onSetReversed: (clipId: String, reversed: Boolean) -> Unit = { _, _ -> },
    onSetSmoothSlowMo: (clipId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onSetBlendOpacity: (clipId: String, mode: BlendModeKind, opacity: Float) -> Unit = { _, _, _ -> },
    onSetMask: (clipId: String, mask: LayerMask?) -> Unit = { _, _ -> },
    onSetChromaKey: (clipId: String, ck: ChromaKeySpec?) -> Unit = { _, _ -> },
    onSetColorAdjustments: (clipId: String, adj: ColorAdjustments?) -> Unit = { _, _ -> },
    onImportLutClick: () -> Unit = {},
    onAddEffect: (effectId: String, intensity: Float) -> Unit = { _, _ -> },
    onDeleteEffect: (String) -> Unit = {},
    onAddMarkerAtPlayhead: () -> Unit = {},
    onDeleteMarker: (String) -> Unit = {},
    onToggleMainTrackMagnet: (Boolean) -> Unit = {},
    onSplitAllAtPlayhead: () -> Unit = {},
    onToggleKeyframeAtPlayhead: (OverlayItem) -> Unit = {},
    isDetectingBeats: Boolean = false,
    onDetectBeats: (String) -> Unit = {},
    selectedClipStartMs: Long = 0L,
    onToggleClipVolumeKeyframeAtPlayhead: (String) -> Unit = {},
    onSetFreezeHoldMs: (clipId: String, holdMs: Long) -> Unit = { _, _ -> },
    onToggleMusicAnchor: (String) -> Unit = {},
    onUpdateEffect: (EffectInstance) -> Unit = {},
    onToggleEffectEnabled: (String) -> Unit = {},
    onReplaceEffect: (effectId: String, newEffectTypeId: String) -> Unit = { _, _ -> },
    onToggleEffectKeyframe: (effectId: String, easing: EasingKind) -> Unit = { _, _ -> },
    onSplitMusicTrackAtPlayhead: (String) -> Unit = {},
    onMoveMusicTrack: (String, Long) -> Unit = { _, _ -> },
    onTrimMusicTrackEnd: (String, Long) -> Unit = { _, _ -> },
    onAddMediaOverlayClick: () -> Unit = {},
    onAddAdjustmentOverlay: () -> Unit = {},
    onSplitOverlayAtPlayhead: (String) -> Unit = {},
    onBringOverlayForward: (String) -> Unit = {},
    onSendOverlayBackward: (String) -> Unit = {},
    onPromoteOverlayToMainTrack: (String) -> Unit = {},
    onAutoAlignOverlayToMain: (String) -> Unit = {},
) {
    val titleRes = when (tool) {
        ClipTool.SPEED -> R.string.dubbing_edit_speed
        ClipTool.VOLUME -> R.string.dubbing_edit_volume
        ClipTool.CROP -> R.string.dubbing_edit_crop
        ClipTool.CANVAS -> R.string.dubbing_edit_canvas
        ClipTool.BACKGROUND -> R.string.dubbing_edit_background
        ClipTool.TEXT -> R.string.dubbing_edit_text
        ClipTool.MUSIC -> R.string.dubbing_edit_music
        ClipTool.FILTER -> R.string.dubbing_edit_filter
        ClipTool.TRANSITION -> R.string.dubbing_edit_transition
        ClipTool.EFFECTS -> R.string.dubbing_edit_effects
        ClipTool.LAYER_MASK -> R.string.dubbing_edit_layer_mask
        ClipTool.COLOR_GRADE -> R.string.dubbing_edit_color_grade
        ClipTool.OVERLAY -> R.string.dubbing_edit_overlay
    }

    StudioDockedPanel(
        title = stringResource(titleRes),
        onClose = onClose,
        isBottomSheet = isBottomSheet,
        maxDrawerHeight = maxDrawerHeight,
        modifier = modifier,
    ) {
        when (tool) {
            ClipTool.SPEED -> {
                val clip = selectedClip ?: return@StudioDockedPanel
                SpeedPanelContent(
                    clip = clip,
                    enabled = enabled,
                    onPreviewSpeed = { onPreviewSpeed(clip.id, it) },
                    onSetSpeed = { onSetSpeed(clip.id, it) },
                    onCommit = onCommitPropertyEdit,
                )
                if (clip.freezeFrame) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    FreezeHoldDurationSection(
                        freezeHoldMs = clip.freezeHoldMs,
                        enabled = enabled,
                        onSetHoldMs = { onSetFreezeHoldMs(clip.id, it) },
                    )
                }
                SpeedCurveExtrasSection(
                    clip = clip,
                    enabled = enabled,
                    onSetSpeedCurve = { onSetSpeedCurve(clip.id, it) },
                    onSetReversed = { onSetReversed(clip.id, it) },
                    onSetSmoothSlowMo = { onSetSmoothSlowMo(clip.id, it) },
                )
            }
            ClipTool.VOLUME -> {
                val clip = selectedClip ?: return@StudioDockedPanel
                val relClipMs = (playheadMs - selectedClipStartMs).coerceIn(0L, clip.timelineDurationMs)
                VolumePanelContent(
                    clip = clip,
                    enabled = enabled,
                    playheadInClipMs = relClipMs,
                    onPreviewVolume = { onPreviewVolume(clip.id, it) },
                    onPreviewFades = { fi, fo -> onPreviewFades(clip.id, fi, fo) },
                    onToggleKeyframeAtPlayhead = { onToggleClipVolumeKeyframeAtPlayhead(clip.id) },
                    onCommit = onCommitPropertyEdit,
                )
            }
            ClipTool.CROP -> {
                val clip = selectedClip ?: return@StudioDockedPanel
                CropPanelContent(
                    clip = clip,
                    sourceAspect = sourceAspect,
                    enabled = enabled,
                    onSetCrop = { onSetCrop(clip.id, it) },
                )
            }
            ClipTool.CANVAS -> CanvasPanelContent(
                canvas = canvas,
                enabled = enabled,
                onSetCanvas = onSetCanvas,
            )
            ClipTool.BACKGROUND -> BackgroundPanelContent(
                canvas = canvas,
                enabled = enabled,
                onSetCanvas = onSetCanvas,
            )
            ClipTool.TEXT -> TextOverlayPanelContent(
                overlays = overlays,
                selectedOverlayId = selectedOverlayId,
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
            ClipTool.MUSIC -> MusicPanelContent(
                musicTracks = musicTracks,
                selectedTrackId = selectedMusicTrackId,
                enabled = enabled,
                onSelectTrack = onSelectMusicTrack,
                onAddMusicClick = onAddMusicClick,
                onUpdateTrack = onUpdateMusicTrack,
                onDeleteTrack = onDeleteMusicTrack,
                isDetectingBeats = isDetectingBeats,
                onDetectBeats = onDetectBeats,
                playheadMs = playheadMs,
                onToggleAnchor = onToggleMusicAnchor,
                onSplitTrackAtPlayhead = onSplitMusicTrackAtPlayhead,
                onMoveTrack = onMoveMusicTrack,
                onTrimTrackEnd = onTrimMusicTrackEnd,
                totalDurationMs = totalDurationMs,
            )
            ClipTool.FILTER -> {
                val clip = selectedClip ?: fallbackClip ?: return@StudioDockedPanel
                FilterPanelContent(
                    clip = clip,
                    enabled = enabled,
                    onPreviewFilter = { onPreviewFilter(clip.id, it) },
                    onSetFilter = { onSetFilter(clip.id, it) },
                    onCommit = onCommitPropertyEdit,
                )
            }
            ClipTool.TRANSITION -> {
                val clip = selectedClip ?: return@StudioDockedPanel
                TransitionPanelContent(
                    clip = clip,
                    enabled = enabled,
                    onSetTransition = { onSetTransition(clip.id, it) },
                    onApplyToAll = onApplyTransitionToAll,
                )
            }
            ClipTool.EFFECTS -> EffectsAndMarkersPanelContent(
                effects = effects,
                markers = markers,
                mainTrackMagnet = mainTrackMagnet,
                playheadMs = playheadMs,
                totalDurationMs = totalDurationMs,
                enabled = enabled,
                onAddEffect = onAddEffect,
                onDeleteEffect = onDeleteEffect,
                onAddMarkerAtPlayhead = onAddMarkerAtPlayhead,
                onDeleteMarker = onDeleteMarker,
                onToggleMainTrackMagnet = onToggleMainTrackMagnet,
                onSplitAllAtPlayhead = onSplitAllAtPlayhead,
                onUpdateEffect = onUpdateEffect,
                onToggleEffectEnabled = onToggleEffectEnabled,
                onReplaceEffect = onReplaceEffect,
                onToggleEffectKeyframe = onToggleEffectKeyframe,
            )
            ClipTool.LAYER_MASK -> {
                val clip = selectedClip ?: return@StudioDockedPanel
                val activeOv = overlays.firstOrNull { it.id == selectedOverlayId } ?: overlays.firstOrNull()
                LayerBlendMaskPanelContent(
                    clip = clip,
                    selectedOverlay = activeOv,
                    playheadMs = playheadMs,
                    enabled = enabled,
                    onUpdateBlendOpacity = { mode, op -> onSetBlendOpacity(clip.id, mode, op) },
                    onUpdateMask = { onSetMask(clip.id, it) },
                    onUpdateChromaKey = { onSetChromaKey(clip.id, it) },
                    onToggleKeyframeAtPlayhead = onToggleKeyframeAtPlayhead,
                )
            }
            ClipTool.COLOR_GRADE -> {
                val clip = selectedClip ?: fallbackClip ?: return@StudioDockedPanel
                ColorGradingPanelContent(
                    clip = clip,
                    enabled = enabled,
                    onSetAdjustments = { onSetColorAdjustments(clip.id, it) },
                    onImportLutClick = onImportLutClick,
                )
            }
            ClipTool.OVERLAY -> OverlayToolsPanel(
                overlays = overlays,
                selectedOverlayId = selectedOverlayId,
                totalDurationMs = totalDurationMs,
                playheadMs = playheadMs,
                enabled = enabled,
                onSelectOverlay = onSelectOverlay,
                onAddMediaOverlayClick = onAddMediaOverlayClick,
                onAddAdjustmentOverlay = onAddAdjustmentOverlay,
                onAddTextOverlay = onAddTextOverlay,
                onAddSticker = onAddSticker,
                onUpdateOverlay = onUpdateOverlay,
                onDeleteOverlay = onDeleteOverlay,
                onSplitOverlayAtPlayhead = onSplitOverlayAtPlayhead,
                onBringOverlayForward = onBringOverlayForward,
                onSendOverlayBackward = onSendOverlayBackward,
                onPromoteOverlayToMainTrack = onPromoteOverlayToMainTrack,
                onToggleKeyframeAtPlayhead = onToggleKeyframeAtPlayhead,
                onImportLutClick = onImportLutClick,
                onAutoAlignOverlayToMain = onAutoAlignOverlayToMain,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedPanelContent(
    clip: VideoClip,
    enabled: Boolean,
    onPreviewSpeed: (Float) -> Unit,
    onSetSpeed: (Float) -> Unit,
    onCommit: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_speed),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = formatSpeedBadge(clip.safeSpeed),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("clip_tool_speed_value"),
        )
    }
    Slider(
        value = clip.safeSpeed,
        onValueChange = onPreviewSpeed,
        onValueChangeFinished = onCommit,
        valueRange = VideoClip.MIN_SPEED..VideoClip.MAX_SPEED,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("clip_tool_speed_slider"),
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SPEED_PRESETS.forEach { preset ->
            val label = formatSpeedBadge(preset)
            FilterChip(
                selected = abs(clip.safeSpeed - preset) < 0.03f,
                enabled = enabled,
                onClick = { onSetSpeed(preset) },
                label = { Text(label, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("clip_tool_speed_chip_$label"),
            )
        }
    }
    if (abs(clip.safeSpeed - 1f) > 0.01f) {
        Text(
            text = stringResource(R.string.dubbing_edit_speed_note),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("clip_tool_speed_warning"),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FreezeHoldDurationSection(
    freezeHoldMs: Long,
    enabled: Boolean,
    onSetHoldMs: (Long) -> Unit,
) {
    Text(
        text = stringResource(R.string.dubbing_edit_freeze_duration_title),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf(
            0L to stringResource(R.string.dubbing_edit_freeze_duration_orig),
            1_000L to "1s",
            2_000L to "2s",
            3_000L to "3s",
            5_000L to "5s",
        ).forEach { (ms, label) ->
            FilterChip(
                selected = freezeHoldMs == ms,
                enabled = enabled,
                onClick = { onSetHoldMs(ms) },
                label = { Text(label, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("freeze_hold_duration_$ms"),
            )
        }
    }
}

@Composable
private fun VolumePanelContent(
    clip: VideoClip,
    enabled: Boolean,
    playheadInClipMs: Long,
    onPreviewVolume: (Float) -> Unit,
    onPreviewFades: (Long, Long) -> Unit,
    onToggleKeyframeAtPlayhead: () -> Unit,
    onCommit: () -> Unit,
) {
    val maxFadeMs = clip.timelineDurationMs.coerceIn(100L, 3_000L)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_volume_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "${(clip.volume.coerceIn(0f, 2f) * 100f).toInt()}%",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Slider(
        value = clip.volume.coerceIn(0f, 2f),
        onValueChange = onPreviewVolume,
        onValueChangeFinished = onCommit,
        valueRange = 0f..2f,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("clip_tool_volume_slider"),
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_fade_in_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = String.format(Locale.US, stringResource(R.string.dubbing_edit_fade_sec_fmt), clip.fadeInMs / 1000f),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
    Slider(
        value = (clip.fadeInMs.coerceIn(0L, maxFadeMs)) / 1000f,
        onValueChange = { sec -> onPreviewFades((sec * 1000f).toLong(), clip.fadeOutMs) },
        onValueChangeFinished = onCommit,
        valueRange = 0f..(maxFadeMs / 1000f),
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("clip_tool_fade_in_slider"),
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_fade_out_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = String.format(Locale.US, stringResource(R.string.dubbing_edit_fade_sec_fmt), clip.fadeOutMs / 1000f),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
    Slider(
        value = (clip.fadeOutMs.coerceIn(0L, maxFadeMs)) / 1000f,
        onValueChange = { sec -> onPreviewFades(clip.fadeInMs, (sec * 1000f).toLong()) },
        onValueChangeFinished = onCommit,
        valueRange = 0f..(maxFadeMs / 1000f),
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("clip_tool_fade_out_slider"),
    )

    val hasKfAtPlayhead = clip.volumeKeyframes.any { abs(it.tMs - playheadInClipMs) <= 50L }
    NexoTonalButton(
        onClick = onToggleKeyframeAtPlayhead,
        enabled = enabled,
        shape = NexoShapes.Control,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("clip_volume_keyframe_button"),
    ) {
        Text(
            text = stringResource(
                if (hasKfAtPlayhead) R.string.dubbing_edit_clip_kf_remove else R.string.dubbing_edit_clip_kf_add,
                clip.volumeKeyframes.size,
            ),
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CropPanelContent(
    clip: VideoClip,
    sourceAspect: Float,
    enabled: Boolean,
    onSetCrop: (NormalizedRect?) -> Unit,
) {
    val presets = listOf(
        "free" to stringResource(R.string.dubbing_edit_crop_free) to null,
        "1_1" to "1:1" to 1f,
        "9_16" to "9:16" to (9f / 16f),
        "16_9" to "16:9" to (16f / 9f),
        "4_5" to "4:5" to (4f / 5f),
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        presets.forEach { (keyLabel, targetAspect) ->
            val (key, label) = keyLabel
            val selected = if (targetAspect == null) {
                clip.crop == null
            } else {
                val rect = clip.crop
                rect != null && abs(cropEffectiveAspect(rect, sourceAspect) - targetAspect) < 0.04f
            }
            FilterChip(
                selected = selected,
                enabled = enabled,
                onClick = {
                    if (targetAspect == null) {
                        onSetCrop(null)
                    } else {
                        onSetCrop(computeCenteredCropForAspect(sourceAspect, targetAspect))
                    }
                },
                label = { Text(label, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("clip_tool_crop_$key"),
            )
        }
        FilterChip(
            selected = false,
            enabled = enabled && clip.crop != null,
            onClick = { onSetCrop(null) },
            label = { Text(stringResource(R.string.dubbing_edit_crop_reset), maxLines = 1) },
            shape = NexoShapes.Control,
            modifier = Modifier.testTag("clip_tool_crop_reset"),
        )
    }
    Text(
        text = stringResource(R.string.dubbing_edit_crop_hint),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CanvasPanelContent(
    canvas: CanvasSpec,
    enabled: Boolean,
    onSetCanvas: (CanvasSpec) -> Unit,
) {
    val aspects = listOf(
        CanvasAspect.ORIGINAL to stringResource(R.string.dubbing_edit_canvas_original),
        CanvasAspect.RATIO_9_16 to "9:16",
        CanvasAspect.RATIO_16_9 to "16:9",
        CanvasAspect.RATIO_1_1 to "1:1",
        CanvasAspect.RATIO_4_5 to "4:5",
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        aspects.forEach { (aspect, label) ->
            FilterChip(
                selected = canvas.aspect == aspect,
                enabled = enabled,
                onClick = { onSetCanvas(canvas.copy(aspect = aspect)) },
                label = { Text(label, maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("clip_tool_canvas_${aspect.name}"),
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = canvas.fit == CanvasFit.CONTAIN,
            enabled = enabled,
            onClick = { onSetCanvas(canvas.copy(fit = CanvasFit.CONTAIN)) },
            label = { Text(stringResource(R.string.dubbing_edit_canvas_fit_contain), maxLines = 1) },
            shape = NexoShapes.Control,
            modifier = Modifier.testTag("clip_tool_fit_CONTAIN"),
        )
        FilterChip(
            selected = canvas.fit == CanvasFit.COVER,
            enabled = enabled,
            onClick = { onSetCanvas(canvas.copy(fit = CanvasFit.COVER)) },
            label = { Text(stringResource(R.string.dubbing_edit_canvas_fit_cover), maxLines = 1) },
            shape = NexoShapes.Control,
            modifier = Modifier.testTag("clip_tool_fit_COVER"),
        )
    }
}

@Composable
private fun BackgroundPanelContent(
    canvas: CanvasSpec,
    enabled: Boolean,
    onSetCanvas: (CanvasSpec) -> Unit,
) {
    val swatches = listOf(
        Triple("black", stringResource(R.string.dubbing_edit_bg_black), CANVAS_BG_BLACK),
        Triple("white", stringResource(R.string.dubbing_edit_bg_white), CANVAS_BG_WHITE),
        Triple("gray", stringResource(R.string.dubbing_edit_bg_gray), CANVAS_BG_GRAY),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        swatches.forEach { (key, label, argb) ->
            val selected = canvas.backgroundArgb == argb
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(NexoShapes.Control)
                    .clickable(enabled = enabled) {
                        onSetCanvas(canvas.copy(backgroundArgb = argb))
                    }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .testTag("clip_tool_bg_$key"),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                            shape = CircleShape,
                        ),
                )
                Spacer(modifier = Modifier.size(4.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    ),
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

internal fun formatSpeedBadge(speed: Float): String {
    val rounded = ((speed * 100f).toInt()) / 100f
    return when {
        abs(rounded - rounded.toInt()) < 0.01f -> "${rounded.toInt()}x"
        abs(rounded * 10f - (rounded * 10f).toInt()) < 0.01f -> String.format(Locale.US, "%.1fx", rounded)
        else -> String.format(Locale.US, "%.2fx", rounded)
    }
}

internal fun computeCenteredCropForAspect(sourceAspect: Float, targetAspect: Float): NormalizedRect {
    val src = sourceAspect.coerceIn(0.25f, 4f)
    val tgt = targetAspect.coerceIn(0.25f, 4f)
    return if (tgt < src) {
        val w = (tgt / src).coerceIn(0.1f, 1f)
        val margin = (1f - w) * 0.5f
        NormalizedRect(left = margin, top = 0f, right = 1f - margin, bottom = 1f)
    } else {
        val h = (src / tgt).coerceIn(0.1f, 1f)
        val margin = (1f - h) * 0.5f
        NormalizedRect(left = 0f, top = margin, right = 1f, bottom = 1f - margin)
    }
}

private fun cropEffectiveAspect(rect: NormalizedRect, sourceAspect: Float): Float {
    val w = (rect.right - rect.left).coerceAtLeast(0.05f)
    val h = (rect.bottom - rect.top).coerceAtLeast(0.05f)
    return (w / h) * sourceAspect.coerceIn(0.25f, 4f)
}
