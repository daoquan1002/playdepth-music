/**
 * PerfTrace — Release-safe `androidx.tracing` helpers for synchronous and cross-thread spans.
 *
 * @remarks
 * Synchronous `Trace.beginSection`/`endSection` must begin and end on the same OS thread, whereas
 * suspending coroutines frequently resume across `Dispatchers.IO`, `Default`, and `Main`.
 * [async] isolates cross-thread spans via monotonic `Trace.beginAsyncSection`/`endAsyncSection`
 * cookies so Perfetto never experiences mismatched thread-local trace stacks.
 *
 * @see PDLog
 */
package com.quandot.musicplayer.core.common

// External SDK / Jetpack / third-party libraries
import androidx.tracing.Trace
import java.util.concurrent.atomic.AtomicInteger

// ═══ Constants ═══
private const val COOKIE_MASK = 0x7FFF_FFFF

// ═══ Tracing Facade ═══
object PerfTrace {
    private val nextCookie = AtomicInteger(1)

    @PublishedApi
    internal fun allocateCookie(): Int = nextCookie.getAndIncrement() and COOKIE_MASK

    inline fun <T> section(label: String, block: () -> T): T {
        if (!Trace.isEnabled()) return block()
        Trace.beginSection(label)
        return try {
            block()
        } finally {
            Trace.endSection()
        }
    }

    inline fun <T> async(label: String, block: () -> T): T {
        if (!Trace.isEnabled()) return block()
        val cookie = allocateCookie()
        Trace.beginAsyncSection(label, cookie)
        return try {
            block()
        } finally {
            Trace.endAsyncSection(label, cookie)
        }
    }
}
