/**
 * MainActivity — Edge-to-edge Compose activity host, permission coordinator, and hardware key router.
 *
 * @remarks
 * Injects a localized `ContextWrapper` via `CompositionLocalProvider` and overrides
 * `attachBaseContext` so system language switches update Compose string resources without
 * recreating the Activity or interrupting audio playback. Intercepts physical volume keys while
 * `UsbDacManager.isDirectReady()` is active so steps drive the USB DAC hardware Feature Unit
 * rather than Android's bypassed software mixer.
 *
 * @see MusicViewModel
 * @see UsbDacManager
 * @see LocaleUtils
 */
package com.quandot.musicplayer

// External SDK / Jetpack / third-party libraries
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import android.graphics.Typeface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

// Internal modules
import com.quandot.musicplayer.core.audio.UsbDacManager
import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.UpdateViewModel
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtCacheVersion
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtManager
import com.quandot.musicplayer.core.designsystem.components.UpdateAvailableDialog
import com.quandot.musicplayer.navigation.MainScreen
import com.quandot.musicplayer.core.common.LibraryScanMode
import com.quandot.musicplayer.core.common.LocaleUtils
import com.quandot.musicplayer.core.common.PermissionHelper

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.MusicPlayerTheme
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive

// ═══ Constants ═══
private const val LUMINANCE_THRESHOLD = 0.5f

// ═══ Activity Host ═══
class MainActivity : ComponentActivity() {
    private var musicViewModelRef: MusicViewModel? = null
    private var configRevision by mutableIntStateOf(0)
    private var latestConfig by mutableStateOf<Configuration?>(null)
    private val isUiForegroundState = mutableStateOf(value = true)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        latestConfig = Configuration(newConfig)
        configRevision++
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
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        // Eliminate redundant DecorView window background fill under full-screen Compose Surface (reduces GPU overdraw)
        window.setBackgroundDrawable(null)

        // Work around Android launcher re-launch bug: finish duplicate launcher instance if task already has a root
        if (!isTaskRoot && intent.hasCategory(Intent.CATEGORY_LAUNCHER) && (intent.action == Intent.ACTION_MAIN)) {
            finish()
            return
        }

        PDLog.i(PDLog.UI, "MAIN_CREATE", "action=${intent?.action ?: "none"} hasData=${intent?.data != null}")

        // Enforce onboarding gate: direct MainActivity launches fall back to OnboardingActivity until completed
        if (!PermissionHelper.canEnterMainActivity(this)) {
            PDLog.i(PDLog.UI, "MAIN_REDIRECT_WELCOME", "reason=onboarding_or_perm_missing")
            val welcomeIntent = Intent(this, OnboardingActivity::class.java).apply {
                if ((intent?.action == Intent.ACTION_VIEW) && (intent.data != null)) {
                    putExtra(OnboardingActivity.EXTRA_PENDING_AUDIO_URI, intent.data.toString())
                    putExtra(OnboardingActivity.EXTRA_PENDING_AUDIO_TYPE, intent.type)
                    clipData = intent.clipData
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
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
            return
        }

        UsbDacManager.init(this)

        // Registered before setContent so every Compose PredictiveBackHandler sits above it;
        // at root level, Back moves the task to background like Home instead of destroying MainActivity.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(enabled = true) {
                override fun handleOnBackPressed() {
                    moveTaskToBack(true)
                }
            },
        )

        setContent {
            AppWarmup()
            val musicViewModel: MusicViewModel = viewModel()
            ImeInteractionObserver()
            LibraryReportDrawnObserver(musicViewModel)
            SideEffect {
                musicViewModelRef = musicViewModel
                if (isUiForegroundState.value) {
                    musicViewModel.setUiVisible(visible = true)
                }
            }
            val themeMode by musicViewModel.themeMode.collectAsStateWithLifecycle()
            val dynamicColor by musicViewModel.dynamicColor.collectAsStateWithLifecycle()
            val songDynamicColor by musicViewModel.songDynamicColor.collectAsStateWithLifecycle()
            val songSeedColorArgb by musicViewModel.songSeedColorArgb.collectWhenActive(songDynamicColor)
            val amoledMode by musicViewModel.amoledMode.collectAsStateWithLifecycle()
            val isSystemDark = isSystemInDarkTheme()
            val darkTheme = when (themeMode) {
                "light" -> false
                "dark" -> true
                else -> isSystemDark
            }

            val baseContext = LocalContext.current
            val composeConfig = LocalConfiguration.current
            val activeConfig = latestConfig ?: composeConfig
            val targetLocale = remember(configRevision, activeConfig.locales) {
                LocaleUtils.getResolvedLocale(baseContext)
            }
            @SuppressLint("AppBundleLocaleChanges")
            val localizedConfig = remember(
                configRevision,
                activeConfig.orientation,
                activeConfig.screenWidthDp,
                activeConfig.screenHeightDp,
                targetLocale,
            ) {
                Configuration(activeConfig).apply {
                    setLocale(targetLocale)
                    @Suppress("UsePropertyAccessSyntax")
                    setLocales(LocaleList(targetLocale))
                    setLayoutDirection(targetLocale)
                }
            }
            val localizedContext = remember(baseContext, localizedConfig) {
                val resContext = baseContext.createConfigurationContext(localizedConfig)
                val localizedRes = resContext.resources
                object : ContextWrapper(baseContext) {
                    override fun getResources(): Resources = localizedRes
                    override fun getAssets(): AssetManager = localizedRes.assets
                }
            }

            val coreAudioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                arrayOf(
                    Manifest.permission.READ_MEDIA_AUDIO,
                    Manifest.permission.READ_MEDIA_IMAGES,
                )
            } else {
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }

            var hasPromptedStartupPermissions by rememberSaveable { mutableStateOf(false) }
            var hasHandledInitialIntent by rememberSaveable { mutableStateOf(false) }

            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions()
            ) { results ->
                PDLog.i(PDLog.UI, "PERM_RESULTS", "granted=${results.count { (_, granted) -> granted }}/${results.size}")
                val audioGranted = (results[coreAudioPermission] == true) ||
                    (ContextCompat.checkSelfPermission(baseContext, coreAudioPermission) == PackageManager.PERMISSION_GRANTED)
                if (audioGranted) {
                    musicViewModel.onPermissionGranted()
                }
            }

            LaunchedEffect(Unit) {
                val activeMode = PermissionHelper.getScanMode(baseContext)
                if (activeMode == LibraryScanMode.FOLDER_SAF) {
                    musicViewModel.onPermissionGranted()
                } else {
                    val audioGranted = ContextCompat.checkSelfPermission(
                        baseContext,
                        coreAudioPermission
                    ) == PackageManager.PERMISSION_GRANTED
                    if (audioGranted) {
                        musicViewModel.onPermissionGranted()
                    } else if (!hasPromptedStartupPermissions) {
                        hasPromptedStartupPermissions = true
                        permissionLauncher.launch(permissions)
                    }
                }
                if (!hasHandledInitialIntent) {
                    hasHandledInitialIntent = true
                    musicViewModel.handleExternalAudioIntent(intent)
                }
            }

            val artManager = remember(applicationContext) {
                AlbumArtManager.getInstance(applicationContext)
            }
            val artCacheVersionState = artManager.cacheVersion.collectAsStateWithLifecycle()
            val appWallpaperState = musicViewModel.appWallpaperState.collectAsStateWithLifecycle()

            val targetLayoutDirection = if (localizedConfig.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL) {
                LayoutDirection.Rtl
            } else {
                LayoutDirection.Ltr
            }
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides localizedConfig,
                LocalLayoutDirection provides targetLayoutDirection,
                LocalAlbumArtManager provides artManager,
                LocalAlbumArtCacheVersion provides artCacheVersionState,
                LocalAppWallpaperState provides appWallpaperState,
                LocalIsUiForeground provides isUiForegroundState
            ) {
                MusicPlayerTheme(
                    darkTheme = darkTheme,
                    dynamicColor = dynamicColor,
                    amoledMode = amoledMode,
                    songSeedColorArgb = if (songDynamicColor) songSeedColorArgb else null
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        MainScreen(viewModel = musicViewModel)
                        PendingUpdateDialogHost()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        isUiForegroundState.value = true
        musicViewModelRef?.setUiVisible(true)
    }

    override fun onStop() {
        isUiForegroundState.value = false
        if (!isChangingConfigurations) {
            musicViewModelRef?.setUiVisible(false)
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        isUiForegroundState.value = true
        musicViewModelRef?.setUiVisible(true)
        UsbDacManager.onActivityResumed()
    }

    override fun onPause() {
        UsbDacManager.onActivityPaused()
        UsbDacManager.notifyUiInteractionBurst()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            UsbDacManager.notifyUiInteractionBurst()
        }
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (UsbDacManager.isDirectReady()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        UsbDacManager.stepVolume(+1, source = "in_app")
                    }
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        UsbDacManager.stepVolume(-1, source = "in_app")
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        musicViewModelRef?.handleExternalAudioIntent(intent)
    }
}

// ═══ System Bars Controller ═══

/**
 * Synchronizes system status and navigation bar icon contrast and disables Android Q–14
 * automatic contrast scrims so edge-to-edge Compose surfaces render unoccluded.
 */
@Composable
fun SystemBarsColorController(
    statusBarColor: Color = MaterialTheme.colorScheme.surface,
    navBarColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    darkTheme: Boolean = (((statusBarColor.red * 0.2126f) + (statusBarColor.green * 0.7152f) + (statusBarColor.blue * 0.0722f)) < 0.5f),
    statusBarDarkOverride: Boolean? = null,
    navBarDarkOverride: Boolean? = null,
    hideSystemBars: Boolean = false
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        val activity = view.context as? ComponentActivity
        val window = (view.context as? Activity)?.window ?: return
        val isStatusDark = statusBarDarkOverride ?: (darkTheme || isColorDark(statusBarColor))
        val isNavDark = navBarDarkOverride ?: (darkTheme || isColorDark(navBarColor))
        val lastAppliedRef = remember(window) { arrayOfNulls<Any>(4) }
        SideEffect {
            val windowChanged = lastAppliedRef[0] != window
            val polarityChanged = (lastAppliedRef[1] != isStatusDark) || (lastAppliedRef[2] != isNavDark)
            val visibilityChanged = lastAppliedRef[3] != hideSystemBars
            if (!windowChanged && !polarityChanged && !visibilityChanged) {
                return@SideEffect
            }
            lastAppliedRef[0] = window
            lastAppliedRef[1] = isStatusDark
            lastAppliedRef[2] = isNavDark
            lastAppliedRef[3] = hideSystemBars

            if (windowChanged || (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)) {
                activity?.enableEdgeToEdge(
                    statusBarStyle = if (isStatusDark) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (isNavDark) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    }
                )
                if (Build.VERSION.SDK_INT in Build.VERSION_CODES.Q..Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    @Suppress("DEPRECATION")
                    window.isStatusBarContrastEnforced = false
                    window.isNavigationBarContrastEnforced = false
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                }
            }
            val insetsController = WindowCompat.getInsetsController(window, view)
            if (windowChanged) {
                insetsController.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            if (windowChanged || polarityChanged) {
                // Light-bar flags request dark system icons on bright surfaces and light icons on dark surfaces
                insetsController.isAppearanceLightStatusBars = !isStatusDark
                insetsController.isAppearanceLightNavigationBars = !isNavDark
            }
            if (hideSystemBars && (windowChanged || visibilityChanged)) {
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
            } else if (!hideSystemBars && visibilityChanged) {
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}

// ═══ Private Helpers ═══
@Composable
private fun PendingUpdateDialogHost(
    updateViewModel: UpdateViewModel = viewModel()
) {
    LaunchedEffect(updateViewModel) {
        updateViewModel.checkAutomaticallyOnStartup()
    }
    updateViewModel.uiState.collectAsStateWithLifecycle().value.pendingUpdate?.let { updateInfo ->
        UpdateAvailableDialog(
            updateInfo = updateInfo,
        ) { skipVersion ->
            updateViewModel.dismissUpdateDialog(skipVersion)
        }
    }
}

private fun isColorDark(color: Color): Boolean =
    (color.red * 0.2126f + color.green * 0.7152f + color.blue * 0.0722f) < LUMINANCE_THRESHOLD

@Composable
private fun ImeInteractionObserver() {
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var prevImeVisible by remember { mutableStateOf(imeVisible) }
    LaunchedEffect(imeVisible) {
        if (imeVisible && !prevImeVisible) {
            UsbDacManager.notifyUiInteractionBurst()
        }
        prevImeVisible = imeVisible
    }
}

@Composable
private fun LibraryReportDrawnObserver(musicViewModel: MusicViewModel) {
    val allSongs by musicViewModel.allSongs.collectAsStateWithLifecycle()
    val isScanning by musicViewModel.isScanning.collectAsStateWithLifecycle()
    ReportDrawnWhen { allSongs.isNotEmpty() || !isScanning }
}

@Composable
private fun AppWarmup() {
    LaunchedEffect(Unit) {
        delay(400.milliseconds)
        withContext(Dispatchers.Default) {
            runCatching {
                Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
        }
    }
}
