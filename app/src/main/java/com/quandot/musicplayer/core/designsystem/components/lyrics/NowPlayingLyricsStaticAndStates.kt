/**
 * NowPlayingLyricsStaticAndStates — Static lyrics viewer, empty/instrumental states,
 * attribution footer, delay dialog, and vertical edge-fade modifier.
 *
 * @remarks
 * Extracted from [NowPlayingLyricsPanel] with identical public/internal behavior and GPU edge-fade
 * optimizations.
 */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.outlined.FolderOpen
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
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay

// Internal modules
import com.quandot.musicplayer.R

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricsDisplayMode
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion

// ═══ Constants ═══
private val LYRICS_STATE_ICON_SHAPE = RoundedCornerShape(18.dp)
private val LYRICS_ACTION_BUTTON_SHAPE = RoundedCornerShape(20.dp)
private val DEFAULT_VERTICAL_FADE_HEIGHT = 44.dp
private const val DEFAULT_VERTICAL_FADE_FRACTION = 0.14f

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
    var showReloadButton by remember(songId, lyrics) { mutableStateOf(value = false) }
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    LaunchedEffect(songId, lyrics) {
        listState.scrollToItem(0)
    }
    LaunchedEffect(isUserDragging, listState.isScrollInProgress, songId, lyrics) {
        if (isUserDragging || listState.isScrollInProgress) {
            showReloadButton = true
        } else if (showReloadButton) {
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
            // NotoSansCJK ships only Regular (400) and Bold (700) on many OEM ROMs,
            // so SemiBold/Medium collapses to Regular unless upgraded to FontWeight.Bold.
            resolvedPrimaryStyle.copy(fontWeight = FontWeight.Bold)
        }
        val resolvedRomanizedStyle = remember(bodyMediumBase, subSizeSp, subLineHeightSp) {
            bodyMediumBase.copy(
                fontSize = subSizeSp.sp,
                lineHeight = subLineHeightSp.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        val resolvedTranslationStyle = remember(bodyMediumBase, subSizeSp, subLineHeightSp) {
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
                ),
            contentPadding = PaddingValues(
                top = if (isCompact) 32.dp else 46.dp,
                bottom = if (isCompact) 56.dp else 76.dp,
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
                    val trText = if (showTr) romanization?.takeIf { it.isNotBlank() } else null
                    val tlText = if (showTl) translation?.takeIf { it.isNotBlank() } else null
                    val topSecondaryText = trText ?: tlText
                    val topSecondaryStyle = if (trText != null) resolvedRomanizedStyle else resolvedTranslationStyle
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
                                style = topSecondaryStyle,
                                textAlign = align,
                                color = secondaryColor,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 2.dp),
                            )
                        }
                        val primaryStyle = if (containsCjkIdeographOrSyllable(text)) {
                            resolvedCjkPrimaryStyle
                        } else {
                            resolvedPrimaryStyle
                        }
                        Text(
                            text = text,
                            style = primaryStyle,
                            textAlign = align,
                            color = primaryContentColor.copy(alpha = 0.86f),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (bottomTranslationText != null) {
                            Text(
                                text = bottomTranslationText,
                                style = resolvedTranslationStyle,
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
            visible = showReloadButton,
            enter = if (animationsEnabled) {
                fadeIn(tween(180, easing = M3Motion.EmphasizedDecelerate)) +
                    slideInVertically(
                        M3Motion.spatialSpring(
                            stiffness = Spring.StiffnessMediumLow,
                            visibilityThreshold = IntOffset(1, 1),
                        ),
                    ) { it / 2 } +
                    scaleIn(
                        M3Motion.spatialSpring(
                            stiffness = Spring.StiffnessMediumLow,
                            visibilityThreshold = 0.001f,
                        ),
                        initialScale = 0.90f,
                    )
            } else {
                EnterTransition.None
            },
            exit = if (animationsEnabled) {
                fadeOut(tween(140, easing = M3Motion.EmphasizedAccelerate)) +
                    slideOutVertically(
                        M3Motion.snappySpring(visibilityThreshold = IntOffset(1, 1)),
                    ) { it / 2 } +
                    scaleOut(
                        M3Motion.snappySpring(visibilityThreshold = 0.001f),
                        targetScale = 0.92f,
                    )
            } else {
                ExitTransition.None
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, bottom = syncButtonBottomPadding)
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
                verticalAlignment = Alignment.CenterVertically,
            ) {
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

                Spacer(modifier = Modifier.weight(1f))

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

// ═══ Attribution Footer ═══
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

// ═══ CJK Script Detection ═══

/**
 * Returns true if [text] contains Chinese/Japanese/Korean ideographs, kana, bopomofo, or hangul.
 *
 * @remarks
 * Used to elevate static lyric lines to [FontWeight.Bold] because system CJK fallback fonts
 * commonly lack intermediate 500/600 weights and otherwise fall back to Regular (400).
 */
internal fun containsCjkIdeographOrSyllable(text: String): Boolean {
    var index = 0
    while (index < text.length) {
        val cp = text.codePointAt(index)
        if (Character.isIdeographic(cp)) return true
        when (cp) {
            in 0x3040..0x309F, // Hiragana
            in 0x30A0..0x30FF, // Katakana
            in 0x31F0..0x31FF, // Katakana Phonetic Extensions
            in 0xFF65..0xFF9F, // Halfwidth Katakana
            in 0xAC00..0xD7AF, // Hangul Syllables
            in 0x1100..0x11FF, // Hangul Jamo
            in 0x3130..0x318F, // Hangul Compatibility Jamo
            in 0xA960..0xA97F, // Hangul Jamo Extended-A
            in 0xD7B0..0xD7FF, // Hangul Jamo Extended-B
            in 0x3100..0x312F, // Bopomofo
            in 0x31A0..0x31BF, // Bopomofo Extended
            in 0x4E00..0x9FFF, // CJK Unified Ideographs
            in 0x3400..0x4DBF, // CJK Unified Ideographs Extension A
            in 0xF900..0xFAFF, // CJK Compatibility Ideographs
            -> return true
        }
        index += Character.charCount(cp)
    }
    return false
}

// ═══ Instrumental, Empty & Reload Controls ═══
@Composable
internal fun InstrumentalLyricsState(
    isCompact: Boolean,
    primaryContentColor: Color,
    secondaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    onReloadLyrics: () -> Unit,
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
    }
}

@Composable
internal fun EmptyLyricsState(
    hasAllFilesAccess: Boolean,
    isCompact: Boolean,
    primaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    onRequestFileAccess: () -> Unit,
    onReloadLyrics: () -> Unit,
) {
    val needsAllFilesPrompt = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) && !hasAllFilesAccess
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

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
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

            if (needsAllFilesPrompt) {
                OutlinedButton(
                    onClick = onRequestFileAccess,
                    shape = LYRICS_ACTION_BUTTON_SHAPE,
                    border = BorderStroke(1.dp, primaryContentColor.copy(alpha = 0.24f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = primaryContentColor),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.lyrics_grant_files_action),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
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
): Modifier {
    val useOverlay = (topOverlayColor != null) && (bottomOverlayColor != null)
    val base = if (useOverlay) {
        this
    } else {
        this.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    }
    val edgeBlendMode = if (useOverlay) BlendMode.SrcOver else BlendMode.DstIn
    return base.drawWithCache {
        val fadePx = minOf(size.height * maxFadeFraction, maxFadeHeight.toPx())
        val hasFade = (fadePx > 0f) && (size.height > (fadePx * 2f))
        val topBrush = if (hasFade) {
            Brush.verticalGradient(
                colors = if (topOverlayColor != null) {
                    listOf(topOverlayColor, Color.Transparent)
                } else {
                    listOf(Color.Transparent, Color.Black)
                },
                startY = 0f,
                endY = fadePx,
            )
        } else {
            null
        }
        val bottomBrush = if (hasFade) {
            Brush.verticalGradient(
                colors = if (bottomOverlayColor != null) {
                    listOf(Color.Transparent, bottomOverlayColor)
                } else {
                    listOf(Color.Black, Color.Transparent)
                },
                startY = size.height - fadePx,
                endY = size.height,
            )
        } else {
            null
        }
        onDrawWithContent {
            drawContent()
            if ((topBrush != null) && (bottomBrush != null)) {
                drawRect(
                    brush = topBrush,
                    topLeft = Offset.Zero,
                    size = Size(size.width, fadePx),
                    blendMode = edgeBlendMode,
                )
                drawRect(
                    brush = bottomBrush,
                    topLeft = Offset(0f, size.height - fadePx),
                    size = Size(size.width, fadePx),
                    blendMode = edgeBlendMode,
                )
            }
        }
    }
}
