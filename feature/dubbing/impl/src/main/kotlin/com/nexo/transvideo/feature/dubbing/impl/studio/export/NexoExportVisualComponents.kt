package com.nexo.transvideo.feature.dubbing.impl.studio.export

import android.graphics.BitmapFactory
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.media.edit.EditEngineKind
import com.nexo.transvideo.core.media.edit.ExportCapabilityReport
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.ui.components.NexoBrandLogoBadge
import com.nexo.transvideo.core.ui.components.NexoGradientButton
import com.nexo.transvideo.core.ui.components.NexoProgressBar
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class NexoBentoTokens(
    val isDark: Boolean,
    val bgBase: Color,
    val cardBg: Color,
    val elevatedBg: Color,
    val hairlineBorder: Color,
    val violet: Color = Color(0xFF7C5CFF),
    val teal: Color = Color(0xFF2DD4BF),
    val cyan: Color = Color(0xFF2DE2E6),
    val amber: Color = Color(0xFFF59E0B),
) {
    val brandBrush: Brush
        get() = Brush.linearGradient(listOf(cyan, violet))

    val cardGradientBrush: Brush
        get() = Brush.linearGradient(
            if (isDark) {
                listOf(Color(0xFF1A2032), Color(0xFF141824))
            } else {
                listOf(Color(0xFFF8FAFF), Color(0xFFFFFFFF))
            },
        )
}

internal fun nexoBentoTokens(isDark: Boolean): NexoBentoTokens = NexoBentoTokens(
    isDark = isDark,
    bgBase = if (isDark) Color(0xFF0D1017) else Color(0xFFF4F6FB),
    cardBg = if (isDark) Color(0xFF161B26) else Color(0xFFFFFFFF),
    elevatedBg = if (isDark) Color(0xFF1D2433) else Color(0xFFEDF1F7),
    hairlineBorder = if (isDark) Color(0xFF283145) else Color(0xFFD5DCE8),
)

@Composable
internal fun NexoExportTopBar(
    projectTitle: String,
    engineKind: EditEngineKind,
    tokens: NexoBentoTokens,
    canClose: Boolean,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        IconButton(
            onClick = onBack,
            enabled = canClose,
            modifier = Modifier.testTag("export_screen_back_button"),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.nexo_export_back_cd),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        NexoBrandLogoBadge(
            size = 32.dp,
            cornerRadius = 9.dp,
            contentDescription = stringResource(R.string.nexo_export_studio_title),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.nexo_export_studio_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = projectTitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val isNative = engineKind == EditEngineKind.NATIVE
        val chipColor = if (isNative) tokens.teal else tokens.amber
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .clip(NexoShapes.Pill)
                .background(tokens.cardBg)
                .border(1.dp, chipColor.copy(alpha = 0.45f), NexoShapes.Pill)
                .padding(horizontal = 10.dp, vertical = 5.dp)
                .testTag("export_engine_badge"),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(chipColor),
            )
            Text(
                text = stringResource(
                    if (isNative) R.string.nexo_export_engine_native else R.string.nexo_export_engine_media3
                ),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                ),
                color = chipColor,
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NexoExportHeroCard(
    project: DubbingProject,
    metrics: NexoExportMetrics,
    coverThumbPath: String?,
    isRendering: Boolean,
    isCompleted: Boolean,
    progressFraction: Float,
    tokens: NexoBentoTokens,
    modifier: Modifier = Modifier,
) {
    val thumbBitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null,
        key1 = coverThumbPath,
    ) {
        value = withContext(Dispatchers.IO) {
            coverThumbPath
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
                ?.takeIf { it.exists() }
                ?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath)?.asImageBitmap() }.getOrNull() }
        }
    }

    val animatedProgress by animateFloatAsState(
        targetValue = progressFraction.coerceIn(0f, 1f),
        animationSpec = tween(250),
        label = "nexo_hero_progress",
    )

    val sweepTransition = rememberInfiniteTransition(label = "nexo_hero_sweep")
    val sweepFrac by sweepTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweep_frac",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(tokens.cardGradientBrush)
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    listOf(
                        tokens.cyan.copy(alpha = 0.45f),
                        tokens.violet.copy(alpha = 0.45f),
                    ),
                ),
                shape = RoundedCornerShape(24.dp),
            )
            .padding(16.dp)
            .testTag("export_hero_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Branded Preview Cover Stage
            Box(
                modifier = Modifier
                    .size(width = 104.dp, height = 128.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF0A0D14))
                    .border(1.dp, tokens.hairlineBorder, RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (thumbBitmap != null) {
                    Image(
                        bitmap = thumbBitmap!!,
                        contentDescription = project.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    NexoBrandLogoBadge(size = 44.dp, cornerRadius = 13.dp)
                }

                if (isRendering) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.56f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.size(64.dp)) {
                            val stroke = 5.dp.toPx()
                            drawArc(
                                color = Color.White.copy(alpha = 0.16f),
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = Stroke(width = stroke),
                            )
                            drawArc(
                                brush = Brush.sweepGradient(listOf(tokens.cyan, tokens.violet, tokens.cyan)),
                                startAngle = -90f,
                                sweepAngle = (animatedProgress * 360f).coerceAtLeast(12f),
                                useCenter = false,
                                style = Stroke(width = stroke, cap = StrokeCap.Round),
                            )
                        }
                        Text(
                            text = "${(animatedProgress * 100).toInt()}%",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = Color.White,
                        )
                    }
                    // Subtle top shimmer beam
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val y = size.height * sweepFrac
                        drawRect(
                            brush = Brush.verticalGradient(
                                listOf(Color.Transparent, tokens.cyan.copy(alpha = 0.25f), Color.Transparent),
                                startY = (y - 24f).coerceAtLeast(0f),
                                endY = (y + 24f).coerceAtMost(size.height),
                            ),
                            topLeft = Offset(0f, (y - 24f).coerceAtLeast(0f)),
                            size = Size(size.width, 48f),
                        )
                    }
                } else if (isCompleted) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.44f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(tokens.brandBrush),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = Color(0xFF05161A),
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }

                // Aspect pill in corner
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = metrics.aspectLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = tokens.cyan,
                    )
                }
            }

            // Right Specs Showcase
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = when {
                        isCompleted -> stringResource(R.string.nexo_export_done_title)
                        isRendering -> stringResource(R.string.nexo_export_rendering_title)
                        else -> project.title
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.nexo_export_hero_ready_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ExportSpecTag(metrics.resolutionLabel, tokens.cyan, tokens.elevatedBg)
                    ExportSpecTag(metrics.fpsLabel, tokens.violet, tokens.elevatedBg)
                    ExportSpecTag(project.exportConfig.codec.name, tokens.teal, tokens.elevatedBg)
                    ExportSpecTag(project.exportConfig.container.name, MaterialTheme.colorScheme.onSurfaceVariant, tokens.elevatedBg)
                }

                // Telemetry row: Duration + Bitrate + Estimated / Actual Size
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(tokens.elevatedBg)
                        .border(1.dp, tokens.hairlineBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.nexo_export_est_size_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val sizeText = if (isCompleted && metrics.actualFileSizeMb != null) {
                            stringResource(R.string.nexo_export_actual_size_value, metrics.actualFileSizeMb)
                        } else {
                            stringResource(R.string.nexo_export_est_size_value, metrics.estimatedSizeMb)
                        }
                        Text(
                            text = sizeText,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = tokens.teal,
                            modifier = Modifier.testTag("export_estimated_size_text"),
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = NexoExportEstimator.formatDuration(metrics.durationMs),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.nexo_export_bitrate_value, metrics.bitrateMbps),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportSpecTag(
    label: String,
    accent: Color,
    bg: Color,
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
        ),
        color = accent,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
internal fun NexoExportReadinessBanner(
    report: ExportCapabilityReport,
    tokens: NexoBentoTokens,
) {
    val hasWarn = report.hasWarnings
    val accent = if (hasWarn) tokens.amber else tokens.teal
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(tokens.cardBg)
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(12.dp)
            .testTag("export_readiness_card"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (hasWarn) Icons.Default.WarningAmber else Icons.Default.Verified,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
            val engineStr = stringResource(
                if (report.engine == EditEngineKind.NATIVE) R.string.nexo_export_engine_native
                else R.string.nexo_export_engine_media3
            )
            Text(
                text = if (hasWarn) {
                    stringResource(R.string.nexo_export_readiness_warn, report.warnings.size, engineStr)
                } else {
                    stringResource(R.string.nexo_export_readiness_ok)
                },
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (hasWarn) {
            report.warnings.take(3).forEach { w ->
                Text(
                    text = "• ${w.detail}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun NexoRenderProgressPanel(
    progress: PipelineProgress,
    tokens: NexoBentoTokens,
    onMinimize: () -> Unit,
    onCancel: () -> Unit,
) {
    var nowMs by remember(progress.startedAtEpochMs) {
        mutableLongStateOf(
            if (progress.startedAtEpochMs > 0L) maxOf(System.currentTimeMillis(), progress.startedAtEpochMs) else 0L
        )
    }
    LaunchedEffect(progress.startedAtEpochMs) {
        if (progress.startedAtEpochMs <= 0L) return@LaunchedEffect
        while (true) {
            nowMs = maxOf(System.currentTimeMillis(), progress.startedAtEpochMs)
            delay(1_000L)
        }
    }

    val animatedFraction by animateFloatAsState(
        targetValue = progress.fraction.coerceIn(0f, 1f),
        animationSpec = tween(260),
        label = "nexo_render_fraction",
    )

    val pulseTransition = rememberInfiniteTransition(label = "nexo_badge_pulse")
    val haloAlpha by pulseTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.75f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "halo_alpha",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(tokens.cardBg)
            .border(1.dp, tokens.hairlineBorder, RoundedCornerShape(20.dp))
            .padding(16.dp)
            .testTag("nexo_render_progress_panel"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, tokens.cyan.copy(alpha = haloAlpha), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                NexoBrandLogoBadge(size = 32.dp, cornerRadius = 9.dp)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = progress.message.ifBlank { stringResource(R.string.dubbing_edit_export_progress) },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.nexo_export_rendering_keep_open),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "${(animatedFraction * 100).toInt()}%",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                ),
                color = tokens.cyan,
            )
        }

        NexoProgressBar(
            progress = animatedFraction,
            fillColor = tokens.cyan,
            height = 7.dp,
        )

        if (progress.startedAtEpochMs > 0L && nowMs >= progress.startedAtEpochMs) {
            val elapsedMs = (nowMs - progress.startedAtEpochMs).coerceAtLeast(0L)
            val etaMs = if (animatedFraction in 0.05f..0.98f && elapsedMs >= 2_000L) {
                ((elapsedMs / animatedFraction) - elapsedMs).toLong().coerceIn(1_000L, 3_600_000L)
            } else null

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.dubbing_progress_elapsed, NexoExportEstimator.formatDuration(elapsedMs)),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (etaMs != null) {
                    Text(
                        text = stringResource(R.string.dubbing_progress_eta, NexoExportEstimator.formatDuration(etaMs)),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = tokens.teal,
                    )
                }
            }
        }

        if (progress.recentLogs.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 120.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.elevatedBg)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                progress.recentLogs.take(3).forEach { log ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = log.title,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (log.badge.isNotBlank()) {
                            Text(
                                text = log.badge,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = tokens.teal,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NexoTonalButton(
                onClick = onMinimize,
                shape = RoundedCornerShape(14.dp),
                containerColor = tokens.elevatedBg,
                modifier = Modifier
                    .weight(1f)
                    .testTag("export_screen_minimize_button"),
            ) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.dubbing_progress_minimize), maxLines = 1)
            }
            NexoTonalButton(
                onClick = onCancel,
                shape = RoundedCornerShape(14.dp),
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
                    .weight(1f)
                    .testTag("export_screen_cancel_button"),
            ) {
                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.dubbing_cancel), maxLines = 1)
            }
        }
    }
}

@Composable
internal fun NexoExportCompletedPanel(
    exportedGalleryUri: String?,
    hasSegments: Boolean,
    tokens: NexoBentoTokens,
    onShareVideo: () -> Unit,
    onSaveGallery: () -> Unit,
    onShareSrt: () -> Unit,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(tokens.cardBg)
            .border(1.dp, tokens.teal.copy(alpha = 0.5f), RoundedCornerShape(24.dp))
            .padding(20.dp)
            .testTag("nexo_export_completed_panel"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, tokens.brandBrush, CircleShape),
            )
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(tokens.brandBrush),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = Color(0xFF05161A),
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Text(
            text = stringResource(R.string.nexo_export_done_title),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            textAlign = TextAlign.Center,
        )
        Text(
            text = if (!exportedGalleryUri.isNullOrBlank()) {
                stringResource(R.string.nexo_export_done_gallery_saved)
            } else {
                stringResource(R.string.nexo_export_done_ready_local)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        NexoGradientButton(
            onClick = onShareVideo,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("export_screen_share_video_button"),
        ) {
            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.dubbing_export_share_video), maxLines = 1)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NexoTonalButton(
                onClick = onSaveGallery,
                shape = RoundedCornerShape(14.dp),
                containerColor = tokens.elevatedBg,
                modifier = Modifier
                    .weight(1f)
                    .testTag("export_screen_save_gallery_button"),
            ) {
                Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.dubbing_export_save_video), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (hasSegments) {
                NexoTonalButton(
                    onClick = onShareSrt,
                    shape = RoundedCornerShape(14.dp),
                    containerColor = tokens.elevatedBg,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("export_screen_share_srt_button"),
                ) {
                    Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.dubbing_export_share_srt), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        NexoTonalButton(
            onClick = onDone,
            shape = RoundedCornerShape(14.dp),
            containerColor = tokens.elevatedBg,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("export_screen_done_button"),
        ) {
            Text(stringResource(R.string.nexo_export_done_action_done), maxLines = 1)
        }
    }
}

@Composable
internal fun BentoCardHeader(
    title: String,
    icon: ImageVector,
    gradientColors: List<Color>,
    trailingBadge: String? = null,
    tokens: NexoBentoTokens,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Brush.linearGradient(gradientColors)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!trailingBadge.isNullOrBlank()) {
            Text(
                text = trailingBadge,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                ),
                color = tokens.teal,
                maxLines = 1,
            )
        }
    }
}
