/** MotionTokensTest — Unit tests for MotionTokens sanitizers, render tiers, M3Motion specs, and parallax math. */
package com.quandot.musicplayer.core.designsystem.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Tests ═══
class MotionTokensTest {

    @Test
    fun `sanitizeAnimatorScale clamps negatives and guards non-finite values`() {
        assertEquals(1f, sanitizeAnimatorScale(1f), 0f)
        assertEquals(0.5f, sanitizeAnimatorScale(0.5f), 0f)
        assertEquals(0f, sanitizeAnimatorScale(0f), 0f)
        assertEquals(0f, sanitizeAnimatorScale(-2.5f), 0f)
        assertEquals(1f, sanitizeAnimatorScale(Float.NaN), 0f)
        assertEquals(1f, sanitizeAnimatorScale(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, sanitizeAnimatorScale(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun `MotionConfig enables animations only above threshold and survives NaN`() {
        assertTrue(MotionConfig(1f).animationsEnabled)
        assertTrue(MotionConfig(0.05f).animationsEnabled)
        assertFalse(MotionConfig(0f).animationsEnabled)
        assertFalse(MotionConfig(0.001f).animationsEnabled)
        assertFalse(MotionConfig(-1f).animationsEnabled)
        assertTrue(MotionConfig(Float.NaN).animationsEnabled)
    }

    @Test
    fun `sanitizeUnitProgress bounds range and replaces non-finite with fallback`() {
        assertEquals(0f, sanitizeUnitProgress(-0.5f), 0f)
        assertEquals(0.42f, sanitizeUnitProgress(0.42f), 0f)
        assertEquals(1f, sanitizeUnitProgress(2.5f), 0f)
        assertEquals(0f, sanitizeUnitProgress(Float.NaN), 0f)
        assertEquals(0.88f, sanitizeUnitProgress(Float.NaN, fallback = 0.88f), 0f)
        assertEquals(0.92f, sanitizeUnitProgress(Float.POSITIVE_INFINITY, fallback = 0.92f), 0f)
    }

    @Test
    fun `UiRenderCapabilities resolves alpha per tier and clamps invalid alpha`() {
        val base = Color.White

        val lowRam = UiRenderCapabilities(supportsHardwareBlur = true, isLowRamDevice = true)
        assertEquals(base.copy(alpha = 0.96f), lowRam.translucentSurfaceColor(base, isLightSurface = true))
        assertEquals(base.copy(alpha = 0.94f), lowRam.translucentSurfaceColor(base, isLightSurface = false))

        val blurCapable = UiRenderCapabilities(supportsHardwareBlur = true, isLowRamDevice = false)
        assertEquals(base.copy(alpha = 0.90f), blurCapable.translucentSurfaceColor(base, lightAlpha = 0.90f, isLightSurface = true))
        assertEquals(base.copy(alpha = 0.85f), blurCapable.translucentSurfaceColor(base, darkAlpha = 0.85f, isLightSurface = false))
        assertEquals(base.copy(alpha = 0.92f), blurCapable.translucentSurfaceColor(base, lightAlpha = Float.NaN, isLightSurface = true))
        assertEquals(base.copy(alpha = 1f), blurCapable.translucentSurfaceColor(base, darkAlpha = 5f, isLightSurface = false))

        val fallback = UiRenderCapabilities(supportsHardwareBlur = false, isLowRamDevice = false)
        assertEquals(base.copy(alpha = 0.95f), fallback.translucentSurfaceColor(base, lightAlpha = 0.92f, isLightSurface = true))
        assertEquals(base.copy(alpha = 0.97f), fallback.translucentSurfaceColor(base, lightAlpha = 0.96f, isLightSurface = true))
        assertEquals(base.copy(alpha = 0.92f), fallback.translucentSurfaceColor(base, darkAlpha = 0.88f, isLightSurface = false))
        assertEquals(base.copy(alpha = 0.95f), fallback.translucentSurfaceColor(base, darkAlpha = 0.94f, isLightSurface = false))
    }

    @Test
    fun `M3Motion easings honor Material 3 endpoints and distinct curves`() {
        val easings = listOf(
            M3Motion.EmphasizedDecelerate,
            M3Motion.EmphasizedAccelerate,
            M3Motion.Standard,
            M3Motion.StandardDecelerate,
            M3Motion.StandardAccelerate,
        )
        easings.forEach { easing ->
            assertEquals(0f, easing.transform(0f), 0.001f)
            assertEquals(1f, easing.transform(1f), 0.001f)
        }
        assertTrue(M3Motion.EmphasizedDecelerate.transform(0.25f) > M3Motion.EmphasizedAccelerate.transform(0.25f))
        assertTrue(M3Motion.StandardDecelerate.transform(0.25f) > M3Motion.StandardAccelerate.transform(0.25f))
    }

    @Test
    fun `M3Motion specs reuse cached singletons and snap when disabled or non-positive`() {
        val spatialA = M3Motion.spatialSpring<Float>()
        val spatialB = M3Motion.spatialSpring<Float>()
        assertTrue(spatialA is SpringSpec)
        assertSame(spatialA, spatialB)

        val snappyA = M3Motion.snappySpring<Float>()
        val snappyB = M3Motion.snappySpring<Float>()
        assertTrue(snappyA is SpringSpec)
        assertSame(snappyA, snappyB)

        val disabledSpatial = M3Motion.spatialSpring<Float>(enabled = false)
        val disabledTween = M3Motion.effectTween<Float>(durationMillis = 200, enabled = false)
        val zeroTween = M3Motion.effectTween<Float>(durationMillis = 0)
        val negativeTween = M3Motion.effectTween<Float>(durationMillis = -50)
        assertTrue(disabledSpatial is SnapSpec)
        assertSame(disabledSpatial, disabledTween)
        assertSame(disabledSpatial, zeroTween)
        assertSame(disabledSpatial, negativeTween)

        val validTween = M3Motion.effectTween<Float>(durationMillis = 150, delayMillis = -10)
        assertTrue(validTween is TweenSpec)

        assertSame(M3Motion.simpleFadeIn(), M3Motion.simpleFadeIn(M3Motion.SIMPLE_ENTER_MS))
        assertSame(M3Motion.simpleFadeOut(), M3Motion.simpleFadeOut(M3Motion.SIMPLE_EXIT_MS))
        assertSame(M3Motion.hudEnter(), M3Motion.simpleFadeIn(110))
        assertSame(M3Motion.hudExit(), M3Motion.simpleFadeOut(85))
        assertEquals(EnterTransition.None, M3Motion.simpleFadeIn(enabled = false))
        assertEquals(EnterTransition.None, M3Motion.simpleFadeIn(durationMillis = 0))
        assertEquals(ExitTransition.None, M3Motion.simpleFadeOut(enabled = false))
        assertEquals(ExitTransition.None, M3Motion.hudExit(enabled = false))
        assertSame(M3Motion.unclippedSizeTransform(true), M3Motion.unclippedSizeTransform(true))
        assertSame(M3Motion.unclippedSizeTransform(false), M3Motion.unclippedSizeTransform(false))
        assertSame(M3Motion.searchHeaderTransform(true), M3Motion.searchHeaderTransform(true))
        assertSame(M3Motion.searchHeaderTransform(false), M3Motion.searchHeaderTransform(false))
        assertSame(M3Motion.expandableEnter(true), M3Motion.expandableEnter(true))
        assertEquals(EnterTransition.None, M3Motion.expandableEnter(false))
        assertSame(M3Motion.expandableExit(true), M3Motion.expandableExit(true))
        assertEquals(ExitTransition.None, M3Motion.expandableExit(false))
        assertSame(M3Motion.floatingPillEnter(true), M3Motion.floatingPillEnter(true))
        assertEquals(EnterTransition.None, M3Motion.floatingPillEnter(false))
        assertSame(M3Motion.floatingPillExit(true), M3Motion.floatingPillExit(true))
        assertEquals(ExitTransition.None, M3Motion.floatingPillExit(false))
    }

    @Test
    fun `ParallaxSlideOverState tracks coverage underlay relief and snapClosed`() = runBlocking {
        val closed = ParallaxSlideOverState(initialOpen = false)
        assertEquals(0f, closed.progress, 0f)
        assertFalse(closed.isFullyCovering)
        assertEquals(0f, closed.underlayProgress, 0f)

        val open = ParallaxSlideOverState(initialOpen = true)
        assertEquals(1f, open.progress, 0f)
        assertTrue(open.isFullyCovering)
        assertEquals(1f, open.underlayProgress, 0f)

        open.backState.progressAnim.snapTo(0.5f)
        assertFalse(open.isFullyCovering)
        assertEquals(0.675f, open.underlayProgress, 0.0001f)

        open.snapClosed()
        assertEquals(0f, open.progress, 0f)
        assertEquals(0f, open.backState.progress, 0f)
        assertFalse(open.isFullyCovering)
    }

    @Test
    fun `resolveUnderlayTranslationPx handles LTR RTL occlusion and NaN safely`() {
        assertEquals(0f, resolveUnderlayTranslationPx(progress = 0f, widthPx = 1000f, isRtl = false), 0f)
        assertEquals(0f, resolveUnderlayTranslationPx(progress = 0f, widthPx = 1000f, isRtl = true), 0f)
        assertEquals(-140f, resolveUnderlayTranslationPx(progress = 0.5f, widthPx = 1000f, isRtl = false), 0.01f)
        assertEquals(140f, resolveUnderlayTranslationPx(progress = 0.5f, widthPx = 1000f, isRtl = true), 0.01f)
        assertEquals(-100_000f, resolveUnderlayTranslationPx(progress = 1f, widthPx = 1000f, isRtl = false), 0f)
        assertEquals(100_000f, resolveUnderlayTranslationPx(progress = 1f, widthPx = 1000f, isRtl = true), 0f)
        assertEquals(0f, resolveUnderlayTranslationPx(progress = Float.NaN, widthPx = 1000f, isRtl = false), 0f)
    }

    @Test
    fun `resolveParallaxScrimAlpha skips closed and fully covered and relieves during predictive back`() {
        assertEquals(0f, resolveParallaxScrimAlpha(progress = 0f, backProgress = 0f, hasBack = true), 0f)
        assertEquals(0f, resolveParallaxScrimAlpha(progress = 1f, backProgress = 0f, hasBack = true), 0f)
        assertEquals(0f, resolveParallaxScrimAlpha(progress = 1f, backProgress = 0.4f, hasBack = false), 0f)
        assertEquals(0.11f, resolveParallaxScrimAlpha(progress = 0.5f, backProgress = 0f, hasBack = true), 0.0001f)
        assertEquals(0.132f, resolveParallaxScrimAlpha(progress = 1f, backProgress = 0.4f, hasBack = true), 0.0001f)
        assertEquals(0f, resolveParallaxScrimAlpha(progress = Float.NaN, backProgress = Float.NaN, hasBack = true), 0f)
    }

    @Test
    fun `shouldYieldFrameBeforeParallaxOpen yields only on cold open when animations enabled`() {
        assertTrue(shouldYieldFrameBeforeParallaxOpen(progressValue = 0f, animationsEnabled = true))
        assertTrue(shouldYieldFrameBeforeParallaxOpen(progressValue = 0.0005f, animationsEnabled = true))
        assertFalse(shouldYieldFrameBeforeParallaxOpen(progressValue = 0.25f, animationsEnabled = true))
        assertFalse(shouldYieldFrameBeforeParallaxOpen(progressValue = 0f, animationsEnabled = false))
    }
}
