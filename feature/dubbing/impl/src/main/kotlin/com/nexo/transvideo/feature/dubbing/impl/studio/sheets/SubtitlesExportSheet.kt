package com.nexo.transvideo.feature.dubbing.impl.studio.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R

@Composable
internal fun SubtitlesExportSheet(
    audioConfig: DubbingAudioConfig,
    isSubtitleLaneVisible: Boolean,
    hasOutputVideo: Boolean,
    hasSegments: Boolean,
    onToggleSubtitleLane: () -> Unit,
    onUpdateAudioConfig: (DubbingAudioConfig) -> Unit,
    onSaveGallery: () -> Unit,
    onExportSrtOnly: () -> Unit,
    onExportSourceSrt: () -> Unit = {},
    onImportSrt: () -> Unit = {},
    onShareVideo: () -> Unit,
    onShareSrt: () -> Unit,
    onDismiss: () -> Unit,
) {
    StudioRightSheet(
        title = stringResource(R.string.dubbing_sub_export_title),
        sheetTestTag = "subtitles_export_dialog",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text(stringResource(R.string.dubbing_cancel))
            }
        },
    ) {
        SubExportSwitchRow(
            label = stringResource(R.string.dubbing_sub_lane_toggle),
            checked = isSubtitleLaneVisible,
            onCheckedChange = { onToggleSubtitleLane() },
            testTag = "studio_subtitle_lane_toggle",
        )
        SubExportSwitchRow(
            label = stringResource(R.string.dubbing_audio_srt),
            checked = audioConfig.exportSrt,
            onCheckedChange = { enabled ->
                onUpdateAudioConfig(audioConfig.copy(exportSrt = enabled))
            },
            testTag = "export_srt_switch",
        )
        SubExportSwitchRow(
            label = stringResource(R.string.dubbing_auto_translate_toggle),
            checked = audioConfig.autoTranslateAfterExtract,
            onCheckedChange = { enabled ->
                onUpdateAudioConfig(audioConfig.copy(autoTranslateAfterExtract = enabled))
            },
            testTag = "sub_auto_translate_switch",
        )
        SubExportSwitchRow(
            label = stringResource(R.string.dubbing_sub_srt_bilingual),
            checked = audioConfig.exportSrtBilingual,
            onCheckedChange = { enabled ->
                onUpdateAudioConfig(audioConfig.copy(exportSrtBilingual = enabled))
            },
            testTag = "export_srt_bilingual_switch",
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NexoTonalButton(
                onClick = onExportSourceSrt,
                enabled = hasSegments,
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .weight(1f)
                    .testTag("export_source_srt_button"),
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.dubbing_sub_export_source_short), maxLines = 1)
            }
            NexoTonalButton(
                onClick = onImportSrt,
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .weight(1f)
                    .testTag("import_srt_button"),
            ) {
                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.dubbing_sub_import_short), maxLines = 1)
            }
        }

        NexoCard(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentPadding = PaddingValues(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(R.string.dubbing_sub_burnin_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NexoPrimaryFillButton(
                onClick = onSaveGallery,
                enabled = hasOutputVideo,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("export_save_video_button"),
            ) {
                Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.dubbing_export_save_video))
            }

            NexoTonalButton(
                onClick = onExportSrtOnly,
                enabled = hasSegments,
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("export_srt_now_button"),
            ) {
                Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.dubbing_export_save_srt))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NexoTonalButton(
                    onClick = onShareVideo,
                    enabled = hasOutputVideo,
                    shape = NexoShapes.Control,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("export_share_video_button"),
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.dubbing_export_share_video), maxLines = 1)
                }
                NexoTonalButton(
                    onClick = onShareSrt,
                    enabled = hasSegments,
                    shape = NexoShapes.Control,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("export_share_srt_button"),
                ) {
                    Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.dubbing_export_share_srt), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SubExportSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
        )
    }
}
