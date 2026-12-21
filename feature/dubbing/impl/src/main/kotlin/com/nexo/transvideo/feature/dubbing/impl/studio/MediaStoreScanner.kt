package com.nexo.transvideo.feature.dubbing.impl.studio

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import androidx.core.content.ContextCompat
import java.util.Locale

internal data class StagedMediaEntry(
    val uriString: String,
    val displayName: String,
    val isVideo: Boolean,
    val durationMs: Long,
    val albumName: String,
    val dateAddedSec: Long = 0L,
    val thumbnail: Bitmap? = null,
)

internal data class MediaAlbumSummary(
    val name: String,
    val count: Int,
    val coverEntry: StagedMediaEntry,
)

internal enum class MediaAccessState {
    GRANTED_FULL,
    GRANTED_PARTIAL,
    DENIED,
}

/**
 * Device-wide MediaStore scanner for PERSONAL BUILD ONLY.
 * See `chuyphathanh.md` §5: revert to zero-permission Photo Picker + SAF before Play release.
 */
internal object MediaStoreScanner {

    private const val MAX_ITEMS_PER_KIND = 500
    private val THUMB_SIZE = Size(280, 280)

    fun requiredMediaPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_IMAGES,
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun checkMediaAccess(context: Context): MediaAccessState {
        fun granted(perm: String) =
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> when {
                granted(Manifest.permission.READ_MEDIA_VIDEO) ||
                    granted(Manifest.permission.READ_MEDIA_IMAGES) -> MediaAccessState.GRANTED_FULL
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccessState.GRANTED_PARTIAL
                else -> MediaAccessState.DENIED
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> when {
                granted(Manifest.permission.READ_MEDIA_VIDEO) ||
                    granted(Manifest.permission.READ_MEDIA_IMAGES) -> MediaAccessState.GRANTED_FULL
                else -> MediaAccessState.DENIED
            }
            else -> if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                MediaAccessState.GRANTED_FULL
            } else {
                MediaAccessState.DENIED
            }
        }
    }

    fun scanDeviceMedia(context: Context): List<StagedMediaEntry> {
        val out = mutableListOf<StagedMediaEntry>()
        out.addAll(queryVideos(context))
        out.addAll(queryImages(context))
        return out.sortedByDescending { it.dateAddedSec }
    }

    private fun queryVideos(context: Context): List<StagedMediaEntry> {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED,
        )
        val result = mutableListOf<StagedMediaEntry>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC",
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val bucketCol = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val dateCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
                while (cursor.moveToNext() && result.size < MAX_ITEMS_PER_KIND) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    val name = cursor.getString(nameCol)?.ifBlank { "Video_$id" } ?: "Video_$id"
                    val duration = cursor.getLong(durCol).coerceAtLeast(0L)
                    val album = if (bucketCol >= 0) cursor.getString(bucketCol).orEmpty().ifBlank { "Video" } else "Video"
                    val dateAdded = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                    result.add(
                        StagedMediaEntry(
                            uriString = uri.toString(),
                            displayName = name,
                            isVideo = true,
                            durationMs = duration,
                            albumName = album,
                            dateAddedSec = dateAdded,
                        )
                    )
                }
            }
        }
        return result
    }

    private fun queryImages(context: Context): List<StagedMediaEntry> {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED,
        )
        val result = mutableListOf<StagedMediaEntry>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC",
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val bucketCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val dateCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                while (cursor.moveToNext() && result.size < MAX_ITEMS_PER_KIND) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    val name = cursor.getString(nameCol)?.ifBlank { "IMG_$id" } ?: "IMG_$id"
                    val album = if (bucketCol >= 0) cursor.getString(bucketCol).orEmpty().ifBlank { "Ảnh" } else "Ảnh"
                    val dateAdded = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                    result.add(
                        StagedMediaEntry(
                            uriString = uri.toString(),
                            displayName = name,
                            isVideo = false,
                            durationMs = 0L,
                            albumName = album,
                            dateAddedSec = dateAdded,
                        )
                    )
                }
            }
        }
        return result
    }

    fun groupAlbums(items: List<StagedMediaEntry>): List<MediaAlbumSummary> =
        items.groupBy { it.albumName }
            .map { (name, list) ->
                MediaAlbumSummary(name = name, count = list.size, coverEntry = list.first())
            }
            .sortedByDescending { it.count }

    fun loadThumbnail(context: Context, uriString: String, isVideo: Boolean): Bitmap? = runCatching {
        val uri = Uri.parse(uriString)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { context.contentResolver.loadThumbnail(uri, THUMB_SIZE, null) }.getOrNull()?.let {
                return@runCatching it
            }
        }
        if (isVideo) {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, uri)
                mmr.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: mmr.getFrameAtTime(0L)
            } finally {
                runCatching { mmr.release() }
            }
        } else {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }
    }.getOrNull()

    fun loadPreviewImage(context: Context, uriString: String): Bitmap? = runCatching {
        val uri = Uri.parse(uriString)
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            BitmapFactory.decodeStream(stream, null, opts)
        }
    }.getOrNull()

    fun loadUriEntry(context: Context, uri: Uri): StagedMediaEntry? = runCatching {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri).orEmpty()
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "Media" }
        val isVideo = mime.startsWith("video/") || name.lowercase(Locale.US).let {
            it.endsWith(".mp4") || it.endsWith(".mov") || it.endsWith(".mkv") || it.endsWith(".webm")
        }
        var durationMs = 0L
        val thumb: Bitmap? = if (isVideo) {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, uri)
                durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                mmr.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: mmr.getFrameAtTime(0L)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { mmr.release() }
            }
        } else {
            resolver.openInputStream(uri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }
        val album = uri.path?.substringBeforeLast('/')?.substringAfterLast('/')?.ifBlank { "Thiết bị" } ?: "Thiết bị"
        StagedMediaEntry(
            uriString = uri.toString(),
            displayName = name,
            isVideo = isVideo,
            durationMs = durationMs,
            albumName = album,
            dateAddedSec = System.currentTimeMillis() / 1000L,
            thumbnail = thumb,
        )
    }.getOrNull()

    fun formatDurationMmSs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val m = totalSec / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d", m, s)
    }
}
