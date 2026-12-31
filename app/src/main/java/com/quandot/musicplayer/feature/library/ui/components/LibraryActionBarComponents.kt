/** LibraryActionBarComponents — Shared action bar, sort dropdown menus, header icons, and tab row composables. */
package com.quandot.musicplayer.feature.library.ui.components

import android.content.Context
import android.content.res.Resources
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.feature.library.ui.MusicLibraryScreen


// ═══ Constants & Shapes ═══
private val TAB_PILL_SHAPE = RoundedCornerShape(50)
private val ACTION_PILL_SHAPE = RoundedCornerShape(18.dp)
private val COLLECTION_ACTION_PILL_SHAPE = RoundedCornerShape(22.dp)
private val SORT_MENU_SHAPE = RoundedCornerShape(20.dp)

// ═══ Library Controls & Header Buttons ═══

@Composable
internal fun LibraryRescanHeaderButton(
    isScanning: Boolean,
    onClick: () -> Unit,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    indicatorColor: Color = MaterialTheme.colorScheme.primary,
) {
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val contentDesc = stringResource(if (isScanning) R.string.home_scanning else R.string.home_rescan)
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(containerColor)
            .semantics { this.contentDescription = contentDesc }
            .clickable(enabled = !isScanning, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = isScanning,
            transitionSpec = {
                if (!animationsEnabled) {
                    ContentTransform(
                        targetContentEnter = EnterTransition.None,
                        initialContentExit = ExitTransition.None,
                        sizeTransform = M3Motion.unclippedSizeTransform(enabled = false),
                    )
                } else {
                    ContentTransform(
                        targetContentEnter = M3Motion.simpleFadeIn() + scaleIn(
                            animationSpec = M3Motion.snappySpring(),
                            initialScale = 0.8f,
                        ),
                        initialContentExit = M3Motion.simpleFadeOut() + scaleOut(
                            animationSpec = M3Motion.snappySpring(),
                            targetScale = 0.8f,
                        ),
                        sizeTransform = M3Motion.unclippedSizeTransform(enabled = true),
                    )
                }
            },
            contentAlignment = Alignment.Center,
            label = "LibraryRescanIndicator",
        ) { scanning ->
            if (scanning) {
                ExpressiveLoadingIndicator(
                    modifier = Modifier.size(22.dp),
                    color = indicatorColor,
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
internal fun LibraryHeaderIconButton(
    onClick: () -> Unit,
    imageVector: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(containerColor)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = contentDescription,
            tint = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
            modifier = Modifier.size(20.dp),
        )
    }
}

// ═══ Tabs Row ═══

@Composable
internal fun LibraryTabsRow(
    tabs: List<String>,
    selectedTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    showFadingEdges: Boolean = false,
) {
    val showLeftFadeState = remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val showRightFadeState = remember(listState) { derivedStateOf { listState.canScrollForward } }
    val wallpaperState = LocalAppWallpaperState.current.value
    val hasWallpaper = wallpaperState.enabled && wallpaperState.hasWallpaper
    val colorScheme = MaterialTheme.colorScheme
    val surfaceColor = colorScheme.surface
    val fadeModifier = when {
        !showFadingEdges -> Modifier
        !hasWallpaper -> Modifier.drawWithCache {
            val fadePx = minOf(20.dp.toPx(), size.width * 0.25f)
            val leftBrush = if (fadePx > 0f) {
                Brush.horizontalGradient(
                    0f to surfaceColor,
                    1f to Color.Transparent,
                    startX = 0f,
                    endX = fadePx,
                )
            } else {
                null
            }
            val rightStartX = size.width - fadePx
            val rightBrush = if (fadePx > 0f) {
                Brush.horizontalGradient(
                    0f to Color.Transparent,
                    1f to surfaceColor,
                    startX = rightStartX,
                    endX = size.width,
                )
            } else {
                null
            }
            onDrawWithContent {
                drawContent()
                if (leftBrush != null && showLeftFadeState.value) {
                    drawRect(brush = leftBrush, topLeft = Offset.Zero, size = Size(fadePx, size.height))
                }
                if (rightBrush != null && showRightFadeState.value) {
                    drawRect(brush = rightBrush, topLeft = Offset(rightStartX, 0f), size = Size(fadePx, size.height))
                }
            }
        }
        else -> Modifier
            .graphicsLayer {
                compositingStrategy = if (showLeftFadeState.value || showRightFadeState.value) {
                    CompositingStrategy.Offscreen
                } else {
                    CompositingStrategy.Auto
                }
            }
            .drawWithCache {
                val fadePx = minOf(20.dp.toPx(), size.width * 0.25f)
                val leftBrush = if (fadePx > 0f) {
                    Brush.horizontalGradient(
                        0f to Color.Transparent,
                        1f to Color.Black,
                        startX = 0f,
                        endX = fadePx,
                    )
                } else {
                    null
                }
                val rightStartX = size.width - fadePx
                val rightBrush = if (fadePx > 0f) {
                    Brush.horizontalGradient(
                        0f to Color.Black,
                        1f to Color.Transparent,
                        startX = rightStartX,
                        endX = size.width,
                    )
                } else {
                    null
                }
                onDrawWithContent {
                    drawContent()
                    if (leftBrush != null && showLeftFadeState.value) {
                        drawRect(
                            brush = leftBrush,
                            topLeft = Offset.Zero,
                            size = Size(fadePx, size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                    if (rightBrush != null && showRightFadeState.value) {
                        drawRect(
                            brush = rightBrush,
                            topLeft = Offset(rightStartX, 0f),
                            size = Size(fadePx, size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                }
            }
    }

    LazyRow(
        state = listState,
        modifier = modifier.then(fadeModifier),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = contentPadding,
    ) {
        itemsIndexed(
            items = tabs,
            key = { index, _ -> index },
            contentType = { _, _ -> "lib_tab" },
        ) { index, title ->
            val isSelected = selectedTabIndex == index
            val onTabClick = remember(index, onSelectTab) { { onSelectTab(index) } }
            Box(
                modifier = Modifier
                    .height(34.dp)
                    .clip(TAB_PILL_SHAPE)
                    .background(
                        if (isSelected) colorScheme.primaryContainer else colorScheme.surfaceContainer,
                    )
                    .clickable(role = Role.Tab, onClick = onTabClick)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = if (isSelected) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

// ═══ Action Bar & Sort Menu ═══

/**
 * Action bar displaying a summary label on the left and Play All / Shuffle / Sort controls
 * on the right, shared by library tabs and detail screens.
 */
@Composable
fun LibraryActionBar(
    onPlayAll: () -> Unit,
    onShuffleAll: () -> Unit,
    modifier: Modifier = Modifier,
    isPlayEnabled: Boolean = true,
    showPlaybackActions: Boolean = true,
    showSort: Boolean = true,
    isSortActive: Boolean = false,
    summaryText: String = "",
    onAddAllToQueue: (() -> Unit)? = null,
    addToQueueContentDescription: String? = null,
    onAddClick: (() -> Unit)? = null,
    addContentDescription: String? = null,
    sortMenuExpanded: Boolean? = null,
    onSortMenuExpandedChange: ((Boolean) -> Unit)? = null,
    horizontalPadding: Dp? = null,
    verticalPadding: Dp = 6.dp,
    sortMenuContent: (@Composable ColumnScope.(closeMenu: () -> Unit) -> Unit)? = null,
) {
    val layout = rememberAdaptiveLayoutInfo()
    val colorScheme = MaterialTheme.colorScheme
    val resolvedPadding = horizontalPadding ?: layout.horizontalPadding
    val applyEdgeInsets = horizontalPadding == null
    var internalShowMenu by remember { mutableStateOf(false) }
    val expanded = sortMenuExpanded ?: internalShowMenu
    val setExpanded: (Boolean) -> Unit = onSortMenuExpandedChange ?: { internalShowMenu = it }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (applyEdgeInsets) Modifier.windowInsetsPadding(paneHorizontalInsets()) else Modifier)
            .padding(horizontal = resolvedPadding, vertical = verticalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (summaryText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 34.dp)
                            .background(colorScheme.surfaceContainerHigh, ACTION_PILL_SHAPE)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showPlaybackActions) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 34.dp)
                            .clip(ACTION_PILL_SHAPE)
                            .background(colorScheme.surfaceContainerHigh)
                            .clickable(enabled = isPlayEnabled, role = Role.Button, onClick = onPlayAll)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = stringResource(R.string.action_play_all),
                            tint = if (isPlayEnabled) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .heightIn(min = 34.dp)
                            .clip(ACTION_PILL_SHAPE)
                            .background(colorScheme.surfaceContainerHigh)
                            .clickable(enabled = isPlayEnabled, role = Role.Button, onClick = onShuffleAll)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.Shuffle,
                            contentDescription = stringResource(R.string.action_shuffle),
                            tint = if (isPlayEnabled) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    if (onAddAllToQueue != null) {
                        Box(
                            modifier = Modifier
                                .heightIn(min = 34.dp)
                                .clip(ACTION_PILL_SHAPE)
                                .background(colorScheme.surfaceContainerHigh)
                                .clickable(enabled = isPlayEnabled, role = Role.Button, onClick = onAddAllToQueue)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.PlaylistAddCheck,
                                contentDescription = addToQueueContentDescription ?: stringResource(R.string.action_add_list_to_queue),
                                tint = if (isPlayEnabled) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                if (onAddClick != null) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 34.dp)
                            .clip(ACTION_PILL_SHAPE)
                            .background(colorScheme.surfaceContainerHigh)
                            .clickable(role = Role.Button, onClick = onAddClick)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = addContentDescription,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (showSort && sortMenuContent != null) {
                    Box {
                        Box(
                            modifier = Modifier
                                .heightIn(min = 34.dp)
                                .clip(ACTION_PILL_SHAPE)
                                .background(colorScheme.surfaceContainerHigh)
                                .clickable(role = Role.Button, onClick = { setExpanded(true) })
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Sort,
                                contentDescription = stringResource(R.string.action_sort),
                                tint = if (isSortActive) colorScheme.primary else colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        FastDropdownMenu(
                            expanded = expanded,
                            onDismissRequest = { setExpanded(false) },
                            shape = SORT_MENU_SHAPE,
                        ) {
                            sortMenuContent { setExpanded(false) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Three equal-width icon-only playback action pills ordered left-to-right as Add List to Queue,
 * Play All, and Shuffle, shared by Album Detail and local/WebDAV Folder views.
 */
@Composable
internal fun CollectionPlaybackActionBar(
    onAddAllToQueue: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffleAll: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    buttonHeight: Dp = 44.dp,
    buttonSpacing: Dp = 12.dp,
    buttonShape: Shape = COLLECTION_ACTION_PILL_SHAPE,
    tonalContainerColor: Color = Color.Unspecified,
    tonalContentColor: Color = Color.Unspecified,
) {
    val tonalColors = if (tonalContainerColor != Color.Unspecified) {
        val resolvedContent = if (tonalContentColor != Color.Unspecified) {
            tonalContentColor
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        }
        ButtonDefaults.filledTonalButtonColors(
            containerColor = tonalContainerColor,
            contentColor = resolvedContent,
            disabledContainerColor = tonalContainerColor.copy(alpha = 0.5f),
            disabledContentColor = resolvedContent.copy(alpha = 0.38f),
        )
    } else {
        ButtonDefaults.filledTonalButtonColors()
    }
    val zeroPadding = PaddingValues(0.dp)

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(buttonSpacing, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val itemModifier = Modifier
            .weight(1f)
            .height(buttonHeight)
        FilledTonalButton(
            onClick = onAddAllToQueue,
            enabled = enabled,
            shape = buttonShape,
            colors = tonalColors,
            contentPadding = zeroPadding,
            modifier = itemModifier,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.PlaylistAddCheck,
                contentDescription = stringResource(R.string.action_add_list_to_queue),
                modifier = Modifier.size(20.dp),
            )
        }

        Button(
            onClick = onPlayAll,
            enabled = enabled,
            shape = buttonShape,
            contentPadding = zeroPadding,
            modifier = itemModifier,
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = stringResource(R.string.action_play_all),
                modifier = Modifier.size(20.dp),
            )
        }

        FilledTonalButton(
            onClick = onShuffleAll,
            enabled = enabled,
            shape = buttonShape,
            colors = tonalColors,
            contentPadding = zeroPadding,
            modifier = itemModifier,
        ) {
            Icon(
                imageVector = Icons.Default.Shuffle,
                contentDescription = stringResource(R.string.action_shuffle),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

internal fun showAddedSongsToQueueToast(
    context: Context,
    resources: Resources,
    addedCount: Int,
) {
    if (addedCount <= 0) return
    val message = resources.getQuantityString(
        R.plurals.toast_added_songs_to_queue,
        addedCount,
        addedCount,
    )
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

@Composable
internal fun <T> SortMenuItems(
    headerTitle: String,
    options: List<T>,
    currentOption: T,
    labelFor: @Composable (T) -> String,
    onSelectOption: (T) -> Unit,
) {
    Text(
        headerTitle,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    options.forEach { option ->
        FastDropdownMenuItem(
            text = {
                Text(
                    labelFor(option),
                    fontWeight = if (currentOption == option) FontWeight.Bold else FontWeight.Normal,
                    color = if (currentOption == option) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            },
            leadingIcon = {
                if (currentOption == option) {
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
            onClick = { onSelectOption(option) },
        )
    }
}
