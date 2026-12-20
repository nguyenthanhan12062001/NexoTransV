package com.nexo.transvideo.feature.dubbing.impl.studio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.nexo.transvideo.core.common.LutParser
import com.nexo.transvideo.core.model.ColorAdjustments
import com.nexo.transvideo.core.model.LutRef
import com.nexo.transvideo.feature.dubbing.impl.BackgroundPermissionUtils
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiEvent
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiState
import com.nexo.transvideo.feature.dubbing.impl.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class StudioPickers(
    val launchWithNotificationPrompt: (DubbingStudioUiEvent) -> Unit,
    val openSrtPicker: () -> Unit,
    val openAddClipPicker: () -> Unit,
    val openMusicPicker: () -> Unit,
    val openLutPicker: () -> Unit,
)

@Composable
internal fun rememberStudioPickers(
    context: Context,
    snackbarHostState: SnackbarHostState,
    state: DubbingStudioUiState,
    onEvent: (DubbingStudioUiEvent) -> Unit,
): StudioPickers {
    val uiScope = rememberCoroutineScope()
    val latestState by rememberUpdatedState(state)
    val latestOnEvent by rememberUpdatedState(onEvent)

    var askedNotificationThisSession by remember { mutableStateOf(false) }
    var pendingPipelineEvent by remember { mutableStateOf<DubbingStudioUiEvent?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        askedNotificationThisSession = true
        pendingPipelineEvent?.let { evt ->
            pendingPipelineEvent = null
            latestOnEvent(evt)
        }
    }

    val srtPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            uiScope.launch {
                val contentResult = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)
                            ?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() }
                            ?: error("Cannot read subtitle file")
                    }
                }
                contentResult.onSuccess { raw ->
                    latestOnEvent(DubbingStudioUiEvent.ImportSubtitlesSrt(raw))
                }.onFailure {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(context.getString(R.string.dubbing_msg_srt_import_err))
                }
            }
        }
    }

    val openAddClipPicker = rememberAddClipPicker { uriString, displayName ->
        latestOnEvent(DubbingStudioUiEvent.AddClipFromUri(uriString, displayName))
    }

    val musicPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            uiScope.launch {
                val metaResult = withContext(Dispatchers.IO) {
                    runCatching {
                        val name = resolveAudioDisplayName(context, uri)
                        val durMs = resolveAudioDurationMs(context, uri)
                        name to durMs
                    }
                }
                metaResult.onSuccess { (name, durMs) ->
                    latestOnEvent(
                        DubbingStudioUiEvent.AddMusicTrack(
                            uriString = uri.toString(),
                            displayName = name,
                            durationMs = durMs,
                        )
                    )
                }.onFailure {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(context.getString(R.string.dubbing_edit_music_import_err))
                }
            }
        }
    }

    val lutPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            uiScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val fileName = resolveAudioDisplayName(context, uri).ifBlank { "custom.cube" }
                        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                            ?: error("Empty stream")
                        val parsed = LutParser.parseByExtension(fileName, text).getOrThrow()
                        val lutDir = File(context.filesDir, "luts").apply { mkdirs() }
                        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                        val outFile = File(lutDir, safeName)
                        outFile.writeText(text)
                        LutRef(
                            path = outFile.absolutePath,
                            name = parsed.title.ifBlank { safeName },
                            size = parsed.size,
                            intensity = 1f,
                        )
                    }
                }
                res.onSuccess { lutRef ->
                    val targetClip = latestState.selectedClip ?: latestState.displayVideoClips.firstOrNull()
                    if (targetClip != null) {
                        val nextAdj = (targetClip.adjustments ?: ColorAdjustments()).copy(lutRef = lutRef)
                        latestOnEvent(DubbingStudioUiEvent.SetClipColorAdjustments(targetClip.id, nextAdj))
                    }
                }.onFailure { err ->
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.dubbing_edit_lut_err, err.message ?: "invalid"),
                    )
                }
            }
        }
    }

    return remember(openAddClipPicker) {
        StudioPickers(
            launchWithNotificationPrompt = { event ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !BackgroundPermissionUtils.hasPostNotificationsPermission(context) &&
                    !askedNotificationThisSession
                ) {
                    pendingPipelineEvent = event
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    latestOnEvent(event)
                }
            },
            openSrtPicker = {
                srtPickerLauncher.launch(arrayOf("application/x-subrip", "text/plain", "application/octet-stream", "*/*"))
            },
            openAddClipPicker = openAddClipPicker,
            openMusicPicker = { musicPickerLauncher.launch(arrayOf("audio/*")) },
            openLutPicker = { lutPickerLauncher.launch(arrayOf("*/*")) },
        )
    }
}

internal fun shareLocalFile(context: Context, path: String, mimeType: String, chooserTitle: String) {
    val file = File(path)
    if (!file.exists()) return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, chooserTitle))
}

internal fun resolveAudioDisplayName(context: Context, uri: Uri): String =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                } else {
                    null
                }
            }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()

internal fun resolveAudioDurationMs(context: Context, uri: Uri): Long =
    runCatching {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            runCatching { mmr.release() }
        }
    }.getOrDefault(0L)
