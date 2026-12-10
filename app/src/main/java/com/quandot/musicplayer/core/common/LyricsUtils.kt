/**
 * LyricsUtils — Helper utilities for per-song lyrics offset management and JSON serialization.
 *
 * @remarks
 * Provides stable key generation for per-song timing offset persistence. Prefers canonical file paths
 * so offset preferences survive MediaStore ID shifts across full library rescans, falling back to content URIs
 * or synthetic song IDs. All timing offsets are clamped strictly within [-2000 ms, +2000 ms].
 *
 * @see Song
 * @see MusicViewModel
 */
package com.quandot.musicplayer.core.common

// External SDK / Jetpack / third-party libraries
import android.net.Uri
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.audio.MusicViewModel

// ═══ Serializer Configurations ═══
private val SONG_LYRICS_DELAYS_JSON = Json { ignoreUnknownKeys = true }
private val SONG_LYRICS_DELAYS_SERIALIZER = MapSerializer(String.serializer(), Int.serializer())

// ═══ Key Generation Helpers ═══

/**
 * Generates a stable lookup key for per-song lyrics timing offsets from a [Song] model.
 */
fun songLyricsDelayKey(song: Song): String = songLyricsDelayKey(
    songId = song.id,
    path = song.path,
    contentUri = if (song.contentUri == Uri.EMPTY) null else song.contentUri.toString(),
)

/**
 * Generates a stable lookup key for per-song lyrics timing offsets from raw file parameters.
 *
 * @remarks
 * Prioritizes file path over URI string and ID to maintain key stability across database clears.
 */
fun songLyricsDelayKey(
    songId: Long,
    path: String,
    contentUri: String?,
): String {
    if (path.isNotBlank()) return path
    val uriText = contentUri?.trim().orEmpty()
    return if ((uriText.isNotEmpty()) && (uriText != "null")) uriText else "id:$songId"
}

// ═══ Map Manipulation Helpers ═══

/**
 * Updates an immutable map of song delay offsets for the specified [song].
 */
fun updateSongLyricsDelayMap(
    current: Map<String, Int>,
    song: Song,
    delayMs: Int,
): Map<String, Int> = updateSongLyricsDelayMapByKey(
    current = current,
    key = songLyricsDelayKey(song),
    delayMs = delayMs,
)

/**
 * Updates an immutable map of song delay offsets for a specific lookup [key].
 */
fun updateSongLyricsDelayMapByKey(
    current: Map<String, Int>,
    key: String,
    delayMs: Int,
): Map<String, Int> {
    val clamped = delayMs.coerceIn(-2000, 2000)
    return if (clamped == 0) {
        if (key in current) current - key else current
    } else {
        current + (key to clamped)
    }
}

// ═══ JSON Serialization ═══

/**
 * Decodes a JSON string into a map of song delay offsets, filtering zero offsets and clamping values.
 */
fun decodeSongLyricsDelays(raw: String?): Map<String, Int> {
    if (raw.isNullOrBlank()) return emptyMap()
    val decoded = runCatching {
        SONG_LYRICS_DELAYS_JSON.decodeFromString(SONG_LYRICS_DELAYS_SERIALIZER, raw)
    }.getOrNull() ?: return emptyMap()

    return decoded
        .mapValues { (_, v) -> v.coerceIn(-2000, 2000) }
        .filterValues { it != 0 }
}

/**
 * Encodes a map of song delay offsets into a compact JSON string, filtering out zero values.
 */
fun encodeSongLyricsDelays(delays: Map<String, Int>): String =
    SONG_LYRICS_DELAYS_JSON.encodeToString(
        SONG_LYRICS_DELAYS_SERIALIZER,
        delays.filterValues { it != 0 },
    )
