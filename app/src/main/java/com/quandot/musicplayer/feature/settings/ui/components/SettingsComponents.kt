/**
 * SettingsComponents — Reusable scaffold, category buttons, cards, switches, sliders, dialogs, and formatters.
 */
package com.quandot.musicplayer.feature.settings.ui.components

import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt
import com.quandot.musicplayer.BuildConfig
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.AsyncResourceImage
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion

// ═══ Constants & Shapes ═══
internal const val BYTES_PER_KB = 1024L

internal const val BYTES_PER_MB = 1024L * 1024L

internal val SETTINGS_ABOUT_CARD_SHAPE = RoundedCornerShape(28.dp)

internal val SETTINGS_CATEGORY_CARD_SHAPE = RoundedCornerShape(24.dp)

internal val SETTINGS_CATEGORY_ICON_SHAPE = RoundedCornerShape(14.dp)

internal val SETTINGS_SECTION_CARD_SHAPE = RoundedCornerShape(28.dp)

internal val SETTINGS_PILL_SHAPE = RoundedCornerShape(50)

internal val SETTINGS_SMALL_CHIP_SHAPE = RoundedCornerShape(8.dp)

internal val SETTINGS_LOGO_SHAPE = RoundedCornerShape(12.dp)

internal val COLLAPSING_HEADER_COLLAPSED_HEIGHT = 56.dp

internal val COLLAPSING_HEADER_EXPANDED_HEIGHT = 148.dp

// ═══ Scaffolds & App Bars ═══
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsNavBarBackground(
    color: Color = MaterialTheme.colorScheme.surface,
) {
    Spacer(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsBottomHeight(WindowInsets.navigationBarsIgnoringVisibility)
            .background(color),
    )
}

@Composable
internal fun rememberIsTabletSettingsViewport(): Boolean =
    LocalConfiguration.current.smallestScreenWidthDp >= 600

@Composable
internal fun rememberUseCompactSettingsHeader(): Boolean {
    val config = LocalConfiguration.current
    return (config.orientation == Configuration.ORIENTATION_LANDSCAPE) ||
        (config.smallestScreenWidthDp >= 600)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberSettingsTopAppBarScrollBehavior(): TopAppBarScrollBehavior =
    TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        state = rememberTopAppBarState(),
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CollapsingSettingsTopAppBar(
    title: String,
    safeInsets: WindowInsets,
    scrollBehavior: TopAppBarScrollBehavior,
    onBackClick: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val useCompactHeader = rememberUseCompactSettingsHeader()
    if (useCompactHeader) {
        TopAppBar(
            title = {
                Text(
                    text = title,
                    modifier = Modifier.padding(end = 16.dp),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            navigationIcon = {
                CircleBackButton(
                    onClick = onBackClick,
                    modifier = Modifier.padding(start = 12.dp, end = 8.dp),
                )
            },
            actions = actions,
            expandedHeight = COLLAPSING_HEADER_COLLAPSED_HEIGHT,
            windowInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
                scrolledContainerColor = MaterialTheme.colorScheme.surface,
            ),
        )
        return
    }
    val isExpanded = scrollBehavior.state.collapsedFraction < 0.5f
    LargeTopAppBar(
        title = {
            Text(
                text = title,
                modifier = Modifier.padding(end = 16.dp),
                fontWeight = FontWeight.Bold,
                maxLines = if (isExpanded) 2 else 1,
                softWrap = isExpanded,
                lineHeight = if (isExpanded) 32.sp else TextUnit.Unspecified,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            CircleBackButton(
                onClick = onBackClick,
                modifier = Modifier.padding(start = 12.dp, end = 8.dp),
            )
        },
        actions = actions,
        collapsedHeight = COLLAPSING_HEADER_COLLAPSED_HEIGHT,
        expandedHeight = COLLAPSING_HEADER_EXPANDED_HEIGHT,
        windowInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
        ),
        scrollBehavior = scrollBehavior,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsBackTopBar(
    safeInsets: WindowInsets,
    onBackClick: () -> Unit,
) {
    TopAppBar(
        title = {},
        navigationIcon = {
            CircleBackButton(
                onClick = onBackClick,
                modifier = Modifier.padding(start = 12.dp, end = 8.dp),
            )
        },
        expandedHeight = COLLAPSING_HEADER_COLLAPSED_HEIGHT,
        windowInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSubPageScaffold(
    title: String,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
    resetHeaderKey: Any? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (Modifier, PaddingValues) -> Unit,
) {
    val useCompactHeader = rememberUseCompactSettingsHeader()
    val scrollBehavior = rememberSettingsTopAppBarScrollBehavior()
    LaunchedEffect(resetHeaderKey) {
        if (resetHeaderKey != null) {
            scrollBehavior.state.heightOffset = 0f
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .then(
                if (!useCompactHeader) {
                    Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                } else {
                    Modifier
                },
            ),
    ) {
        CollapsingSettingsTopAppBar(
            title = title,
            safeInsets = safeInsets,
            scrollBehavior = scrollBehavior,
            onBackClick = onBackClick,
            actions = actions,
        )

        content(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
            PaddingValues(
                start = safeStart,
                end = safeEnd,
                top = 6.dp,
                bottom = 20.dp,
            ),
        )

        SettingsNavBarBackground()
    }
}

// ═══ Category, About & Segmented Cards ═══
@Composable
internal fun SettingsCategoryButton(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    badgeText: String? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    showChevron: Boolean = true,
    onClick: () -> Unit,
) {
    val effectiveSelected = selected && enabled
    val containerBg = if (effectiveSelected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val borderColor = if (effectiveSelected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (enabled) 1f else 0.38f }
            .clip(SETTINGS_CATEGORY_CARD_SHAPE)
            .background(containerBg, SETTINGS_CATEGORY_CARD_SHAPE)
            .border(1.dp, borderColor, SETTINGS_CATEGORY_CARD_SHAPE)
            .noRippleClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val iconBg = if (effectiveSelected) {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
        } else {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        }
        Box(
            modifier = Modifier
                .size(44.dp)
                .background(iconBg, SETTINGS_CATEGORY_ICON_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (effectiveSelected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!badgeText.isNullOrBlank()) {
                    val badgeFg = if (enabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Box(
                        modifier = Modifier.background(badgeFg.copy(alpha = 0.14f), SETTINGS_PILL_SHAPE),
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeFg,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (effectiveSelected) {
                        MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (showChevron) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun LyricsDelaySeekbarRow(
    icon: ImageVector? = null,
    title: String,
    delayMs: Int,
    onDelayChange: (Int) -> Unit,
) {
    var sliderDelay by remember(delayMs) { mutableIntStateOf(delayMs) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            val sign = if (sliderDelay > 0) "+" else ""
            Box(
                modifier = Modifier.background(
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    SETTINGS_PILL_SHAPE,
                ),
            ) {
                Text(
                    text = "$sign$sliderDelay ms",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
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
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }

        Slider(
            value = sliderDelay.toFloat().coerceIn(-2000f, 2000f),
            onValueChange = { raw ->
                sliderDelay = ((raw / 50f).roundToInt() * 50).coerceIn(-2000, 2000)
            },
            onValueChangeFinished = {
                if (sliderDelay != delayMs) {
                    onDelayChange(sliderDelay)
                }
            },
            valueRange = -2000f..2000f,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun AboutHeaderCard(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SETTINGS_ABOUT_CARD_SHAPE)
            .background(MaterialTheme.colorScheme.surfaceContainer, SETTINGS_ABOUT_CARD_SHAPE)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
                SETTINGS_ABOUT_CARD_SHAPE,
            )
            .noRippleClickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AsyncResourceImage(
            resId = R.drawable.ic_splash_logo,
            contentDescription = stringResource(R.string.app_name),
            contentScale = ContentScale.Fit,
            maxSizeDp = 44.dp,
            modifier = Modifier
                .size(44.dp)
                .clip(SETTINGS_LOGO_SHAPE),
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(
                    R.string.settings_version_text,
                    BuildConfig.VERSION_NAME,
                    BuildConfig.VERSION_CODE,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
internal fun SettingsSegmentedCard(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    description: String? = null,
) {
    SettingsSectionCard(
        title = title,
        badgeText = badgeText,
        modifier = modifier,
    ) {
        if (!description.isNullOrBlank()) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
            )
        } else {
            Spacer(modifier = Modifier.height(14.dp))
        }

        SettingsSegmentedPill(
            options = options,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
        )
    }
}

@Composable
internal fun SettingsSegmentedPill(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabledOptions: List<Boolean>? = null,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .background(
                MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
                SETTINGS_PILL_SHAPE,
            )
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                SETTINGS_PILL_SHAPE,
            )
            .clip(SETTINGS_PILL_SHAPE),
    ) {
        val safeCount = options.size.coerceAtLeast(1)
        val safeIndex = selectedIndex.coerceIn(0, safeCount - 1)
        val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
        val pillPositionState = animateFloatAsState(
            targetValue = safeIndex.toFloat(),
            animationSpec = M3Motion.snappySpring(
                visibilityThreshold = 0.001f,
                enabled = animationsEnabled,
            ),
            label = "SegmentedPillPos",
        )
        val pillColor = MaterialTheme.colorScheme.primary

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
                        cornerRadius = corner,
                    )
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val labelFontSize = if (options.size >= 4) 12.sp else 14.sp
            options.forEachIndexed { idx, label ->
                val selected = idx == safeIndex
                val isOptionEnabled = enabledOptions?.getOrNull(idx) ?: true
                val labelColor = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .alpha(if (isOptionEnabled || selected) 1f else 0.42f)
                        .clip(SETTINGS_PILL_SHAPE)
                        .noRippleClickable(enabled = isOptionEnabled) { onSelect(idx) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontSize = labelFontSize,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        color = labelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsSectionCard(
    title: String?,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    badgeContainerColor: Color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
    badgeContentColor: Color = MaterialTheme.colorScheme.primary,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, SETTINGS_SECTION_CARD_SHAPE)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
                SETTINGS_SECTION_CARD_SHAPE,
            )
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        if (!title.isNullOrBlank() || !badgeText.isNullOrBlank()) {
            SettingsSectionCardHeader(
                title = title,
                badgeText = badgeText,
                badgeContainerColor = badgeContainerColor,
                badgeContentColor = badgeContentColor,
            )
        }

        content()
    }
}

@Composable
private fun SettingsSectionCardHeader(
    title: String?,
    badgeText: String?,
    badgeContainerColor: Color,
    badgeContentColor: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }
        if (!badgeText.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Box(modifier = Modifier.background(badgeContainerColor, SETTINGS_PILL_SHAPE)) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = badgeContentColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

// ═══ Rows & Choice Dialog ═══
@Composable
internal fun SettingsSwitchRow(
    icon: ImageVector? = null,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    statusNote: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .noRippleClickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            )
            if (!statusNote.isNullOrBlank()) {
                Text(
                    text = statusNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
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
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .noRippleClickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) iconTint else iconTint.copy(alpha = 0.4f),
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (enabled) titleColor else titleColor.copy(alpha = 0.5f),
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (trailingContent != null) {
            Spacer(modifier = Modifier.width(10.dp))
            trailingContent()
        }
    }
}

@Composable
internal fun SettingsSelectorRow(
    title: String,
    selectedLabel: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    SettingsActionRow(
        icon = null,
        title = title,
        subtitle = selectedLabel,
        enabled = enabled,
        trailingContent = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        },
        onClick = onClick,
    )
}

@Composable
internal fun SettingsSingleChoiceDialog(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = SETTINGS_SECTION_CARD_SHAPE,
        title = {
            Text(
                text = title,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                options.forEachIndexed { idx, label ->
                    val selected = idx == selectedIndex
                    val rowBg = if (selected) {
                        colorScheme.secondaryContainer.copy(alpha = 0.72f)
                    } else {
                        Color.Transparent
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(rowBg)
                            .noRippleClickable {
                                onSelect(idx)
                                onDismiss()
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = {
                                onSelect(idx)
                                onDismiss()
                            },
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(text = stringResource(R.string.action_cancel))
            }
        },
    )
}

// ═══ Formatters ═══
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
