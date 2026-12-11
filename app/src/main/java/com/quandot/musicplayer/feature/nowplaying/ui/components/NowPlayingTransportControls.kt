/**
 * NowPlayingTransportControls — Player transport button bar, utility toggles, and sleep timer badge controls.
 *
 * @remarks
 * Renders playback control buttons (Play/Pause with long-press stop reset, Prev, Next, Shuffle, Repeat)
 * and utility buttons (Favorite heart, Lyrics toggle, Queue sheet, DAC Stats, Sleep Timer countdown badge).
 *
 * @see NowPlayingPalette
 */
package com.quandot.musicplayer.feature.nowplaying.ui.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.ripple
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.quandot.musicplayer.R
import kotlinx.coroutines.flow.StateFlow

// Internal modules
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette

// ═══ Constants & Shapes ═══
internal const val FAVORITE_HEART_HEX: Long = 0xFFF5576CL
private val SLEEP_TIMER_PILL_SHAPE = RoundedCornerShape(50)
private val STANDARD_TRANSPORT_BAR_MAX_WIDTH = 328.dp
private val COMPACT_TRANSPORT_BAR_MAX_WIDTH = 288.dp
private val STANDARD_UTILITY_BAR_MAX_WIDTH = 308.dp
private val COMPACT_UTILITY_BAR_MAX_WIDTH = 280.dp

// ═══ Transport Controls Composable ═══

/**
 * Primary playback transport button bar (Play/Pause, Previous, Next, Shuffle, Repeat).
 */
@OptIn(ExperimentalFoundationApi::class)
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

                val playInteraction = remember { MutableInteractionSource() }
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
                    color = palette.accentColor,
                    contentColor = palette.onAccentColor,
                    modifier = Modifier
                        .width(if (isCompact) 66.dp else 78.dp)
                        .height(if (isCompact) 58.dp else 72.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .combinedClickable(
                                interactionSource = playInteraction,
                                indication = ripple(),
                                onClick = onTogglePlay,
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onStopAndReset()
                                },
                            ),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) stringResource(R.string.cd_pause) else stringResource(R.string.cd_play),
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
                val repeatTint = if (repeatMode == Player.REPEAT_MODE_OFF) {
                    palette.secondaryContentColor
                } else {
                    palette.accentColor
                }
                IconButton(
                    onClick = onToggleRepeat,
                    modifier = Modifier.size(if (isCompact) 42.dp else 48.dp),
                ) {
                    Icon(
                        painter = painterResource(repeatIconRes),
                        contentDescription = stringResource(R.string.cd_repeat),
                        tint = repeatTint,
                        modifier = Modifier.size(if (isCompact) 21.dp else 24.dp),
                    )
                }
            }
        }
    }
}

// ═══ Utility Button Bar ═══

/**
 * Utility button bar (Lyrics, Favorites, Sleep Timer, Queue sheet).
 */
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

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = if (isCompact) 0.dp else 4.dp, bottom = if (isCompact) 0.dp else 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .widthIn(
                    max = if (isCompact) COMPACT_UTILITY_BAR_MAX_WIDTH else STANDARD_UTILITY_BAR_MAX_WIDTH,
                )
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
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
                    UtilityToggleIconButton(
                        icon = Icons.AutoMirrored.Filled.Article,
                        contentDescription = stringResource(R.string.cd_lyrics),
                        selected = showLyrics,
                        palette = palette,
                        buttonSize = buttonSize,
                        onClick = onToggleLyrics,
                    )
                }
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                IconButton(
                    onClick = onToggleLike,
                    modifier = Modifier.size(buttonSize),
                ) {
                    Icon(
                        imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = stringResource(R.string.cd_favorite),
                        tint = if (isLiked) Color(FAVORITE_HEART_HEX) else palette.secondaryContentColor,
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
                        pillHeight = if (isCompact) 36.dp else 40.dp,
                        pillIconSize = if (isCompact) 18.dp else 20.dp,
                        buttonIconSize = 24.dp,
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
                    UtilityToggleIconButton(
                        icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                        contentDescription = stringResource(R.string.cd_queue),
                        selected = showQueueSheet,
                        palette = palette,
                        buttonSize = buttonSize,
                        onClick = onShowQueue,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UtilityToggleIconButton(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    palette: NowPlayingPalette,
    buttonSize: Dp,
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
        label = "UtilityToggleActive",
    )
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(buttonSize)
            .clip(CircleShape)
            .drawBehind {
                val frac = activeFractionState.value
                if (frac > 0.001f) {
                    drawCircle(color = androidx.compose.ui.graphics.lerp(Color.Transparent, palette.activePillContainerColor, frac))
                }
            },
    ) {
        Icon(
            painter = rememberVectorPainter(icon),
            tint = {
                androidx.compose.ui.graphics.lerp(palette.secondaryContentColor, palette.accentColor, activeFractionState.value)
            },
            contentDescription = contentDescription,
        )
    }
}

/**
 * Isolated sleep-timer control that subscribes to the 1 Hz countdown flow only while a timed
 * countdown is active.
 */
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
    sleepTimerMinutesFlow: StateFlow<Int>? = null,
) {
    val activeMinutes = sleepTimerMinutesFlow?.collectWhenActive(isActive)?.value ?: sleepTimerMinutes
    if ((activeMinutes > 0) && (sleepTimerRemainingSecFlow != null)) {
        val remainingSec by sleepTimerRemainingSecFlow.collectWhenActive(isActive)
        if (remainingSec > 0L) {
            CompositionLocalProvider(LocalContentColor provides palette.accentColor) {
                Row(
                    modifier = Modifier
                        .height(pillHeight)
                        .clip(SLEEP_TIMER_PILL_SHAPE)
                        .background(palette.activePillContainerColor)
                        .clickable(onClick = onShowSleepTimer)
                        .padding(horizontal = pillHorizontalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Timer,
                        contentDescription = stringResource(R.string.cd_sleep_timer),
                        modifier = Modifier.size(pillIconSize),
                    )
                    Text(
                        text = formatSleepCountdown(remainingSec),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }
            return
        }
    }

    val isEndOfTrackActive = activeMinutes == -1
    IconButton(
        onClick = onShowSleepTimer,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (isEndOfTrackActive) palette.activePillContainerColor else Color.Transparent,
            contentColor = if (isEndOfTrackActive) palette.accentColor else palette.secondaryContentColor,
        ),
        modifier = Modifier.size(buttonSize),
    ) {
        Icon(
            imageVector = Icons.Outlined.Timer,
            contentDescription = stringResource(R.string.cd_sleep_timer),
            tint = if (isEndOfTrackActive) palette.accentColor else palette.secondaryContentColor,
            modifier = Modifier.size(buttonIconSize),
        )
    }
}
