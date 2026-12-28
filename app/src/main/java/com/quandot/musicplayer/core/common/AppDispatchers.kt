/** AppDispatchers — Priority-bounded coroutine dispatchers and cancellation-safe helpers. */
package com.quandot.musicplayer.core.common

import android.os.Process
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

// ═══ Constants ═══
private val BACKGROUND_WORKER_THREADS: Int =
    (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 4)
private const val IO_WORKER_THREADS = 3

// ═══ Dispatcher Registry ═══
object AppDispatchers {

    /** Shared low-priority worker pool (`THREAD_PRIORITY_BACKGROUND`) for UI-supporting CPU work. */
    val backgroundWorker: CoroutineDispatcher by lazy {
        newBackgroundDispatcher(
            threads = BACKGROUND_WORKER_THREADS,
            namePrefix = "PD-BgWorker",
            priority = Process.THREAD_PRIORITY_BACKGROUND,
        )
    }

    /** Dedicated low-priority I/O pool for disk/network work so it never starves [backgroundWorker]. */
    val ioWorker: CoroutineDispatcher by lazy {
        newBackgroundDispatcher(
            threads = IO_WORKER_THREADS,
            namePrefix = "PD-IoWorker",
            priority = Process.THREAD_PRIORITY_BACKGROUND,
        )
    }

    /** Creates a fixed-size daemon thread pool pinned to Linux CFS background [priority]. */
    fun newBackgroundDispatcher(
        threads: Int,
        namePrefix: String,
        priority: Int = Process.THREAD_PRIORITY_BACKGROUND,
    ): ExecutorCoroutineDispatcher {
        val count = threads.coerceAtLeast(1)
        val threadId = AtomicInteger(1)
        val factory = ThreadFactory { runnable ->
            Thread(
                {
                    runCatching { Process.setThreadPriority(priority) }
                    runnable.run()
                },
                "$namePrefix-${threadId.getAndIncrement()}",
            ).apply {
                isDaemon = true
            }
        }
        return Executors.newFixedThreadPool(count, factory).asCoroutineDispatcher()
    }
}

// ═══ Structured Concurrency Helpers ═══

/** Executes [block] wrapping failures in [Result] while rethrowing [CancellationException]. */
inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (ce: CancellationException) {
    throw ce
} catch (t: Throwable) {
    Result.failure(t)
}
