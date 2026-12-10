/**
 * SettingsComponents — Reusable scaffold, category buttons, cards, switches, sliders, and formatters.
 */
package com.quandot.musicplayer.feature.settings.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.util.Locale
import kotlin.math.roundToInt

// Internal modules
import com.quandot.musicplayer.BuildConfig
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable


private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1024L * 1024L


internal val SETTINGS_ABOUT_CARD_SHAPE = RoundedCornerShape(28.dp)
internal val SETTINGS_CATEGORY_CARD_SHAPE = RoundedCornerShape(24.dp)
internal val SETTINGS_CATEGORY_ICON_SHAPE = RoundedCornerShape(14.dp)
internal val SETTINGS_SECTION_CARD_SHAPE = RoundedCornerShape(28.dp)
internal val SETTINGS_PILL_SHAPE = RoundedCornerShape(50)
internal val SETTINGS_SMALL_CHIP_SHAPE = RoundedCornerShape(8.dp)
internal val SETTINGS_LOGO_SHAPE = RoundedCornerShape(12.dp)


@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSubPageScaffold(
    title: String,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
    content: @Composable (Modifier, PaddingValues) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        TopAppBar(
            title = {
                Text(
                    text = title,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleLarge
                )
            },
            navigationIcon = {
                CircleBackButton(
                    onClick = onBackClick,
                    modifier = Modifier.padding(start = 12.dp, end = 8.dp)
                )
            },
            windowInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        )

        content(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom)),
            PaddingValues(
                start = safeStart,
                end = safeEnd,
                top = 6.dp,
                bottom = 20.dp
            )
        )
    }
}

@Composable
internal fun SettingsCategoryButton(
    icon: ImageVector,
    title: String,
    badgeText: String? = null,
    selected: Boolean = false,
    showChevron: Boolean = true,
    onClick: () -> Unit
) {
    val containerBg = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SETTINGS_CATEGORY_CARD_SHAPE)
            .background(containerBg, SETTINGS_CATEGORY_CARD_SHAPE)
            .border(1.dp, borderColor, SETTINGS_CATEGORY_CARD_SHAPE)
            .noRippleClickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
            val iconBg = if (selected) {
                MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
            } else {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(iconBg, SETTINGS_CATEGORY_ICON_SHAPE),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }

            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (!badgeText.isNullOrBlank()) {
                    Box(
                        modifier = Modifier.background(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            SETTINGS_PILL_SHAPE
                        )
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (showChevron) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
    }
}

@Composable
internal fun LyricsDelaySeekbarRow(
    icon: ImageVector? = null,
    title: String,
    delayMs: Int,
    onDelayChange: (Int) -> Unit
) {
    var sliderDelay by remember(delayMs) { mutableIntStateOf(delayMs) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            val sign = if (sliderDelay > 0) "+" else ""
            Box(
                modifier = Modifier.background(
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    SETTINGS_PILL_SHAPE
                )
            ) {
                Text(
                    text = "$sign$sliderDelay ms",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
            if (sliderDelay != 0) {
                Text(
                    text = stringResource(R.string.settings_lyrics_delay_reset),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(SETTINGS_SMALL_CHIP_SHAPE)
                        .noRippleClickable {
                            sliderDelay = 0
                            onDelayChange(0)
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
        }

        Slider(
            value = sliderDelay.toFloat(),
            onValueChange = { raw ->
                sliderDelay = ((raw / 50f).roundToInt() * 50).coerceIn(-2000, 2000)
            },
            onValueChangeFinished = {
                if (sliderDelay != delayMs) {
                    onDelayChange(sliderDelay)
                }
            },
            valueRange = -2000f..2000f,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
internal fun AboutHeaderCard(
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val logoRequest = remember(context) {
        ImageRequest.Builder(context)
            .data(R.drawable.ic_splash_logo)
            .dispatcher(AppDispatchers.backgroundWorker)
            .crossfade(false)
            .build()
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SETTINGS_ABOUT_CARD_SHAPE)
            .background(MaterialTheme.colorScheme.surfaceContainer, SETTINGS_ABOUT_CARD_SHAPE)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
                SETTINGS_ABOUT_CARD_SHAPE
            )
            .noRippleClickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
            AsyncImage(
                model = logoRequest,
                contentDescription = stringResource(R.string.app_name),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(44.dp)
                    .clip(SETTINGS_LOGO_SHAPE)
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(
                        R.string.settings_version_text,
                        BuildConfig.VERSION_NAME,
                        BuildConfig.VERSION_CODE
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
    }
}

@Composable
internal fun SettingsSegmentedCard(
    icon: ImageVector,
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    badgeText: String? = null,
    description: String? = null,
    modifier: Modifier = Modifier
) {
    SettingsSectionCard(
        icon = icon,
        title = title,
        badgeText = badgeText,
        modifier = modifier
    ) {
        if (!description.isNullOrBlank()) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, bottom = 12.dp)
            )
        } else {
            Spacer(modifier = Modifier.height(14.dp))
        }

        SettingsSegmentedPill(
            options = options,
            selectedIndex = selectedIndex,
            onSelect = onSelect
        )
    }
}

@Composable
internal fun SettingsSegmentedPill(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .background(
                MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
                SETTINGS_PILL_SHAPE
            )
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                SETTINGS_PILL_SHAPE
            )
            .clip(SETTINGS_PILL_SHAPE)
    ) {
        val safeCount = options.size.coerceAtLeast(1)
        val safeIndex = selectedIndex.coerceIn(0, safeCount - 1)
        val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
        val pillPositionState = animateFloatAsState(
            targetValue = safeIndex.toFloat(),
            animationSpec = M3Motion.snappySpring(
                visibilityThreshold = 0.001f,
                enabled = animationsEnabled
            ),
            label = "SegmentedPillPos"
        )
        val pillColor = MaterialTheme.colorScheme.primary

        // Pure GPU Canvas drawBehind avoids BoxWithConstraints subcomposition overhead on screen entry
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp)
                .drawBehind {
                    val slotWidth = size.width / safeCount.toFloat()
                    val corner = CornerRadius(size.height / 2f, size.height / 2f)
                    val visualIndex = if (layoutDirection == LayoutDirection.Rtl) {
                        (safeCount - 1) - pillPositionState.value
                    } else {
                        pillPositionState.value
                    }
                    drawRoundRect(
                        color = pillColor,
                        topLeft = Offset(slotWidth * visualIndex, 0f),
                        size = Size(slotWidth, size.height),
                        cornerRadius = corner
                    )
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            val labelFontSize = if (options.size >= 4) 12.sp else 14.sp
            options.forEachIndexed { idx, label ->
                val selected = idx == safeIndex
                val labelColor = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(SETTINGS_PILL_SHAPE)
                        .noRippleClickable { onSelect(idx) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        fontSize = labelFontSize,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        color = labelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsSectionCard(
    icon: ImageVector,
    title: String,
    badgeText: String? = null,
    badgeContainerColor: Color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
    badgeContentColor: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    // Direct rounded background + border eliminates full-card Surface stencil clip passes on slide transitions
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, SETTINGS_SECTION_CARD_SHAPE)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
                SETTINGS_SECTION_CARD_SHAPE
            )
            .padding(horizontal = 18.dp, vertical = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (!badgeText.isNullOrBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier.background(badgeContainerColor, SETTINGS_PILL_SHAPE)
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = badgeContentColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        content()
    }
}

@Composable
internal fun SettingsSwitchRow(
    icon: ImageVector? = null,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .noRippleClickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(14.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
internal fun SettingsActionRow(
    icon: ImageVector? = null,
    title: String,
    subtitle: String? = null,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .noRippleClickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) iconTint else iconTint.copy(alpha = 0.4f),
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(14.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (enabled) titleColor else titleColor.copy(alpha = 0.5f)
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (trailingContent != null) {
            Spacer(modifier = Modifier.width(10.dp))
            trailingContent()
        }
    }
}

// ═══ USB DAC Statistics Overlay ═══

internal fun formatSignedGainDb(db: Float): String {
    val rounded = db.roundToInt()
    return if (kotlin.math.abs(db - rounded) < 0.05f) {
        if (rounded > 0) "+$rounded dB" else "$rounded dB"
    } else {
        String.format(Locale.US, "%+.1f dB", db)
    }
}

internal fun formatLogSize(bytes: Long): String {
    return when {
        bytes < BYTES_PER_KB -> "$bytes B"
        bytes < BYTES_PER_MB -> String.format(Locale.US, "%.1f KB", bytes / BYTES_PER_KB.toFloat())
        else -> String.format(Locale.US, "%.2f MB", bytes / BYTES_PER_MB.toFloat())
    }
}
