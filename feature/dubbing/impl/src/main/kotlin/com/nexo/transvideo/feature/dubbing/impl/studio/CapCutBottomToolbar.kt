package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AddToPhotos
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Title
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.feature.dubbing.impl.ClipTool
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.StudioMode
import com.nexo.transvideo.feature.dubbing.impl.StudioSheetTab

/**
 * CapCut-style horizontal scrollable bottom toolbar with crisp icons and readable labels.
 *
 * - In [StudioMode.EDIT] Level 0 (no clip selected): exposes video editing tools AND quick
 *   shortcuts to Dubbing workflow sheets (`Lồng tiếng`, `Giọng`, `Âm & AI`, `Phụ đề`).
 * - In [StudioMode.EDIT] Level 1 (clip selected): exposes contextual clip actions (`←`, `Tách`,
 *   `Tốc độ`, `Âm lượng`, `Cắt khung`, `Xoay`, `Lật`, `Bộ lọc`, `Chuyển cảnh`, etc.).
 * - In [StudioMode.DUB] (portrait): exposes dubbing tabs (`Lời thoại`, `Giọng`, `Âm & AI`,
 *   `Phụ đề`) and a quick button to open the dedicated Video Editor.
 */
@Composable
internal fun CapCutBottomToolbar(
    studioMode: StudioMode,
    enabled: Boolean,
    activeSheet: StudioSheetTab?,
    hasSelectedClip: Boolean,
    canSplitClip: Boolean,
    canDeleteClip: Boolean,
    activeClipTool: ClipTool?,
    isClipFrozen: Boolean,
    isDialogueDrawerOpen: Boolean = false,
    onSelectMode: (StudioMode) -> Unit,
    onToggleDialogueDrawer: () -> Unit = {},
    onOpenSheet: (StudioSheetTab) -> Unit,
    onEditBackLevel: () -> Unit,
    onEditAddClip: () -> Unit,
    onEditSplitClip: () -> Unit,
    onEditDeleteClip: () -> Unit,
    onEditDuplicateClip: () -> Unit,
    onEditOpenTool: (ClipTool) -> Unit,
    onEditRotateClip: () -> Unit,
    onEditFlipClip: () -> Unit,
    onEditToggleFreeze: () -> Unit,
    modifier: Modifier = Modifier,
    isMultiSelectClipsActive: Boolean = false,
    selectedClipIdsCount: Int = 0,
    onToggleMultiSelectClips: () -> Unit = {},
    onBatchDeleteClips: () -> Unit = {},
    onBatchMuteClips: () -> Unit = {},
    onBatchSpeed2xClips: () -> Unit = {},
    onClearMultiSelectClips: () -> Unit = {},
    onEditExtractAudio: () -> Unit = {},
    onEditSetCoverFrame: () -> Unit = {},
    onEditDemoteClipToOverlay: () -> Unit = {},
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        if (studioMode == StudioMode.EDIT && isMultiSelectClipsActive) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("batch_clip_bar"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.dubbing_edit_batch_selected, selectedClipIdsCount),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary,
                )
                FilterChip(
                    selected = false,
                    enabled = enabled && selectedClipIdsCount > 0,
                    onClick = onBatchMuteClips,
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.VolumeOff, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.dubbing_edit_batch_mute), maxLines = 1) },
                    modifier = Modifier.testTag("batch_clip_mute_button"),
                )
                FilterChip(
                    selected = false,
                    enabled = enabled && selectedClipIdsCount > 0,
                    onClick = onBatchSpeed2xClips,
                    leadingIcon = { Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.dubbing_edit_batch_speed_2x), maxLines = 1) },
                    modifier = Modifier.testTag("batch_clip_speed_2x_button"),
                )
                FilterChip(
                    selected = false,
                    enabled = enabled && selectedClipIdsCount > 0,
                    onClick = onBatchDeleteClips,
                    leadingIcon = {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = {
                        Text(
                            stringResource(R.string.dubbing_edit_batch_delete, selectedClipIdsCount),
                            maxLines = 1,
                            color = MaterialTheme.colorScheme.error,
                        )
                    },
                    modifier = Modifier.testTag("batch_clip_delete_button"),
                )
                IconButton(
                    onClick = onClearMultiSelectClips,
                    modifier = Modifier.testTag("batch_clip_clear_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.dubbing_cancel),
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when {
                studioMode == StudioMode.DUB -> {
                    CapCutToolItem(
                        icon = Icons.Default.ChatBubbleOutline,
                        label = stringResource(R.string.dubbing_rail_dialogue),
                        selected = isDialogueDrawerOpen && activeSheet == null,
                        enabled = enabled,
                        onClick = onToggleDialogueDrawer,
                        modifier = Modifier.testTag("inspector_tab_detail"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.RecordVoiceOver,
                        label = stringResource(R.string.dubbing_rail_voice_dict),
                        selected = activeSheet == StudioSheetTab.VOICES_DICT,
                        enabled = enabled,
                        onClick = { onOpenSheet(StudioSheetTab.VOICES_DICT) },
                        modifier = Modifier.testTag("studio_speakers_glossary_button"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.GraphicEq,
                        label = stringResource(R.string.dubbing_rail_audio_ai),
                        selected = activeSheet == StudioSheetTab.AUDIO_AI,
                        enabled = enabled,
                        onClick = { onOpenSheet(StudioSheetTab.AUDIO_AI) },
                        modifier = Modifier.testTag("studio_audio_settings_button"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Subtitles,
                        label = stringResource(R.string.dubbing_rail_sub_export),
                        selected = activeSheet == StudioSheetTab.SUBTITLES_EXPORT,
                        enabled = true,
                        onClick = { onOpenSheet(StudioSheetTab.SUBTITLES_EXPORT) },
                        modifier = Modifier.testTag("studio_subtitle_export_button"),
                    )
                    ToolbarDivider()
                    CapCutToolItem(
                        icon = Icons.Default.ContentCut,
                        label = stringResource(R.string.dubbing_editor_badge),
                        selected = false,
                        enabled = enabled,
                        onClick = { onSelectMode(StudioMode.EDIT) },
                        modifier = Modifier.testTag("edit_mode_edit_tab"),
                    )
                }

                !hasSelectedClip -> {
                    // Video Editor — Level 0 (general editing tools + integrated Dubbing workflow access)
                    CapCutToolItem(
                        icon = Icons.Default.AddToPhotos,
                        label = stringResource(R.string.dubbing_edit_add_clip),
                        selected = false,
                        enabled = enabled,
                        onClick = onEditAddClip,
                        modifier = Modifier.testTag("rail_edit_add_clip"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.AspectRatio,
                        label = stringResource(R.string.dubbing_edit_canvas),
                        selected = activeClipTool == ClipTool.CANVAS,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.CANVAS) },
                        modifier = Modifier.testTag("rail_edit_canvas"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.FormatColorFill,
                        label = stringResource(R.string.dubbing_edit_background),
                        selected = activeClipTool == ClipTool.BACKGROUND,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.BACKGROUND) },
                        modifier = Modifier.testTag("rail_edit_background"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Title,
                        label = stringResource(R.string.dubbing_edit_text),
                        selected = activeClipTool == ClipTool.TEXT,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.TEXT) },
                        modifier = Modifier.testTag("rail_edit_text"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Layers,
                        label = stringResource(R.string.dubbing_edit_overlay),
                        selected = activeClipTool == ClipTool.OVERLAY,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.OVERLAY) },
                        modifier = Modifier.testTag("rail_edit_overlay"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.MusicNote,
                        label = stringResource(R.string.dubbing_edit_music),
                        selected = activeClipTool == ClipTool.MUSIC,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.MUSIC) },
                        modifier = Modifier.testTag("rail_edit_music"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.AutoFixHigh,
                        label = stringResource(R.string.dubbing_edit_filter),
                        selected = activeClipTool == ClipTool.FILTER,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.FILTER) },
                        modifier = Modifier.testTag("rail_edit_filter"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Palette,
                        label = stringResource(R.string.dubbing_edit_color_grade),
                        selected = activeClipTool == ClipTool.COLOR_GRADE,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.COLOR_GRADE) },
                        modifier = Modifier.testTag("rail_edit_color_grade"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.AutoAwesome,
                        label = stringResource(R.string.dubbing_edit_effects),
                        selected = activeClipTool == ClipTool.EFFECTS,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.EFFECTS) },
                        modifier = Modifier.testTag("rail_edit_effects"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.CheckBox,
                        label = stringResource(R.string.dubbing_edit_multi_select),
                        selected = isMultiSelectClipsActive,
                        enabled = enabled,
                        onClick = onToggleMultiSelectClips,
                        modifier = Modifier.testTag("multi_select_clips_toggle"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.PhotoCamera,
                        label = stringResource(R.string.dubbing_edit_set_cover),
                        selected = false,
                        enabled = enabled,
                        onClick = onEditSetCoverFrame,
                        modifier = Modifier.testTag("rail_edit_set_cover"),
                    )
                    ToolbarDivider()
                    // Dubbing workflow tools accessible directly from the Video Editor
                    CapCutToolItem(
                        icon = Icons.Default.RecordVoiceOver,
                        label = stringResource(R.string.dubbing_editor_open_dubbing),
                        selected = false,
                        enabled = enabled,
                        onClick = { onSelectMode(StudioMode.DUB) },
                        modifier = Modifier.testTag("edit_mode_dub_tab"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Subtitles,
                        label = stringResource(R.string.dubbing_rail_sub_export),
                        selected = activeSheet == StudioSheetTab.SUBTITLES_EXPORT,
                        enabled = true,
                        onClick = { onOpenSheet(StudioSheetTab.SUBTITLES_EXPORT) },
                        modifier = Modifier.testTag("studio_subtitle_export_button"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.GraphicEq,
                        label = stringResource(R.string.dubbing_rail_audio_ai),
                        selected = activeSheet == StudioSheetTab.AUDIO_AI,
                        enabled = enabled,
                        onClick = { onOpenSheet(StudioSheetTab.AUDIO_AI) },
                        modifier = Modifier.testTag("studio_audio_settings_button"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.ChatBubbleOutline,
                        label = stringResource(R.string.dubbing_rail_voice_dict),
                        selected = activeSheet == StudioSheetTab.VOICES_DICT,
                        enabled = enabled,
                        onClick = { onOpenSheet(StudioSheetTab.VOICES_DICT) },
                        modifier = Modifier.testTag("studio_speakers_glossary_button"),
                    )
                }

                else -> {
                    // Video Editor — Level 1 (contextual clip editing toolbar like CapCut)
                    CapCutToolItem(
                        icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        label = stringResource(R.string.dubbing_edit_back_level),
                        selected = false,
                        enabled = true,
                        onClick = onEditBackLevel,
                        modifier = Modifier.testTag("rail_edit_back"),
                    )
                    ToolbarDivider()
                    CapCutToolItem(
                        icon = Icons.Default.ContentCut,
                        label = stringResource(R.string.dubbing_edit_split),
                        selected = false,
                        enabled = enabled && canSplitClip,
                        onClick = onEditSplitClip,
                        modifier = Modifier.testTag("rail_edit_split"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Speed,
                        label = stringResource(R.string.dubbing_edit_speed),
                        selected = activeClipTool == ClipTool.SPEED,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.SPEED) },
                        modifier = Modifier.testTag("rail_edit_speed"),
                    )
                    CapCutToolItem(
                        icon = Icons.AutoMirrored.Filled.VolumeUp,
                        label = stringResource(R.string.dubbing_edit_volume),
                        selected = activeClipTool == ClipTool.VOLUME,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.VOLUME) },
                        modifier = Modifier.testTag("rail_edit_volume"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.AudioFile,
                        label = stringResource(R.string.dubbing_edit_extract_audio),
                        selected = false,
                        enabled = enabled,
                        onClick = onEditExtractAudio,
                        modifier = Modifier.testTag("rail_edit_extract_audio"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Crop,
                        label = stringResource(R.string.dubbing_edit_crop),
                        selected = activeClipTool == ClipTool.CROP,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.CROP) },
                        modifier = Modifier.testTag("rail_edit_crop"),
                    )
                    CapCutToolItem(
                        icon = Icons.AutoMirrored.Filled.RotateRight,
                        label = stringResource(R.string.dubbing_edit_rotate),
                        selected = false,
                        enabled = enabled,
                        onClick = onEditRotateClip,
                        modifier = Modifier.testTag("rail_edit_rotate"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Flip,
                        label = stringResource(R.string.dubbing_edit_flip),
                        selected = false,
                        enabled = enabled,
                        onClick = onEditFlipClip,
                        modifier = Modifier.testTag("rail_edit_flip"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.AutoFixHigh,
                        label = stringResource(R.string.dubbing_edit_filter),
                        selected = activeClipTool == ClipTool.FILTER,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.FILTER) },
                        modifier = Modifier.testTag("rail_edit_filter"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Animation,
                        label = stringResource(R.string.dubbing_edit_transition),
                        selected = activeClipTool == ClipTool.TRANSITION,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.TRANSITION) },
                        modifier = Modifier.testTag("rail_edit_transition"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Palette,
                        label = stringResource(R.string.dubbing_edit_color_grade),
                        selected = activeClipTool == ClipTool.COLOR_GRADE,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.COLOR_GRADE) },
                        modifier = Modifier.testTag("rail_edit_color_grade"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Layers,
                        label = stringResource(R.string.dubbing_edit_layer_mask),
                        selected = activeClipTool == ClipTool.LAYER_MASK,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.LAYER_MASK) },
                        modifier = Modifier.testTag("rail_edit_layer_mask"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.AcUnit,
                        label = stringResource(
                            if (isClipFrozen) R.string.dubbing_edit_unfreeze else R.string.dubbing_edit_freeze
                        ),
                        selected = isClipFrozen,
                        enabled = enabled,
                        onClick = onEditToggleFreeze,
                        modifier = Modifier.testTag("rail_edit_freeze"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.ContentCopy,
                        label = stringResource(R.string.dubbing_edit_duplicate),
                        selected = false,
                        enabled = enabled,
                        onClick = onEditDuplicateClip,
                        modifier = Modifier.testTag("rail_edit_duplicate"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.PictureInPictureAlt,
                        label = stringResource(R.string.clip_to_overlay),
                        selected = false,
                        enabled = enabled && canDeleteClip,
                        onClick = onEditDemoteClipToOverlay,
                        modifier = Modifier.testTag("rail_edit_demote_to_overlay"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.AutoAwesome,
                        label = stringResource(R.string.dubbing_edit_effects),
                        selected = activeClipTool == ClipTool.EFFECTS,
                        enabled = enabled,
                        onClick = { onEditOpenTool(ClipTool.EFFECTS) },
                        modifier = Modifier.testTag("rail_edit_effects"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.CheckBox,
                        label = stringResource(R.string.dubbing_edit_multi_select),
                        selected = isMultiSelectClipsActive,
                        enabled = enabled,
                        onClick = onToggleMultiSelectClips,
                        modifier = Modifier.testTag("multi_select_clips_toggle"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.PhotoCamera,
                        label = stringResource(R.string.dubbing_edit_set_cover),
                        selected = false,
                        enabled = enabled,
                        onClick = onEditSetCoverFrame,
                        modifier = Modifier.testTag("rail_edit_set_cover"),
                    )
                    CapCutToolItem(
                        icon = Icons.Default.Delete,
                        label = stringResource(R.string.dubbing_edit_delete),
                        selected = false,
                        enabled = enabled && canDeleteClip,
                        onClick = onEditDeleteClip,
                        tintOverride = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("rail_edit_delete"),
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolbarDivider() {
    Box(
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .width(1.dp)
            .height(28.dp)
            .background(MaterialTheme.colorScheme.outlineVariant),
    )
}

@Composable
private fun CapCutToolItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tintOverride: Color? = null,
) {
    val activeColor = MaterialTheme.colorScheme.primary
    val baseTint = when {
        tintOverride != null -> tintOverride
        selected -> activeColor
        else -> MaterialTheme.colorScheme.onSurface
    }
    val tint = if (enabled) baseTint else baseTint.copy(alpha = 0.35f)
    val bg = if (selected) activeColor.copy(alpha = 0.14f) else Color.Transparent

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .widthIn(min = 56.dp, max = 76.dp)
            .height(54.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                lineHeight = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = tint,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}
