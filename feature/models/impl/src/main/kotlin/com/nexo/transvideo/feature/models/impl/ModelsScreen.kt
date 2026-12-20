package com.nexo.transvideo.feature.models.impl

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.transvideo.core.model.ModelCategory
import com.nexo.transvideo.core.model.ModelInstallState
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoChip
import com.nexo.transvideo.core.ui.components.NexoGradientButton
import com.nexo.transvideo.core.ui.components.NexoProgressBar
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme

@Composable
fun ModelsScreen(
    viewModel: ModelsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val palette = NexoTheme.colors
    var pendingImportPackId by remember { mutableStateOf<String?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val packId = pendingImportPackId
        pendingImportPackId = null
        if (packId != null && uris.isNotEmpty()) {
            viewModel.onEvent(
                ModelsUiEvent.ImportLocalFiles(
                    packId = packId,
                    uriStrings = uris.map { it.toString() },
                )
            )
        }
    }

    LaunchedEffect(viewModel, context) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is ModelsEffect.ShowResourceMessage -> snackbarHostState.showSnackbar(context.getString(effect.resId))
                is ModelsEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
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
        val headerSection: @Composable () -> Unit = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("models_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.models_back_cd),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.models_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    NexoChip(
                        text = stringResource(
                            if (state.readiness.isAllReady) R.string.models_ready else R.string.models_need_download
                        ),
                        colors = if (state.readiness.isAllReady) palette.fitsChip else palette.tightChip,
                        leadingDotColor = if (state.readiness.isAllReady) palette.fits else palette.tight,
                    )
                }
            }
        }

        val hardwareCard: @Composable (Boolean) -> Unit = { compact ->
            NexoCard(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                contentPadding = PaddingValues(
                    horizontal = 12.dp,
                    vertical = if (compact) 8.dp else 12.dp,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (compact) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Memory,
                            contentDescription = stringResource(R.string.models_hw_cd),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = buildString {
                                append(
                                    stringResource(
                                        R.string.models_hw_cpu,
                                        state.hardware.bigCores,
                                        state.hardware.totalCores,
                                        state.hardware.recommendedThreads,
                                    )
                                )
                                append(" · ")
                                append(
                                    if (state.hardware.gpuSupported) {
                                        stringResource(R.string.models_hw_gpu, state.hardware.gpuName)
                                    } else {
                                        stringResource(R.string.models_hw_no_gpu)
                                    }
                                )
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Memory,
                            contentDescription = stringResource(R.string.models_hw_cd),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.models_hw_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.models_hw_cpu,
                            state.hardware.bigCores,
                            state.hardware.totalCores,
                            state.hardware.recommendedThreads,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = if (state.hardware.gpuSupported) {
                            stringResource(R.string.models_hw_gpu, state.hardware.gpuName)
                        } else {
                            stringResource(R.string.models_hw_no_gpu)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        val categoryItem: @Composable (ModelCategory, Boolean) -> Unit = { category, compact ->
            val selected = state.selectedCategory == category
            val readyForCat = state.packs.any {
                it.category == category && it.installState == ModelInstallState.INSTALLED
            }
            val label = stringResource(category.toLabelRes())
            Surface(
                onClick = { viewModel.onEvent(ModelsUiEvent.SelectCategory(category)) },
                shape = NexoShapes.Control,
                color = if (selected) {
                    palette.activeChip.container
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
                modifier = (if (compact) Modifier.heightIn(min = 48.dp) else Modifier.fillMaxWidth())
                    .testTag("category_${category.name.lowercase()}"),
            ) {
                Row(
                    modifier = (if (compact) Modifier else Modifier.fillMaxWidth())
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (compact) Arrangement.spacedBy(8.dp) else Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = if (compact) Modifier else Modifier.weight(1f),
                    ) {
                        val iconTint = if (selected) palette.activeChip.content else MaterialTheme.colorScheme.onSurfaceVariant
                        Icon(
                            imageVector = when (category) {
                                ModelCategory.VAD -> Icons.Default.GraphicEq
                                ModelCategory.VOCAL_SEPARATION -> Icons.Default.GraphicEq
                                ModelCategory.ASR -> Icons.Default.RecordVoiceOver
                                ModelCategory.DIARIZATION -> Icons.Default.Groups
                                ModelCategory.TRANSLATION -> Icons.Default.Translate
                                ModelCategory.TTS -> Icons.Default.RecordVoiceOver
                                ModelCategory.OCR -> Icons.Default.Description
                            },
                            contentDescription = label,
                            tint = iconTint,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) palette.activeChip.content else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = !compact,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (readyForCat) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = stringResource(R.string.models_installed_cd),
                            tint = palette.fits,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        val packListArea: @Composable (Modifier) -> Unit = { listModifier ->
            if (state.filteredPacks.isEmpty()) {
                Box(
                    modifier = listModifier,
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.models_empty_category),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = listModifier.testTag("models_pack_list"),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.filteredPacks, key = { it.id }) { pack ->
                        ModelPackCard(
                            pack = pack,
                            onDownload = { viewModel.onEvent(ModelsUiEvent.DownloadPack(pack.id)) },
                            onImportLocal = {
                                pendingImportPackId = pack.id
                                importLauncher.launch(arrayOf("*/*"))
                            },
                            onCancel = { viewModel.onEvent(ModelsUiEvent.CancelDownload(pack.id)) },
                            onDelete = { viewModel.onEvent(ModelsUiEvent.DeletePack(pack.id)) },
                        )
                    }
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            val isPortrait = maxWidth < 600.dp || maxHeight > maxWidth
            if (isPortrait) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    headerSection()
                    hardwareCard(true)
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(ModelCategory.entries) { category ->
                            categoryItem(category, true)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    packListArea(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.36f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        headerSection()
                        hardwareCard(false)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            items(ModelCategory.entries) { category ->
                                categoryItem(category, false)
                            }
                        }
                    }
                    packListArea(
                        Modifier
                            .weight(0.64f)
                            .fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelPackCard(
    pack: ModelPack,
    onDownload: () -> Unit,
    onImportLocal: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = NexoTheme.colors
    val isInstalled = pack.installState == ModelInstallState.INSTALLED

    NexoCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentPadding = PaddingValues(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("model_card_${pack.id}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = pack.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = pack.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            NexoChip(
                text = "${pack.sizeMb} MB",
                colors = if (isInstalled) palette.fitsChip else palette.mutedChip,
                leadingDotColor = if (isInstalled) palette.fits else null,
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    R.string.models_languages,
                    pack.supportedLanguages.joinToString(", ") { it.code.uppercase() },
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (pack.recommendedForLowRam) {
                NexoChip(
                    text = stringResource(R.string.models_low_ram_badge),
                    colors = palette.activeChip,
                )
            }
        }

        if (pack.installState == ModelInstallState.DOWNLOADING) {
            NexoProgressBar(
                progress = pack.downloadProgress,
                fillColor = MaterialTheme.colorScheme.primary,
                height = 4.dp,
            )
        }

        pack.errorMessage?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.bodySmall,
                color = palette.overflowChip.content,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (pack.installState) {
                ModelInstallState.NOT_INSTALLED, ModelInstallState.ERROR -> {
                    if (pack.requiresLocalImport) {
                        NexoGradientButton(
                            onClick = onImportLocal,
                            shape = NexoShapes.Pill,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            modifier = Modifier.testTag("import_${pack.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = stringResource(R.string.models_import_cd),
                                modifier = Modifier.size(18.dp),
                            )
                            Text(stringResource(R.string.models_import_local))
                        }
                    } else {
                        NexoGradientButton(
                            onClick = onDownload,
                            shape = NexoShapes.Pill,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            modifier = Modifier.testTag("download_${pack.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudDownload,
                                contentDescription = stringResource(R.string.models_download_cd),
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                stringResource(
                                    if (pack.installState == ModelInstallState.ERROR) R.string.models_retry else R.string.models_download
                                )
                            )
                        }
                    }
                }
                ModelInstallState.DOWNLOADING -> {
                    NexoTonalButton(
                        onClick = onCancel,
                        shape = NexoShapes.Control,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.testTag("cancel_${pack.id}"),
                    ) {
                        Text(stringResource(R.string.models_cancel_progress, (pack.downloadProgress * 100).toInt()))
                    }
                }
                ModelInstallState.INSTALLED -> {
                    NexoTonalButton(
                        onClick = onDelete,
                        shape = NexoShapes.Control,
                        containerColor = palette.overflowChip.container,
                        contentColor = palette.overflowChip.content,
                        modifier = Modifier.testTag("delete_${pack.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = stringResource(R.string.models_delete_cd),
                            modifier = Modifier.size(18.dp),
                        )
                        Text(stringResource(R.string.models_delete_size, pack.sizeMb))
                    }
                }
            }
        }
    }
}

@StringRes
private fun ModelCategory.toLabelRes(): Int = when (this) {
    ModelCategory.VAD -> R.string.models_cat_vad
    ModelCategory.VOCAL_SEPARATION -> R.string.models_cat_vocal_sep
    ModelCategory.ASR -> R.string.models_cat_asr
    ModelCategory.DIARIZATION -> R.string.models_cat_diarization
    ModelCategory.TRANSLATION -> R.string.models_cat_translation
    ModelCategory.TTS -> R.string.models_cat_tts
    ModelCategory.OCR -> R.string.models_cat_ocr
}
