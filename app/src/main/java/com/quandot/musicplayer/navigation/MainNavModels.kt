/** MainNavModels — Navigation route models, secondary overlay enum, saver, and parallax tracker. */
package com.quandot.musicplayer.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshots.SnapshotStateMap

import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverState

// ═══ Route & Overlay Models ═══

internal sealed interface DetailRoute {
    data class Album(val albumId: Long) : DetailRoute
    data class Artist(val artistName: String) : DetailRoute
    data class Folder(val folderPath: String) : DetailRoute
    data class Genre(val genreName: String) : DetailRoute
    data class Year(val year: Int) : DetailRoute
    data class Playlist(val playlistId: Long) : DetailRoute
}

internal enum class SecondaryOverlay {
    SETTINGS,
    WEBDAV,
    AUDIO_DSP,
    USB_DAC_STATS,
    BLUETOOTH_AUDIO,
}

@Immutable
internal data class DetailStackEntry(
    val uid: Int,
    val route: DetailRoute,
    val skipEnterAnimation: Boolean = false,
)

// ═══ State Restoration Saver ═══

internal fun encodeDetailStackEntry(entry: DetailStackEntry): String {
    val encodedRoute = when (val route = entry.route) {
        is DetailRoute.Album -> "album:${route.albumId}"
        is DetailRoute.Artist -> "artist:${route.artistName}"
        is DetailRoute.Folder -> "folder:${route.folderPath}"
        is DetailRoute.Genre -> "genre:${route.genreName}"
        is DetailRoute.Year -> "year:${route.year}"
        is DetailRoute.Playlist -> "playlist:${route.playlistId}"
    }
    return "${entry.uid}|$encodedRoute"
}

internal fun decodeDetailStackEntry(encoded: String): DetailStackEntry? {
    val sep = encoded.indexOf('|')
    if (sep <= 0) return null
    val uid = encoded.substring(0, sep).toIntOrNull() ?: return null
    val rest = encoded.substring(sep + 1)
    val colon = rest.indexOf(':')
    if (colon <= 0) return null
    val type = rest.substring(0, colon)
    val value = rest.substring(colon + 1)
    val route = when (type) {
        "album" -> value.toLongOrNull()?.let { DetailRoute.Album(it) }
        "artist" -> DetailRoute.Artist(value)
        "folder" -> DetailRoute.Folder(value)
        "genre" -> DetailRoute.Genre(value)
        "year" -> value.toIntOrNull()?.let { DetailRoute.Year(it) }
        "playlist" -> value.toLongOrNull()?.let { DetailRoute.Playlist(it) }
        else -> null
    } ?: return null
    return DetailStackEntry(uid = uid, route = route)
}

internal val DetailStackSaver = listSaver<List<DetailStackEntry>, String>(
    save = { stack -> stack.map(::encodeDetailStackEntry) },
    restore = { saved -> saved.mapNotNull(::decodeDetailStackEntry) },
)

// ═══ Parallax Slide Tracker ═══

@Stable
internal class DetailStackParallaxTracker {
    private val states: SnapshotStateMap<Int, ParallaxSlideOverState> = mutableStateMapOf()

    fun register(uid: Int, state: ParallaxSlideOverState) {
        if (states[uid] !== state) {
            states[uid] = state
        }
    }

    fun unregister(uid: Int) {
        states.remove(uid)
    }

    fun underlayProgressAbove(mountedEntries: List<DetailStackEntry>, index: Int): Float {
        var maxProgress = 0f
        for (j in (index + 1) until mountedEntries.size) {
            val progress = states[mountedEntries[j].uid]?.underlayProgress ?: 0f
            if (progress > maxProgress) {
                maxProgress = progress
            }
        }
        return maxProgress
    }

    val baseUnderlayProgress: Float
        get() {
            var maxProgress = 0f
            for (state in states.values) {
                val progress = state.underlayProgress
                if (progress > maxProgress) {
                    maxProgress = progress
                }
            }
            return maxProgress
        }
}
