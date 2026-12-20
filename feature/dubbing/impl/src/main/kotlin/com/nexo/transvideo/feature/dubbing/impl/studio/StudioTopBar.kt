package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.MoreVert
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    showReexportBanner: Boolean = false,
    compactHeader: Boolean = false,
    onReexportBannerAction: () -> Unit = {
        if (studioMode == StudioMode.EDIT) onExportEditedVideo() else onDubAndExport()
    },
    onDismissReexportBanner: () -> Unit = {},
    onOpenEditor: (() -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val reviewCount = remember(project.segments) { project.segments.count { it.needsReview } }
    val baseSubtitle = if (studioMode == StudioMode.EDIT) {
        val editorBadge = stringResource(R.string.dubbing_editor_badge)
        if (clipCount > 1) "$editorBadge ${stringResource(R.string.dubbing_edit_clip_count_meta, clipCount)}"
        else editorBadge
    } else {
        val dubMeta = if (reviewCount > 0) {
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
        if (clipCount > 1) "$dubMeta ${stringResource(R.string.dubbing_edit_clip_count_meta, clipCount)}"
        else dubMeta
    }

    Column(modifier = modifier.fillMaxWidth()) {
        NexoTopBar(
            title = project.title,
            subtitle = baseSubtitle,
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
                if (showReexportBanner && !compactHeader) {
                    HeaderReexportChip(
                        onReexport = onReexportBannerAction,
                        onDismiss = onDismissReexportBanner,
                    )
                }
                if (studioMode == StudioMode.DUB && onOpenEditor != null) {
                    IconButton(
                        onClick = onOpenEditor,
                        enabled = !isBusy,
                        modifier = Modifier.testTag("studio_open_editor_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCut,
                            contentDescription = stringResource(R.string.dubbing_studio_open_editor_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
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
                if (project.segments.isNotEmpty() || !project.outputVideoPath.isNullOrBlank()) {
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

                // Dedicated primary Export CTA per screen:
                // - Video Editor always exports the edited video (preserving dubbed audio mix if present)
                // - Dubbing Studio keeps its own translation / dub & export CTA
                when {
                    studioMode == StudioMode.EDIT -> {
                        NexoGradientButton(
                            onClick = onExportEditedVideo,
                            enabled = !isBusy,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("studio_export_video_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.dubbing_edit_export_video),
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                maxLines = 1,
                            )
                        }
                    }
                    project.stage == ProjectStage.SUBTITLES_READY ||
                        (project.segments.isEmpty() && project.importedSegments.isNotEmpty()) -> {
                        NexoGradientButton(
                            onClick = onContinueFromSubtitles,
                            enabled = !isBusy && (project.segments.isNotEmpty() || project.importedSegments.isNotEmpty()),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("studio_continue_subtitles_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.dubbing_sub_continue_cta),
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                maxLines = 1,
                            )
                        }
                    }
                    project.segments.isEmpty() -> {
                        NexoGradientButton(
                            onClick = onAnalyze,
                            enabled = !isBusy,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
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
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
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

        if (showReexportBanner && compactHeader) {
            HeaderReexportStrip(
                onReexport = onReexportBannerAction,
                onDismiss = onDismissReexportBanner,
            )
        }
    }
}

@Composable
private fun HeaderReexportChip(
    onReexport: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.testTag("edit_changed_banner"),
    ) {
        Row(
            modifier = Modifier
                .height(30.dp)
                .padding(start = 10.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.dubbing_edit_banner_changed_short),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.dubbing_edit_banner_reexport),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onReexport)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .testTag("edit_changed_banner_cta"),
            )
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(26.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .clickable(onClick = onDismiss)
                    .testTag("edit_changed_banner_dismiss"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.dubbing_edit_banner_dismiss_cd),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun HeaderReexportStrip(
    onReexport: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f))
            .padding(start = 12.dp, end = 4.dp)
            .testTag("edit_changed_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.dubbing_edit_banner_changed_short),
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(R.string.dubbing_edit_banner_reexport),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onReexport)
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .testTag("edit_changed_banner_cta"),
        )
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("edit_changed_banner_dismiss"),
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = stringResource(R.string.dubbing_edit_banner_dismiss_cd),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

