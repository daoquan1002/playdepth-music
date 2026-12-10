/**
 * MusicLibraryCollectionsTabs — Albums, Artists, Genres, and Years library tab layouts.
 *
 * @remarks
 * Renders collection grids and lists with hoisted shapes, lightweight `Box` badges, and remembered
 * item click callbacks to keep lazy flings allocation-free.
 *
 * @see MusicLibraryScreen
 * @see CompactCategoryCard
 */
package com.quandot.musicplayer.feature.library.ui

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.audio.SongQualityBadge
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.ArtistAvatarImage
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.core.designsystem.components.rememberIsFastScrolling
import com.quandot.musicplayer.core.common.isUnknownGenreName
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.common.localizedGenreName

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.YearGroup
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.feature.library.ui.components.CompactCategoryCard
import com.quandot.musicplayer.feature.library.ui.components.EmptyLibraryMessage
import com.quandot.musicplayer.feature.library.ui.components.LibraryListTopFade
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.feature.library.ui.components.SongQualityBadgePill


// ═══ Albums Grid View ═══

@Composable
fun AlbumsGridView(
    albums: List<Album>,
    onAlbumClick: (Album) -> Unit,
    albumQualityBadges: Map<Long, SongQualityBadge> = emptyMap(),
    gridState: LazyGridState = rememberLazyGridState(),
    getBubbleText: ((Int) -> String)? = { idx -> albums.getOrNull(idx)?.indexLetter ?: DEFAULT_INDEX_BUBBLE },
) {
    if (albums.isEmpty()) {
        EmptyLibraryMessage(stringResource(R.string.empty_no_albums))
        return
    }

    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val coverCorner = if (layout.isTabletOrExpanded) 14.dp else 12.dp
    val coverShape = remember(coverCorner) { RoundedCornerShape(coverCorner) }
    val isFastScrolling = rememberIsFastScrolling(gridState)

    Box(modifier = Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalFastScrollingState provides isFastScrolling) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(layout.coverGridColumns),
                contentPadding = paneContentPadding(
                    baseHorizontal = layout.horizontalPadding,
                    bottom = bottomPadding,
                ),
                horizontalArrangement = Arrangement.spacedBy(if (layout.isTabletOrExpanded) 16.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (layout.isTabletOrExpanded) 16.dp else 14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    items = albums,
                    key = { it.id },
                    contentType = { "album" },
                ) { album ->
                    AlbumGridCard(
                        album = album,
                        qualityBadge = albumQualityBadges[album.id],
                        coverShape = coverShape,
                        onAlbumClick = onAlbumClick,
                    )
                }
            }
        }

        LibraryListTopFade(gridState = gridState)

        LibraryFastScroller(
            gridState = gridState,
            modifier = Modifier.align(Alignment.TopEnd),
            getBubbleText = getBubbleText,
        )
    }
}

@Composable
private fun AlbumGridCard(
    album: Album,
    qualityBadge: SongQualityBadge?,
    coverShape: RoundedCornerShape,
    onAlbumClick: (Album) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val onClickItem = remember(album.id, onAlbumClick) { { onAlbumClick(album) } }

    Column(
        modifier = Modifier.noRippleClickable(onClick = onClickItem),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            AlbumArtImage(
                album = album,
                icon = Icons.Default.Album,
                bucket = ArtResolutionBucket.CARD,
                shape = coverShape,
                modifier = Modifier.fillMaxSize(),
            )
            qualityBadge?.let {
                SongQualityBadgePill(
                    badge = it,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = localizedAlbumName(album.title),
            style = typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = pluralStringResource(
                R.plurals.album_card_subtitle,
                album.songCount,
                localizedArtistName(album.artist),
                album.songCount,
            ),
            style = typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ═══ Artists List View ═══

/** List layout for the Artists tab. */
@Composable
fun ArtistsListView(
    artists: List<Artist>,
    onArtistClick: (Artist) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    getBubbleText: ((Int) -> String)? = { idx -> artists.getOrNull(idx)?.indexLetter ?: DEFAULT_INDEX_BUBBLE },
) {
    if (artists.isEmpty()) {
        EmptyLibraryMessage(stringResource(R.string.empty_no_artists))
        return
    }

    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val rowWidthModifier = if (layout.isTabletOrExpanded) {
        Modifier.widthIn(max = layout.maxListContentWidth).fillMaxWidth()
    } else {
        Modifier.fillMaxWidth()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = paneContentPadding(
                baseHorizontal = layout.horizontalPadding,
                bottom = bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            items(
                items = artists,
                key = { it.name },
                contentType = { "artist" },
            ) { artist ->
                ArtistListRow(
                    artist = artist,
                    modifier = rowWidthModifier,
                    onArtistClick = onArtistClick,
                )
            }
        }

        LibraryListTopFade(listState = listState)

        LibraryFastScroller(
            listState = listState,
            modifier = Modifier.align(Alignment.TopEnd),
            getBubbleText = getBubbleText,
        )
    }
}

@Composable
private fun ArtistListRow(
    artist: Artist,
    onArtistClick: (Artist) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val onClickItem = remember(artist.name, onArtistClick) { { onArtistClick(artist) } }

    Row(
        modifier = modifier
            .noRippleClickable(onClick = onClickItem)
            .padding(vertical = 6.dp, horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ArtistAvatarImage(modifier = Modifier.size(48.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = localizedArtistName(artist.name),
                style = typography.bodyLarge,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    R.string.artist_summary_format,
                    pluralStringResource(R.plurals.song_count, artist.songCount, artist.songCount),
                    pluralStringResource(R.plurals.album_count, artist.albumCount, artist.albumCount),
                ),
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }

        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp),
        )
    }
}

// ═══ Genres Grid View ═══

/** Adaptive card grid for the Genres tab. */
@Composable
fun GenresGridView(
    genres: List<Genre>,
    onGenreClick: (Genre) -> Unit,
    gridState: LazyGridState = rememberLazyGridState(),
    getBubbleText: ((Int) -> String)? = { idx -> genres.getOrNull(idx)?.indexLetter ?: DEFAULT_INDEX_BUBBLE },
) {
    if (genres.isEmpty()) {
        EmptyLibraryMessage(stringResource(R.string.empty_no_genres))
        return
    }

    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current

    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(layout.compactCardColumns),
            contentPadding = paneContentPadding(
                baseHorizontal = layout.horizontalPadding,
                bottom = bottomPadding,
            ),
            horizontalArrangement = Arrangement.spacedBy(if (layout.isTabletOrExpanded) 14.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (layout.isTabletOrExpanded) 14.dp else 12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(genres, key = { it.name }, contentType = { "genre" }) { genre ->
                val colorScheme = MaterialTheme.colorScheme
                val isUnknown = isUnknownGenreName(genre.name)
                val onClickItem = remember(genre.name, onGenreClick) { { onGenreClick(genre) } }
                CompactCategoryCard(
                    icon = Icons.Default.MusicNote,
                    badgeContainerColor = if (isUnknown) colorScheme.surfaceVariant else colorScheme.primaryContainer,
                    badgeContentColor = if (isUnknown) colorScheme.onSurfaceVariant else colorScheme.onPrimaryContainer,
                    title = localizedGenreName(genre.name),
                    songCount = genre.songCount,
                    onClick = onClickItem,
                )
            }
        }

        LibraryListTopFade(gridState = gridState)

        LibraryFastScroller(
            gridState = gridState,
            modifier = Modifier.align(Alignment.TopEnd),
            getBubbleText = getBubbleText,
        )
    }
}

// ═══ Years Grid View ═══

/** Adaptive card grid for the Release Years tab. */
@Composable
fun YearsGridView(
    years: List<YearGroup>,
    onYearClick: (YearGroup) -> Unit,
    gridState: LazyGridState = rememberLazyGridState(),
    getBubbleText: ((Int) -> String)? = { idx ->
        years.getOrNull(idx)?.year?.takeIf { it > 0 }?.toString() ?: DEFAULT_INDEX_BUBBLE
    },
) {
    if (years.isEmpty()) {
        EmptyLibraryMessage(stringResource(R.string.empty_no_years))
        return
    }

    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current

    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(layout.compactCardColumns),
            contentPadding = paneContentPadding(
                baseHorizontal = layout.horizontalPadding,
                bottom = bottomPadding,
            ),
            horizontalArrangement = Arrangement.spacedBy(if (layout.isTabletOrExpanded) 14.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (layout.isTabletOrExpanded) 14.dp else 12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(years, key = { it.year }, contentType = { "year" }) { yg ->
                val colorScheme = MaterialTheme.colorScheme
                val isUnknown = yg.year <= 0
                val title = if (!isUnknown) yg.year.toString() else stringResource(R.string.year_unknown)
                val onClickItem = remember(yg.year, onYearClick) { { onYearClick(yg) } }
                CompactCategoryCard(
                    icon = Icons.Default.CalendarToday,
                    badgeContainerColor = if (isUnknown) colorScheme.surfaceVariant else colorScheme.secondaryContainer,
                    badgeContentColor = if (isUnknown) colorScheme.onSurfaceVariant else colorScheme.onSecondaryContainer,
                    title = title,
                    songCount = yg.songCount,
                    onClick = onClickItem,
                )
            }
        }

        LibraryListTopFade(gridState = gridState)

        LibraryFastScroller(
            gridState = gridState,
            modifier = Modifier.align(Alignment.TopEnd),
            getBubbleText = getBubbleText,
        )
    }
}



