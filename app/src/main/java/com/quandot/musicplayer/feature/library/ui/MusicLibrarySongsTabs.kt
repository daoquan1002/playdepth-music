/** MusicLibrarySongsTabs — Songs tab list and grid display views for the music library screen. */
package com.quandot.musicplayer.feature.library.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.audio.SongQualityBadge
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.LazyGridArtPrefetchEffect
import com.quandot.musicplayer.core.designsystem.components.LazyListArtPrefetchEffect
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.core.designsystem.components.QueueEqualizerIndicator
import com.quandot.musicplayer.core.designsystem.components.rememberIsFastScrolling
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName

import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.feature.library.ui.components.EmptyLibraryMessage
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.feature.library.ui.components.SONG_ROW_DURATION_END_OFFSET
import com.quandot.musicplayer.feature.library.ui.components.SONG_ROW_ITEM_GAP
import com.quandot.musicplayer.feature.library.ui.components.SongDurationColumn
import com.quandot.musicplayer.feature.library.ui.components.SongQualityBadgePill
import com.quandot.musicplayer.feature.library.ui.components.SongRowMoreButton

// ═══ Layout Shapes & Row Playback Bitmask ═══
private val SONG_ROW_SHAPE = RoundedCornerShape(12.dp)
private val SONG_THUMB_SHAPE = RoundedCornerShape(8.dp)
internal const val ROW_FLAG_CURRENT = 1
internal const val ROW_FLAG_PLAYING = 2

internal fun computeRowPlaybackFlags(
    songId: Long,
    currentSongId: Long?,
    isPlaying: Boolean,
): Int {
    if (currentSongId != songId) return 0
    return if (isPlaying) ROW_FLAG_CURRENT or ROW_FLAG_PLAYING else ROW_FLAG_CURRENT
}

// ═══ Songs List View Composable ═══

/**
 * Vertical list view for song tracks with artwork thumbnail, title, artist, duration, and action button.
 */
@Composable
fun SongsListView(
    songs: List<Song>,
    onSongClick: (Song) -> Unit,
    onSongMoreClick: (Song) -> Unit = {},
    currentSongState: State<Song?> = remember { mutableStateOf(null) },
    isPlayingState: State<Boolean> = remember { mutableStateOf(false) },
    listState: LazyListState = rememberLazyListState(),
    getBubbleText: ((Int) -> String)? = { idx -> songs.getOrNull(idx)?.indexLetter ?: DEFAULT_INDEX_BUBBLE },
) {
    if (songs.isEmpty()) {
        EmptyLibraryMessage(
            message = stringResource(R.string.empty_no_songs),
        )
        return
    }

    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val isFastScrolling = rememberIsFastScrolling(listState)
    val moreDesc = stringResource(R.string.action_more)
    val rowWidthModifier = if (layout.isTabletOrExpanded) {
        Modifier.widthIn(max = layout.maxListContentWidth).fillMaxWidth()
    } else {
        Modifier.fillMaxWidth()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalFastScrollingState provides isFastScrolling) {
            LazyListArtPrefetchEffect(
                listState = listState,
                itemCount = songs.size,
                bucket = ArtResolutionBucket.THUMBNAIL,
                requestAtIndex = { idx -> songs.getOrNull(idx)?.toAlbumArtRequest() },
            )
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
                itemsIndexed(
                    items = songs,
                    key = { _, song -> song.id },
                    contentType = { _, _ -> "song" },
                ) { _, song ->
                    val rowFlags by remember(song.id, currentSongState, isPlayingState) {
                        derivedStateOf {
                            computeRowPlaybackFlags(song.id, currentSongState.value?.id, isPlayingState.value)
                        }
                    }
                    SongListRow(
                        song = song,
                        isCurrent = (rowFlags and ROW_FLAG_CURRENT) != 0,
                        isCurrentPlaying = (rowFlags and ROW_FLAG_PLAYING) != 0,
                        moreDesc = moreDesc,
                        modifier = rowWidthModifier,
                        onSongClick = onSongClick,
                        onSongMoreClick = onSongMoreClick,
                    )
                }
            }
        }


        LibraryFastScroller(
            listState = listState,
            modifier = Modifier.align(Alignment.TopEnd),
            getBubbleText = getBubbleText,
        )
    }
}

@Composable
private fun SongListRow(
    song: Song,
    isCurrent: Boolean,
    isCurrentPlaying: Boolean,
    moreDesc: String,
    onSongClick: (Song) -> Unit,
    onSongMoreClick: (Song) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val onClickItem = remember(song.id, onSongClick) { { onSongClick(song) } }
    val onMoreItem = remember(song.id, onSongMoreClick) { { onSongMoreClick(song) } }
    val artistLabel = localizedArtistName(song.artist)
    val albumLabel = localizedAlbumName(song.album)
    val subtitleText = remember(artistLabel, albumLabel) { "$artistLabel • $albumLabel" }

    Row(
        modifier = modifier
            .then(
                if (isCurrent) {
                    Modifier.background(
                        color = colorScheme.primary.copy(alpha = 0.12f),
                        shape = SONG_ROW_SHAPE,
                    )
                } else {
                    Modifier
                },
            )
            .noRippleClickable(onClick = onClickItem)
            .padding(vertical = 6.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(SONG_THUMB_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            AlbumArtImage(
                song = song,
                bucket = ArtResolutionBucket.THUMBNAIL,
                shape = RectangleShape,
                modifier = Modifier.fillMaxSize(),
            )
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) {
                    QueueEqualizerIndicator(
                        isPlaying = isCurrentPlaying,
                        barColor = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(SONG_ROW_ITEM_GAP))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = typography.bodyLarge,
                fontSize = 15.sp,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                color = if (isCurrent) colorScheme.primary else colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitleText,
                style = typography.bodySmall,
                fontSize = 12.sp,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        SongDurationColumn(
            song = song,
            durationStyle = typography.bodySmall,
            durationColor = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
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

// ═══ Songs Grid View Composable ═══

/**
 * Adaptive grid card view for song tracks with high-contrast option dots.
 */
@Composable
fun SongsGridView(
    songs: List<Song>,
    onSongClick: (Song) -> Unit,
    onSongMoreClick: (Song) -> Unit = {},
    songQualityBadges: Map<Long, SongQualityBadge> = emptyMap(),
    currentSongState: State<Song?> = remember { mutableStateOf(null) },
    isPlayingState: State<Boolean> = remember { mutableStateOf(false) },
    gridState: LazyGridState = rememberLazyGridState(),
    getBubbleText: ((Int) -> String)? = { idx -> songs.getOrNull(idx)?.indexLetter ?: DEFAULT_INDEX_BUBBLE },
) {
    if (songs.isEmpty()) {
        EmptyLibraryMessage(
            message = stringResource(R.string.empty_no_songs),
        )
        return
    }

    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val coverCorner = if (layout.isTabletOrExpanded) 14.dp else 12.dp
    val coverShape = remember(coverCorner) { RoundedCornerShape(coverCorner) }
    val moreDesc = stringResource(R.string.action_more)
    val isFastScrolling = rememberIsFastScrolling(gridState)

    Box(modifier = Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalFastScrollingState provides isFastScrolling) {
            LazyGridArtPrefetchEffect(
                gridState = gridState,
                itemCount = songs.size,
                bucket = ArtResolutionBucket.CARD,
                requestAtIndex = { idx -> songs.getOrNull(idx)?.toAlbumArtRequest() },
            )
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
                itemsIndexed(
                    items = songs,
                    key = { _, song -> song.id },
                    contentType = { _, _ -> "song_grid" },
                ) { _, song ->
                    val rowFlags by remember(song.id, currentSongState, isPlayingState) {
                        derivedStateOf {
                            computeRowPlaybackFlags(song.id, currentSongState.value?.id, isPlayingState.value)
                        }
                    }
                    val precomputedBadge = if (songQualityBadges.isNotEmpty()) songQualityBadges[song.id] else null
                    SongGridCard(
                        song = song,
                        isCurrent = (rowFlags and ROW_FLAG_CURRENT) != 0,
                        isCurrentPlaying = (rowFlags and ROW_FLAG_PLAYING) != 0,
                        qualityBadge = precomputedBadge,
                        usePrecomputedBadge = songQualityBadges.isNotEmpty(),
                        coverShape = coverShape,
                        moreDesc = moreDesc,
                        onSongClick = onSongClick,
                        onSongMoreClick = onSongMoreClick,
                    )
                }
            }
        }


        LibraryFastScroller(
            gridState = gridState,
            modifier = Modifier.align(Alignment.TopEnd),
            getBubbleText = getBubbleText,
        )
    }
}

@Composable
private fun SongGridCard(
    song: Song,
    isCurrent: Boolean,
    isCurrentPlaying: Boolean,
    qualityBadge: SongQualityBadge?,
    usePrecomputedBadge: Boolean,
    coverShape: RoundedCornerShape,
    moreDesc: String,
    onSongClick: (Song) -> Unit,
    onSongMoreClick: (Song) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val onClickItem = remember(song.id, onSongClick) { { onSongClick(song) } }
    val onMoreItem = remember(song.id, onSongMoreClick) { { onSongMoreClick(song) } }

    Column(
        modifier = Modifier.noRippleClickable(onClick = onClickItem),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(coverShape)
                .then(
                    if (isCurrent) {
                        Modifier.border(
                            width = 2.dp,
                            color = colorScheme.primary,
                            shape = coverShape,
                        )
                    } else {
                        Modifier
                    },
                ),
        ) {
            AlbumArtImage(
                song = song,
                bucket = ArtResolutionBucket.CARD,
                shape = RectangleShape,
                modifier = Modifier.fillMaxSize(),
            )
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center,
                ) {
                    QueueEqualizerIndicator(
                        isPlaying = isCurrentPlaying,
                        barColor = Color.White,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            IconButton(
                onClick = onMoreItem,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(2.dp)
                    .size(32.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .semantics { contentDescription = moreDesc }
                        .drawWithCache {
                            val cx = size.width / 2f
                            val dotRadius = 1.6.dp.toPx()
                            val borderRadius = dotRadius + 0.9.dp.toPx()
                            val c0 = Offset(cx, 4.2.dp.toPx())
                            val c1 = Offset(cx, 10.0.dp.toPx())
                            val c2 = Offset(cx, 15.8.dp.toPx())
                            onDrawBehind {
                                drawCircle(color = Color.Black, radius = borderRadius, center = c0)
                                drawCircle(color = Color.White, radius = dotRadius, center = c0)
                                drawCircle(color = Color.Black, radius = borderRadius, center = c1)
                                drawCircle(color = Color.White, radius = dotRadius, center = c1)
                                drawCircle(color = Color.Black, radius = borderRadius, center = c2)
                                drawCircle(color = Color.White, radius = dotRadius, center = c2)
                            }
                        },
                )
            }
            val resolvedBadge = if (usePrecomputedBadge) {
                qualityBadge
            } else {
                remember(song.id, song.codec, song.bitDepth, song.sampleRate, song.path) {
                    AudioSpecsHelper.resolveSongQualityBadge(song)
                }
            }
            resolvedBadge?.let {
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
            text = song.title,
            style = typography.bodyMedium,
            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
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
}
