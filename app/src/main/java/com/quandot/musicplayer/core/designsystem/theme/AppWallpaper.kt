/**
 * AppWallpaper — Shared CompositionLocal state and backdrop composables for custom app wallpapers.
 *
 * @remarks
 * Reads `transparency` inside `graphicsLayer` during the GPU draw phase and isolates `bitmap`
 * via `derivedStateOf` so live transparency slider drags never recompose backgrounded screens.
 * Full-screen slide-over pages use [AppWallpaperSurface] to keep an opaque `surface` base under
 * the wallpaper so underlying routes never bleed through during transitions.
 *
 * @see SettingsPreferencesRepository
 */
package com.quandot.musicplayer.core.designsystem.theme

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale

// Internal modules
import com.quandot.musicplayer.core.database.SettingsPreferencesRepository

// ═══ State & CompositionLocal ═══
@Immutable
data class AppWallpaperState(
    val enabled: Boolean = false,
    val filePath: String? = null,
    val bitmap: ImageBitmap? = null,
    val transparency: Float = SettingsPreferencesRepository.DEFAULT_APP_WALLPAPER_TRANSPARENCY
) {
    val hasWallpaper: Boolean
        get() = !filePath.isNullOrBlank() && bitmap != null

    companion object {
        val EMPTY = AppWallpaperState()
    }
}

val LocalAppWallpaperState = staticCompositionLocalOf<State<AppWallpaperState>> {
    mutableStateOf(AppWallpaperState.EMPTY)
}

// ═══ Public Composables ═══
/**
 * Renders the user-selected wallpaper image cropped to fill bounds with draw-phase alpha blending.
 */
@Composable
fun AppWallpaperBackdrop(
    modifier: Modifier = Modifier
) {
    val stateHolder = LocalAppWallpaperState.current
    val activeBitmap by remember(stateHolder) {
        derivedStateOf {
            val state = stateHolder.value
            if (state.enabled) state.bitmap else null
        }
    }
    val bitmap = activeBitmap ?: return
    Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.graphicsLayer {
            alpha = (1f - stateHolder.value.transparency).coerceIn(0f, 1f)
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }
    )
}

/**
 * Opaque Material 3 surface layered with [AppWallpaperBackdrop] behind [content].
 */
@Composable
fun AppWallpaperSurface(
    modifier: Modifier = Modifier,
    baseColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable BoxScope.() -> Unit
) {
    // Plain drawBehind Box avoids Material Surface's full-screen RenderNode clip wrapper
    Box(
        modifier = modifier.drawBehind {
            drawRect(color = baseColor)
        }
    ) {
        AppWallpaperBackdrop(modifier = Modifier.fillMaxSize())
        content()
    }
}
