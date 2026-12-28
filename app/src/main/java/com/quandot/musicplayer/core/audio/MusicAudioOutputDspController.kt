/** MusicAudioOutputDspController — Cohesive owner of track audio specs, USB DAC output controls, and Audiophile DSP APIs. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.runSuspendCatching

import com.quandot.musicplayer.core.model.AudiophileDspConfig
import com.quandot.musicplayer.core.model.AutoEqParser
import com.quandot.musicplayer.core.model.CrossfeedPreset
import com.quandot.musicplayer.core.model.DspOutputDevice
import com.quandot.musicplayer.core.model.DspPreset
import com.quandot.musicplayer.core.model.EqMode
import com.quandot.musicplayer.core.model.PeqBand
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SurroundPreset

// ═══ Audio Output & DSP Controller ═══
internal class MusicAudioOutputDspController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val exceptionHandler: CoroutineExceptionHandler,
    private val currentSongFlow: StateFlow<Song?>,
    private val favoriteSongIdsProvider: () -> Set<Long>,
    private val onCurrentSongLikedSynced: (Boolean) -> Unit,
    private val isNowPlayingTransitioningFlow: StateFlow<Boolean> = MutableStateFlow(false),
) {

    // ═══ State Flows ═══
    private val _currentAudioSpecs = MutableStateFlow("")
    val currentAudioSpecs: StateFlow<String> = _currentAudioSpecs.asStateFlow()

    private val initialUsbEqMode: EqMode
        get() = AudiophileDspManager.deviceProfiles.value.configFor(DspOutputDevice.USB_DAC).activeEqMode

    val audioOutputDiagnosticsState: StateFlow<AudioOutputUiState> = combine(
        currentAudioSpecs,
        UsbDacManager.state,
        AudiophileDspManager.deviceProfiles
            .map { it.configFor(DspOutputDevice.USB_DAC).activeEqMode }
            .distinctUntilChanged(),
    ) { sourceSpecs, dacState, eqMode ->
        buildAudioOutputUiState(sourceSpecs, dacState, eqMode)
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(STATE_FLOW_STOP_TIMEOUT_MS),
        initialValue = buildAudioOutputUiState(
            currentAudioSpecs.value,
            UsbDacManager.state.value,
            initialUsbEqMode,
        ),
    )

    val audioOutputState: StateFlow<AudioOutputUiState> = audioOutputDiagnosticsState
        .map { diag ->
            diag.copy(
                clockDriftPpmX10 = 0,
                underrunCount = 0L,
                stallCount = 0L,
                maxStallMs = 0L,
            )
        }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(STATE_FLOW_STOP_TIMEOUT_MS),
            initialValue = buildAudioOutputUiState(
                currentAudioSpecs.value,
                UsbDacManager.state.value,
                initialUsbEqMode,
            ).copy(
                clockDriftPpmX10 = 0,
                underrunCount = 0L,
                stallCount = 0L,
                maxStallMs = 0L,
            ),
        )

    val audiophileDspConfig: StateFlow<AudiophileDspConfig> = AudiophileDspManager.config
    val dspConnectedOutputDevice: StateFlow<DspOutputDevice> = AudiophileDspManager.connectedOutputDevice
    val dspSelectedOutputDevice: StateFlow<DspOutputDevice> = AudiophileDspManager.selectedOutputDevice
    val customDspPresets: StateFlow<List<DspPreset>> = AudiophileDspManager.customPresets
    val isAudiophileDspActive: StateFlow<Boolean> = AudiophileDspManager.isProcessingActiveState

    // ═══ Initialization ═══
    fun initialize() {
        AudiophileDspManager.init(app)
        startAudioSpecsTracker()
    }

    // ═══ USB DAC Controls ═══
    fun setUsbDirectEnabled(enabled: Boolean) = withUsbDac {
        if (!enabled) PlaybackServiceGateway.prepareForUsbDirectDisable()
        setDirectEnabled(enabled)
    }

    fun requestUsbDacPermission() = withUsbDac { requestPermissionForCurrentDevice() }

    fun setUsbWarmUpMs(ms: Int) = withUsbDac { setWarmUpMs(ms) }

    fun setUsbIdleTimeoutSec(sec: Int) = withUsbDac { setIdleTimeoutSec(sec) }

    fun setUsbMaxVolumeSteps(steps: Int) = withUsbDac { setMaxVolumeSteps(steps) }

    fun setUsbKeepAliveAudioEnabled(enabled: Boolean) = withUsbDac { setKeepAliveAudioEnabled(enabled) }

    fun setUsbDsdMode(mode: Int) = withUsbDac { setDsdMode(mode) }

    fun setUsbDsdGainCompensationDb(gainDb: Float) = withUsbDac { setDsdGainCompensationDb(gainDb) }

    fun setUsbDitherEnabled(enabled: Boolean) = withUsbDac { setDitherEnabled(enabled) }

    fun setUsbResamplerQuality(quality: Int) = withUsbDac { setResamplerQuality(quality) }

    fun refreshUsbDacTelemetry() {
        scope.launch(AppDispatchers.backgroundWorker + exceptionHandler) {
            UsbDacManager.refreshStreamTelemetry()
        }
    }

    // ═══ Audiophile DSP Controls ═══
    fun selectDspOutputDevice(device: DspOutputDevice) = withDsp { selectOutputDevice(device) }

    fun refreshDspConnectedOutputDevice() = withDsp { refreshConnectedOutputDevice() }

    fun setDspMasterEnabled(enabled: Boolean) = withDsp { setMasterEnabled(enabled) }

    fun setDspEqModeEnabled(mode: EqMode, enabled: Boolean) = withDsp { setEqModeEnabled(mode, enabled) }

    fun setDspGraphicPreampDb(preampDb: Float) = withDsp { setGraphicPreampDb(preampDb) }

    fun setDspGraphicBandGain(index: Int, gainDb: Float) = withDsp { setGraphicBandGain(index, gainDb) }

    fun resetDspGraphicEqToFlat() = withDsp { resetGraphicEqToFlat() }

    fun setDspParametricPreampDb(preampDb: Float) = withDsp { setParametricPreampDb(preampDb) }

    fun updateDspParametricBand(index: Int, transform: (PeqBand) -> PeqBand) = withDsp {
        updateParametricBand(index, transform)
    }

    fun resetDspParametricBand(index: Int) = withDsp { resetParametricBand(index) }

    fun resetDspParametricEqToFlat() = withDsp { resetParametricEqToFlat() }

    fun setDspCrossfeedEnabled(enabled: Boolean) = withDsp { setCrossfeedEnabled(enabled) }

    fun setDspCrossfeedPreset(preset: CrossfeedPreset) = withDsp { setCrossfeedPreset(preset) }

    fun setDspCrossfeedParams(cutoffHz: Float, feedDb: Float) = withDsp { setCrossfeedParams(cutoffHz, feedDb) }

    fun resetDspCrossfeed() = withDsp { resetCrossfeed() }

    fun setDspBalanceDb(balanceDb: Float) = withDsp { setBalanceDb(balanceDb) }

    fun setDspMonoFoldDown(enabled: Boolean) = withDsp { setMonoFoldDown(enabled) }

    fun setDspSwapChannels(enabled: Boolean) = withDsp { setSwapChannels(enabled) }

    fun setDspInvertPhase(enabled: Boolean) = withDsp { setInvertPhase(enabled) }

    fun setDspLimiterEnabled(enabled: Boolean) = withDsp { setLimiterEnabled(enabled) }

    fun resetDspStereoTools() = withDsp { resetStereoTools() }

    fun setDspCompressorEnabled(enabled: Boolean) = withDsp { setCompressorEnabled(enabled) }

    fun setDspCompressorAttackMs(attackMs: Float) = withDsp { setCompressorAttackMs(attackMs) }

    fun setDspCompressorReleaseMs(releaseMs: Float) = withDsp { setCompressorReleaseMs(releaseMs) }

    fun setDspCompressorRatio(ratio: Float) = withDsp { setCompressorRatio(ratio) }

    fun setDspCompressorFreqHz(freqHz: Float) = withDsp { setCompressorFreqHz(freqHz) }

    fun setDspCompressorThresholdDb(thresholdDb: Float) = withDsp { setCompressorThresholdDb(thresholdDb) }

    fun setDspCompressorGainDb(gainDb: Float) = withDsp { setCompressorGainDb(gainDb) }

    fun resetDspCompressor() = withDsp { resetCompressor() }

    fun setDspSurroundEnabled(enabled: Boolean) = withDsp { setSurroundEnabled(enabled) }

    fun setDspSurroundPreset(preset: SurroundPreset) = withDsp { setSurroundPreset(preset) }

    fun setDspSurroundWidth(width: Float) = withDsp { setSurroundWidth(width) }

    fun resetDspSurround() = withDsp { resetSurround() }

    fun applyDspPreset(preset: DspPreset) = withDsp { applyPreset(preset) }

    fun selectDspCustomPresetSlot(mode: EqMode) = withDsp { selectCustomPresetSlot(mode) }

    fun saveCustomDspPreset(name: String, mode: EqMode): DspPreset? = withDsp { saveCustomPreset(name, mode) }

    fun deleteCustomDspPreset(presetId: String) = withDsp { deleteCustomPreset(presetId) }

    fun importGraphicEqText(rawText: String, presetName: String? = null): AutoEqParser.GraphicSnapResult? =
        withDsp { importGraphicEqText(rawText, presetName) }

    fun exportGraphicEqText(): String = withDsp { exportGraphicEqText() }

    fun importAutoEqText(rawText: String, presetName: String? = null): AutoEqParser.ParseResult? =
        withDsp { importAutoEqText(rawText, presetName) }

    fun exportParametricEqText(): String = withDsp { exportParametricEqText() }

    // ═══ Private Helpers ═══
    private inline fun withUsbDac(block: UsbDacManager.() -> Unit) {
        UsbDacManager.init(app)
        UsbDacManager.block()
    }

    private inline fun <T> withDsp(block: AudiophileDspManager.() -> T): T {
        AudiophileDspManager.init(app)
        return AudiophileDspManager.block()
    }

    private fun startAudioSpecsTracker() {
        val artManager = AlbumArtManager.getInstance(app)
        scope.launch(exceptionHandler) {
            combine(
                currentSongFlow.distinctUntilChangedBy { it?.id },
                PlaybackServiceGateway.currentAudioFormat,
            ) { song, exoFormat ->
                val matchedFormat = exoFormat?.takeIf { (song != null) && (it.songId == song.id) }
                song to matchedFormat
            }.distinctUntilChanged().collectLatest { (song, matchedExoFormat) ->
                if (song == null) {
                    artManager.setPinnedAlbumKey(null)
                    _currentAudioSpecs.value = ""
                    return@collectLatest
                }
                val artRequest = song.toAlbumArtRequest()
                artManager.setPinnedAlbumKey(artRequest.albumKey)
                onCurrentSongLikedSynced(favoriteSongIdsProvider().contains(song.id))

                val cached = AudioSpecsHelper.getCachedSpecs(song.id)
                val cachedIsExact = AudioSpecsHelper.hasExactCachedSpecs(song.id)

                if ((cached != null) && cachedIsExact) {
                    _currentAudioSpecs.value = cached
                    delay(AUDIO_SPECS_DEFER_MS.milliseconds)
                    isNowPlayingTransitioningFlow.awaitTransitionIdle()
                    withContext(AppDispatchers.ioWorker) {
                        runSuspendCatching {
                            artManager.loadEntry(artRequest, ArtResolutionBucket.ULTRA_RES, isPriority = false)
                        }
                    }
                    return@collectLatest
                }

                _currentAudioSpecs.value = cached ?: AudioSpecsHelper.getFastFallbackSpecs(song)
                delay(AUDIO_SPECS_DEFER_MS.milliseconds)
                isNowPlayingTransitioningFlow.awaitTransitionIdle()

                val exactAfterDelay = if (AudioSpecsHelper.hasExactCachedSpecs(song.id)) {
                    AudioSpecsHelper.getCachedSpecs(song.id)
                } else {
                    null
                }
                val resolvedSpecs = exactAfterDelay ?: run {
                    val liveFormat = matchedExoFormat
                        ?: PlaybackServiceGateway.currentAudioFormat.value?.takeIf { it.songId == song.id }
                    val computed = withContext(AppDispatchers.ioWorker) {
                        AudioSpecsHelper.getAudioSpecs(app, song, liveFormat)
                    }
                    if (!shouldAcceptAudioSpecsUpdate(
                            incomingHasExoFormat = liveFormat != null,
                            currentIsExact = AudioSpecsHelper.hasExactCachedSpecs(song.id),
                        )
                    ) {
                        AudioSpecsHelper.getCachedSpecs(song.id) ?: computed
                    } else {
                        computed
                    }
                }
                isNowPlayingTransitioningFlow.awaitTransitionIdle()
                if (currentSongFlow.value?.id == song.id) {
                    _currentAudioSpecs.value = resolvedSpecs
                }
                withContext(AppDispatchers.ioWorker) {
                    runSuspendCatching {
                        artManager.loadEntry(artRequest, ArtResolutionBucket.ULTRA_RES, isPriority = false)
                    }
                }
            }
        }
    }
}
