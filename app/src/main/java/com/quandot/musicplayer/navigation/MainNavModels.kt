/**
 * MainNavModels — Navigation route sealed interfaces, detail stack entry classes, and parallax trackers.
 *
 * @remarks
 * Encapsulates the detail stack navigation routes ([DetailRoute]) and their persistent restoration saver
 * ([DetailStackSaver]). Tracks active slide-over underlay progress ([DetailStackParallaxTracker]) so
 * multi-level detail screens shift seamlessly under top overlays.
 *
 * @see MainScreen
 * @see DetailStackOverlay
 */
package com.quandot.musicplayer.navigation

// External SDK / Jetpack / third-party libraries
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshots.SnapshotStateMap

// Internal modules
import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverState

// ═══ Detail Route Sealed Interface ═══

internal sealed interface DetailRoute {
    data class Album(val albumId: Long) : DetailRoute
    data class Artist(val artistName: String) : DetailRoute
    data class Folder(val folderPath: String) : DetailRoute
    data class Genre(val genreName: String) : DetailRoute
    data class Year(val year: Int) : DetailRoute
    data class Playlist(val playlistId: Long) : DetailRoute
}

// ═══ Backstack Entry Model ═══

@Immutable
internal data class DetailStackEntry(
    val uid: Int,
    val route: DetailRoute,
    val skipEnterAnimation: Boolean = false,
)

// ═══ State Restoration Saver ═══

internal val DetailStackSaver = listSaver<List<DetailStackEntry>, String>(
    save = { stack ->
        stack.map { entry ->
            val encodedRoute = when (val r = entry.route) {
                is DetailRoute.Album -> "album:${r.albumId}"
                is DetailRoute.Artist -> "artist:${r.artistName}"
                is DetailRoute.Folder -> "folder:${r.folderPath}"
                is DetailRoute.Genre -> "genre:${r.genreName}"
                is DetailRoute.Year -> "year:${r.year}"
                is DetailRoute.Playlist -> "playlist:${r.playlistId}"
            }
            "${entry.uid}|$encodedRoute"
        }
    },
    restore = { saved ->
        saved.mapNotNull { item ->
            val sep = item.indexOf('|')
            if (sep <= 0) return@mapNotNull null
            val uid = item.substring(0, sep).toIntOrNull() ?: return@mapNotNull null
            val rest = item.substring(sep + 1)
            val colon = rest.indexOf(':')
            if (colon <= 0) return@mapNotNull null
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
            } ?: return@mapNotNull null
            DetailStackEntry(uid = uid, route = route)
        }
    },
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
        var maxP = 0f
        for (j in (index + 1) until mountedEntries.size) {
            val p = states[mountedEntries[j].uid]?.underlayProgress ?: 0f
            if (p > maxP) maxP = p
        }
        return maxP
    }

    val baseUnderlayProgress: Float
        get() {
            var maxP = 0f
            for (state in states.values) {
                val p = state.underlayProgress
                if (p > maxP) maxP = p
            }
            return maxP
        }
}
