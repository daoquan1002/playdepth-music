/** AlbumDetailScreen — Album tracklist view with centered hero artwork and adaptive layouts. */
package com.quandot.musicplayer.feature.library.ui

import androidx.compose.animation.Animatable as ColorAnimatable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.designsystem.color.AlbumBackdropColorPalette
import com.quandot.musicplayer.core.designsystem.color.AlbumColorExtractor
import com.quandot.musicplayer.core.designsystem.color.AlbumColorPaletteCache
import com.quandot.musicplayer.core.designsystem.color.MonetSchemeBundle
import com.quandot.musicplayer.core.designsystem.color.buildAlbumColorKey
import com.quandot.musicplayer.core.designsystem.color.resolveAndCacheAlbumColorPalette
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.LazyListArtPrefetchEffect
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtCacheVersion
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtManager
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.core.designsystem.components.NoRippleSurface
import com.quandot.musicplayer.core.designsystem.components.SongActionBottomSheet
import com.quandot.musicplayer.core.designsystem.components.SongInfoDialog
import com.quandot.musicplayer.core.designsystem.components.rememberIsFastScrolling
import com.quandot.musicplayer.feature.library.domain.localizedLabel
import com.quandot.musicplayer.feature.nowplaying.ui.buildColorSchemeNowPlayingPalette
import com.quandot.musicplayer.feature.nowplaying.ui.rememberMonetFallbackSpec
import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperSurface
import com.quandot.musicplayer.core.designsystem.theme.LocalAmoledMode
import com.quandot.musicplayer.core.designsystem.theme.LocalAppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.LocalIsDarkTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.applyAmoledOverrides
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.paneTopHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.paneTopInsets
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.AlbumSortOption
import com.quandot.musicplayer.core.model.Song

// ═══ Constants & Processed State ═══
internal const val ALBUM_SYNC_FILTER_THRESHOLD = 250

internal const val ALBUM_HEADER_WEIGHT_COMPACT = 0.42f

internal const val ALBUM_LIST_WEIGHT_COMPACT = 0.58f

internal const val ALBUM_SURFACE_TRANSITION_MS = 220

internal const val ALBUM_ENTRY_FADE_MS = 220

internal const val ALBUM_ENTRY_PALETTE_WAIT_MS = 110L

internal val ALBUM_SORT_MENU_SHAPE = RoundedCornerShape(20.dp)

@Immutable
internal data class AlbumDetailClassicTheme(
    val colorScheme: ColorScheme,
    val surfaceColor: Color,
    val primaryInk: Color,
    val secondaryInk: Color,
    val chipContainerColor: Color,
    val chipContentColor: Color,
    val dividerColor: Color,
    val coverBorderColor: Color,
    val currentBadgeContainerColor: Color,
    val currentBadgeContentColor: Color,
)

internal fun resolveAlbumDetailClassicTheme(
    monet: MonetSchemeBundle?,
    fallbackColorScheme: ColorScheme,
    isDarkTheme: Boolean,
    amoledMode: Boolean,
): AlbumDetailClassicTheme {
    val modalColorScheme = monet?.let { bundle ->
        val base = if (isDarkTheme) bundle.darkScheme else bundle.lightScheme
        applyAmoledOverrides(base, isDarkTheme, amoledMode)
    }
    val activeScheme = modalColorScheme ?: fallbackColorScheme
    val useSecondarySurface = !amoledMode
    val surfaceColor = if (useSecondarySurface) {
        activeScheme.secondaryContainer
    } else {
        activeScheme.surface
    }
    val classicPalette = buildColorSchemeNowPlayingPalette(
        colorScheme = activeScheme,
        isDarkMonochrome = (monet?.isMonochrome == true) && isDarkTheme,
        isDarkTheme = isDarkTheme,
        useSecondarySurface = useSecondarySurface,
        isAmoled = amoledMode,
    )
    return AlbumDetailClassicTheme(
        colorScheme = activeScheme,
        surfaceColor = surfaceColor,
        primaryInk = classicPalette.primaryContentColor,
        secondaryInk = classicPalette.secondaryContentColor,
        chipContainerColor = classicPalette.chipContainerColor,
        chipContentColor = classicPalette.chipContentColor,
        dividerColor = if (useSecondarySurface) {
            activeScheme.onSecondaryContainer.copy(alpha = 0.16f)
        } else {
            activeScheme.surfaceVariant.copy(alpha = 0.4f)
        },
        coverBorderColor = (if (useSecondarySurface) activeScheme.onSecondaryContainer else activeScheme.outlineVariant)
            .copy(alpha = 0.24f),
        currentBadgeContainerColor = if (useSecondarySurface) activeScheme.primary else activeScheme.primaryContainer,
        currentBadgeContentColor = if (useSecondarySurface) activeScheme.onPrimary else activeScheme.onPrimaryContainer,
    )
}

internal fun resolveAlbumDetailInitialSurfaceColor(
    hasCompletedEntryFade: Boolean,
    resolvedSurfaceColor: Color,
    hostSurfaceColor: Color,
): Color = if (hasCompletedEntryFade) resolvedSurfaceColor else hostSurfaceColor

internal fun shouldUseImmediateAlbumEntryReveal(
    animateEntryFade: Boolean,
    animationsEnabled: Boolean,
    hasResolvedPalette: Boolean,
): Boolean = !animateEntryFade || !animationsEnabled || hasResolvedPalette

@Immutable
internal data class AlbumFilterMeta(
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
    animateEntryFade: Boolean = true,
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

    val appContext = LocalContext.current.applicationContext
    val artManager = LocalAlbumArtManager.current ?: remember(appContext) { AlbumArtManager.getInstance(appContext) }
    val artCacheVersion = LocalAlbumArtCacheVersion.current?.value ?: 0L
    val colorTheme = LocalAppColorTheme.current
    val isDarkTheme = LocalIsDarkTheme.current
    val amoledMode = LocalAmoledMode.current
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val monetFallback = rememberMonetFallbackSpec(colorTheme, isDarkTheme)
    val monetSignature = monetFallback?.signature ?: 0

    val artRequest = remember(
        album.id,
        album.title,
        album.artist,
        album.albumArtUri,
        album.sampleSongPath,
        album.sampleSongUri,
    ) {
        album.toAlbumArtRequest()
    }
    val albumColorKey = buildAlbumColorKey(artCacheVersion, artRequest.albumKey, colorTheme, monetSignature)
    val syncAlbumPalette = remember(albumColorKey, artManager, artRequest, colorTheme, monetFallback) {
        AlbumColorPaletteCache.get(albumColorKey) ?: if (artManager.isKnownMissing(artRequest.albumKey)) {
            AlbumColorExtractor.fromEmptyCover(colorTheme, monetFallback).also {
                AlbumColorPaletteCache.put(albumColorKey, it)
            }
        } else {
            null
        }
    }
    var asyncAlbumPalette by remember(albumColorKey) { mutableStateOf<AlbumBackdropColorPalette?>(null) }
    val resolvedAlbumPalette = syncAlbumPalette ?: asyncAlbumPalette
    val hostColorScheme = MaterialTheme.colorScheme
    val albumTheme = remember(resolvedAlbumPalette, hostColorScheme, isDarkTheme, amoledMode) {
        resolveAlbumDetailClassicTheme(
            monet = resolvedAlbumPalette?.monet,
            fallbackColorScheme = hostColorScheme,
            isDarkTheme = isDarkTheme,
            amoledMode = amoledMode,
        )
    }

    var hasCompletedEntryFade by rememberSaveable(album.id) {
        mutableStateOf(!animateEntryFade || !animationsEnabled)
    }
    var canRevealEntry by remember(album.id) {
        mutableStateOf(
            hasCompletedEntryFade || shouldUseImmediateAlbumEntryReveal(
                animateEntryFade = animateEntryFade,
                animationsEnabled = animationsEnabled,
                hasResolvedPalette = resolvedAlbumPalette != null,
            ),
        )
    }

    LaunchedEffect(albumColorKey, artManager, artRequest, colorTheme, monetFallback, syncAlbumPalette) {
        if (syncAlbumPalette != null) {
            canRevealEntry = true
            return@LaunchedEffect
        }
        val timeoutJob = if (!canRevealEntry) {
            launch {
                delay(ALBUM_ENTRY_PALETTE_WAIT_MS.milliseconds)
                canRevealEntry = true
            }
        } else {
            null
        }
        val loaded = resolveAndCacheAlbumColorPalette(
            artManager = artManager,
            request = artRequest,
            cacheVersion = artCacheVersion,
            colorTheme = colorTheme,
            monetFallback = monetFallback,
        )
        timeoutJob?.cancel()
        asyncAlbumPalette = loaded
        canRevealEntry = true
    }

    val surfaceColorAnim = remember(album.id) {
        ColorAnimatable(
            resolveAlbumDetailInitialSurfaceColor(
                hasCompletedEntryFade = hasCompletedEntryFade,
                resolvedSurfaceColor = albumTheme.surfaceColor,
                hostSurfaceColor = hostColorScheme.surface,
            ),
        )
    }
    val contentAlphaAnim = remember(album.id) {
        Animatable(if (hasCompletedEntryFade) 1f else 0f)
    }

    LaunchedEffect(canRevealEntry, animationsEnabled) {
        if (!animationsEnabled) {
            contentAlphaAnim.snapTo(1f)
            hasCompletedEntryFade = true
            return@LaunchedEffect
        }
        if (!canRevealEntry) return@LaunchedEffect
        if (contentAlphaAnim.value < 1f) {
            contentAlphaAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = ALBUM_ENTRY_FADE_MS,
                    easing = M3Motion.StandardDecelerate,
                ),
            )
        }
        hasCompletedEntryFade = true
    }

    LaunchedEffect(canRevealEntry, albumTheme.surfaceColor, animationsEnabled) {
        val targetSurfaceColor = albumTheme.surfaceColor
        if (!animationsEnabled) {
            surfaceColorAnim.snapTo(targetSurfaceColor)
            return@LaunchedEffect
        }
        if (!canRevealEntry) return@LaunchedEffect
        if (surfaceColorAnim.value != targetSurfaceColor) {
            surfaceColorAnim.animateTo(
                targetValue = targetSurfaceColor,
                animationSpec = tween(
                    durationMillis = ALBUM_SURFACE_TRANSITION_MS,
                    easing = M3Motion.StandardDecelerate,
                ),
            )
        }
    }

    val surfaceColorProvider = remember(surfaceColorAnim) { { surfaceColorAnim.value } }
    val contentAlphaProvider = remember(contentAlphaAnim) { { contentAlphaAnim.value } }

    val albumSortControl: @Composable (Boolean) -> Unit = { iconOnly ->
        Box {
            if (iconOnly) {
                CircleIconButton(
                    onClick = { showSortMenu = true },
                    icon = Icons.AutoMirrored.Filled.Sort,
                    contentDescription = stringResource(R.string.action_sort),
                    containerColor = albumTheme.chipContainerColor,
                    contentColor = if (sortOption != defaultSortOption) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        albumTheme.secondaryInk
                    },
                )
            } else {
                NoRippleSurface(
                    onClick = { showSortMenu = true },
                    shape = CircleShape,
                    color = albumTheme.chipContainerColor,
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
                                albumTheme.secondaryInk
                            },
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = sortOption.localizedLabel(),
                            style = MaterialTheme.typography.labelMedium,
                            color = albumTheme.chipContentColor,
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
        AlbumCenteredHeroContent(
            album = album,
            sortedSongs = sortedSongs,
            displaySongCount = displaySongCount,
            formattedTotalDuration = formattedTotalDuration,
            isCompactHeight = layout.isCompactHeight,
            isLandscapePane = isLandscapePane,
            isTablet = isTablet,
            albumTheme = albumTheme,
            viewModel = viewModel,
            onArtistClick = onArtistClick,
        )
    }

    val onPlayTrack = remember(viewModel, sortedSongs, album.title) {
        { song: Song -> viewModel.playSongFromTap(song, sortedSongs, sourceName = album.title) }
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
                albumTheme = albumTheme,
                onSongClick = onPlayTrack,
                onMoreClick = onShowMoreAction,
            )
        }
    }

    MaterialTheme(
        colorScheme = albumTheme.colorScheme,
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
    ) {
        CompositionLocalProvider(LocalFastScrollingState provides isFastScrolling) {
            LazyListArtPrefetchEffect(
                listState = listState,
                itemCount = sortedSongs.size,
                bucket = ArtResolutionBucket.THUMBNAIL,
                itemIndexOffset = if (layout.useDetailSplitPane) 0 else 1,
                requestAtIndex = { idx -> sortedSongs.getOrNull(idx)?.toAlbumArtRequest() },
            )
            when {
                layout.useDetailSplitPane -> AlbumDetailSplitPane(
                    listState = listState,
                    horizontalPadding = layout.horizontalPadding,
                    bottomPadding = bottomPadding,
                    isTablet = layout.isTabletOrExpanded,
                    albumTheme = albumTheme,
                    surfaceColorProvider = surfaceColorProvider,
                    contentAlphaProvider = contentAlphaProvider,
                    modifier = modifier,
                    onBackClick = onBackClick,
                    albumSortControl = albumSortControl,
                    albumCenteredHero = albumCenteredHero,
                    songListItems = songListItems,
                )
                layout.isTabletOrExpanded -> AlbumDetailTabletPane(
                    listState = listState,
                    horizontalPadding = layout.horizontalPadding,
                    bottomPadding = bottomPadding,
                    maxListContentWidth = layout.maxListContentWidth,
                    albumTheme = albumTheme,
                    surfaceColorProvider = surfaceColorProvider,
                    contentAlphaProvider = contentAlphaProvider,
                    modifier = modifier,
                    onBackClick = onBackClick,
                    albumSortControl = albumSortControl,
                    albumCenteredHero = albumCenteredHero,
                    songListItems = songListItems,
                )
                else -> AlbumDetailPhonePane(
                    listState = listState,
                    horizontalPadding = layout.horizontalPadding,
                    bottomPadding = bottomPadding,
                    albumTheme = albumTheme,
                    surfaceColorProvider = surfaceColorProvider,
                    contentAlphaProvider = contentAlphaProvider,
                    modifier = modifier,
                    onBackClick = onBackClick,
                    albumSortControl = albumSortControl,
                    albumCenteredHero = albumCenteredHero,
                    songListItems = songListItems,
                )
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
}

// ═══ Adaptive Layout Panes ═══
@Composable
private fun AlbumDetailSplitPane(
    listState: LazyListState,
    horizontalPadding: Dp,
    bottomPadding: Dp,
    isTablet: Boolean,
    albumTheme: AlbumDetailClassicTheme,
    surfaceColorProvider: () -> Color,
    contentAlphaProvider: () -> Float,
    modifier: Modifier,
    onBackClick: () -> Unit,
    albumSortControl: @Composable (Boolean) -> Unit,
    albumCenteredHero: @Composable (Boolean, Boolean) -> Unit,
    songListItems: LazyListScope.(Boolean) -> Unit,
) {
    val layoutDir = LocalLayoutDirection.current
    val horizontalSafePadding = paneHorizontalInsets().asPaddingValues()
    val leftSafeStart = horizontalSafePadding.calculateStartPadding(layoutDir)
    val rightSafeEnd = horizontalSafePadding.calculateEndPadding(layoutDir)
    AppWallpaperSurface(baseColorProvider = surfaceColorProvider, modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = contentAlphaProvider() }
                .windowInsetsPadding(paneTopInsets()),
        ) {
            Column(
                modifier = Modifier
                    .weight(ALBUM_HEADER_WEIGHT_COMPACT)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = leftSafeStart + horizontalPadding,
                        end = horizontalPadding,
                        top = if (isTablet) 10.dp else 4.dp,
                        bottom = bottomPadding,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircleBackButton(
                        onClick = onBackClick,
                        containerColor = albumTheme.chipContainerColor,
                        contentColor = albumTheme.chipContentColor,
                    )
                    albumSortControl(!isTablet)
                }
                albumCenteredHero(true, isTablet)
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
                        end = rightSafeEnd + horizontalPadding,
                        top = 8.dp,
                        bottom = bottomPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    songListItems(isTablet)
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

@Composable
internal fun AlbumDetailTabletPane(
    listState: LazyListState,
    horizontalPadding: Dp,
    bottomPadding: Dp,
    maxListContentWidth: Dp,
    albumTheme: AlbumDetailClassicTheme,
    surfaceColorProvider: () -> Color,
    contentAlphaProvider: () -> Float,
    modifier: Modifier,
    onBackClick: () -> Unit,
    albumSortControl: @Composable (Boolean) -> Unit,
    albumCenteredHero: @Composable (Boolean, Boolean) -> Unit,
    songListItems: LazyListScope.(Boolean) -> Unit,
) {
    AppWallpaperSurface(baseColorProvider = surfaceColorProvider, modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = contentAlphaProvider() }
                .windowInsetsPadding(paneTopInsets()),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = paneContentPadding(
                    baseHorizontal = horizontalPadding,
                    top = 10.dp,
                    bottom = bottomPadding,
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item(key = "album_tablet_header", contentType = "album_header") {
                    Column(
                        modifier = Modifier
                            .widthIn(max = maxListContentWidth)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircleBackButton(
                                onClick = onBackClick,
                                containerColor = albumTheme.chipContainerColor,
                                contentColor = albumTheme.chipContentColor,
                            )
                            albumSortControl(false)
                        }

                        albumCenteredHero(false, true)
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlbumDetailPhonePane(
    listState: LazyListState,
    horizontalPadding: Dp,
    bottomPadding: Dp,
    albumTheme: AlbumDetailClassicTheme,
    surfaceColorProvider: () -> Color,
    contentAlphaProvider: () -> Float,
    modifier: Modifier,
    onBackClick: () -> Unit,
    albumSortControl: @Composable (Boolean) -> Unit,
    albumCenteredHero: @Composable (Boolean, Boolean) -> Unit,
    songListItems: LazyListScope.(Boolean) -> Unit,
) {
    AppWallpaperSurface(baseColorProvider = surfaceColorProvider, modifier = modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { },
                    navigationIcon = {
                        CircleBackButton(
                            onClick = onBackClick,
                            containerColor = albumTheme.chipContainerColor,
                            contentColor = albumTheme.chipContentColor,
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
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = contentAlphaProvider() },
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
                        baseHorizontal = horizontalPadding,
                        top = 4.dp,
                        bottom = bottomPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item(key = "album_phone_hero", contentType = "album_header") {
                        albumCenteredHero(false, false)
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
