/** AppLogManager — Ring-buffered diagnostics logger, native UAC log drainer, and report exporter. */
package com.quandot.musicplayer.core.common

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.edit
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

import com.quandot.musicplayer.BuildConfig
import com.quandot.musicplayer.core.audio.UsbDacManager
import com.quandot.musicplayer.core.audio.UsbDacNative
import com.quandot.musicplayer.core.audio.UsbDacState
import com.quandot.musicplayer.core.audio.UsbDacStatus
import com.quandot.musicplayer.core.bluetooth.PlayDepthBluetoothCodecManager
import com.quandot.musicplayer.core.bluetooth.hiddenapi.LdacBitrateFormatter
import com.quandot.musicplayer.core.model.PlaybackOptionsStore

// ═══ Models ═══
data class DebugLogStats(
    val enabled: Boolean = BuildConfig.DEBUG,
    val fileSizeBytes: Long = 0L,
    val lineCount: Int = 0,
)

data class PlaybackDiagnosticsSnapshot(
    val playbackStateLabel: String = "IDLE",
    val playWhenReady: Boolean = false,
    val isPlaying: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = 0,
    val playbackSpeed: Float = 1.0f,
    val playbackPitch: Float = 1.0f,
    val currentTitle: String = "",
    val currentArtist: String = "",
    val sourceSpecs: String = "",
    val exoAudioFormat: String = "none",
    val audioSessionId: Int = 0,
    val wakeLockHeld: Boolean = false,
    val mediaSessionVolume: String = "N/A",
    val activeAudioSinkMode: String = "Unknown",
    val activeUsbDirectDetail: String = "Inactive",
    val lastAudioTrackConfig: String = "None",
    val bitPerfectMixerStatus: String = "Not configured",
    val lastPlayerError: String = "None",
)

private data class LiveUsbTelemetrySnapshot(
    val dac: UsbDacState,
    val directReady: Boolean,
    val uacVersion: Int,
    val outputMode: Int,
    val dspFlags: Int,
    val activeSampleRate: Int,
    val activeBitDepth: Int,
    val activeChannels: Int,
    val hasHardwareVolume: Boolean,
    val hardwareVolumeMinDb256: Int,
    val hardwareVolumeMaxDb256: Int,
    val hardwareVolumeResDb256: Int,
    val softwareVolumeBypassed: Boolean,
    val clockSyncMode: Int,
    val feedbackLocked: Boolean,
    val clockDriftPpmX10: Int,
    val framesWritten: Long,
    val underrunCount: Long,
    val stallCount: Long,
    val maxStallMs: Long,
    val jitterCount: Long,
    val maxUrbGapMs: Long,
    val streamingTid: Int,
    val ringAvailBytes: Int,
    val ringFreeBytes: Int,
)

// ═══ Constants & Lookup Tables ═══
private const val PREFS_NAME = "music_playback_prefs"
private const val KEY_DEBUG_LOGGING_ENABLED = "debug_logging_enabled"
private const val MAX_LOG_FILE_BYTES = 2L * 1024L * 1024L
private const val MAX_MEMORY_LINES = 250
private const val LOG_DIR_NAME = "logs"
private const val EXPORT_DIR_NAME = "export"
private const val CURRENT_LOG_FILE = "playdepth_debug.log"
private const val PREV_LOG_FILE = "playdepth_debug_prev.log"
private const val SUMMARY_BUILDER_CAPACITY = 4096
private const val REPORT_BUILDER_CAPACITY = 64 * 1024
private const val LOGCAT_QUERY_LINES = 1500
private const val LOGCAT_TAIL_LINES = 200
private const val LOGCAT_WAIT_SECONDS = 2L
private const val SUMMARY_PREVIEW_LIMIT = 60
private const val MAX_EXPORT_LOG_LINES = 1200
private const val DUPLICATE_COALESCE_WINDOW_MS = 5_000L
private const val LOGGER_THREAD_NAME = "PlayDepthLogger"
private const val WRITER_QUEUE_CAPACITY = 512

private val IGNORED_LOGCAT_TAGS = listOf(
    " gralloc4:",
    " BLASTBufferQueue:",
    " BufferQueueConsumer:",
    " OpenGLRenderer:",
    " MIUIInput:",
    " HandWritingStubImpl:",
    "SkJpegCodec::onGetPixels",
    " PipelineWatcher:",
    " BufferPoolAccessor2.0:",
    " CCodecBufferChannel: elapsed:",
    " libPerfCtl:",
    "[onConstructor]: an error ged handle",
    " Choreographer: Frame time is ",
    " VRI[",
    " DecorView[",
)

private val DSP_FLAG_NAMES = listOf(
    UsbDacNative.DSP_FLAG_RESAMPLER to "RESAMPLER",
    UsbDacNative.DSP_FLAG_DITHER_TPDF to "DITHER_TPDF",
    UsbDacNative.DSP_FLAG_DSD_TO_PCM to "DSD_TO_PCM",
    UsbDacNative.DSP_FLAG_CHANNEL_DOWNMIX to "CHANNEL_DOWNMIX",
    UsbDacNative.DSP_FLAG_CHANNEL_MONO_TO_STEREO to "MONO_TO_STEREO",
    UsbDacNative.DSP_FLAG_SW_VOLUME to "SW_VOLUME",
    UsbDacNative.DSP_FLAG_DOP_PACKING to "DOP_PACKING",
    UsbDacNative.DSP_FLAG_ZERO_PADDING to "ZERO_PADDING",
    UsbDacNative.DSP_FLAG_FLOAT_TO_PCM to "FLOAT_TO_PCM",
    UsbDacNative.DSP_FLAG_PEQ to "PEQ",
    UsbDacNative.DSP_FLAG_CROSSFEED to "CROSSFEED",
    UsbDacNative.DSP_FLAG_STEREO_TOOLS to "STEREO_TOOLS",
    UsbDacNative.DSP_FLAG_LIMITER to "LIMITER",
    UsbDacNative.DSP_FLAG_COMPRESSOR to "COMPRESSOR",
    UsbDacNative.DSP_FLAG_SURROUND to "SURROUND",
)

private val OUTPUT_MODE_NAMES = mapOf(
    UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT to "PCM_BIT_PERFECT",
    UsbDacNative.OUTPUT_MODE_PCM_DSP to "PCM_DSP",
    UsbDacNative.OUTPUT_MODE_DOP to "DOP",
    UsbDacNative.OUTPUT_MODE_NATIVE_DSD to "NATIVE_DSD",
    UsbDacNative.OUTPUT_MODE_DSD_TO_PCM to "DSD_TO_PCM",
)

private val CLOCK_SYNC_MODE_NAMES = mapOf(
    UsbDacNative.SYNC_MODE_ASYNC_FEEDBACK to "ASYNC_FEEDBACK",
    UsbDacNative.SYNC_MODE_ADAPTIVE to "ADAPTIVE",
    UsbDacNative.SYNC_MODE_SYNCHRONOUS to "SYNCHRONOUS",
    UsbDacNative.SYNC_MODE_WATCHDOG_FALLBACK to "WATCHDOG_FALLBACK",
)

private val DSD_MODE_NAMES = mapOf(
    UsbDacNative.DSD_MODE_AUTO to "AUTO",
    UsbDacNative.DSD_MODE_NATIVE to "NATIVE",
    UsbDacNative.DSD_MODE_DOP to "DOP",
    UsbDacNative.DSD_MODE_PCM_DECIMATE to "PCM_DECIMATE",
)

private val RESAMPLER_QUALITY_NAMES = mapOf(
    UsbDacNative.RESAMPLER_QUALITY_MEDIUM to "MEDIUM",
    UsbDacNative.RESAMPLER_QUALITY_HIGH to "HIGH",
    UsbDacNative.RESAMPLER_QUALITY_ULTRA to "ULTRA",
)

private val NATIVE_ENCODING_NAMES = mapOf(
    UsbDacNative.ENCODING_PCM_16BIT to "PCM_16",
    UsbDacNative.ENCODING_PCM_24BIT to "PCM_24",
    UsbDacNative.ENCODING_PCM_32BIT to "PCM_32",
    UsbDacNative.ENCODING_PCM_FLOAT to "PCM_FLOAT",
    UsbDacNative.ENCODING_DSD_U8 to "DSD_U8",
    UsbDacNative.ENCODING_DSD_U32_BE to "DSD_U32_BE",
    UsbDacNative.ENCODING_DSD_U32_LE to "DSD_U32_LE",
)

private val AUDIO_MODE_NAMES = mapOf(
    AudioManager.MODE_NORMAL to "MODE_NORMAL",
    AudioManager.MODE_RINGTONE to "MODE_RINGTONE",
    AudioManager.MODE_IN_CALL to "MODE_IN_CALL",
    AudioManager.MODE_IN_COMMUNICATION to "MODE_IN_COMMUNICATION",
)

@SuppressLint("InlinedApi")
private val MIXER_BEHAVIOR_NAMES = mapOf(
    AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT to "BIT_PERFECT",
    AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT to "DEFAULT",
)

@SuppressLint("InlinedApi")
private val AUDIO_DEVICE_TYPE_NAMES = mapOf(
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE to "BUILTIN_EARPIECE",
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER to "BUILTIN_SPEAKER",
    AudioDeviceInfo.TYPE_WIRED_HEADSET to "WIRED_HEADSET",
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES to "WIRED_HEADPHONES",
    AudioDeviceInfo.TYPE_LINE_ANALOG to "LINE_ANALOG",
    AudioDeviceInfo.TYPE_LINE_DIGITAL to "LINE_DIGITAL",
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO to "BLUETOOTH_SCO",
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to "BLUETOOTH_A2DP",
    AudioDeviceInfo.TYPE_HDMI to "HDMI",
    AudioDeviceInfo.TYPE_HDMI_ARC to "HDMI_ARC",
    AudioDeviceInfo.TYPE_USB_DEVICE to "USB_DEVICE",
    AudioDeviceInfo.TYPE_USB_ACCESSORY to "USB_ACCESSORY",
    AudioDeviceInfo.TYPE_DOCK to "DOCK",
    AudioDeviceInfo.TYPE_FM to "FM",
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE to "BUILTIN_SPEAKER_SAFE",
    AudioDeviceInfo.TYPE_TELEPHONY to "TELEPHONY",
    AudioDeviceInfo.TYPE_USB_HEADSET to "USB_HEADSET",
    AudioDeviceInfo.TYPE_HEARING_AID to "HEARING_AID",
    AudioDeviceInfo.TYPE_BLE_HEADSET to "BLE_HEADSET",
    AudioDeviceInfo.TYPE_BLE_SPEAKER to "BLE_SPEAKER",
    AudioDeviceInfo.TYPE_HDMI_EARC to "HDMI_EARC",
)

@SuppressLint("InlinedApi")
private val AUDIO_ENCODING_NAMES = mapOf(
    AudioFormat.ENCODING_PCM_16BIT to "PCM_16",
    AudioFormat.ENCODING_PCM_8BIT to "PCM_8",
    AudioFormat.ENCODING_PCM_FLOAT to "PCM_FLOAT",
    AudioFormat.ENCODING_PCM_24BIT_PACKED to "PCM_24",
    AudioFormat.ENCODING_PCM_32BIT to "PCM_32",
    AudioFormat.ENCODING_MP3 to "MP3",
    AudioFormat.ENCODING_AAC_LC to "AAC_LC",
    AudioFormat.ENCODING_DTS to "DTS",
    AudioFormat.ENCODING_DTS_HD to "DTS_HD",
    AudioFormat.ENCODING_DOLBY_TRUEHD to "TRUEHD",
    AudioFormat.ENCODING_AC3 to "AC3",
    AudioFormat.ENCODING_E_AC3 to "EAC3",
    AudioFormat.ENCODING_OPUS to "OPUS",
    AudioFormat.ENCODING_DSD to "DSD",
)

// ═══ Singleton Logger ═══
object AppLogManager {
    private val writerExecutor = ThreadPoolExecutor(
        1,
        1,
        15L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(WRITER_QUEUE_CAPACITY),
        { r -> Thread(r, LOGGER_THREAD_NAME).apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    private val fileLock = Any()
    private val memoryLock = Any()
    private val recentLines = ArrayDeque<String>(MAX_MEMORY_LINES)
    private val lineTimeFormat = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US) }
    private val fileStampFormat = ThreadLocal.withInitial { SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US) }
    private val _stats = MutableStateFlow(DebugLogStats())

    val stats: StateFlow<DebugLogStats> = _stats.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var isInitialized = false

    @Volatile
    private var loggingEnabled = BuildConfig.DEBUG

    @Volatile
    private var crashHandlerInstalled = false

    @Volatile
    private var statsHydrated = false

    @Volatile
    var serviceSnapshotProvider: (() -> PlaybackDiagnosticsSnapshot)? = null

    @Volatile
    private var sinkModeSummary: String = "Uninitialized"

    @Volatile
    private var sinkDirectDetail: String = "Inactive"

    @Volatile
    private var lastAudioTrackSummary: String = "None"

    @Volatile
    private var lastMixerAttrSummary: String = "Not checked"

    @Volatile
    private var lastPlaybackErrSummary: String = "None"

    private var cachedLineCount = 0
    private var lastEventKey: String? = null
    private var lastEventTimeMs: Long = 0L
    private var lastSuppressedLevel: String = "I"
    private var lastSuppressedTag: String = ""
    private var suppressedDuplicateCount: Int = 0

    // ═══ Lifecycle & State Updates ═══
    fun isEnabled(): Boolean = loggingEnabled

    fun updateAudioTrackInfo(summary: String) {
        lastAudioTrackSummary = summary
    }

    fun updateBitPerfectMixerStatus(summary: String) {
        lastMixerAttrSummary = summary
    }

    fun updateLastPlayerError(summary: String) {
        lastPlaybackErrSummary = summary
    }

    fun updateSinkState(mode: String, directDetail: String) {
        sinkModeSummary = mode
        sinkDirectDetail = directDetail
    }

    fun getCurrentSinkSummary(): Pair<String, String> = sinkModeSummary to sinkDirectDetail
    fun getLastAudioTrackSummary(): String = lastAudioTrackSummary
    fun getLastMixerAttrSummary(): String = lastMixerAttrSummary
    fun getLastPlayerErrorSummary(): String = lastPlaybackErrSummary
    fun audioDeviceTypeName(type: Int): String = AUDIO_DEVICE_TYPE_NAMES[type] ?: "TYPE_$type"

    fun init(context: Context) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            val ctx = context.applicationContext
            appContext = ctx
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            loggingEnabled = prefs.getBoolean(KEY_DEBUG_LOGGING_ENABLED, BuildConfig.DEBUG)
            _stats.value = _stats.value.copy(enabled = loggingEnabled)
            installCrashHandler()
            isInitialized = true
            if (loggingEnabled) {
                refreshStatsAsync()
                PDLog.i(
                    PDLog.UI,
                    "LOGGER_INIT",
                    "enabled=true pid=${Process.myPid()} app=${getAppVersionLabel()} sdk=${Build.VERSION.SDK_INT}",
                )
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        loggingEnabled = enabled
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit {
            putBoolean(KEY_DEBUG_LOGGING_ENABLED, enabled)
        }
        _stats.value = _stats.value.copy(enabled = enabled)
        if (enabled) {
            if (!statsHydrated) refreshStatsAsync()
            PDLog.i(PDLog.UI, "LOGGER_STATE", "enabled=true")
        } else {
            val msg = "LOGGER_STATE | enabled=false"
            Log.i(PDLog.UI, msg)
            appendForcedLine("I", PDLog.UI, msg)
        }
    }

    // ═══ Structured Logging & Ring Buffer ═══
    fun recordStructured(level: String, tag: String, message: String, throwable: Throwable? = null) {
        if (!loggingEnabled) return
        val fullMessage = if (throwable != null) {
            "$message\n${Log.getStackTraceString(throwable).trimEnd()}"
        } else {
            message
        }
        appendForcedLine(level, tag, fullMessage)
    }

    fun drainNativeLogs() {
        if (!loggingEnabled || !UsbDacNative.isLibraryLoaded) return
        val rawLines = runCatching { UsbDacNative.nativeDrainLogs() }.getOrNull() ?: return
        val nativeLines = rawLines.filter { it.isNotEmpty() }
        if (nativeLines.isEmpty()) return
        synchronized(memoryLock) {
            for (line in nativeLines) pushMemoryLineLocked(line)
        }
        val joined = nativeLines.joinToString(separator = "\n", postfix = "\n")
        writerExecutor.execute { appendRawToDisk(joined) }
    }

    fun flushSync(timeoutMs: Long = 600L) {
        flushPendingDuplicateSummary()
        drainNativeLogs()
        if (Thread.currentThread().name == LOGGER_THREAD_NAME) return
        runCatching { writerExecutor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    fun clearLogs() {
        synchronized(memoryLock) {
            recentLines.clear()
            lastEventKey = null
            lastEventTimeMs = 0L
            suppressedDuplicateCount = 0
        }
        if (UsbDacNative.isLibraryLoaded) runCatching { UsbDacNative.nativeDrainLogs() }
        val ctx = appContext ?: return
        writerExecutor.execute {
            synchronized(fileLock) {
                val dir = ensureLogDir(ctx)
                File(dir, CURRENT_LOG_FILE).delete()
                File(dir, PREV_LOG_FILE).delete()
                File(dir, EXPORT_DIR_NAME).deleteRecursively()
                cachedLineCount = 0
                _stats.value = DebugLogStats(enabled = loggingEnabled, fileSizeBytes = 0L, lineCount = 0)
            }
            if (loggingEnabled) recordStructured("I", PDLog.UI, "LOGS_CLEARED")
        }
    }

    fun getRecentLinesPreview(limit: Int = 80): String {
        drainNativeLogs()
        val lines = synchronized(memoryLock) { recentLines.toList() }
        val tail = if (lines.size > limit) lines.takeLast(limit) else lines
        return if (tail.isEmpty()) "(No events recorded yet)" else tail.joinToString("\n")
    }

    // ═══ Report Assembly & Export ═══
    fun buildPreviewSummary(context: Context): String = buildString(SUMMARY_BUILDER_CAPACITY) {
        appendDeviceAndOutputOverview(context, this)
        appendLine()
        appendLine("=== RECENT EVENTS ===")
        appendLine(getRecentLinesPreview(SUMMARY_PREVIEW_LIMIT))
    }

    fun defaultExportFileName(): String {
        val stamp = fileStampFormat.get()?.format(Date()) ?: System.currentTimeMillis().toString()
        return "PlayDepth_Debug_$stamp.txt"
    }

    fun buildFullDiagnosticReport(context: Context): String {
        flushSync()
        return buildString(REPORT_BUILDER_CAPACITY) {
            appendHeaderAndSettings(context, this)
            appendLine()
            appendDeviceAndOutputOverview(context, this)
            appendLine()
            appendUsbAndNativeSection(context, this)
            appendLine()
            appendBluetoothA2dpSection(this)
            appendLine()
            appendPlaybackSessionSection(this)
            appendLine()
            appendOwnProcessLogcat(this)
            appendLine()
            appendStoredChronologicalLogs(context, this)
        }
    }

    fun writeReportToExportFile(context: Context): File {
        val report = buildFullDiagnosticReport(context)
        return synchronized(fileLock) {
            val exportDir = File(ensureLogDir(context), EXPORT_DIR_NAME).apply { mkdirs() }
            exportDir.listFiles()?.forEach { old -> runCatching { old.delete() } }
            File(exportDir, defaultExportFileName()).apply { writeText(report, Charsets.UTF_8) }
        }
    }

    fun createShareLogIntent(context: Context): Intent {
        val outFile = writeReportToExportFile(context)
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        val version = getAppVersionLabel()
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "PlayDepth Debug Log ($version - ${Build.MODEL})")
            putExtra(
                Intent.EXTRA_TEXT,
                "PlayDepth diagnostic & audio output log (${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}).",
            )
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    // ═══ Disk Persistence & Crash Hook ═══
    private fun appendForcedLine(level: String, tag: String, message: String) {
        val nowMs = System.currentTimeMillis()
        val tid = Process.myTid()
        val eventKey = "$level/$tag:$message"
        var pendingSummaryLine: String? = null

        synchronized(memoryLock) {
            if ((level != "F") &&
                (eventKey == lastEventKey) &&
                ((nowMs - lastEventTimeMs) <= DUPLICATE_COALESCE_WINDOW_MS)
            ) {
                suppressedDuplicateCount++
                lastEventTimeMs = nowMs
                return
            }
            if (suppressedDuplicateCount > 0) {
                pendingSummaryLine = buildRepeatedSummaryLine(tid)
                suppressedDuplicateCount = 0
            }
            lastEventKey = eventKey
            lastEventTimeMs = nowMs
            lastSuppressedLevel = level
            lastSuppressedTag = tag
        }

        val ts = formatTimestamp(nowMs)
        val formatted = formatLogLines(ts, tid, level, tag, message)
        val payload = if (pendingSummaryLine != null) "$pendingSummaryLine\n$formatted" else formatted
        synchronized(memoryLock) {
            pendingSummaryLine?.let { pushMemoryLineLocked(it) }
            pushMemoryLineLocked(formatted)
        }
        writerExecutor.execute { appendRawToDisk("$payload\n") }
    }

    private fun flushPendingDuplicateSummary() {
        val summaryLine: String
        val tid = Process.myTid()
        synchronized(memoryLock) {
            if (suppressedDuplicateCount <= 0) return
            summaryLine = buildRepeatedSummaryLine(tid)
            suppressedDuplicateCount = 0
            lastEventKey = null
            pushMemoryLineLocked(summaryLine)
        }
        writerExecutor.execute { appendRawToDisk("$summaryLine\n") }
    }

    private fun buildRepeatedSummaryLine(tid: Int): String =
        "${formatTimestamp(lastEventTimeMs)} [T$tid] $lastSuppressedLevel/$lastSuppressedTag: " +
            "(previous message repeated $suppressedDuplicateCount more times)"

    private fun formatLogLines(ts: String, tid: Int, level: String, tag: String, body: String): String =
        buildString {
            body.lines().forEachIndexed { idx, part ->
                if (idx > 0) append('\n')
                append(ts).append(" [T").append(tid).append("] ")
                append(level).append('/').append(tag).append(": ").append(part)
            }
        }

    private fun pushMemoryLineLocked(line: String) {
        if (recentLines.size >= MAX_MEMORY_LINES) recentLines.removeFirst()
        recentLines.addLast(line)
    }

    private fun formatTimestamp(timeMs: Long): String =
        lineTimeFormat.get()?.format(Date(timeMs)) ?: timeMs.toString()

    private fun appendRawToDisk(text: String) {
        val ctx = appContext ?: return
        synchronized(fileLock) {
            try {
                val dir = ensureLogDir(ctx)
                val currentFile = File(dir, CURRENT_LOG_FILE)
                val rawBytes = text.toByteArray(Charsets.UTF_8)
                val bytes = if (rawBytes.size > MAX_LOG_FILE_BYTES) {
                    rawBytes.copyOfRange(rawBytes.size - MAX_LOG_FILE_BYTES.toInt(), rawBytes.size)
                } else {
                    rawBytes
                }
                var rotated = false
                var appendMode = true
                if (currentFile.exists() && ((currentFile.length() + bytes.size) > MAX_LOG_FILE_BYTES)) {
                    val prevFile = File(dir, PREV_LOG_FILE)
                    if (prevFile.exists()) prevFile.delete()
                    if (!currentFile.renameTo(prevFile) && !currentFile.delete()) appendMode = false
                    rotated = true
                }
                FileOutputStream(currentFile, appendMode).use { it.write(bytes) }
                val addedLines = text.count { it == '\n' }.coerceAtLeast(1)
                cachedLineCount = if (rotated || (cachedLineCount == 0)) {
                    listOf(PREV_LOG_FILE, CURRENT_LOG_FILE).sumOf { countFileLines(File(dir, it)) }
                } else {
                    cachedLineCount + addedLines
                }
                val prevFile = File(dir, PREV_LOG_FILE)
                val totalBytes = currentFile.length() + if (prevFile.exists()) prevFile.length() else 0L
                _stats.value = DebugLogStats(loggingEnabled, totalBytes, cachedLineCount)
            } catch (t: Throwable) {
                Log.w(PDLog.UI, "LOG_WRITE_FAIL | err=${t.message}")
            }
        }
    }

    private fun refreshStatsAsync() {
        val ctx = appContext ?: return
        writerExecutor.execute {
            synchronized(fileLock) {
                val dir = ensureLogDir(ctx)
                val current = File(dir, CURRENT_LOG_FILE)
                val prev = File(dir, PREV_LOG_FILE)
                val totalBytes = (if (current.exists()) current.length() else 0L) +
                    (if (prev.exists()) prev.length() else 0L)
                val shouldHydrateHistory = synchronized(memoryLock) { recentLines.size < MAX_MEMORY_LINES }
                val prevLines = countFileLines(prev)
                val tail = if (shouldHydrateHistory) ArrayDeque<String>(MAX_MEMORY_LINES) else null
                val curLines = countFileLines(current, tail)
                if (!tail.isNullOrEmpty()) {
                    synchronized(memoryLock) {
                        val combined = (tail.toList() + recentLines.toList()).takeLast(MAX_MEMORY_LINES)
                        recentLines.clear()
                        combined.forEach { recentLines.addLast(it) }
                    }
                }
                cachedLineCount = prevLines + curLines
                statsHydrated = true
                _stats.value = DebugLogStats(loggingEnabled, totalBytes, cachedLineCount)
            }
        }
    }

    private fun countFileLines(file: File, tailCollector: ArrayDeque<String>? = null): Int {
        if (!file.exists()) return 0
        var count = 0
        runCatching {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    count++
                    if (tailCollector != null) {
                        if (tailCollector.size >= MAX_MEMORY_LINES) tailCollector.removeFirst()
                        tailCollector.addLast(line)
                    }
                }
            }
        }
        return count
    }

    private fun ensureLogDir(context: Context): File =
        File(context.filesDir, LOG_DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val nowMs = System.currentTimeMillis()
                val rawBody = "FATAL_CRASH | thread=${thread.name} tid=${Process.myTid()}\n" +
                    Log.getStackTraceString(throwable).trimEnd()
                val formatted = formatLogLines(formatTimestamp(nowMs), Process.myTid(), "F", PDLog.UI, rawBody)
                if (UsbDacNative.isLibraryLoaded) {
                    val nativeLines = runCatching { UsbDacNative.nativeDrainLogs() }.getOrNull()
                    if (!nativeLines.isNullOrEmpty()) {
                        appendRawToDisk(nativeLines.joinToString(separator = "\n", postfix = "\n"))
                    }
                }
                appendRawToDisk("$formatted\n")
            } catch (ignored: Throwable) {
            } finally {
                previousHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    // ═══ Diagnostic Report Sections ═══
    private fun appendHeaderAndSettings(context: Context, sb: StringBuilder) {
        val now = Date()
        val tz = TimeZone.getDefault()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val dacState = UsbDacManager.state.value
        val curStats = _stats.value

        sb.appendLine("============================================================")
        sb.appendLine("PLAYDEPTH DIAGNOSTICS & AUDIO LOG REPORT")
        sb.appendLine("============================================================")
        sb.appendLine("Generated: ${lineTimeFormat.get()?.format(now)} (${tz.id}, UTC${formatUtcOffset(tz.rawOffset)})")
        sb.appendLine("UptimeElapsedRealtime: ${SystemClock.elapsedRealtime() / 1000L}s | PID=${Process.myPid()}")
        sb.appendLine("App: ${context.packageName} | Version=${getAppVersionLabel()}")
        sb.appendLine("DebugLogger: enabled=${curStats.enabled}, sizeBytes=${curStats.fileSizeBytes}, lines=${curStats.lineCount}")
        sb.appendLine("Settings:")
        val sysLocales = Resources.getSystem().configuration.locales.toLanguageTags()
        sb.appendLine(
            "  language=${LocaleUtils.getResolvedLanguageCode(context)} (system=$sysLocales), " +
                "theme=${prefs.getString("theme_mode", "system")}, " +
                "colorTheme=${prefs.getString("app_color_theme", "gold")}",
        )
        sb.appendLine(
            "  usbDacDirectEnabled=${dacState.directEnabled}, keepAliveAudio=${dacState.keepAliveAudioEnabled}, " +
                "warmUpMs=${dacState.warmUpMs}, idleTimeoutSec=${dacState.idleTimeoutSec}s, " +
                "volumeStep=${dacState.volumeStep}/${dacState.maxVolumeSteps}, muted=${dacState.isMuted}",
        )
        sb.appendLine(
            "  dsdMode=${DSD_MODE_NAMES[dacState.dsdMode] ?: "MODE(${dacState.dsdMode})"}, " +
                "dsdGainCompDb=${formatSignedDb(dacState.dsdGainCompensationDb)}, " +
                "dither=${dacState.ditherEnabled}, " +
                "resamplerQuality=${RESAMPLER_QUALITY_NAMES[dacState.resamplerQuality] ?: "QUALITY(${dacState.resamplerQuality})"}",
        )
        val pbOpts = PlaybackOptionsStore.loadSnapshot(prefs)
        sb.appendLine(
            "  autoPlayConnect=${pbOpts.autoPlayConnectMode}, pauseOnDisconnect=${pbOpts.pauseOnDisconnect}, " +
                "audioFocus=${pbOpts.audioFocusMode}, keepScreenOn=${pbOpts.keepScreenOnMode}",
        )
        sb.appendLine(
            "  gapless=${pbOpts.gaplessPlaybackEnabled}, fadeOnPlayPause=${pbOpts.fadeOnPlayPause}, " +
                "skipSilence=${pbOpts.skipSilenceEnabled}, onQueueEnd=${pbOpts.onQueueEndMode}, " +
                "restore=${pbOpts.sessionRestoreMode}, tapAction=${pbOpts.trackTapAction}, " +
                "keepShuffle=${pbOpts.keepShuffleOnTrackSelect}, headsetBtns=${pbOpts.headsetControlsEnabled}",
        )
        sb.appendLine(
            "  minAudioDurationSec=${prefs.getInt("min_audio_duration_sec", 30)}, " +
                "shuffle=${prefs.getBoolean("is_shuffle", false)}, repeatMode=${prefs.getInt("repeat_mode", 0)}",
        )
    }

    private fun appendDeviceAndOutputOverview(context: Context, sb: StringBuilder) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val usbTelemetry = captureLiveUsbTelemetry()
        val dac = usbTelemetry.dac

        sb.appendLine("=== DEVICE & POWER / OS ===")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (brand=${Build.BRAND}, device=${Build.DEVICE}, board=${Build.BOARD}, hardware=${Build.HARDWARE})")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), SecurityPatch=${Build.VERSION.SECURITY_PATCH}")
        sb.appendLine("Build: ${Build.DISPLAY} | Fingerprint=${Build.FINGERPRINT}")
        sb.appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
        sb.appendLine("Power: isInteractive=${pm?.isInteractive}, ignoringBatteryOpt=${pm?.isIgnoringBatteryOptimizations(context.packageName)}")
        sb.appendLine()
        sb.appendLine("=== AUDIO ROUTING & OUTPUT DEVICES (SPEAKER / HEADSET / BT / USB) ===")
        sb.appendLine("PlayDepth Active Sink Route: $sinkModeSummary | DirectDetail: $sinkDirectDetail")
        if (usbTelemetry.directReady || (dac.status != UsbDacStatus.DISCONNECTED)) {
            val modeLabel = outputModeName(usbTelemetry.outputMode)
            val wireSummary = formatChannelRate(usbTelemetry.activeSampleRate, usbTelemetry.activeBitDepth, usbTelemetry.activeChannels, "idle")
            val inputSummary = if (dac.inputSampleRate > 0) {
                "${formatChannelRate(dac.inputSampleRate, dac.inputBitDepth, dac.inputChannels, "none")}(${nativeEncodingName(dac.inputEncoding)})"
            } else {
                "none"
            }
            val volRoute = if (usbTelemetry.hasHardwareVolume) "HW-UAC" else "SW-64bit"
            sb.appendLine(
                "USB Direct Transport: status=${dac.status}, dac='${dac.deviceName.ifBlank { "none" }}', " +
                    "protocol=${formatUacVersion(usbTelemetry.uacVersion)}, mode=$modeLabel, in=$inputSummary -> wire=$wireSummary",
            )
            sb.appendLine(
                "USB Direct Pipeline: dspFlags=0x${usbTelemetry.dspFlags.toString(16)} [${formatDspFlags(usbTelemetry.dspFlags)}], " +
                    "volPath=$volRoute (swVolBypass=${usbTelemetry.softwareVolumeBypassed}), clock=${clockSyncModeName(usbTelemetry.clockSyncMode)} " +
                    "(fbLocked=${usbTelemetry.feedbackLocked}, drift=${formatDriftPpm(usbTelemetry.clockDriftPpmX10)}), " +
                    "underruns=${usbTelemetry.underrunCount}, stalls=${usbTelemetry.stallCount}",
            )
        }
        sb.appendLine("Last AudioTrack Config: $lastAudioTrackSummary")
        sb.appendLine("Bit-Perfect MixerAttrs (API 34+): $lastMixerAttrSummary")

        if (am == null) {
            sb.appendLine("AudioManager unavailable")
            return
        }
        val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val minVol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) am.getStreamMinVolume(AudioManager.STREAM_MUSIC) else 0
        sb.appendLine(
            "AudioManager: mode=${AUDIO_MODE_NAMES[am.mode] ?: "MODE(${am.mode})"}, isMusicActive=${am.isMusicActive}, " +
                "STREAM_MUSIC=$curVol/$maxVol (min=$minVol, mute=${am.isStreamMute(AudioManager.STREAM_MUSIC)}), " +
                "halOutputRate=${am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)}Hz, " +
                "halFramesPerBuf=${am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)}",
        )

        val mediaAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val activeRouted = am.getAudioDevicesForAttributes(mediaAttrs)
                val routedStr = if (activeRouted.isEmpty()) {
                    "none"
                } else {
                    activeRouted.joinToString("; ") { "${audioDeviceTypeName(it.type)}(id=${it.id}, name='${it.productName}')" }
                }
                val directNote = when {
                    usbTelemetry.directReady && dac.keepAliveAudioEnabled ->
                        " [USB Direct (${outputModeName(usbTelemetry.outputMode)}) bypasses AudioFlinger; SilentAudioKeepAlive pins BUILTIN_SPEAKER to avoid usbdevfs conflict]"
                    usbTelemetry.directReady ->
                        " [USB Direct (${outputModeName(usbTelemetry.outputMode)}) active via usbdevfs, bypassing AudioFlinger]"
                    else -> ""
                }
                sb.appendLine("Android Media Routing (getAudioDevicesForAttributes USAGE_MEDIA): $routedStr$directNote")
            }
        }

        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
        sb.appendLine("Connected Audio Outputs (${outputs.size}):")
        for (dev in outputs) {
            val rates = dev.sampleRates.let { if (it.isEmpty()) "any/dynamic" else it.joinToString(",") }
            val encs = dev.encodings.let { if (it.isEmpty()) "any" else it.joinToString(",") { e -> AUDIO_ENCODING_NAMES[e] ?: "ENC($e)" } }
            val chs = dev.channelCounts.let { if (it.isEmpty()) "any" else it.joinToString(",") }
            val addr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) dev.address else ""
            sb.appendLine(
                "  - [id=${dev.id}] ${audioDeviceTypeName(dev.type)} (${dev.type}) | name='${dev.productName}' | " +
                    "rates=[$rates] | ch=[$chs] | enc=[$encs]" +
                    if (addr.isNotBlank()) " | addr=$addr" else "",
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching {
                    val supportedMixer = am.getSupportedMixerAttributes(dev)
                    if (supportedMixer.isNotEmpty()) {
                        val bpCount = supportedMixer.count { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
                        val prefStr = am.getPreferredMixerAttributes(mediaAttrs, dev)?.let {
                            "${mixerBehaviorName(it.mixerBehavior)} ${it.format.sampleRate}Hz/${AUDIO_ENCODING_NAMES[it.format.encoding] ?: "ENC(${it.format.encoding})"}"
                        } ?: "none"
                        sb.appendLine("      MixerAttrs(API34+): total=${supportedMixer.size}, bitPerfectSupported=$bpCount, preferred=$prefStr")
                        supportedMixer.take(12).forEach { attr ->
                            val enc = AUDIO_ENCODING_NAMES[attr.format.encoding] ?: "ENC(${attr.format.encoding})"
                            sb.appendLine(
                                "        * ${mixerBehaviorName(attr.mixerBehavior)}: ${attr.format.sampleRate}Hz $enc " +
                                    "chMask=0x${attr.format.channelMask.toString(16)}",
                            )
                        }
                    }
                }
            }
        }
    }

    private fun appendUsbAndNativeSection(context: Context, sb: StringBuilder) {
        val t = captureLiveUsbTelemetry()
        val dac = t.dac
        val usbMgr = context.getSystemService(Context.USB_SERVICE) as? UsbManager

        sb.appendLine("=== USB DAC & NATIVE UAC DRIVER ===")
        sb.appendLine(
            "UsbDacManager: status=${dac.status}, directReady=${t.directReady}, directEnabled=${dac.directEnabled}, " +
                "device='${dac.deviceName.ifBlank { "none" }}' (${formatVidPid(dac.vendorId, dac.productId)}, path=${dac.devicePath.ifBlank { "none" }})",
        )
        sb.appendLine(
            "  Protocol & Capabilities: ${formatUacVersion(t.uacVersion)}, maxChannels=${dac.maxSupportedChannels}, " +
                "nativeDsd=${dac.supportsNativeDsd}, dop=${dac.supportsDop}, maxDsd=${if (dac.maxDsdRate > 0) "DSD${dac.maxDsdRate}" else "None"}",
        )
        sb.appendLine("  Supported PCM: rates=${dac.supportedSampleRates}, bitDepths=${dac.supportedBitDepths}")
        val inputDesc = if (dac.inputSampleRate > 0) {
            "${formatChannelRate(dac.inputSampleRate, dac.inputBitDepth, dac.inputChannels, "none")} (${nativeEncodingName(dac.inputEncoding)})"
        } else {
            "none"
        }
        sb.appendLine(
            "  Active Transport: mode=${outputModeName(t.outputMode)}, input=$inputDesc -> " +
                "wire=${formatChannelRate(t.activeSampleRate, t.activeBitDepth, t.activeChannels, "inactive")}",
        )
        sb.appendLine("  Active DSP Stages: mask=0x${t.dspFlags.toString(16)} [${formatDspFlags(t.dspFlags)}]")
        val hwRangeDesc = if (t.hasHardwareVolume) {
            String.format(
                Locale.US,
                "%.2f..%.2f dB (res %.2f dB)",
                t.hardwareVolumeMinDb256 / 256.0,
                t.hardwareVolumeMaxDb256 / 256.0,
                t.hardwareVolumeResDb256 / 256.0,
            )
        } else {
            "N/A"
        }
        sb.appendLine(
            "  Volume Control: hasHardwareVolume=${t.hasHardwareVolume} ($hwRangeDesc), " +
                "swVolBypass=${t.softwareVolumeBypassed}, step=${dac.volumeStep}/${dac.maxVolumeSteps}, muted=${dac.isMuted}",
        )
        sb.appendLine(
            "  Clock Sync & RT Health: mode=${clockSyncModeName(t.clockSyncMode)}, fbLocked=${t.feedbackLocked}, " +
                "fbDrift=${formatDriftPpm(t.clockDriftPpmX10)}, framesWritten=${t.framesWritten}, underruns=${t.underrunCount}, " +
                "stalls=${t.stallCount} (max=${t.maxStallMs}ms), jitter>=16ms=${t.jitterCount} (maxGap=${t.maxUrbGapMs}ms), " +
                "ring=${t.ringAvailBytes}B/${t.ringAvailBytes + t.ringFreeBytes}B, isoTid=${t.streamingTid}",
        )
        sb.appendLine(
            "  DSP/DSD Config & Guard: dsdMode=${DSD_MODE_NAMES[dac.dsdMode] ?: "MODE(${dac.dsdMode})"}, " +
                "dsdGainComp=${formatSignedDb(dac.dsdGainCompensationDb)}, dither=${dac.ditherEnabled}, " +
                "resampler=${RESAMPLER_QUALITY_NAMES[dac.resamplerQuality] ?: "QUALITY(${dac.resamplerQuality})"}, " +
                "warmUpMs=${dac.warmUpMs}, idleTimeoutSec=${dac.idleTimeoutSec}s, wakeLock=${dac.wakeLockHeld}, " +
                "keepAliveAudio=${dac.keepAliveAudioEnabled}, error=${dac.errorMessage ?: "none"}",
        )

        val devices = runCatching { usbMgr?.deviceList?.values?.toList() }.getOrNull().orEmpty()
        sb.appendLine("Android UsbManager DeviceList (${devices.size}):")
        if (devices.isEmpty()) {
            sb.appendLine("  (no USB devices visible to UsbManager)")
        } else {
            for (d in devices) {
                val hasPerm = runCatching { usbMgr?.hasPermission(d) == true }.getOrDefault(defaultValue = false)
                val mfg = runCatching { d.manufacturerName }.getOrNull().orEmpty()
                val prod = runCatching { d.productName }.getOrNull().orEmpty()
                sb.appendLine(
                    "  - ${d.deviceName}: VID:PID=${formatVidPid(d.vendorId, d.productId)} mfg='$mfg' prod='$prod' " +
                        "class=${d.deviceClass}:${d.deviceSubclass}:${d.deviceProtocol} hasPermission=$hasPerm interfaces=${d.interfaceCount}",
                )
                for (i in 0 until d.interfaceCount) {
                    val intf = d.getInterface(i)
                    val clsLabel = if (intf.interfaceClass == UsbConstants.USB_CLASS_AUDIO) "AUDIO" else "cls=${intf.interfaceClass}"
                    sb.appendLine(
                        "      iface[${intf.id}] alt=${intf.alternateSetting} $clsLabel " +
                            "sub=${intf.interfaceSubclass} proto=${intf.interfaceProtocol} eps=${intf.endpointCount}",
                    )
                    for (e in 0 until intf.endpointCount) {
                        val ep = intf.getEndpoint(e)
                        sb.appendLine(
                            "        ep[$e] addr=0x${ep.address.toString(16)} type=${ep.type} " +
                                "dir=${if (ep.direction == UsbConstants.USB_DIR_OUT) "OUT" else "IN"} " +
                                "maxPkt=${ep.maxPacketSize} interval=${ep.interval}",
                        )
                    }
                }
            }
        }
        sb.appendLine("Native Library Loaded: ${UsbDacNative.isLibraryLoaded}")
        if (UsbDacNative.isLibraryLoaded) {
            val nativeDiag = runCatching { UsbDacNative.nativeGetDiagnosticsSummary() }
                .getOrElse { "Error querying native diagnostics: ${it.message}" }
            sb.appendLine("--- Native UAC Driver Internals ---")
            sb.append(nativeDiag)
            if (!nativeDiag.endsWith('\n')) sb.appendLine()
        }
    }

    private fun appendBluetoothA2dpSection(sb: StringBuilder) {
        val uiState = PlayDepthBluetoothCodecManager.uiState.value
        val perm = uiState.permissionState
        val snap = uiState.snapshot
        val diag = uiState.diagnostics
        val dev = snap.device
        val cfg = snap.currentConfig
        val settings = uiState.settings

        sb.appendLine("=== BLUETOOTH A2DP & CODEC CONTROL ===")
        sb.appendLine(
            "Permission: sdk=${perm.sdkInt}, ready=${perm.isReady}, connect=${perm.connectGranted}, scan=${perm.scanGranted}",
        )
        sb.appendLine(
            "Routing: strictA2dpActive=${PlayDepthBluetoothCodecManager.isStrictA2dpOutputActive}, " +
                "isSwitching=${uiState.isSwitching}, readSource=${diag.readSource}, " +
                "canRead=${diag.canRead}, canWrite=${diag.canWrite}",
        )
        if (dev == null) {
            sb.appendLine("Device: none")
        } else {
            sb.appendLine(
                "Device: '${dev.name}' (mac=${maskBluetoothAddress(dev.address)}, " +
                    "battery=${dev.batteryLevel?.let { "$it%" } ?: "unknown"}, " +
                    "mediaVol=${dev.mediaVolume}/${dev.mediaMaxVolume})",
            )
        }
        sb.appendLine(
            "CurrentCodec: ${LdacBitrateFormatter.formatSummary(cfg)} " +
                "(rawType=${cfg?.rawCodecType ?: -1}, ext='${cfg?.extendedCodecName.orEmpty()}', " +
                "extId=${cfg?.extendedCodecId ?: -1L}, sp1=0x${(cfg?.codecSpecific1 ?: 0L).toString(16)})",
        )
        val capsSummary = if (snap.selectableCapabilities.isEmpty()) {
            "none"
        } else {
            snap.selectableCapabilities.joinToString("; ") { cap ->
                val name = cap.extendedCodecName?.takeIf { it.isNotBlank() } ?: cap.codecType.displayLabel
                val rates = cap.sampleRates.joinToString(",") { "${it.rateHz}" }
                val bits = cap.bitsPerSample.joinToString(",") { "${it.bits}" }
                val chs = cap.channelModes.joinToString(",") { it.displayLabel }
                "$name(raw=${cap.rawCodecType}, rates=[$rates], bits=[$bits], ch=[$chs])"
            }
        }
        sb.appendLine("SelectableCapabilities (${snap.selectableCapabilities.size}): $capsSummary")
        sb.appendLine(
            "Diagnostics: lastStatus='${diag.lastStatusReason ?: snap.lastReadError ?: "none"}', " +
                "lastResult=${diag.lastResult?.javaClass?.simpleName ?: "none"}",
        )
        sb.appendLine(
            "AutoMatchSettings: enabled=${settings.autoMatchEnabled}, matchRate=${settings.matchSampleRate}, " +
                "matchBits=${settings.matchBitDepth}, policy=${settings.bitDepthPolicy}, " +
                "prefQuality=${settings.preferredLdacQuality}, forceStereo=${settings.forceStereo}, " +
                "warmUpMs=${settings.warmUpMs}, keepConfig=${settings.keepConfigEnabled}, " +
                "autoSwitchHiRes=${settings.autoSwitchToLdac}",
        )
    }

    private fun appendPlaybackSessionSection(sb: StringBuilder) {
        sb.appendLine("=== PLAYBACK SERVICE & MEDIASESSION ===")
        val snap = runCatching { serviceSnapshotProvider?.invoke() }.getOrNull()
        if (snap == null) {
            sb.appendLine("PlaybackService: not active / unbound")
            sb.appendLine("Last Recorded PlayerError: $lastPlaybackErrSummary")
            return
        }
        sb.appendLine(
            "State=${snap.playbackStateLabel}, playWhenReady=${snap.playWhenReady}, isPlaying=${snap.isPlaying}, " +
                "speed=${snap.playbackSpeed}x, pitch=${snap.playbackPitch}, shuffle=${snap.shuffleEnabled}, " +
                "repeat=${snap.repeatMode}, audioSessionId=${snap.audioSessionId}, wakeLockHeld=${snap.wakeLockHeld}",
        )
        sb.appendLine("Track: '${snap.currentTitle}' - '${snap.currentArtist}' | Specs='${snap.sourceSpecs}'")
        sb.appendLine("ExoPlayer AudioFormat: ${snap.exoAudioFormat}")
        sb.appendLine("MediaSession Remote Volume: ${snap.mediaSessionVolume}")
        sb.appendLine("Sink Route: ${snap.activeAudioSinkMode} | ${snap.activeUsbDirectDetail}")
        sb.appendLine("AudioTrack Config: ${snap.lastAudioTrackConfig}")
        sb.appendLine("MixerAttributes: ${snap.bitPerfectMixerStatus}")
        sb.appendLine("Last PlayerError: ${snap.lastPlayerError}")
    }

    private fun appendOwnProcessLogcat(sb: StringBuilder) {
        sb.appendLine("=== OWN PROCESS LOGCAT TAIL (AudioTrack / Media3 / CCodec / UsbDac) ===")
        val pid = Process.myPid()
        val result = runCatching {
            val proc = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", LOGCAT_QUERY_LINES.toString(), "--pid=$pid")
                .redirectErrorStream(true)
                .start()
            try {
                runCatching { proc.outputStream.close() }
                val lines = proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    reader.lineSequence().filter { line -> IGNORED_LOGCAT_TAGS.none { line.contains(it) } }.toList()
                }
                proc.waitFor(LOGCAT_WAIT_SECONDS, TimeUnit.SECONDS)
                lines.takeLast(LOGCAT_TAIL_LINES).joinToString("\n").trim()
            } finally {
                runCatching { proc.destroyForcibly() }
            }
        }
        sb.appendLine(result.getOrElse { "Failed reading logcat: ${it.message}" }.ifBlank { "(Empty logcat buffer)" })
    }

    private fun appendStoredChronologicalLogs(context: Context, sb: StringBuilder) {
        sb.appendLine("=== CHRONOLOGICAL APP & DAC LOG HISTORY ===")
        synchronized(fileLock) {
            val dir = ensureLogDir(context)
            val tailWindow = ArrayDeque<String>(MAX_EXPORT_LOG_LINES + 1)
            var totalLines = 0
            var totalBytes = 0L
            for (name in listOf(PREV_LOG_FILE, CURRENT_LOG_FILE)) {
                val f = File(dir, name)
                if (f.exists() && (f.length() > 0L)) {
                    totalBytes += f.length()
                    f.bufferedReader(Charsets.UTF_8).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            totalLines++
                            if (tailWindow.size >= MAX_EXPORT_LOG_LINES) tailWindow.removeFirst()
                            tailWindow.addLast(line)
                        }
                    }
                }
            }
            if (tailWindow.isEmpty()) {
                sb.appendLine("(No persisted log entries)")
            } else {
                val summary = if (totalLines > MAX_EXPORT_LOG_LINES) {
                    "--- Showing last $MAX_EXPORT_LOG_LINES of $totalLines recorded lines ($totalBytes bytes on disk; older entries omitted) ---"
                } else {
                    "--- Persisted log history ($totalLines lines, $totalBytes bytes) ---"
                }
                sb.appendLine(summary)
                for (line in tailWindow) sb.appendLine(line)
            }
        }
    }

    // ═══ USB Telemetry & Formatters ═══
    private fun captureLiveUsbTelemetry(): LiveUsbTelemetrySnapshot {
        val dac = UsbDacManager.state.value
        val directReady = UsbDacManager.isDirectReady()
        if (!directReady || !UsbDacNative.isLibraryLoaded) {
            return LiveUsbTelemetrySnapshot(
                dac = dac, directReady = directReady, uacVersion = dac.uacVersion, outputMode = dac.activeOutputMode,
                dspFlags = dac.activeDspFlags, activeSampleRate = dac.activeSampleRate, activeBitDepth = dac.activeBitDepth,
                activeChannels = dac.activeChannels, hasHardwareVolume = dac.hasHardwareVolume,
                hardwareVolumeMinDb256 = dac.hardwareVolumeMinDb256, hardwareVolumeMaxDb256 = dac.hardwareVolumeMaxDb256,
                hardwareVolumeResDb256 = dac.hardwareVolumeResDb256, softwareVolumeBypassed = dac.softwareVolumeBypassed,
                clockSyncMode = dac.clockSyncMode, feedbackLocked = dac.feedbackLocked, clockDriftPpmX10 = dac.clockDriftPpmX10,
                framesWritten = 0L, underrunCount = dac.underrunCount, stallCount = dac.stallCount, maxStallMs = dac.maxStallMs,
                jitterCount = 0L, maxUrbGapMs = 0L, streamingTid = 0, ringAvailBytes = 0, ringFreeBytes = 0,
            )
        }
        val volRange = runCatching { UsbDacNative.nativeGetHardwareVolumeRangeDb256() }.getOrNull()
        return LiveUsbTelemetrySnapshot(
            dac = dac, directReady = true,
            uacVersion = nativeOr(dac.uacVersion) { UsbDacNative.nativeGetUacVersion() },
            outputMode = nativeOr(dac.activeOutputMode) { UsbDacNative.nativeGetActiveOutputMode() },
            dspFlags = nativeOr(dac.activeDspFlags) { UsbDacNative.nativeGetActiveDspFlags() },
            activeSampleRate = nativeOr(dac.activeSampleRate) { UsbDacNative.nativeGetActiveSampleRate() },
            activeBitDepth = nativeOr(dac.activeBitDepth) { UsbDacNative.nativeGetActiveBitDepth() },
            activeChannels = nativeOr(dac.activeChannels) { UsbDacNative.nativeGetActiveChannels() },
            hasHardwareVolume = nativeOr(dac.hasHardwareVolume) { UsbDacNative.nativeHasHardwareVolume() },
            hardwareVolumeMinDb256 = volRange?.getOrElse(0) { dac.hardwareVolumeMinDb256 } ?: dac.hardwareVolumeMinDb256,
            hardwareVolumeMaxDb256 = volRange?.getOrElse(1) { dac.hardwareVolumeMaxDb256 } ?: dac.hardwareVolumeMaxDb256,
            hardwareVolumeResDb256 = volRange?.getOrElse(2) { dac.hardwareVolumeResDb256 } ?: dac.hardwareVolumeResDb256,
            softwareVolumeBypassed = nativeOr(dac.softwareVolumeBypassed) { UsbDacNative.nativeIsSoftwareVolumeBypassed() },
            clockSyncMode = nativeOr(dac.clockSyncMode) { UsbDacNative.nativeGetClockSyncMode() },
            feedbackLocked = nativeOr(dac.feedbackLocked) { UsbDacNative.nativeIsFeedbackLocked() },
            clockDriftPpmX10 = nativeOr(dac.clockDriftPpmX10) { UsbDacNative.nativeGetClockDriftPpmX10() },
            framesWritten = nativeOr(0L) { UsbDacNative.nativeGetFramesWritten() },
            underrunCount = nativeOr(dac.underrunCount) { UsbDacNative.nativeGetUnderrunCount() },
            stallCount = nativeOr(dac.stallCount) { UsbDacNative.nativeGetStallCount() },
            maxStallMs = nativeOr(dac.maxStallMs) { UsbDacNative.nativeGetMaxStallMs() },
            jitterCount = nativeOr(0L) { UsbDacNative.nativeGetJitterCount() },
            maxUrbGapMs = nativeOr(0L) { UsbDacNative.nativeGetMaxUrbGapMs() },
            streamingTid = nativeOr(0) { UsbDacNative.nativeGetStreamingTid() },
            ringAvailBytes = nativeOr(0) { UsbDacNative.nativeGetRingBufferAvailableBytes() },
            ringFreeBytes = nativeOr(0) { UsbDacNative.nativeGetRingBufferFreeBytes() },
        )
    }

    private inline fun <T> nativeOr(fallback: T, query: () -> T): T = runCatching(query).getOrDefault(fallback)
    private fun getAppVersionLabel(): String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    private fun formatSignedDb(db: Float): String = String.format(Locale.US, "%+.1f dB", db)
    private fun outputModeName(mode: Int): String = OUTPUT_MODE_NAMES[mode] ?: "INACTIVE"
    private fun clockSyncModeName(mode: Int): String = CLOCK_SYNC_MODE_NAMES[mode] ?: "NONE"
    private fun nativeEncodingName(enc: Int): String = NATIVE_ENCODING_NAMES[enc] ?: "ENC($enc)"
    private fun mixerBehaviorName(behavior: Int): String = MIXER_BEHAVIOR_NAMES[behavior] ?: "BEHAVIOR($behavior)"
    private fun formatDriftPpm(driftPpmX10: Int): String = String.format(Locale.US, "%+.1f ppm", driftPpmX10 / 10.0)
    private fun formatVidPid(vid: Int, pid: Int): String =
        if ((vid == 0) && (pid == 0)) "0000:0000" else String.format(Locale.US, "%04x:%04x", vid, pid)

    private fun formatChannelRate(rate: Int, depth: Int, channels: Int, emptyLabel: String): String =
        if (rate > 0) "${rate}Hz/${depth}-bit/${channels}ch" else emptyLabel

    private fun formatUacVersion(uacVersion: Int): String = when {
        uacVersion >= UsbDacNative.UAC_VERSION_3_0 -> String.format(Locale.US, "UAC 3.0 (0x%04x)", uacVersion)
        uacVersion >= UsbDacNative.UAC_VERSION_2_0 -> String.format(Locale.US, "UAC 2.0 (0x%04x)", uacVersion)
        uacVersion >= UsbDacNative.UAC_VERSION_1_0 -> String.format(Locale.US, "UAC 1.0 (0x%04x)", uacVersion)
        uacVersion > 0 -> String.format(Locale.US, "UAC (0x%04x)", uacVersion)
        else -> "N/A"
    }

    internal fun formatDspFlags(flags: Int): String {
        if (flags == UsbDacNative.DSP_FLAG_NONE) return "NONE"
        val names = DSP_FLAG_NAMES.mapNotNull { (mask, label) -> label.takeIf { (flags and mask) != 0 } }
        return if (names.isEmpty()) "UNKNOWN(0x${flags.toString(16)})" else names.joinToString("|")
    }

    internal fun maskBluetoothAddress(address: String): String {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return "none"
        val octets = trimmed.split(':')
        if (octets.size == 6) {
            return "${octets[0]}:${octets[1]}:**:**:${octets[4]}:${octets[5]}"
        }
        if (trimmed.length <= 4) return "****"
        return "${trimmed.take(2)}****${trimmed.takeLast(2)}"
    }

    private fun formatUtcOffset(offsetMs: Int): String {
        val totalMin = offsetMs / 60_000
        val sign = if (totalMin >= 0) "+" else "-"
        val absMin = abs(totalMin)
        return String.format(Locale.US, "%s%02d:%02d", sign, absMin / 60, absMin % 60)
    }
}
