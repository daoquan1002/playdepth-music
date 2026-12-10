/**
 * NowPlayingTabletState — Tablet stage navigation modes, landscape hero ink colors, and HUD constants.
 *
 * @remarks
 * Defines stage display modes ([TabletStageMode]) for tablet/landscape split layouts and encapsulates
 * contrast-adjusted hero ink colors ([LandscapeHeroInk]) and HUD container styles ([LandscapeHudColors]).
 *
 * @see NowPlayingTabletLayout
 * @see TabletLandscapeNowPlaying
 */
package com.quandot.musicplayer.feature.nowplaying.ui

// External SDK / Jetpack / third-party libraries
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette

// ═══ Layout & Animation Constants ═══
internal const val TABLET_HUD_AUTO_HIDE_MS: Long = 5_000L
internal const val TABLET_MARQUEE_REPEAT_DELAY_MS: Int = 2000
internal const val TABLET_MARQUEE_INITIAL_DELAY_MS: Int = 1200
internal const val LANDSCAPE_OFFSCREEN_TRANSLATION_PX: Float = 100_000f
internal const val LANDSCAPE_GLIDE_EPSILON: Float = 0.001f
internal const val LANDSCAPE_MOUNT_PROGRESS_GATE: Float = 0.90f

// ═══ Stage Mode & Color Models ═══

/**
 * Display modes for the right-hand panel in tablet landscape player layouts.
 */
internal enum class TabletStageMode {
    FOCUS,
    LYRICS,
    QUEUE
}

/**
 * Primary and secondary text ink colors calculated for the tablet landscape hero artwork card.
 */
@Immutable
internal data class LandscapeHeroInk(
    val focusPrimary: Color,
    val focusSecondary: Color,
)

/**
 * Container and border colors for the floating tablet landscape HUD bar.
 */
internal data class LandscapeHudColors(
    val containerColor: Color,
    val borderColor: Color,
    val palette: NowPlayingPalette,
)
