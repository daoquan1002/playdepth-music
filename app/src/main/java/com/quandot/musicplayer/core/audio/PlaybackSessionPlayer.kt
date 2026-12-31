/** PlaybackSessionPlayer — Lean Media3 ForwardingPlayer routing hardware volume, focus/fade, and physical shuffle. */
@file:androidx.annotation.OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList

import com.quandot.musicplayer.core.common.PDLog

// ═══ Constants ═══
private const val DEFAULT_PRE_MUTE_VOLUME_STEP = 50

// ═══ Pure Event Filter ═══
internal fun filterForwardedEventFlags(flags: IntArray): IntArray {
    var hasShuffle = false
    for (flag in flags) {
        if (flag == Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) {
            hasShuffle = true
            break
        }
    }
    if (!hasShuffle) return flags
    val kept = IntArray(flags.size)
    var outIdx = 0
    for (flag in flags) {
        if (flag != Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) {
            kept[outIdx++] = flag
        }
    }
    return kept.copyOf(outIdx)
}

/**
 * Strips native [Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED] from wrapped ExoPlayer batch events so
 * physical-shuffle suppression matches [PlaybackSessionPlayer.FilteredPlayerListener.onShuffleModeEnabledChanged].
 */
internal fun filterForwardedPlayerEvents(events: Player.Events): Player.Events? {
    if (!events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) return events
    val count = events.size()
    val rawFlags = IntArray(count) { i -> events.get(i) }
    val keptFlags = filterForwardedEventFlags(rawFlags)
    if (keptFlags.isEmpty()) return null
    val builder = FlagSet.Builder()
    for (flag in keptFlags) builder.add(flag)
    return Player.Events(builder.build())
}

// ═══ MediaSession Forwarding Player ═══
/**
 * Exposes discrete UAC hardware volume steps to MediaSession when USB DAC Direct is active,
 * enforces unity playback speed, intercepts physical shuffle, and routes play/pause through
 * [PlaybackControlManager] and [PlaybackOutputController].
 */
internal class PlaybackSessionPlayer(
    private val wrappedExo: ExoPlayer,
    private val controlManager: PlaybackControlManager,
    private val outputController: PlaybackOutputController,
    private val usbSink: UsbDacAudioSink,
    private val sourceFormatRenderers: List<SourceFormatTrackingAudioRenderer>,
    private val onShuffleModeChangedInSession: () -> Unit = {},
) : ForwardingPlayer(wrappedExo) {

    private val listeners = CopyOnWriteArrayList<Player.Listener>()
    private val listenerLock = Any()
    private val listenerProxies = IdentityHashMap<Player.Listener, Player.Listener>()
    private val playbackLooper = wrappedExo.applicationLooper
    private val playbackHandler = Handler(playbackLooper)

    @Volatile
    private var released = false
    private var preMuteStep = DEFAULT_PRE_MUTE_VOLUME_STEP

    private val deviceVolumeCommands = intArrayOf(
        COMMAND_GET_DEVICE_VOLUME,
        @Suppress("DEPRECATION")
        COMMAND_SET_DEVICE_VOLUME,
        COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
        @Suppress("DEPRECATION")
        COMMAND_ADJUST_DEVICE_VOLUME,
        COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
    )

    internal inner class FilteredPlayerListener(
        private val delegate: Player.Listener,
    ) : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val filtered = filterForwardedPlayerEvents(events) ?: return
            delegate.onEvents(player, filtered)
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) =
            delegate.onTimelineChanged(timeline, reason)

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) =
            delegate.onMediaItemTransition(mediaItem, reason)

        override fun onTracksChanged(tracks: Tracks) =
            delegate.onTracksChanged(tracks)

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) =
            delegate.onMediaMetadataChanged(mediaMetadata)

        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) =
            delegate.onPlaylistMetadataChanged(mediaMetadata)

        override fun onIsLoadingChanged(isLoading: Boolean) =
            delegate.onIsLoadingChanged(isLoading)

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) =
            delegate.onAvailableCommandsChanged(this@PlaybackSessionPlayer.availableCommands)

        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) =
            delegate.onTrackSelectionParametersChanged(parameters)

        override fun onPlaybackStateChanged(playbackState: Int) =
            delegate.onPlaybackStateChanged(playbackState)

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
            delegate.onPlayWhenReadyChanged(playWhenReady, reason)

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
            delegate.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)

        override fun onIsPlayingChanged(isPlaying: Boolean) =
            delegate.onIsPlayingChanged(isPlaying)

        override fun onRepeatModeChanged(repeatMode: Int) =
            delegate.onRepeatModeChanged(repeatMode)

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = Unit

        override fun onPlayerError(error: PlaybackException) =
            delegate.onPlayerError(error)

        override fun onPlayerErrorChanged(error: PlaybackException?) =
            delegate.onPlayerErrorChanged(error)

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = delegate.onPositionDiscontinuity(oldPosition, newPosition, reason)

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
            delegate.onPlaybackParametersChanged(playbackParameters)

        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) =
            delegate.onSeekBackIncrementChanged(seekBackIncrementMs)

        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) =
            delegate.onSeekForwardIncrementChanged(seekForwardIncrementMs)

        override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) =
            delegate.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)

        override fun onAudioSessionIdChanged(audioSessionId: Int) =
            delegate.onAudioSessionIdChanged(audioSessionId)

        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) =
            delegate.onAudioAttributesChanged(audioAttributes)

        override fun onVolumeChanged(volume: Float) =
            delegate.onVolumeChanged(volume)

        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
            delegate.onSkipSilenceEnabledChanged(skipSilenceEnabled)

        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) =
            delegate.onDeviceInfoChanged(deviceInfo)

        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) =
            delegate.onDeviceVolumeChanged(volume, muted)

        override fun onVideoSizeChanged(videoSize: VideoSize) =
            delegate.onVideoSizeChanged(videoSize)

        override fun onSurfaceSizeChanged(width: Int, height: Int) =
            delegate.onSurfaceSizeChanged(width, height)

        override fun onRenderedFirstFrame() =
            delegate.onRenderedFirstFrame()

        override fun onCues(cueGroup: CueGroup) =
            delegate.onCues(cueGroup)

        override fun onMetadata(metadata: Metadata) =
            delegate.onMetadata(metadata)
    }

    // ═══ Transport Controls ═══
    override fun play() {
        if (!controlManager.requestAudioFocus()) return
        outputController.reanchorIfPendingBeforePlay(wrappedExo)
        usbSink.clearDirectAttachSafetyPause()
        usbSink.releaseUnplugSuppression()
        controlManager.performFadeInPlay(wrappedExo)
    }

    override fun pause() {
        val alreadyPaused = !wrappedExo.isPlaying && !wrappedExo.playWhenReady
        controlManager.pausedByTransientFocus = false
        controlManager.performFadeOutPause(wrappedExo)
        if (alreadyPaused) controlManager.abandonAudioFocus()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) play() else pause()
    }

    override fun stop() {
        outputController.clearResumeAnchor()
        controlManager.pausedByTransientFocus = false
        controlManager.cancelFade(restoreVolume = true)
        super.stop()
        controlManager.abandonAudioFocus()
    }

    // ═══ Shuffle & Playback Parameters ═══
    override fun getShuffleModeEnabled(): Boolean = PlaybackService._physicalShuffleEnabled.value

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        if (controlManager.setPhysicalShuffleInService(wrappedExo, shuffleModeEnabled)) {
            onShuffleModeChangedInSession()
            dispatchSessionEvent(EVENT_SHUFFLE_MODE_ENABLED_CHANGED) {
                it.onShuffleModeEnabledChanged(shuffleModeEnabled)
            }
        }
    }

    fun notifyShuffleModeEnabledChanged(enabled: Boolean) {
        runOnPlaybackLooper {
            dispatchSessionEvent(EVENT_SHUFFLE_MODE_ENABLED_CHANGED) {
                it.onShuffleModeEnabledChanged(enabled)
            }
        }
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        if ((playbackParameters.speed != 1.0f) || (playbackParameters.pitch != 1.0f)) {
            PDLog.w(PDLog.PLAYBACK, "SPEED_CHANGE_BLOCKED", "req=${playbackParameters.speed}/${playbackParameters.pitch}")
            return
        }
        super.setPlaybackParameters(PlaybackParameters.DEFAULT)
    }

    override fun setPlaybackSpeed(speed: Float) {
        if (speed != 1.0f) {
            PDLog.w(PDLog.PLAYBACK, "SPEED_CHANGE_BLOCKED", "reqSpeed=$speed")
            return
        }
        super.setPlaybackSpeed(1.0f)
    }

    // ═══ Seek & Opus Decoder Re-Init Guard ═══
    override fun seekTo(positionMs: Long) {
        prepareForUserSeekOrSkip()
        PlaybackService.onPlaybackThreadSeekDispatched(currentMediaItem?.mediaId, positionMs)
        if (positionMs <= 0L) markOpusDecoderReinit()
        super.seekTo(positionMs)
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        prepareForUserSeekOrSkip()
        val targetMediaId = if (mediaItemIndex in 0 until mediaItemCount) {
            getMediaItemAt(mediaItemIndex).mediaId
        } else {
            currentMediaItem?.mediaId
        }
        PlaybackService.onPlaybackThreadSeekDispatched(targetMediaId, positionMs)
        if ((positionMs <= 0L) && (mediaItemIndex == currentMediaItemIndex)) markOpusDecoderReinit()
        super.seekTo(mediaItemIndex, positionMs)
    }

    override fun seekToDefaultPosition() {
        prepareForUserSeekOrSkip()
        PlaybackService.resetLivePositionClock()
        markOpusDecoderReinit()
        super.seekToDefaultPosition()
    }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        prepareForUserSeekOrSkip()
        PlaybackService.resetLivePositionClock()
        if (mediaItemIndex == currentMediaItemIndex) markOpusDecoderReinit()
        super.seekToDefaultPosition(mediaItemIndex)
    }

    override fun seekToPrevious() {
        prepareForUserSeekOrSkip()
        PlaybackService.resetLivePositionClock()
        if (currentPosition > maxSeekToPreviousPosition) markOpusDecoderReinit()
        super.seekToPrevious()
    }

    override fun seekToPreviousMediaItem() {
        prepareForUserSeekOrSkip()
        PlaybackService.resetLivePositionClock()
        super.seekToPreviousMediaItem()
    }

    override fun seekToNext() {
        prepareForUserSeekOrSkip()
        PlaybackService.resetLivePositionClock()
        super.seekToNext()
    }

    override fun seekToNextMediaItem() {
        prepareForUserSeekOrSkip()
        PlaybackService.resetLivePositionClock()
        super.seekToNextMediaItem()
    }

    // ═══ Listener Proxy & Commands ═══
    override fun addListener(listener: Player.Listener) {
        val proxy = synchronized(listenerLock) {
            if (listenerProxies.containsKey(listener)) return
            FilteredPlayerListener(listener).also { listenerProxies[listener] = it }
        }
        listeners.addIfAbsent(listener)
        super.addListener(proxy)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
        val proxy = synchronized(listenerLock) { listenerProxies.remove(listener) }
        super.removeListener(proxy ?: listener)
    }

    override fun getAvailableCommands(): Player.Commands {
        val builder = super.getAvailableCommands().buildUpon()
            .remove(COMMAND_SET_SPEED_AND_PITCH)
        if (UsbDacManager.isDirectReady()) {
            builder.addAll(*deviceVolumeCommands)
        }
        return builder.build()
    }

    override fun isCommandAvailable(command: Int): Boolean {
        if (command == COMMAND_SET_SPEED_AND_PITCH) return false
        return (UsbDacManager.isDirectReady() && (command in deviceVolumeCommands)) ||
            super.isCommandAvailable(command)
    }

    // ═══ USB DAC Hardware Volume Bridge ═══
    override fun getDeviceInfo(): DeviceInfo = if (UsbDacManager.isDirectReady()) {
        DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
            .setMinVolume(0)
            .setMaxVolume(UsbDacManager.state.value.maxVolumeSteps.coerceAtLeast(1))
            .build()
    } else {
        super.getDeviceInfo()
    }

    override fun getDeviceVolume(): Int =
        if (UsbDacManager.isDirectReady()) UsbDacManager.state.value.volumeStep else super.getDeviceVolume()

    override fun isDeviceMuted(): Boolean = if (UsbDacManager.isDirectReady()) {
        with(UsbDacManager.state.value) { isMuted || (volumeStep <= 0) }
    } else {
        super.isDeviceMuted()
    }

    @Deprecated("Deprecated in Java", ReplaceWith("setDeviceVolume(volume, 0)"))
    override fun setDeviceVolume(volume: Int) = setDeviceVolume(volume, 0)

    override fun setDeviceVolume(volume: Int, flags: Int) {
        if (UsbDacManager.isDirectReady()) {
            UsbDacManager.setVolumeStep(volume, showHud = false, source = "remote")
        } else {
            super.setDeviceVolume(volume, flags)
        }
    }

    @Deprecated("Deprecated in Java", ReplaceWith("increaseDeviceVolume(0)"))
    override fun increaseDeviceVolume() = increaseDeviceVolume(0)

    override fun increaseDeviceVolume(flags: Int) {
        if (UsbDacManager.isDirectReady()) {
            UsbDacManager.stepVolume(+1, showHud = false, source = "remote")
        } else {
            super.increaseDeviceVolume(flags)
        }
    }

    @Deprecated("Deprecated in Java", ReplaceWith("decreaseDeviceVolume(0)"))
    override fun decreaseDeviceVolume() = decreaseDeviceVolume(0)

    override fun decreaseDeviceVolume(flags: Int) {
        if (UsbDacManager.isDirectReady()) {
            UsbDacManager.stepVolume(-1, showHud = false, source = "remote")
        } else {
            super.decreaseDeviceVolume(flags)
        }
    }

    @Deprecated("Deprecated in Java", ReplaceWith("setDeviceMuted(muted, 0)"))
    override fun setDeviceMuted(muted: Boolean) = setDeviceMuted(muted, 0)

    override fun setDeviceMuted(muted: Boolean, flags: Int) {
        if (!UsbDacManager.isDirectReady()) {
            super.setDeviceMuted(muted, flags)
            return
        }
        with(UsbDacManager.state.value) {
            if (muted) {
                if (volumeStep > 0) preMuteStep = volumeStep
                UsbDacManager.setMuted(muted = true)
            } else {
                UsbDacManager.setMuted(muted = false)
                if (volumeStep <= 0) {
                    val restore = if (preMuteStep > 0) preMuteStep else (maxVolumeSteps / 2).coerceAtLeast(1)
                    UsbDacManager.setVolumeStep(restore, showHud = false, source = "remote")
                }
            }
        }
    }

    // ═══ Session Sync & Teardown ═══
    fun notifyDeviceVolumeConfigChanged() {
        runOnPlaybackLooper {
            val cmds = availableCommands
            val info = deviceInfo
            val vol = deviceVolume
            val muted = isDeviceMuted
            dispatchSessionEvent(
                EVENT_AVAILABLE_COMMANDS_CHANGED,
                EVENT_DEVICE_INFO_CHANGED,
                EVENT_DEVICE_VOLUME_CHANGED,
            ) { l ->
                l.onAvailableCommandsChanged(cmds)
                l.onDeviceInfoChanged(info)
                l.onDeviceVolumeChanged(vol, muted)
            }
        }
    }

    fun notifyDeviceVolumeChanged() {
        runOnPlaybackLooper {
            val vol = deviceVolume
            val muted = isDeviceMuted
            dispatchSessionEvent(EVENT_DEVICE_VOLUME_CHANGED) { l ->
                l.onDeviceVolumeChanged(vol, muted)
            }
        }
    }

    fun notifyPositionClockSynced() {
        runOnPlaybackLooper {
            if ((playbackState == STATE_IDLE) || (playbackState == STATE_ENDED)) return@runOnPlaybackLooper
            val posMs = currentPosition.coerceAtLeast(0L)
            val info = Player.PositionInfo(
                null,
                currentMediaItemIndex,
                currentMediaItem,
                null,
                currentPeriodIndex,
                posMs,
                posMs,
                C.INDEX_UNSET,
                C.INDEX_UNSET,
            )
            val events = Player.Events(FlagSet.Builder().add(EVENT_POSITION_DISCONTINUITY).build())
            listeners.forEach { l ->
                l.onPositionDiscontinuity(info, info, DISCONTINUITY_REASON_INTERNAL)
                l.onEvents(this, events)
            }
        }
    }

    fun markReleased() {
        released = true
        listeners.clear()
        synchronized(listenerLock) { listenerProxies.clear() }
        playbackHandler.removeCallbacksAndMessages(null)
    }

    // ═══ Private Helpers ═══
    private fun dispatchSessionEvent(
        vararg eventFlags: Int,
        notify: (Player.Listener) -> Unit,
    ) {
        val builder = FlagSet.Builder()
        for (flag in eventFlags) builder.add(flag)
        val events = Player.Events(builder.build())
        listeners.forEach { l ->
            notify(l)
            l.onEvents(this, events)
        }
    }

    private fun prepareForUserSeekOrSkip() {
        outputController.clearResumeAnchor()
        usbSink.releaseUnplugSuppression()
    }

    private fun markOpusDecoderReinit() {
        val isOpus = (playbackState != STATE_IDLE) &&
            (currentMediaItem != null) &&
            (wrappedExo.audioFormat?.sampleMimeType == MimeTypes.AUDIO_OPUS)
        if (!isOpus || ((currentPosition <= 0L) && (playbackState == STATE_BUFFERING))) return
        sourceFormatRenderers.forEach { it.reinitDecoderOnNextSeek = true }
    }

    private fun runOnPlaybackLooper(block: () -> Unit) {
        if (released) return
        if (Looper.myLooper() == playbackLooper) {
            if (!released) block()
        } else {
            playbackHandler.post { if (!released) block() }
        }
    }
}
