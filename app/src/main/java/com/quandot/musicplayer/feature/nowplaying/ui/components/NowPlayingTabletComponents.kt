/**
 * NowPlayingTabletComponents — Shared hero stage, framed cover card, floating controls row,
 * play morph button, and pill toggle button used by Tablet Now Playing presentations.
 *
 * @remarks
 * Extracted from [TabletLandscapeNowPlaying] with identical signatures, `Offscreen` glide flattening,
 * and `Outline`-based shape morphing.
 */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import kotlinx.coroutines.flow.StateFlow

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.designsystem.theme.LocalUiRenderCapabilities
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.NowPlayingAudioBadgesSlot
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.feature.nowplaying.ui.TABLET_MARQUEE_INITIAL_DELAY_MS
import com.quandot.musicplayer.feature.nowplaying.ui.TABLET_MARQUEE_REPEAT_DELAY_MS
import com.quandot.musicplayer.feature.nowplaying.ui.TabletLandscapeNowPlaying
import com.quandot.musicplayer.core.designsystem.components.MarqueeFadingText

private const val TABLET_FAVORITE_HEART_HEX = 0xFFF5576CL

// ═══ Shared Tablet Sub-components ═══

/**
 * Isolated Hero block for landscape Now Playing. Skips recomposition when split/HUD state toggles
 * and flattens into a single HWUI GPU texture (`CompositingStrategy.Offscreen`) strictly during
 * active scale/slide glide frames so Skia never re-rasterizes font glyphs per frame,
 * returning to `CompositingStrategy.Auto` at rest for razor-sharp native text rendering.
 */
@Composable
internal fun LandscapeHeroStageBlock(
    song: Song,
    isPlaying: Boolean,
    audioSpecsFlow: StateFlow<String>?,
    audioOutputStateFlow: StateFlow<AudioOutputUiState>?,
    isSheetActive: Boolean,
    isModernStyle: Boolean,
    showTrackBadges: Boolean,
    marqueeIterations: Int,
    heroPalette: NowPlayingPalette,
    heroBaseWidth: Dp,
    focusCoverSize: Dp,
    coverCorner: Dp,
    splitScale: Float,
    splitShiftXPx: Float,
    spacing: Dp,
    titleFontSp: Float,
    artistFontSp: Float,
    isCompactHeight: Boolean,
    splitProgressProvider: () -> Float,
    heroLiftPxProvider: () -> Float,
    onPathBadgeClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(heroBaseWidth)
            .graphicsLayer {
                val p = splitProgressProvider()
                val s = 1f + ((splitScale - 1f) * p)
                translationX = splitShiftXPx * p
                translationY = heroLiftPxProvider()
                scaleX = s
                scaleY = s
                compositingStrategy = if ((p > 0.001f) && (p < 0.999f)) {
                    CompositingStrategy.Offscreen
                } else {
                    CompositingStrategy.Auto
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
        TabletFramedCoverCard(
            song = song,
            isPlaying = isPlaying,
            size = focusCoverSize,
            cornerRadius = coverCorner,
            isModernStyle = isModernStyle,
            palette = heroPalette,
            showShadow = false,
        )

        TabletCenteredHeroInfo(
            song = song,
            audioSpecsFlow = audioSpecsFlow,
            audioOutputStateFlow = audioOutputStateFlow,
            isSheetActive = isSheetActive,
            palette = heroPalette,
            marqueeIterations = marqueeIterations,
            titleFontSp = titleFontSp,
            artistFontSp = artistFontSp,
            isCompactHeight = isCompactHeight,
            showTrackBadges = showTrackBadges,
            onPathBadgeClick = onPathBadgeClick,
            onMetaClick = null,
        )
    }
}

/**
 * Framed rounded album cover card used across BOTH Modern and Classic tablet/landscape modes
 * (no edge feathering/blending). Scales down gently when paused via GPU transform, renders an
 * inner hairline border clipped cleanly to [cornerRadius] without an opaque backing surface
 * bleeding through rounded corners, and disables drop shadows in landscape ([showShadow] = false).
 */
@Composable
internal fun TabletFramedCoverCard(
    song: Song,
    isPlaying: Boolean,
    size: Dp?,
    cornerRadius: Dp,
    isModernStyle: Boolean,
    palette: NowPlayingPalette,
    showShadow: Boolean = true,
) {
    val renderCaps = LocalUiRenderCapabilities.current
    val coverScaleState = rememberCoverPlayScale(isPlaying)
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val borderColor = if (isModernStyle) {
        palette.primaryContentColor.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)
    }
    val sizeMod = if (size != null) {
        Modifier.size(size)
    } else {
        Modifier.fitSquare(maxSide = 420.dp)
    }
    val resolutionBucket = if (isModernStyle) {
        ArtResolutionBucket.ULTRA_RES
    } else {
        ArtResolutionBucket.HIGH_RES
    }
    val shadowPx = if (showShadow && !renderCaps.isLowRamDevice) {
        with(LocalDensity.current) { (if (isModernStyle) 4.dp else 3.dp).toPx() }
    } else {
        0f
    }

    Box(
        modifier = sizeMod.graphicsLayer {
            val s = coverScaleState.value
            scaleX = s
            scaleY = s
            shadowElevation = shadowPx
            this.shape = shape
            clip = true
        },
    ) {
        AlbumArtImage(
            song = song,
            icon = Icons.Default.Album,
            bucket = resolutionBucket,
            shape = RectangleShape,
            enableCrossfade = true,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(1.dp, borderColor, shape),
        )
    }
}

/**
 * Centered audio quality badges, song title, and artist name beneath the tablet cover artwork.
 */
@Composable
internal fun TabletCenteredHeroInfo(
    song: Song,
    audioSpecsFlow: StateFlow<String>?,
    audioOutputStateFlow: StateFlow<AudioOutputUiState>?,
    isSheetActive: Boolean,
    palette: NowPlayingPalette,
    marqueeIterations: Int,
    titleFontSp: Float,
    artistFontSp: Float,
    isCompactHeight: Boolean,
    showTrackBadges: Boolean = true,
    onPathBadgeClick: () -> Unit,
    onMetaClick: (() -> Unit)?
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 3.dp else 5.dp)
    ) {
        if (showTrackBadges) {
            NowPlayingAudioBadgesSlot(
                song = song,
                audioSpecsFlow = audioSpecsFlow,
                audioOutputStateFlow = audioOutputStateFlow,
                isActive = isSheetActive,
                isCompactHeight = isCompactHeight,
                palette = palette,
                onPathBadgeClick = onPathBadgeClick,
                centerAligned = true
            )
        }

        val density = LocalDensity.current
        val titleSlotHeight = with(density) { (titleFontSp * 1.38f).sp.toDp() }
        val artistSlotHeight = with(density) { (artistFontSp * 1.44f).sp.toDp() }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .then(if (onMetaClick != null) Modifier.clickable(onClick = onMetaClick) else Modifier)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            MarqueeFadingText(
                text = song.title,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = titleFontSp.sp,
                    lineHeight = (titleFontSp * 1.24f).sp,
                    fontWeight = FontWeight.ExtraBold
                ),
                color = palette.primaryContentColor,
                marqueeIterations = marqueeIterations,
                repeatDelayMillis = TABLET_MARQUEE_REPEAT_DELAY_MS,
                initialDelayMillis = TABLET_MARQUEE_INITIAL_DELAY_MS,
                centered = true,
                edgeFadeWidth = 16.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(titleSlotHeight)
            )
            Spacer(modifier = Modifier.height(2.dp))
            MarqueeFadingText(
                text = localizedArtistName(song.artist),
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = artistFontSp.sp,
                    lineHeight = (artistFontSp * 1.32f).sp,
                    fontWeight = FontWeight.Medium
                ),
                color = palette.secondaryContentColor,
                marqueeIterations = marqueeIterations,
                repeatDelayMillis = TABLET_MARQUEE_REPEAT_DELAY_MS,
                initialDelayMillis = TABLET_MARQUEE_INITIAL_DELAY_MS,
                centered = true,
                edgeFadeWidth = 16.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(artistSlotHeight)
            )
        }
    }
}

/**
 * Compact 3-zone controls row inside the landscape floating HUD card:
 * Left utilities (Lyrics, Favorite) • Center Transport (Shuffle, Prev, Play/Pause, Next, Repeat) •
 * Right utilities (Sleep Timer, Queue).
 */
@Composable
internal fun TabletFloatingControlsRow(
    isPlaying: Boolean,
    isShuffle: Boolean,
    repeatMode: Int,
    isLiked: Boolean,
    showLyrics: Boolean,
    showQueue: Boolean,
    sleepTimerMinutes: Int,
    sleepTimerMinutesFlow: StateFlow<Int>? = null,
    sleepTimerRemainingSecFlow: StateFlow<Long>?,
    isActive: Boolean,
    palette: NowPlayingPalette,
    isCompact: Boolean,
    showPillTextLabels: Boolean,
    onToggleLyrics: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onStopAndReset: () -> Unit,
    onNext: () -> Unit,
    onToggleRepeat: () -> Unit,
    onShowSleepTimer: (() -> Unit)?,
    onToggleQueue: () -> Unit
) {
    val pillHeight = if (isCompact) 36.dp else 40.dp
    val secondaryBtnSize = if (isCompact) 38.dp else 42.dp
    val skipBtnSize = if (isCompact) 42.dp else 46.dp
    val playBtnWidth = if (isCompact) 62.dp else 68.dp
    val playBtnHeight = if (isCompact) 48.dp else 54.dp

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Left Utilities: Lyrics + Favorite
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TabletModePillButton(
                icon = Icons.AutoMirrored.Filled.Article,
                label = if (showPillTextLabels) stringResource(R.string.cd_lyrics_short) else null,
                contentDescription = stringResource(R.string.cd_lyrics),
                selected = showLyrics,
                palette = palette,
                height = pillHeight,
                onClick = onToggleLyrics
            )

            IconButton(
                onClick = onToggleLike,
                modifier = Modifier.size(pillHeight)
            ) {
                Icon(
                    imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = stringResource(R.string.cd_favorite),
                    tint = if (isLiked) Color(TABLET_FAVORITE_HEART_HEX) else palette.secondaryContentColor,
                    modifier = Modifier.size(21.dp)
                )
            }
        }

        // Center Transport Controls
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 4.dp else 8.dp)
        ) {
            IconButton(
                onClick = onToggleShuffle,
                modifier = Modifier.size(secondaryBtnSize)
            ) {
                Icon(
                    painter = painterResource(if (isShuffle) R.drawable.ic_shuffle_on else R.drawable.ic_shuffle),
                    contentDescription = stringResource(R.string.cd_shuffle),
                    tint = if (isShuffle) palette.accentColor else palette.secondaryContentColor,
                    modifier = Modifier.size(20.dp)
                )
            }

            IconButton(
                onClick = onPrevious,
                modifier = Modifier.size(skipBtnSize)
            ) {
                Icon(
                    imageVector = Icons.Default.SkipPrevious,
                    contentDescription = stringResource(R.string.cd_previous),
                    tint = palette.primaryContentColor,
                    modifier = Modifier.size(if (isCompact) 28.dp else 30.dp)
                )
            }

            TabletPlayMorphButton(
                isPlaying = isPlaying,
                isCompact = isCompact,
                width = playBtnWidth,
                height = playBtnHeight,
                palette = palette,
                onTogglePlay = onTogglePlay,
                onStopAndReset = onStopAndReset
            )

            IconButton(
                onClick = onNext,
                modifier = Modifier.size(skipBtnSize)
            ) {
                Icon(
                    imageVector = Icons.Default.SkipNext,
                    contentDescription = stringResource(R.string.cd_next),
                    tint = palette.primaryContentColor,
                    modifier = Modifier.size(if (isCompact) 28.dp else 30.dp)
                )
            }

            val repeatIconRes = when (repeatMode) {
                Player.REPEAT_MODE_ONE -> R.drawable.ic_repeat_one
                Player.REPEAT_MODE_ALL -> R.drawable.ic_repeat_all
                else -> R.drawable.ic_repeat
            }
            IconButton(
                onClick = onToggleRepeat,
                modifier = Modifier.size(secondaryBtnSize)
            ) {
                Icon(
                    painter = painterResource(repeatIconRes),
                    contentDescription = stringResource(R.string.cd_repeat),
                    tint = if (repeatMode == Player.REPEAT_MODE_OFF) palette.secondaryContentColor else palette.accentColor,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // Right Utilities: Sleep Timer + Queue
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)
        ) {
            onShowSleepTimer?.let { showSleepTimer ->
                SleepTimerUtilityControl(
                    sleepTimerMinutes = sleepTimerMinutes,
                    sleepTimerRemainingSecFlow = sleepTimerRemainingSecFlow,
                    isActive = isActive,
                    palette = palette,
                    onShowSleepTimer = showSleepTimer,
                    buttonSize = pillHeight,
                    pillHeight = pillHeight,
                    pillIconSize = 18.dp,
                    buttonIconSize = 20.dp,
                    pillHorizontalPadding = 10.dp,
                    sleepTimerMinutesFlow = sleepTimerMinutesFlow,
                )
            }

            TabletModePillButton(
                icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                label = if (showPillTextLabels) stringResource(R.string.cd_queue_short) else null,
                contentDescription = stringResource(R.string.cd_queue),
                selected = showQueue,
                palette = palette,
                height = pillHeight,
                onClick = onToggleQueue
            )
        }
    }
}
