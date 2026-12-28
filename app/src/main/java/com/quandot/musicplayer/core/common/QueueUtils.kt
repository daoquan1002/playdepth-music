/** QueueUtils — Helper utilities for queue instance matching, Media3 media ID encoding, and index math. */
package com.quandot.musicplayer.core.common

import com.quandot.musicplayer.core.model.Song

// ═══ Instance & Identity Helpers ═══

/** Checks whether two [Song] instances represent the exact same queue item. */
fun isSameSongInstance(songA: Song?, songB: Song?): Boolean {
    if (songA == null || songB == null) return false
    if (songA === songB) return true
    return when {
        songA.instanceId > 0L && songB.instanceId > 0L -> songA.instanceId == songB.instanceId
        else -> songA.id == songB.id
    }
}

/**
 * Formats a Media3 unique media ID string from a [Song].
 */
fun formatUniqueMediaId(song: Song): String =
    formatUniqueMediaId(songId = song.id, instanceId = song.instanceId)

/**
 * Formats a Media3 unique media ID string from raw song ID and instance ID parameters.
 */
fun formatUniqueMediaId(songId: Long, instanceId: Long): String =
    if (instanceId > 0L) "$songId#$instanceId" else songId.toString()

/**
 * Parses a Media3 unique media ID string into a pair of `(songId, instanceId)`.
 */
fun parseUniqueMediaId(mediaId: String?): Pair<Long?, Long?> {
    if (mediaId.isNullOrBlank()) return Pair(null, null)
    val parts = mediaId.split("#")
    val songId = parts.firstOrNull()?.toLongOrNull()
    val instanceId = parts.getOrNull(1)?.toLongOrNull()
    return Pair(songId, instanceId)
}

// ═══ Queue Index Math ═══

/**
 * Calculates the updated position of the currently active song index when reordering queue items.
 */
fun calculateReorderedCurrentIndex(
    fromIndex: Int,
    toIndex: Int,
    currentIndex: Int,
): Int = when (currentIndex) {
    fromIndex -> toIndex
    in (fromIndex + 1)..toIndex -> currentIndex - 1
    in toIndex..<fromIndex -> currentIndex + 1
    else -> currentIndex
}

/**
 * Converts a 0-based active queue index into a 1-based display position, returning `0` when
 * the queue is empty or the index is out of bounds.
 */
fun resolveQueueDisplayPosition(
    currentIndex: Int,
    totalCount: Int,
): Int = if (totalCount > 0 && currentIndex in 0 until totalCount) currentIndex + 1 else 0
