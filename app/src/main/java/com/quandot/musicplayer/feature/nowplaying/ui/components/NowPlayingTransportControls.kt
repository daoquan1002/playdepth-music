/** NowPlayingTransportControls — Player transport button bar, utility toggles, and sleep timer badge controls. */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import kotlinx.coroutines.flow.StateFlow
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.collectMappedWhenActive
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive

// ═══ Constants & Shapes ═══
internal val SLEEP_TIMER_PILL_SHAPE = RoundedCornerShape(50)
internal val STANDARD_TRANSPORT_BAR_MAX_WIDTH = 328.dp
internal val COMPACT_TRANSPORT_BAR_MAX_WIDTH = 288.dp
internal val STANDARD_UTILITY_BAR_MAX_WIDTH = 336.dp
internal val COMPACT_UTILITY_BAR_MAX_WIDTH = 304.dp

// ═══ Transport Controls Composable ═══
/** Primary playback transport button bar (Play/Pause, Previous, Next, Shuffle, Repeat). */
@Composable
internal fun NowPlayingTransportControls(
    isPlaying: Boolean,
    isShuffle: Boolean,
    repeatMode: Int,
    palette: NowPlayingPalette,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onStopAndReset: () -> Unit,
    onNext: () -> Unit,
    onToggleRepeat: () -> Unit,
    isCompact: Boolean,
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = if (isCompact) 2.dp else 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .widthIn(
                        max = if (isCompact) COMPACT_TRANSPORT_BAR_MAX_WIDTH else STANDARD_TRANSPORT_BAR_MAX_WIDTH,
                    )
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onToggleShuffle,
                    modifier = Modifier.size(if (isCompact) 42.dp else 48.dp),
                ) {
                    Icon(
                        painter = painterResource(if (isShuffle) R.drawable.ic_shuffle_on else R.drawable.ic_shuffle),
                        contentDescription = stringResource(R.string.cd_shuffle),
                        tint = if (isShuffle) palette.accentColor else palette.secondaryContentColor,
                        modifier = Modifier.size(if (isCompact) 21.dp else 24.dp),
                    )
                }

                IconButton(
                    onClick = onPrevious,
                    modifier = Modifier.size(if (isCompact) 46.dp else 56.dp),
                ) {
                    Icon(
                        Icons.Default.SkipPrevious,
                        contentDescription = stringResource(R.string.cd_previous),
                        tint = palette.primaryContentColor,
                        modifier = Modifier.size(if (isCompact) 30.dp else 36.dp),
                    )
                }

                val density = LocalDensity.current
                val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
                val targetRadiusDp = when {
                    isPlaying && isCompact -> 18.dp
                    isPlaying -> 24.dp
                    isCompact -> 29.dp
                    else -> 36.dp
                }
                val playRadiusPxState = animateFloatAsState(
                    targetValue = with(density) { targetRadiusDp.toPx() },
                    animationSpec = M3Motion.snappySpring(
                        visibilityThreshold = 0.5f,
                        enabled = animationsEnabled,
                    ),
                    label = "PhonePlayMorphRadius",
                )
                val morphShape = remember(playRadiusPxState) {
                    object : Shape {
                        override fun createOutline(
                            size: Size,
                            layoutDirection: LayoutDirection,
                            density: Density,
                        ): Outline {
                            val maxRadius = minOf(size.width, size.height) * 0.5f
                            val r = playRadiusPxState.value.coerceIn(0f, maxRadius)
                            return Outline.Rounded(RoundRect(size.toRect(), CornerRadius(r, r)))
                        }
                    }
                }
                val haptic = LocalHapticFeedback.current
                Surface(
                    shape = morphShape,
                    color = palette.playButtonContainerColor,
                    contentColor = palette.playButtonContentColor,
                    modifier = Modifier
                        .width(if (isCompact) 66.dp else 78.dp)
                        .height(if (isCompact) 58.dp else 72.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .combinedClickable(
                                onClick = onTogglePlay,
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onStopAndReset()
                                },
                            ),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = stringResource(if (isPlaying) R.string.cd_pause else R.string.cd_play),
                            modifier = Modifier.size(if (isCompact) 32.dp else 40.dp),
                        )
                    }
                }

                IconButton(
                    onClick = onNext,
                    modifier = Modifier.size(if (isCompact) 46.dp else 56.dp),
                ) {
                    Icon(
                        Icons.Default.SkipNext,
                        contentDescription = stringResource(R.string.cd_next),
                        tint = palette.primaryContentColor,
                        modifier = Modifier.size(if (isCompact) 30.dp else 36.dp),
                    )
                }

                val repeatIconRes = when (repeatMode) {
                    Player.REPEAT_MODE_ONE -> R.drawable.ic_repeat_one
                    Player.REPEAT_MODE_ALL -> R.drawable.ic_repeat_all
                    else -> R.drawable.ic_repeat
                }
                IconButton(
                    onClick = onToggleRepeat,
                    modifier = Modifier.size(if (isCompact) 42.dp else 48.dp),
                ) {
                    Icon(
                        painter = painterResource(repeatIconRes),
                        contentDescription = stringResource(R.string.cd_repeat),
                        tint = if (repeatMode == Player.REPEAT_MODE_OFF) palette.secondaryContentColor else palette.accentColor,
                        modifier = Modifier.size(if (isCompact) 21.dp else 24.dp),
                    )
                }
            }
        }
    }
}

// ═══ Utility Button Bar & Sleep Timer ═══
/** Utility button bar (Lyrics, Favorites, Sleep Timer, Queue sheet). */
@Composable
internal fun NowPlayingUtilityButtons(
    isLiked: Boolean,
    showLyrics: Boolean,
    showQueueSheet: Boolean,
    sleepTimerMinutes: Int,
    sleepTimerRemainingSecFlow: StateFlow<Long>?,
    isSheetActive: Boolean,
    palette: NowPlayingPalette,
    onToggleLyrics: () -> Unit,
    onToggleLike: () -> Unit,
    onShowSleepTimer: (() -> Unit)?,
    onShowQueue: () -> Unit,
    isCompact: Boolean,
    modifier: Modifier = Modifier,
    showModeLabels: Boolean = false,
    sleepTimerMinutesFlow: StateFlow<Int>? = null,
) {
    val buttonSize = if (isCompact) 40.dp else 48.dp
    val pillHeight = if (isCompact) 38.dp else 44.dp
    val chipIconSize = if (isCompact) 20.dp else 22.dp

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = if (isCompact) 0.dp else 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .widthIn(
                    max = if (isCompact) COMPACT_UTILITY_BAR_MAX_WIDTH else STANDARD_UTILITY_BAR_MAX_WIDTH,
                )
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (showModeLabels) {
                Arrangement.Start
            } else {
                Arrangement.spacedBy(if (isCompact) 8.dp else 10.dp)
            },
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                if (showModeLabels) {
                    TabletModePillButton(
                        icon = Icons.AutoMirrored.Filled.Article,
                        label = stringResource(R.string.cd_lyrics_short),
                        contentDescription = stringResource(R.string.cd_lyrics),
                        selected = showLyrics,
                        palette = palette,
                        height = pillHeight,
                        onClick = onToggleLyrics,
                    )
                } else {
                    UtilityChipButton(
                        icon = Icons.AutoMirrored.Filled.Article,
                        contentDescription = stringResource(R.string.cd_lyrics),
                        selected = showLyrics,
                        palette = palette,
                        height = pillHeight,
                        iconSize = chipIconSize,
                        onClick = onToggleLyrics,
                    )
                }
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                if (showModeLabels) {
                    IconButton(
                        onClick = onToggleLike,
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = if (isLiked) palette.activePillContainerColor else Color.Transparent,
                            contentColor = if (isLiked) palette.accentColor else palette.secondaryContentColor,
                        ),
                        modifier = Modifier.size(buttonSize),
                    ) {
                        NowPlayingFavoriteHeartIcon(isLiked = isLiked, palette = palette)
                    }
                } else {
                    UtilityHeartChipButton(
                        isLiked = isLiked,
                        palette = palette,
                        height = pillHeight,
                        iconSize = chipIconSize,
                        onClick = onToggleLike,
                    )
                }
            }

            if (onShowSleepTimer != null) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    SleepTimerUtilityControl(
                        sleepTimerMinutes = sleepTimerMinutes,
                        sleepTimerRemainingSecFlow = sleepTimerRemainingSecFlow,
                        isActive = isSheetActive,
                        palette = palette,
                        onShowSleepTimer = onShowSleepTimer,
                        buttonSize = buttonSize,
                        pillHeight = if (showModeLabels) (if (isCompact) 36.dp else 40.dp) else pillHeight,
                        pillIconSize = if (isCompact) 18.dp else 20.dp,
                        buttonIconSize = chipIconSize,
                        pillHorizontalPadding = if (showModeLabels) 10.dp else 8.dp,
                        fillChipWidth = !showModeLabels,
                        sleepTimerMinutesFlow = sleepTimerMinutesFlow,
                    )
                }
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                if (showModeLabels) {
                    TabletModePillButton(
                        icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                        label = stringResource(R.string.cd_queue_short),
                        contentDescription = stringResource(R.string.cd_queue),
                        selected = showQueueSheet,
                        palette = palette,
                        height = pillHeight,
                        onClick = onShowQueue,
                    )
                } else {
                    UtilityChipButton(
                        icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                        contentDescription = stringResource(R.string.cd_queue),
                        selected = showQueueSheet,
                        palette = palette,
                        height = pillHeight,
                        iconSize = chipIconSize,
                        onClick = onShowQueue,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UtilityChipButton(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    palette: NowPlayingPalette,
    height: Dp,
    iconSize: Dp,
    onClick: () -> Unit,
) {
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val activeFractionState = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = M3Motion.effectTween(
            durationMillis = 200,
            easing = M3Motion.Standard,
            enabled = animationsEnabled,
        ),
        label = "UtilityChipActive",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(SLEEP_TIMER_PILL_SHAPE)
            .drawBehind {
                val frac = activeFractionState.value
                drawRect(color = lerp(palette.chipContainerColor, palette.playButtonContainerColor, frac))
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = rememberVectorPainter(icon),
            tint = { lerp(palette.chipContentColor, palette.playButtonContentColor, activeFractionState.value) },
            contentDescription = contentDescription,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
internal fun UtilityHeartChipButton(
    isLiked: Boolean,
    palette: NowPlayingPalette,
    height: Dp,
    iconSize: Dp,
    onClick: () -> Unit,
) {
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val likedFractionState = animateFloatAsState(
        targetValue = if (isLiked) 1f else 0f,
        animationSpec = M3Motion.effectTween(
            durationMillis = 200,
            easing = M3Motion.Standard,
            enabled = animationsEnabled,
        ),
        label = "UtilityHeartActive",
    )
    val iconVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(SLEEP_TIMER_PILL_SHAPE)
            .drawBehind {
                val frac = likedFractionState.value
                drawRect(color = lerp(palette.chipContainerColor, palette.playButtonContainerColor, frac))
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = rememberVectorPainter(iconVector),
            tint = { lerp(palette.chipContentColor, palette.playButtonContentColor, likedFractionState.value) },
            contentDescription = stringResource(R.string.cd_favorite),
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
internal fun NowPlayingFavoriteHeartIcon(
    isLiked: Boolean,
    palette: NowPlayingPalette,
    modifier: Modifier = Modifier,
    activeTint: Color = palette.accentColor,
    inactiveTint: Color = palette.secondaryContentColor,
) {
    Icon(
        imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
        contentDescription = stringResource(R.string.cd_favorite),
        tint = if (isLiked) activeTint else inactiveTint,
        modifier = modifier,
    )
}

@Composable
internal fun SleepTimerUtilityControl(
    sleepTimerMinutes: Int,
    sleepTimerRemainingSecFlow: StateFlow<Long>?,
    isActive: Boolean,
    palette: NowPlayingPalette,
    onShowSleepTimer: () -> Unit,
    buttonSize: Dp,
    pillHeight: Dp,
    pillIconSize: Dp,
    buttonIconSize: Dp,
    pillHorizontalPadding: Dp = 10.dp,
    fillChipWidth: Boolean = false,
    sleepTimerMinutesFlow: StateFlow<Int>? = null,
) {
    val activeMinutes = sleepTimerMinutesFlow?.collectWhenActive(isActive)?.value ?: sleepTimerMinutes
    val buttonDisplay = if ((activeMinutes > 0) && (sleepTimerRemainingSecFlow != null)) {
        sleepTimerRemainingSecFlow.collectMappedWhenActive(
            active = isActive,
            mapper = ::resolveRemainingSleepTimerDisplay,
        ).value
    } else {
        resolveSleepTimerButtonDisplay(
            activeMinutes = activeMinutes,
            remainingSec = 0L,
        )
    }
    val countdownText = buttonDisplay.countdownLabel
    if (countdownText != null) {
        val activeContent = if (fillChipWidth) palette.playButtonContentColor else palette.accentColor
        val activeContainer = if (fillChipWidth) palette.playButtonContainerColor else palette.activePillContainerColor
        CompositionLocalProvider(LocalContentColor provides activeContent) {
            Row(
                modifier = Modifier
                    .then(if (fillChipWidth) Modifier.fillMaxWidth() else Modifier)
                    .height(pillHeight)
                    .clip(SLEEP_TIMER_PILL_SHAPE)
                    .background(activeContainer)
                    .clickable(role = Role.Button, onClick = onShowSleepTimer)
                    .padding(horizontal = pillHorizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Timer,
                    contentDescription = stringResource(R.string.cd_sleep_timer),
                    modifier = Modifier.size(pillIconSize),
                )
                Text(
                    text = countdownText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        return
    }

    val isTimerActive = buttonDisplay.isActive
    if (fillChipWidth) {
        val containerColor = if (isTimerActive) palette.playButtonContainerColor else palette.chipContainerColor
        val iconTint = if (isTimerActive) palette.playButtonContentColor else palette.chipContentColor
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(pillHeight)
                .clip(SLEEP_TIMER_PILL_SHAPE)
                .background(containerColor)
                .clickable(role = Role.Button, onClick = onShowSleepTimer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Timer,
                contentDescription = stringResource(R.string.cd_sleep_timer),
                tint = iconTint,
                modifier = Modifier.size(buttonIconSize),
            )
        }
        return
    }
    IconButton(
        onClick = onShowSleepTimer,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (isTimerActive) palette.activePillContainerColor else Color.Transparent,
            contentColor = if (isTimerActive) palette.accentColor else palette.secondaryContentColor,
        ),
        modifier = Modifier.size(buttonSize),
    ) {
        Icon(
            imageVector = Icons.Outlined.Timer,
            contentDescription = stringResource(R.string.cd_sleep_timer),
            tint = if (isTimerActive) palette.accentColor else palette.secondaryContentColor,
            modifier = Modifier.size(buttonIconSize),
        )
    }
}
