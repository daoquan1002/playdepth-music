/**
 * AboutScreen — Application identity, open-source credits directory, and full license viewer.
 *
 * @remarks
 * Layered over [SettingsScreen] via [ParallaxSlideOverSlot] so hardware Back pops cleanly through
 * `LicenseDetailScreen -> OpenSourceLicensesScreen -> AboutScreen -> SettingsScreen`.
 * Raster PNG drawables (`ic_splash_logo`, `avatar_maintainer_quandot`) are decoded off the Main
 * thread via Coil `AsyncImage` on [AppDispatchers.backgroundWorker], and cards avoid nested
 * `Surface` stencil wrappers.
 *
 * @see SettingsScreen
 * @see OpenSourceLicenses
 */
package com.quandot.musicplayer.feature.settings.ui

// External SDK / Jetpack / third-party libraries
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.util.Calendar

// Internal modules
import com.quandot.musicplayer.BuildConfig
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.UsbDacManager
import com.quandot.musicplayer.feature.settings.data.OpenSourceLicenses


import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverSlot
import com.quandot.musicplayer.core.designsystem.theme.parallaxUnderlay
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberParallaxSlideOverState
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.feature.settings.ui.components.ABOUT_CONTENT_MAX_WIDTH_DP
import com.quandot.musicplayer.feature.settings.ui.components.LicenseDetailScreen
import com.quandot.musicplayer.feature.settings.ui.components.OpenSourceLicensesScreen
import com.quandot.musicplayer.core.common.ManualUpdateStatus
import com.quandot.musicplayer.core.common.UpdateUiState
import com.quandot.musicplayer.core.common.UpdateViewModel

// ═══ Constants & Shapes ═══
private const val MAINTAINER_GITHUB_URL = "https://github.com/daoquan1002"
private const val PROJECT_GITHUB_URL = "https://github.com/daoquan1002/playdepth-music"
private const val PROJECT_TELEGRAM_URL = "https://t.me/playdepth"

private val ABOUT_CARD_SHAPE = RoundedCornerShape(28.dp)
private val ABOUT_VERSION_PILL_SHAPE = RoundedCornerShape(50)
private val ABOUT_ICON_BOX_SHAPE = RoundedCornerShape(12.dp)
private val ABOUT_LICENSE_BADGE_SHAPE = RoundedCornerShape(8.dp)

// ═══ About Screen ═══
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    updateViewModel: UpdateViewModel = viewModel(),
) {
    val context = LocalContext.current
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

    val splashLogoRequest = remember(context) {
        ImageRequest.Builder(context)
            .data(R.drawable.ic_splash_logo)
            .dispatcher(AppDispatchers.backgroundWorker)
            .crossfade(false)
            .build()
    }
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.25f)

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
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_about_title),
                        fontWeight = FontWeight.Bold,
                        style = typography.titleLarge,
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

            val layoutDir = LocalLayoutDirection.current
            val horizontalSafePad = safeInsets.only(WindowInsetsSides.Horizontal).asPaddingValues()
            val safeStart = horizontalSafePad.calculateStartPadding(layoutDir) + layout.horizontalPadding
            val safeEnd = horizontalSafePad.calculateEndPadding(layoutDir) + layout.horizontalPadding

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

                    AsyncImage(
                        model = splashLogoRequest,
                        contentDescription = stringResource(R.string.app_name),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(88.dp),
                    )

                    Spacer(modifier = Modifier.height(16.dp))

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

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = stringResource(R.string.about_app_tagline),
                        style = typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        lineHeight = 22.sp,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )

                    Spacer(modifier = Modifier.height(28.dp))

                    val uriHandler = LocalUriHandler.current
                    val openExternalUrl: (String) -> Unit = { url ->
                        runCatching { uriHandler.openUri(url) }
                    }

                    // Maintainer card
                    AboutSectionCard(title = stringResource(R.string.about_maintainer_title)) {
                        AboutMaintainerRow(
                            name = stringResource(R.string.about_maintainer_name),
                            handle = stringResource(R.string.about_maintainer_handle),
                        ) { openExternalUrl(MAINTAINER_GITHUB_URL) }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Project links card
                    AboutSectionCard(title = stringResource(R.string.about_links_section_title)) {
                        AboutLinkRow(
                            painter = painterResource(R.drawable.ic_github),
                            title = stringResource(R.string.about_link_github_title),
                            subtitle = stringResource(R.string.about_link_github_subtitle),
                            onClick = { openExternalUrl(PROJECT_GITHUB_URL) },
                        )

                        HorizontalDivider(
                            color = dividerColor,
                            modifier = Modifier.padding(horizontal = 18.dp),
                        )

                        AboutLinkRow(
                            painter = painterResource(R.drawable.ic_telegram),
                            title = stringResource(R.string.about_link_telegram_title),
                            subtitle = stringResource(R.string.about_link_telegram_subtitle),
                            onClick = { openExternalUrl(PROJECT_TELEGRAM_URL) },
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Driver card
                    AboutSectionCard(title = stringResource(R.string.about_driver_section_title)) {
                        AboutDriverInfoRow(icon = Icons.Outlined.Usb)
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Updates card
                    AboutSectionCard(title = stringResource(R.string.about_update_section_title)) {
                        AboutUpdateCheckRow(
                            isChecking = updateUiState.isCheckingManual,
                            status = updateUiState.manualStatus,
                            onClick = { updateViewModel.checkManuallyFromAbout() },
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Licenses card
                    AboutSectionCard(title = stringResource(R.string.about_licenses_section_title)) {
                        AboutActionRow(
                            icon = Icons.Outlined.Code,
                            title = stringResource(R.string.about_open_source_title),
                            subtitle = pluralStringResource(
                                R.plurals.about_open_source_subtitle,
                                credits.size,
                                credits.size,
                            ),
                            onClick = { showOpenSourceList = true },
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
                            onClick = { selectedLicenseId = OpenSourceLicenses.playDepthAppLicense.id },
                        )
                    }

                    Spacer(modifier = Modifier.height(28.dp))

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
                        style = typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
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
            LicenseDetailScreen(
                credit = credit,
                onBackClick = { selectedLicenseId = null },
            )
        }
    }
}

// ═══ Shared Card & Row Components ═══
@Composable
private fun AboutSectionCard(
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
private fun AboutMaintainerRow(
    name: String,
    handle: String,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val avatarRequest = remember(context) {
        ImageRequest.Builder(context)
            .data(R.drawable.avatar_maintainer_quandot)
            .dispatcher(AppDispatchers.backgroundWorker)
            .crossfade(false)
            .build()
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AsyncImage(
            model = avatarRequest,
            contentDescription = name,
            contentScale = ContentScale.Crop,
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
private fun AboutLinkRow(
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
private fun AboutDriverInfoRow(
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
private fun AboutActionRow(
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
private fun AboutUpdateCheckRow(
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
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
            )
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
