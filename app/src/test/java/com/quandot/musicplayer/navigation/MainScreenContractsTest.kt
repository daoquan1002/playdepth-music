/** MainScreenContractsTest — Unit tests for MainScreen navigation policies, detail stack reconciliation, saver, and HUD contracts. */
package com.quandot.musicplayer.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.core.audio.UsbDacState
import com.quandot.musicplayer.core.audio.UsbDacStatus

// ═══ Unit Tests ═══

class MainScreenContractsTest {

    @Test
    fun resolveEffectiveNowPlayingOpen_requiresBothFlagAndSong() {
        assertTrue(resolveEffectiveNowPlayingOpen(showNowPlayingSheet = true, hasCurrentSong = true))
        assertFalse(resolveEffectiveNowPlayingOpen(showNowPlayingSheet = true, hasCurrentSong = false))
        assertFalse(resolveEffectiveNowPlayingOpen(showNowPlayingSheet = false, hasCurrentSong = true))
        assertFalse(resolveEffectiveNowPlayingOpen(showNowPlayingSheet = false, hasCurrentSong = false))
    }

    @Test
    fun shouldDelayMissingSongCollapse_delaysOnlyColdStartRestore() {
        assertTrue(shouldDelayMissingSongCollapse(showNowPlayingSheet = true, hasEverSeenSong = false))
        assertFalse(shouldDelayMissingSongCollapse(showNowPlayingSheet = true, hasEverSeenSong = true))
        assertFalse(shouldDelayMissingSongCollapse(showNowPlayingSheet = false, hasEverSeenSong = false))
        assertFalse(shouldDelayMissingSongCollapse(showNowPlayingSheet = false, hasEverSeenSong = true))
    }

    @Test
    fun shouldHideBaseLayer_hidesWhenEitherNowPlayingOrSecondaryCovers() {
        assertFalse(shouldHideBaseLayer(nowPlayingCovers = false, hasActiveSecondaryOverlay = false, secondaryFullyCovering = false))
        assertFalse(shouldHideBaseLayer(nowPlayingCovers = false, hasActiveSecondaryOverlay = true, secondaryFullyCovering = false))
        assertFalse(shouldHideBaseLayer(nowPlayingCovers = false, hasActiveSecondaryOverlay = false, secondaryFullyCovering = true))
        assertTrue(shouldHideBaseLayer(nowPlayingCovers = true, hasActiveSecondaryOverlay = false, secondaryFullyCovering = false))
        assertTrue(shouldHideBaseLayer(nowPlayingCovers = false, hasActiveSecondaryOverlay = true, secondaryFullyCovering = true))
    }

    @Test
    fun resolveAudioRouteOverlay_prioritizesUsbDacThenBluetoothThenNull() {
        assertEquals(
            SecondaryOverlay.USB_DAC_STATS,
            resolveAudioRouteOverlay(isUsbDacDirectReady = true, isBluetoothOutputActive = true),
        )
        assertEquals(
            SecondaryOverlay.USB_DAC_STATS,
            resolveAudioRouteOverlay(isUsbDacDirectReady = true, isBluetoothOutputActive = false),
        )
        assertEquals(
            SecondaryOverlay.BLUETOOTH_AUDIO,
            resolveAudioRouteOverlay(isUsbDacDirectReady = false, isBluetoothOutputActive = true),
        )
        assertNull(resolveAudioRouteOverlay(isUsbDacDirectReady = false, isBluetoothOutputActive = false))
    }

    @Test
    fun isUsbDacStatusReady_acceptsOnlyActiveConnectedStates() {
        assertTrue(isUsbDacStatusReady(UsbDacStatus.READY))
        assertTrue(isUsbDacStatusReady(UsbDacStatus.PAUSED))
        assertTrue(isUsbDacStatusReady(UsbDacStatus.STREAMING))
        assertFalse(isUsbDacStatusReady(UsbDacStatus.DISCONNECTED))
        assertFalse(isUsbDacStatusReady(UsbDacStatus.PERMISSION_REQUIRED))
        assertFalse(isUsbDacStatusReady(UsbDacStatus.ERROR))
    }

    @Test
    fun toVolumeHudSnapshot_computesMuteAndReadyState() {
        val active = UsbDacState(
            status = UsbDacStatus.STREAMING,
            volumeHudTick = 7L,
            volumeStep = 20,
            maxVolumeSteps = 60,
            isMuted = false,
        ).toVolumeHudSnapshot()
        assertEquals(7L, active.volumeHudTick)
        assertEquals(20, active.volumeStep)
        assertEquals(60, active.maxVolumeSteps)
        assertFalse(active.isMuted)
        assertTrue(active.isDacReady)

        val zeroStep = UsbDacState(
            status = UsbDacStatus.DISCONNECTED,
            volumeStep = 0,
            maxVolumeSteps = 60,
            isMuted = false,
        ).toVolumeHudSnapshot()
        assertTrue(zeroStep.isMuted)
        assertFalse(zeroStep.isDacReady)
    }

    @Test
    fun pushDetailStackEntry_ignoresConsecutiveDuplicateAtTop() {
        val initial = listOf(DetailStackEntry(uid = 1, route = DetailRoute.Album(42L)))
        val unchanged = pushDetailStackEntry(
            stack = initial,
            route = DetailRoute.Album(42L),
            uid = 2,
            skipEnterAnimation = false,
        )
        assertEquals(initial, unchanged)
    }

    @Test
    fun pushDetailStackEntry_deduplicatesCyclesAndPromotesRouteToTop() {
        val stack = listOf(
            DetailStackEntry(uid = 1, route = DetailRoute.Album(10L)),
            DetailStackEntry(uid = 2, route = DetailRoute.Artist("Daft Punk")),
        )
        val promoted = pushDetailStackEntry(
            stack = stack,
            route = DetailRoute.Album(10L),
            uid = 3,
            skipEnterAnimation = true,
        )
        assertEquals(2, promoted.size)
        assertEquals(DetailRoute.Artist("Daft Punk"), promoted[0].route)
        assertEquals(2, promoted[0].uid)
        assertEquals(DetailRoute.Album(10L), promoted[1].route)
        assertEquals(3, promoted[1].uid)
        assertTrue(promoted[1].skipEnterAnimation)
    }

    @Test
    fun pushDetailStackEntry_capsDepthAtMaxLimit() {
        var stack = emptyList<DetailStackEntry>()
        for (i in 1..20) {
            stack = pushDetailStackEntry(
                stack = stack,
                route = DetailRoute.Album(i.toLong()),
                uid = i,
                skipEnterAnimation = false,
                maxDepth = 16,
            )
        }
        assertEquals(16, stack.size)
        assertEquals(5, stack.first().uid)
        assertEquals(20, stack.last().uid)
    }

    @Test
    fun reconcileDetailDisplayEntries_preservesExitingOrderAndAddsNewWithoutDuplicates() {
        val e1 = DetailStackEntry(uid = 1, route = DetailRoute.Album(1L))
        val e2 = DetailStackEntry(uid = 2, route = DetailRoute.Artist("A"))
        val e3 = DetailStackEntry(uid = 3, route = DetailRoute.Album(1L))

        val reconciled = reconcileDetailDisplayEntries(
            mountedEntries = listOf(e1, e2),
            activeStack = listOf(e2, e3),
        )
        assertEquals(listOf(e1, e2, e3), reconciled)
    }

    @Test
    fun encodeAndDecodeDetailStackEntry_roundTripsAllRoutesIncludingSpecialCharacters() {
        val entries = listOf(
            DetailStackEntry(uid = 1, route = DetailRoute.Album(9876543210L)),
            DetailStackEntry(uid = 2, route = DetailRoute.Artist("AC:DC | Live: 1991")),
            DetailStackEntry(uid = 3, route = DetailRoute.Folder("/storage/emulated/0/Music/Hi:Res|FLAC")),
            DetailStackEntry(uid = 4, route = DetailRoute.Genre("Rock:Prog|Classic")),
            DetailStackEntry(uid = 5, route = DetailRoute.Year(1999)),
            DetailStackEntry(uid = 6, route = DetailRoute.Playlist(42L)),
        )
        entries.forEach { original ->
            val encoded = encodeDetailStackEntry(original)
            val decoded = decodeDetailStackEntry(encoded)
            assertEquals(original, decoded)
        }
        assertNull(decodeDetailStackEntry(""))
        assertNull(decodeDetailStackEntry("bad"))
        assertNull(decodeDetailStackEntry("abc|album:1"))
        assertNull(decodeDetailStackEntry("1|album:not_a_number"))
        assertNull(decodeDetailStackEntry("1|unknown:foo"))
        assertNull(decodeDetailStackEntry("1|nocolon"))
    }

    @Test
    fun overlayZIndexHierarchy_keepsSecondaryOverlaysAndVolumeHudAboveNowPlaying() {
        assertTrue(Z_INDEX_HIDDEN_PREWARM < Z_INDEX_BASE_LAYER)
        assertTrue(Z_INDEX_BASE_LAYER < Z_INDEX_NOW_PLAYING_SCRIM)
        assertTrue(Z_INDEX_NOW_PLAYING_SCRIM < Z_INDEX_NOW_PLAYING_SHEET)
        assertTrue(Z_INDEX_NOW_PLAYING_SHEET < Z_INDEX_SECONDARY_OVERLAY)
        assertTrue(Z_INDEX_SECONDARY_OVERLAY < Z_INDEX_VOLUME_HUD)
    }
}
