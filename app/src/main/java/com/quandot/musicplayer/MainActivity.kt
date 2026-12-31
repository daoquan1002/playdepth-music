/** MainActivity — Edge-to-edge Compose activity host, system bar controller, and hardware key router. */
package com.quandot.musicplayer

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.RuntimeShader
import android.graphics.Typeface
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.IntentCompat
import androidx.core.text.layoutDirection
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.PlaybackNotificationChannelSync
import com.quandot.musicplayer.core.audio.PlaybackServiceGateway
import com.quandot.musicplayer.core.audio.UsbDacManager
import com.quandot.musicplayer.core.bluetooth.PlayDepthBluetoothCodecManager
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.LocaleUtils
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PermissionHelper
import com.quandot.musicplayer.core.common.UpdateViewModel
import com.quandot.musicplayer.core.designsystem.components.FEATHER_CROSSFADE_AGSL_SHADER
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtCacheVersion
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtManager
import com.quandot.musicplayer.core.designsystem.components.UpdateAvailableDialog
import com.quandot.musicplayer.feature.nowplaying.ui.components.FLUID_AGSL_SHADER
import com.quandot.musicplayer.navigation.MainScreen

import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.MusicPlayerTheme

// ═══ Constants ═══
private const val LUMINANCE_THRESHOLD = 0.5f
private const val UI_HIDDEN_TRIM_DEBOUNCE_MS = 5_000L
private const val PROCESS_WARMUP_DELAY_MS = 400L
private const val STARTUP_UPDATE_CHECK_DELAY_MS = 1_500L
private const val PENDING_AUDIO_CLIP_LABEL = "audio"

private val hasWarmedProcessCaches = AtomicBoolean(false)
private val activeMainHostCount = AtomicInteger(0)

// ═══ Policy Contracts ═══
internal enum class DirectUsbVolumeAction {
    PASSTHROUGH,
    STEP_UP,
    STEP_DOWN,
    TOGGLE_MUTE,
    CONSUME_ONLY,
}

internal data class SystemBarUpdateDecision(
    val updateWindowFlags: Boolean,
    val updateBehavior: Boolean,
    val updatePolarity: Boolean,
    val updateVisibility: Boolean,
) {
    val hasWork: Boolean
        get() = updateWindowFlags || updateBehavior || updatePolarity || updateVisibility
}

private class SystemBarAppliedState {
    var initialized: Boolean = false
    var isStatusDark: Boolean = false
    var isNavDark: Boolean = false
    var hideSystemBars: Boolean = false
    var orientation: Int = Configuration.ORIENTATION_UNDEFINED
    var wasFocused: Boolean = false
}

// ═══ Activity Host ═══
class MainActivity : ComponentActivity() {
    private var isHostInitialized = false
    private var isRegisteredActiveHost = false
    private var uiHiddenTrimJob: Job? = null

    private val isUiForegroundState = mutableStateOf(value = true)
    private val isFullyDrawnState = mutableStateOf(value = false)

    private val musicViewModel: MusicViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[MusicViewModel::class.java]
    }

    @SuppressLint("InlinedApi")
    private val postWelcomePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val notifGranted = results[Manifest.permission.POST_NOTIFICATIONS]
        val btConnectGranted = results[Manifest.permission.BLUETOOTH_CONNECT]
        val btScanGranted = results[Manifest.permission.BLUETOOTH_SCAN]
        PDLog.i(
            PDLog.UI,
            "POST_WELCOME_PERM_RESULT",
            "notif=$notifGranted btConnect=$btConnectGranted btScan=$btScanGranted",
        )
        if ((btConnectGranted == true) || (btScanGranted == true)) {
            PlayDepthBluetoothCodecManager.refreshPermissionStateIfInitialized(this)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleUtils.getLocalizedContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        super.onCreate(savedInstanceState)
        configureWindow()

        val incoming = intent
        if (shouldFinishDuplicateLauncherTask(
                isTaskRoot = isTaskRoot,
                action = incoming?.action,
                hasLauncherCategory = incoming?.hasCategory(Intent.CATEGORY_LAUNCHER) == true,
            )
        ) {
            finish()
            return
        }

        PDLog.i(PDLog.UI, "MAIN_CREATE", "action=${incoming?.action ?: "none"} hasData=${incoming?.data != null}")

        if (!PermissionHelper.canEnterMainActivity(this)) {
            redirectToOnboarding(incoming)
            return
        }

        val allowAutoScanOnLaunch = shouldRunAutoLibraryScanOnLaunch(
            isFreshLaunch = savedInstanceState == null,
            hasRunningService = PlaybackServiceGateway.isServiceRunning(),
            hasActiveActivity = activeMainHostCount.get() > 0,
        )
        isHostInitialized = true
        if (!isRegisteredActiveHost) {
            activeMainHostCount.incrementAndGet()
            isRegisteredActiveHost = true
        }
        installLegacyBackToBackgroundHandler()
        fullyDrawnReporter.addOnReportDrawnListener { isFullyDrawnState.value = true }
        UsbDacManager.init(this)
        musicViewModel.onPermissionGranted(allowAutoScan = allowAutoScanOnLaunch)

        if (savedInstanceState == null) {
            dispatchExternalIntentIfValid(incoming)
            handleUsbDeviceAttachedIntent(incoming)
            lifecycleScope.launch { maybePromptPostWelcomePermissions() }
        }
        scheduleOneTimeProcessWarmup()

        setContent {
            MainActivityRoot(
                musicViewModel = musicViewModel,
                isUiForegroundState = isUiForegroundState,
                isFullyDrawnState = isFullyDrawnState,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        if (!isHostInitialized) return
        uiHiddenTrimJob?.cancel()
        uiHiddenTrimJob = null
        isUiForegroundState.value = true
        musicViewModel.setUiVisible(visible = true)
        PlayDepthBluetoothCodecManager.refreshPermissionStateIfInitialized(this)
    }

    override fun onStop() {
        if (isHostInitialized) {
            isUiForegroundState.value = false
            if (!isChangingConfigurations) {
                musicViewModel.setUiVisible(visible = false)
                scheduleUiHiddenTrim()
            }
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!isHostInitialized) return
        UsbDacManager.onActivityResumed()
        lifecycleScope.launch(AppDispatchers.backgroundWorker) {
            PlaybackNotificationChannelSync.sync(this@MainActivity, forceChannelLookup = false)
        }
    }

    override fun onPause() {
        if (isHostInitialized) {
            UsbDacManager.onActivityPaused()
            UsbDacManager.notifyUiInteractionBurst()
        }
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (isHostInitialized && !hasFocus) {
            UsbDacManager.notifyUiInteractionBurst()
        }
    }

    override fun onDestroy() {
        if (isRegisteredActiveHost) {
            activeMainHostCount.decrementAndGet()
            isRegisteredActiveHost = false
        }
        uiHiddenTrimJob?.cancel()
        uiHiddenTrimJob = null
        super.onDestroy()
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val action = classifyDirectUsbVolumeKey(
            keyCode = event.keyCode,
            action = event.action,
            repeatCount = event.repeatCount,
        )
        if (action != DirectUsbVolumeAction.PASSTHROUGH && UsbDacManager.isDirectReady()) {
            when (action) {
                DirectUsbVolumeAction.STEP_UP -> UsbDacManager.stepVolume(+1, source = "in_app")
                DirectUsbVolumeAction.STEP_DOWN -> UsbDacManager.stepVolume(-1, source = "in_app")
                DirectUsbVolumeAction.TOGGLE_MUTE -> UsbDacManager.setMuted(!UsbDacManager.state.value.isMuted)
                DirectUsbVolumeAction.CONSUME_ONLY,
                DirectUsbVolumeAction.PASSTHROUGH,
                -> Unit
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!isHostInitialized) return
        dispatchExternalIntentIfValid(intent)
        handleUsbDeviceAttachedIntent(intent)
    }

    private fun configureWindow() {
        applyWindowEdgeToEdgeFlags(window)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        window.setBackgroundDrawable(null)
        volumeControlStream = AudioManager.STREAM_MUSIC
    }

    private fun installLegacyBackToBackgroundHandler() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(enabled = true) {
                override fun handleOnBackPressed() {
                    moveTaskToBack(true)
                }
            },
        )
    }

    private fun redirectToOnboarding(incoming: Intent?) {
        PDLog.i(PDLog.UI, "MAIN_REDIRECT_WELCOME", "reason=onboarding_or_perm_missing")
        val welcomeIntent = Intent(this, OnboardingActivity::class.java).apply {
            val uri = incoming?.data
            if (incoming?.action == Intent.ACTION_VIEW && uri != null && isAllowedExternalAudioScheme(uri.scheme)) {
                putExtra(OnboardingActivity.EXTRA_PENDING_AUDIO_URI, uri.toString())
                putExtra(OnboardingActivity.EXTRA_PENDING_AUDIO_TYPE, incoming.type)
                if (uri.scheme.equals(ContentResolver.SCHEME_CONTENT, ignoreCase = true)) {
                    clipData = incoming.clipData ?: ClipData.newRawUri(PENDING_AUDIO_CLIP_LABEL, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
        }
        startActivity(welcomeIntent)
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun dispatchExternalIntentIfValid(incoming: Intent?) {
        if (incoming == null) return
        val isOpenPlayer = PlaybackServiceGateway.isOpenNowPlayingIntent(incoming)
        val isValidAudioView = incoming.action == Intent.ACTION_VIEW && isAllowedExternalAudioScheme(incoming.data?.scheme)
        if (!isOpenPlayer && !isValidAudioView) return
        musicViewModel.handleExternalAudioIntent(incoming)
    }

    private fun handleUsbDeviceAttachedIntent(incoming: Intent?) {
        if (!isUsbDeviceAttachedAction(incoming?.action)) return
        val device = incoming?.let {
            IntentCompat.getParcelableExtra(it, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        }
        UsbDacManager.onUsbDeviceAttachedIntent(device)
    }

    @SuppressLint("InlinedApi")
    private fun maybePromptPostWelcomePermissions() {
        val permissions = PermissionHelper.resolvePostWelcomeRuntimePermissions(
            sdkInt = Build.VERSION.SDK_INT,
            notificationsGranted = PermissionHelper.hasNotificationPermission(this),
            notificationsPrompted = PermissionHelper.hasPromptedNotificationPermission(this),
            nearbyDevicesGranted = PermissionHelper.hasNearbyDevicesPermission(this),
            nearbyDevicesPrompted = PermissionHelper.hasPromptedNearbyDevicesPermission(this),
        )
        if (permissions.isEmpty()) return
        if (Manifest.permission.POST_NOTIFICATIONS in permissions) {
            PermissionHelper.markNotificationPermissionPrompted(this)
        }
        if ((Manifest.permission.BLUETOOTH_CONNECT in permissions) ||
            (Manifest.permission.BLUETOOTH_SCAN in permissions)
        ) {
            PermissionHelper.markNearbyDevicesPermissionPrompted(this)
        }
        postWelcomePermissionsLauncher.launch(permissions)
    }

    private fun scheduleUiHiddenTrim() {
        uiHiddenTrimJob?.cancel()
        val appContext = applicationContext
        uiHiddenTrimJob = lifecycleScope.launch {
            delay(UI_HIDDEN_TRIM_DEBOUNCE_MS.milliseconds)
            if (!isUiForegroundState.value && !isDestroyed) {
                MusicApplication.trimUiHiddenCaches(appContext)
            }
        }
    }

    private fun scheduleOneTimeProcessWarmup() {
        if (!hasWarmedProcessCaches.compareAndSet(false, true)) return
        lifecycleScope.launch(Dispatchers.Default) {
            delay(PROCESS_WARMUP_DELAY_MS.milliseconds)
            runCatching {
                Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { RuntimeShader(FLUID_AGSL_SHADER) }
                runCatching { RuntimeShader(FEATHER_CROSSFADE_AGSL_SHADER) }
            }
        }
    }
}

// ═══ Root Compose Shell ═══
@Composable
private fun MainActivityRoot(
    musicViewModel: MusicViewModel,
    isUiForegroundState: State<Boolean>,
    isFullyDrawnState: State<Boolean>,
) {
    ImeInteractionObserver()
    OneShotReportDrawnHost(
        musicViewModel = musicViewModel,
        isFullyDrawnState = isFullyDrawnState,
    )

    val themeMode by musicViewModel.themeMode.collectAsStateWithLifecycle()
    val colorTheme by musicViewModel.colorTheme.collectAsStateWithLifecycle()
    val amoledMode by musicViewModel.amoledMode.collectAsStateWithLifecycle()
    val darkTheme = resolveDarkTheme(themeMode = themeMode, isSystemDark = isSystemInDarkTheme())

    val baseContext = LocalContext.current
    val composeConfig = LocalConfiguration.current
    val targetLocale = remember(baseContext, composeConfig) {
        LocaleUtils.getResolvedLocale(baseContext)
    }
    val expectedLayoutDir = remember(targetLocale) {
        targetLocale.layoutDirection
    }
    val currentLocale = remember(composeConfig) {
        if (!composeConfig.locales.isEmpty) composeConfig.locales[0] else null
    }
    val requiresLocaleOverlay = needsLocaleOverlay(
        currentLang = currentLocale?.language,
        currentCountry = currentLocale?.country,
        currentScript = currentLocale?.script,
        currentLayoutDir = composeConfig.layoutDirection,
        targetLocale = targetLocale,
        expectedLayoutDir = expectedLayoutDir,
    )
    @SuppressLint("AppBundleLocaleChanges")
    val resolvedConfig = remember(composeConfig, targetLocale, requiresLocaleOverlay) {
        if (!requiresLocaleOverlay) {
            composeConfig
        } else {
            Configuration(composeConfig).apply {
                setLocale(targetLocale)
                @Suppress("UsePropertyAccessSyntax")
                setLocales(LocaleList(targetLocale))
                setLayoutDirection(targetLocale)
            }
        }
    }
    val resolvedContext = remember(baseContext, resolvedConfig, requiresLocaleOverlay) {
        if (!requiresLocaleOverlay) {
            baseContext
        } else {
            val localizedRes = baseContext.createConfigurationContext(resolvedConfig).resources
            object : ContextWrapper(baseContext) {
                override fun getResources(): Resources = localizedRes
                override fun getAssets(): AssetManager = localizedRes.assets
            }
        }
    }

    val appContext = baseContext.applicationContext
    val artManager = remember(appContext) { AlbumArtManager.getInstance(appContext) }
    val artCacheVersionState = artManager.cacheVersion.collectAsStateWithLifecycle()
    val appWallpaperState = musicViewModel.appWallpaperState.collectAsStateWithLifecycle()
    val targetLayoutDirection = if (expectedLayoutDir == View.LAYOUT_DIRECTION_RTL) {
        LayoutDirection.Rtl
    } else {
        LayoutDirection.Ltr
    }

    CompositionLocalProvider(
        LocalContext provides resolvedContext,
        LocalConfiguration provides resolvedConfig,
        LocalLayoutDirection provides targetLayoutDirection,
        LocalAlbumArtManager provides artManager,
        LocalAlbumArtCacheVersion provides artCacheVersionState,
        LocalAppWallpaperState provides appWallpaperState,
        LocalIsUiForeground provides isUiForegroundState,
    ) {
        MusicPlayerTheme(
            darkTheme = darkTheme,
            colorTheme = colorTheme,
            amoledMode = amoledMode,
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.surface,
            ) {
                MainScreen(viewModel = musicViewModel)
                PendingUpdateDialogHost()
            }
        }
    }
}

// ═══ System Bars Controller ═══

/**
 * Synchronizes system status and navigation bar icon contrast and disables Android Q-14
 * automatic contrast scrims so edge-to-edge Compose surfaces render unoccluded.
 */
@Composable
fun SystemBarsColorController(
    statusBarColor: Color = MaterialTheme.colorScheme.surface,
    navBarColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    darkTheme: Boolean = isColorDark(statusBarColor),
    statusBarDarkOverride: Boolean? = null,
    navBarDarkOverride: Boolean? = null,
    hideSystemBars: Boolean = false,
) {
    val view = LocalView.current
    if (view.isInEditMode) return
    val window = remember(view) { view.context.findActivity()?.window } ?: return
    val isStatusDark = statusBarDarkOverride ?: (darkTheme || isColorDark(statusBarColor))
    val isNavDark = navBarDarkOverride ?: (darkTheme || isColorDark(navBarColor))
    val orientation = LocalConfiguration.current.orientation
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    val appliedState = remember(window) { SystemBarAppliedState() }

    SideEffect {
        val decision = computeSystemBarUpdate(
            initialized = appliedState.initialized,
            prevStatusDark = appliedState.isStatusDark,
            prevNavDark = appliedState.isNavDark,
            prevHideSystemBars = appliedState.hideSystemBars,
            prevOrientation = appliedState.orientation,
            prevFocused = appliedState.wasFocused,
            isStatusDark = isStatusDark,
            isNavDark = isNavDark,
            hideSystemBars = hideSystemBars,
            orientation = orientation,
            isWindowFocused = isWindowFocused,
        )
        appliedState.wasFocused = isWindowFocused
        if (!decision.hasWork) return@SideEffect

        appliedState.initialized = true
        appliedState.isStatusDark = isStatusDark
        appliedState.isNavDark = isNavDark
        appliedState.hideSystemBars = hideSystemBars
        appliedState.orientation = orientation

        if (decision.updateWindowFlags) {
            applyWindowEdgeToEdgeFlags(window)
        }
        val insetsController = WindowCompat.getInsetsController(window, view)
        if (decision.updateBehavior) {
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (decision.updatePolarity) {
            insetsController.isAppearanceLightStatusBars = !isStatusDark
            insetsController.isAppearanceLightNavigationBars = !isNavDark
        }
        if (decision.updateVisibility) {
            if (hideSystemBars) {
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}

// ═══ Leaf Observers ═══
@Composable
private fun ImeInteractionObserver() {
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val imeVisible by remember(density, imeInsets) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }
    val prevVisible = remember { booleanArrayOf(imeVisible) }
    SideEffect {
        val wasVisible = prevVisible[0]
        prevVisible[0] = imeVisible
        if (imeVisible && !wasVisible) {
            UsbDacManager.notifyUiInteractionBurst()
        }
    }
}

@Composable
private fun OneShotReportDrawnHost(
    musicViewModel: MusicViewModel,
    isFullyDrawnState: State<Boolean>,
) {
    if (isFullyDrawnState.value) return
    val allSongs by musicViewModel.allSongs.collectAsStateWithLifecycle()
    val isScanning by musicViewModel.isScanning.collectAsStateWithLifecycle()
    ReportDrawnWhen { allSongs.isNotEmpty() || !isScanning }
}

@Composable
private fun PendingUpdateDialogHost(
    updateViewModel: UpdateViewModel = viewModel(),
) {
    LaunchedEffect(updateViewModel) {
        delay(STARTUP_UPDATE_CHECK_DELAY_MS.milliseconds)
        updateViewModel.checkAutomaticallyOnStartup()
    }
    updateViewModel.uiState.collectAsStateWithLifecycle().value.pendingUpdate?.let { updateInfo ->
        UpdateAvailableDialog(
            updateInfo = updateInfo,
            onDismiss = updateViewModel::dismissUpdateDialog,
        )
    }
}

// ═══ Pure Policy & Window Helpers ═══
internal fun resolveDarkTheme(themeMode: String, isSystemDark: Boolean): Boolean = when (themeMode) {
    "light" -> false
    "dark" -> true
    else -> isSystemDark
}

internal fun isColorDark(color: Color): Boolean =
    color.red * 0.2126f + color.green * 0.7152f + color.blue * 0.0722f < LUMINANCE_THRESHOLD

internal fun isAllowedExternalAudioScheme(scheme: String?): Boolean =
    scheme.equals(ContentResolver.SCHEME_CONTENT, ignoreCase = true) ||
        scheme.equals(ContentResolver.SCHEME_FILE, ignoreCase = true)

internal fun isUsbDeviceAttachedAction(action: String?): Boolean =
    action == UsbManager.ACTION_USB_DEVICE_ATTACHED

internal fun shouldFinishDuplicateLauncherTask(
    isTaskRoot: Boolean,
    action: String?,
    hasLauncherCategory: Boolean,
): Boolean = !isTaskRoot && action == Intent.ACTION_MAIN && hasLauncherCategory

internal fun shouldRunAutoLibraryScanOnLaunch(
    isFreshLaunch: Boolean,
    hasRunningService: Boolean,
    hasActiveActivity: Boolean,
): Boolean = isFreshLaunch && !hasRunningService && !hasActiveActivity

internal fun classifyDirectUsbVolumeKey(
    keyCode: Int,
    action: Int,
    repeatCount: Int,
): DirectUsbVolumeAction = when (keyCode) {
    KeyEvent.KEYCODE_VOLUME_UP ->
        if (action == KeyEvent.ACTION_DOWN) DirectUsbVolumeAction.STEP_UP else DirectUsbVolumeAction.CONSUME_ONLY
    KeyEvent.KEYCODE_VOLUME_DOWN ->
        if (action == KeyEvent.ACTION_DOWN) DirectUsbVolumeAction.STEP_DOWN else DirectUsbVolumeAction.CONSUME_ONLY
    KeyEvent.KEYCODE_VOLUME_MUTE ->
        if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
            DirectUsbVolumeAction.TOGGLE_MUTE
        } else {
            DirectUsbVolumeAction.CONSUME_ONLY
        }
    else -> DirectUsbVolumeAction.PASSTHROUGH
}

internal fun needsLocaleOverlay(
    currentLang: String?,
    currentCountry: String?,
    currentScript: String?,
    currentLayoutDir: Int,
    targetLocale: Locale,
    expectedLayoutDir: Int,
): Boolean {
    if (currentLayoutDir != expectedLayoutDir) return true
    val normalizedCurrent = canonicalIsoLanguage(currentLang) ?: return true
    val normalizedTarget = canonicalIsoLanguage(targetLocale.language) ?: return true
    if (normalizedCurrent != normalizedTarget) return true
    val targetCountry = targetLocale.country
    if (targetCountry.isNotEmpty() && !targetCountry.equals(currentCountry.orEmpty(), ignoreCase = true)) {
        return true
    }
    val targetScript = targetLocale.script
    return targetScript.isNotEmpty() && !targetScript.equals(currentScript.orEmpty(), ignoreCase = true)
}

internal fun computeSystemBarUpdate(
    initialized: Boolean,
    prevStatusDark: Boolean,
    prevNavDark: Boolean,
    prevHideSystemBars: Boolean,
    prevOrientation: Int,
    prevFocused: Boolean,
    isStatusDark: Boolean,
    isNavDark: Boolean,
    hideSystemBars: Boolean,
    orientation: Int,
    isWindowFocused: Boolean,
): SystemBarUpdateDecision {
    val firstApply = !initialized
    val polarityChanged = prevStatusDark != isStatusDark || prevNavDark != isNavDark
    val visibilityChanged = prevHideSystemBars != hideSystemBars
    val orientationChanged = prevOrientation != orientation
    val reapplyImmersiveOnFocus = isWindowFocused && !prevFocused && hideSystemBars
    return SystemBarUpdateDecision(
        updateWindowFlags = firstApply || orientationChanged,
        updateBehavior = firstApply || orientationChanged || reapplyImmersiveOnFocus,
        updatePolarity = firstApply || polarityChanged || orientationChanged || reapplyImmersiveOnFocus,
        updateVisibility = firstApply || visibilityChanged || orientationChanged || reapplyImmersiveOnFocus,
    )
}

private fun canonicalIsoLanguage(raw: String?): String? {
    val trimmed = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
    return when (trimmed) {
        "in" -> "id"
        "no" -> "nb"
        else -> trimmed
    }
}

private fun applyWindowEdgeToEdgeFlags(window: Window) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        window.isNavigationBarContrastEnforced = false
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.isStatusBarContrastEnforced = false
        }
    }
    @Suppress("DEPRECATION")
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
