/** NowPlayingControls — Top bar, cover cards, metadata block, transport, and utility controls for Now Playing. */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.designsystem.components.MARQUEE_INITIAL_DELAY_MS
import com.quandot.musicplayer.core.designsystem.components.MARQUEE_REPEAT_DELAY_MS
import com.quandot.musicplayer.core.designsystem.components.MarqueeFadingText
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
private val COMPACT_TITLE_SLOT_SP = 34.sp
private val STANDARD_TITLE_SLOT_SP = 36.sp
private val COMPACT_ARTIST_SLOT_SP = 24.sp
private val STANDARD_ARTIST_SLOT_SP = 27.sp
private val COMPACT_TOP_BAR_BUTTON_SIZE = 38.dp
private val STANDARD_TOP_BAR_BUTTON_SIZE = 42.dp
private val TOP_BAR_VISUAL_CONTENT_SP = 18.sp

// ═══ Player Sub-components ═══

/**
 * Estimates the touch-target whitespace below the visible album title and icons inside
 * [NowPlayingTopBar] so portrait cover centering aligns with the bar's visual bottom edge.
 */
@Composable
internal fun rememberTopBarVisualBottomInsetPx(compact: Boolean): Int {
    val density = LocalDensity.current
    val buttonSize = if (compact) COMPACT_TOP_BAR_BUTTON_SIZE else STANDARD_TOP_BAR_BUTTON_SIZE
    return remember(density, compact) {
        with(density) {
            ((buttonSize.toPx() - TOP_BAR_VISUAL_CONTENT_SP.toPx()) * 0.5f)
                .roundToInt()
                .coerceAtLeast(0)
        }
    }
}

/**
 * Single-pass portrait Modern layout that decouples the album cover slot from the variable-height
 * audio badges + title + artist area while centering the artwork optically between the visual
 * bottom of the album title bar and the visual top of the badges/metadata block.
 */
@Composable
internal fun ModernPortraitFixedCoverLayout(
    nominalMetaReservePx: Int,
    modifier: Modifier = Modifier,
    centerMetaBlock: Boolean = false,
    topBarVisualBottomInsetPx: Int = 0,
    metaVisualTopInsetPx: Int = 0,
    matchOverlayToSquareCover: Boolean = false,
    topBar: @Composable () -> Unit,
    coverSlot: @Composable () -> Unit,
    overlaySlot: @Composable () -> Unit,
    metaBlock: @Composable () -> Unit,
    lowerControls: @Composable () -> Unit,
) {
    Layout(
        content = {
            Box(modifier = Modifier.fillMaxWidth()) { topBar() }
            Box(modifier = Modifier.fillMaxWidth()) { lowerControls() }
            Box(modifier = Modifier.fillMaxWidth()) { metaBlock() }
            Box(modifier = Modifier.clipToBounds()) { coverSlot() }
            Box(modifier = Modifier.clipToBounds()) { overlaySlot() }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val totalW = constraints.maxWidth
        val totalH = constraints.maxHeight
        val looseWidth = Constraints(minWidth = totalW, maxWidth = totalW, minHeight = 0, maxHeight = totalH)

        val topBarPlaceable = measurables[0].measure(looseWidth)
        val lowerPlaceable = measurables[1].measure(looseWidth)
        val lowerY = (totalH - lowerPlaceable.height).coerceAtLeast(0)
        val maxMetaHeight = (lowerY - topBarPlaceable.height).coerceAtLeast(0)
        val metaPlaceable = measurables[2].measure(
            Constraints(minWidth = totalW, maxWidth = totalW, minHeight = 0, maxHeight = maxMetaHeight),
        )

        val reservedMetaH = maxOf(nominalMetaReservePx, metaPlaceable.height)
        val nominalMetaTop = (lowerY - reservedMetaH).coerceAtLeast(topBarPlaceable.height)
        val metaY = if (centerMetaBlock) {
            (nominalMetaTop + ((lowerY - nominalMetaTop - metaPlaceable.height) / 2))
                .coerceIn(topBarPlaceable.height, (lowerY - metaPlaceable.height).coerceAtLeast(topBarPlaceable.height))
        } else {
            (lowerY - metaPlaceable.height).coerceAtLeast(topBarPlaceable.height)
        }

        val visualTopY = (topBarPlaceable.height - topBarVisualBottomInsetPx).coerceAtLeast(0)
        val visualBottomY = (metaY + metaVisualTopInsetPx).coerceAtLeast(visualTopY)
        val visualMidY = (visualTopY + visualBottomY) / 2
        val availAboveMid = (visualMidY - topBarPlaceable.height).coerceAtLeast(0)
        val availBelowMid = (metaY - visualMidY).coerceAtLeast(0)
        val halfCoverSlotH = minOf(availAboveMid, availBelowMid)
        val coverSlotTop = (visualMidY - halfCoverSlotH).coerceIn(topBarPlaceable.height, metaY)
        val coverSlotH = (halfCoverSlotH * 2).coerceAtMost((metaY - coverSlotTop).coerceAtLeast(0))

        val coverPlaceable = measurables[3].measure(
            Constraints.fixed(width = totalW, height = coverSlotH),
        )
        val overlayH = if (matchOverlayToSquareCover) {
            minOf(totalW, coverSlotH)
        } else {
            (metaY - topBarPlaceable.height).coerceAtLeast(0)
        }
        val overlayTop = if (matchOverlayToSquareCover) {
            coverSlotTop + ((coverSlotH - overlayH) / 2)
        } else {
            topBarPlaceable.height
        }
        val overlayPlaceable = measurables[4].measure(
            Constraints.fixed(width = totalW, height = overlayH),
        )

        layout(totalW, totalH) {
            coverPlaceable.placeRelative(0, coverSlotTop)
            overlayPlaceable.placeRelative(0, overlayTop)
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
    compact: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    onMoreClick: (() -> Unit)? = null,
    fadeOverlayColor: Color? = null,
) {
    val buttonSize = if (compact) COMPACT_TOP_BAR_BUTTON_SIZE else STANDARD_TOP_BAR_BUTTON_SIZE
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = if (compact) 0.dp else 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TopBarCircleButton(
            icon = Icons.Default.ExpandMore,
            contentDescription = stringResource(R.string.cd_collapse),
            palette = palette,
            buttonSize = buttonSize,
            iconSize = if (compact) 22.dp else 24.dp,
            onClick = onDismissRequest,
        )

        MarqueeFadingText(
            text = albumTitle,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = palette.secondaryContentColor,
            marqueeIterations = marqueeIterations,
            repeatDelayMillis = MARQUEE_REPEAT_DELAY_MS,
            initialDelayMillis = MARQUEE_INITIAL_DELAY_MS,
            centered = true,
            edgeFadeWidth = 20.dp,
            fadeOverlayColor = fadeOverlayColor,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = if (compact) 6.dp else 8.dp),
        )

        if (onMoreClick != null) {
            TopBarCircleButton(
                icon = Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.action_more),
                palette = palette,
                buttonSize = buttonSize,
                iconSize = if (compact) 19.dp else 21.dp,
                onClick = onMoreClick,
            )
        } else {
            Spacer(modifier = Modifier.size(buttonSize))
        }
    }
}

@Composable
private fun TopBarCircleButton(
    icon: ImageVector,
    contentDescription: String,
    palette: NowPlayingPalette,
    buttonSize: Dp,
    iconSize: Dp,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = palette.topBarButtonContainerColor,
        contentColor = palette.topBarButtonContentColor,
        shadowElevation = 0.dp,
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(buttonSize),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = palette.topBarButtonContentColor,
                modifier = Modifier.size(iconSize),
            )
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
    modifier: Modifier = Modifier,
    fadeOverlayColor: Color? = null,
) {
    val density = LocalDensity.current
    val titleSlotHeight = with(density) { (if (isCompact) COMPACT_TITLE_SLOT_SP else STANDARD_TITLE_SLOT_SP).toDp() }
    val artistSlotHeight = with(density) { (if (isCompact) COMPACT_ARTIST_SLOT_SP else STANDARD_ARTIST_SLOT_SP).toDp() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .then(
                if (onClick != null) Modifier.noRippleClickable(onClick = onClick) else Modifier,
            ),
    ) {
        MarqueeFadingText(
            text = song.title,
            style = if (isCompact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = palette.primaryContentColor,
            marqueeIterations = marqueeIterations,
            repeatDelayMillis = MARQUEE_REPEAT_DELAY_MS,
            initialDelayMillis = MARQUEE_INITIAL_DELAY_MS,
            edgeFadeWidth = 24.dp,
            fadeOverlayColor = fadeOverlayColor,
            resetKey = song.instanceId,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = titleSlotHeight),
        )
        Spacer(modifier = Modifier.height(if (isCompact) 1.dp else 2.dp))
        MarqueeFadingText(
            text = localizedArtistName(song.artist),
            style = if (isCompact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            color = palette.secondaryContentColor,
            marqueeIterations = marqueeIterations,
            repeatDelayMillis = MARQUEE_REPEAT_DELAY_MS,
            initialDelayMillis = MARQUEE_INITIAL_DELAY_MS,
            edgeFadeWidth = 22.dp,
            fadeOverlayColor = fadeOverlayColor,
            resetKey = song.instanceId,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = artistSlotHeight),
        )
    }
}
