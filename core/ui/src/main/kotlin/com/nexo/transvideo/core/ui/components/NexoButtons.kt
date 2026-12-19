package com.nexo.transvideo.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme

@Composable
fun NexoGradientButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    shape: Shape = NexoShapes.Pill,
    minHeight: Dp = 48.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val palette = NexoTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val active = enabled && !loading

    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = minHeight)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(palette.accentGradientBrush())
            .clickable(
                enabled = active,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(color = palette.onPrimaryFill),
                onClick = onClick,
            )
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides palette.onPrimaryFill) {
            ProvideTextStyle(
                value = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.Bold,
                    color = palette.onPrimaryFill,
                )
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = palette.onPrimaryFill,
                        )
                    }
                    content()
                }
            }
        }
    }
}

@Composable
fun NexoTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = NexoShapes.Pill,
    minHeight: Dp = 48.dp,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    content: @Composable RowScope.() -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        color = containerColor.copy(alpha = if (enabled) 1f else 0.45f),
        contentColor = contentColor.copy(alpha = if (enabled) 1f else 0.55f),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = minHeight),
    ) {
        ProvideTextStyle(
            value = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
        ) {
            Row(
                modifier = Modifier.padding(contentPadding),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

@Composable
fun NexoPrimaryFillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    shape: Shape = NexoShapes.Control,
    minHeight: Dp = 48.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val palette = NexoTheme.colors
    Surface(
        onClick = onClick,
        enabled = enabled && !loading,
        shape = shape,
        color = palette.primaryFill.copy(alpha = if (enabled) 1f else 0.45f),
        contentColor = palette.onPrimaryFill,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = minHeight),
    ) {
        ProvideTextStyle(
            value = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.Bold,
                color = palette.onPrimaryFill,
            )
        ) {
            Row(
                modifier = Modifier.padding(contentPadding),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = palette.onPrimaryFill,
                    )
                }
                content()
            }
        }
    }
}
