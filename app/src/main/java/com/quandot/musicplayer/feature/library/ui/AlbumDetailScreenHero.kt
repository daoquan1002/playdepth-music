/** AlbumDetailScreenHero — Album hero header, song row, and track filter/sort helpers for [AlbumDetailScreen]. */
package com.quandot.musicplayer.feature.library.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.QueueEqualizerIndicator
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.AlbumSortOption
import com.quandot.musicplayer.core.model.NATURAL_TEXT_COMPARATOR
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.feature.library.ui.components.SONG_ROW_DURATION_END_OFFSET
import com.quandot.musicplayer.feature.library.ui.components.SONG_ROW_ITEM_GAP
import com.quandot.musicplayer.feature.library.ui.components.SongDurationColumn
import com.quandot.musicplayer.feature.library.ui.components.SongRowMoreButton

// ═══ Constants & Shapes ═══
internal const val NO_TRACK_NUMBER_LABEL = "-"

internal val ALBUM_ARTIST_CHIP_SHAPE = RoundedCornerShape(8.dp)

internal val ALBUM_BUTTON_PILL_SHAPE = RoundedCornerShape(22.dp)

internal val ALBUM_SONG_ROW_SHAPE = RoundedCornerShape(12.dp)

internal val ALBUM_SONG_THUMB_SHAPE = RoundedCornerShape(8.dp)

internal val ALBUM_HERO_SHAPE_TABLET = RoundedCornerShape(22.dp)

internal val ALBUM_HERO_SHAPE_LANDSCAPE = RoundedCornerShape(16.dp)

internal val ALBUM_HERO_SHAPE_PHONE = RoundedCornerShape(18.dp)

// ═══ Album Centered Hero ═══
@Composable
internal fun AlbumCenteredHeroContent(
    album: Album,
    sortedSongs: List<Song>,
    displaySongCount: Int,
    formattedTotalDuration: String,
    isCompactHeight: Boolean,
    isLandscapePane: Boolean,
    isTablet: Boolean,
    viewModel: MusicViewModel,
    onArtistClick: ((String) -> Unit)?,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val artSize = when {
        isTablet && isCompactHeight -> 208.dp
        isTablet -> 244.dp
        isLandscapePane && isCompactHeight -> 124.dp
        isLandscapePane -> 148.dp
        isCompactHeight -> 188.dp
        else -> 232.dp
    }
    val artShape = when {
        isTablet -> ALBUM_HERO_SHAPE_TABLET
        isLandscapePane -> ALBUM_HERO_SHAPE_LANDSCAPE
        else -> ALBUM_HERO_SHAPE_PHONE
    }
    val yearSongsText = if (album.year > 0) {
        pluralStringResource(R.plurals.album_year_songs, displaySongCount, album.year, displaySongCount)
    } else {
        pluralStringResource(R.plurals.song_count, displaySongCount, displaySongCount)
    }
    val metaSummary = if (formattedTotalDuration.isNotBlank()) {
        "$yearSongsText • $formattedTotalDuration"
    } else {
        yearSongsText
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                top = if (isLandscapePane) 4.dp else 8.dp,
                bottom = if (isLandscapePane) 8.dp else 16.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(artSize)
                .background(colorScheme.surfaceContainerLow, artShape)
                .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.24f), artShape),
        ) {
            AlbumArtImage(
                album = album,
                bucket = ArtResolutionBucket.CARD,
                shape = artShape,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Spacer(modifier = Modifier.height(if (isLandscapePane) 12.dp else 18.dp))

        Text(
            text = localizedAlbumName(album.title),
            style = when {
                isTablet -> typography.headlineMedium
                isLandscapePane -> typography.titleLarge
                else -> typography.headlineSmall
            },
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (isLandscapePane) 4.dp else 12.dp),
        )

        Spacer(modifier = Modifier.height(if (isLandscapePane) 2.dp else 4.dp))

        val canOpenArtist = onArtistClick != null &&
            album.artist.isNotBlank() &&
            !isUnknownArtistName(album.artist)
        Box(
            modifier = Modifier
                .padding(horizontal = if (isLandscapePane) 4.dp else 12.dp)
                .clip(ALBUM_ARTIST_CHIP_SHAPE)
                .then(
                    if (canOpenArtist) Modifier.noRippleClickable { onArtistClick(album.artist) }
                    else Modifier,
                )
                .padding(horizontal = 10.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = localizedArtistName(album.artist),
                style = if (isTablet) typography.titleMedium else typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.primary,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(modifier = Modifier.height(2.dp))

        Text(
            text = metaSummary,
            style = typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (isLandscapePane) 4.dp else 12.dp),
        )

        Spacer(modifier = Modifier.height(if (isLandscapePane) 12.dp else 18.dp))

        val btnModifier = if (isTablet) {
            Modifier.widthIn(min = 152.dp).height(44.dp)
        } else {
            Modifier.weight(1f).height(if (isLandscapePane) 40.dp else 44.dp)
        }
        val btnContentPadding = PaddingValues(
            horizontal = if (isLandscapePane) 12.dp else 18.dp,
            vertical = if (isLandscapePane) 8.dp else 10.dp,
        )
        Row(
            modifier = if (isTablet) {
                Modifier.fillMaxWidth()
            } else {
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isLandscapePane) 0.dp else 4.dp)
            },
            horizontalArrangement = Arrangement.spacedBy(
                space = if (isLandscapePane) 8.dp else 12.dp,
                alignment = Alignment.CenterHorizontally,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = { if (sortedSongs.isNotEmpty()) viewModel.playAll(sortedSongs, sourceName = album.title) },
                enabled = sortedSongs.isNotEmpty(),
                shape = ALBUM_BUTTON_PILL_SHAPE,
                contentPadding = btnContentPadding,
                modifier = btnModifier,
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.action_play_all),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            FilledTonalButton(
                onClick = { if (sortedSongs.isNotEmpty()) viewModel.shuffleAll(sortedSongs, sourceName = album.title) },
                enabled = sortedSongs.isNotEmpty(),
                shape = ALBUM_BUTTON_PILL_SHAPE,
                contentPadding = btnContentPadding,
                modifier = btnModifier,
            ) {
                Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(if (isLandscapePane) R.string.action_shuffle_short else R.string.action_shuffle),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ═══ Album Song Row ═══
@Composable
internal fun AlbumSongRow(
    song: Song,
    isCurrent: Boolean,
    isCurrentPlaying: Boolean,
    moreDesc: String,
    constrainWidth: Boolean,
    maxListContentWidth: Dp,
    onSongClick: (Song) -> Unit,
    onMoreClick: (Song) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val onClickItem = remember(song.id, onSongClick) { { onSongClick(song) } }
    val onMoreItem = remember(song.id, onMoreClick) { { onMoreClick(song) } }

    Row(
        modifier = Modifier
            .then(if (constrainWidth) Modifier.widthIn(max = maxListContentWidth) else Modifier)
            .fillMaxWidth()
            .then(
                if (isCurrent) Modifier.background(colorScheme.primary.copy(alpha = 0.12f), ALBUM_SONG_ROW_SHAPE)
                else Modifier,
            )
            .noRippleClickable(onClick = onClickItem)
            .padding(vertical = 9.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .then(
                    if (isCurrent) Modifier.background(colorScheme.primaryContainer, ALBUM_SONG_THUMB_SHAPE)
                    else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (isCurrent) {
                QueueEqualizerIndicator(
                    isPlaying = isCurrentPlaying,
                    barColor = colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(16.dp),
                )
            } else {
                Text(
                    text = if (song.trackNumber > 0) "${song.trackNumber}" else NO_TRACK_NUMBER_LABEL,
                    style = typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(modifier = Modifier.width(SONG_ROW_ITEM_GAP))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = typography.bodyLarge,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                color = if (isCurrent) colorScheme.primary else colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = localizedArtistName(song.artist),
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        SongDurationColumn(
            song = song,
            durationStyle = typography.labelMedium,
            durationColor = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(start = (SONG_ROW_ITEM_GAP - SONG_ROW_DURATION_END_OFFSET).coerceAtLeast(0.dp))
                .offset(x = SONG_ROW_DURATION_END_OFFSET),
        )

        SongRowMoreButton(
            contentDescription = moreDesc,
            tint = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant,
            onClick = onMoreItem,
        )
    }
}

// ═══ Filter & Sort Helpers ═══
internal fun buildAlbumFilterMeta(allSongs: List<Song>, album: Album): AlbumFilterMeta {
    val isUnknownAlbum = isUnknownAlbumName(album.title)
    val songs = allSongs.filter { song ->
        if (isUnknownAlbum) isUnknownAlbumName(song.album) || song.albumId == album.id
        else song.albumId == album.id
    }
    var hasAnyTrackNumber = false
    var firstArtist: String? = null
    var hasMultipleArtists = false
    var totalDurationMs = 0L
    for (i in songs.indices) {
        val song = songs[i]
        if (song.trackNumber > 0) hasAnyTrackNumber = true
        totalDurationMs += song.duration
        if (!hasMultipleArtists) {
            val trimmed = song.artist.trim()
            if (trimmed.isNotEmpty()) {
                if (firstArtist == null) {
                    firstArtist = trimmed
                } else if (firstArtist != trimmed) {
                    hasMultipleArtists = true
                }
            }
        }
    }
    val defaultSortOption = if (hasAnyTrackNumber) AlbumSortOption.TRACK_NUMBER else AlbumSortOption.TITLE_AZ
    val availableSortOptions = buildList {
        if (hasAnyTrackNumber) add(AlbumSortOption.TRACK_NUMBER)
        add(AlbumSortOption.TITLE_AZ)
        add(AlbumSortOption.TITLE_ZA)
        if (hasMultipleArtists) add(AlbumSortOption.ARTIST)
        add(AlbumSortOption.DATE_ADDED)
        add(AlbumSortOption.DURATION)
    }
    return AlbumFilterMeta(
        songs = songs,
        availableSortOptions = availableSortOptions,
        defaultSortOption = defaultSortOption,
        totalDurationMs = totalDurationMs,
        isResolved = true,
    )
}

internal fun sortAlbumSongs(songs: List<Song>, sortOption: AlbumSortOption): List<Song> = when (sortOption) {
    AlbumSortOption.TRACK_NUMBER -> songs.sortedWith(
        compareBy<Song> { if (it.trackNumber > 0) 0 else 1 }
            .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
            .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
            .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
    )
    AlbumSortOption.TITLE_AZ -> songs.sortedWith(compareBy(NATURAL_TEXT_COMPARATOR) { it.title })
    AlbumSortOption.TITLE_ZA -> songs.sortedWith(
        compareByDescending<Song, String>(NATURAL_TEXT_COMPARATOR) { it.title },
    )
    AlbumSortOption.ARTIST -> songs.sortedWith(
        compareBy<Song> { if (isUnknownArtistName(it.artist)) 1 else 0 }
            .thenBy(NATURAL_TEXT_COMPARATOR) { it.artist }
            .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
            .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
            .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
    )
    AlbumSortOption.DATE_ADDED -> songs.sortedWith(
        compareByDescending<Song> { it.dateAdded }
            .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
    )
    AlbumSortOption.DURATION -> songs.sortedWith(
        compareByDescending<Song> { it.duration }
            .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
    )
}
