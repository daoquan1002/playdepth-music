/**
 * AppDispatchers — Priority-bounded coroutine dispatchers for background UI-supporting work.
 *
 * @remarks
 * Standard `Dispatchers.IO` and `Dispatchers.Default` workers inherit normal (`nice = 0`) thread
 * priority, allowing heavy bitmap decoding, WebP encoding, and metadata extraction to preempt the
 * Main Thread and `RenderThread` on 8-core big.LITTLE devices. Dedicated daemon pools running at
 * `THREAD_PRIORITY_BACKGROUND` (`nice = +10`) or `THREAD_PRIORITY_LOWEST` (`nice = +19`) still
 * saturate idle cores when the UI is quiet while yielding immediately during scrolls and animations.
 *
 * @see com.quandot.musicplayer.data.AlbumArtManager
 */
package com.quandot.musicplayer.core.common

// External SDK / Jetpack / third-party libraries
import android.os.Process
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

// ═══ Constants ═══
private const val BACKGROUND_WORKER_THREADS = 2

// ═══ Dispatcher Registry ═══
object AppDispatchers {

    /**
     * Shared low-priority worker pool (`THREAD_PRIORITY_BACKGROUND`) for non-playback metadata
     * parsing, audio specs lookup, and artwork palette extraction.
     */
    val backgroundWorker: CoroutineDispatcher by lazy {
        newBackgroundDispatcher(
            threads = BACKGROUND_WORKER_THREADS,
            namePrefix = "PD-BgWorker",
            priority = Process.THREAD_PRIORITY_BACKGROUND,
        )
    }

    /**
     * Creates a fixed-size daemon thread pool pinned to [priority] via [Process.setThreadPriority]
     * inside each worker thread's entry wrapper so Linux CFS scheduling applies to every task.
     */
    fun newBackgroundDispatcher(
        threads: Int,
        namePrefix: String,
        priority: Int = Process.THREAD_PRIORITY_BACKGROUND
    ): ExecutorCoroutineDispatcher {
        val count = threads.coerceAtLeast(1)
        val threadId = AtomicInteger(1)
        val factory = ThreadFactory { runnable ->
            Thread(
                {
                    runCatching { Process.setThreadPriority(priority) }
                    runnable.run()
                },
                "$namePrefix-${threadId.getAndIncrement()}"
            ).apply {
                isDaemon = true
            }
        }
        return Executors.newFixedThreadPool(count, factory).asCoroutineDispatcher()
    }
}
