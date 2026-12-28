/** PlaybackEngineFactory — Media3 1.9.0 ExoPlayer factory with Hybrid FFmpeg/Offload routing and low-RAM buffers. */
@file:androidx.annotation.OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Timeline
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.MediaClock
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioOffloadSupportProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultAllocator
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository
import com.quandot.musicplayer.core.network.webdav.WebDavDataSource
import com.quandot.musicplayer.core.network.webdav.WebDavHttpClientFactory
import com.quandot.musicplayer.core.network.webdav.WebDavOfflineCacheManager

import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.core.model.isWebDavUri

// ═══ Constants ═══
private const val BACK_BUFFER_DURATION_MS = 0
private const val MIN_BUFFER_MS = 8_000
private const val MAX_BUFFER_MS = 16_000
private const val BUFFER_FOR_PLAYBACK_MS = 200
private const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1_000
private const val TARGET_BUFFER_BYTES = 16 * 1024 * 1024
private const val TARGET_BUFFER_BYTES_LOW_MEM = 8 * 1024 * 1024
private const val LOW_MEM_CLASS_THRESHOLD_MB = 256

private const val HAL_TARGET_PCM_BUFFER_DURATION_US = 250_000
private const val HAL_OFFLOAD_BUFFER_DURATION_US = 10_000_000
private const val HAL_MAX_PCM_BUFFER_BYTES = 512 * 1024

private const val HI_RES_SAMPLE_RATE_THRESHOLD_HZ = 48_000
private const val MAX_DIRECT_FILE_URI_ENTRIES = 128
private const val DIRECT_URI_WINDOW_BEHIND = 2
private const val DIRECT_URI_WINDOW_AHEAD = 6

// ═══ Hybrid Decoder Routing Policy ═══
internal enum class DecoderRoute {
    FFMPEG_SW,
    MEDIACODEC_OFFLOAD,
    MEDIACODEC_PASSTHROUGH,
    MEDIACODEC_FALLBACK,
}

internal data class DecoderRoutingContext(
    val isUsbDirectReady: Boolean = false,
    val isDspActive: Boolean = false,
    val isReactiveTapNeeded: Boolean = false,
    val isBluetoothA2dpAutoMatchActive: Boolean = false,
    val gaplessPlaybackEnabled: Boolean = true,
)

internal object AudioDecoderRoutingPolicy {
    fun shouldEnableOffload(context: DecoderRoutingContext): Boolean =
        !context.isUsbDirectReady &&
            !context.isDspActive &&
            !context.isReactiveTapNeeded &&
            !context.isBluetoothA2dpAutoMatchActive

    fun isRawOrDsdMime(mimeType: String?): Boolean {
        val mime = mimeType?.lowercase() ?: return false
        return (mime == MimeTypes.AUDIO_RAW) ||
            (mime == MIME_AUDIO_DSD) ||
            (mime == MIME_AUDIO_X_DSD) ||
            (mime == MIME_AUDIO_DSF) ||
            (mime == MIME_AUDIO_DFF) ||
            (mime == MIME_AUDIO_DSD_U8) ||
            (mime == MIME_AUDIO_DSD_U32_BE) ||
            (mime == MIME_AUDIO_X_DSD_U32_BE) ||
            (mime == MIME_AUDIO_DSD_U32_LE) ||
            (mime == MIME_AUDIO_X_DSD_U32_LE)
    }

    fun isHiResOrLosslessFormat(
        mimeType: String?,
        sampleRateHz: Int,
        pcmEncoding: Int,
    ): Boolean {
        if (sampleRateHz > HI_RES_SAMPLE_RATE_THRESHOLD_HZ) return true
        if ((pcmEncoding == C.ENCODING_PCM_24BIT) ||
            (pcmEncoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN) ||
            (pcmEncoding == C.ENCODING_PCM_32BIT) ||
            (pcmEncoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN) ||
            (pcmEncoding == C.ENCODING_PCM_FLOAT)
        ) {
            return true
        }
        return mimeType.equals(MimeTypes.AUDIO_FLAC, ignoreCase = true) ||
            mimeType.equals(MimeTypes.AUDIO_ALAC, ignoreCase = true)
    }

    fun resolveRoute(
        mimeType: String?,
        sampleRateHz: Int,
        pcmEncoding: Int,
        ffmpegSupportsMime: Boolean,
        sinkSupportsOffload: Boolean,
        sinkSupportsGaplessOffload: Boolean,
        context: DecoderRoutingContext,
    ): DecoderRoute {
        if (isRawOrDsdMime(mimeType)) return DecoderRoute.MEDIACODEC_PASSTHROUGH
        if (!ffmpegSupportsMime) return DecoderRoute.MEDIACODEC_FALLBACK
        if (!shouldEnableOffload(context)) return DecoderRoute.FFMPEG_SW
        if (isHiResOrLosslessFormat(mimeType, sampleRateHz, pcmEncoding)) return DecoderRoute.FFMPEG_SW
        val canUseHardwareOffload = sinkSupportsOffload &&
            (!context.gaplessPlaybackEnabled || sinkSupportsGaplessOffload)
        return if (canUseHardwareOffload) DecoderRoute.MEDIACODEC_OFFLOAD else DecoderRoute.FFMPEG_SW
    }
}

// ═══ Hybrid FFmpeg Audio Renderer ═══
/**
 * Wraps [FfmpegAudioRenderer] without reflection and yields to `MediaCodecAudioRenderer`
 * when [AudioDecoderRoutingPolicy] selects Hardware Audio Offload, keeping `libffmpegJNI.so`
 * unloaded on standard offload, WAV/AIFF, and DSD playback paths.
 */
internal class HybridFfmpegAudioRenderer(
    private val delegate: FfmpegAudioRenderer,
    private val audioSink: AudioSink,
    private val routingContextProvider: () -> DecoderRoutingContext,
) : Renderer, RendererCapabilities {

    @Volatile
    private var capabilitiesListener: RendererCapabilities.Listener? = null

    override fun getName(): String = delegate.name

    override fun getTrackType(): Int = delegate.trackType

    override fun getCapabilities(): RendererCapabilities = this

    override fun init(index: Int, playerId: PlayerId, clock: Clock) = delegate.init(index, playerId, clock)

    override fun getMediaClock(): MediaClock? = delegate.mediaClock

    override fun getState(): Int = delegate.state

    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<Format>,
        stream: SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) = delegate.enable(
        configuration,
        formats,
        stream,
        positionUs,
        joining,
        mayRenderStartOfStream,
        startPositionUs,
        offsetUs,
        mediaPeriodId,
    )

    override fun start() = delegate.start()

    override fun replaceStream(
        formats: Array<Format>,
        stream: SampleStream,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) = delegate.replaceStream(formats, stream, startPositionUs, offsetUs, mediaPeriodId)

    override fun getStream(): SampleStream? = delegate.stream

    override fun hasReadStreamToEnd(): Boolean = delegate.hasReadStreamToEnd()

    override fun getReadingPositionUs(): Long = delegate.readingPositionUs

    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long =
        delegate.getDurationToProgressUs(positionUs, elapsedRealtimeUs)

    override fun setCurrentStreamFinal() = delegate.setCurrentStreamFinal()

    override fun isCurrentStreamFinal(): Boolean = delegate.isCurrentStreamFinal

    override fun maybeThrowStreamError() = delegate.maybeThrowStreamError()

    override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) =
        delegate.resetPosition(positionUs, sampleStreamIsResetToKeyFrame)

    override fun supportsResetPositionWithoutKeyFrameReset(positionUs: Long): Boolean =
        delegate.supportsResetPositionWithoutKeyFrameReset(positionUs)

    override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) =
        delegate.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)

    override fun enableMayRenderStartOfStream() = delegate.enableMayRenderStartOfStream()

    override fun setTimeline(timeline: Timeline) = delegate.setTimeline(timeline)

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
        delegate.render(positionUs, elapsedRealtimeUs)

    override fun isReady(): Boolean = delegate.isReady

    override fun isEnded(): Boolean = delegate.isEnded

    override fun stop() = delegate.stop()

    override fun disable() = delegate.disable()

    override fun reset() = delegate.reset()

    override fun handleMessage(messageType: Int, message: Any?) =
        delegate.handleMessage(messageType, message)

    override fun supportsFormat(format: Format): Int {
        if (AudioDecoderRoutingPolicy.isRawOrDsdMime(format.sampleMimeType)) {
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        }
        val ctx = routingContextProvider()
        if (AudioDecoderRoutingPolicy.shouldEnableOffload(ctx) &&
            !AudioDecoderRoutingPolicy.isHiResOrLosslessFormat(
                mimeType = format.sampleMimeType,
                sampleRateHz = format.sampleRate,
                pcmEncoding = format.pcmEncoding,
            )
        ) {
            val offload = audioSink.getFormatOffloadSupport(format)
            val canOffload = offload.isFormatSupported &&
                (!ctx.gaplessPlaybackEnabled || offload.isGaplessSupported)
            if (canOffload) {
                return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
            }
        }
        return delegate.supportsFormat(format)
    }

    override fun supportsMixedMimeTypeAdaptation(): Int = delegate.supportsMixedMimeTypeAdaptation()

    override fun setListener(listener: RendererCapabilities.Listener) {
        capabilitiesListener = listener
        delegate.setListener(listener)
    }

    override fun clearListener() {
        capabilitiesListener = null
        delegate.clearListener()
    }

    override fun release() {
        capabilitiesListener = null
        delegate.release()
    }

    fun notifyRoutingPolicyChanged() {
        capabilitiesListener?.onRendererCapabilitiesChanged(this)
    }
}

// ═══ Bounded Direct-File URI Index ═══
internal class DirectFileUriIndex {
    private val map = ConcurrentHashMap<Uri, String>(32)
    private var lastWindowKey: String? = null

    operator fun get(uri: Uri): String? = map[uri]

    fun register(mediaItem: MediaItem?, player: ExoPlayer? = null) {
        val uri = mediaItem?.localConfiguration?.uri ?: return
        if ((uri == Uri.EMPTY) || uri.scheme.equals("file", ignoreCase = true) || isWebDavUri(uri)) return
        val path = mediaItem.mediaMetadata.extras?.getString(EXTRA_SONG_PATH)?.trim().orEmpty()
        if (path.isEmpty() || isWebDavPath(path)) return
        if ((map.size >= MAX_DIRECT_FILE_URI_ENTRIES) && !map.containsKey(uri)) {
            evictColdEntries(keepUri = uri, player = player)
        }
        map[uri] = path
    }

    fun indexActiveWindow(player: ExoPlayer) {
        val count = player.mediaItemCount
        if (count <= 0) return
        val cur = player.currentMediaItemIndex.coerceIn(0, count - 1)
        val start = (cur - DIRECT_URI_WINDOW_BEHIND).coerceAtLeast(0)
        val end = (cur + DIRECT_URI_WINDOW_AHEAD).coerceAtMost(count - 1)
        val key = "$cur|$start|$end|${player.getMediaItemAt(cur).mediaId}|${player.getMediaItemAt(end).mediaId}"
        if (key == lastWindowKey) return
        lastWindowKey = key
        for (idx in start..end) {
            register(player.getMediaItemAt(idx), player)
        }
        if (start > 0) register(player.getMediaItemAt(0), player)
        if (end < count - 1) register(player.getMediaItemAt(count - 1), player)
    }

    fun clear() {
        map.clear()
        lastWindowKey = null
    }

    private fun evictColdEntries(keepUri: Uri, player: ExoPlayer?) {
        val targetSize = (MAX_DIRECT_FILE_URI_ENTRIES * 3) / 4
        val protectedUris = HashSet<Uri>(16)
        protectedUris.add(keepUri)
        if ((player != null) && (Looper.myLooper() == player.applicationLooper)) {
            val count = player.mediaItemCount
            if (count > 0) {
                val cur = player.currentMediaItemIndex.coerceIn(0, count - 1)
                val start = (cur - DIRECT_URI_WINDOW_BEHIND).coerceAtLeast(0)
                val end = (cur + DIRECT_URI_WINDOW_AHEAD).coerceAtMost(count - 1)
                for (idx in start..end) {
                    player.getMediaItemAt(idx).localConfiguration?.uri?.let(protectedUris::add)
                }
            }
        }
        val iterator = map.entries.iterator()
        while (iterator.hasNext() && (map.size > targetSize)) {
            if (iterator.next().key !in protectedUris) {
                iterator.remove()
            }
        }
    }
}

// ═══ Direct-File-First & WebDAV DataSource ═══
internal class DirectFileFirstDataSourceFactory(
    context: Context,
    private val uriIndex: DirectFileUriIndex,
    private val webDavFactoryProvider: Lazy<DataSource.Factory>,
) : DataSource.Factory {
    private val defaultFactory = DefaultDataSource.Factory(context.applicationContext)
    private val fileFactory = FileDataSource.Factory()

    override fun createDataSource(): DataSource = DirectFileFirstDataSource(
        defaultDataSource = defaultFactory.createDataSource(),
        fileDataSource = fileFactory.createDataSource(),
        webDavFactoryProvider = webDavFactoryProvider,
        uriIndex = uriIndex,
    )
}

private class DirectFileFirstDataSource(
    private val defaultDataSource: DataSource,
    private val fileDataSource: DataSource,
    private val webDavFactoryProvider: Lazy<DataSource.Factory>,
    private val uriIndex: DirectFileUriIndex,
) : DataSource {
    private var activeSource: DataSource? = null
    private var webDavDataSource: DataSource? = null
    private val transferListeners = ArrayList<TransferListener>(2)

    override fun addTransferListener(transferListener: TransferListener) {
        defaultDataSource.addTransferListener(transferListener)
        fileDataSource.addTransferListener(transferListener)
        transferListeners.add(transferListener)
        webDavDataSource?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        if (isWebDavUri(dataSpec.uri)) {
            val cached = webDavDataSource ?: webDavFactoryProvider.value.createDataSource().also { created ->
                transferListeners.forEach { created.addTransferListener(it) }
                webDavDataSource = created
            }
            val bytes = cached.open(dataSpec)
            activeSource = cached
            return bytes
        }
        val mappedPath = uriIndex[dataSpec.uri]
        if (!mappedPath.isNullOrBlank()) {
            val file = File(mappedPath)
            if (file.isFile && file.canRead()) {
                try {
                    val fileSpec = dataSpec.buildUpon().setUri(Uri.fromFile(file)).build()
                    val bytes = fileDataSource.open(fileSpec)
                    activeSource = fileDataSource
                    return bytes
                } catch (ignored: Exception) {
                    runCatching { fileDataSource.close() }
                }
            }
        }
        val bytes = defaultDataSource.open(dataSpec)
        activeSource = defaultDataSource
        return bytes
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        activeSource?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = activeSource?.uri

    override fun close() {
        val src = activeSource
        activeSource = null
        src?.close()
    }
}

// ═══ Player Factory & Bundle ═══
internal data class PlaybackEngineBundle(
    val player: ExoPlayer,
    val usbDacAudioSink: UsbDacAudioSink,
    val hybridFfmpegRenderer: HybridFfmpegAudioRenderer?,
    val sourceFormatRenderers: CopyOnWriteArrayList<SourceFormatTrackingAudioRenderer>,
    val uriIndex: DirectFileUriIndex,
)

internal object PlaybackEngineFactory {
    fun create(
        context: Context,
        playbackLooper: Looper,
        initialRepeatMode: Int,
        pauseOnDisconnect: Boolean,
        skipSilenceEnabled: Boolean,
        routingContextProvider: () -> DecoderRoutingContext,
        onLiveRouteChanged: (oldId: Int, newId: Int, isOffload: Boolean) -> Unit,
        onClockAnomaly: (reason: String, isOffload: Boolean) -> Unit,
        onWarmUpCompleted: () -> Unit,
        onStreamBufferDiscarded: (anchorPosMs: Long?, reason: String) -> Unit,
        onUsbDacUnplugged: (sink: UsbDacAudioSink) -> Unit,
    ): PlaybackEngineBundle {
        val sourceFormatRenderers = CopyOnWriteArrayList<SourceFormatTrackingAudioRenderer>()
        var createdUsbSink: UsbDacAudioSink? = null
        var createdHybridFfmpeg: HybridFfmpegAudioRenderer? = null

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                ctx: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val baseBufferProvider = DefaultAudioTrackBufferSizeProvider.Builder()
                    .setMinPcmBufferDurationUs(HAL_TARGET_PCM_BUFFER_DURATION_US)
                    .setMaxPcmBufferDurationUs(HAL_TARGET_PCM_BUFFER_DURATION_US)
                    .setOffloadBufferDurationUs(HAL_OFFLOAD_BUFFER_DURATION_US)
                    .build()
                val boundedBufferProvider = DefaultAudioSink.AudioTrackBufferSizeProvider {
                        minBufferSizeInBytes,
                        encoding,
                        outputMode,
                        pcmFrameSize,
                        sampleRate,
                        bitrate,
                        maxAudioTrackPlaybackSpeed,
                    ->
                    val target = baseBufferProvider.getBufferSizeInBytes(
                        minBufferSizeInBytes,
                        encoding,
                        outputMode,
                        pcmFrameSize,
                        sampleRate,
                        bitrate,
                        maxAudioTrackPlaybackSpeed,
                    )
                    if ((outputMode == DefaultAudioSink.OUTPUT_MODE_PCM) && (pcmFrameSize > 0)) {
                        val cap = maxOf(minBufferSizeInBytes * 2, HAL_MAX_PCM_BUFFER_BYTES)
                        val clamped = minOf(target, cap).coerceAtLeast(minBufferSizeInBytes)
                        val aligned = clamped - (clamped % pcmFrameSize)
                        if (aligned >= minBufferSizeInBytes) aligned else minBufferSizeInBytes
                    } else {
                        target
                    }
                }
                val rawOutputProvider = AudioTrackAudioOutputProvider.Builder(ctx)
                    .setAudioTrackBufferSizeProvider(boundedBufferProvider)
                    .setAudioOffloadSupportProvider(DefaultAudioOffloadSupportProvider(ctx))
                    .build()
                val guardedOutputProvider = ClockGuardedAudioOutputProvider(
                    delegate = rawOutputProvider,
                    onActiveRouteChanged = onLiveRouteChanged,
                    onClockAnomaly = onClockAnomaly,
                )
                val defaultSink = DefaultAudioSink.Builder(ctx)
                    .setEnableFloatOutput(true)
                    .setEnableAudioOutputPlaybackParameters(false)
                    .setAudioOutputProvider(guardedOutputProvider)
                    .build()
                return UsbDacAudioSink(defaultSink).also { sink ->
                    sink.pauseOnUsbUnplug = pauseOnDisconnect
                    sink.onWarmUpCompleted = onWarmUpCompleted
                    sink.onStreamBufferDiscarded = onStreamBufferDiscarded
                    sink.onUsbDacUnpluggedDuringPlayback = { onUsbDacUnplugged(sink) }
                    createdUsbSink = sink
                }
            }

            override fun buildAudioRenderers(
                ctx: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                val usbSink = audioSink as? UsbDacAudioSink
                val ffmpegRaw = FfmpegAudioRenderer(eventHandler, eventListener, audioSink)
                val hybridFfmpeg = HybridFfmpegAudioRenderer(
                    delegate = ffmpegRaw,
                    audioSink = audioSink,
                    routingContextProvider = routingContextProvider,
                ).also { createdHybridFfmpeg = it }
                val mediaCodec = MediaCodecAudioRenderer(
                    ctx,
                    codecAdapterFactory,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    eventListener,
                    audioSink,
                )

                sourceFormatRenderers.clear()
                if (usbSink != null) {
                    val trackedFfmpeg = SourceFormatTrackingAudioRenderer(hybridFfmpeg) { fmt ->
                        usbSink.onDecoderInputFormat(fmt)
                    }
                    val trackedMediaCodec = SourceFormatTrackingAudioRenderer(mediaCodec) { fmt ->
                        usbSink.onDecoderInputFormat(fmt)
                    }
                    sourceFormatRenderers.add(trackedFfmpeg)
                    sourceFormatRenderers.add(trackedMediaCodec)
                    out.add(trackedFfmpeg)
                    out.add(trackedMediaCodec)
                } else {
                    out.add(hybridFfmpeg)
                    out.add(mediaCodec)
                }
            }
        }.apply {
            setEnableAudioFloatOutput(true)
            setEnableAudioOutputPlaybackParameters(false)
        }

        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_NONE)
            .build()

        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowMem = (activityManager?.memoryClass ?: 512) <= LOW_MEM_CLASS_THRESHOLD_MB
        val targetBytes = if (isLowMem) TARGET_BUFFER_BYTES_LOW_MEM else TARGET_BUFFER_BYTES
        val loadControl = DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE))
            .setBackBuffer(BACK_BUFFER_DURATION_MS, false)
            .setTargetBufferBytes(targetBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            )
            .build()

        val uriIndex = DirectFileUriIndex()
        val appContext = context.applicationContext
        val webDavFactoryProvider = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            val rawFactory = WebDavDataSource.Factory(
                accountRepository = WebDavAccountRepository.getInstance(appContext),
                clientFactory = WebDavHttpClientFactory.getInstance(),
            )
            WebDavOfflineCacheManager.getInstance(appContext).wrapDataSourceFactory(rawFactory)
        }
        val dataSourceFactory = DirectFileFirstDataSourceFactory(
            context = appContext,
            uriIndex = uriIndex,
            webDavFactoryProvider = webDavFactoryProvider,
        )

        val player = ExoPlayer.Builder(context, renderersFactory)
            .setLooper(playbackLooper)
            .setTrackSelector(DefaultTrackSelector(context))
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, WavFloatFixExtractorsFactory()))
            .setAudioAttributes(audioAttributes, false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setHandleAudioBecomingNoisy(false)
            .setLoadControl(loadControl)
            .build().apply {
                shuffleModeEnabled = false
                repeatMode = initialRepeatMode
                playbackParameters = PlaybackParameters.DEFAULT
                volume = 1.0f
                this.skipSilenceEnabled = skipSilenceEnabled
            }

        val resolvedSink = checkNotNull(createdUsbSink) { "UsbDacAudioSink was not initialized by PlayDepthRenderersFactory" }
        return PlaybackEngineBundle(
            player = player,
            usbDacAudioSink = resolvedSink,
            hybridFfmpegRenderer = createdHybridFfmpeg,
            sourceFormatRenderers = sourceFormatRenderers,
            uriIndex = uriIndex,
        )
    }
}
