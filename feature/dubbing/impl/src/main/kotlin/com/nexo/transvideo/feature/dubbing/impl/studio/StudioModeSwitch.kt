package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.StudioMode

@Composable
internal fun StudioModeSwitch(
    studioMode: StudioMode,
    onSelectMode: (StudioMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NexoTheme.colors
    val containerShape = RoundedCornerShape(10.dp)
    val switchCd = stringResource(R.string.dubbing_edit_mode_switch_cd)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .clip(containerShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, containerShape)
            .padding(2.dp)
            .semantics { contentDescription = switchCd }
            .testTag("edit_mode_toggle"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ModeHalfButton(
            label = stringResource(R.string.dubbing_edit_mode_dub),
            icon = Icons.Default.RecordVoiceOver,
            isSelected = studioMode == StudioMode.DUB,
            activeBg = palette.activeChip.container,
            activeFg = palette.activeChip.content,
            testTag = "edit_mode_dub_tab",
            onClick = { onSelectMode(StudioMode.DUB) },
        )
        ModeHalfButton(
            label = stringResource(R.string.dubbing_edit_mode_edit),
            icon = Icons.Default.ContentCut,
            isSelected = studioMode == StudioMode.EDIT,
            activeBg = palette.videoClipFill.copy(alpha = if (palette.isDark) 0.28f else 0.18f),
            activeFg = if (palette.isDark) palette.videoClipFill else MaterialTheme.colorScheme.onSurface,
            testTag = "edit_mode_edit_tab",
            onClick = { onSelectMode(StudioMode.EDIT) },
        )
    }
}

@Composable
private fun ModeHalfButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isSelected: Boolean,
    activeBg: androidx.compose.ui.graphics.Color,
    activeFg: androidx.compose.ui.graphics.Color,
    testTag: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    val fg = if (isSelected) activeFg else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (isSelected) activeBg else MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { selected = isSelected }
            .padding(vertical = 4.dp, horizontal = 2.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 8.5.sp,
                    lineHeight = 9.5.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                ),
                color = fg,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
