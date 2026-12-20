package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.ui.components.NexoGradientButton
import com.nexo.transvideo.core.ui.components.NexoTopBar
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.StudioMode
import java.util.Locale

@Composable
internal fun StudioTopBar(
    project: DubbingProject,
    isBusy: Boolean,
    onBack: () -> Unit,
    onAnalyze: () -> Unit,
    onContinueFromSubtitles: () -> Unit = onAnalyze,
    onDubAndExport: () -> Unit,
    onSaveGallery: () -> Unit,
    onShareVideo: () -> Unit,
    onShareSrt: () -> Unit,
    onOpenWorkflowSetup: () -> Unit = {},
    modifier: Modifier = Modifier,
    studioMode: StudioMode = StudioMode.DUB,
    clipCount: Int = project.videoClips.size,
    onExportEditedVideo: () -> Unit = {},
) {
    var menuOpen by remember { mutableStateOf(false) }
    val reviewCount = remember(project.segments) { project.segments.count { it.needsReview } }
    val baseSubtitle = if (reviewCount > 0) {
        stringResource(
            R.string.dubbing_studio_meta_review,
            project.sourceLanguage.code.uppercase(Locale.US),
            project.segments.size,
            reviewCount,
        )
    } else {
        stringResource(
            R.string.dubbing_studio_meta_clean,
            project.sourceLanguage.code.uppercase(Locale.US),
            project.segments.size,
        )
    }
    val subtitle = if (clipCount > 1) {
        "$baseSubtitle ${stringResource(R.string.dubbing_edit_clip_count_meta, clipCount)}"
    } else {
        baseSubtitle
    }

    NexoTopBar(
        title = project.title,
        subtitle = subtitle,
        modifier = modifier,
        navigationIcon = {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("studio_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.dubbing_back_cd),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
        actions = {
            IconButton(
                onClick = onOpenWorkflowSetup,
                enabled = !isBusy,
                modifier = Modifier.testTag("studio_workflow_setup_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = stringResource(R.string.dubbing_studio_workflow_setup),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (project.segments.isNotEmpty() || studioMode == StudioMode.EDIT || !project.outputVideoPath.isNullOrBlank()) {
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        enabled = !isBusy,
                        modifier = Modifier.testTag("studio_share_menu_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.dubbing_share_menu_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        if (project.segments.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dubbing_retranslate)) },
                                leadingIcon = {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    onAnalyze()
                                },
                                modifier = Modifier.testTag("studio_analyze_button"),
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.dubbing_edit_export_video_menu)) },
                            leadingIcon = {
                                Icon(Icons.Default.MovieCreation, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuOpen = false
                                onExportEditedVideo()
                            },
                            modifier = Modifier.testTag("studio_export_edited_video_menu_item"),
                        )
                        if (!project.outputVideoPath.isNullOrBlank()) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dubbing_save_gallery_cd)) },
                                leadingIcon = {
                                    Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    onSaveGallery()
                                },
                                modifier = Modifier.testTag("studio_save_gallery_button"),
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dubbing_share_video_cd)) },
                                leadingIcon = {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    onShareVideo()
                                },
                                modifier = Modifier.testTag("studio_share_video_button"),
                            )
                        }
                        if (project.segments.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dubbing_share_srt_cd)) },
                                leadingIcon = {
                                    Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    onShareSrt()
                                },
                                modifier = Modifier.testTag("studio_share_srt_button"),
                            )
                        }
                    }
                }
            }

            when {
                project.stage == ProjectStage.SUBTITLES_READY ||
                    (project.segments.isEmpty() && project.importedSegments.isNotEmpty()) -> {
                    NexoGradientButton(
                        onClick = onContinueFromSubtitles,
                        enabled = !isBusy && (project.segments.isNotEmpty() || project.importedSegments.isNotEmpty()),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("studio_continue_subtitles_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.dubbing_sub_continue_cta),
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            maxLines = 1,
                        )
                    }
                }
                studioMode == StudioMode.EDIT && project.segments.isEmpty() -> {
                    NexoGradientButton(
                        onClick = onExportEditedVideo,
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("studio_export_video_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.dubbing_edit_export_video),
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            maxLines = 1,
                        )
                    }
                }
                project.segments.isEmpty() -> {
                    NexoGradientButton(
                        onClick = onAnalyze,
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("studio_analyze_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.dubbing_analyze),
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            maxLines = 1,
                        )
                    }
                }
                else -> {
                    NexoGradientButton(
                        onClick = onDubAndExport,
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("studio_dub_export_button"),
                    ) {
                        Text(
                            text = stringResource(
                                if (project.stage == ProjectStage.COMPLETED) R.string.dubbing_redub else R.string.dubbing_dub_export
                            ),
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            maxLines = 1,
                        )
                    }
                }
            }
        },
    )
}
