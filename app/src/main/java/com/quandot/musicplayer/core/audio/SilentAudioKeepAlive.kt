/**
 * SilentAudioKeepAlive — Sub-audible streaming AudioTrack heartbeat for OEM background protection.
 *
 * @remarks
 * Because `UsbDacAudioSink` writes raw PCM directly to Linux `usbdevfs`, Android's AudioFlinger
 * sees zero active tracks and reports `AudioManager.isMusicActive() == false`. Aggressive OEM
 * process managers (OneUI, HarmonyOS/EMUI `PowerGenie`/`iAware`, HyperOS, ColorOS, OriginOS)
 * freeze or `SIGKILL` backgrounded players that lack an actively streaming, non-zero-gain
 * `MixerThread` `AudioTrack`.
 *
 * Uses `MODE_STREAM` with default `PERFORMANCE_MODE_NONE` (so AudioFlinger stays in `MixerThread`
 * rather than Deep Buffer HAL), a ~400 ms buffer fed in 200 ms slices (~5 writes/sec), and a
 * seamless 1-second dual-infrasonic `19 Hz + 23 Hz` sine table (`A = 6 LSB`, `setVolume(0.01f)`,
 * ~`-115 dBFS` RMS — well below speaker hearing/roll-off while reliably defeating OEM zero-energy
 * filters). Pins strictly to `TYPE_BUILTIN_SPEAKER` and monitors `OnRoutingChangedListener` to
 * abort immediately if AudioFlinger ever routes onto `TYPE_USB_HEADSET`/`TYPE_USB_DEVICE`.
 *
 * @see OemPowerPolicy
 * @see UsbDacManager
 * @see com.quandot.musicplayer.service.PlaybackService
 */
package com.quandot.musicplayer.core.audio

// External SDK / Jetpack / third-party libraries
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

// Internal modules
import com.quandot.musicplayer.core.common.PDLog

// ═══ Constants ═══
private const val SAMPLE_RATE_HZ = 48_000
private const val CHUNK_DURATION_MS = 200
private const val CHUNK_SAMPLES = (SAMPLE_RATE_HZ * CHUNK_DURATION_MS) / 1_000 // 9,600 frames = 5 writes/sec
private const val SLICES_PER_SECOND = 1_000 / CHUNK_DURATION_MS // 5 slices = exact 1.0 s (19 & 23 integer cycles)
private const val BYTES_PER_MONO_16BIT_FRAME = 2
private const val MIN_STREAM_BUFFER_MULTIPLIER = 2 // >= 400 ms buffer against background CPU throttling

// 19 Hz + 23 Hz at 6.0 LSB each (~-74.7 dBFS RMS) * 0.01f (-40 dB) = ~-114.7 dBFS RMS
private const val TONE_FREQ_A_HZ = 19.0
private const val TONE_FREQ_B_HZ = 23.0
private const val TONE_AMPLITUDE_LSB = 6.0
private const val SUB_AUDIBLE_TRACK_VOLUME = 0.01f

private const val WRITER_JOIN_TIMEOUT_MS = 350L
private const val RECOVERY_BASE_DELAY_MS = 600L
private const val RECOVERY_MAX_DELAY_MS = 4_800L
private const val MAX_RECOVERY_ATTEMPTS = 5
private const val STABLE_RUN_RESET_MS = 2_500L

// ═══ Keep-Alive Controller ═══
class SilentAudioKeepAlive(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val controlExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "SilentKeepAliveCtrl").apply { isDaemon = true }
    }
    private val desiredActive = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val streamRunning = AtomicBoolean(false)
    private var silentTrack: AudioTrack? = null
    private var activeRoutingListener: AudioRouting.OnRoutingChangedListener? = null
    private var writerThread: Thread? = null
    private var recoveryFuture: ScheduledFuture<*>? = null
    private val consecutiveFailures = AtomicInteger(0)

    // Precompute once lazily: 5 slices x 9,600 samples = 48,000 samples (exact 1.0 s seamless loop)
    private val dualToneSlices: Array<ShortArray> by lazy(LazyThreadSafetyMode.NONE) { buildDualInfrasonicSlices() }

    /**
     * Starts or stops the sub-audible `MODE_STREAM` speaker heartbeat idempotently off the caller thread.
     */
    fun setActive(active: Boolean) {
        if (released.get()) return
        desiredActive.set(active)
        if (!active) consecutiveFailures.set(0)
        runCatching {
            controlExecutor.execute { applyDesiredState() }
        }
    }

    /**
     * Stops the writer thread and releases any active silent keep-alive track cleanly.
     */
    fun release() {
        desiredActive.set(false)
        released.set(true)
        runCatching {
            controlExecutor.execute { releaseLocked() }
        }
        controlExecutor.shutdown()
    }

    // ═══ Lifecycle & Recovery ═══
    @Synchronized
    private fun applyDesiredState() {
        cancelRecoveryLocked()
        if (released.get() || !desiredActive.get()) {
            releaseLocked()
            return
        }
        val existing = silentTrack
        if ((existing != null) && streamRunning.get() && (existing.playState == AudioTrack.PLAYSTATE_PLAYING)) {
            return
        }

        val speakerDevice = findBuiltinSpeakerDevice() ?: run {
            PDLog.w(PDLog.PLAYBACK, "KEEPALIVE_SKIP", "reason=no_builtin_speaker")
            return
        }

        releaseLocked()
        if (released.get() || !desiredActive.get()) return
        try {
            val chunkBytes = CHUNK_SAMPLES * BYTES_PER_MONO_16BIT_FRAME
            val minBufBytes = AudioTrack.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(chunkBytes)
            val bufferBytes = maxOf(minBufBytes * MIN_STREAM_BUFFER_MULTIPLIER, chunkBytes * 2)

            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE_HZ)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            // Pin explicitly to built-in speaker BEFORE play() so AudioFlinger never claims USB_HEADSET
            track.preferredDevice = speakerDevice
            val routingListener = AudioRouting.OnRoutingChangedListener { routing ->
                val dev = routing.routedDevice ?: return@OnRoutingChangedListener
                if (isUsbOutputDevice(dev)) {
                    PDLog.w(PDLog.PLAYBACK, "KEEPALIVE_USB_ROUTE_ABORT", "type=${dev.type} id=${dev.id}")
                    runCatching {
                        controlExecutor.execute { onUnsafeRoutingDetected() }
                    }
                }
            }
            track.addOnRoutingChangedListener(routingListener, mainHandler)
            track.setVolume(SUB_AUDIBLE_TRACK_VOLUME)
            track.play()

            val routedAfterPlay = track.routedDevice
            if ((routedAfterPlay != null) && isUsbOutputDevice(routedAfterPlay)) {
                PDLog.w(PDLog.PLAYBACK, "KEEPALIVE_USB_ROUTE_ABORT", "phase=play type=${routedAfterPlay.type}")
                runCatching { track.removeOnRoutingChangedListener(routingListener) }
                runCatching { track.stop(); track.release() }
                scheduleRecoveryLocked()
                return
            }

            val slices = dualToneSlices
            streamRunning.set(true)
            silentTrack = track
            activeRoutingListener = routingListener

            val thread = Thread(
                {
                    // Run at default priority: 400 ms buffer only needs ~5 writes/sec and must not preempt USB ISO/decoder threads.
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
                    var sliceIndex = 0
                    var cleanRunStartMs = System.currentTimeMillis()
                    var exitedByWriteError = false
                    try {
                        while (streamRunning.get()) {
                            val pcmChunk = slices[sliceIndex]
                            sliceIndex = (sliceIndex + 1) % slices.size
                            val written = try {
                                track.write(pcmChunk, 0, pcmChunk.size, AudioTrack.WRITE_BLOCKING)
                            } catch (_: Throwable) {
                                -1
                            }
                            if (written < 0) {
                                exitedByWriteError = streamRunning.get()
                                break
                            }
                            if (written == 0) {
                                try {
                                    Thread.sleep(20L)
                                } catch (_: InterruptedException) {
                                    break
                                }
                            } else if ((System.currentTimeMillis() - cleanRunStartMs) >= STABLE_RUN_RESET_MS) {
                                consecutiveFailures.set(0)
                                cleanRunStartMs = Long.MAX_VALUE
                            }
                        }
                    } finally {
                        streamRunning.set(false)
                        if (exitedByWriteError && desiredActive.get() && !released.get()) {
                            runCatching { controlExecutor.execute { onWriterErrorExited() } }
                        }
                    }
                },
                "SilentKeepAliveAudio",
            ).apply {
                isDaemon = true
                start()
            }
            writerThread = thread

            PDLog.i(
                PDLog.PLAYBACK,
                "KEEPALIVE_START",
                "mode=STREAM bufB=$bufferBytes vol=$SUB_AUDIBLE_TRACK_VOLUME speakerId=${speakerDevice.id}",
            )
        } catch (t: Throwable) {
            PDLog.w(PDLog.PLAYBACK, "KEEPALIVE_START_ERR", "err=${t.message}", t)
            releaseLocked()
            scheduleRecoveryLocked()
        }
    }

    @Synchronized
    private fun onUnsafeRoutingDetected() {
        releaseLocked()
        scheduleRecoveryLocked()
    }

    @Synchronized
    private fun onWriterErrorExited() {
        if (!desiredActive.get() || released.get()) return
        PDLog.w(PDLog.PLAYBACK, "KEEPALIVE_WRITE_ERR", "attempt=${consecutiveFailures.get() + 1}")
        releaseLocked()
        scheduleRecoveryLocked()
    }

    private fun scheduleRecoveryLocked() {
        if (released.get() || !desiredActive.get()) return
        val failures = consecutiveFailures.get()
        if (failures >= MAX_RECOVERY_ATTEMPTS) {
            PDLog.w(PDLog.PLAYBACK, "KEEPALIVE_RECOVERY_GAVE_UP", "failures=$failures")
            return
        }
        val shift = failures.coerceAtMost(3)
        val delayMs = (RECOVERY_BASE_DELAY_MS shl shift).coerceAtMost(RECOVERY_MAX_DELAY_MS)
        consecutiveFailures.incrementAndGet()
        cancelRecoveryLocked()
        recoveryFuture = runCatching {
            controlExecutor.schedule({ applyDesiredState() }, delayMs, TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    private fun cancelRecoveryLocked() {
        runCatching { recoveryFuture?.cancel(false) }
        recoveryFuture = null
    }

    @Synchronized
    private fun releaseLocked() {
        val track = silentTrack
        val routingListener = activeRoutingListener
        val thread = writerThread
        streamRunning.set(false)
        silentTrack = null
        activeRoutingListener = null
        writerThread = null
        if ((track == null) && (thread == null)) return

        if (track != null) {
            if (routingListener != null) {
                runCatching { track.removeOnRoutingChangedListener(routingListener) }
            }
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
                track.stop()
            }
        }

        if (thread != null && thread !== Thread.currentThread()) {
            runCatching {
                thread.interrupt()
                thread.join(WRITER_JOIN_TIMEOUT_MS)
            }
        }

        if (track != null) {
            runCatching { track.release() }
        }
        PDLog.i(PDLog.PLAYBACK, "KEEPALIVE_STOP")
    }

    // ═══ Private Helpers ═══
    private fun findBuiltinSpeakerDevice(): AudioDeviceInfo? {
        val am = audioManager ?: return null
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.isSink && it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    private fun isUsbOutputDevice(device: AudioDeviceInfo): Boolean =
        device.type == AudioDeviceInfo.TYPE_USB_HEADSET || device.type == AudioDeviceInfo.TYPE_USB_DEVICE

    /**
     * Generates 5 contiguous 200 ms PCM16 slices totaling 1.0 second of dual-infrasonic
     * `19 Hz + 23 Hz` sine waves (~-115 dBFS RMS after track gain) with exact integer cycles
     * so slice wrap-around is phase-continuous and zero-DC without audible clicks.
     */
    private fun buildDualInfrasonicSlices(): Array<ShortArray> {
        val twoPiOverRateA = (2.0 * PI * TONE_FREQ_A_HZ) / SAMPLE_RATE_HZ
        val twoPiOverRateB = (2.0 * PI * TONE_FREQ_B_HZ) / SAMPLE_RATE_HZ
        return Array(SLICES_PER_SECOND) { sliceIdx ->
            val baseSample = sliceIdx * CHUNK_SAMPLES
            ShortArray(CHUNK_SAMPLES) { offset ->
                val n = (baseSample + offset).toDouble()
                val v = TONE_AMPLITUDE_LSB * (sin(twoPiOverRateA * n) + sin(twoPiOverRateB * n))
                v.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
    }
}
