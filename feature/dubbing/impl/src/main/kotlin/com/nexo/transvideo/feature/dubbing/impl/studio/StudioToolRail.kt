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
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Subtitles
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
import com.nexo.transvideo.feature.dubbing.impl.InspectorTab
import com.nexo.transvideo.feature.dubbing.impl.R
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

            NexoRailItem(
                icon = Icons.Default.ChatBubbleOutline,
                label = stringResource(R.string.dubbing_rail_dialogue),
                selected = activeSheet == null,
                enabled = enabled,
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
                onClick = { onOpenSheet(StudioSheetTab.VOICES_DICT) },
                modifier = Modifier.testTag("studio_speakers_glossary_button"),
            )
            NexoRailItem(
                icon = Icons.Default.GraphicEq,
                label = stringResource(R.string.dubbing_rail_audio_ai),
                selected = activeSheet == StudioSheetTab.AUDIO_AI,
                enabled = enabled,
                onClick = { onOpenSheet(StudioSheetTab.AUDIO_AI) },
                modifier = Modifier.testTag("studio_audio_settings_button"),
            )
            NexoRailItem(
                icon = Icons.Default.Subtitles,
                label = stringResource(R.string.dubbing_rail_sub_export),
                selected = activeSheet == StudioSheetTab.SUBTITLES_EXPORT,
                enabled = true,
                onClick = { onOpenSheet(StudioSheetTab.SUBTITLES_EXPORT) },
                modifier = Modifier.testTag("studio_subtitle_export_button"),
            )
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}
