package com.nexo.transvideo.feature.dubbing.impl.studio

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.PreviewAudioMode
import com.nexo.transvideo.feature.dubbing.impl.R

@OptIn(UnstableApi::class)
@Composable
internal fun VideoPreviewPane(
    project: DubbingProject,
    exoPlayer: ExoPlayer?,
    previewMode: PreviewAudioMode,
    hasSynthesizedClips: Boolean,
    liveDubOverlayEnabled: Boolean,
    subtitleText: String?,
    onToggleAudioMode: () -> Unit,
    onToggleLiveOverlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NexoTheme.colors
    val videoAspect = remember(project.width, project.height) {
        if (project.width > 0 && project.height > 0) {
            (project.width.toFloat() / project.height.toFloat()).coerceIn(0.45f, 2.4f)
        } else {
            16f / 9f
        }
    }
    val hasFinalOutput = !project.outputVideoPath.isNullOrBlank()
    val dubbedSelected = previewMode == PreviewAudioMode.DUBBED_IF_AVAILABLE && (hasFinalOutput || hasSynthesizedClips)

    Box(
        modifier = modifier
            .clip(NexoShapes.Preview)
            .background(palette.previewBackground),
    ) {
        // Real aspect-ratio video surface centered on pure black
        if (exoPlayer != null) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        player = exoPlayer
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                },
                update = { view ->
                    if (view.player !== exoPlayer) {
                        view.player = exoPlayer
                    }
                },
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxHeight()
                    .aspectRatio(videoAspect, matchHeightConstraintsFirst = true),
            )
        }

        // Top-right 2-segment audio switch (Dubbed | Original)
        Surface(
            shape = NexoShapes.Pill,
            color = Color(0xCC121318),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .testTag("preview_audio_mode_toggle"),
        ) {
            Row(
                modifier = Modifier.padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val canSwitchToDub = hasFinalOutput || hasSynthesizedClips
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(NexoShapes.Pill)
                        .background(if (dubbedSelected) palette.primaryFill else Color.Transparent)
                        .alpha(if (canSwitchToDub) 1f else 0.45f)
                        .clickable(enabled = canSwitchToDub && !dubbedSelected) { onToggleAudioMode() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_preview_seg_dubbed),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = if (dubbedSelected) palette.onPrimaryFill else Color(0xFFC9CEDA),
                        maxLines = 1,
                    )
                }
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(NexoShapes.Pill)
                        .background(if (!dubbedSelected) palette.primaryFill else Color.Transparent)
                        .clickable(enabled = dubbedSelected) { onToggleAudioMode() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_preview_seg_original),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = if (!dubbedSelected) palette.onPrimaryFill else Color(0xFFC9CEDA),
                        maxLines = 1,
                    )
                }
            }
        }

        // Bottom-left Live Dub Overlay chip (only before final mix exists)
        if (!hasFinalOutput && hasSynthesizedClips) {
            Surface(
                onClick = onToggleLiveOverlay,
                shape = NexoShapes.Pill,
                color = if (liveDubOverlayEnabled) palette.primaryFill else Color(0xCC1C1E26),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("preview_live_overlay_toggle"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Headphones,
                        contentDescription = stringResource(R.string.dubbing_preview_live_overlay),
                        tint = if (liveDubOverlayEnabled) palette.onPrimaryFill else Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.dubbing_preview_live_overlay),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = if (liveDubOverlayEnabled) palette.onPrimaryFill else Color.White,
                        maxLines = 1,
                    )
                }
            }
        }

        // Bottom-center subtitle overlay
        if (!subtitleText.isNullOrBlank()) {
            Surface(
                shape = NexoShapes.Control,
                color = palette.subtitleOverlayBg,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = palette.subtitleOverlayFg,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
        }
    }
}
