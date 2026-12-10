/**
 * OpenSourceLicensesComponents — Open-source library credits list and full license text viewer screens.
 *
 * @remarks
 * Virtualizes long verbatim license documents (such as 675-line GPL-3.0) with [LazyColumn] inside
 * a seamless sliced card so frame-1 slide-over transitions never compose, measure, or register
 * selection for hundreds of off-screen paragraphs up front. Pre-parsed paragraphs and URL spans are
 * resolved on [AppDispatchers.backgroundWorker] and cached in RAM via [OpenSourceLicenses].
 *
 * @see AboutScreen
 * @see OpenSourceCredit
 */
package com.quandot.musicplayer.feature.settings.ui.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.feature.settings.data.LicenseParagraph
import com.quandot.musicplayer.feature.settings.data.OpenSourceCredit
import com.quandot.musicplayer.feature.settings.data.OpenSourceLicenses
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.feature.settings.ui.AboutScreen


// ═══ Layout Constants & Shapes ═══
internal const val ABOUT_CONTENT_MAX_WIDTH_DP: Int = 680

private val CREDIT_CARD_SHAPE = RoundedCornerShape(20.dp)
private val CREDIT_BADGE_SHAPE = RoundedCornerShape(6.dp)
private val LICENSE_CARD_RADIUS = 22.dp
private val LICENSE_CARD_SHAPE = RoundedCornerShape(LICENSE_CARD_RADIUS)
private val LICENSE_CARD_TOP_SHAPE = RoundedCornerShape(
    topStart = LICENSE_CARD_RADIUS,
    topEnd = LICENSE_CARD_RADIUS,
)
private val LICENSE_CARD_BOTTOM_SHAPE = RoundedCornerShape(
    bottomStart = LICENSE_CARD_RADIUS,
    bottomEnd = LICENSE_CARD_RADIUS,
)
private val LICENSE_BADGE_SHAPE = RoundedCornerShape(8.dp)

private enum class CardSlicePosition {
    SINGLE,
    FIRST,
    MIDDLE,
    LAST,
}

// ═══ Open-Source Licenses List ═══

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OpenSourceLicensesScreen(
    credits: List<OpenSourceCredit>,
    onBackClick: () -> Unit,
    onSelectCredit: (OpenSourceCredit) -> Unit,
) {
    val layout = rememberAdaptiveLayoutInfo()
    val safeInsets = systemSafeInsets()
    val layoutDir = LocalLayoutDirection.current
    val horizontalSafePad = safeInsets.only(WindowInsetsSides.Horizontal).asPaddingValues()
    val safeStart = horizontalSafePad.calculateStartPadding(layoutDir) + layout.horizontalPadding
    val safeEnd = horizontalSafePad.calculateEndPadding(layoutDir) + layout.horizontalPadding

    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val cardColor = colorScheme.surfaceContainer
    val cardBorderColor = colorScheme.outlineVariant.copy(alpha = 0.25f)
    val badgeColor = colorScheme.secondaryContainer
    val badgeTextColor = colorScheme.onSecondaryContainer
    val titleColor = colorScheme.onSurface
    val subtitleColor = colorScheme.onSurfaceVariant

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface),
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.about_open_source_title),
                    fontWeight = FontWeight.Bold,
                    style = typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            navigationIcon = {
                CircleBackButton(
                    onClick = onBackClick,
                    modifier = Modifier.padding(start = 12.dp, end = 8.dp),
                )
            },
            windowInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = colorScheme.surface,
            ),
        )

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom)),
            contentPadding = PaddingValues(
                start = safeStart,
                end = safeEnd,
                top = 8.dp,
                bottom = 24.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(
                items = credits,
                key = { it.id },
                contentType = { "oss_credit" },
            ) { credit ->
                Row(
                    modifier = Modifier
                        .widthIn(max = ABOUT_CONTENT_MAX_WIDTH_DP.dp)
                        .fillMaxWidth()
                        .clip(CREDIT_CARD_SHAPE)
                        .background(cardColor)
                        .border(1.dp, cardBorderColor, CREDIT_CARD_SHAPE)
                        .clickable { onSelectCredit(credit) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = credit.name,
                            style = typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = titleColor,
                        )
                        Text(
                            text = credit.author,
                            style = typography.bodySmall,
                            color = subtitleColor,
                        )
                        Text(
                            text = credit.licenseName,
                            style = typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeTextColor,
                            modifier = Modifier
                                .background(badgeColor, CREDIT_BADGE_SHAPE)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }

                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = subtitleColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

// ═══ License Detail Screen ═══

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LicenseDetailScreen(
    credit: OpenSourceCredit,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    val cachedParagraphs = remember(credit.id) {
        OpenSourceLicenses.getCachedLicenseParagraphs(credit)
    }
    val licenseParagraphs by produceState(
        initialValue = cachedParagraphs ?: remember(credit.id) {
            OpenSourceLicenses.getHeaderLicenseParagraphs(credit)
        },
        key1 = credit.id,
    ) {
        if (cachedParagraphs == null) {
            value = withContext(AppDispatchers.backgroundWorker) {
                OpenSourceLicenses.resolveLicenseParagraphs(context, credit)
            }
        }
    }

    val linkColor = colorScheme.primary
    val linkStyles = remember(linkColor) {
        TextLinkStyles(
            style = SpanStyle(
                color = linkColor,
                textDecoration = TextDecoration.Underline,
            ),
        )
    }
    val baseBodySmall = typography.bodySmall
    val licenseBodyStyle = remember(baseBodySmall) {
        baseBodySmall.copy(
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
        )
    }
    val bodyCardColor = colorScheme.surfaceContainerLow
    val bodyBorderColor = colorScheme.outlineVariant.copy(alpha = 0.22f)
    val bodyTextColor = colorScheme.onSurfaceVariant

    val layout = rememberAdaptiveLayoutInfo()
    val safeInsets = systemSafeInsets()
    val layoutDir = LocalLayoutDirection.current
    val horizontalSafePad = safeInsets.only(WindowInsetsSides.Horizontal).asPaddingValues()
    val safeStart = horizontalSafePad.calculateStartPadding(layoutDir) + layout.horizontalPadding
    val safeEnd = horizontalSafePad.calculateEndPadding(layoutDir) + layout.horizontalPadding

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface),
    ) {
        TopAppBar(
            title = {
                Text(
                    text = credit.name,
                    fontWeight = FontWeight.Bold,
                    style = typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            navigationIcon = {
                CircleBackButton(
                    onClick = onBackClick,
                    modifier = Modifier.padding(start = 12.dp, end = 8.dp),
                )
            },
            windowInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = colorScheme.surface,
            ),
        )

        SelectionContainer(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom)),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = safeStart,
                    end = safeEnd,
                    top = 8.dp,
                    bottom = 28.dp,
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item(key = "license_header", contentType = "license_header") {
                    DisableSelection {
                        LicenseHeaderCard(
                            credit = credit,
                            onOpenUrl = { linkUrl -> runCatching { uriHandler.openUri(linkUrl) } },
                            modifier = Modifier
                                .widthIn(max = ABOUT_CONTENT_MAX_WIDTH_DP.dp)
                                .fillMaxWidth()
                                .padding(bottom = 14.dp),
                        )
                    }
                }

                itemsIndexed(
                    items = licenseParagraphs,
                    key = { index, _ -> "para_$index" },
                    contentType = { _, _ -> "license_paragraph" },
                ) { index, paragraph ->
                    val slicePosition = when {
                        licenseParagraphs.size <= 1 -> CardSlicePosition.SINGLE
                        index == 0 -> CardSlicePosition.FIRST
                        index == licenseParagraphs.lastIndex -> CardSlicePosition.LAST
                        else -> CardSlicePosition.MIDDLE
                    }
                    LicenseParagraphSlice(
                        paragraph = paragraph,
                        position = slicePosition,
                        linkStyles = linkStyles,
                        cardColor = bodyCardColor,
                        borderColor = bodyBorderColor,
                        textStyle = licenseBodyStyle,
                        textColor = bodyTextColor,
                        modifier = Modifier
                            .widthIn(max = ABOUT_CONTENT_MAX_WIDTH_DP.dp)
                            .fillMaxWidth(),
                    )
                }
            }
        }
    }
}

// ═══ Sub-components ═══

@Composable
private fun LicenseHeaderCard(
    credit: OpenSourceCredit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val urls = credit.allUrls

    Column(
        modifier = modifier
            .clip(LICENSE_CARD_SHAPE)
            .background(colorScheme.surfaceContainer)
            .border(
                width = 1.dp,
                color = colorScheme.outlineVariant.copy(alpha = 0.28f),
                shape = LICENSE_CARD_SHAPE,
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = credit.name,
            style = typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface,
        )
        Text(
            text = credit.author,
            style = typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
        )
        Text(
            text = credit.artifact,
            style = typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Row(
            verticalAlignment = if (urls.size > 1) Alignment.Top else Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = credit.licenseName,
                style = typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onPrimaryContainer,
                modifier = Modifier
                    .background(colorScheme.primaryContainer, LICENSE_BADGE_SHAPE)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                urls.forEach { linkUrl ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .clip(LICENSE_BADGE_SHAPE)
                            .clickable { onOpenUrl(linkUrl) }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = linkUrl,
                            style = typography.labelSmall.copy(
                                textDecoration = TextDecoration.Underline,
                            ),
                            color = colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LicenseParagraphSlice(
    paragraph: LicenseParagraph,
    position: CardSlicePosition,
    linkStyles: TextLinkStyles,
    cardColor: Color,
    borderColor: Color,
    textStyle: TextStyle,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    val sliceModifier = modifier
        .licenseSliceContainer(
            position = position,
            cardColor = cardColor,
            borderColor = borderColor,
        )
        .padding(
            start = 16.dp,
            end = 16.dp,
            top = if ((position == CardSlicePosition.SINGLE) || (position == CardSlicePosition.FIRST)) 16.dp else 0.dp,
            bottom = if ((position == CardSlicePosition.SINGLE) || (position == CardSlicePosition.LAST)) 16.dp else 10.dp,
        )

    if (paragraph.links.isEmpty()) {
        Text(
            text = paragraph.text,
            style = textStyle,
            color = textColor,
            modifier = sliceModifier,
        )
        return
    }

    val annotated = remember(paragraph, linkStyles) {
        buildAnnotatedString {
            append(paragraph.text)
            paragraph.links.forEach { link ->
                addLink(
                    url = LinkAnnotation.Url(url = link.url, styles = linkStyles),
                    start = link.start,
                    end = link.end,
                )
            }
        }
    }
    Text(
        text = annotated,
        style = textStyle,
        color = textColor,
        modifier = sliceModifier,
    )
}

// ═══ Private Helpers ═══

private fun Modifier.licenseSliceContainer(
    position: CardSlicePosition,
    cardColor: Color,
    borderColor: Color,
): Modifier = when (position) {
    CardSlicePosition.SINGLE -> this
        .clip(LICENSE_CARD_SHAPE)
        .background(cardColor)
        .border(1.dp, borderColor, LICENSE_CARD_SHAPE)

    CardSlicePosition.FIRST -> this
        .clip(LICENSE_CARD_TOP_SHAPE)
        .background(cardColor)
        .drawSliceBorder(position = position, borderColor = borderColor)

    CardSlicePosition.MIDDLE -> this
        .background(cardColor)
        .drawSliceBorder(position = position, borderColor = borderColor)

    CardSlicePosition.LAST -> this
        .clip(LICENSE_CARD_BOTTOM_SHAPE)
        .background(cardColor)
        .drawSliceBorder(position = position, borderColor = borderColor)
}

/**
 * Draws only the exposed edges for a vertically sliced card item so adjacent [LazyColumn] rows
 * appear as one continuous rounded card without horizontal seam borders.
 */
private fun Modifier.drawSliceBorder(
    position: CardSlicePosition,
    borderColor: Color,
): Modifier = drawWithCache {
    val strokePx = 1.dp.toPx()
    val halfStroke = strokePx / 2f
    val cornerRadius = (LICENSE_CARD_RADIUS.toPx() - halfStroke).coerceAtLeast(0f)
    val arcDiameter = cornerRadius * 2f

    when (position) {
        CardSlicePosition.MIDDLE -> {
            val rightX = size.width - halfStroke
            onDrawBehind {
                drawLine(borderColor, Offset(halfStroke, 0f), Offset(halfStroke, size.height), strokePx)
                drawLine(borderColor, Offset(rightX, 0f), Offset(rightX, size.height), strokePx)
            }
        }

        CardSlicePosition.FIRST -> {
            val path = Path().apply {
                moveTo(halfStroke, size.height)
                lineTo(halfStroke, halfStroke + cornerRadius)
                arcTo(
                    rect = Rect(halfStroke, halfStroke, halfStroke + arcDiameter, halfStroke + arcDiameter),
                    startAngleDegrees = 180f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
                lineTo(size.width - halfStroke - cornerRadius, halfStroke)
                arcTo(
                    rect = Rect(
                        size.width - halfStroke - arcDiameter,
                        halfStroke,
                        size.width - halfStroke,
                        halfStroke + arcDiameter,
                    ),
                    startAngleDegrees = 270f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
                lineTo(size.width - halfStroke, size.height)
            }
            val stroke = Stroke(width = strokePx)
            onDrawBehind {
                drawPath(path = path, color = borderColor, style = stroke)
            }
        }

        CardSlicePosition.LAST -> {
            val bottomY = size.height - halfStroke
            val path = Path().apply {
                moveTo(halfStroke, 0f)
                lineTo(halfStroke, bottomY - cornerRadius)
                arcTo(
                    rect = Rect(halfStroke, bottomY - arcDiameter, halfStroke + arcDiameter, bottomY),
                    startAngleDegrees = 180f,
                    sweepAngleDegrees = -90f,
                    forceMoveTo = false,
                )
                lineTo(size.width - halfStroke - cornerRadius, bottomY)
                arcTo(
                    rect = Rect(
                        size.width - halfStroke - arcDiameter,
                        bottomY - arcDiameter,
                        size.width - halfStroke,
                        bottomY,
                    ),
                    startAngleDegrees = 90f,
                    sweepAngleDegrees = -90f,
                    forceMoveTo = false,
                )
                lineTo(size.width - halfStroke, 0f)
            }
            val stroke = Stroke(width = strokePx)
            onDrawBehind {
                drawPath(path = path, color = borderColor, style = stroke)
            }
        }

        CardSlicePosition.SINGLE -> onDrawBehind { }
    }
}
