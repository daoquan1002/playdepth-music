/**
 * NowPlayingControls — Top bar, cover cards, metadata block, transport, and utility controls for Now Playing.
 *
 * @remarks
 * Extracted from [NowPlayingSheet] while keeping every public/internal Composable signature,
 * palette binding, and phase-deferred GPU animation behavior identical.
 */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalUiRenderCapabilities
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette

import com.quandot.musicplayer.core.designsystem.components.MARQUEE_INITIAL_DELAY_MS
import com.quandot.musicplayer.core.designsystem.components.MARQUEE_REPEAT_DELAY_MS
import com.quandot.musicplayer.core.designsystem.components.MarqueeFadingText

// ═══ Constants ═══
private val COMPACT_TITLE_SLOT_SP = 34.sp
private val STANDARD_TITLE_SLOT_SP = 36.sp
private val COMPACT_ARTIST_SLOT_SP = 24.sp
private val STANDARD_ARTIST_SLOT_SP = 27.sp

// ═══ Player Sub-components ═══

/**
 * Single-pass portrait Modern layout that decouples the album cover slot from the variable-height
 * audio badges + title + artist area so the artwork never shifts or resizes across track changes,
 * while Lyrics and Queue still use the exact remaining space above the live metadata block.
 */
@Composable
internal fun ModernPortraitFixedCoverLayout(
    nominalMetaReservePx: Int,
    centerMetaBlock: Boolean = false,
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit,
    coverSlot: @Composable () -> Unit,
    overlaySlot: @Composable () -> Unit,
    metaBlock: @Composable () -> Unit,
    lowerControls: @Composable () -> Unit
) {
    Layout(
        content = {
            Box(modifier = Modifier.fillMaxWidth()) { topBar() }
            Box(modifier = Modifier.fillMaxWidth()) { lowerControls() }
            Box(modifier = Modifier.fillMaxWidth()) { metaBlock() }
            Box { coverSlot() }
            Box { overlaySlot() }
        },
        modifier = modifier
    ) { measurables, constraints ->
        val totalW = constraints.maxWidth
        val totalH = constraints.maxHeight
        val looseWidth = Constraints(minWidth = totalW, maxWidth = totalW, minHeight = 0, maxHeight = totalH)

        val topBarPlaceable = measurables[0].measure(looseWidth)
        val lowerPlaceable = measurables[1].measure(looseWidth)
        val metaPlaceable = measurables[2].measure(looseWidth)

        val coverSlotH = (totalH - topBarPlaceable.height - lowerPlaceable.height - maxOf(nominalMetaReservePx, metaPlaceable.height))
            .coerceAtLeast(0)
        val coverPlaceable = measurables[3].measure(
            Constraints.fixed(width = totalW, height = coverSlotH)
        )

        val lowerY = (totalH - lowerPlaceable.height).coerceAtLeast(0)
        val metaY = if (centerMetaBlock) {
            val gapTop = topBarPlaceable.height + coverSlotH
            (gapTop + (lowerY - gapTop - metaPlaceable.height) / 2)
                .coerceIn(topBarPlaceable.height, (lowerY - metaPlaceable.height).coerceAtLeast(topBarPlaceable.height))
        } else {
            (lowerY - metaPlaceable.height).coerceAtLeast(topBarPlaceable.height)
        }

        val overlaySlotH = (metaY - topBarPlaceable.height).coerceAtLeast(0)
        val overlayPlaceable = measurables[4].measure(
            Constraints.fixed(width = totalW, height = overlaySlotH)
        )

        layout(totalW, totalH) {
            coverPlaceable.placeRelative(0, topBarPlaceable.height)
            overlayPlaceable.placeRelative(0, topBarPlaceable.height)
            topBarPlaceable.placeRelative(0, 0)
            metaPlaceable.placeRelative(0, metaY)
            lowerPlaceable.placeRelative(0, lowerY)
        }
    }
}

@Composable
internal fun NowPlayingTopBar(
    albumTitle: String,
    marqueeIterations: Int,
    palette: NowPlayingPalette,
    onDismissRequest: () -> Unit,
    onMoreClick: (() -> Unit)? = null,
    compact: Boolean,
    fadeOverlayColor: Color? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = if (compact) 0.dp else 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onDismissRequest,
            modifier = Modifier.size(if (compact) 40.dp else 48.dp)
        ) {
            Icon(
                Icons.Default.ExpandMore,
                contentDescription = stringResource(R.string.cd_collapse),
                tint = palette.primaryContentColor,
                modifier = Modifier.size(if (compact) 26.dp else 30.dp)
            )
        }

        MarqueeFadingText(
            text = albumTitle,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = palette.secondaryContentColor,
            marqueeIterations = marqueeIterations,
            repeatDelayMillis = MARQUEE_REPEAT_DELAY_MS,
            initialDelayMillis = MARQUEE_INITIAL_DELAY_MS,
            centered = true,
            edgeFadeWidth = 14.dp,
            fadeOverlayColor = fadeOverlayColor,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp)
        )

        if (onMoreClick != null) {
            IconButton(
                onClick = onMoreClick,
                modifier = Modifier.size(if (compact) 40.dp else 48.dp)
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = stringResource(R.string.action_more),
                    tint = palette.secondaryContentColor,
                    modifier = Modifier.size(if (compact) 22.dp else 24.dp)
                )
            }
        } else {
            Spacer(modifier = Modifier.size(if (compact) 40.dp else 48.dp))
        }
    }
}

@Composable
internal fun NowPlayingMetadataBlock(
    song: Song,
    marqueeIterations: Int,
    isCompact: Boolean,
    palette: NowPlayingPalette,
    onClick: (() -> Unit)?,
    fadeOverlayColor: Color? = null,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val titleSlotHeight = with(density) { (if (isCompact) COMPACT_TITLE_SLOT_SP else STANDARD_TITLE_SLOT_SP).toDp() }
    val artistSlotHeight = with(density) { (if (isCompact) COMPACT_ARTIST_SLOT_SP else STANDARD_ARTIST_SLOT_SP).toDp() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .then(
                if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
            )
    ) {
        MarqueeFadingText(
            text = song.title,
            style = if (isCompact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = palette.primaryContentColor,
            marqueeIterations = marqueeIterations,
            repeatDelayMillis = MARQUEE_REPEAT_DELAY_MS,
            initialDelayMillis = MARQUEE_INITIAL_DELAY_MS,
            edgeFadeWidth = 12.dp,
            fadeOverlayColor = fadeOverlayColor,
            modifier = Modifier
                .fillMaxWidth()
                .height(titleSlotHeight)
        )
        Spacer(modifier = Modifier.height(if (isCompact) 1.dp else 2.dp))
        MarqueeFadingText(
            text = localizedArtistName(song.artist),
            style = if (isCompact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            color = palette.secondaryContentColor,
            marqueeIterations = marqueeIterations,
            repeatDelayMillis = MARQUEE_REPEAT_DELAY_MS,
            initialDelayMillis = MARQUEE_INITIAL_DELAY_MS,
            edgeFadeWidth = 12.dp,
            fadeOverlayColor = fadeOverlayColor,
            modifier = Modifier
                .fillMaxWidth()
                .height(artistSlotHeight)
        )
    }
}
