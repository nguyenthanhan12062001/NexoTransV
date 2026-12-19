package com.nexo.transvideo.feature.dubbing.impl

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.ui.components.NexoBrandLogoBadge
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoGradientButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.home.PermissionCard
import com.nexo.transvideo.feature.dubbing.impl.home.ProjectCard

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DubbingHomeScreen(
    viewModel: DubbingHomeViewModel,
    onOpenStudio: (String) -> Unit,
    onManageModels: () -> Unit,
    onOpenSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val palette = NexoTheme.colors

    fun handlePickedUri(uri: Uri?) {
        if (uri == null) return
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val title = queryDisplayName(context, uri)
            ?.substringBeforeLast('.')
            ?.takeIf { it.isNotBlank() }
            ?: "Video_${System.currentTimeMillis() % 10000}"
        viewModel.onEvent(DubbingHomeUiEvent.ImportVideo(uri.toString(), title))
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri -> handlePickedUri(uri) }

    val safDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri -> handlePickedUri(uri) }

    var isIgnoringBattery by remember {
        mutableStateOf(BackgroundPermissionUtils.isIgnoringBatteryOptimizations(context))
    }
    var hasNotificationPerm by remember {
        mutableStateOf(BackgroundPermissionUtils.hasPostNotificationsPermission(context))
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isIgnoringBattery = BackgroundPermissionUtils.isIgnoringBatteryOptimizations(context)
                hasNotificationPerm = BackgroundPermissionUtils.hasPostNotificationsPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasNotificationPerm = granted || BackgroundPermissionUtils.hasPostNotificationsPermission(context)
    }

    LaunchedEffect(viewModel, context) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is DubbingHomeEffect.OpenStudio -> onOpenStudio(effect.projectId)
                is DubbingHomeEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.text.resolve(context))
            }
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Left control rail (300dp fixed, scrollable on short screens)
            Column(
                modifier = Modifier
                    .width(296.dp)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Brand mark
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(bottom = 2.dp),
                ) {
                    NexoBrandLogoBadge(
                        size = 38.dp,
                        cornerRadius = 10.dp,
                        contentDescription = stringResource(R.string.dubbing_brand_logo_cd),
                        modifier = Modifier.testTag("brand_logo_badge"),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = stringResource(R.string.dubbing_app_brand),
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontSize = 18.sp,
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.dubbing_home_tagline),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Primary CTA: New Project
                NexoGradientButton(
                    onClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                        )
                    },
                    loading = state.isImporting,
                    enabled = !state.isImporting,
                    shape = NexoShapes.PrimaryCta,
                    minHeight = 68.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_project_button"),
                ) {
                    if (!state.isImporting) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(R.string.dubbing_home_create_cd),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Text(
                        text = stringResource(
                            if (state.isImporting) R.string.dubbing_home_importing else R.string.dubbing_home_create
                        ),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                }

                // Secondary: Import from Files / SAF
                NexoTonalButton(
                    onClick = { safDocumentLauncher.launch(arrayOf("video/*")) },
                    enabled = !state.isImporting,
                    shape = NexoShapes.Card,
                    minHeight = 48.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("import_saf_button"),
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_home_import_folder),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        maxLines = 1,
                    )
                }

                // Source language selector card
                NexoCard(
                    contentPadding = PaddingValues(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_home_source_lang_short),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SourceLanguage.entries.forEach { lang ->
                            val selected = lang.isReadyForMvp && state.selectedSourceLanguage == lang
                            val shortName = stringResource(lang.toShortLabelRes())
                            val label = if (lang.isReadyForMvp) {
                                shortName
                            } else {
                                stringResource(R.string.dubbing_lang_soon_dot, shortName)
                            }
                            Surface(
                                shape = NexoShapes.Pill,
                                color = if (selected) {
                                    palette.primaryFill
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .alpha(if (lang.isReadyForMvp) 1f else 0.72f)
                                    .clip(NexoShapes.Pill)
                                    .clickable { viewModel.onEvent(DubbingHomeUiEvent.SelectSourceLanguage(lang)) }
                                    .testTag("lang_chip_${lang.code}"),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    ),
                                    color = if (selected) {
                                        palette.onPrimaryFill
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                }

                // Models readiness card
                val readiness = state.readiness
                val missingNames = remember(readiness) { missingModelNames(readiness) }
                NexoCard(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (readiness.isAllReady) palette.fits else palette.tight),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (readiness.isAllReady) R.string.dubbing_models_ready_title
                                    else R.string.dubbing_models_missing
                                ),
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (readiness.isAllReady) {
                                    stringResource(R.string.dubbing_models_ready_desc)
                                } else {
                                    stringResource(R.string.dubbing_models_missing_desc, missingNames.joinToString(", "))
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        NexoTonalButton(
                            onClick = onManageModels,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("manage_models_button"),
                        ) {
                            Text(
                                text = stringResource(
                                    if (readiness.isAllReady) R.string.dubbing_models_manage_short
                                    else R.string.dubbing_models_download_short
                                ),
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // Right projects column
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_home_recent_header),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        IconButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.testTag("home_settings_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = stringResource(R.string.dubbing_home_settings_cd),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                val needsBattery = !isIgnoringBattery
                val needsNotif = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPerm
                val onEnablePermissions = {
                    if (needsNotif) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else if (needsBattery) {
                        BackgroundPermissionUtils.openBatteryOptimizationSettings(context)
                    }
                }

                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 190.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (state.projects.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            NexoCard(
                                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 28.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Movie,
                                        contentDescription = stringResource(R.string.dubbing_home_empty_cd),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(36.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.dubbing_home_empty_title),
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = stringResource(R.string.dubbing_home_empty_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    } else {
                        items(state.projects, key = { it.id }) { project ->
                            ProjectCard(
                                project = project,
                                onOpen = { onOpenStudio(project.id) },
                                onDelete = { viewModel.onEvent(DubbingHomeUiEvent.DeleteProject(project.id)) },
                            )
                        }
                    }

                    if (needsBattery || needsNotif) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Spacer(Modifier.height(2.dp))
                            PermissionCard(
                                needsBattery = needsBattery,
                                needsNotification = needsNotif,
                                onEnableClick = onEnablePermissions,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun SourceLanguage.toShortLabelRes(): Int = when (this) {
    SourceLanguage.CHINESE -> R.string.dubbing_src_zh
    SourceLanguage.CANTONESE -> R.string.dubbing_src_yue
    SourceLanguage.ENGLISH -> R.string.dubbing_src_en
    SourceLanguage.JAPANESE -> R.string.dubbing_src_ja
    SourceLanguage.KOREAN -> R.string.dubbing_src_ko
    SourceLanguage.THAI -> R.string.dubbing_src_th
}

private fun missingModelNames(readiness: ModelReadiness): List<String> = buildList {
    if (!readiness.vadReady) add("VAD")
    if (!readiness.asrReady) add("ASR")
    if (!readiness.translationReady) add("LLM")
    if (!readiness.ttsReady) add("TTS")
}

private fun queryDisplayName(context: Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
    }.getOrNull()
