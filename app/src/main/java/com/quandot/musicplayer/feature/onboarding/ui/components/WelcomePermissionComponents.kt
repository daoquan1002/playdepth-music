/**
 * WelcomePermissionComponents — Interactive scan-mode and permission cards, settings redirect reason enums,
 * and draw-phase color-animated text/icon wrappers.
 */
package com.quandot.musicplayer.feature.onboarding.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.feature.onboarding.ui.WelcomeScreen

// ═══ Constants & Enums ═══
internal const val COLOR_ANIM_DURATION_MS: Int = 300
private val CARD_SHAPE = RoundedCornerShape(24.dp)
private val ICON_BADGE_SHAPE = RoundedCornerShape(14.dp)
private val FOLDER_ROW_SHAPE = RoundedCornerShape(12.dp)

/**
 * Indicates which permission failure caused a redirect to Android system settings.
 */
enum class SettingsRedirectReason {
    STORAGE
}

// ═══ Scan Mode Card Composable ═══

/**
 * Selectable Material 3 card representing a library scan mode on [WelcomeScreen].
 */
@Composable
internal fun ScanModeSelectionCard(
    icon: ImageVector,
    title: String,
    description: String,
    isSelected: Boolean,
    isReady: Boolean,
    badge: String? = null,
    onSelect: () -> Unit,
    expandedContent: @Composable ColumnScope.() -> Unit,
) {
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val isHighlighted = isSelected && isReady
    val containerColorState = animateColorAsState(
        targetValue = when {
            isHighlighted -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.38f)
            isSelected -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.28f)
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "scanModeCardBg",
    )
    val borderColorState = animateColorAsState(
        targetValue = when {
            isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.32f)
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "scanModeCardBorder",
    )
    val iconContainerColorState = animateColorAsState(
        targetValue = when {
            isHighlighted -> MaterialTheme.colorScheme.primary
            isSelected -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "scanModeIconBg",
    )
    val iconTintColorState = animateColorAsState(
        targetValue = when {
            isHighlighted -> MaterialTheme.colorScheme.onPrimary
            isSelected -> MaterialTheme.colorScheme.onSecondaryContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "scanModeIconTint",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CARD_SHAPE)
            .drawBehind {
                val radiusPx = 24.dp.toPx()
                val strokePx = if (isSelected) 1.5.dp.toPx() else 1.dp.toPx()
                val halfStroke = strokePx * 0.5f
                drawRoundRect(
                    color = containerColorState.value,
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                )
                drawRoundRect(
                    color = borderColorState.value,
                    topLeft = Offset(halfStroke, halfStroke),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    cornerRadius = CornerRadius((radiusPx - halfStroke).coerceAtLeast(0f)),
                    style = Stroke(width = strokePx),
                )
            }
            .clickable(onClick = onSelect),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(ICON_BADGE_SHAPE)
                        .drawBehind {
                            drawRect(color = iconContainerColorState.value)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedTintIcon(
                        imageVector = if (isHighlighted) Icons.Rounded.CheckCircle else icon,
                        tintProvider = { iconTintColorState.value },
                        modifier = Modifier.size(22.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        if (badge != null) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            ) {
                                Text(
                                    text = badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp,
                    )
                }

                Icon(
                    imageVector = if (isSelected) {
                        Icons.Rounded.RadioButtonChecked
                    } else {
                        Icons.Rounded.RadioButtonUnchecked
                    },
                    contentDescription = null,
                    tint = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    },
                    modifier = Modifier.size(22.dp),
                )
            }

            AnimatedVisibility(
                visible = isSelected,
                enter = M3Motion.expandableEnter(animationsEnabled),
                exit = M3Motion.expandableExit(animationsEnabled),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = expandedContent,
                )
            }
        }
    }
}

@Composable
internal fun SelectedSafFolderItemRow(
    displayName: String,
    removeContentDescription: String,
    onRemove: () -> Unit,
) {
    Surface(
        shape = FOLDER_ROW_SHAPE,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = displayName,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = removeContentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun GrantedStatusPill(label: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
internal fun OptionalNotificationPermissionCard(
    icon: ImageVector,
    title: String,
    description: String,
    optionalBadge: String,
    isGranted: Boolean,
    grantLabel: String,
    grantedLabel: String,
    onGrantClick: () -> Unit,
) {
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val containerColorState = animateColorAsState(
        targetValue = if (isGranted) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "notifCardBg",
    )
    val borderColorState = animateColorAsState(
        targetValue = if (isGranted) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.32f)
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "notifCardBorder",
    )
    val iconContainerColorState = animateColorAsState(
        targetValue = if (isGranted) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "notifIconBg",
    )
    val iconTintColorState = animateColorAsState(
        targetValue = if (isGranted) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "notifIconTint",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CARD_SHAPE)
            .drawBehind {
                val radiusPx = 24.dp.toPx()
                val strokePx = 1.dp.toPx()
                val halfStroke = strokePx * 0.5f
                drawRoundRect(
                    color = containerColorState.value,
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                )
                drawRoundRect(
                    color = borderColorState.value,
                    topLeft = Offset(halfStroke, halfStroke),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    cornerRadius = CornerRadius((radiusPx - halfStroke).coerceAtLeast(0f)),
                    style = Stroke(width = strokePx),
                )
            }
            .clickable(enabled = !isGranted, onClick = onGrantClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(ICON_BADGE_SHAPE)
                        .drawBehind { drawRect(color = iconContainerColorState.value) },
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedTintIcon(
                        imageVector = if (isGranted) Icons.Rounded.CheckCircle else icon,
                        tintProvider = { iconTintColorState.value },
                        modifier = Modifier.size(22.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        ) {
                            Text(
                                text = optionalBadge,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isGranted) {
                    GrantedStatusPill(label = grantedLabel)
                } else {
                    FilledTonalButton(
                        onClick = onGrantClick,
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = grantLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

// ═══ Animated Text & Icon Wrappers ═══

/**
 * Leaf text wrapper deferring animated colors to Draw phase via [BasicText] and [ColorProducer].
 */
@Composable
internal fun AnimatedColorText(
    text: String,
    style: TextStyle,
    fontWeight: FontWeight,
    colorProvider: () -> Color,
    textAlign: TextAlign = TextAlign.Unspecified,
) {
    val baseStyle = LocalTextStyle.current
    val mergedStyle = remember(baseStyle, style, fontWeight, textAlign) {
        baseStyle.merge(style.merge(TextStyle(fontWeight = fontWeight, textAlign = textAlign)))
    }
    BasicText(
        text = text,
        style = mergedStyle,
        color = ColorProducer { colorProvider() },
    )
}

/**
 * Leaf icon wrapper deferring animated tints to Draw phase via [ColorProducer].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AnimatedTintIcon(
    imageVector: ImageVector,
    tintProvider: () -> Color,
    modifier: Modifier = Modifier,
) {
    Icon(
        painter = rememberVectorPainter(imageVector),
        tint = ColorProducer { tintProvider() },
        contentDescription = null,
        modifier = modifier,
    )
}
