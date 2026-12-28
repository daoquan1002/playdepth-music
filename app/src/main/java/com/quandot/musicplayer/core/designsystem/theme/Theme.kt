/** Theme — Top-level Material 3 theme wrapper with Gold, Cobalt, and Android 12+ Monet schemes. */
package com.quandot.musicplayer.core.designsystem.theme

import android.content.Context
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// ═══ Types ═══
enum class AppColorTheme(val prefValue: String) {
    GOLD("gold"),
    COBALT("cobalt"),
    MONET("monet"),
    ;

    fun isAvailable(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = when (this) {
        GOLD, COBALT -> true
        MONET -> sdkInt >= Build.VERSION_CODES.S
    }

    companion object {
        val DEFAULT: AppColorTheme = GOLD

        fun availableEntries(sdkInt: Int = Build.VERSION.SDK_INT): List<AppColorTheme> =
            entries.filter { it.isAvailable(sdkInt) }

        fun resolveSupported(
            theme: AppColorTheme,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): AppColorTheme = if (theme.isAvailable(sdkInt)) theme else DEFAULT

        fun fromPrefValue(
            value: String?,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): AppColorTheme {
            val parsed = entries.firstOrNull { it.prefValue == value } ?: return DEFAULT
            return resolveSupported(parsed, sdkInt)
        }
    }
}

// ═══ Color Schemes ═══
internal val GOLD_DARK_COLOR_SCHEME: ColorScheme = darkColorScheme(
    primary = Color(0xFFEAC16C),
    onPrimary = Color(0xFF402D00),
    primaryContainer = Color(0xFF5C4300),
    onPrimaryContainer = Color(0xFFFFDFA0),
    inversePrimary = Color(0xFF785A0B),
    secondary = Color(0xFFD8C4A0),
    onSecondary = Color(0xFF3B2F15),
    secondaryContainer = Color(0xFF53452A),
    onSecondaryContainer = Color(0xFFF5E0BB),
    tertiary = Color(0xFFB1CFA9),
    onTertiary = Color(0xFF1D361B),
    tertiaryContainer = Color(0xFF334D30),
    onTertiaryContainer = Color(0xFFCCEBC4),
    background = Color(0xFF17130B),
    onBackground = Color(0xFFEBE1D4),
    surface = Color(0xFF17130B),
    onSurface = Color(0xFFEBE1D4),
    surfaceVariant = Color(0xFF4D4639),
    onSurfaceVariant = Color(0xFFD0C5B4),
    surfaceTint = Color(0xFFEAC16C),
    inverseSurface = Color(0xFFEBE1D4),
    inverseOnSurface = Color(0xFF353027),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF998F80),
    outlineVariant = Color(0xFF4D4639),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF3E382F),
    surfaceDim = Color(0xFF17130B),
    surfaceContainerLowest = Color(0xFF110E07),
    surfaceContainerLow = Color(0xFF1F1B13),
    surfaceContainer = Color(0xFF231F17),
    surfaceContainerHigh = Color(0xFF2E2921),
    surfaceContainerHighest = Color(0xFF39342B),
    primaryFixed = Color(0xFFFFDFA0),
    primaryFixedDim = Color(0xFFEAC16C),
    onPrimaryFixed = Color(0xFF261A00),
    onPrimaryFixedVariant = Color(0xFF5C4300),
    secondaryFixed = Color(0xFFF5E0BB),
    secondaryFixedDim = Color(0xFFD8C4A0),
    onSecondaryFixed = Color(0xFF241A04),
    onSecondaryFixedVariant = Color(0xFF53452A),
    tertiaryFixed = Color(0xFFCCEBC4),
    tertiaryFixedDim = Color(0xFFB1CFA9),
    onTertiaryFixed = Color(0xFF082008),
    onTertiaryFixedVariant = Color(0xFF334D30),
)

internal val GOLD_LIGHT_COLOR_SCHEME: ColorScheme = lightColorScheme(
    primary = Color(0xFF785A0B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDFA0),
    onPrimaryContainer = Color(0xFF261A00),
    inversePrimary = Color(0xFFEAC16C),
    secondary = Color(0xFF6B5C3F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF5E0BB),
    onSecondaryContainer = Color(0xFF241A04),
    tertiary = Color(0xFF4A6546),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCCEBC4),
    onTertiaryContainer = Color(0xFF082008),
    background = Color(0xFFFFF8F2),
    onBackground = Color(0xFF1F1B13),
    surface = Color(0xFFFFF8F2),
    onSurface = Color(0xFF1F1B13),
    surfaceVariant = Color(0xFFEDE1CF),
    onSurfaceVariant = Color(0xFF4D4639),
    surfaceTint = Color(0xFF785A0B),
    inverseSurface = Color(0xFF353027),
    inverseOnSurface = Color(0xFFFAEFE2),
    error = Color(0xFFBA1A1B),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF7F7667),
    outlineVariant = Color(0xFFD0C5B4),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFF8F2),
    surfaceDim = Color(0xFFE2D9CC),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFCF2E5),
    surfaceContainer = Color(0xFFF7ECDF),
    surfaceContainerHigh = Color(0xFFF1E7D9),
    surfaceContainerHighest = Color(0xFFEBE1D4),
    primaryFixed = Color(0xFFFFDFA0),
    primaryFixedDim = Color(0xFFEAC16C),
    onPrimaryFixed = Color(0xFF261A00),
    onPrimaryFixedVariant = Color(0xFF5C4300),
    secondaryFixed = Color(0xFFF5E0BB),
    secondaryFixedDim = Color(0xFFD8C4A0),
    onSecondaryFixed = Color(0xFF241A04),
    onSecondaryFixedVariant = Color(0xFF53452A),
    tertiaryFixed = Color(0xFFCCEBC4),
    tertiaryFixedDim = Color(0xFFB1CFA9),
    onTertiaryFixed = Color(0xFF082008),
    onTertiaryFixedVariant = Color(0xFF334D30),
)

internal val COBALT_DARK_COLOR_SCHEME: ColorScheme = darkColorScheme(
    primary = Color(0xFFA5C8FF),
    onPrimary = Color(0xFF00315F),
    primaryContainer = Color(0xFF004787),
    onPrimaryContainer = Color(0xFFD4E3FF),
    inversePrimary = Color(0xFF1F5DA8),
    secondary = Color(0xFFBCC7DC),
    onSecondary = Color(0xFF263141),
    secondaryContainer = Color(0xFF3C4758),
    onSecondaryContainer = Color(0xFFD8E3F8),
    tertiary = Color(0xFF97CFDE),
    onTertiary = Color(0xFF003640),
    tertiaryContainer = Color(0xFF0D4D5A),
    onTertiaryContainer = Color(0xFFB3EBFA),
    background = Color(0xFF101418),
    onBackground = Color(0xFFE0E2E8),
    surface = Color(0xFF101418),
    onSurface = Color(0xFFE0E2E8),
    surfaceVariant = Color(0xFF43474E),
    onSurfaceVariant = Color(0xFFC3C7CF),
    surfaceTint = Color(0xFFA5C8FF),
    inverseSurface = Color(0xFFE0E2E8),
    inverseOnSurface = Color(0xFF2E3036),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8D9199),
    outlineVariant = Color(0xFF43474E),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF36393E),
    surfaceDim = Color(0xFF101418),
    surfaceContainerLowest = Color(0xFF0B0E12),
    surfaceContainerLow = Color(0xFF191C20),
    surfaceContainer = Color(0xFF1D2024),
    surfaceContainerHigh = Color(0xFF272A2F),
    surfaceContainerHighest = Color(0xFF32353A),
    primaryFixed = Color(0xFFD4E3FF),
    primaryFixedDim = Color(0xFFA5C8FF),
    onPrimaryFixed = Color(0xFF001C3A),
    onPrimaryFixedVariant = Color(0xFF004787),
    secondaryFixed = Color(0xFFD8E3F8),
    secondaryFixedDim = Color(0xFFBCC7DC),
    onSecondaryFixed = Color(0xFF111C2B),
    onSecondaryFixedVariant = Color(0xFF3C4758),
    tertiaryFixed = Color(0xFFB3EBFA),
    tertiaryFixedDim = Color(0xFF97CFDE),
    onTertiaryFixed = Color(0xFF001F26),
    onTertiaryFixedVariant = Color(0xFF0D4D5A),
)

internal val COBALT_LIGHT_COLOR_SCHEME: ColorScheme = lightColorScheme(
    primary = Color(0xFF1F5DA8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD4E3FF),
    onPrimaryContainer = Color(0xFF001C3A),
    inversePrimary = Color(0xFFA5C8FF),
    secondary = Color(0xFF545F71),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD8E3F8),
    onSecondaryContainer = Color(0xFF111C2B),
    tertiary = Color(0xFF2D6572),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFB3EBFA),
    onTertiaryContainer = Color(0xFF001F26),
    background = Color(0xFFF8F9FF),
    onBackground = Color(0xFF191C20),
    surface = Color(0xFFF8F9FF),
    onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFE0E2EC),
    onSurfaceVariant = Color(0xFF43474E),
    surfaceTint = Color(0xFF1F5DA8),
    inverseSurface = Color(0xFF2E3036),
    inverseOnSurface = Color(0xFFEFF0F7),
    error = Color(0xFFBA1A1B),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF74777F),
    outlineVariant = Color(0xFFC4C6D0),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF8F9FF),
    surfaceDim = Color(0xFFD8DAE0),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F3FA),
    surfaceContainer = Color(0xFFECEEF4),
    surfaceContainerHigh = Color(0xFFE6E8EE),
    surfaceContainerHighest = Color(0xFFE0E2E9),
    primaryFixed = Color(0xFFD4E3FF),
    primaryFixedDim = Color(0xFFA5C8FF),
    onPrimaryFixed = Color(0xFF001C3A),
    onPrimaryFixedVariant = Color(0xFF004787),
    secondaryFixed = Color(0xFFD8E3F8),
    secondaryFixedDim = Color(0xFFBCC7DC),
    onSecondaryFixed = Color(0xFF111C2B),
    onSecondaryFixedVariant = Color(0xFF3C4758),
    tertiaryFixed = Color(0xFFB3EBFA),
    tertiaryFixedDim = Color(0xFF97CFDE),
    onTertiaryFixed = Color(0xFF001F26),
    onTertiaryFixedVariant = Color(0xFF0D4D5A),
)

internal fun resolveBaseColorScheme(
    colorTheme: AppColorTheme,
    darkTheme: Boolean,
): ColorScheme = when (colorTheme) {
    AppColorTheme.GOLD -> if (darkTheme) GOLD_DARK_COLOR_SCHEME else GOLD_LIGHT_COLOR_SCHEME
    AppColorTheme.COBALT -> if (darkTheme) COBALT_DARK_COLOR_SCHEME else COBALT_LIGHT_COLOR_SCHEME
    AppColorTheme.MONET -> if (darkTheme) COBALT_DARK_COLOR_SCHEME else COBALT_LIGHT_COLOR_SCHEME
}

internal fun resolveDynamicColorSchemes(context: Context): Pair<ColorScheme, ColorScheme>? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    return dynamicDarkColorScheme(context) to dynamicLightColorScheme(context)
}

internal fun resolveSystemColorScheme(
    context: Context,
    colorTheme: AppColorTheme,
    darkTheme: Boolean,
): ColorScheme {
    if ((colorTheme == AppColorTheme.MONET) && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)) {
        return if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    return resolveBaseColorScheme(AppColorTheme.resolveSupported(colorTheme, sdkInt = Build.VERSION_CODES.R), darkTheme)
}

// ═══ Public Composable ═══
val LocalIsDarkTheme = staticCompositionLocalOf { true }

val LocalAmoledMode = staticCompositionLocalOf { false }

val LocalAppColorTheme = staticCompositionLocalOf { AppColorTheme.DEFAULT }

/**
 * Resolves a Cobalt-, Gold-, or Monet-monochrome drawable resource based on [LocalAppColorTheme],
 * independent of light/dark mode.
 */
@Composable
@DrawableRes
fun themedDrawableRes(
    @DrawableRes cobaltRes: Int,
    @DrawableRes goldRes: Int,
    @DrawableRes monoRes: Int = cobaltRes,
): Int = when (LocalAppColorTheme.current) {
    AppColorTheme.COBALT -> cobaltRes
    AppColorTheme.GOLD -> goldRes
    AppColorTheme.MONET -> monoRes
}

/**
 * Renders a themed library/category artwork icon, tinting monochrome drawables with the active
 * Monet container palette while leaving Cobalt and Gold vector artwork untinted.
 */
@Composable
internal fun ThemedArtworkIcon(
    @DrawableRes iconRes: Int,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val isMonet = LocalAppColorTheme.current == AppColorTheme.MONET
    val colorScheme = MaterialTheme.colorScheme
    Image(
        painter = painterResource(iconRes),
        contentDescription = contentDescription,
        contentScale = contentScale,
        colorFilter = if (isMonet) ColorFilter.tint(colorScheme.onPrimaryContainer) else null,
        modifier = if (isMonet) modifier.background(colorScheme.primaryContainer) else modifier,
    )
}

@Composable
fun MusicPlayerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
    amoledMode: Boolean = false,
    content: @Composable () -> Unit,
) {
    val effectiveTheme = AppColorTheme.resolveSupported(colorTheme)
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val colorScheme = remember(context, configuration, darkTheme, effectiveTheme, amoledMode) {
        val baseScheme = resolveSystemColorScheme(context, effectiveTheme, darkTheme)
        applyAmoledOverrides(baseScheme, darkTheme, amoledMode)
    }

    val motionConfigState = rememberMotionConfigState()
    val renderCapabilities = rememberUiRenderCapabilities()

    CompositionLocalProvider(
        LocalIsDarkTheme provides darkTheme,
        LocalAmoledMode provides amoledMode,
        LocalAppColorTheme provides effectiveTheme,
        LocalMotionConfig provides motionConfigState,
        LocalUiRenderCapabilities provides renderCapabilities,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content,
        )
    }
}

internal fun applyAmoledOverrides(
    baseScheme: ColorScheme,
    darkTheme: Boolean,
    amoledMode: Boolean,
): ColorScheme {
    if (!amoledMode) return baseScheme
    return if (darkTheme) {
        baseScheme.copy(
            background = Color.Black,
            onBackground = Color.White,
            surface = Color.Black,
            onSurface = Color.White,
            surfaceDim = Color.Black,
            surfaceBright = Color(0xFF1A1A1A),
            surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF0A0A0A),
            surfaceContainer = Color(0xFF111111),
            surfaceContainerHigh = Color(0xFF181818),
            surfaceContainerHighest = Color(0xFF222222),
            surfaceVariant = Color(0xFF1E1E1E),
            onSurfaceVariant = Color(0xFFDADADA),
            outlineVariant = Color(0xFF2E2E2E),
        )
    } else {
        baseScheme.copy(
            background = Color.White,
            onBackground = Color.Black,
            surface = Color.White,
            onSurface = Color.Black,
            surfaceDim = Color(0xFFF2F2F2),
            surfaceBright = Color.White,
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color(0xFFFAFAFA),
            surfaceContainer = Color(0xFFF4F4F4),
            surfaceContainerHigh = Color(0xFFEEEEEE),
            surfaceContainerHighest = Color(0xFFE6E6E6),
            surfaceVariant = Color(0xFFEAEAEA),
            onSurfaceVariant = Color(0xFF262626),
            outlineVariant = Color(0xFFD0D0D0),
        )
    }
}

// ═══ State Collection Helpers ═══

/**
 * Collects a [StateFlow] only while [active] is `true`, avoiding lifecycle-observer and coroutine
 * churn for parked/off-screen UI layers while syncing the latest snapshot on reactivation.
 */
@Composable
internal fun <T> StateFlow<T>.collectWhenActive(active: Boolean): State<T> {
    val state = remember(this) { mutableStateOf(value) }
    val wasActiveRef = remember(this) { booleanArrayOf(false) }
    if (!active) {
        wasActiveRef[0] = false
        return state
    }
    if (!wasActiveRef[0]) {
        wasActiveRef[0] = true
        val latest = value
        if (state.value != latest) {
            state.value = latest
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(this, lifecycleOwner) {
        if (state.value != value) {
            state.value = value
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            collect { state.value = it }
        }
    }
    return state
}

/**
 * Projects a [StateFlow] into [R] and collects distinct updates only while [active] is `true`,
 * computing [mapper] synchronously for initial composition and reactivation.
 */
@Composable
internal fun <T, R> StateFlow<T>.collectMappedWhenActive(
    active: Boolean,
    mapper: (T) -> R,
): State<R> {
    val state = remember(this, mapper) { mutableStateOf(mapper(value)) }
    val wasActiveRef = remember(this, mapper) { booleanArrayOf(false) }
    if (!active) {
        wasActiveRef[0] = false
        return state
    }
    if (!wasActiveRef[0]) {
        wasActiveRef[0] = true
        val latest = mapper(value)
        if (state.value != latest) {
            state.value = latest
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(this, mapper, lifecycleOwner) {
        val currentMapped = mapper(value)
        if (state.value != currentMapped) {
            state.value = currentMapped
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            this@collectMappedWhenActive
                .map(mapper)
                .distinctUntilChanged()
                .collect { state.value = it }
        }
    }
    return state
}

@Composable
internal fun <T> Flow<T>.collectWhenActive(
    active: Boolean,
    initialValue: T,
): State<T> {
    val state = remember(this) { mutableStateOf(initialValue) }
    if (!active) return state

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(this, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            collect { state.value = it }
        }
    }
    return state
}

internal fun Modifier.skipLayoutWhenHidden(isVisible: Boolean): Modifier = layout { measurable, constraints ->
    if (!isVisible) {
        layout(0, 0) {}
    } else {
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            placeable.placeRelative(0, 0)
        }
    }
}
