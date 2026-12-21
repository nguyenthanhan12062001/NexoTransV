package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AddToPhotos
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Title
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.ui.components.NexoRailItem
import com.nexo.transvideo.feature.dubbing.impl.ClipTool
import com.nexo.transvideo.feature.dubbing.impl.InspectorTab
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.StudioMode
import com.nexo.transvideo.feature.dubbing.impl.StudioSheetTab

@Composable
internal fun StudioToolRail(
    inspectorTab: InspectorTab,
    activeSheet: StudioSheetTab?,
    isCollapsed: Boolean,
    enabled: Boolean,
    onToggleCollapse: () -> Unit,
    onToggleDialogueTab: () -> Unit,
    onOpenSheet: (StudioSheetTab) -> Unit,
    modifier: Modifier = Modifier,
    studioMode: StudioMode = StudioMode.DUB,
    hasSelectedClip: Boolean = false,
    canSplitClip: Boolean = false,
    canDeleteClip: Boolean = false,
    activeClipTool: ClipTool? = null,
    isClipFrozen: Boolean = false,
    showLabels: Boolean = true,
    onSelectMode: (StudioMode) -> Unit = {},
    onEditBackLevel: () -> Unit = {},
    onEditAddClip: () -> Unit = {},
    onEditSplitClip: () -> Unit = {},
    onEditDeleteClip: () -> Unit = {},
    onEditDuplicateClip: () -> Unit = {},
    onEditOpenTool: (ClipTool) -> Unit = {},
    onEditRotateClip: () -> Unit = {},
    onEditFlipClip: () -> Unit = {},
    onEditToggleFreeze: () -> Unit = {},
    onEditDemoteClipToOverlay: () -> Unit = {},
) {
    if (isCollapsed) return

    Row(
        modifier = modifier
            .width(58.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(top = 2.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onToggleCollapse,
                modifier = Modifier.testTag("studio_rail_toggle_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.dubbing_rail_collapse_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }

            StudioModeSwitch(
                studioMode = studioMode,
                onSelectMode = onSelectMode,
            )

            if (studioMode == StudioMode.DUB) {
                NexoRailItem(
                    icon = Icons.Default.ChatBubbleOutline,
                    label = stringResource(R.string.dubbing_rail_dialogue),
                    selected = activeSheet == null,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = onToggleDialogueTab,
                    modifier = Modifier.testTag(
                        if (inspectorTab == InspectorTab.SELECTED_DETAIL) "inspector_tab_detail" else "inspector_tab_list"
                    ),
                )
                NexoRailItem(
                    icon = Icons.Default.RecordVoiceOver,
                    label = stringResource(R.string.dubbing_rail_voice_dict),
                    selected = activeSheet == StudioSheetTab.VOICES_DICT,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onOpenSheet(StudioSheetTab.VOICES_DICT) },
                    modifier = Modifier.testTag("studio_speakers_glossary_button"),
                )
                NexoRailItem(
                    icon = Icons.Default.GraphicEq,
                    label = stringResource(R.string.dubbing_rail_audio_ai),
                    selected = activeSheet == StudioSheetTab.AUDIO_AI,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onOpenSheet(StudioSheetTab.AUDIO_AI) },
                    modifier = Modifier.testTag("studio_audio_settings_button"),
                )
                NexoRailItem(
                    icon = Icons.Default.Subtitles,
                    label = stringResource(R.string.dubbing_rail_sub_export),
                    selected = activeSheet == StudioSheetTab.SUBTITLES_EXPORT,
                    enabled = true,
                    showLabel = showLabels,
                    onClick = { onOpenSheet(StudioSheetTab.SUBTITLES_EXPORT) },
                    modifier = Modifier.testTag("studio_subtitle_export_button"),
                )
            } else if (!hasSelectedClip) {
                // EDIT Mode — Level 0 (general timeline/canvas tools)
                NexoRailItem(
                    icon = Icons.Default.AddToPhotos,
                    label = stringResource(R.string.dubbing_edit_add_clip),
                    selected = false,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = onEditAddClip,
                    modifier = Modifier.testTag("rail_edit_add_clip"),
                )
                NexoRailItem(
                    icon = Icons.Default.AspectRatio,
                    label = stringResource(R.string.dubbing_edit_canvas),
                    selected = activeClipTool == ClipTool.CANVAS,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.CANVAS) },
                    modifier = Modifier.testTag("rail_edit_canvas"),
                )
                NexoRailItem(
                    icon = Icons.Default.FormatColorFill,
                    label = stringResource(R.string.dubbing_edit_background),
                    selected = activeClipTool == ClipTool.BACKGROUND,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.BACKGROUND) },
                    modifier = Modifier.testTag("rail_edit_background"),
                )
                NexoRailItem(
                    icon = Icons.Default.Title,
                    label = stringResource(R.string.dubbing_edit_text),
                    selected = activeClipTool == ClipTool.TEXT,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.TEXT) },
                    modifier = Modifier.testTag("rail_edit_text"),
                )
                NexoRailItem(
                    icon = Icons.Default.Layers,
                    label = stringResource(R.string.dubbing_edit_overlay),
                    selected = activeClipTool == ClipTool.OVERLAY,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.OVERLAY) },
                    modifier = Modifier.testTag("rail_edit_overlay"),
                )
                NexoRailItem(
                    icon = Icons.Default.MusicNote,
                    label = stringResource(R.string.dubbing_edit_music),
                    selected = activeClipTool == ClipTool.MUSIC,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.MUSIC) },
                    modifier = Modifier.testTag("rail_edit_music"),
                )
                NexoRailItem(
                    icon = Icons.Default.AutoFixHigh,
                    label = stringResource(R.string.dubbing_edit_filter),
                    selected = activeClipTool == ClipTool.FILTER,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.FILTER) },
                    modifier = Modifier.testTag("rail_edit_filter"),
                )
                NexoRailItem(
                    icon = Icons.Default.Palette,
                    label = stringResource(R.string.dubbing_edit_color_grade),
                    selected = activeClipTool == ClipTool.COLOR_GRADE,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.COLOR_GRADE) },
                    modifier = Modifier.testTag("rail_edit_color_grade"),
                )
                NexoRailItem(
                    icon = Icons.Default.AutoAwesome,
                    label = stringResource(R.string.dubbing_edit_effects),
                    selected = activeClipTool == ClipTool.EFFECTS,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.EFFECTS) },
                    modifier = Modifier.testTag("rail_edit_effects"),
                )
            } else {
                // EDIT Mode — Level 1 (clip selected)
                NexoRailItem(
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    label = stringResource(R.string.dubbing_edit_back_level),
                    selected = false,
                    enabled = true,
                    showLabel = showLabels,
                    onClick = onEditBackLevel,
                    modifier = Modifier.testTag("rail_edit_back"),
                )
                NexoRailItem(
                    icon = Icons.Default.ContentCut,
                    label = stringResource(R.string.dubbing_edit_split),
                    selected = false,
                    enabled = enabled && canSplitClip,
                    showLabel = showLabels,
                    onClick = onEditSplitClip,
                    modifier = Modifier.testTag("rail_edit_split"),
                )
                NexoRailItem(
                    icon = Icons.Default.Delete,
                    label = stringResource(R.string.dubbing_edit_delete),
                    selected = false,
                    enabled = enabled && canDeleteClip,
                    showLabel = showLabels,
                    onClick = onEditDeleteClip,
                    modifier = Modifier.testTag("rail_edit_delete"),
                )
                NexoRailItem(
                    icon = Icons.Default.Speed,
                    label = stringResource(R.string.dubbing_edit_speed),
                    selected = activeClipTool == ClipTool.SPEED,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.SPEED) },
                    modifier = Modifier.testTag("rail_edit_speed"),
                )
                NexoRailItem(
                    icon = Icons.AutoMirrored.Filled.VolumeUp,
                    label = stringResource(R.string.dubbing_edit_volume),
                    selected = activeClipTool == ClipTool.VOLUME,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.VOLUME) },
                    modifier = Modifier.testTag("rail_edit_volume"),
                )
                NexoRailItem(
                    icon = Icons.AutoMirrored.Filled.RotateRight,
                    label = stringResource(R.string.dubbing_edit_rotate),
                    selected = false,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = onEditRotateClip,
                    modifier = Modifier.testTag("rail_edit_rotate"),
                )
                NexoRailItem(
                    icon = Icons.Default.Flip,
                    label = stringResource(R.string.dubbing_edit_flip),
                    selected = false,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = onEditFlipClip,
                    modifier = Modifier.testTag("rail_edit_flip"),
                )
                NexoRailItem(
                    icon = Icons.Default.Crop,
                    label = stringResource(R.string.dubbing_edit_crop),
                    selected = activeClipTool == ClipTool.CROP,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.CROP) },
                    modifier = Modifier.testTag("rail_edit_crop"),
                )
                NexoRailItem(
                    icon = Icons.Default.ContentCopy,
                    label = stringResource(R.string.dubbing_edit_duplicate),
                    selected = false,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = onEditDuplicateClip,
                    modifier = Modifier.testTag("rail_edit_duplicate"),
                )
                NexoRailItem(
                    icon = Icons.Default.PictureInPictureAlt,
                    label = stringResource(R.string.clip_to_overlay),
                    selected = false,
                    enabled = enabled && canDeleteClip,
                    showLabel = showLabels,
                    onClick = onEditDemoteClipToOverlay,
                    modifier = Modifier.testTag("rail_edit_demote_to_overlay"),
                )
                NexoRailItem(
                    icon = Icons.Default.AcUnit,
                    label = stringResource(
                        if (isClipFrozen) R.string.dubbing_edit_unfreeze else R.string.dubbing_edit_freeze
                    ),
                    selected = isClipFrozen,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = onEditToggleFreeze,
                    modifier = Modifier.testTag("rail_edit_freeze"),
                )
                NexoRailItem(
                    icon = Icons.Default.AutoFixHigh,
                    label = stringResource(R.string.dubbing_edit_filter),
                    selected = activeClipTool == ClipTool.FILTER,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.FILTER) },
                    modifier = Modifier.testTag("rail_edit_filter"),
                )
                NexoRailItem(
                    icon = Icons.Default.Animation,
                    label = stringResource(R.string.dubbing_edit_transition),
                    selected = activeClipTool == ClipTool.TRANSITION,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.TRANSITION) },
                    modifier = Modifier.testTag("rail_edit_transition"),
                )
                NexoRailItem(
                    icon = Icons.Default.Palette,
                    label = stringResource(R.string.dubbing_edit_color_grade),
                    selected = activeClipTool == ClipTool.COLOR_GRADE,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.COLOR_GRADE) },
                    modifier = Modifier.testTag("rail_edit_color_grade"),
                )
                NexoRailItem(
                    icon = Icons.Default.Layers,
                    label = stringResource(R.string.dubbing_edit_layer_mask),
                    selected = activeClipTool == ClipTool.LAYER_MASK,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.LAYER_MASK) },
                    modifier = Modifier.testTag("rail_edit_layer_mask"),
                )
                NexoRailItem(
                    icon = Icons.Default.AutoAwesome,
                    label = stringResource(R.string.dubbing_edit_effects),
                    selected = activeClipTool == ClipTool.EFFECTS,
                    enabled = enabled,
                    showLabel = showLabels,
                    onClick = { onEditOpenTool(ClipTool.EFFECTS) },
                    modifier = Modifier.testTag("rail_edit_effects"),
                )
            }
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}
