/**
 * WelcomeScreen — Material 3 onboarding permission screen shown before entering MainActivity.
 *
 * @remarks
 * Separates the scrollable text-only hero + permission checklist from the bottom-pinned Start CTA
 * bar so compact portrait phones, short landscape screens, and tablets all keep the Start button
 * reachable inside edge-to-edge safe insets without double-padding or clipping. Storage access is
 * required to unlock Start; notification access is optional.
 *
 * @see WelcomeActivity
 * @see PermissionHelper
 */
package com.quandot.musicplayer.feature.onboarding.ui

// External SDK / Jetpack / third-party libraries
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.common.WelcomePermissionState

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.feature.onboarding.ui.components.AnimatedColorText
import com.quandot.musicplayer.feature.onboarding.ui.components.AnimatedTintIcon
import com.quandot.musicplayer.feature.onboarding.ui.components.COLOR_ANIM_DURATION_MS
import com.quandot.musicplayer.feature.onboarding.ui.components.PermissionActionCard
import com.quandot.musicplayer.feature.onboarding.ui.components.SettingsRedirectReason


// ═══ Constants ═══
private const val CONTENT_MAX_WIDTH_DP = 560

// ═══ Welcome Screen ═══
@Composable
fun WelcomeScreen(
    permissionState: WelcomePermissionState,
    pendingSettingsReason: SettingsRedirectReason?,
    onRequestStoragePermission: () -> Unit,
    onRequestEnhancedAccess: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onStartApp: () -> Unit,
    onConfirmOpenSettings: () -> Unit,
    onDismissSettingsDialog: () -> Unit,
    modifier: Modifier = Modifier
) {
    val layout = rememberAdaptiveLayoutInfo()
    val safeInsets = systemSafeInsets()
    val layoutDir = LocalLayoutDirection.current
    val horizontalSafePad = safeInsets.only(WindowInsetsSides.Horizontal).asPaddingValues()
    val safeStart = horizontalSafePad.calculateStartPadding(layoutDir) + layout.horizontalPadding
    val safeEnd = horizontalSafePad.calculateEndPadding(layoutDir) + layout.horizontalPadding

    val storageStatus = permissionState.storage
    val isAndroid13Plus = storageStatus.sdkInt >= Build.VERSION_CODES.TIRAMISU

    val storageActionLabel = if (storageStatus.isRequiredGranted) {
        stringResource(R.string.welcome_perm_granted)
    } else {
        stringResource(R.string.welcome_perm_grant)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        // Scrollable welcome hero & permission cards
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Top))
                .verticalScroll(rememberScrollState())
                .padding(
                    start = safeStart,
                    end = safeEnd,
                    top = if (layout.isShortLandscape) 20.dp else 44.dp,
                    bottom = 20.dp
                ),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = CONTENT_MAX_WIDTH_DP.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.Start
            ) {
                WelcomeHeroHeader(compact = layout.isShortLandscape)

                Spacer(modifier = Modifier.height(if (layout.isShortLandscape) 20.dp else 32.dp))

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    PermissionActionCard(
                        icon = Icons.Rounded.AudioFile,
                        title = stringResource(R.string.welcome_perm_storage_title),
                        description = if (isAndroid13Plus) {
                            stringResource(R.string.welcome_perm_storage_desc_audio)
                        } else {
                            stringResource(R.string.welcome_perm_storage_desc_legacy)
                        },
                        isGranted = storageStatus.isRequiredGranted,
                        actionLabel = storageActionLabel,
                        optionalBadge = null,
                        onClick = onRequestStoragePermission
                    )

                    if (storageStatus.supportsAllFilesAccess) {
                        PermissionActionCard(
                            icon = Icons.Rounded.FolderOpen,
                            title = stringResource(R.string.welcome_perm_enhanced_title),
                            description = stringResource(R.string.welcome_perm_enhanced_desc),
                            isGranted = storageStatus.allFilesAccessGranted,
                            actionLabel = if (storageStatus.allFilesAccessGranted) {
                                stringResource(R.string.welcome_perm_granted)
                            } else {
                                stringResource(R.string.welcome_perm_grant)
                            },
                            optionalBadge = stringResource(R.string.welcome_perm_optional_badge),
                            onClick = onRequestEnhancedAccess
                        )
                    }

                    PermissionActionCard(
                        icon = Icons.Rounded.NotificationsActive,
                        title = stringResource(R.string.welcome_perm_notification_title),
                        description = stringResource(R.string.welcome_perm_notification_desc),
                        isGranted = permissionState.notificationGranted,
                        actionLabel = if (permissionState.notificationGranted) {
                            stringResource(R.string.welcome_perm_granted)
                        } else {
                            stringResource(R.string.welcome_perm_grant)
                        },
                        optionalBadge = stringResource(R.string.welcome_perm_optional_badge),
                        onClick = onRequestNotificationPermission
                    )
                }
            }
        }

        // Bottom-pinned Start CTA area
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom))
                    .padding(
                        start = safeStart,
                        end = safeEnd,
                        top = 10.dp,
                        bottom = if (layout.isShortLandscape) 14.dp else 24.dp
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = CONTENT_MAX_WIDTH_DP.dp)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val canStart = permissionState.allRequiredGranted
                    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
                    val statusHintColorState = animateColorAsState(
                        targetValue = if (canStart) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
                        label = "welcomeStatusHintColor"
                    )

                    AnimatedColorText(
                        text = if (canStart) {
                            stringResource(R.string.welcome_status_all_granted)
                        } else {
                            stringResource(R.string.welcome_status_storage_required)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (canStart) FontWeight.SemiBold else FontWeight.Medium,
                        colorProvider = { statusHintColorState.value },
                        textAlign = TextAlign.Center
                    )

                    val startBgColorState = animateColorAsState(
                        targetValue = if (canStart) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
                        label = "welcomeStartBgColor"
                    )
                    val startTextColorState = animateColorAsState(
                        targetValue = if (canStart) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                        },
                        animationSpec = M3Motion.effectTween(COLOR_ANIM_DURATION_MS, enabled = animationsEnabled),
                        label = "welcomeStartTextColor"
                    )

                    // Draw animated background in drawBehind to avoid recomposing the whole CTA subtree
                    val ctaShape = remember { RoundedCornerShape(28.dp) }
                    Button(
                        onClick = onStartApp,
                        enabled = canStart,
                        shape = ctaShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.Transparent,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = Color.Transparent,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                        ),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clip(ctaShape)
                            .drawBehind {
                                drawRect(color = startBgColorState.value)
                            }
                    ) {
                        AnimatedColorText(
                            text = stringResource(R.string.welcome_action_start),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            colorProvider = { startTextColorState.value }
                        )
                        if (canStart) {
                            Spacer(modifier = Modifier.width(8.dp))
                            AnimatedTintIcon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                tintProvider = { startTextColorState.value },
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (pendingSettingsReason != null) {
        val messageRes = when (pendingSettingsReason) {
            SettingsRedirectReason.STORAGE -> R.string.welcome_settings_dialog_storage_msg
            SettingsRedirectReason.NOTIFICATION -> R.string.welcome_settings_dialog_notification_msg
        }
        AlertDialog(
            onDismissRequest = onDismissSettingsDialog,
            modifier = Modifier.appDialogWidth(),
            properties = APP_DIALOG_PROPERTIES,
            title = {
                Text(
                    text = stringResource(R.string.welcome_settings_dialog_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = stringResource(messageRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(onClick = onConfirmOpenSettings) {
                    Text(stringResource(R.string.welcome_settings_dialog_open))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissSettingsDialog) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

// ═══ Sub-components ═══
@Composable
private fun WelcomeHeroHeader(compact: Boolean) {
    Column(
        horizontalAlignment = Alignment.Start,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = stringResource(R.string.welcome_title),
            style = if (compact) {
                MaterialTheme.typography.headlineMedium
            } else {
                MaterialTheme.typography.headlineLarge
            },
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Start
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.welcome_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Start,
            lineHeight = 24.sp
        )
    }
}
