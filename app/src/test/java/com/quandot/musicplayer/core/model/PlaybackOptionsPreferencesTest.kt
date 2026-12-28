/**
 * PlaybackOptionsPreferencesTest — Unit tests for preference migration, bypass rules,
 * audio-focus decisions, keep-screen-on logic, next-album/folder queue advance, and headset taps.
 */
package com.quandot.musicplayer.core.model

import android.content.SharedPreferences
import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.core.audio.HeadsetButtonTapDetector
import com.quandot.musicplayer.core.audio.HeadsetTapAction

// ═══ Unit Tests ═══
class PlaybackOptionsPreferencesTest {

    @Test
    fun migrateLegacyIfNeeded_preservesTrueValuesAndRespectsExistingNewKeys() {
        val prefs = InMemorySharedPreferences().apply {
            edit()
                .putBoolean(LEGACY_PREF_AUTO_PLAY_HEADSET, true)
                .putBoolean(LEGACY_PREF_KEEP_SCREEN_ON_PLAYER, true)
                .apply()
        }

        val snapshot = PlaybackOptionsStore.loadSnapshot(prefs)
        assertEquals(AutoPlayConnectMode.ALL, snapshot.autoPlayConnectMode)
        assertEquals(KeepScreenOnMode.ALWAYS_IN_NOW_PLAYING, snapshot.keepScreenOnMode)
        assertEquals(AutoPlayConnectMode.ALL.name, prefs.getString(PREF_AUTO_PLAY_CONNECT_MODE, null))
        assertEquals(KeepScreenOnMode.ALWAYS_IN_NOW_PLAYING.name, prefs.getString(PREF_KEEP_SCREEN_ON_MODE, null))

        prefs.edit()
            .putString(PREF_AUTO_PLAY_CONNECT_MODE, AutoPlayConnectMode.WIRED_AND_USB.name)
            .putBoolean(LEGACY_PREF_AUTO_PLAY_HEADSET, false)
            .apply()
        val updated = PlaybackOptionsStore.loadSnapshot(prefs)
        assertEquals(AutoPlayConnectMode.WIRED_AND_USB, updated.autoPlayConnectMode)
    }

    @Test
    fun migrateLegacyIfNeeded_mapsFalseBooleansToOffDefaults() {
        val prefs = InMemorySharedPreferences().apply {
            edit()
                .putBoolean(LEGACY_PREF_AUTO_PLAY_HEADSET, false)
                .putBoolean(LEGACY_PREF_KEEP_SCREEN_ON_PLAYER, false)
                .apply()
        }

        val snapshot = PlaybackOptionsStore.loadSnapshot(prefs)
        assertEquals(AutoPlayConnectMode.OFF, snapshot.autoPlayConnectMode)
        assertEquals(KeepScreenOnMode.OFF, snapshot.keepScreenOnMode)
        assertTrue(snapshot.gaplessPlaybackEnabled)
        assertFalse(snapshot.fadeOnPlayPause)
        assertFalse(snapshot.skipSilenceEnabled)
        assertEquals(OnQueueEndMode.STOP, snapshot.onQueueEndMode)
        assertEquals(SessionRestoreMode.RESTORE_QUEUE_AND_POSITION, snapshot.sessionRestoreMode)
        assertEquals(TrackTapAction.PLAY_LIST, snapshot.trackTapAction)
        assertTrue(snapshot.headsetControlsEnabled)
        assertTrue(snapshot.pauseOnDisconnect)
        assertEquals(AudioFocusMode.DUCK_NOTIFICATIONS, snapshot.audioFocusMode)
    }

    @Test
    fun shouldBypassSignalEffects_enforcesBypassOnUsbDirectOrDsd() {
        assertFalse(shouldBypassSignalEffects(isUsbDirectReady = false, isDsdOrDopActive = false))
        assertTrue(shouldBypassSignalEffects(isUsbDirectReady = true, isDsdOrDopActive = false))
        assertTrue(shouldBypassSignalEffects(isUsbDirectReady = false, isDsdOrDopActive = true))
        assertTrue(shouldBypassSignalEffects(isUsbDirectReady = true, isDsdOrDopActive = true))
    }

    @Test
    fun shouldAutoPlayForConnectedDeviceTypes_matchesConfiguredScope() {
        assertFalse(shouldAutoPlayForConnectedDeviceTypes(AutoPlayConnectMode.OFF, hasWiredOrUsbDevice = true, hasBluetoothDevice = true))
        assertTrue(shouldAutoPlayForConnectedDeviceTypes(AutoPlayConnectMode.WIRED_AND_USB, hasWiredOrUsbDevice = true, hasBluetoothDevice = false))
        assertFalse(shouldAutoPlayForConnectedDeviceTypes(AutoPlayConnectMode.WIRED_AND_USB, hasWiredOrUsbDevice = false, hasBluetoothDevice = true))
        assertTrue(shouldAutoPlayForConnectedDeviceTypes(AutoPlayConnectMode.BLUETOOTH_ONLY, hasWiredOrUsbDevice = false, hasBluetoothDevice = true))
        assertFalse(shouldAutoPlayForConnectedDeviceTypes(AutoPlayConnectMode.BLUETOOTH_ONLY, hasWiredOrUsbDevice = true, hasBluetoothDevice = false))
        assertTrue(shouldAutoPlayForConnectedDeviceTypes(AutoPlayConnectMode.ALL, hasWiredOrUsbDevice = true, hasBluetoothDevice = false))
        assertTrue(shouldAutoPlayForConnectedDeviceTypes(AutoPlayConnectMode.ALL, hasWiredOrUsbDevice = false, hasBluetoothDevice = true))
    }

    @Test
    fun resolveKeepScreenOn_respectsThreeModes() {
        assertFalse(resolveKeepScreenOn(KeepScreenOnMode.OFF, isPlaying = true, isNowPlayingOpen = true))
        assertTrue(resolveKeepScreenOn(KeepScreenOnMode.WHILE_PLAYING, isPlaying = true, isNowPlayingOpen = false))
        assertFalse(resolveKeepScreenOn(KeepScreenOnMode.WHILE_PLAYING, isPlaying = false, isNowPlayingOpen = true))
        assertTrue(resolveKeepScreenOn(KeepScreenOnMode.ALWAYS_IN_NOW_PLAYING, isPlaying = false, isNowPlayingOpen = true))
        assertFalse(resolveKeepScreenOn(KeepScreenOnMode.ALWAYS_IN_NOW_PLAYING, isPlaying = true, isNowPlayingOpen = false))
    }

    @Test
    fun resolveAudioFocusDecision_alwaysPausesVoiceCallsAndBypassesDuckOnBitPerfect() {
        assertEquals(
            AudioFocusDecision.PAUSE_TRANSIENT,
            resolveAudioFocusDecision(
                focusChange = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                mode = AudioFocusMode.IGNORE_SHORT_NOTIFICATIONS,
                isVoiceCallActive = true,
                isBitPerfectOrDsd = false,
            ),
        )
        assertEquals(
            AudioFocusDecision.NO_ACTION,
            resolveAudioFocusDecision(
                focusChange = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                mode = AudioFocusMode.IGNORE_SHORT_NOTIFICATIONS,
                isVoiceCallActive = false,
                isBitPerfectOrDsd = false,
            ),
        )
        assertEquals(
            AudioFocusDecision.DUCK,
            resolveAudioFocusDecision(
                focusChange = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                mode = AudioFocusMode.DUCK_NOTIFICATIONS,
                isVoiceCallActive = false,
                isBitPerfectOrDsd = false,
            ),
        )
        assertEquals(
            AudioFocusDecision.NO_ACTION,
            resolveAudioFocusDecision(
                focusChange = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                mode = AudioFocusMode.DUCK_NOTIFICATIONS,
                isVoiceCallActive = false,
                isBitPerfectOrDsd = true,
            ),
        )
        assertEquals(
            AudioFocusDecision.PAUSE_TRANSIENT,
            resolveAudioFocusDecision(
                focusChange = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                mode = AudioFocusMode.PAUSE_ALWAYS,
                isVoiceCallActive = false,
                isBitPerfectOrDsd = true,
            ),
        )
    }

    private data class FakeTrack(
        val id: Long,
        val title: String,
        val albumId: Long,
        val discNumber: Int = 1,
        val trackNumber: Int = 1,
        val path: String,
    )

    @Test
    fun resolveNextAlbumOrFolderQueue_advancesAlbumAndFolderCleanly() {
        val songA1 = FakeTrack(id = 1L, title = "A1", albumId = 10L, trackNumber = 1, path = "/music/A/01.flac")
        val songB2 = FakeTrack(id = 2L, title = "B2", albumId = 20L, trackNumber = 2, path = "/music/B/02.flac")
        val songB1 = FakeTrack(id = 3L, title = "B1", albumId = 20L, trackNumber = 1, path = "/music/B/01.flac")
        val albums = listOf(10L to "Album A", 20L to "Album B")
        val folders = listOf("A" to "/music/A", "B" to "/music/B")
        val allSongs = listOf(songA1, songB2, songB1)

        val nextAlbum = resolveGenericNextAlbumOrFolderQueue(
            queueSourceName = "Album A",
            currentQueue = listOf(songA1),
            albums = albums,
            folders = folders,
            allSongs = allSongs,
            albumIdOf = FakeTrack::albumId,
            pathOf = FakeTrack::path,
            discOf = FakeTrack::discNumber,
            trackOf = FakeTrack::trackNumber,
            titleOf = FakeTrack::title,
        )
        assertNotNull(nextAlbum)
        assertEquals("Album B", nextAlbum!!.second)
        assertEquals(listOf(3L, 2L), nextAlbum.first.map { it.id })

        val nextFolder = resolveGenericNextAlbumOrFolderQueue(
            queueSourceName = "A",
            currentQueue = listOf(songA1),
            albums = emptyList(),
            folders = folders,
            allSongs = allSongs,
            albumIdOf = FakeTrack::albumId,
            pathOf = FakeTrack::path,
            discOf = FakeTrack::discNumber,
            trackOf = FakeTrack::trackNumber,
            titleOf = FakeTrack::title,
        )
        assertNotNull(nextFolder)
        assertEquals("B", nextFolder!!.second)

        val mixedQueue = resolveGenericNextAlbumOrFolderQueue(
            queueSourceName = "Favorites",
            currentQueue = listOf(songA1, songB1),
            albums = albums,
            folders = folders,
            allSongs = allSongs,
            albumIdOf = FakeTrack::albumId,
            pathOf = FakeTrack::path,
            discOf = FakeTrack::discNumber,
            trackOf = FakeTrack::trackNumber,
            titleOf = FakeTrack::title,
        )
        assertNull(mixedQueue)
    }

    @Test
    fun headsetButtonTapDetector_distinguishesSingleDoubleAndTripleTaps() {
        var scheduledCallback: (() -> Unit)? = null
        val fired = mutableListOf<HeadsetTapAction>()
        val detector = HeadsetButtonTapDetector(
            scheduleCommit = { _, commit ->
                scheduledCallback = commit
                commit
            },
            cancelScheduled = { token ->
                if (scheduledCallback === token) scheduledCallback = null
            },
            onAction = { fired.add(it) },
        )

        detector.onTap()
        assertTrue(fired.isEmpty())
        scheduledCallback?.invoke()
        assertEquals(listOf(HeadsetTapAction.SINGLE_TAP_PLAY_PAUSE), fired)

        fired.clear()
        detector.onTap()
        detector.onTap()
        assertTrue(fired.isEmpty())
        scheduledCallback?.invoke()
        assertEquals(listOf(HeadsetTapAction.DOUBLE_TAP_NEXT), fired)

        fired.clear()
        detector.onTap()
        detector.onTap()
        detector.onTap()
        assertEquals(listOf(HeadsetTapAction.TRIPLE_TAP_PREVIOUS), fired)
        assertNull(scheduledCallback)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = value }
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = values?.toSet() }
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = value }
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = value }
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = value }
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = value }
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) { pending.remove(key); removals.add(key) }
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true; pending.clear(); removals.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }
}
