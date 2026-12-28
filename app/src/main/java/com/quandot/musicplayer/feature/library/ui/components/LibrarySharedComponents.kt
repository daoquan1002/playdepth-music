/** LibrarySharedComponents — Shared top fade overlays, empty library placeholders, and compact category cards. */
package com.quandot.musicplayer.feature.library.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.audio.SongQualityBadge
import com.quandot.musicplayer.core.designsystem.components.DSD_BADGE_COLOR
import com.quandot.musicplayer.core.designsystem.components.HI_RES_BADGE_COLOR
import com.quandot.musicplayer.core.designsystem.components.HQ_BADGE_COLOR
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.ThemedArtworkIcon

import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.feature.library.ui.MusicLibraryScreen

import com.quandot.musicplayer.core.designsystem.components.NoRippleSurface

// ═══ Constants ═══
private val CATEGORY_CARD_SHAPE = RoundedCornerShape(16.dp)
private val CATEGORY_BADGE_SHAPE = RoundedCornerShape(10.dp)
private val QUALITY_BADGE_SHAPE = RoundedCornerShape(4.dp)
internal val SONG_ROW_ITEM_GAP = 14.dp
private val MORE_ICON_INNER_INSET = 10.dp
private val MORE_BUTTON_SIDE_PADDING = 4.dp
internal val SONG_ROW_MORE_END_OFFSET = 4.dp
internal val SONG_ROW_DURATION_END_OFFSET =
    (MORE_ICON_INNER_INSET + MORE_BUTTON_SIDE_PADDING + SONG_ROW_MORE_END_OFFSET - SONG_ROW_ITEM_GAP)
        .coerceAtLeast(0.dp)

// ═══ Top List Fade Overlays ═══

/**
 * Soft top edge fade shown beneath the action bar once a library list scrolls.
 */


// ═══ Empty Library State Placeholder ═══

/**
 * Empty library placeholder message displayed when tabs contain zero items.
 */
@Composable
internal fun EmptyLibraryMessage(
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Default.MusicNote,
) {
    val bottomPadding = LocalBottomContentPadding.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(modifier)
            .padding(
                start = 32.dp,
                top = 16.dp,
                end = 32.dp,
                bottom = bottomPadding + 48.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(52.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

// ═══ Compact Category Card ═══

/**
 * Compact category card for Genre and Year collection items.
 */
@Composable
internal fun CompactCategoryCard(
    @DrawableRes iconRes: Int,
    title: String,
    songCount: Int,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    NoRippleSurface(
        onClick = onClick,
        shape = CATEGORY_CARD_SHAPE,
        color = colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 112.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ThemedArtworkIcon(
                iconRes = iconRes,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CATEGORY_BADGE_SHAPE),
            )
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = pluralStringResource(R.plurals.song_count, songCount, songCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ═══ Audio Quality & Duration Badges ═══

/**
 * Compact `HR` / `HQ` / `DSD` pill badge for library lists and album cards.
 */
@Composable
internal fun SongQualityBadgePill(
    badge: SongQualityBadge,
    modifier: Modifier = Modifier,
) {
    val containerColor = when (badge) {
        SongQualityBadge.HI_RES -> HI_RES_BADGE_COLOR
        SongQualityBadge.HQ -> HQ_BADGE_COLOR
        SongQualityBadge.DSD -> DSD_BADGE_COLOR
    }
    Box(
        modifier = modifier
            .background(containerColor, QUALITY_BADGE_SHAPE)
            .padding(horizontal = 4.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = badge.label,
            color = Color.Black,
            fontSize = 9.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.3.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Right-aligned track duration column placing an optional [SongQualityBadgePill] above the duration.
 */
@Composable
internal fun SongDurationColumn(
    song: Song,
    durationStyle: TextStyle,
    durationColor: Color,
    modifier: Modifier = Modifier,
) {
    val qualityBadge = remember(
        song.id,
        song.codec,
        song.bitDepth,
        song.sampleRate,
        song.path,
    ) {
        AudioSpecsHelper.resolveSongQualityBadge(song)
    }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        qualityBadge?.let { SongQualityBadgePill(badge = it) }
        Text(
            text = song.formattedDuration,
            style = durationStyle,
            color = durationColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Compact trailing overflow button aligned so the visible three dots have balanced horizontal
 * padding matching [SONG_ROW_ITEM_GAP].
 */
@Composable
internal fun SongRowMoreButton(
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    endOffset: Dp = SONG_ROW_MORE_END_OFFSET,
) {
    Box(
        modifier = modifier
            .size(width = 24.dp + (MORE_BUTTON_SIDE_PADDING * 2), height = 40.dp)
            .offset(x = endOffset)
            .clickable(
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Default.MoreVert,
            contentDescription = contentDescription,
            tint = tint,
        )
    }
}
