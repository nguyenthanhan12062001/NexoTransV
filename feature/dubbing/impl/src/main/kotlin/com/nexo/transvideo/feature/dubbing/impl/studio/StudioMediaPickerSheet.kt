package com.nexo.transvideo.feature.dubbing.impl.studio

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nexo.transvideo.feature.dubbing.impl.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class PickerCategory(val label: String) {
    VIDEO("Video"),
    PHOTO("Ảnh"),
    ALBUM("Album"),
    ALL("Tất cả"),
}

/**
 * Full-device CapCut-style Media Picker (Studio Bento UI) backed directly by Android `MediaStore`
 * (Video / Photo / Album buckets, lazy thumbnails, durations, fullscreen playback preview, multi-select).
 *
 * PERSONAL BUILD ONLY — see `chuyphathanh.md` §5: revert broad media permissions to zero-permission
 * `PickMultipleVisualMedia` + SAF before publishing to Google Play.
 */
@Composable
internal fun StudioMediaPickerDialog(
    onDismiss: () -> Unit,
    onConfirmSelection: (List<Pair<String, String>>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var accessState by remember { mutableStateOf(MediaStoreScanner.checkMediaAccess(context)) }
    var isScanning by remember { mutableStateOf(false) }
    var hasAutoRequested by remember { mutableStateOf(false) }
    var activeCategory by remember { mutableStateOf(PickerCategory.VIDEO) }
    var selectedAlbum by remember { mutableStateOf<String?>(null) }

    val deviceItems = remember { mutableStateListOf<StagedMediaEntry>() }
    val thumbCache = remember { mutableStateMapOf<String, Bitmap>() }
    val selectedOrder = remember { mutableStateListOf<String>() }
    var previewItem by remember { mutableStateOf<StagedMediaEntry?>(null) }

    fun refreshDeviceMedia() {
        val currentAccess = MediaStoreScanner.checkMediaAccess(context)
        accessState = currentAccess
        if (currentAccess == MediaAccessState.DENIED) return
        scope.launch {
            isScanning = true
            val scanned = withContext(Dispatchers.IO) { MediaStoreScanner.scanDeviceMedia(context) }
            val existingManual = deviceItems.filter { it.uriString.startsWith("content://com.android.") }
            deviceItems.clear()
            deviceItems.addAll(existingManual)
            val seen = existingManual.map { it.uriString }.toHashSet()
            for (item in scanned) {
                if (seen.add(item.uriString)) deviceItems.add(item)
            }
            isScanning = false
        }
    }

    fun ingestExtraUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                    MediaStoreScanner.loadUriEntry(context, uri)
                }
            }
            for (entry in loaded) {
                entry.thumbnail?.let { thumbCache[entry.uriString] = it }
                if (deviceItems.none { it.uriString == entry.uriString }) {
                    deviceItems.add(0, entry)
                }
                if (entry.uriString !in selectedOrder) selectedOrder.add(entry.uriString)
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshDeviceMedia()
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 30),
    ) { uris -> ingestExtraUris(uris) }

    val safDocumentsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> ingestExtraUris(uris) }

    LaunchedEffect(Unit) {
        val current = MediaStoreScanner.checkMediaAccess(context)
        accessState = current
        if (current != MediaAccessState.DENIED) {
            refreshDeviceMedia()
        } else if (!hasAutoRequested) {
            hasAutoRequested = true
            permissionLauncher.launch(MediaStoreScanner.requiredMediaPermissions())
        }
    }

    val albums = remember(deviceItems.size) { MediaStoreScanner.groupAlbums(deviceItems) }
    val filteredItems = remember(deviceItems.size, activeCategory, selectedAlbum) {
        deviceItems.filter { item ->
            when (activeCategory) {
                PickerCategory.ALL -> true
                PickerCategory.VIDEO -> item.isVideo
                PickerCategory.PHOTO -> !item.isVideo
                PickerCategory.ALBUM -> selectedAlbum == null || item.albumName == selectedAlbum
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = Color(0xFF0D1017),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 24.dp)
                .border(1.dp, Color(0xFF283145), RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .testTag("studio_media_picker_dialog"),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Brush.linearGradient(listOf(Color(0xFF7C5CFF), Color(0xFF2DD4BF)))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                        Column {
                            Text(
                                text = stringResource(R.string.dubbing_media_picker_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color.White,
                            )
                            Text(
                                text = stringResource(R.string.dubbing_media_picker_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF94A3B8),
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { refreshDeviceMedia() }, modifier = Modifier.testTag("media_picker_refresh_btn")) {
                            Icon(Icons.Default.Refresh, contentDescription = "Làm mới", tint = Color(0xFF2DD4BF))
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.testTag("media_picker_close_btn")) {
                            Icon(Icons.Default.Close, contentDescription = "Đóng", tint = Color(0xFFCBD5E1))
                        }
                    }
                }

                // Category tabs + back-from-album chip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PickerCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = activeCategory == cat,
                            onClick = {
                                activeCategory = cat
                                if (cat != PickerCategory.ALBUM) selectedAlbum = null
                            },
                            label = { Text(cat.label, maxLines = 1, fontSize = 12.sp) },
                            modifier = Modifier.testTag("media_picker_tab_${cat.name}"),
                        )
                    }
                }

                // Android 14+ partial access banner
                if (accessState == MediaAccessState.GRANTED_PARTIAL) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF1D2433))
                            .border(1.dp, Color(0xFF283145), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Đang cấp quyền một phần thư viện.",
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "Chọn thêm",
                            color = Color(0xFF2DD4BF),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clickable { permissionLauncher.launch(MediaStoreScanner.requiredMediaPermissions()) }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                // Secondary SAF / Photo Picker bar (always available as extras)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        onClick = { safDocumentsLauncher.launch(arrayOf("video/*", "image/*")) },
                        color = Color(0xFF161B26),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .border(1.dp, Color(0xFF283145), RoundedCornerShape(12.dp))
                            .testTag("media_picker_open_album_btn"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = Color(0xFF7C5CFF), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Thẻ nhớ / Tệp", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                    Surface(
                        onClick = {
                            val type = when (activeCategory) {
                                PickerCategory.VIDEO -> ActivityResultContracts.PickVisualMedia.VideoOnly
                                PickerCategory.PHOTO -> ActivityResultContracts.PickVisualMedia.ImageOnly
                                else -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
                            }
                            photoPickerLauncher.launch(PickVisualMediaRequest(type))
                        },
                        color = Color(0xFF161B26),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .border(1.dp, Color(0xFF283145), RoundedCornerShape(12.dp))
                            .testTag("media_picker_open_system_btn"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Photo Picker", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }

                // Back header when browsing inside a specific album
                if (activeCategory == PickerCategory.ALBUM && selectedAlbum != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedAlbum = null }
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại Album", tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp))
                        Text(selectedAlbum.orEmpty(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }

                // Main Content
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        accessState == MediaAccessState.DENIED && deviceItems.isEmpty() -> {
                            PermissionEmptyCard(
                                onRequestPermission = { permissionLauncher.launch(MediaStoreScanner.requiredMediaPermissions()) },
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                        isScanning && deviceItems.isEmpty() -> {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(color = Color(0xFF7C5CFF))
                                Text("Đang quét thư viện trên máy…", color = Color(0xFF94A3B8), fontSize = 12.sp)
                            }
                        }
                        activeCategory == PickerCategory.ALBUM && selectedAlbum == null -> {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                contentPadding = PaddingValues(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                items(albums, key = { it.name }) { album ->
                                    val coverBmp = thumbCache[album.coverEntry.uriString]
                                    LaunchedEffect(album.coverEntry.uriString) {
                                        if (coverBmp == null) {
                                            val bmp = withContext(Dispatchers.IO) {
                                                MediaStoreScanner.loadThumbnail(context, album.coverEntry.uriString, album.coverEntry.isVideo)
                                            }
                                            if (bmp != null) thumbCache[album.coverEntry.uriString] = bmp
                                        }
                                    }
                                    Column(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(Color(0xFF161B26))
                                            .border(1.dp, Color(0xFF283145), RoundedCornerShape(16.dp))
                                            .clickable { selectedAlbum = album.name }
                                            .testTag("media_picker_album_${album.name}"),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(1.25f)
                                                .background(Color(0xFF1D2433)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (coverBmp != null) {
                                                Image(
                                                    bitmap = coverBmp.asImageBitmap(),
                                                    contentDescription = album.name,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            } else {
                                                Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = Color(0xFF64748B))
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(album.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                            Text("${album.count}", color = Color(0xFF2DD4BF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                        filteredItems.isEmpty() -> {
                            Text(
                                text = "Không tìm thấy tệp nào trong mục này.",
                                color = Color(0xFF94A3B8),
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                        else -> {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                contentPadding = PaddingValues(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                items(filteredItems, key = { it.uriString }) { entry ->
                                    val thumb = thumbCache[entry.uriString] ?: entry.thumbnail
                                    LaunchedEffect(entry.uriString) {
                                        if (thumb == null) {
                                            val bmp = withContext(Dispatchers.IO) {
                                                MediaStoreScanner.loadThumbnail(context, entry.uriString, entry.isVideo)
                                            }
                                            if (bmp != null) {
                                                if (thumbCache.size > 240) {
                                                    thumbCache.keys.firstOrNull()?.let { thumbCache.remove(it) }
                                                }
                                                thumbCache[entry.uriString] = bmp
                                            }
                                        }
                                    }
                                    val orderIndex = selectedOrder.indexOf(entry.uriString)
                                    val isSelected = orderIndex >= 0
                                    MediaGridTile(
                                        entry = entry,
                                        thumb = thumb,
                                        orderIndex = orderIndex,
                                        isSelected = isSelected,
                                        onToggle = {
                                            if (isSelected) selectedOrder.remove(entry.uriString)
                                            else selectedOrder.add(entry.uriString)
                                        },
                                        onPreview = { previewItem = entry },
                                    )
                                }
                            }
                        }
                    }
                }

                // Bottom batch CTA
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF161B26))
                        .border(1.dp, Color(0xFF283145))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (selectedOrder.isEmpty()) "Chưa chọn tệp" else "Đã chọn ${selectedOrder.size} tệp",
                        color = Color(0xFFE2E8F0),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Button(
                        enabled = selectedOrder.isNotEmpty(),
                        onClick = {
                            val map = deviceItems.associateBy { it.uriString }
                            val result = selectedOrder.mapNotNull { key ->
                                map[key]?.let { it.uriString to it.displayName }
                            }
                            onConfirmSelection(result)
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C5CFF)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.testTag("media_picker_confirm_btn"),
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Thêm vào Timeline (${selectedOrder.size})", maxLines = 1)
                    }
                }
            }
        }
    }

    previewItem?.let { item ->
        val idx = selectedOrder.indexOf(item.uriString)
        MediaPickerPreviewDialog(
            entry = item,
            fallbackThumb = thumbCache[item.uriString] ?: item.thumbnail,
            selectedOrderIndex = idx,
            onToggleSelect = {
                if (idx >= 0) selectedOrder.remove(item.uriString)
                else selectedOrder.add(item.uriString)
            },
            onDismiss = { previewItem = null },
        )
    }
}

@Composable
private fun MediaGridTile(
    entry: StagedMediaEntry,
    thumb: Bitmap?,
    orderIndex: Int,
    isSelected: Boolean,
    onToggle: () -> Unit,
    onPreview: () -> Unit,
) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF1D2433))
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) Color(0xFF7C5CFF) else Color(0xFF283145),
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onToggle)
            .testTag("media_picker_tile_${entry.displayName}"),
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb.asImageBitmap(),
                contentDescription = entry.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = if (entry.isVideo) Icons.Default.PlayArrow else Icons.Default.AddPhotoAlternate,
                contentDescription = entry.displayName,
                tint = Color(0xFF64748B),
                modifier = Modifier.align(Alignment.Center).size(26.dp),
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(4.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(Color(0x99000000))
                .clickable(onClick = onPreview),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Fullscreen, contentDescription = "Xem trước", tint = Color.White, modifier = Modifier.size(16.dp))
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(if (isSelected) Color(0xFF7C5CFF) else Color(0x99000000))
                .border(1.5.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (isSelected) {
                Text("${orderIndex + 1}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }

        if (entry.isVideo && entry.durationMs > 0L) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xBB0D1017))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            ) {
                Text(
                    text = MediaStoreScanner.formatDurationMmSs(entry.durationMs),
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun PermissionEmptyCard(
    onRequestPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .padding(24.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF161B26))
            .border(1.dp, Color(0xFF283145), RoundedCornerShape(24.dp))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF7C5CFF), Color(0xFF2DD4BF)))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = Color.White, modifier = Modifier.size(32.dp))
        }
        Text(
            text = "Cấp quyền truy cập thư viện máy",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
        )
        Text(
            text = "Cho phép ứng dụng hiển thị trực tiếp toàn bộ Video, Ảnh và Album trên thiết bị giống CapCut.",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF94A3B8),
        )
        Button(
            onClick = onRequestPermission,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C5CFF)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.height(48.dp).testTag("media_picker_request_perm_btn"),
        ) {
            Text("Cấp quyền Thư viện", fontWeight = FontWeight.Bold)
        }
    }
}
