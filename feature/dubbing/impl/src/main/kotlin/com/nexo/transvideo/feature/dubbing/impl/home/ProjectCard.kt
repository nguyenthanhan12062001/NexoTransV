package com.nexo.transvideo.feature.dubbing.impl.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoChip
import com.nexo.transvideo.core.ui.components.NexoProgressBar
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.decodeBitmapFile
import com.nexo.transvideo.feature.dubbing.impl.formatTimeCompact
import com.nexo.transvideo.feature.dubbing.impl.toDubbingLabelRes
import kotlin.math.abs

@Composable
internal fun ProjectCard(
    project: DubbingProject,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenEditor: () -> Unit = onOpen,
) {
    val palette = NexoTheme.colors
    var menuExpanded by remember { mutableStateOf(false) }
    val coverBitmap by produceState<android.graphics.Bitmap?>(initialValue = null, key1 = project.coverImagePath) {
        value = decodeBitmapFile(project.coverImagePath, maxSampleSize = 1)
    }
    val reviewCount = remember(project.segments) { project.segments.count { it.needsReview } }

    val (chipColors, chipLabel, barColor, barFraction, isIndeterminate) = when (project.stage) {
        ProjectStage.CREATED -> StageBadgeSpec(
            colors = palette.mutedChip,
            label = stringResource(R.string.dubbing_stage_draft),
            barColor = palette.progressTrack,
            barFraction = 0f,
            isIndeterminate = false,
        )
        ProjectStage.ANALYZING, ProjectStage.DUBBING -> StageBadgeSpec(
            colors = palette.activeChip,
            label = stringResource(project.stage.toDubbingLabelRes()),
            barColor = palette.primaryFill,
            barFraction = 0f,
            isIndeterminate = true,
        )
        ProjectStage.SUBTITLES_READY -> StageBadgeSpec(
            colors = palette.reviewInfoChip,
            label = stringResource(R.string.dubbing_stage_subtitles_ready),
            barColor = palette.primaryFill,
            barFraction = 0.35f,
            isIndeterminate = false,
        )
        ProjectStage.REVIEW_READY -> if (reviewCount > 0) {
            StageBadgeSpec(
                colors = palette.tightChip,
                label = stringResource(R.string.dubbing_stage_review_count, reviewCount),
                barColor = palette.primaryFill,
                barFraction = 0.64f,
                isIndeterminate = false,
            )
        } else {
            StageBadgeSpec(
                colors = palette.reviewInfoChip,
                label = stringResource(project.stage.toDubbingLabelRes()),
                barColor = palette.primaryFill,
                barFraction = 0.64f,
                isIndeterminate = false,
            )
        }
        ProjectStage.COMPLETED -> StageBadgeSpec(
            colors = palette.fitsChip,
            label = stringResource(R.string.dubbing_stage_done_short),
            barColor = palette.fits,
            barFraction = 1f,
            isIndeterminate = false,
        )
        ProjectStage.FAILED, ProjectStage.CANCELLED -> StageBadgeSpec(
            colors = palette.overflowChip,
            label = stringResource(project.stage.toDubbingLabelRes()),
            barColor = palette.overflow,
            barFraction = 0f,
            isIndeterminate = false,
        )
    }

    NexoCard(
        onClick = onOpen,
        contentPadding = PaddingValues(0.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("project_card_${project.id}"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                .background(rememberProjectGradient(project.id)),
        ) {
            coverBitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = project.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Duration badge
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color(0xB3000000),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp),
            ) {
                Text(
                    text = formatTimeCompact(project.durationMs),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }

            // Overflow menu trigger (48dp touch target)
            Box(
                modifier = Modifier.align(Alignment.TopEnd),
            ) {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.testTag("project_menu_${project.id}"),
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0x66000000),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.dubbing_home_more_cd),
                            tint = Color.White,
                            modifier = Modifier
                                .padding(4.dp)
                                .size(18.dp),
                        )
                    }
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.dubbing_home_open_editor)) },
                        onClick = {
                            menuExpanded = false
                            onOpenEditor()
                        },
                        modifier = Modifier.testTag("open_editor_${project.id}"),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.dubbing_home_delete_menu)) },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                        modifier = Modifier.testTag("delete_project_${project.id}"),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Text(
                text = project.title,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                NexoChip(
                    text = chipLabel,
                    colors = chipColors,
                    leadingIcon = if (isIndeterminate) {
                        {
                            CircularProgressIndicator(
                                modifier = Modifier.size(10.dp),
                                strokeWidth = 1.5.dp,
                                color = chipColors.content,
                            )
                        }
                    } else null,
                )
            }

            if ((project.stage == ProjectStage.FAILED || project.stage == ProjectStage.CANCELLED) &&
                !project.lastError.isNullOrBlank()
            ) {
                Text(
                    text = project.lastError.orEmpty(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = palette.overflowChip.content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (isIndeterminate) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(NexoShapes.Pill),
                    color = barColor,
                    trackColor = palette.progressTrack,
                )
            } else {
                NexoProgressBar(
                    progress = barFraction,
                    fillColor = barColor,
                    height = 4.dp,
                )
            }
        }
    }
}

private data class StageBadgeSpec(
    val colors: com.nexo.transvideo.core.ui.theme.ChipColors,
    val label: String,
    val barColor: Color,
    val barFraction: Float,
    val isIndeterminate: Boolean,
)

@Composable
private fun rememberProjectGradient(projectId: String): Brush = remember(projectId) {
    val palettes = listOf(
        listOf(Color(0xFF1F2B3F), Color(0xFF473761)),
        listOf(Color(0xFF1D3B3A), Color(0xFF283A5E)),
        listOf(Color(0xFF3E2438), Color(0xFF26304E)),
        listOf(Color(0xFF1D354B), Color(0xFF26495C)),
    )
    val pair = palettes[abs(projectId.hashCode()) % palettes.size]
    Brush.linearGradient(colors = pair)
}
