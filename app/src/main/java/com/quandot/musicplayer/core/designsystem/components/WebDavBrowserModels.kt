/**
 * WebDavBrowserModels — Navigation breadcrumb models, directory entry sorters, and file size formatters for WebDAV browsing.
 *
 * @remarks
 * Encapsulates WebDAV sort modes ([WebDavSortMode]), breadcrumb path parser ([buildWebDavBreadcrumbs]),
 * and directory/audio natural sorter ([sortWebDavEntries]).
 *
 * @see WebDavBrowserView
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.util.Locale

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.NATURAL_TEXT_COMPARATOR
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.computeStableWebDavSongId

// ═══ Browser Models ═══

/**
 * Breadcrumb segment in the WebDAV path header bar.
 */
internal data class WebDavBreadcrumb(
    val label: String,
    val remotePath: String,
)

/**
 * Directory entry sort ordering options for WebDAV remote folders.
 */
internal enum class WebDavSortMode {
    DEFAULT,
    NAME_AZ,
    NAME_ZA,
    DATE_MODIFIED,
    FILE_SIZE,
}

@Composable
internal fun WebDavSortMode.localizedLabel(): String = when (this) {
    WebDavSortMode.DEFAULT -> stringResource(R.string.common_sort_default)
    WebDavSortMode.NAME_AZ -> stringResource(R.string.common_sort_name_az)
    WebDavSortMode.NAME_ZA -> stringResource(R.string.common_sort_name_za)
    WebDavSortMode.DATE_MODIFIED -> stringResource(R.string.sort_option_date_modified)
    WebDavSortMode.FILE_SIZE -> stringResource(R.string.sort_option_file_size)
}

/**
 * Resolved audio list item pairing a [WebDavEntry] with its matched database [songId].
 */
internal data class WebDavAudioListItem(
    val entry: WebDavEntry,
    val songId: Long,
)

// ═══ Path & Sorting Engine ═══

/**
 * Parses [currentPath] relative to [rootBoundary] into an ordered list of path breadcrumbs.
 */
internal fun buildWebDavBreadcrumbs(
    currentPath: String,
    rootBoundary: String,
): List<WebDavBreadcrumb> {
    val normCur = WebDavUrlUtils.normalizeRemotePath(currentPath)
    val normRoot = WebDavUrlUtils.normalizeRemotePath(rootBoundary)
    if (normCur == normRoot) return emptyList()

    val relative = if (normRoot == "/") {
        normCur.trimStart('/')
    } else if (normCur.startsWith("$normRoot/")) {
        normCur.substring(normRoot.length + 1)
    } else {
        normCur.trimStart('/')
    }
    if (relative.isEmpty()) return emptyList()

    val result = ArrayList<WebDavBreadcrumb>()
    var acc = normRoot
    for (seg in relative.split('/')) {
        if (seg.isEmpty()) continue
        acc = WebDavUrlUtils.joinRemotePaths(acc, seg)
        result.add(WebDavBreadcrumb(label = seg, remotePath = acc))
    }
    return result
}

/**
 * Sorts [entries] according to [sortMode], returning a pair of `(sortedDirectories, sortedAudioFiles)`.
 */
internal fun sortWebDavEntries(
    entries: List<WebDavEntry>,
    sortMode: WebDavSortMode,
    accountId: String,
    allSongsById: Map<Long, Song>,
): Pair<List<WebDavEntry>, List<WebDavEntry>> {
    fun songFor(entry: WebDavEntry): Song? {
        val canonicalUri = WebDavUrlUtils.buildWebDavInternalUri(accountId, entry.remotePath)
        return allSongsById[computeStableWebDavSongId(canonicalUri)]
    }

    val rawDirs = entries.filter { it.isDirectory }
    val rawAudio = entries.filter { it.isAudio }
    val resolvedSongs = if (sortMode == WebDavSortMode.DEFAULT || sortMode == WebDavSortMode.DATE_MODIFIED) {
        HashMap<String, Song?>(rawAudio.size).apply {
            for (entry in rawAudio) {
                put(entry.remotePath, songFor(entry))
            }
        }
    } else {
        emptyMap()
    }

    val sortedDirs = when (sortMode) {
        WebDavSortMode.DEFAULT, WebDavSortMode.NAME_AZ, WebDavSortMode.FILE_SIZE ->
            rawDirs.sortedWith(compareBy(NATURAL_TEXT_COMPARATOR) { it.name })
        WebDavSortMode.NAME_ZA ->
            rawDirs.sortedWith(compareByDescending<WebDavEntry, String>(NATURAL_TEXT_COMPARATOR) { it.name })
        WebDavSortMode.DATE_MODIFIED ->
            rawDirs.sortedWith(
                compareByDescending<WebDavEntry> { it.lastModifiedSec }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
            )
    }

    val sortedAudio = when (sortMode) {
        WebDavSortMode.DEFAULT ->
            rawAudio.sortedWith(
                compareBy<WebDavEntry> { resolvedSongs[it.remotePath]?.let { s -> if (s.trackNumber > 0) 0 else 1 } ?: 1 }
                    .thenBy { resolvedSongs[it.remotePath]?.discNumber?.takeIf { d -> d > 0 } ?: 0 }
                    .thenBy { resolvedSongs[it.remotePath]?.trackNumber?.takeIf { t -> t > 0 } ?: Int.MAX_VALUE }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
            )
        WebDavSortMode.NAME_AZ ->
            rawAudio.sortedWith(compareBy(NATURAL_TEXT_COMPARATOR) { it.name })
        WebDavSortMode.NAME_ZA ->
            rawAudio.sortedWith(compareByDescending<WebDavEntry, String>(NATURAL_TEXT_COMPARATOR) { it.name })
        WebDavSortMode.DATE_MODIFIED ->
            rawAudio.sortedWith(
                compareByDescending<WebDavEntry> { maxOf(it.lastModifiedSec, resolvedSongs[it.remotePath]?.dateModified ?: 0L) }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
            )
        WebDavSortMode.FILE_SIZE ->
            rawAudio.sortedWith(
                compareByDescending<WebDavEntry> { it.sizeBytes }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
            )
    }

    return sortedDirs to sortedAudio
}

// ═══ Formatting Helpers ═══

/**
 * Formats file [bytes] into compact `B`, `KB`, `MB`, or `GB` human-readable strings.
 */
internal fun formatFileSizeCompact(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }
}
