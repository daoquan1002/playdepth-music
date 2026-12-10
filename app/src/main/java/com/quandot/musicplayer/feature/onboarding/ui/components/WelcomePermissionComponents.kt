/**
 * WelcomePermissionComponents — Interactive permission cards, settings redirect reason enums, and color-animated text/icon wrappers.
 *
 * @remarks
 * Renders permission cards ([PermissionActionCard]) for storage and notification grants during onboarding,
 * using `drawBehind` to interpolate card container and border colors without triggering recomposition passes.
 *
 * @see WelcomeScreen
 * @see WelcomeHeroHeader
 */
package com.quandot.musicplayer.feature.onboarding.ui.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Internal modules
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.feature.onboarding.ui.WelcomeScreen


// ═══ Constants & Enums ═══
internal const val COLOR_ANIM_DURATION_MS: Int = 300

/**
 * Indicates which permission failure caused a redirect to Android system settings.
 */
enum class SettingsRedirectReason {
    STORAGE,
    NOTIFICATION
}

// ═══ Permission Card Composable ═══

/**
 * Interactive card displaying permission details, granted status badges, and request triggers.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PermissionActionCard(
    icon: ImageVector,
    title: String,
    description: String,
    isGranted: Boolean,
    actionLabel: String,
    optionalBadge: String?,
    onClick: () -> Unit,
) {
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val containerColorState = animateColorAsState(
        targetValue = if (isGranted) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.38f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "permCardBg",
    )
    val borderColorState = animateColorAsState(
        targetValue = if (isGranted) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.32f)
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "permCardBorder",
    )
    val iconContainerColorState = animateColorAsState(
        targetValue = if (isGranted) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "permIconBg",
    )
    val iconTintColorState = animateColorAsState(
        targetValue = if (isGranted) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
        label = "permIconTint",
    )

    val cardShape = remember { RoundedCornerShape(24.dp) }
    val iconBadgeShape = remember { RoundedCornerShape(14.dp) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .drawBehind {
                val radiusPx = 24.dp.toPx()
                val strokePx = 1.dp.toPx()
                val halfStroke = strokePx * 0.5f
                val corner = CornerRadius(radiusPx, radiusPx)
                drawRoundRect(
                    color = containerColorState.value,
                    cornerRadius = corner,
                )
                drawRoundRect(
                    color = borderColorState.value,
                    topLeft = Offset(halfStroke, halfStroke),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    cornerRadius = CornerRadius((radiusPx - halfStroke).coerceAtLeast(0f)),
                    style = Stroke(width = strokePx),
                )
            }
            .clickable(enabled = !isGranted, onClick = onClick),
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
                        .clip(iconBadgeShape)
                        .drawBehind {
                            drawRect(color = iconContainerColorState.value)
                        },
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
                        if (optionalBadge != null) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            ) {
                                Text(
                                    text = optionalBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isGranted) {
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
                                text = actionLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                } else {
                    FilledTonalButton(
                        onClick = onClick,
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = actionLabel,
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
