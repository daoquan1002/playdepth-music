/**
 * AlbumDetailScreen — Album tracklist view with centered hero artwork and adaptive layouts.
 *
 * @remarks
 * Uses a centered editorial hero header (large rounded album cover, centered title, artist,
 * year/track summary, and Play/Shuffle pills) across phone portrait, phone landscape split-pane,
 * and tablet screens while keeping tracklists fast and allocation-free.
 *
 * @see MusicLibraryScreen
 * @see QueueEqualizerIndicator
 * @see SongActionBottomSheet
 */
package com.quandot.musicplayer.feature.library.ui

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.core.designsystem.components.QueueEqualizerIndicator
import com.quandot.musicplayer.core.designsystem.components.SongActionBottomSheet
import com.quandot.musicplayer.core.designsystem.components.SongInfoDialog
import com.quandot.musicplayer.core.designsystem.components.rememberIsFastScrolling
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.AlbumSortOption
import com.quandot.musicplayer.core.model.NATURAL_TEXT_COMPARATOR
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperSurface
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.paneTopHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.paneTopInsets
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.feature.library.domain.localizedLabel
import com.quandot.musicplayer.feature.library.ui.components.ALBUM_HEADER_WEIGHT_COMPACT
import com.quandot.musicplayer.feature.library.ui.components.ALBUM_HERO_SHAPE_LANDSCAPE
import com.quandot.musicplayer.feature.library.ui.components.ALBUM_HERO_SHAPE_PHONE
import com.quandot.musicplayer.feature.library.ui.components.ALBUM_HERO_SHAPE_TABLET
import com.quandot.musicplayer.feature.library.ui.components.ALBUM_LIST_WEIGHT_COMPACT
import com.quandot.musicplayer.feature.library.ui.components.ALBUM_SONG_ROW_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.ALBUM_SONG_THUMB_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.NO_TRACK_NUMBER_LABEL
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.components.NoRippleSurface
import com.quandot.musicplayer.feature.library.ui.components.SongDurationColumn


// ═══ Constants & Processed State ═══
private const val ALBUM_SYNC_FILTER_THRESHOLD = 250

private val ALBUM_SORT_MENU_SHAPE = RoundedCornerShape(20.dp)
private val ALBUM_ARTIST_CHIP_SHAPE = RoundedCornerShape(8.dp)
private val ALBUM_BUTTON_PILL_SHAPE = RoundedCornerShape(22.dp)

@Immutable
private data class AlbumFilterMeta(
    val songs: List<Song> = emptyList(),
    val availableSortOptions: List<AlbumSortOption> = listOf(
        AlbumSortOption.TITLE_AZ,
        AlbumSortOption.TITLE_ZA,
        AlbumSortOption.DATE_ADDED,
        AlbumSortOption.DURATION,
    ),
    val defaultSortOption: AlbumSortOption = AlbumSortOption.TITLE_AZ,
    val totalDurationMs: Long = 0L,
    val isResolved: Boolean = false,
)

// ═══ Album Detail Screen ═══
/**
 * Displays an album's centered hero artwork, metadata, playback actions, and sortable tracklist
 * while preserving the host navigation shell and MiniPlayer below.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    album: Album,
    viewModel: MusicViewModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onArtistClick: ((String) -> Unit)? = null,
) {
    val isScreenVisible = LocalScreenVisible.current
    val allSongs by viewModel.allSongs.collectWhenActive(isScreenVisible)
    val currentSongState = viewModel.currentSong.collectWhenActive(isScreenVisible)
    val isPlayingState = viewModel.isPlaying.collectWhenActive(isScreenVisible)

    var showSortMenu by remember { mutableStateOf(false) }
    var selectedSongForAction by remember { mutableStateOf<Song?>(null) }
    var infoDialogSong by remember { mutableStateOf<Song?>(null) }
    var userSortOption by rememberSaveable(album.id) { mutableStateOf<AlbumSortOption?>(null) }

    val syncResolvedPair = remember(allSongs, album, userSortOption) {
        if (allSongs.size <= ALBUM_SYNC_FILTER_THRESHOLD) {
            val meta = buildAlbumFilterMeta(allSongs, album)
            val resolvedSort = userSortOption?.takeIf { it in meta.availableSortOptions } ?: meta.defaultSortOption
            meta to sortAlbumSongs(meta.songs, resolvedSort)
        } else {
            null
        }
    }
    val asyncResolvedPair by produceState<Pair<AlbumFilterMeta, List<Song>>?>(
        initialValue = null,
        allSongs,
        album,
        userSortOption,
        syncResolvedPair,
    ) {
        if (syncResolvedPair == null) {
            value = withContext(AppDispatchers.backgroundWorker) {
                val meta = buildAlbumFilterMeta(allSongs, album)
                val resolvedSort = userSortOption?.takeIf { it in meta.availableSortOptions } ?: meta.defaultSortOption
                meta to sortAlbumSongs(meta.songs, resolvedSort)
            }
        }
    }
    val (albumMeta, sortedSongs) = syncResolvedPair ?: asyncResolvedPair ?: (AlbumFilterMeta() to emptyList())
    val availableSortOptions = albumMeta.availableSortOptions
    val defaultSortOption = albumMeta.defaultSortOption
    val sortOption = userSortOption?.takeIf { it in availableSortOptions } ?: defaultSortOption

    val formattedTotalDuration = localizedTotalDuration(albumMeta.totalDurationMs)
    val displaySongCount = if (albumMeta.isResolved) sortedSongs.size else album.songCount

    val listState = rememberLazyListState()
    val isFastScrolling = rememberIsFastScrolling(listState)
    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val moreDesc = stringResource(R.string.action_more)

    val albumSortControl: @Composable (Boolean) -> Unit = { iconOnly ->
        Box {
            if (iconOnly) {
                CircleIconButton(
                    onClick = { showSortMenu = true },
                    icon = Icons.AutoMirrored.Filled.Sort,
                    contentDescription = stringResource(R.string.action_sort),
                    contentColor = if (sortOption != defaultSortOption) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            } else {
                NoRippleSurface(
                    onClick = { showSortMenu = true },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.height(40.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Sort,
                            contentDescription = stringResource(R.string.action_sort),
                            tint = if (sortOption != defaultSortOption) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = sortOption.localizedLabel(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            FastDropdownMenu(
                expanded = showSortMenu,
                onDismissRequest = { showSortMenu = false },
                shape = ALBUM_SORT_MENU_SHAPE,
            ) {
                Text(
                    stringResource(R.string.sort_by_header),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                availableSortOptions.forEach { option ->
                    FastDropdownMenuItem(
                        text = {
                            Text(
                                option.localizedLabel(),
                                fontWeight = if (sortOption == option) FontWeight.Bold else FontWeight.Normal,
                                color = if (sortOption == option) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        onClick = {
                            userSortOption = option
                            showSortMenu = false
                        },
                        leadingIcon = {
                            if (sortOption == option) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Spacer(modifier = Modifier.size(18.dp))
                            }
                        },
                    )
                }
            }
        }
    }

    val albumCenteredHero: @Composable (Boolean, Boolean) -> Unit = { isLandscapePane, isTablet ->
        val colorScheme = MaterialTheme.colorScheme
        val typography = MaterialTheme.typography
        val artSize = when {
            isTablet && layout.isCompactHeight -> 208.dp
            isTablet -> 244.dp
            isLandscapePane && layout.isCompactHeight -> 124.dp
            isLandscapePane -> 148.dp
            layout.isCompactHeight -> 188.dp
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
                    icon = Icons.Default.Album,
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
                        if (canOpenArtist) {
                            Modifier.noRippleClickable { onArtistClick?.invoke(album.artist) }
                        } else {
                            Modifier
                        },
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
                    onClick = {
                        if (sortedSongs.isNotEmpty()) {
                            viewModel.playSong(sortedSongs.first(), sortedSongs, sourceName = album.title)
                        }
                    },
                    enabled = sortedSongs.isNotEmpty(),
                    shape = ALBUM_BUTTON_PILL_SHAPE,
                    contentPadding = PaddingValues(
                        horizontal = if (isLandscapePane) 12.dp else 18.dp,
                        vertical = if (isLandscapePane) 8.dp else 10.dp,
                    ),
                    modifier = if (isTablet) {
                        Modifier.widthIn(min = 152.dp).height(44.dp)
                    } else {
                        Modifier.weight(1f).height(if (isLandscapePane) 40.dp else 44.dp)
                    },
                ) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.action_play_all),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                FilledTonalButton(
                    onClick = {
                        if (sortedSongs.isNotEmpty()) {
                            viewModel.shuffleAll(sortedSongs, sourceName = album.title)
                        }
                    },
                    enabled = sortedSongs.isNotEmpty(),
                    shape = ALBUM_BUTTON_PILL_SHAPE,
                    contentPadding = PaddingValues(
                        horizontal = if (isLandscapePane) 12.dp else 18.dp,
                        vertical = if (isLandscapePane) 8.dp else 10.dp,
                    ),
                    modifier = if (isTablet) {
                        Modifier.widthIn(min = 152.dp).height(44.dp)
                    } else {
                        Modifier.weight(1f).height(if (isLandscapePane) 40.dp else 44.dp)
                    },
                ) {
                    Icon(
                        Icons.Default.Shuffle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            if (isLandscapePane) R.string.action_shuffle_short else R.string.action_shuffle,
                        ),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    val onPlayTrack = remember(viewModel, sortedSongs, album.title) {
        { song: Song -> viewModel.playSong(song, sortedSongs, sourceName = album.title) }
    }
    val onShowMoreAction = remember {
        { song: Song -> selectedSongForAction = song }
    }

    val songListItems: LazyListScope.(Boolean) -> Unit = { constrainWidth ->
        items(
            items = sortedSongs,
            key = { song -> if (constrainWidth) "tablet_album_${song.id}" else song.id },
            contentType = { "album_song_item" },
        ) { song ->
            val isCurrent by remember(song.id, currentSongState) {
                derivedStateOf { currentSongState.value?.id == song.id }
            }
            val isCurrentPlaying by remember(song.id, currentSongState, isPlayingState) {
                derivedStateOf { (currentSongState.value?.id == song.id) && isPlayingState.value }
            }
            AlbumSongRow(
                song = song,
                isCurrent = isCurrent,
                isCurrentPlaying = isCurrentPlaying,
                moreDesc = moreDesc,
                constrainWidth = constrainWidth,
                maxListContentWidth = layout.maxListContentWidth,
                onSongClick = onPlayTrack,
                onMoreClick = onShowMoreAction,
            )
        }
    }

    CompositionLocalProvider(LocalFastScrollingState provides isFastScrolling) {
        if (layout.useDetailSplitPane) {
            val layoutDir = LocalLayoutDirection.current
            val horizontalSafePadding = paneHorizontalInsets().asPaddingValues()
            val leftSafeStart = horizontalSafePadding.calculateStartPadding(layoutDir)
            val rightSafeEnd = horizontalSafePadding.calculateEndPadding(layoutDir)
            AppWallpaperSurface(
                modifier = modifier.fillMaxSize(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(paneTopInsets()),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(ALBUM_HEADER_WEIGHT_COMPACT)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(
                                start = leftSafeStart + layout.horizontalPadding,
                                end = layout.horizontalPadding,
                                top = if (layout.isTabletOrExpanded) 10.dp else 4.dp,
                                bottom = bottomPadding,
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircleBackButton(onClick = onBackClick)
                            albumSortControl(!layout.isTabletOrExpanded)
                        }
                        albumCenteredHero(true, layout.isTabletOrExpanded)
                    }

                    Box(
                        modifier = Modifier
                            .weight(ALBUM_LIST_WEIGHT_COMPACT)
                            .fillMaxHeight(),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = rightSafeEnd + layout.horizontalPadding,
                                top = 8.dp,
                                bottom = bottomPadding,
                            ),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            songListItems(layout.isTabletOrExpanded)
                        }

                        LibraryFastScroller(
                            listState = listState,
                            bottomPadding = bottomPadding,
                            modifier = Modifier.align(Alignment.TopEnd),
                            getBubbleText = null,
                        )
                    }
                }
            }
        } else if (layout.isTabletOrExpanded) {
            AppWallpaperSurface(
                modifier = modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(paneTopInsets()),
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = paneContentPadding(
                            baseHorizontal = layout.horizontalPadding,
                            top = 10.dp,
                            bottom = bottomPadding,
                        ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        item(key = "album_tablet_header", contentType = "album_header") {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = layout.maxListContentWidth)
                                    .fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircleBackButton(onClick = onBackClick)
                                    albumSortControl(false)
                                }

                                albumCenteredHero(false, true)

                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier.padding(bottom = 6.dp),
                                )
                            }
                        }

                        songListItems(true)
                    }

                    LibraryFastScroller(
                        listState = listState,
                        bottomPadding = bottomPadding,
                        modifier = Modifier.align(Alignment.TopEnd),
                        getBubbleText = null,
                    )
                }
            }
        } else {
            AppWallpaperSurface(modifier = modifier.fillMaxSize()) {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { },
                            navigationIcon = {
                                CircleBackButton(
                                    onClick = onBackClick,
                                    modifier = Modifier.padding(start = 12.dp),
                                )
                            },
                            actions = {
                                Box(modifier = Modifier.padding(end = 12.dp)) {
                                    albumSortControl(false)
                                }
                            },
                            windowInsets = paneTopHorizontalInsets(),
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color.Transparent,
                                scrolledContainerColor = Color.Transparent,
                            ),
                        )
                    },
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    containerColor = Color.Transparent,
                    modifier = Modifier.fillMaxSize(),
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = paneContentPadding(
                                baseHorizontal = layout.horizontalPadding,
                                top = 4.dp,
                                bottom = bottomPadding,
                            ),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            item(key = "album_phone_hero", contentType = "album_header") {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    albumCenteredHero(false, false)
                                    Spacer(modifier = Modifier.height(4.dp))
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                        modifier = Modifier.padding(bottom = 6.dp),
                                    )
                                }
                            }
                            songListItems(false)
                        }

                        LibraryFastScroller(
                            listState = listState,
                            bottomPadding = bottomPadding,
                            modifier = Modifier.align(Alignment.TopEnd),
                            getBubbleText = null,
                        )
                    }
                }
            }
        }
    }

    selectedSongForAction?.let { actionSong ->
        SongActionBottomSheet(
            song = actionSong,
            viewModel = viewModel,
            onDismissRequest = { selectedSongForAction = null },
            onNavigateToArtist = onArtistClick?.let { cb ->
                { artistName ->
                    selectedSongForAction = null
                    cb(artistName)
                }
            },
            onShowSongInfo = { infoDialogSong = it },
        )
    }

    infoDialogSong?.let { targetSong ->
        SongInfoDialog(song = targetSong) {
            infoDialogSong = null
        }
    }
}

// ═══ Sub-components ═══

@Composable
private fun AlbumSongRow(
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
            .then(
                if (constrainWidth) Modifier.widthIn(max = maxListContentWidth)
                else Modifier,
            )
            .fillMaxWidth()
            .then(
                if (isCurrent) {
                    Modifier.background(colorScheme.primary.copy(alpha = 0.12f), ALBUM_SONG_ROW_SHAPE)
                } else {
                    Modifier
                },
            )
            .noRippleClickable(onClick = onClickItem)
            .padding(vertical = 9.dp, horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .then(
                    if (isCurrent) {
                        Modifier.background(colorScheme.primaryContainer, ALBUM_SONG_THUMB_SHAPE)
                    } else {
                        Modifier
                    },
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
                val trackText = if (song.trackNumber > 0) "${song.trackNumber}" else NO_TRACK_NUMBER_LABEL
                Text(
                    text = trackText,
                    style = typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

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

        Spacer(modifier = Modifier.width(12.dp))

        SongDurationColumn(
            song = song,
            durationStyle = typography.labelMedium,
            durationColor = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant,
        )

        IconButton(
            onClick = onMoreItem,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                Icons.Default.MoreVert,
                contentDescription = moreDesc,
                tint = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

// ═══ Private Filter & Sort Helpers ═══

private fun buildAlbumFilterMeta(allSongs: List<Song>, album: Album): AlbumFilterMeta {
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

private fun sortAlbumSongs(songs: List<Song>, sortOption: AlbumSortOption): List<Song> = when (sortOption) {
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
