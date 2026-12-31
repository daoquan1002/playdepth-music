/**
 * NowPlayingLyricsStaticAndStates — Static lyrics viewer, empty/instrumental states,
 * attribution footer, CJK script detector helper, and vertical edge-fade modifier.
 */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.database.lyrics.LyricsScriptDetector
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricsDisplayMode

// ═══ Constants ═══
internal val LYRICS_STATE_ICON_SHAPE = RoundedCornerShape(18.dp)
internal val LYRICS_ACTION_BUTTON_SHAPE = RoundedCornerShape(20.dp)
internal val DEFAULT_VERTICAL_FADE_HEIGHT = 44.dp
internal const val DEFAULT_VERTICAL_FADE_FRACTION = 0.14f

// ═══ Static (Plain) Lyrics View ═══
@Suppress("DestructuringDeclarationWithTooManyEntries")
@Composable
internal fun StaticLyricsList(
    songId: Long,
    lyrics: LyricDocument,
    isCompact: Boolean,
    isTabletExpanded: Boolean,
    fontSizeMode: String,
    alignmentMode: String,
    primaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    edgeFadeTopColor: Color? = null,
    edgeFadeBottomColor: Color? = null,
    syncButtonBottomPadding: Dp,
    syncButtonOffsetYPxProvider: (() -> Float)?,
    displayMode: LyricsDisplayMode = LyricsDisplayMode.ORIGINAL_ONLY,
    canTransliterate: Boolean = lyrics.hasAnyTransliteration,
    canTranslate: Boolean = lyrics.hasAnyTranslation,
    isEnhancing: Boolean = false,
    canUpgradeWithByok: Boolean = false,
    onCycleDisplayMode: () -> Unit = {},
    onUpgradeWithByok: () -> Unit = {},
    onReloadLyrics: () -> Unit,
    onImportLyrics: () -> Unit = {},
) {
    val isCentered = alignmentMode == "center"
    val baseSizeSp = when (fontSizeMode) {
        "small" -> when {
            isCompact -> 14f
            isTabletExpanded -> 19f
            else -> 16f
        }
        "large" -> when {
            isCompact -> 18f
            isTabletExpanded -> 24f
            else -> 21f
        }
        else -> when {
            isCompact -> 16f
            isTabletExpanded -> 21f
            else -> 18f
        }
    }
    val lineHeightSp = baseSizeSp * 1.48f
    val subSizeSp = (baseSizeSp * 0.72f).coerceAtLeast(12f)
    val subLineHeightSp = subSizeSp * 1.38f
    val listState = rememberLazyListState()
    val isUserDragging by listState.interactionSource.collectIsDraggedAsState()
    val isListNonScrollable by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            isLyricsListNonScrollable(
                totalItemsCount = info.totalItemsCount,
                hasVisibleItems = info.visibleItemsInfo.isNotEmpty(),
                canScrollForward = listState.canScrollForward,
                canScrollBackward = listState.canScrollBackward,
            )
        }
    }
    var showReloadButton by remember(songId) { mutableStateOf(value = false) }
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    LaunchedEffect(songId) {
        if ((listState.firstVisibleItemIndex != 0) || (listState.firstVisibleItemScrollOffset != 0)) {
            listState.scrollToItem(0)
        }
    }
    LaunchedEffect(isUserDragging, listState.isScrollInProgress, songId, isEnhancing) {
        if (isUserDragging || listState.isScrollInProgress) {
            showReloadButton = true
        } else if (showReloadButton && !isEnhancing) {
            delay(3_000L.milliseconds)
            showReloadButton = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val bodyLargeBase = MaterialTheme.typography.bodyLarge
        val bodyMediumBase = MaterialTheme.typography.bodyMedium
        val resolvedPrimaryStyle = remember(bodyLargeBase, baseSizeSp, lineHeightSp) {
            bodyLargeBase.copy(
                fontSize = baseSizeSp.sp,
                lineHeight = lineHeightSp.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        val resolvedCjkPrimaryStyle = remember(resolvedPrimaryStyle) {
            resolvedPrimaryStyle.copy(fontWeight = FontWeight.Bold)
        }
        val resolvedSubStyle = remember(bodyMediumBase, subSizeSp, subLineHeightSp) {
            bodyMediumBase.copy(
                fontSize = subSizeSp.sp,
                lineHeight = subLineHeightSp.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .fadingVerticalEdges(
                    topOverlayColor = edgeFadeTopColor,
                    bottomOverlayColor = edgeFadeBottomColor,
                    showTopFadeProvider = { listState.canScrollBackward },
                    showBottomFadeProvider = { listState.canScrollForward },
                ),
            contentPadding = PaddingValues(
                top = if (isCompact) 32.dp else 46.dp,
                bottom = maxOf(if (isCompact) 56.dp else 76.dp, syncButtonBottomPadding + 52.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(
                when {
                    isCompact -> 10.dp
                    isTabletExpanded -> 14.dp
                    else -> 12.dp
                },
            ),
        ) {
            items(
                count = lyrics.lines.size,
                key = { idx -> "${songId}_plain_$idx" },
                contentType = { idx -> if (lyrics.lines[idx].text.isEmpty()) "plain_lyric_spacer" else "plain_lyric_line" },
            ) { idx ->
                val (_, _, text, _, _, _, translation, romanization) = lyrics.lines[idx]
                if (text.isEmpty()) {
                    Spacer(modifier = Modifier.height(if (isCompact) 8.dp else 12.dp))
                } else {
                    val showTr = (displayMode == LyricsDisplayMode.WITH_TRANSLITERATION) || (displayMode == LyricsDisplayMode.FULL)
                    val showTl = (displayMode == LyricsDisplayMode.WITH_TRANSLATION) || (displayMode == LyricsDisplayMode.FULL)
                    val trText = if (showTr) LyricsScriptDetector.sanitizeTransliteration(text, romanization) else null
                    val tlText = if (showTl) translation?.takeIf { it.isNotBlank() } else null
                    val topSecondaryText = trText ?: tlText
                    val bottomTranslationText = if (trText != null) tlText else null
                    val align = if (isCentered) TextAlign.Center else TextAlign.Start
                    val secondaryColor = primaryContentColor.copy(alpha = 0.65f)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                    ) {
                        if (topSecondaryText != null) {
                            Text(
                                text = topSecondaryText,
                                style = resolvedSubStyle,
                                textAlign = align,
                                color = secondaryColor,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 2.dp),
                            )
                        }
                        Text(
                            text = text,
                            style = if (containsCjkIdeographOrSyllable(text)) resolvedCjkPrimaryStyle else resolvedPrimaryStyle,
                            textAlign = align,
                            color = primaryContentColor.copy(alpha = 0.86f),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (bottomTranslationText != null) {
                            Text(
                                text = bottomTranslationText,
                                style = resolvedSubStyle,
                                textAlign = align,
                                color = secondaryColor,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp),
                            )
                        }
                    }
                }
            }
            val meta = lyrics.metadata
            if ((meta != null) && !meta.providerName.isNullOrBlank()) {
                item(key = "${songId}_plain_lyrics_attribution", contentType = "attribution") {
                    LyricsAttributionFooter(
                        metadata = meta,
                        isCentered = isCentered,
                        primaryContentColor = primaryContentColor,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = showReloadButton || isListNonScrollable,
            enter = M3Motion.floatingPillEnter(animationsEnabled),
            exit = M3Motion.floatingPillExit(animationsEnabled),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = syncButtonBottomPadding)
                .then(
                    if (syncButtonOffsetYPxProvider != null) {
                        Modifier.graphicsLayer { translationY = syncButtonOffsetYPxProvider() }
                    } else {
                        Modifier
                    },
                ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    LyricsEnhancementToolbar(
                        displayMode = displayMode,
                        canTransliterate = canTransliterate,
                        canTranslate = canTranslate,
                        isEnhancing = isEnhancing,
                        canUpgradeWithByok = canUpgradeWithByok,
                        primaryContentColor = primaryContentColor,
                        chipContainerColor = chipContainerColor,
                        chipContentColor = chipContentColor,
                        onCycleDisplayMode = onCycleDisplayMode,
                        onUpgradeWithByok = onUpgradeWithByok,
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FloatingLyricsIconButton(
                        icon = Icons.Outlined.FileOpen,
                        contentDescription = stringResource(R.string.lyrics_import_action),
                        onClick = onImportLyrics,
                        primaryContentColor = primaryContentColor,
                        chipContainerColor = chipContainerColor,
                        chipContentColor = chipContentColor,
                    )

                    FloatingLyricsIconButton(
                        icon = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.lyrics_reload_action),
                        onClick = onReloadLyrics,
                        primaryContentColor = primaryContentColor,
                        chipContainerColor = chipContainerColor,
                        chipContentColor = chipContentColor,
                    )
                }
            }
        }
    }
}

// ═══ Attribution Footer & CJK Script Detection ═══
@Composable
internal fun LyricsAttributionFooter(
    metadata: LyricMetadata,
    isCentered: Boolean,
    primaryContentColor: Color,
) {
    val providerName = metadata.providerName?.takeIf { it.isNotBlank() } ?: return
    val providerUrl = metadata.providerUrl?.takeIf { it.isNotBlank() }
    val submitterName = metadata.submitterName?.takeIf { it.isNotBlank() }
    val submitterUrl = metadata.submitterUrl?.takeIf { it.isNotBlank() }
    val uriHandler = LocalUriHandler.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 8.dp, start = 4.dp, end = 4.dp),
        horizontalAlignment = if (isCentered) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = stringResource(R.string.lyrics_attribution_provider, providerName),
            style = MaterialTheme.typography.labelMedium,
            color = primaryContentColor.copy(alpha = 0.52f),
            modifier = if (providerUrl != null) {
                Modifier.clickable { runCatching { uriHandler.openUri(providerUrl) } }
            } else {
                Modifier
            },
        )
        submitterName?.let { name ->
            Text(
                text = stringResource(R.string.lyrics_attribution_submitter, name),
                style = MaterialTheme.typography.labelSmall,
                color = primaryContentColor.copy(alpha = 0.44f),
                modifier = if (submitterUrl != null) {
                    Modifier.clickable { runCatching { uriHandler.openUri(submitterUrl) } }
                } else {
                    Modifier
                },
            )
        }
    }
}

/** Returns true if [text] contains Chinese/Japanese/Korean ideographs, kana, bopomofo, or hangul. */
internal fun containsCjkIdeographOrSyllable(text: String): Boolean {
    var index = 0
    while (index < text.length) {
        val cp = text.codePointAt(index)
        if (Character.isIdeographic(cp)) return true
        when (cp) {
            in 0x3040..0x309F,
            in 0x30A0..0x30FF,
            in 0x31F0..0x31FF,
            in 0xFF65..0xFF9F,
            in 0xAC00..0xD7AF,
            in 0x1100..0x11FF,
            in 0x3130..0x318F,
            in 0xA960..0xA97F,
            in 0xD7B0..0xD7FF,
            in 0x3100..0x312F,
            in 0x31A0..0x31BF,
            in 0x4E00..0x9FFF,
            in 0x3400..0x4DBF,
            in 0xF900..0xFAFF,
            -> return true
        }
        index += Character.charCount(cp)
    }
    return false
}

// ═══ Instrumental, Empty & Edge Fade Controls ═══
@Composable
internal fun InstrumentalLyricsState(
    isCompact: Boolean,
    primaryContentColor: Color,
    secondaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    onReloadLyrics: () -> Unit,
    onImportLyrics: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(if (isCompact) 46.dp else 56.dp)
                .clip(LYRICS_STATE_ICON_SHAPE)
                .background(chipContainerColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                tint = chipContentColor,
                modifier = Modifier.size(if (isCompact) 24.dp else 28.dp),
            )
        }

        Text(
            text = stringResource(R.string.lyrics_instrumental_title),
            style = if (isCompact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = primaryContentColor,
            textAlign = TextAlign.Center,
        )

        Text(
            text = stringResource(R.string.lyrics_instrumental_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = secondaryContentColor,
            textAlign = TextAlign.Center,
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            OutlinedButton(
                onClick = onReloadLyrics,
                shape = LYRICS_ACTION_BUTTON_SHAPE,
                border = BorderStroke(1.dp, primaryContentColor.copy(alpha = 0.22f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = primaryContentColor),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.lyrics_reload_action),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            OutlinedButton(
                onClick = onImportLyrics,
                shape = LYRICS_ACTION_BUTTON_SHAPE,
                border = BorderStroke(1.dp, primaryContentColor.copy(alpha = 0.22f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = primaryContentColor),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.FileOpen,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.lyrics_import_action),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
internal fun EmptyLyricsState(
    isCompact: Boolean,
    primaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    onReloadLyrics: () -> Unit,
    onImportLyrics: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 10.dp else 14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(if (isCompact) 46.dp else 56.dp)
                .clip(LYRICS_STATE_ICON_SHAPE)
                .background(chipContainerColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Article,
                contentDescription = null,
                tint = chipContentColor,
                modifier = Modifier.size(if (isCompact) 24.dp else 28.dp),
            )
        }

        Text(
            text = stringResource(R.string.lyrics_empty_title),
            style = if (isCompact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = primaryContentColor,
            textAlign = TextAlign.Center,
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            FilledTonalButton(
                onClick = onReloadLyrics,
                shape = LYRICS_ACTION_BUTTON_SHAPE,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = chipContainerColor,
                    contentColor = chipContentColor,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.lyrics_reload_action),
                    fontWeight = FontWeight.SemiBold,
                )
            }

            OutlinedButton(
                onClick = onImportLyrics,
                shape = LYRICS_ACTION_BUTTON_SHAPE,
                border = BorderStroke(1.dp, primaryContentColor.copy(alpha = 0.22f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = primaryContentColor),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.FileOpen,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.lyrics_import_action),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
internal fun FloatingLyricsIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    primaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    modifier: Modifier = Modifier,
) {
    CompositionLocalProvider(LocalContentColor provides chipContentColor) {
        Box(
            modifier = modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(chipContainerColor.copy(alpha = 0.86f))
                .border(1.dp, primaryContentColor.copy(alpha = 0.16f), CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

/**
 * Fades the top and bottom edges of scrollable lyrics and queue containers.
 *
 * When [topOverlayColor] and [bottomOverlayColor] are supplied (solid/smooth known backdrop
 * without wallpaper), draws lightweight `SrcOver` gradient caps instead of wrapping the
 * entire viewport LazyColumn in a `CompositingStrategy.Offscreen` FBO.
 */
internal fun Modifier.fadingVerticalEdges(
    topOverlayColor: Color? = null,
    bottomOverlayColor: Color? = null,
    maxFadeHeight: Dp = DEFAULT_VERTICAL_FADE_HEIGHT,
    maxFadeFraction: Float = DEFAULT_VERTICAL_FADE_FRACTION,
    showTopFadeProvider: (() -> Boolean)? = null,
    showBottomFadeProvider: (() -> Boolean)? = null,
): Modifier {
    val useOverlay = (topOverlayColor != null) && (bottomOverlayColor != null)
    val base = if (useOverlay) this else this.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    val edgeBlendMode = if (useOverlay) BlendMode.SrcOver else BlendMode.DstIn
    return base.drawWithCache {
        val fadePx = minOf(size.height * maxFadeFraction, maxFadeHeight.toPx())
        val hasFade = (fadePx > 0f) && (size.height > (fadePx * 2f))
        val topBrush = if (hasFade) {
            Brush.verticalGradient(
                colors = if (topOverlayColor != null) listOf(topOverlayColor, Color.Transparent) else listOf(Color.Transparent, Color.Black),
                startY = 0f,
                endY = fadePx,
            )
        } else {
            null
        }
        val bottomBrush = if (hasFade) {
            Brush.verticalGradient(
                colors = if (bottomOverlayColor != null) listOf(Color.Transparent, bottomOverlayColor) else listOf(Color.Black, Color.Transparent),
                startY = size.height - fadePx,
                endY = size.height,
            )
        } else {
            null
        }
        onDrawWithContent {
            drawContent()
            if ((topBrush != null) && (showTopFadeProvider?.invoke() ?: true)) {
                drawRect(brush = topBrush, topLeft = Offset.Zero, size = Size(size.width, fadePx), blendMode = edgeBlendMode)
            }
            if ((bottomBrush != null) && (showBottomFadeProvider?.invoke() ?: true)) {
                drawRect(brush = bottomBrush, topLeft = Offset(0f, size.height - fadePx), size = Size(size.width, fadePx), blendMode = edgeBlendMode)
            }
        }
    }
}
