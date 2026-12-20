package com.nexo.transvideo.core.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.ui.theme.ChipColors
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme

@Composable
fun NexoCard(
    modifier: Modifier = Modifier,
    shape: Shape = NexoShapes.Card,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (onClick != null) {
        Surface(
            onClick = onClick,
            shape = shape,
            color = containerColor,
            border = border,
            modifier = modifier,
        ) {
            Column(
                modifier = Modifier.padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    } else {
        Surface(
            shape = shape,
            color = containerColor,
            border = border,
            modifier = modifier,
        ) {
            Column(
                modifier = Modifier.padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

@Composable
fun NexoChip(
    text: String,
    colors: ChipColors,
    modifier: Modifier = Modifier,
    leadingDotColor: Color? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
) {
    Surface(
        shape = NexoShapes.Pill,
        color = colors.container,
        contentColor = colors.content,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (leadingIcon != null) {
                leadingIcon()
            } else if (leadingDotColor != null) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(leadingDotColor),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = colors.content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun NexoRailItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = label,
    showLabel: Boolean = true,
) {
    val activeTint = MaterialTheme.colorScheme.primary
    val idleTint = MaterialTheme.colorScheme.onSurfaceVariant
    val tint = if (selected) activeTint else idleTint

    Surface(
        onClick = onClick,
        enabled = enabled,
        color = if (selected) activeTint.copy(alpha = 0.12f) else Color.Transparent,
        shape = NexoShapes.Control,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .width(52.dp)
            .padding(vertical = 2.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = if (showLabel) 8.dp else 10.dp, horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint.copy(alpha = if (enabled) 1f else 0.4f),
                modifier = Modifier.size(20.dp),
            )
            if (showLabel) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = tint.copy(alpha = if (enabled) 1f else 0.4f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun FitMeter(
    ratio: Float,
    fillColor: Color,
    label: String,
    percentText: String,
    modifier: Modifier = Modifier,
    barHeight: Dp = 6.dp,
) {
    val clamped = ratio.coerceIn(0f, 1f)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(barHeight)
                .clip(NexoShapes.Pill)
                .background(NexoTheme.colors.progressTrack),
        ) {
            if (clamped > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(clamped)
                        .height(barHeight)
                        .clip(NexoShapes.Pill)
                        .background(fillColor),
                )
            }
        }
        Text(
            text = percentText,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
fun NexoProgressBar(
    progress: Float,
    fillColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(NexoShapes.Pill)
            .background(NexoTheme.colors.progressTrack),
    ) {
        val clamped = progress.coerceIn(0f, 1f)
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped)
                    .height(height)
                    .clip(NexoShapes.Pill)
                    .background(fillColor),
            )
        }
    }
}

@Composable
fun NexoTopBar(
    title: String,
    subtitle: String? = null,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            navigationIcon()
            Spacer(Modifier.width(4.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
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
        }
        Spacer(Modifier.width(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(end = 8.dp),
        ) {
            actions()
        }
    }
}

@Composable
fun NexoBrandLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    cornerRadius: Dp = 10.dp,
    contentDescription: String? = null,
) {
    val palette = NexoTheme.colors
    val semanticsModifier = if (!contentDescription.isNullOrBlank()) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(semanticsModifier)
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(palette.accentGradientBrush()),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(size * 0.17f),
        ) {
            val w = this.size.width
            val h = this.size.height
            val markColor = palette.onPrimaryFill
            val barWidth = w * 0.088f
            val barRadius = CornerRadius(barWidth * 0.5f, barWidth * 0.5f)

            fun drawBar(centerXFraction: Float, heightFraction: Float) {
                val bh = h * heightFraction
                val x = w * centerXFraction - barWidth * 0.5f
                val y = (h - bh) * 0.5f
                drawRoundRect(
                    color = markColor,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, bh),
                    cornerRadius = barRadius,
                )
            }

            // Symmetric audio waveform bars framing the play prism
            drawBar(centerXFraction = 0.06f, heightFraction = 0.30f)
            drawBar(centerXFraction = 0.19f, heightFraction = 0.56f)
            drawBar(centerXFraction = 0.81f, heightFraction = 0.56f)
            drawBar(centerXFraction = 0.94f, heightFraction = 0.30f)

            // Hollow rounded play triangle
            val playLeft = w * 0.31f
            val playRight = w * 0.71f
            val playTop = h * 0.12f
            val playBottom = h * 0.88f
            val midY = h * 0.5f
            val outerCornerOffset = w * 0.06f

            val playPath = Path().apply {
                fillType = PathFillType.EvenOdd
                moveTo(playLeft + outerCornerOffset, playTop)
                lineTo(playRight - outerCornerOffset, midY - outerCornerOffset * 0.75f)
                quadraticTo(playRight, midY, playRight - outerCornerOffset, midY + outerCornerOffset * 0.75f)
                lineTo(playLeft + outerCornerOffset, playBottom)
                quadraticTo(playLeft, playBottom + outerCornerOffset * 0.25f, playLeft, playBottom - outerCornerOffset)
                lineTo(playLeft, playTop + outerCornerOffset)
                quadraticTo(playLeft, playTop - outerCornerOffset * 0.25f, playLeft + outerCornerOffset, playTop)
                close()

                // Inner cutout triangle
                val inLeft = w * 0.405f
                val inRight = w * 0.585f
                val inTop = h * 0.33f
                val inBottom = h * 0.67f
                moveTo(inLeft, inTop)
                lineTo(inLeft, inBottom)
                lineTo(inRight, midY)
                close()
            }
            drawPath(path = playPath, color = markColor)
        }
    }
}
