package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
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

@Composable
internal fun StudioToolRail(
    inspectorTab: InspectorTab,
    isSpeedPanelOpen: Boolean,
    isSubtitleLaneVisible: Boolean,
    isSpeakerSheetOpen: Boolean,
    isAudioSheetOpen: Boolean,
    enabled: Boolean,
    onToggleDialogueTab: () -> Unit,
    onOpenSpeakersGlossary: () -> Unit,
    onOpenAudioSettings: () -> Unit,
    onToggleSubtitleLane: () -> Unit,
    onToggleSpeedPanel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .width(56.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Spacer(Modifier.height(48.dp))

            val dialogueSelected = !isSpeedPanelOpen && !isSpeakerSheetOpen && !isAudioSheetOpen
            NexoRailItem(
                icon = Icons.Default.ChatBubbleOutline,
                label = stringResource(R.string.dubbing_rail_dialogue),
                selected = dialogueSelected,
                enabled = enabled,
                onClick = onToggleDialogueTab,
                modifier = Modifier.testTag(
                    if (inspectorTab == InspectorTab.SELECTED_DETAIL) "inspector_tab_detail" else "inspector_tab_list"
                ),
            )
            NexoRailItem(
                icon = Icons.Default.Mic,
                label = stringResource(R.string.dubbing_rail_voice),
                selected = isSpeakerSheetOpen,
                enabled = enabled,
                onClick = onOpenSpeakersGlossary,
                modifier = Modifier.testTag("studio_speakers_glossary_button"),
            )
            NexoRailItem(
                icon = Icons.Default.GraphicEq,
                label = stringResource(R.string.dubbing_rail_audio),
                selected = isAudioSheetOpen,
                enabled = enabled,
                onClick = onOpenAudioSettings,
                modifier = Modifier.testTag("studio_audio_settings_button"),
            )
            NexoRailItem(
                icon = Icons.Default.Subtitles,
                label = stringResource(R.string.dubbing_rail_subtitle),
                selected = isSubtitleLaneVisible,
                enabled = true,
                onClick = onToggleSubtitleLane,
                modifier = Modifier.testTag("studio_subtitle_lane_toggle"),
            )
            NexoRailItem(
                icon = Icons.Default.Speed,
                label = stringResource(R.string.dubbing_rail_speed),
                selected = isSpeedPanelOpen,
                enabled = enabled,
                onClick = onToggleSpeedPanel,
                modifier = Modifier.testTag("studio_speed_tool_button"),
            )
        }
        // Hairline vertical divider separating rail from workspace
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}
