package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R

/**
 * Non-modal parameter panel for Video Editor tools.
 * Renders as a CapCut-style full-width bottom drawer when [isBottomSheet] is true
 * so the live video preview remains large and unobstructed above it.
 */
@Composable
internal fun StudioDockedPanel(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    isBottomSheet: Boolean = false,
    maxDrawerHeight: Dp = 240.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val panelShape = if (isBottomSheet) {
        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    } else {
        NexoShapes.Card
    }
    val containerModifier = if (isBottomSheet) {
        modifier
            .fillMaxWidth()
            .heightIn(max = maxDrawerHeight)
            .testTag("studio_docked_panel")
    } else {
        modifier
            .width(292.dp)
            .fillMaxHeight()
            .windowInsetsPadding(WindowInsets.displayCutout)
            .testTag("studio_docked_panel")
    }

    Surface(
        shape = panelShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = if (isBottomSheet) 3.dp else 0.dp,
        modifier = containerModifier,
    ) {
        Column(
            modifier = if (isBottomSheet) Modifier.fillMaxWidth() else Modifier.fillMaxHeight(),
        ) {
            if (isBottomSheet) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(34.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isBottomSheet) 40.dp else 44.dp)
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("studio_docked_panel_close"),
                ) {
                    Icon(
                        imageVector = if (isBottomSheet) Icons.Default.Check else Icons.Default.Close,
                        contentDescription = stringResource(
                            if (isBottomSheet) R.string.dubbing_edit_done_cd else R.string.dubbing_edit_panel_close_cd
                        ),
                        tint = if (isBottomSheet) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                modifier = (if (isBottomSheet) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth())
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}

