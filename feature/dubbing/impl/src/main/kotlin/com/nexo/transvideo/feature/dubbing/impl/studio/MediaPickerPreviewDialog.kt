package com.nexo.transvideo.feature.dubbing.impl.studio

import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Fullscreen preview lightbox for the in-app Media Picker:
 * - Video: live ExoPlayer looping playback with tap play/pause toggle.
 * - Photo: high-resolution preview with pinch-to-zoom & pan gestures.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun MediaPickerPreviewDialog(
    entry: StagedMediaEntry,
    fallbackThumb: Bitmap?,
    selectedOrderIndex: Int,
    onToggleSelect: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val isSelected = selectedOrderIndex >= 0

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag("media_picker_fullscreen_preview"),
        ) {
            if (entry.isVideo) {
                var isPlaying by remember(entry.uriString) { mutableStateOf(true) }
                val player = remember(entry.uriString) {
                    runCatching {
                        ExoPlayer.Builder(context).build().apply {
                            setMediaItem(MediaItem.fromUri(Uri.parse(entry.uriString)))
                            repeatMode = Player.REPEAT_MODE_ONE
                            playWhenReady = true
                            prepare()
                        }
                    }.getOrNull()
                }
                DisposableEffect(player) {
                    onDispose {
                        runCatching { player?.release() }
                    }
                }
                if (player != null) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                this.player = player
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable {
                                if (player.isPlaying) {
                                    player.pause()
                                    isPlaying = false
                                } else {
                                    player.play()
                                    isPlaying = true
                                }
                            },
                    )
                    if (!isPlaying) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(Color(0x990D1017))
                                .border(1.dp, Color(0xFF283145), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Phát", tint = Color.White, modifier = Modifier.size(36.dp))
                        }
                    }
                } else if (fallbackThumb != null) {
                    Image(
                        bitmap = fallbackThumb.asImageBitmap(),
                        contentDescription = entry.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(16.dp),
                    )
                }
            } else {
                var fullBmp by remember(entry.uriString) { mutableStateOf(fallbackThumb) }
                var scale by remember(entry.uriString) { mutableFloatStateOf(1f) }
                var offset by remember(entry.uriString) { mutableStateOf(Offset.Zero) }
                LaunchedEffect(entry.uriString) {
                    val loaded = withContext(Dispatchers.IO) {
                        MediaStoreScanner.loadPreviewImage(context, entry.uriString)
                    }
                    if (loaded != null) fullBmp = loaded
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(entry.uriString) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                scale = nextScale
                                offset = if (nextScale > 1.01f) offset + pan else Offset.Zero
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = fullBmp
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = entry.displayName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = offset.x
                                    translationY = offset.y
                                },
                        )
                    }
                }
            }

            // Top close bar
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0x990D1017))
                        .testTag("media_picker_preview_close_btn"),
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Đóng xem trước", tint = Color.White)
                }
            }

            // Bottom metadata + quick select toggle
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color(0xD90D1017))
                    .border(1.dp, Color(0xFF283145))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = entry.displayName,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (entry.isVideo && entry.durationMs > 0L) {
                            "${MediaStoreScanner.formatDurationMmSs(entry.durationMs)} • ${entry.albumName}"
                        } else {
                            "Ảnh • ${entry.albumName}"
                        },
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = onToggleSelect,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isSelected) Color(0xFF2DD4BF) else Color(0xFF7C5CFF),
                        contentColor = if (isSelected) Color(0xFF0D1017) else Color.White,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.testTag("media_picker_preview_select_btn"),
                ) {
                    if (isSelected) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Đã chọn #${selectedOrderIndex + 1}", fontWeight = FontWeight.Bold, maxLines = 1)
                    } else {
                        Text("Chọn tệp", fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
    }
}
