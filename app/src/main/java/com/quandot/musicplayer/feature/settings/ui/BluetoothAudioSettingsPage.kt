/** BluetoothAudioSettingsPage — Adaptive 3-card Bluetooth A2DP settings screen. */
package com.quandot.musicplayer.feature.settings.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.bluetooth.PlayDepthBluetoothCodecManager
import com.quandot.musicplayer.core.bluetooth.permission.BluetoothPermissionHelper
import com.quandot.musicplayer.core.common.PermissionHelper
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSubPageScaffold
import com.quandot.musicplayer.feature.settings.ui.components.rememberIsTabletSettingsViewport

import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo

// ═══ Screen Composable ═══
@Composable
internal fun BluetoothAudioSettingsPage(
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val lifecycleOwner = LocalLifecycleOwner.current
    val layout = rememberAdaptiveLayoutInfo()
    val isTabletViewport = rememberIsTabletSettingsViewport()
    val listState = rememberLazyListState()
    var askedPermissionOnce by rememberSaveable { mutableStateOf(false) }
    var promptedBefore by remember { mutableStateOf(askedPermissionOnce) }
    val initialSyncCompleted = remember { AtomicBoolean(false) }

    LaunchedEffect(appContext) {
        val persistedPrompted = withContext(Dispatchers.IO) {
            PlayDepthBluetoothCodecManager.init(appContext)
            PermissionHelper.hasPromptedNearbyDevicesPermission(appContext)
        }
        if (persistedPrompted && !promptedBefore) {
            promptedBefore = true
        }
        PlayDepthBluetoothCodecManager.refreshPermissionStateIfInitialized(appContext)
        initialSyncCompleted.set(true)
    }

    val uiState by PlayDepthBluetoothCodecManager.uiState.collectAsStateWithLifecycle()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        askedPermissionOnce = true
        promptedBefore = true
        PlayDepthBluetoothCodecManager.refreshPermissionState(appContext)
    }

    DisposableEffect(lifecycleOwner, appContext) {
        val observer = LifecycleEventObserver { _, event ->
            if ((event == Lifecycle.Event.ON_RESUME) && initialSyncCompleted.get()) {
                PlayDepthBluetoothCodecManager.refreshPermissionStateIfInitialized(appContext)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val activity = remember(context) { context.findActivity() }
    val requiredPerms = remember { BluetoothPermissionHelper.requiredRuntimePermissions() }
    val gatedConnectPerm = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Manifest.permission.BLUETOOTH_CONNECT
        } else {
            Manifest.permission.BLUETOOTH
        }
    }
    val permanentlyDenied = !uiState.permissionState.isReady &&
        (askedPermissionOnce || promptedBefore) &&
        (activity != null) &&
        !ActivityCompat.shouldShowRequestPermissionRationale(activity, gatedConnectPerm)

    val onPermissionAction: () -> Unit = {
        if (permanentlyDenied) {
            runCatching {
                context.startActivity(BluetoothPermissionHelper.buildAppDetailsSettingsIntent(context))
            }
        } else {
            askedPermissionOnce = true
            promptedBefore = true
            PermissionHelper.markNearbyDevicesPermissionPrompted(appContext)
            permissionLauncher.launch(requiredPerms)
        }
    }

    val connectedDevice = uiState.snapshot.device

    SettingsSubPageScaffold(
        title = stringResource(R.string.dsp_device_bluetooth),
        safeInsets = safeInsets,
        safeStart = safeStart,
        safeEnd = safeEnd,
        onBackClick = onBackClick,
    ) { contentModifier, contentPadding ->
        Box(modifier = contentModifier) {
            val useTwoPane = isTabletViewport && (layout.screenWidthDp >= 600)
            if (useTwoPane) {
                val layoutDir = LocalLayoutDirection.current
                val startPad = contentPadding.calculateStartPadding(layoutDir)
                val endPad = contentPadding.calculateEndPadding(layoutDir)
                val topPad = contentPadding.calculateTopPadding()
                val bottomPad = contentPadding.calculateBottomPadding()
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentPadding = PaddingValues(start = startPad, top = topPad, bottom = bottomPad),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (connectedDevice != null) {
                            item(key = "bt_connected_device_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
                                BluetoothConnectedDeviceCard(
                                    device = connectedDevice,
                                    currentConfig = uiState.snapshot.currentConfig,
                                )
                            }
                        }
                        item(key = "bt_codec_settings_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
                            BluetoothCodecSettingsCard(
                                uiState = uiState,
                                permanentlyDenied = permanentlyDenied,
                                onPermissionAction = onPermissionAction,
                                onRequestSwitch = PlayDepthBluetoothCodecManager::requestManualSwitch,
                                onUpdateSettings = PlayDepthBluetoothCodecManager::updateSettings,
                            )
                        }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentPadding = PaddingValues(end = endPad, top = topPad, bottom = bottomPad),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        item(key = "bt_auto_match_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
                            BluetoothAutoMatchCard(
                                uiState = uiState,
                                onUpdateSettings = PlayDepthBluetoothCodecManager::updateSettings,
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = contentPadding,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (connectedDevice != null) {
                        item(key = "bt_connected_device_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
                            BluetoothConnectedDeviceCard(
                                device = connectedDevice,
                                currentConfig = uiState.snapshot.currentConfig,
                            )
                        }
                    }
                    item(key = "bt_codec_settings_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
                        BluetoothCodecSettingsCard(
                            uiState = uiState,
                            permanentlyDenied = permanentlyDenied,
                            onPermissionAction = onPermissionAction,
                            onRequestSwitch = PlayDepthBluetoothCodecManager::requestManualSwitch,
                            onUpdateSettings = PlayDepthBluetoothCodecManager::updateSettings,
                        )
                    }
                    item(key = "bt_auto_match_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
                        BluetoothAutoMatchCard(
                            uiState = uiState,
                            onUpdateSettings = PlayDepthBluetoothCodecManager::updateSettings,
                        )
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
