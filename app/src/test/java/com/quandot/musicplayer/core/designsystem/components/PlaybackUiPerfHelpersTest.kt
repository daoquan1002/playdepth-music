/** PlaybackUiPerfHelpersTest — Unit tests for pure UI rendering & cache performance helpers. */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.audio.NOTIFICATION_ARTWORK_LOW_RAM_SIZE_PX
import com.quandot.musicplayer.core.audio.NOTIFICATION_ARTWORK_SIZE_PX
import com.quandot.musicplayer.core.audio.NOTIFICATION_BITMAP_CACHE_MAX_ENTRIES
import com.quandot.musicplayer.core.audio.resolveNotificationArtworkSizePx
import com.quandot.musicplayer.core.bluetooth.model.BluetoothAudioSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BluetoothAudioUiState
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BtCodecType
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.feature.nowplaying.ui.components.SLEEP_TIMER_END_OF_TRACK
import com.quandot.musicplayer.feature.nowplaying.ui.components.SleepTimerButtonDisplay
import com.quandot.musicplayer.feature.nowplaying.ui.components.formatSleepButtonCountdown
import com.quandot.musicplayer.feature.nowplaying.ui.components.formatSleepCountdown
import com.quandot.musicplayer.feature.nowplaying.ui.components.resolveQuickSleepTimerTargetFormatted
import com.quandot.musicplayer.feature.nowplaying.ui.components.resolveSleepTimerButtonDisplay
import com.quandot.musicplayer.navigation.shouldSyncHudVolumeSlider

// ═══ Unit Tests ═══
class PlaybackUiPerfHelpersTest {

    @Test
    fun emptyCoverFallbackHelpers_matchCobaltAndGoldDrawablesAndPlaceholders() {
        assertEquals(R.drawable.ic_cover_empty, resolveEmptyCoverDrawableRes(AppColorTheme.COBALT))
        assertEquals(R.drawable.ic_cover_empty_light, resolveEmptyCoverDrawableRes(AppColorTheme.GOLD))
        assertEquals(R.drawable.ic_cover_empty_mono, resolveEmptyCoverDrawableRes(AppColorTheme.MONET))

        val cobaltPlaceholder = resolveEmptyCoverPlaceholderColor(AppColorTheme.COBALT)
        val goldPlaceholder = resolveEmptyCoverPlaceholderColor(AppColorTheme.GOLD)
        val monetSeedColor = Color(0xFF4F378B)
        val monetPlaceholder = resolveEmptyCoverPlaceholderColor(AppColorTheme.MONET, monetSeedColor)
        assertNotEquals(cobaltPlaceholder, goldPlaceholder)
        assertEquals(monetSeedColor, monetPlaceholder)
        assertEquals(1f, cobaltPlaceholder.alpha, 0.001f)
        assertEquals(1f, goldPlaceholder.alpha, 0.001f)
        assertEquals(512, EMPTY_COVER_RASTER_SIZE_PX)
    }

    @Test
    fun computeEqualizerBarFraction_oscillatesSmoothlyBetweenBounds() {
        val atZero = computeEqualizerBarFraction(elapsedSec = 0f, halfPeriodSec = 0.5f, from = 0.2f, to = 0.9f)
        val atMid = computeEqualizerBarFraction(elapsedSec = 0.25f, halfPeriodSec = 0.5f, from = 0.2f, to = 0.9f)
        val atPeak = computeEqualizerBarFraction(elapsedSec = 0.5f, halfPeriodSec = 0.5f, from = 0.2f, to = 0.9f)
        val atReturn = computeEqualizerBarFraction(elapsedSec = 1.0f, halfPeriodSec = 0.5f, from = 0.2f, to = 0.9f)

        assertEquals(0.2f, atZero, 0.001f)
        assertEquals(0.55f, atMid, 0.01f)
        assertEquals(0.9f, atPeak, 0.001f)
        assertEquals(0.2f, atReturn, 0.001f)
    }

    @Test
    fun miniPlayerProgressAlphaTarget_showsOnlyWhenPlayingOrRewindingWithSong() {
        assertEquals(1f, resolveMiniPlayerProgressAlphaTarget(hasSong = true, isPlaying = true), 0.0001f)
        assertEquals(1f, resolveMiniPlayerProgressAlphaTarget(hasSong = true, isPlaying = false, isRewinding = true), 0.0001f)
        assertEquals(0f, resolveMiniPlayerProgressAlphaTarget(hasSong = true, isPlaying = false, isRewinding = false), 0.0001f)
        assertEquals(0f, resolveMiniPlayerProgressAlphaTarget(hasSong = false, isPlaying = true), 0.0001f)
        assertEquals(0f, resolveMiniPlayerProgressAlphaTarget(hasSong = false, isPlaying = false), 0.0001f)
    }

    @Test
    fun notificationArtworkBudget_staysCrispAndBoundedAcrossRamTiers() {
        assertTrue(NOTIFICATION_ARTWORK_SIZE_PX <= ArtResolutionBucket.HIGH_RES.maxSizePx)
        assertTrue(NOTIFICATION_ARTWORK_LOW_RAM_SIZE_PX <= ArtResolutionBucket.CARD.maxSizePx)
        assertEquals(768, resolveNotificationArtworkSizePx(isLowRamDevice = false))
        assertEquals(512, resolveNotificationArtworkSizePx(isLowRamDevice = true))
        assertEquals(2, NOTIFICATION_BITMAP_CACHE_MAX_ENTRIES)
    }

    @Test
    fun lyricDocument_cachedFlagsMatchContentAcrossRepeatedReads() {
        val synced = LyricDocument(
            lines = listOf(
                LyricLine(startMs = 0L, endMs = 2_000L, text = "Line 1", romanization = "Rom 1"),
                LyricLine(startMs = 2_000L, endMs = 4_000L, text = "Line 2", translation = "Trans 2"),
            ),
            source = LyricSource.EMBEDDED,
            isWordSynced = false,
        )
        assertTrue(synced.isSynced)
        assertTrue(synced.isSynced)
        assertTrue(synced.hasAnyTransliteration)
        assertTrue(synced.hasAnyTranslation)

        val staticDoc = LyricDocument(
            lines = listOf(
                LyricLine(startMs = 0L, endMs = 0L, text = "Plain 1"),
                LyricLine(startMs = 0L, endMs = 0L, text = "Plain 2"),
            ),
            source = LyricSource.EMBEDDED,
            isWordSynced = false,
        )
        assertFalse(staticDoc.isSynced)
        assertFalse(staticDoc.hasAnyTransliteration)
        assertFalse(staticDoc.hasAnyTranslation)
    }

    @Test
    fun hudVolumeSlider_suppressesBounceDuringSettleWindowAndResumesOnTargetOrExpiry() {
        assertFalse(
            shouldSyncHudVolumeSlider(
                isDragged = false,
                sliderValue = 20f,
                incomingVolume = 10f,
                pendingSettleTarget = 20f,
                nowElapsedMs = 1_100L,
                pendingSettleDeadlineMs = 1_250L,
            ),
        )
        assertTrue(
            shouldSyncHudVolumeSlider(
                isDragged = false,
                sliderValue = 20.2f,
                incomingVolume = 20f,
                pendingSettleTarget = 20f,
                nowElapsedMs = 1_100L,
                pendingSettleDeadlineMs = 1_250L,
            ),
        )
        assertTrue(
            shouldSyncHudVolumeSlider(
                isDragged = false,
                sliderValue = 20f,
                incomingVolume = 18f,
                pendingSettleTarget = 20f,
                nowElapsedMs = 1_250L,
                pendingSettleDeadlineMs = 1_250L,
            ),
        )
    }

    @Test
    fun bluetoothBadgeAndSleepTimerHelpers_projectLabelAndQuickTargetCleanly() {
        val unknownCfg = BluetoothAudioUiState(
            snapshot = BluetoothAudioSnapshot(
                currentConfig = BluetoothCodecConfigSnapshot(codecType = BtCodecType.UNKNOWN, extendedCodecName = null),
            ),
        )
        assertNull(resolveBluetoothBadgeLabel(unknownCfg))

        val lhdcCfg = BluetoothAudioUiState(
            snapshot = BluetoothAudioSnapshot(
                currentConfig = BluetoothCodecConfigSnapshot(codecType = BtCodecType.LDAC, extendedCodecName = "LHDC-V"),
            ),
        )
        assertEquals("LHDC-V", resolveBluetoothBadgeLabel(lhdcCfg))

        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 23)
            set(java.util.Calendar.MINUTE, 50)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        assertEquals("00:05", resolveQuickSleepTimerTargetFormatted(minutes = 15, nowMs = cal.timeInMillis))
    }

    @Test
    fun sleepTimerButtonDisplay_hidesHourCountdownAndShowsMmSsBelowOneHour() {
        assertEquals("1:00:00", formatSleepCountdown(3_600L))
        assertEquals("59:59", formatSleepCountdown(3_599L))

        assertNull(formatSleepButtonCountdown(0L))
        assertNull(formatSleepButtonCountdown(3_600L))
        assertNull(formatSleepButtonCountdown(7_265L))
        assertEquals("59:59", formatSleepButtonCountdown(3_599L))
        assertEquals("00:01", formatSleepButtonCountdown(1L))

        assertEquals(
            SleepTimerButtonDisplay(isActive = false, countdownLabel = null),
            resolveSleepTimerButtonDisplay(activeMinutes = 0, remainingSec = 0L),
        )
        assertEquals(
            SleepTimerButtonDisplay(isActive = true, countdownLabel = null),
            resolveSleepTimerButtonDisplay(activeMinutes = SLEEP_TIMER_END_OF_TRACK, remainingSec = 0L),
        )
        assertEquals(
            SleepTimerButtonDisplay(isActive = true, countdownLabel = null),
            resolveSleepTimerButtonDisplay(activeMinutes = 90, remainingSec = 5_400L),
        )
        assertEquals(
            SleepTimerButtonDisplay(isActive = true, countdownLabel = null),
            resolveSleepTimerButtonDisplay(activeMinutes = 60, remainingSec = 3_600L),
        )
        assertEquals(
            SleepTimerButtonDisplay(isActive = true, countdownLabel = "59:59"),
            resolveSleepTimerButtonDisplay(activeMinutes = 60, remainingSec = 3_599L),
        )
        assertEquals(
            SleepTimerButtonDisplay(isActive = true, countdownLabel = "09:05"),
            resolveSleepTimerButtonDisplay(activeMinutes = 10, remainingSec = 545L),
        )
    }
}
