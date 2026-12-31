/** WelcomeScreen — Material 3 onboarding screen for choosing a library scan mode before entering MainActivity. */
package com.quandot.musicplayer.feature.onboarding.ui

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.common.LibraryScanMode
import com.quandot.musicplayer.core.common.PermissionHelper
import com.quandot.musicplayer.core.common.WelcomePermissionState
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.feature.onboarding.ui.components.AnimatedColorText
import com.quandot.musicplayer.feature.onboarding.ui.components.AnimatedTintIcon
import com.quandot.musicplayer.feature.onboarding.ui.components.COLOR_ANIM_DURATION_MS
import com.quandot.musicplayer.feature.onboarding.ui.components.GrantedStatusPill
import com.quandot.musicplayer.feature.onboarding.ui.components.ScanModeSelectionCard
import com.quandot.musicplayer.feature.onboarding.ui.components.SelectedSafFolderItemRow
import com.quandot.musicplayer.feature.onboarding.ui.components.SettingsRedirectReason
import com.quandot.musicplayer.feature.onboarding.ui.components.WELCOME_SIZE_SPRING

import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets

// ═══ Constants ═══
private const val CONTENT_MAX_WIDTH_DP = 560
private const val CTA_ARROW_FADE_OUT_MS = 130
private val CTA_ARROW_ENTER: EnterTransition =
    fadeIn(tween(durationMillis = COLOR_ANIM_DURATION_MS, easing = M3Motion.StandardDecelerate)) +
        expandHorizontally(animationSpec = WELCOME_SIZE_SPRING, expandFrom = Alignment.Start)
private val CTA_ARROW_EXIT: ExitTransition =
    fadeOut(tween(durationMillis = CTA_ARROW_FADE_OUT_MS, easing = M3Motion.StandardAccelerate)) +
        shrinkHorizontally(animationSpec = WELCOME_SIZE_SPRING, shrinkTowards = Alignment.Start)

// ═══ Welcome Screen ═══
@Composable
fun WelcomeScreen(
    permissionState: WelcomePermissionState,
    selectedScanMode: LibraryScanMode,
    pendingSettingsReason: SettingsRedirectReason?,
    onSelectScanMode: (LibraryScanMode) -> Unit,
    onPickSafFolder: () -> Unit,
    onRemoveSafFolder: (String) -> Unit,
    onRequestStoragePermission: () -> Unit,
    onStartApp: () -> Unit,
    onConfirmOpenSettings: () -> Unit,
    onDismissSettingsDialog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val layout = rememberAdaptiveLayoutInfo()
    val safeInsets = systemSafeInsets()
    val layoutDir = LocalLayoutDirection.current
    val horizontalSafePad = safeInsets.only(WindowInsetsSides.Horizontal).asPaddingValues()
    val safeStart = horizontalSafePad.calculateStartPadding(layoutDir) + layout.horizontalPadding
    val safeEnd = horizontalSafePad.calculateEndPadding(layoutDir) + layout.horizontalPadding

    val storageStatus = permissionState.storage
    val isAndroid13Plus = storageStatus.sdkInt >= Build.VERSION_CODES.TIRAMISU
    val safFolders = permissionState.safFolderUris

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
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

                Spacer(modifier = Modifier.height(if (layout.isShortLandscape) 20.dp else 28.dp))

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    ScanModeSelectionCard(
                        icon = Icons.Rounded.FolderOpen,
                        title = stringResource(R.string.welcome_scan_mode_folder_title),
                        description = stringResource(R.string.welcome_scan_mode_folder_desc),
                        isSelected = selectedScanMode == LibraryScanMode.FOLDER_SAF,
                        isReady = safFolders.isNotEmpty(),
                        onSelect = { onSelectScanMode(LibraryScanMode.FOLDER_SAF) },
                    ) {
                        if (safFolders.isNotEmpty()) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                safFolders.forEach { uriStr ->
                                    val folderLabel by produceState(
                                        initialValue = remember(uriStr, context) {
                                            PermissionHelper.resolveSafFolderFallbackName(context, uriStr)
                                        },
                                        uriStr,
                                        context,
                                    ) {
                                        value = PermissionHelper.resolveSafFolderDisplayNameAsync(context, uriStr)
                                    }
                                    SelectedSafFolderItemRow(
                                        displayName = folderLabel,
                                        removeContentDescription = stringResource(R.string.action_delete),
                                        onRemove = { onRemoveSafFolder(uriStr) },
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalButton(
                                onClick = onPickSafFolder,
                                shape = RoundedCornerShape(20.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CreateNewFolder,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (safFolders.isEmpty()) {
                                        stringResource(R.string.welcome_scan_mode_folder_pick)
                                    } else {
                                        stringResource(R.string.welcome_scan_mode_folder_add_more)
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    ScanModeSelectionCard(
                        icon = Icons.Rounded.AudioFile,
                        title = stringResource(R.string.welcome_scan_mode_default_title),
                        description = if (isAndroid13Plus) {
                            stringResource(R.string.welcome_scan_mode_default_desc)
                        } else {
                            stringResource(R.string.welcome_perm_storage_desc_legacy)
                        },
                        isSelected = selectedScanMode == LibraryScanMode.DEFAULT_MEDIASTORE,
                        isReady = storageStatus.musicAndAudioGranted,
                        onSelect = { onSelectScanMode(LibraryScanMode.DEFAULT_MEDIASTORE) },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (storageStatus.musicAndAudioGranted) {
                                GrantedStatusPill(label = stringResource(R.string.welcome_perm_granted))
                            } else {
                                FilledTonalButton(
                                    onClick = onRequestStoragePermission,
                                    shape = RoundedCornerShape(20.dp),
                                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.welcome_perm_grant),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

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

                    val statusHintText = when {
                        canStart -> stringResource(R.string.welcome_status_all_granted)
                        selectedScanMode == LibraryScanMode.FOLDER_SAF ->
                            stringResource(R.string.welcome_status_folder_required)
                        else -> stringResource(R.string.welcome_status_storage_required)
                    }

                    AnimatedColorText(
                        text = statusHintText,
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
                        AnimatedVisibility(
                            visible = canStart,
                            enter = if (animationsEnabled) CTA_ARROW_ENTER else EnterTransition.None,
                            exit = if (animationsEnabled) CTA_ARROW_EXIT else ExitTransition.None,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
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
    }

    if (pendingSettingsReason != null) {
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
                    text = stringResource(R.string.welcome_settings_dialog_storage_msg),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = onConfirmOpenSettings,
                    shape = APP_DIALOG_BUTTON_SHAPE,
                ) {
                    Text(stringResource(R.string.welcome_settings_dialog_open))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissSettingsDialog,
                    shape = APP_DIALOG_BUTTON_SHAPE,
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

// ═══ Sub-components & Helpers ═══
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
