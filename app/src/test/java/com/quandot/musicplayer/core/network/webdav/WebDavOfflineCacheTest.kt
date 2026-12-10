package com.quandot.musicplayer.core.network.webdav

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class WebDavOfflineCacheTest {

    @Test
    fun resolveWebDavCacheMaxBytes_handlesToggleAndMinimumClamp() {
        assertEquals(Long.MAX_VALUE, resolveWebDavCacheMaxBytes(autoCleanEnabled = false, maxSizeMb = 512))
        assertEquals(1024L * 1024L * 1024L, resolveWebDavCacheMaxBytes(autoCleanEnabled = true, maxSizeMb = 1024))
        assertEquals(64L * 1024L * 1024L, resolveWebDavCacheMaxBytes(autoCleanEnabled = true, maxSizeMb = 8))
    }

    @Test
    fun dynamicLruEvictor_evictsOldestSpansAndRespondsToDynamicCapChanges() {
        val evictor = DynamicLruWebDavCacheEvictor(initialMaxBytes = 250L)
        val removedKeys = mutableListOf<String>()
        val cache = fakeCache(removedKeys, lockedKeys = emptySet(), evictor = evictor)

        val spanA = CacheSpan("webdav://acc/a.flac", 0L, 100L, 10L, null)
        val spanB = CacheSpan("webdav://acc/b.flac", 0L, 100L, 20L, null)
        val spanC = CacheSpan("webdav://acc/c.flac", 0L, 100L, 30L, null)

        evictor.onSpanAdded(cache, spanA)
        evictor.onSpanAdded(cache, spanB)
        assertTrue(removedKeys.isEmpty())

        // Adding 100B exceeds 250B -> oldest span (spanA) must be evicted
        evictor.onSpanAdded(cache, spanC)
        assertEquals(listOf("webdav://acc/a.flac"), removedKeys)

        // Shrinking cap dynamically to 100B must immediately evict spanB, keeping newest spanC
        evictor.updateMaxBytes(cache, 100L)
        assertEquals(listOf("webdav://acc/a.flac", "webdav://acc/b.flac"), removedKeys)
    }

    @Test
    fun dynamicLruEvictor_skipsLockedSpansWithoutSpinningAndRespectsUnlimitedMode() {
        val evictor = DynamicLruWebDavCacheEvictor(initialMaxBytes = 250L)
        val removedKeys = mutableListOf<String>()
        val locked = setOf("webdav://acc/locked.flac")
        val cache = fakeCache(removedKeys, lockedKeys = locked, evictor = evictor)

        val lockedOldest = CacheSpan("webdav://acc/locked.flac", 0L, 120L, 5L, null)
        val unlockedSecond = CacheSpan("webdav://acc/older.flac", 0L, 100L, 15L, null)
        val newest = CacheSpan("webdav://acc/new.flac", 0L, 100L, 25L, null)

        evictor.onSpanAdded(cache, lockedOldest)
        evictor.onSpanAdded(cache, unlockedSecond)
        evictor.onSpanAdded(cache, newest)

        // lockedOldest cannot be removed, so unlockedSecond must be evicted instead
        assertFalse(removedKeys.contains("webdav://acc/locked.flac"))
        assertEquals(listOf("webdav://acc/older.flac"), removedKeys)

        // Disabling auto-clean (Long.MAX_VALUE) preserves newly added spans
        evictor.updateMaxBytes(cache, Long.MAX_VALUE)
        evictor.onSpanAdded(cache, CacheSpan("webdav://acc/huge.flac", 0L, 10_000L, 50L, null))
        assertEquals(1, removedKeys.size)
    }

    private fun fakeCache(
        removedKeys: MutableList<String>,
        lockedKeys: Set<String>,
        evictor: DynamicLruWebDavCacheEvictor,
    ): Cache = Proxy.newProxyInstance(
        Cache::class.java.classLoader,
        arrayOf(Cache::class.java),
    ) { proxy, method, args ->
        if (method.name == "removeSpan" && args != null && args.isNotEmpty()) {
            val span = args[0] as CacheSpan
            if (span.key !in lockedKeys) {
                removedKeys.add(span.key)
                evictor.onSpanRemoved(proxy as Cache, span)
            }
            return@newProxyInstance Unit
        }
        when (method.returnType) {
            java.lang.Boolean.TYPE -> false
            Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            else -> null
        }
    } as Cache
}
