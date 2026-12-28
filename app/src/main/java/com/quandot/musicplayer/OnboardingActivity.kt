/**
 * OnboardingActivity — Standalone onboarding Activity coordinating library scan mode selection,
 * SAF folder picking, and optional runtime permissions.
 */
package com.quandot.musicplayer

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.app.ActivityCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

import com.quandot.musicplayer.core.common.LibraryScanMode
import com.quandot.musicplayer.core.common.LocaleUtils
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PermissionHelper
import com.quandot.musicplayer.core.common.StoragePermissionStep
import com.quandot.musicplayer.feature.onboarding.ui.WelcomeScreen
import com.quandot.musicplayer.feature.onboarding.ui.components.SettingsRedirectReason

import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.MusicPlayerTheme

// ═══ Constants ═══
private const val PREFS_NAME = "music_playback_prefs"
private const val PREF_THEME_MODE = "theme_mode"
private const val PREF_APP_COLOR_THEME = "app_color_theme"
private const val PREF_AMOLED_MODE = "amoled_mode"
private const val PREF_SAF_SCAN_URIS = "saf_scan_uris"
private const val DEFAULT_THEME_MODE = "system"

// ═══ Activity Host ═══
class OnboardingActivity : ComponentActivity() {
    companion object {
        const val EXTRA_PENDING_AUDIO_URI = "com.quandot.musicplayer.EXTRA_PENDING_AUDIO_URI"
        const val EXTRA_PENDING_AUDIO_TYPE = "com.quandot.musicplayer.EXTRA_PENDING_AUDIO_TYPE"
    }

    private var configRevision by mutableIntStateOf(0)
    private var latestConfig by mutableStateOf<Configuration?>(null)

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
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        super.onCreate(savedInstanceState)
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

        if (!isTaskRoot && intent.hasCategory(Intent.CATEGORY_LAUNCHER) && intent.action == Intent.ACTION_MAIN) {
            finish()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
            return
        }

        if (savedInstanceState == null && PermissionHelper.canEnterMainActivity(this)) {
            navigateToMain(animated = false)
            return
        }

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedThemeMode = prefs.getString(PREF_THEME_MODE, DEFAULT_THEME_MODE) ?: DEFAULT_THEME_MODE
        val savedColorTheme = AppColorTheme.fromPrefValue(prefs.getString(PREF_APP_COLOR_THEME, null))
        val savedAmoledMode = prefs.getBoolean(PREF_AMOLED_MODE, false)

        setContent {
            val isSystemDark = isSystemInDarkTheme()
            val darkTheme = when (savedThemeMode) {
                "light" -> false
                "dark" -> true
                else -> isSystemDark
            }

            val baseContext = LocalContext.current
            val composeConfig = LocalConfiguration.current
            val containerSize = LocalWindowInfo.current.containerSize
            val activeConfig = latestConfig ?: composeConfig
            val targetLocale = remember(configRevision, activeConfig.locales) {
                LocaleUtils.getResolvedLocale(baseContext)
            }
            @SuppressLint("AppBundleLocaleChanges")
            val localizedConfig = remember(
                configRevision,
                activeConfig.orientation,
                containerSize.width,
                containerSize.height,
                targetLocale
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

            var selectedScanMode by remember {
                mutableStateOf(PermissionHelper.getScanMode(this@OnboardingActivity))
            }
            var permissionState by remember {
                mutableStateOf(
                    PermissionHelper.evaluateWelcomePermissions(this@OnboardingActivity, selectedScanMode)
                )
            }
            var pendingSettingsReason by remember { mutableStateOf<SettingsRedirectReason?>(null) }

            fun refreshPermissions(
                mode: LibraryScanMode = selectedScanMode
            ): com.quandot.musicplayer.core.common.WelcomePermissionState {
                val latest = PermissionHelper.evaluateWelcomePermissions(this@OnboardingActivity, mode)
                permissionState = latest
                return latest
            }

            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner, selectedScanMode) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        refreshPermissions(selectedScanMode)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            val settingsLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult()
            ) {
                refreshPermissions()
            }

            val pickSafFolderLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocumentTree()
            ) { treeUri ->
                if (treeUri == null) return@rememberLauncherForActivityResult
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }.recoverCatching {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val currentUris = prefs.getStringSet(PREF_SAF_SCAN_URIS, emptySet()).orEmpty()
                val updatedUris = HashSet(currentUris).apply { add(treeUri.toString()) }
                prefs.edit { putStringSet(PREF_SAF_SCAN_URIS, updatedUris) }
                refreshPermissions(selectedScanMode)
            }

            val musicAudioLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) {
                val latest = refreshPermissions()
                if (!latest.storage.musicAndAudioGranted &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(
                        this@OnboardingActivity,
                        Manifest.permission.READ_MEDIA_AUDIO
                    )
                ) {
                    pendingSettingsReason = SettingsRedirectReason.STORAGE
                }
            }

            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) {
                PermissionHelper.markNotificationPermissionPrompted(this@OnboardingActivity)
                refreshPermissions()
            }

            val legacyStorageLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions()
            ) {
                val latest = refreshPermissions()
                if (!latest.storage.musicAndAudioGranted) {
                    val canAskAgain = ActivityCompat.shouldShowRequestPermissionRationale(
                        this@OnboardingActivity,
                        Manifest.permission.READ_EXTERNAL_STORAGE
                    )
                    if (!canAskAgain) {
                        pendingSettingsReason = SettingsRedirectReason.STORAGE
                    }
                }
            }

            fun handleSelectScanMode(mode: LibraryScanMode) {
                selectedScanMode = mode
                PermissionHelper.setScanMode(this@OnboardingActivity, mode)
                refreshPermissions(mode)
            }

            fun handleRemoveSafFolder(uriStr: String) {
                val currentUris = prefs.getStringSet(PREF_SAF_SCAN_URIS, emptySet()).orEmpty()
                val updatedUris = currentUris.filterNot { it == uriStr }.toHashSet()
                prefs.edit { putStringSet(PREF_SAF_SCAN_URIS, updatedUris) }
                runCatching {
                    contentResolver.releasePersistableUriPermission(
                        uriStr.toUri(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }
                refreshPermissions(selectedScanMode)
            }

            fun handleRequestStoragePermission() {
                val latest = refreshPermissions(LibraryScanMode.DEFAULT_MEDIASTORE)
                when (latest.storage.nextRequiredStep) {
                    null -> Unit
                    StoragePermissionStep.LEGACY_STORAGE -> {
                        legacyStorageLauncher.launch(PermissionHelper.legacyStoragePermissions())
                    }
                    StoragePermissionStep.MUSIC_AND_AUDIO -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            musicAudioLauncher.launch(Manifest.permission.READ_MEDIA_AUDIO)
                        }
                    }
                }
            }

            val targetLayoutDirection = if (localizedConfig.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL) {
                LayoutDirection.Rtl
            } else {
                LayoutDirection.Ltr
            }
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides localizedConfig,
                LocalLayoutDirection provides targetLayoutDirection
            ) {
                MusicPlayerTheme(
                    darkTheme = darkTheme,
                    colorTheme = savedColorTheme,
                    amoledMode = savedAmoledMode,
                ) {
                    SystemBarsColorController(
                        statusBarColor = MaterialTheme.colorScheme.surface,
                        navBarColor = MaterialTheme.colorScheme.surface,
                        darkTheme = darkTheme
                    )
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        WelcomeScreen(
                            permissionState = permissionState,
                            selectedScanMode = selectedScanMode,
                            pendingSettingsReason = pendingSettingsReason,
                            onSelectScanMode = ::handleSelectScanMode,
                            onPickSafFolder = { runCatching { pickSafFolderLauncher.launch(null) } },
                            onRemoveSafFolder = ::handleRemoveSafFolder,
                            onRequestStoragePermission = ::handleRequestStoragePermission,
                            onRequestNotificationPermission = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    PermissionHelper.markNotificationPermissionPrompted(this@OnboardingActivity)
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            onStartApp = {
                                PermissionHelper.setScanMode(this@OnboardingActivity, selectedScanMode)
                                val verified = refreshPermissions(selectedScanMode)
                                if (verified.allRequiredGranted) {
                                    PermissionHelper.markWelcomeCompleted(this@OnboardingActivity)
                                    PermissionHelper.markNotificationPermissionPrompted(this@OnboardingActivity)
                                    navigateToMain(animated = true)
                                }
                            },
                            onConfirmOpenSettings = {
                                pendingSettingsReason = null
                                runCatching {
                                    settingsLauncher.launch(
                                        PermissionHelper.buildAppDetailsSettingsIntent(this@OnboardingActivity)
                                    )
                                }
                            },
                            onDismissSettingsDialog = {
                                pendingSettingsReason = null
                            }
                        )
                    }
                }
            }
        }
    }

    // ═══ Private Helpers ═══
    private fun navigateToMain(animated: Boolean) {
        PDLog.d(PDLog.UI, "WELCOME_TO_MAIN") { "animated=$animated" }
        val pendingAudioUri = intent?.getStringExtra(EXTRA_PENDING_AUDIO_URI)
        val pendingAudioType = intent?.getStringExtra(EXTRA_PENDING_AUDIO_TYPE)
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (!pendingAudioUri.isNullOrBlank()) {
                action = Intent.ACTION_VIEW
                setDataAndType(pendingAudioUri.toUri(), pendingAudioType)
                clipData = intent?.clipData
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        startActivity(mainIntent)
        finish()
        if (!animated) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
    }
}
