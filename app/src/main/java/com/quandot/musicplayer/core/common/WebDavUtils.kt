/**
 * WebDavUtils — Helper utilities for WebDAV directory entry mapping and song resolution.
 *
 * @remarks
 * Converts remote WebDAV directory entries into PlayDepth [Song] instances using synthetic song IDs
 * ([computeStableWebDavSongId]). Prioritizes existing songs cached in memory so playback state and metadata
 * remain intact during directory browsing and queue insertion.
 *
 * @see WebDavAccount
 * @see WebDavEntry
 * @see WebDavLibraryScanner
 * @see Song
 */
package com.quandot.musicplayer.core.common

// Internal modules
import com.quandot.musicplayer.core.network.webdav.WebDavLibraryScanner
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.computeStableWebDavSongId

// ═══ Entry & Song Mapping Helpers ═══

/**
 * Builds or resolves a [Song] model for a single remote WebDAV directory [entry].
 *
 * @remarks
 * Checks [existingSongsById] first using the synthetic internal URI ID to preserve enriched metadata.
 */
fun resolveWebDavSongForBrowse(
    account: WebDavAccount,
    entry: WebDavEntry,
    existingSongsById: Map<Long, Song>,
): Song {
    val internalUri = WebDavUrlUtils.buildWebDavInternalUri(account.id, entry.remotePath)
    val songId = computeStableWebDavSongId(internalUri)
    return existingSongsById[songId] ?: WebDavLibraryScanner.buildSongFromWebDavEntry(account, entry)
}

/**
 * Maps a list of remote WebDAV directory [folderEntries] to audio [Song] instances, filtering non-audio files.
 */
fun mapWebDavAudioEntriesToSongs(
    account: WebDavAccount,
    folderEntries: List<WebDavEntry>,
    existingSongsById: Map<Long, Song>,
): List<Song> {
    val audioEntries = folderEntries.filter { it.isAudio }
    if (audioEntries.isEmpty()) return emptyList()

    return audioEntries.map { item ->
        val internalUri = WebDavUrlUtils.buildWebDavInternalUri(account.id, item.remotePath)
        val id = computeStableWebDavSongId(internalUri)
        existingSongsById[id] ?: WebDavLibraryScanner.buildSongFromWebDavEntry(account, item)
    }
}
