/** WebDavUtils — Helper utilities for WebDAV directory entry mapping and song resolution. */
package com.quandot.musicplayer.core.common

import com.quandot.musicplayer.core.network.webdav.WebDavLibraryScanner
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.computeStableWebDavSongId

// ═══ Entry & Song Mapping Helpers ═══

/** Builds or resolves a [Song] model for a single remote WebDAV directory [entry]. */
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
