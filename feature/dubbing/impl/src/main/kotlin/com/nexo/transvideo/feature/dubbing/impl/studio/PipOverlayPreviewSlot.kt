package com.nexo.transvideo.feature.dubbing.impl.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun BitmapOverlayPreviewContent(
    imagePath: String?,
    contentDescription: String,
    maxWidthDp: Dp,
    maxHeightDp: Dp,
) {
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = imagePath) {
        value = if (imagePath.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { decodeDownscaledOverlayBitmap(imagePath, 720) }
        }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier.sizeIn(
                minWidth = 48.dp,
                minHeight = 48.dp,
                maxWidth = maxWidthDp,
                maxHeight = maxHeightDp,
            ),
        )
    } else {
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 72.dp, minHeight = 72.dp)
                .clip(NexoShapes.Control)
                .background(Color(0x99161B26))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = contentDescription,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF2DD4BF),
                maxLines = 1,
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun PipVideoOverlayPreviewContent(
    overlay: OverlayItem,
    sourceUriString: String?,
    playheadMs: Long,
    isPlaying: Boolean,
    boxWidthDp: Dp,
    boxHeightDp: Dp,
) {
    val context = LocalContext.current
    if (sourceUriString.isNullOrBlank()) {
        Box(
            modifier = Modifier
                .sizeIn(minWidth = boxWidthDp, minHeight = boxHeightDp)
                .clip(NexoShapes.Control)
                .background(Color(0xAA161B26)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.overlay_kind_pip),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = Color(0xFF7C5CFF),
            )
        }
        return
    }

    val pipPlayer = remember(context, overlay.id) {
        runCatching {
            ExoPlayer.Builder(context).build().apply {
                repeatMode = Player.REPEAT_MODE_OFF
            }
        }.getOrNull()
    }

    DisposableEffect(pipPlayer) {
        onDispose {
            pipPlayer?.release()
        }
    }

    val clipStartMs = overlay.srcStartMs.coerceAtLeast(0L)
    val clipEndMs = overlay.srcEndMs.takeIf { it > clipStartMs }
    LaunchedEffect(pipPlayer, sourceUriString, clipStartMs, clipEndMs) {
        val player = pipPlayer ?: return@LaunchedEffect
        val builder = MediaItem.Builder().setUri(Uri.parse(sourceUriString))
        if (clipEndMs != null) {
            builder.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clipStartMs)
                    .setEndPositionMs(clipEndMs)
                    .build()
            )
        }
        player.setMediaItem(builder.build())
        player.prepare()
    }

    LaunchedEffect(pipPlayer, overlay.volume, overlay.muted, overlay.speed, isPlaying) {
        val player = pipPlayer ?: return@LaunchedEffect
        player.volume = if (overlay.muted) 0f else overlay.volume.coerceIn(0f, 1f)
        val targetSpeed = overlay.speed.coerceIn(0.25f, 4f)
        if (abs(player.playbackParameters.speed - targetSpeed) > 0.01f) {
            player.playbackParameters = PlaybackParameters(targetSpeed)
        }
        if (isPlaying) player.play() else player.pause()
    }

    val targetLocalSrcMs = ((playheadMs - overlay.startMs).coerceAtLeast(0L) * overlay.speed.coerceIn(0.1f, 10f)).toLong()
    LaunchedEffect(pipPlayer, targetLocalSrcMs, isPlaying) {
        val player = pipPlayer ?: return@LaunchedEffect
        val driftMs = abs(player.currentPosition - targetLocalSrcMs)
        if ((!isPlaying && driftMs > 60L) || driftMs > 280L) {
            player.seekTo(targetLocalSrcMs)
        }
    }

    if (pipPlayer != null) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).also { tv ->
                    pipPlayer.setVideoTextureView(tv)
                }
            },
            update = { tv ->
                pipPlayer.setVideoTextureView(tv)
            },
            onRelease = { tv ->
                pipPlayer.clearVideoTextureView(tv)
            },
            modifier = Modifier
                .sizeIn(
                    minWidth = boxWidthDp,
                    minHeight = boxHeightDp,
                    maxWidth = boxWidthDp,
                    maxHeight = boxHeightDp,
                )
                .clip(NexoShapes.Control),
        )
    }
}

@Composable
internal fun AdjustmentOverlaySelectedBadge(opacity: Float) {
    Box(
        modifier = Modifier
            .clip(NexoShapes.Pill)
            .background(Color(0xCCF59E0B))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "${stringResource(R.string.overlay_kind_adjustment)} • ${(opacity * 100f).roundToInt()}%",
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = Color(0xFF0D1017),
            maxLines = 1,
        )
    }
}

private fun decodeDownscaledOverlayBitmap(path: String, maxDimPx: Int): Bitmap? {
    val file = File(path)
    if (!file.exists() || !file.isFile) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val maxSide = max(bounds.outWidth, bounds.outHeight)
        if (maxSide <= 0) return@runCatching null
        var sample = 1
        while (maxSide / sample > maxDimPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()
}
