/** AboutScreen — Application identity, open-source credits directory, and full license viewer. */
package com.quandot.musicplayer.feature.settings.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.Calendar
import com.quandot.musicplayer.BuildConfig
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.UsbDacManager
import com.quandot.musicplayer.core.common.ManualUpdateStatus
import com.quandot.musicplayer.core.common.UpdateUiState
import com.quandot.musicplayer.core.common.UpdateViewModel
import com.quandot.musicplayer.core.designsystem.components.AsyncResourceImage
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverSlot
import com.quandot.musicplayer.core.designsystem.theme.parallaxUnderlay
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberParallaxSlideOverState
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.feature.settings.data.OpenSourceLicenses
import com.quandot.musicplayer.feature.settings.ui.components.ABOUT_CONTENT_MAX_WIDTH_DP
import com.quandot.musicplayer.feature.settings.ui.components.LicenseDetailScreen
import com.quandot.musicplayer.feature.settings.ui.components.OpenSourceLicensesScreen
import com.quandot.musicplayer.feature.settings.ui.components.SettingsBackTopBar

// ═══ Constants & Shapes ═══
internal const val MAINTAINER_GITHUB_URL = "https://github.com/daoquan1002"

internal const val PROJECT_GITHUB_URL = "https://github.com/daoquan1002/playdepth-music"

internal const val PROJECT_TELEGRAM_URL = "https://t.me/playdepth"

internal val ABOUT_CARD_SHAPE = RoundedCornerShape(28.dp)

internal val ABOUT_VERSION_PILL_SHAPE = RoundedCornerShape(50)

internal val ABOUT_ICON_BOX_SHAPE = RoundedCornerShape(12.dp)

internal val ABOUT_LICENSE_BADGE_SHAPE = RoundedCornerShape(8.dp)

// ═══ About Screen ═══
@Composable
fun AboutScreen(
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    updateViewModel: UpdateViewModel = viewModel(),
) {
    val updateUiState by updateViewModel.uiState.collectAsStateWithLifecycle()
    var showOpenSourceList by rememberSaveable { mutableStateOf(value = false) }
    var selectedLicenseId by rememberSaveable { mutableStateOf<String?>(null) }

    val layout = rememberAdaptiveLayoutInfo()
    val safeInsets = systemSafeInsets()
    val currentYear = remember { Calendar.getInstance()[Calendar.YEAR] }
    val credits = OpenSourceLicenses.credits
    val selectedLicense = remember(selectedLicenseId) {
        when (selectedLicenseId) {
            null -> null
            OpenSourceLicenses.playDepthAppLicense.id -> OpenSourceLicenses.playDepthAppLicense
            else -> credits.find { it.id == selectedLicenseId }
        }
    }
    val openSourceSlideState = rememberParallaxSlideOverState(initialOpen = showOpenSourceList)
    val licenseSlideState = rememberParallaxSlideOverState(initialOpen = selectedLicense != null)

    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.25f)
    val uriHandler = LocalUriHandler.current
    val openExternalUrl: (String) -> Unit = { url -> runCatching { uriHandler.openUri(url) } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .background(colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .parallaxUnderlay {
                    maxOf(
                        openSourceSlideState.underlayProgress,
                        if (!showOpenSourceList) licenseSlideState.underlayProgress else 0f,
                    )
                },
        ) {
            SettingsBackTopBar(
                safeInsets = safeInsets,
                onBackClick = onBackClick,
            )

            val layoutDir = LocalLayoutDirection.current
            val horizontalSafePad = safeInsets.only(WindowInsetsSides.Horizontal).asPaddingValues()
            val safeStart = horizontalSafePad.calculateStartPadding(layoutDir) + layout.horizontalPadding
            val safeEnd = horizontalSafePad.calculateEndPadding(layoutDir) + layout.horizontalPadding

            if (layout.useDetailSplitPane) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom)),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.42f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(start = safeStart, top = 8.dp, bottom = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        AboutIdentityHero(logoSize = if (layout.isShortLandscape) 72.dp else 88.dp)
                        Spacer(modifier = Modifier.height(if (layout.isShortLandscape) 18.dp else 28.dp))
                        AboutBrandFooter(currentYear = currentYear)
                    }

                    Column(
                        modifier = Modifier
                            .weight(0.58f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(end = safeEnd, top = 8.dp, bottom = 28.dp),
                    ) {
                        AboutCardsStack(
                            creditsCount = credits.size,
                            updateUiState = updateUiState,
                            dividerColor = dividerColor,
                            onOpenMaintainer = { openExternalUrl(MAINTAINER_GITHUB_URL) },
                            onOpenGithub = { openExternalUrl(PROJECT_GITHUB_URL) },
                            onOpenTelegram = { openExternalUrl(PROJECT_TELEGRAM_URL) },
                            onCheckUpdate = { updateViewModel.checkManuallyFromAbout() },
                            onOpenLicenses = { showOpenSourceList = true },
                            onOpenAppLicense = { selectedLicenseId = OpenSourceLicenses.playDepthAppLicense.id },
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom))
                        .verticalScroll(rememberScrollState())
                        .padding(start = safeStart, end = safeEnd, top = 12.dp, bottom = 28.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = ABOUT_CONTENT_MAX_WIDTH_DP.dp)
                            .fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Spacer(modifier = Modifier.height(12.dp))
                        AboutIdentityHero(logoSize = 88.dp)
                        Spacer(modifier = Modifier.height(28.dp))
                        AboutCardsStack(
                            creditsCount = credits.size,
                            updateUiState = updateUiState,
                            dividerColor = dividerColor,
                            onOpenMaintainer = { openExternalUrl(MAINTAINER_GITHUB_URL) },
                            onOpenGithub = { openExternalUrl(PROJECT_GITHUB_URL) },
                            onOpenTelegram = { openExternalUrl(PROJECT_TELEGRAM_URL) },
                            onCheckUpdate = { updateViewModel.checkManuallyFromAbout() },
                            onOpenLicenses = { showOpenSourceList = true },
                            onOpenAppLicense = { selectedLicenseId = OpenSourceLicenses.playDepthAppLicense.id },
                        )
                        Spacer(modifier = Modifier.height(28.dp))
                        AboutBrandFooter(currentYear = currentYear)
                    }
                }
            }
        }

        ParallaxSlideOverSlot(
            target = if (showOpenSourceList) Unit else null,
            state = openSourceSlideState,
            onBack = { showOpenSourceList = false },
            backEnabled = selectedLicense == null,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .parallaxUnderlay { licenseSlideState.underlayProgress },
            ) {
                OpenSourceLicensesScreen(
                    credits = credits,
                    onBackClick = { showOpenSourceList = false },
                    onSelectCredit = { credit -> selectedLicenseId = credit.id },
                )
            }
        }

        ParallaxSlideOverSlot(
            target = selectedLicense,
            state = licenseSlideState,
            onBack = { selectedLicenseId = null },
        ) { credit ->
            key(credit.id) {
                LicenseDetailScreen(
                    credit = credit,
                    onBackClick = { selectedLicenseId = null },
                )
            }
        }
    }
}

// ═══ Shared Card & Row Components ═══
@Composable
internal fun AboutIdentityHero(logoSize: Dp) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    AsyncResourceImage(
        resId = R.drawable.ic_splash_logo,
        contentDescription = stringResource(R.string.app_name),
        contentScale = ContentScale.Fit,
        maxSizeDp = logoSize,
        modifier = Modifier.size(logoSize),
    )

    Spacer(modifier = Modifier.height(14.dp))

    Text(
        text = stringResource(R.string.app_name),
        style = typography.headlineMedium,
        fontWeight = FontWeight.Bold,
        color = colorScheme.onSurface,
        textAlign = TextAlign.Center,
    )

    Spacer(modifier = Modifier.height(8.dp))

    Text(
        text = stringResource(
            R.string.settings_version_text,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
        ),
        style = typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = colorScheme.onSecondaryContainer,
        modifier = Modifier
            .background(colorScheme.secondaryContainer, ABOUT_VERSION_PILL_SHAPE)
            .padding(horizontal = 14.dp, vertical = 5.dp),
    )

    Spacer(modifier = Modifier.height(12.dp))

    Text(
        text = stringResource(R.string.about_app_tagline),
        style = typography.bodyMedium,
        color = colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        lineHeight = 22.sp,
        modifier = Modifier.padding(horizontal = 12.dp),
    )
}

@Composable
internal fun AboutCardsStack(
    creditsCount: Int,
    updateUiState: UpdateUiState,
    dividerColor: Color,
    onOpenMaintainer: () -> Unit,
    onOpenGithub: () -> Unit,
    onOpenTelegram: () -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenAppLicense: () -> Unit,
) {
    AboutSectionCard(title = stringResource(R.string.about_maintainer_title)) {
        AboutMaintainerRow(
            name = stringResource(R.string.about_maintainer_name),
            handle = stringResource(R.string.about_maintainer_handle),
            onClick = onOpenMaintainer,
        )
    }

    Spacer(modifier = Modifier.height(14.dp))

    AboutSectionCard(title = stringResource(R.string.about_links_section_title)) {
        AboutLinkRow(
            painter = painterResource(R.drawable.ic_github),
            title = stringResource(R.string.about_link_github_title),
            subtitle = stringResource(R.string.about_link_github_subtitle),
            onClick = onOpenGithub,
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(horizontal = 18.dp),
        )

        AboutLinkRow(
            painter = painterResource(R.drawable.ic_telegram),
            title = stringResource(R.string.about_link_telegram_title),
            subtitle = stringResource(R.string.about_link_telegram_subtitle),
            onClick = onOpenTelegram,
        )
    }

    Spacer(modifier = Modifier.height(14.dp))

    AboutSectionCard(title = stringResource(R.string.about_driver_section_title)) {
        AboutDriverInfoRow(icon = Icons.Outlined.Usb)
    }

    Spacer(modifier = Modifier.height(14.dp))

    AboutSectionCard(title = stringResource(R.string.about_update_section_title)) {
        AboutUpdateCheckRow(
            isChecking = updateUiState.isCheckingManual,
            status = updateUiState.manualStatus,
            onClick = onCheckUpdate,
        )
    }

    Spacer(modifier = Modifier.height(14.dp))

    AboutSectionCard(title = stringResource(R.string.about_licenses_section_title)) {
        AboutActionRow(
            icon = Icons.Outlined.Code,
            title = stringResource(R.string.about_open_source_title),
            subtitle = pluralStringResource(
                R.plurals.about_open_source_subtitle,
                creditsCount,
                creditsCount,
            ),
            onClick = onOpenLicenses,
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(horizontal = 18.dp),
        )

        AboutActionRow(
            icon = Icons.Outlined.VerifiedUser,
            title = stringResource(R.string.about_app_license_title),
            subtitle = stringResource(R.string.about_app_license_value),
            trailingBadge = stringResource(R.string.about_app_license_value),
            onClick = onOpenAppLicense,
        )
    }
}

@Composable
internal fun AboutBrandFooter(currentYear: Int) {
    val colorScheme = MaterialTheme.colorScheme
    Image(
        painter = painterResource(R.drawable.ic_quan_works_logo),
        contentDescription = stringResource(R.string.about_brand_logo_cd),
        colorFilter = ColorFilter.tint(colorScheme.onSurfaceVariant),
        contentScale = ContentScale.Fit,
        modifier = Modifier.height(20.dp),
    )

    Spacer(modifier = Modifier.height(8.dp))

    Text(
        text = stringResource(R.string.about_copyright_format, currentYear),
        style = MaterialTheme.typography.bodySmall,
        color = colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
internal fun AboutSectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ABOUT_CARD_SHAPE)
            .background(colorScheme.surfaceContainer, ABOUT_CARD_SHAPE)
            .border(
                width = 1.dp,
                color = colorScheme.outlineVariant.copy(alpha = 0.28f),
                shape = ABOUT_CARD_SHAPE,
            ),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.primary,
            modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 2.dp),
        )
        content()
    }
}

@Composable
internal fun AboutMaintainerRow(
    name: String,
    handle: String,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AsyncResourceImage(
            resId = R.drawable.avatar_maintainer_quandot,
            contentDescription = name,
            contentScale = ContentScale.Crop,
            maxSizeDp = 48.dp,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .border(
                    width = 1.dp,
                    color = colorScheme.outlineVariant.copy(alpha = 0.4f),
                    shape = CircleShape,
                ),
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = name,
                style = typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Text(
                text = handle,
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }

        Icon(
            painter = painterResource(R.drawable.ic_github),
            contentDescription = stringResource(R.string.about_link_github_title),
            tint = colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
internal fun AboutLinkRow(
    painter: Painter,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(colorScheme.secondaryContainer, ABOUT_ICON_BOX_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painter,
                contentDescription = null,
                tint = colorScheme.onSecondaryContainer,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Icon(
            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun AboutDriverInfoRow(
    icon: ImageVector,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(colorScheme.secondaryContainer, ABOUT_ICON_BOX_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colorScheme.onSecondaryContainer,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = UsbDacManager.DRIVER_NAME,
                style = typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Text(
                text = UsbDacManager.DRIVER_VERSION,
                style = typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun AboutActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    trailingBadge: String? = null,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(colorScheme.secondaryContainer, ABOUT_ICON_BOX_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colorScheme.onSecondaryContainer,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            if (trailingBadge == null) {
                Text(
                    text = subtitle,
                    style = typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }

        trailingBadge?.let { badge ->
            Text(
                text = badge,
                style = typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onPrimaryContainer,
                modifier = Modifier
                    .background(colorScheme.primaryContainer, ABOUT_LICENSE_BADGE_SHAPE)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
internal fun AboutUpdateCheckRow(
    isChecking: Boolean,
    status: ManualUpdateStatus?,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val statusText = when {
        isChecking -> stringResource(R.string.about_check_update_checking)
        status is ManualUpdateStatus.UpToDate -> stringResource(R.string.about_check_update_up_to_date)
        status is ManualUpdateStatus.Error -> stringResource(R.string.about_check_update_error)
        status is ManualUpdateStatus.Available -> stringResource(
            R.string.about_check_update_available,
            status.versionName,
        )
        else -> null
    }
    val statusColor = when {
        isChecking -> colorScheme.onSurfaceVariant
        status is ManualUpdateStatus.Error -> colorScheme.error
        (status is ManualUpdateStatus.UpToDate) || (status is ManualUpdateStatus.Available) -> colorScheme.primary
        else -> colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isChecking, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(colorScheme.secondaryContainer, ABOUT_ICON_BOX_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.SystemUpdate,
                contentDescription = null,
                tint = colorScheme.onSecondaryContainer,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.about_check_update_title),
                style = typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.about_check_update_current_version, BuildConfig.VERSION_NAME),
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
            statusText?.let { text ->
                Text(
                    text = text,
                    style = typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = statusColor,
                )
            }
        }

        if (isChecking) {
            ExpressiveLoadingIndicator(modifier = Modifier.size(22.dp))
        } else {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
