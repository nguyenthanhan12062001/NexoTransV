package com.nexo.transvideo.feature.dubbing.impl.workflow

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.transvideo.core.model.SavedWorkflowPreset
import com.nexo.transvideo.core.model.WorkflowOnlineProvider
import com.nexo.transvideo.core.model.WorkflowStageId
import com.nexo.transvideo.core.model.WorkflowTranslationMode
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoGradientButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.studio.sheets.StudioRightSheet
import java.util.Locale

@Composable
fun WorkflowSetupScreen(
    viewModel: WorkflowSetupViewModel,
    onBack: () -> Unit,
    onOpenModelsManager: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val palette = NexoTheme.colors

    var showSavePresetSheet by remember { mutableStateOf(false) }
    var showManagePresetsSheet by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<SavedWorkflowPreset?>(null) }

    BackHandler(onBack = onBack)

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is WorkflowSetupEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
                WorkflowSetupEffect.CloseScreen -> onBack()
            }
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("workflow_setup_screen"),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            val isPortrait = maxWidth < 600.dp || maxHeight > maxWidth
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Top bar + 1-tap Presets bar
                NexoCard(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val titleSection: @Composable (Modifier) -> Unit = { titleModifier ->
                        Row(
                            modifier = titleModifier,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.testTag("wf_back_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.dubbing_back_cd),
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.wf_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(R.string.wf_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (isPortrait) 2 else 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    val headerActions: @Composable () -> Unit = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (state.savedCustomPresets.isNotEmpty()) {
                                NexoTonalButton(
                                    onClick = { showManagePresetsSheet = true },
                                    shape = NexoShapes.Pill,
                                    modifier = Modifier.testTag("wf_manage_presets_button"),
                                ) {
                                    Icon(Icons.Default.Bookmarks, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = stringResource(R.string.wf_manage_presets_btn, state.savedCustomPresets.size),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            NexoTonalButton(
                                onClick = { showSavePresetSheet = true },
                                shape = NexoShapes.Pill,
                                containerColor = palette.primaryFill,
                                contentColor = palette.onPrimaryFill,
                                modifier = Modifier.testTag("wf_save_preset_button"),
                            ) {
                                Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    text = stringResource(R.string.wf_save_preset_btn),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (isPortrait) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            titleSection(Modifier.fillMaxWidth())
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                headerActions()
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            titleSection(Modifier.weight(1f))
                            headerActions()
                        }
                    }

                // Horizontal 1-tap Presets Strip (Built-in + Saved Custom Presets)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp)
                        .testTag("wf_presets_strip"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    state.savedCustomPresets.forEach { preset ->
                        FilterChip(
                            selected = state.activePresetId == preset.id,
                            onClick = { viewModel.onEvent(WorkflowSetupUiEvent.ApplyPreset(preset)) },
                            leadingIcon = {
                                Icon(Icons.Default.Bookmarks, contentDescription = null, modifier = Modifier.size(14.dp))
                            },
                            label = { Text(preset.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.testTag("wf_preset_${preset.id}"),
                        )
                    }
                    state.builtInPresets.forEach { preset ->
                        FilterChip(
                            selected = state.activePresetId == preset.id,
                            onClick = { viewModel.onEvent(WorkflowSetupUiEvent.ApplyPreset(preset)) },
                            label = { Text(preset.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.testTag("wf_preset_${preset.id}"),
                        )
                    }
                }
            }

                val draft = state.draft
                val stageItems = listOf(
                    StageNavItem(
                        id = WorkflowStageId.INPUT_SUBTITLE,
                        icon = Icons.Default.Subtitles,
                        title = stringResource(R.string.wf_stage1_title),
                        summary = buildString {
                            append(draft.sourceLanguage.displayNameVi)
                            if (draft.enableHardcodedSubtitleOcr) append(" · OCR")
                            if (draft.pauseAfterSubtitles) append(" · Tạm dừng")
                        },
                        isReady = state.preflight.stage1Ready,
                    ),
                    StageNavItem(
                        id = WorkflowStageId.TRANSLATION,
                        icon = Icons.Default.Translate,
                        title = stringResource(R.string.wf_stage2_title),
                        summary = when (draft.translationMode) {
                            WorkflowTranslationMode.ONLINE -> when (draft.onlineProvider) {
                                WorkflowOnlineProvider.KILO_FREE -> "Online · Kilo Free (${draft.kiloModelId})"
                                WorkflowOnlineProvider.GEMINI_API -> "Online · Gemini (${draft.geminiModelId})"
                            }
                            WorkflowTranslationMode.OFFLINE -> "Offline · GGUF cục bộ"
                            WorkflowTranslationMode.AUTO_SMART -> "Tự động thông minh"
                        },
                        isReady = state.preflight.stage2Ready,
                    ),
                    StageNavItem(
                        id = WorkflowStageId.VOICE_TTS,
                        icon = Icons.Default.RecordVoiceOver,
                        title = stringResource(R.string.wf_stage3_title),
                        summary = TtsVoiceCatalog.resolveDisplayLabel(
                            engineKind = draft.ttsEngineKind,
                            packId = draft.ttsPackId,
                            speakerId = draft.speakerId,
                            voiceKey = draft.voiceKey,
                            clonedNanoVoices = state.nanoClonedVoices,
                        ),
                        isReady = state.preflight.stage3Ready,
                    ),
                    StageNavItem(
                        id = WorkflowStageId.EXPORT_OUTPUT,
                        icon = Icons.Default.FileUpload,
                        title = stringResource(R.string.wf_stage4_title),
                        summary = when {
                            draft.exportSrt && draft.exportSrtBilingual -> "MP4 + SRT song ngữ"
                            draft.exportSrt -> "MP4 + SRT Tiếng Việt"
                            else -> "Chỉ xuất video MP4"
                        },
                        isReady = state.preflight.stage4Ready,
                    ),
                )

                val stageTabCard: @Composable (StageNavItem, Boolean) -> Unit = { item, compact ->
                    val active = state.activeStage == item.id
                    Surface(
                        shape = NexoShapes.Card,
                        color = if (active) {
                            palette.activeChip.container.copy(alpha = 0.7f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            width = if (active) 1.5.dp else 1.dp,
                            color = if (active) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                        modifier = (if (compact) {
                            Modifier
                                .widthIn(min = 138.dp, max = 188.dp)
                                .heightIn(min = 48.dp)
                        } else {
                            Modifier.fillMaxWidth()
                        })
                            .clickable { viewModel.onEvent(WorkflowSetupUiEvent.SelectStage(item.id)) }
                            .testTag("wf_stage_tab_${item.id.name.lowercase(Locale.US)}"),
                    ) {
                        Row(
                            modifier = (if (compact) Modifier else Modifier.fillMaxWidth())
                                .padding(horizontal = 12.dp, vertical = if (compact) 10.dp else 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(if (compact) 18.dp else 20.dp),
                            )
                            Column(
                                modifier = if (compact) Modifier else Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = !compact,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = item.summary,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (compact) 1 else 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(if (item.isReady) palette.fits else palette.tight),
                            )
                        }
                    }
                }

                val activeStageDetail: @Composable (Modifier) -> Unit = { detailModifier ->
                    Column(
                        modifier = detailModifier.verticalScroll(rememberScrollState()),
                    ) {
                        when (state.activeStage) {
                            WorkflowStageId.INPUT_SUBTITLE -> WorkflowStage1InputContent(
                                state = state,
                                onEvent = viewModel::onEvent,
                                onOpenModelsManager = onOpenModelsManager,
                            )
                            WorkflowStageId.TRANSLATION -> WorkflowStage2TranslationContent(
                                state = state,
                                onEvent = viewModel::onEvent,
                                onOpenModelsManager = onOpenModelsManager,
                            )
                            WorkflowStageId.VOICE_TTS -> WorkflowStage3VoiceContent(
                                state = state,
                                onEvent = viewModel::onEvent,
                                onOpenModelsManager = onOpenModelsManager,
                            )
                            WorkflowStageId.EXPORT_OUTPUT -> WorkflowStage4ExportContent(
                                state = state,
                                onEvent = viewModel::onEvent,
                            )
                        }
                    }
                }

                val preflightFooter: @Composable () -> Unit = {
                    NexoCard(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("wf_preflight_footer"),
                    ) {
                        val statusIcon: @Composable () -> Unit = {
                            Icon(
                                imageVector = if (state.preflight.isAllReady) {
                                    Icons.Default.CheckCircle
                                } else {
                                    Icons.Default.WarningAmber
                                },
                                contentDescription = null,
                                tint = if (state.preflight.isAllReady) palette.fits else palette.tight,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        val statusText: @Composable (Modifier) -> Unit = { textModifier ->
                            Text(
                                text = if (state.preflight.isAllReady) {
                                    stringResource(R.string.wf_preflight_ready)
                                } else {
                                    stringResource(
                                        R.string.wf_preflight_missing,
                                        state.preflight.missingItems.joinToString(", "),
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = if (isPortrait) 3 else 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = textModifier.testTag("wf_preflight_status_text"),
                            )
                        }

                        if (isPortrait) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    statusIcon()
                                    statusText(Modifier.weight(1f))
                                }
                                if (!state.preflight.isAllReady) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        NexoTonalButton(
                                            onClick = onOpenModelsManager,
                                            shape = NexoShapes.Control,
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("wf_footer_models_btn"),
                                        ) {
                                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Text(
                                                text = stringResource(R.string.wf_open_models_hub),
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        NexoTonalButton(
                                            onClick = { viewModel.onEvent(WorkflowSetupUiEvent.SaveAsDefault) },
                                            shape = NexoShapes.Control,
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("wf_save_default_button"),
                                        ) {
                                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Text(
                                                text = stringResource(R.string.wf_save_default_btn),
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    NexoGradientButton(
                                        onClick = { viewModel.onEvent(WorkflowSetupUiEvent.ApplyAndFinish) },
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("wf_apply_button"),
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (state.projectId != null) R.string.wf_apply_project_btn
                                                else R.string.wf_apply_default_btn
                                            ),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        NexoTonalButton(
                                            onClick = { viewModel.onEvent(WorkflowSetupUiEvent.SaveAsDefault) },
                                            shape = NexoShapes.Control,
                                            modifier = Modifier.testTag("wf_save_default_button"),
                                        ) {
                                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Text(
                                                text = stringResource(R.string.wf_save_default_btn),
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        NexoGradientButton(
                                            onClick = { viewModel.onEvent(WorkflowSetupUiEvent.ApplyAndFinish) },
                                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("wf_apply_button"),
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    if (state.projectId != null) R.string.wf_apply_project_btn
                                                    else R.string.wf_apply_default_btn
                                                ),
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                statusIcon()
                                statusText(Modifier.weight(1f))
                                if (!state.preflight.isAllReady) {
                                    NexoTonalButton(
                                        onClick = onOpenModelsManager,
                                        shape = NexoShapes.Control,
                                        modifier = Modifier.testTag("wf_footer_models_btn"),
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Text(
                                            text = stringResource(R.string.wf_open_models_hub),
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                                NexoTonalButton(
                                    onClick = { viewModel.onEvent(WorkflowSetupUiEvent.SaveAsDefault) },
                                    shape = NexoShapes.Control,
                                    modifier = Modifier.testTag("wf_save_default_button"),
                                ) {
                                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = stringResource(R.string.wf_save_default_btn),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                NexoGradientButton(
                                    onClick = { viewModel.onEvent(WorkflowSetupUiEvent.ApplyAndFinish) },
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                                    modifier = Modifier.testTag("wf_apply_button"),
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (state.projectId != null) R.string.wf_apply_project_btn
                                            else R.string.wf_apply_default_btn
                                        ),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                }

                if (isPortrait) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .testTag("wf_stage_stepper"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            stageItems.forEach { item ->
                                stageTabCard(item, true)
                            }
                        }
                        activeStageDetail(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                        preflightFooter()
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(0.34f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .testTag("wf_stage_stepper"),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            stageItems.forEach { item ->
                                stageTabCard(item, false)
                            }
                        }
                        Column(
                            modifier = Modifier
                                .weight(0.66f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            activeStageDetail(
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            )
                            preflightFooter()
                        }
                    }
                }
            }
        }
    }

    // Save Custom Workflow Preset right sheet
    if (showSavePresetSheet) {
        SaveWorkflowPresetSheet(
            onDismiss = { showSavePresetSheet = false },
            onConfirm = { name, desc ->
                showSavePresetSheet = false
                viewModel.onEvent(WorkflowSetupUiEvent.SaveCustomPreset(name, desc))
            },
        )
    }

    // Manage Saved Custom Workflow Presets right sheet
    if (showManagePresetsSheet) {
        ManageWorkflowPresetsSheet(
            presets = state.savedCustomPresets,
            onDismiss = { showManagePresetsSheet = false },
            onApply = { preset ->
                showManagePresetsSheet = false
                viewModel.onEvent(WorkflowSetupUiEvent.ApplyPreset(preset))
            },
            onRenameRequest = { preset ->
                showManagePresetsSheet = false
                renameTarget = preset
            },
            onDelete = { presetId ->
                viewModel.onEvent(WorkflowSetupUiEvent.DeleteCustomPreset(presetId))
            },
        )
    }

    // Rename Preset right sheet
    renameTarget?.let { target ->
        RenameWorkflowPresetSheet(
            preset = target,
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                renameTarget = null
                viewModel.onEvent(WorkflowSetupUiEvent.RenameCustomPreset(target.id, newName))
            },
        )
    }
}

private data class StageNavItem(
    val id: WorkflowStageId,
    val icon: ImageVector,
    val title: String,
    val summary: String,
    val isReady: Boolean,
)

@Composable
private fun SaveWorkflowPresetSheet(
    onDismiss: () -> Unit,
    onConfirm: (name: String, description: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    StudioRightSheet(
        title = stringResource(R.string.wf_save_preset_sheet_title),
        sheetTestTag = "wf_save_preset_sheet",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dubbing_cancel)) }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { onConfirm(name, description) },
                enabled = name.isNotBlank(),
                modifier = Modifier.testTag("wf_save_preset_confirm_btn"),
            ) {
                Text(stringResource(R.string.wf_save_preset_btn))
            }
        },
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { if (it.length <= 48) name = it },
            label = { Text(stringResource(R.string.wf_save_preset_name_label)) },
            placeholder = { Text(stringResource(R.string.wf_save_preset_name_hint)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("wf_save_preset_name_input"),
        )
        OutlinedTextField(
            value = description,
            onValueChange = { if (it.length <= 120) description = it },
            label = { Text(stringResource(R.string.wf_save_preset_desc_label)) },
            minLines = 2,
            maxLines = 3,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("wf_save_preset_desc_input"),
        )
    }
}

@Composable
private fun ManageWorkflowPresetsSheet(
    presets: List<SavedWorkflowPreset>,
    onDismiss: () -> Unit,
    onApply: (SavedWorkflowPreset) -> Unit,
    onRenameRequest: (SavedWorkflowPreset) -> Unit,
    onDelete: (String) -> Unit,
) {
    StudioRightSheet(
        title = stringResource(R.string.wf_manage_presets_sheet_title),
        sheetTestTag = "wf_manage_presets_sheet",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        },
    ) {
        if (presets.isEmpty()) {
            Text(
                text = stringResource(R.string.wf_manage_presets_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            presets.forEach { preset ->
                Surface(
                    shape = NexoShapes.Control,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onApply(preset) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = preset.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (preset.description.isNotBlank()) {
                                Text(
                                    text = preset.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(
                            onClick = { onRenameRequest(preset) },
                            modifier = Modifier.testTag("wf_rename_preset_${preset.id}"),
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = "Đổi tên ${preset.name}")
                        }
                        IconButton(
                            onClick = { onDelete(preset.id) },
                            modifier = Modifier.testTag("wf_delete_preset_${preset.id}"),
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Xóa ${preset.name}")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenameWorkflowPresetSheet(
    preset: SavedWorkflowPreset,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(preset.id) { mutableStateOf(preset.name) }
    StudioRightSheet(
        title = stringResource(R.string.wf_rename_preset_title),
        sheetTestTag = "wf_rename_preset_sheet",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dubbing_cancel)) }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
                modifier = Modifier.testTag("wf_rename_preset_confirm_btn"),
            ) {
                Text("Lưu tên")
            }
        },
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { if (it.length <= 48) name = it },
            label = { Text(stringResource(R.string.wf_save_preset_name_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("wf_rename_preset_input"),
        )
    }
}
