/** AlbumColorPalette — Dedicated full-spectrum album color models and unified LRU cache. */
package com.quandot.musicplayer.core.designsystem.color

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.toArgb
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme

// ═══ Constants ═══
private const val ALBUM_PALETTE_CACHE_MAX_ENTRIES = 160

// ═══ Models ═══

/** Raw true-to-album color cluster measured in OKLab space. */
@Immutable
internal data class AlbumColorSwatch(
    val okLab: OkLabColor,
    val argb: Int,
    val population: Float,
    val chroma: Float,
    val lightness: Float,
)

/**
 * Dedicated 5-color luminous dark-stage palette for the audio-reactive fluid canvas.
 * Preserves true album subject hues on deep velvet bases and pure obsidian/silver neutrality
 * on monochrome or pure-white covers.
 */
@Immutable
internal data class FluidColorSet(
    val bg: OkLabColor,
    val primary: OkLabColor,
    val secondary: OkLabColor,
    val tertiary: OkLabColor,
    val accent: OkLabColor,
    val bgArgb: Int = okLabToArgb(bg),
    val primaryArgb: Int = okLabToArgb(primary),
    val secondaryArgb: Int = okLabToArgb(secondary),
    val tertiaryArgb: Int = okLabToArgb(tertiary),
    val accentArgb: Int = okLabToArgb(accent),
) {
    companion object {
        val DEFAULT = FluidColorSet(
            bg = clampOkLabToSrgb(OkLabColor(0.09f, 0f, 0f)),
            primary = clampOkLabToSrgb(OkLabColor(0.36f, 0f, 0f)),
            secondary = clampOkLabToSrgb(OkLabColor(0.27f, 0f, 0f)),
            tertiary = clampOkLabToSrgb(OkLabColor(0.32f, 0f, 0f)),
            accent = clampOkLabToSrgb(OkLabColor(0.48f, 0f, 0f)),
        )
    }
}

/**
 * Unified full-spectrum album color palette dedicated exclusively to UI backdrop blending,
 * audio-reactive dynamic backgrounds, and backdrop-contrast fallback resolution.
 */
internal data class AlbumBackdropColorPalette(
    val edges: ArtworkEdgePalette,
    val landscapeIsDarkAmbient: Boolean,
    val landscapeEdges: ArtworkEdgePalette,
    val fluid: FluidColorSet,
    val monet: MonetSchemeBundle,
    val dominantArgb: Int,
    val primaryColorArgb: Int,
    val secondaryColorArgb: Int?,
    val tertiaryColorArgb: Int?,
    val accentColorArgb: Int,
    val shadowColorArgb: Int,
    val highlightColorArgb: Int,
    val isAchromatic: Boolean,
    val swatches: List<AlbumColorSwatch>,
)

@Immutable
internal data class MonetFallbackPaletteSpec(
    val darkScheme: ColorScheme,
    val lightScheme: ColorScheme,
    val isDarkTheme: Boolean,
) {
    val activeScheme: ColorScheme get() = if (isDarkTheme) darkScheme else lightScheme
    val emptyBgArgb: Int get() = activeScheme.primaryContainer.toArgb()
    val emptyFgArgb: Int get() = activeScheme.onPrimaryContainer.toArgb()
    val signature: Int get() = (emptyBgArgb * 31) + emptyFgArgb
}

// ═══ Cache ═══

internal object AlbumColorPaletteCache {
    private val map = object : LinkedHashMap<String, AlbumBackdropColorPalette>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AlbumBackdropColorPalette>?): Boolean =
            size > ALBUM_PALETTE_CACHE_MAX_ENTRIES
    }

    fun get(key: String): AlbumBackdropColorPalette? = synchronized(map) { map[key] }

    fun put(key: String, value: AlbumBackdropColorPalette) {
        synchronized(map) { map[key] = value }
    }

    fun clearCache() {
        synchronized(map) { map.clear() }
    }
}

internal fun buildAlbumColorKey(
    cacheVersion: Long,
    albumKey: String,
    colorTheme: AppColorTheme,
    monetSignature: Int = 0,
): String = if ((colorTheme == AppColorTheme.MONET) && (monetSignature != 0)) {
    "${cacheVersion}_${colorTheme.prefValue}_${monetSignature}_$albumKey"
} else {
    "${cacheVersion}_${colorTheme.prefValue}_$albumKey"
}
