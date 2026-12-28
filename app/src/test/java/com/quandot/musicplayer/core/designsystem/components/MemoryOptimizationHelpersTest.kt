/** MemoryOptimizationHelpersTest — Unit tests for UI-hidden L1 trim, resource downsampling, and backdrop cache sizing. */
package com.quandot.musicplayer.core.designsystem.components

import com.quandot.musicplayer.core.artwork.L1_MIN_CACHE_KB
import com.quandot.musicplayer.core.artwork.computeUiHiddenL1TargetKb
import org.junit.Assert.assertEquals
import org.junit.Test

// ═══ Unit Tests ═══
class MemoryOptimizationHelpersTest {

    @Test
    fun computeUiHiddenL1TargetKb_trimsLargeCacheToQuarter() {
        assertEquals(16 * 1024, computeUiHiddenL1TargetKb(64 * 1024))
        assertEquals(12 * 1024, computeUiHiddenL1TargetKb(48 * 1024))
    }

    @Test
    fun computeUiHiddenL1TargetKb_respectsMinimumFloor() {
        assertEquals(L1_MIN_CACHE_KB, computeUiHiddenL1TargetKb(20 * 1024))
        assertEquals(L1_MIN_CACHE_KB, computeUiHiddenL1TargetKb(L1_MIN_CACHE_KB))
        assertEquals(4 * 1024, computeUiHiddenL1TargetKb(4 * 1024))
        assertEquals(0, computeUiHiddenL1TargetKb(0))
    }

    @Test
    fun computeResourceInSampleSize_downsamplesWithoutGoingBelowTarget() {
        assertEquals(2, computeResourceInSampleSize(srcWidth = 512, srcHeight = 512, reqMaxPx = 132))
        assertEquals(2, computeResourceInSampleSize(srcWidth = 460, srcHeight = 460, reqMaxPx = 144))
        assertEquals(2, computeResourceInSampleSize(srcWidth = 432, srcHeight = 432, reqMaxPx = 204))
        assertEquals(1, computeResourceInSampleSize(srcWidth = 512, srcHeight = 512, reqMaxPx = 264))
        assertEquals(1, computeResourceInSampleSize(srcWidth = 128, srcHeight = 128, reqMaxPx = 256))
    }

    @Test
    fun quantizeResourceSizeBucketPx_roundsUpToStep() {
        assertEquals(0, quantizeResourceSizeBucketPx(0))
        assertEquals(192, quantizeResourceSizeBucketPx(132))
        assertEquals(192, quantizeResourceSizeBucketPx(144))
        assertEquals(256, quantizeResourceSizeBucketPx(204))
    }

    @Test
    fun resolvePortraitBackdropMaxEntries_scalesForLowRam() {
        assertEquals(PortraitBackdropBitmapCache.DEFAULT_MAX_ENTRIES, resolvePortraitBackdropMaxEntries(false))
        assertEquals(PortraitBackdropBitmapCache.LOW_RAM_MAX_ENTRIES, resolvePortraitBackdropMaxEntries(true))
    }
}
