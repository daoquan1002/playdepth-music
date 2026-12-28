/** MusicDbCollectionsStore — Playlist, favorite, and user library backup SQLite operations. */
package com.quandot.musicplayer.core.database

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import androidx.core.net.toUri
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.database.scanner.SongUpsertEntry
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.computeStableWebDavSongId
import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

// ═══ Playlists & Favorites CRUD ═══
internal fun MusicDbHelper.dbGetAllPlaylists(): List<Playlist> {
    val list = mutableListOf<Playlist>()
    val db = readableDatabase
    val query = """
        SELECT p.${MusicDbHelper.COL_PLAYLIST_ID}, p.${MusicDbHelper.COL_PLAYLIST_NAME}, p.${MusicDbHelper.COL_PLAYLIST_IS_SYSTEM}, p.${MusicDbHelper.COL_PLAYLIST_CREATED_AT},
               COUNT(s.${MusicDbHelper.COL_ID}) AS song_count
        FROM ${MusicDbHelper.TABLE_PLAYLISTS} p
        LEFT JOIN ${MusicDbHelper.TABLE_PLAYLIST_SONGS} ps ON p.${MusicDbHelper.COL_PLAYLIST_ID} = ps.${MusicDbHelper.COL_PS_PLAYLIST_ID}
        LEFT JOIN ${MusicDbHelper.TABLE_SONGS} s ON ps.${MusicDbHelper.COL_PS_SONG_ID} = s.${MusicDbHelper.COL_ID}
        GROUP BY p.${MusicDbHelper.COL_PLAYLIST_ID}
        ORDER BY p.${MusicDbHelper.COL_PLAYLIST_IS_SYSTEM} DESC, p.${MusicDbHelper.COL_PLAYLIST_CREATED_AT} ASC
    """.trimIndent()
    try {
        db.rawQuery(query, null).use { c ->
            val idCol = c.getColumnIndexOrThrow(MusicDbHelper.COL_PLAYLIST_ID)
            val nameCol = c.getColumnIndexOrThrow(MusicDbHelper.COL_PLAYLIST_NAME)
            val isSysCol = c.getColumnIndexOrThrow(MusicDbHelper.COL_PLAYLIST_IS_SYSTEM)
            val createdCol = c.getColumnIndexOrThrow(MusicDbHelper.COL_PLAYLIST_CREATED_AT)
            val countCol = c.getColumnIndexOrThrow("song_count")
            while (c.moveToNext()) {
                list.add(
                    Playlist(
                        id = c.getLong(idCol),
                        name = c.getString(nameCol),
                        songCount = c.getInt(countCol),
                        isSystem = c.getInt(isSysCol) == 1,
                        createdAt = c.getLong(createdCol),
                    ),
                )
            }
        }
        val historyPlaylist = Playlist(MusicDbHelper.HISTORY_PLAYLIST_ID, MusicDbHelper.HISTORY_PLAYLIST_NAME, isSystem = true, createdAt = 0L, songCount = getHistorySongCount(db))
        val insertIdx = list.indexOfLast { it.isSystem }.let { if (it >= 0) it + 1 else 0 }
        list.add(insertIdx, historyPlaylist)
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=getAllPlaylists", e)
    }
    return list
}

internal fun MusicDbHelper.dbCreatePlaylist(name: String): Long {
    if (name.isBlank()) return -1L
    return try {
        val values = ContentValues().apply {
            put(MusicDbHelper.COL_PLAYLIST_NAME, name.trim())
            put(MusicDbHelper.COL_PLAYLIST_IS_SYSTEM, 0)
            put(MusicDbHelper.COL_PLAYLIST_CREATED_AT, System.currentTimeMillis())
        }
        writableDatabase.insert(MusicDbHelper.TABLE_PLAYLISTS, null, values)
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=createPlaylist", e)
        -1L
    }
}

internal fun MusicDbHelper.dbDeletePlaylist(playlistId: Long): Boolean {
    if ((playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) || (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID)) return false
    val db = writableDatabase
    return try {
        db.transaction(exclusive = false) {
            db.delete(MusicDbHelper.TABLE_PLAYLIST_SONGS, "${MusicDbHelper.COL_PS_PLAYLIST_ID} = ?", arrayOf(playlistId.toString()))
            db.delete(MusicDbHelper.TABLE_PLAYLISTS, "${MusicDbHelper.COL_PLAYLIST_ID} = ?", arrayOf(playlistId.toString()))
            true
        }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=deletePlaylist id=$playlistId", e)
        false
    }
}

internal fun MusicDbHelper.dbRenamePlaylist(playlistId: Long, newName: String): Boolean {
    if ((playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) || (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) || newName.isBlank()) return false
    return try {
        val values = ContentValues().apply { put(MusicDbHelper.COL_PLAYLIST_NAME, newName.trim()) }
        writableDatabase.update(MusicDbHelper.TABLE_PLAYLISTS, values, "${MusicDbHelper.COL_PLAYLIST_ID} = ?", arrayOf(playlistId.toString())) > 0
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=renamePlaylist id=$playlistId", e)
        false
    }
}

internal fun MusicDbHelper.dbGetPlaylistSongIds(playlistId: Long): List<Long> {
    val list = mutableListOf<Long>()
    val (query, args) = if (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) {
        "SELECT h.${MusicDbHelper.COL_HISTORY_SONG_ID} FROM ${MusicDbHelper.TABLE_PLAYBACK_HISTORY} h INNER JOIN ${MusicDbHelper.TABLE_SONGS} s ON h.${MusicDbHelper.COL_HISTORY_SONG_ID} = s.${MusicDbHelper.COL_ID} GROUP BY h.${MusicDbHelper.COL_HISTORY_SONG_ID} ORDER BY MAX(h.${MusicDbHelper.COL_HISTORY_PLAYED_AT}) DESC" to null
    } else {
        "SELECT ${MusicDbHelper.COL_PS_SONG_ID} FROM ${MusicDbHelper.TABLE_PLAYLIST_SONGS} WHERE ${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? ORDER BY ${MusicDbHelper.COL_PS_ADDED_AT} DESC" to arrayOf(playlistId.toString())
    }
    try {
        readableDatabase.rawQuery(query, args).use { c -> while (c.moveToNext()) list.add(c.getLong(0)) }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=getPlaylistSongIds id=$playlistId", e)
    }
    return list
}

internal fun MusicDbHelper.dbAddSongToPlaylist(playlistId: Long, songId: Long): Boolean {
    if (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) return false
    return try {
        writableDatabase.insertWithOnConflict(MusicDbHelper.TABLE_PLAYLIST_SONGS, null, playlistSongValues(playlistId, songId, System.currentTimeMillis()), SQLiteDatabase.CONFLICT_IGNORE) >= 0
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=addSongToPlaylist pid=$playlistId sid=$songId", e)
        false
    }
}

internal fun MusicDbHelper.dbAddSongsToPlaylist(playlistId: Long, songIds: List<Long>): Boolean {
    if ((playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) || songIds.isEmpty()) return false
    val db = writableDatabase
    return try {
        db.transaction(exclusive = false) {
            val baseTime = System.currentTimeMillis()
            val total = songIds.size
            for (i in songIds.indices) {
                db.insertWithOnConflict(MusicDbHelper.TABLE_PLAYLIST_SONGS, null, playlistSongValues(playlistId, songIds[i], baseTime + (total - i)), SQLiteDatabase.CONFLICT_IGNORE)
            }
            true
        }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=addSongsToPlaylist pid=$playlistId count=${songIds.size}", e)
        false
    }
}

internal fun MusicDbHelper.dbRemoveSongFromPlaylist(playlistId: Long, songId: Long): Boolean {
    if (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) return removeSongFromPlaybackHistory(songId)
    return try {
        writableDatabase.delete(MusicDbHelper.TABLE_PLAYLIST_SONGS, "${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? AND ${MusicDbHelper.COL_PS_SONG_ID} = ?", arrayOf(playlistId.toString(), songId.toString())) > 0
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=removeSongFromPlaylist pid=$playlistId sid=$songId", e)
        false
    }
}

internal fun MusicDbHelper.dbGetAllFavoriteSongIds(): Set<Long> = buildSet {
    try {
        readableDatabase.rawQuery("SELECT ${MusicDbHelper.COL_PS_SONG_ID} FROM ${MusicDbHelper.TABLE_PLAYLIST_SONGS} WHERE ${MusicDbHelper.COL_PS_PLAYLIST_ID} = ?", arrayOf(MusicDbHelper.FAVORITES_PLAYLIST_ID.toString())).use { c ->
            while (c.moveToNext()) add(c.getLong(0))
        }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=getAllFavoriteSongIds", e)
    }
}

internal fun MusicDbHelper.dbIsSongFavorite(songId: Long): Boolean = try {
    readableDatabase.rawQuery("SELECT 1 FROM ${MusicDbHelper.TABLE_PLAYLIST_SONGS} WHERE ${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? AND ${MusicDbHelper.COL_PS_SONG_ID} = ? LIMIT 1", arrayOf(MusicDbHelper.FAVORITES_PLAYLIST_ID.toString(), songId.toString())).use { it.moveToFirst() }
} catch (e: Exception) {
    PDLog.e(PDLog.SCANNER, "DB_ERR", "op=isSongFavorite sid=$songId", e)
    false
}

internal fun MusicDbHelper.dbToggleFavorite(songId: Long): Boolean {
    val db = writableDatabase
    return try {
        db.transaction(exclusive = false) {
            val args = arrayOf(MusicDbHelper.FAVORITES_PLAYLIST_ID.toString(), songId.toString())
            val isCurrentlyFav = db.rawQuery("SELECT 1 FROM ${MusicDbHelper.TABLE_PLAYLIST_SONGS} WHERE ${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? AND ${MusicDbHelper.COL_PS_SONG_ID} = ? LIMIT 1", args).use { it.moveToFirst() }
            if (isCurrentlyFav) {
                db.delete(MusicDbHelper.TABLE_PLAYLIST_SONGS, "${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? AND ${MusicDbHelper.COL_PS_SONG_ID} = ?", args)
                false
            } else {
                db.insertWithOnConflict(MusicDbHelper.TABLE_PLAYLIST_SONGS, null, playlistSongValues(MusicDbHelper.FAVORITES_PLAYLIST_ID, songId, System.currentTimeMillis()), SQLiteDatabase.CONFLICT_IGNORE)
                true
            }
        }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=toggleFavorite sid=$songId", e)
        false
    }
}

internal fun MusicDbHelper.dbDeleteSongById(songId: Long) {
    val db = writableDatabase
    try {
        db.transaction(exclusive = false) {
            val idStr = songId.toString()
            val affectedAlbumId = db.rawQuery("SELECT ${MusicDbHelper.COL_ALBUM_ID} FROM ${MusicDbHelper.TABLE_SONGS} WHERE ${MusicDbHelper.COL_ID} = ? LIMIT 1", arrayOf(idStr)).use { c -> if (c.moveToFirst()) c.getLong(0) else null }
            val deletedRows = db.delete(MusicDbHelper.TABLE_SONGS, "${MusicDbHelper.COL_ID} = ?", arrayOf(idStr))
            db.delete(MusicDbHelper.TABLE_PLAYLIST_SONGS, "${MusicDbHelper.COL_PS_SONG_ID} = ?", arrayOf(idStr))
            db.delete(MusicDbHelper.TABLE_PLAYBACK_HISTORY, "${MusicDbHelper.COL_HISTORY_SONG_ID} = ?", arrayOf(idStr))
            if ((deletedRows > 0) && (affectedAlbumId != null)) {
                val albumArgs = arrayOf<Any>(affectedAlbumId)
                db.execSQL("UPDATE ${MusicDbHelper.TABLE_ALBUMS} SET ${MusicDbHelper.COL_SONG_COUNT} = ${MusicDbHelper.COL_SONG_COUNT} - 1 WHERE ${MusicDbHelper.COL_ID} = ?", albumArgs)
                db.execSQL("DELETE FROM ${MusicDbHelper.TABLE_ALBUMS} WHERE ${MusicDbHelper.COL_ID} = ? AND ${MusicDbHelper.COL_SONG_COUNT} <= 0", albumArgs)
            }
        }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=deleteSongById sid=$songId", e)
    }
}

// ═══ User Data Export & Import ═══
internal fun MusicDbHelper.dbExportUserDataJson(): JSONObject {
    val root = JSONObject()
    val db = readableDatabase
    val songLookup = HashMap<Long, Triple<String, String, String>>()
    runCatching {
        db.rawQuery("SELECT ${MusicDbHelper.COL_ID}, ${MusicDbHelper.COL_PATH}, ${MusicDbHelper.COL_TITLE}, ${MusicDbHelper.COL_ARTIST} FROM ${MusicDbHelper.TABLE_SONGS}", null).use { c ->
            while (c.moveToNext()) songLookup[c.getLong(0)] = Triple(c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getString(3).orEmpty())
        }
    }
    val referencedWebDavIds = LinkedHashSet<Long>()
    fun buildSongEntry(songId: Long, timestamp: Long, timeKey: String): JSONObject {
        val meta = songLookup[songId]
        val path = meta?.first.orEmpty()
        if (isWebDavPath(path)) referencedWebDavIds.add(songId)
        return JSONObject().apply {
            put("songId", songId); put("path", path); put("title", meta?.second.orEmpty()); put("artist", meta?.third.orEmpty()); put(timeKey, timestamp)
        }
    }

    val favArray = JSONArray()
    runCatching {
        db.rawQuery("SELECT ${MusicDbHelper.COL_PS_SONG_ID}, ${MusicDbHelper.COL_PS_ADDED_AT} FROM ${MusicDbHelper.TABLE_PLAYLIST_SONGS} WHERE ${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? ORDER BY ${MusicDbHelper.COL_PS_ADDED_AT} ASC", arrayOf(MusicDbHelper.FAVORITES_PLAYLIST_ID.toString())).use { c ->
            while (c.moveToNext()) favArray.put(buildSongEntry(c.getLong(0), c.getLong(1), "addedAt"))
        }
    }
    root.put("favorites", favArray)

    val playlistsArray = JSONArray()
    runCatching {
        db.rawQuery("SELECT ${MusicDbHelper.COL_PLAYLIST_ID}, ${MusicDbHelper.COL_PLAYLIST_NAME}, ${MusicDbHelper.COL_PLAYLIST_CREATED_AT} FROM ${MusicDbHelper.TABLE_PLAYLISTS} WHERE ${MusicDbHelper.COL_PLAYLIST_IS_SYSTEM} = 0 ORDER BY ${MusicDbHelper.COL_PLAYLIST_CREATED_AT} ASC", null).use { c ->
            while (c.moveToNext()) {
                val plId = c.getLong(0)
                val songsArr = JSONArray()
                db.rawQuery("SELECT ${MusicDbHelper.COL_PS_SONG_ID}, ${MusicDbHelper.COL_PS_ADDED_AT} FROM ${MusicDbHelper.TABLE_PLAYLIST_SONGS} WHERE ${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? ORDER BY ${MusicDbHelper.COL_PS_ADDED_AT} ASC", arrayOf(plId.toString())).use { sc ->
                    while (sc.moveToNext()) songsArr.put(buildSongEntry(sc.getLong(0), sc.getLong(1), "addedAt"))
                }
                playlistsArray.put(JSONObject().apply { put("name", c.getString(1).orEmpty()); put("createdAt", c.getLong(2)); put("songs", songsArr) })
            }
        }
    }
    root.put("playlists", playlistsArray)

    val historyArray = JSONArray()
    runCatching {
        db.rawQuery("SELECT ${MusicDbHelper.COL_HISTORY_SONG_ID}, ${MusicDbHelper.COL_HISTORY_PLAYED_AT} FROM ${MusicDbHelper.TABLE_PLAYBACK_HISTORY} ORDER BY ${MusicDbHelper.COL_HISTORY_PLAYED_AT} DESC LIMIT ${MusicDbHelper.PLAYBACK_HISTORY_MAX_ROWS}", null).use { c ->
            while (c.moveToNext()) historyArray.put(buildSongEntry(c.getLong(0), c.getLong(1), "playedAt"))
        }
    }
    root.put("history", historyArray)

    if (referencedWebDavIds.isNotEmpty()) {
        val webDavArray = JSONArray()
        val songsById = getAllSongs().associateBy { it.id }
        for (sid in referencedWebDavIds) {
            val song = songsById[sid] ?: continue
            if (!isWebDavPath(song.path) && !isWebDavPath(song.contentUri.toString())) continue
            webDavArray.put(
                JSONObject().apply {
                    put("id", song.id); put("title", song.title); put("artist", song.artist); put("album", song.album)
                    put("duration", song.duration); put("contentUri", song.contentUri.toString()); put("albumArtUri", song.albumArtUri?.toString().orEmpty())
                    put("gradStart", song.albumGradientColorStart); put("gradEnd", song.albumGradientColorEnd); put("path", song.path)
                    put("dateAdded", song.dateAdded); put("albumId", song.albumId); put("trackNumber", song.trackNumber)
                    put("year", song.year); put("genre", song.genre); put("albumArtist", song.albumArtist); put("discNumber", song.discNumber)
                    put("fileSize", song.fileSize); put("dateModified", song.dateModified); put("sampleRate", song.sampleRate)
                    put("bitDepth", song.bitDepth); put("bitrate", song.bitrate); put("codec", song.codec)
                },
            )
        }
        if (webDavArray.length() > 0) root.put("webdavTracks", webDavArray)
    }
    return root
}

internal fun MusicDbHelper.dbImportUserDataJsonWithStats(
    data: JSONObject,
    webDavAccountIdRemap: Map<String, String>,
    validRestoredWebDavAccountIds: Set<String>,
): BackupLibraryImportResult {
    var seededWebDavTracksCount = 0
    val webDavTracksArr = data.optJSONArray("webdavTracks")
    if ((webDavTracksArr != null) && validRestoredWebDavAccountIds.isNotEmpty()) {
        val existingIds = getAllSongs().mapTo(HashSet()) { it.id }
        val toSeed = ArrayList<SongUpsertEntry>()
        for (i in 0 until webDavTracksArr.length()) {
            val obj = webDavTracksArr.optJSONObject(i) ?: continue
            val rawPath = obj.optString("path", "")
            val rawContentUri = obj.optString("contentUri", rawPath)
            val sourceWebDav = rawContentUri.takeIf(::isWebDavPath) ?: rawPath.takeIf(::isWebDavPath) ?: continue
            val (parsedAccountId, remotePath) = WebDavUrlUtils.parseWebDavInternalUri(sourceWebDav) ?: continue
            val resolvedAccountId = webDavAccountIdRemap[parsedAccountId] ?: parsedAccountId
            if (resolvedAccountId !in validRestoredWebDavAccountIds) continue

            val resolvedInternalUri = WebDavUrlUtils.buildWebDavInternalUri(resolvedAccountId, remotePath)
            val resolvedDisplayPath = WebDavUrlUtils.buildWebDavDisplayPath(resolvedAccountId, remotePath)
            val resolvedSongId = computeStableWebDavSongId(resolvedInternalUri)
            if (!existingIds.add(resolvedSongId)) continue

            val resolvedArtStr = obj.optString("albumArtUri", "").takeIf { it.isNotBlank() }
            val song = Song(
                id = resolvedSongId, title = obj.optString("title", ""), artist = obj.optString("artist", ""), album = obj.optString("album", ""),
                duration = obj.optLong("duration", 0L), contentUri = resolvedInternalUri.toUri(),
                albumArtUri = resolvedArtStr?.let { rawArt -> if (isWebDavPath(rawArt)) resolvedInternalUri.toUri() else rawArt.toUri() },
                albumGradientColorStart = obj.optLong("gradStart", 0xFF667EEAL), albumGradientColorEnd = obj.optLong("gradEnd", 0xFF764BA2L),
                path = resolvedDisplayPath, dateAdded = obj.optLong("dateAdded", 0L), albumId = obj.optLong("albumId", 0L),
                trackNumber = obj.optInt("trackNumber", 0), year = obj.optInt("year", 0), genre = obj.optString("genre", ""),
                albumArtist = obj.optString("albumArtist", ""), discNumber = obj.optInt("discNumber", 0),
                fileSize = obj.optLong("fileSize", 0L), dateModified = obj.optLong("dateModified", 0L),
                sampleRate = obj.optInt("sampleRate", 0), bitDepth = obj.optInt("bitDepth", 0),
                bitrate = obj.optInt("bitrate", 0), codec = obj.optString("codec", ""),
            )
            toSeed.add(SongUpsertEntry(song = song, isUpdate = false))
        }
        if (toSeed.isNotEmpty()) {
            upsertSongsBatch(toSeed)
            seededWebDavTracksCount = toSeed.size
        }
    }

    val db = writableDatabase
    val idSet = HashSet<Long>()
    val pathMap = HashMap<String, Long>()
    val fileNameTitleMap = HashMap<String, Long>()
    val titleArtistMap = HashMap<String, Long>()
    runCatching {
        db.rawQuery("SELECT ${MusicDbHelper.COL_ID}, ${MusicDbHelper.COL_PATH}, ${MusicDbHelper.COL_TITLE}, ${MusicDbHelper.COL_ARTIST} FROM ${MusicDbHelper.TABLE_SONGS}", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val path = c.getString(1).orEmpty()
                val title = c.getString(2).orEmpty()
                val artist = c.getString(3).orEmpty()
                idSet.add(id)
                if (path.isNotBlank()) {
                    pathMap[path.lowercase()] = id
                    val fileName = File(path).name.lowercase()
                    if (fileName.isNotBlank()) fileNameTitleMap["$fileName|${title.lowercase()}"] = id
                }
                if (title.isNotBlank()) titleArtistMap["${title.trim().lowercase()}|${artist.trim().lowercase()}"] = id
            }
        }
    }

    fun resolveSongId(obj: JSONObject): Long? {
        val rawPath = obj.optString("path", "")
        val path = if (isWebDavPath(rawPath) && webDavAccountIdRemap.isNotEmpty()) {
            val parsed = WebDavUrlUtils.parseWebDavInternalUri(rawPath)
            parsed?.let { webDavAccountIdRemap[it.first]?.let { accId -> WebDavUrlUtils.buildWebDavDisplayPath(accId, it.second) } } ?: rawPath
        } else {
            rawPath
        }
        if (path.isNotBlank()) pathMap[path.lowercase()]?.let { return it }
        val title = obj.optString("title", "")
        val artist = obj.optString("artist", "")
        if (path.isNotBlank() && title.isNotBlank()) fileNameTitleMap["${File(path).name.lowercase()}|${title.lowercase()}"]?.let { return it }
        if (title.isNotBlank()) titleArtistMap["${title.trim().lowercase()}|${artist.trim().lowercase()}"]?.let { return it }
        return obj.optLong("songId", -1L).takeIf { (it != 0L) && idSet.contains(it) }
    }

    var restoredPlaylistsCount = 0
    var restoredFavoritesCount = 0
    var restoredHistoryCount = 0
    db.transaction(exclusive = false) {
        val favArray = data.optJSONArray("favorites")
        if (favArray != null) {
            for (i in 0 until favArray.length()) {
                val item = favArray.optJSONObject(i) ?: continue
                val resolvedId = resolveSongId(item) ?: continue
                val values = playlistSongValues(MusicDbHelper.FAVORITES_PLAYLIST_ID, resolvedId, item.optLong("addedAt", System.currentTimeMillis()))
                if (db.insertWithOnConflict(MusicDbHelper.TABLE_PLAYLIST_SONGS, null, values, SQLiteDatabase.CONFLICT_IGNORE) >= 0) restoredFavoritesCount++
            }
        }

        val existingPlaylistsByName = HashMap<String, Long>()
        db.rawQuery("SELECT ${MusicDbHelper.COL_PLAYLIST_ID}, ${MusicDbHelper.COL_PLAYLIST_NAME} FROM ${MusicDbHelper.TABLE_PLAYLISTS} WHERE ${MusicDbHelper.COL_PLAYLIST_IS_SYSTEM} = 0", null).use { c ->
            while (c.moveToNext()) existingPlaylistsByName[c.getString(1).orEmpty().trim().lowercase()] = c.getLong(0)
        }
        val playlistsArray = data.optJSONArray("playlists")
        if (playlistsArray != null) {
            for (i in 0 until playlistsArray.length()) {
                val plObj = playlistsArray.optJSONObject(i) ?: continue
                val name = plObj.optString("name", "").trim()
                if (name.isBlank()) continue
                val existingId = existingPlaylistsByName[name.lowercase()]
                val targetPlId = if ((existingId != null) && (existingId > 0L)) {
                    existingId
                } else {
                    val plValues = ContentValues().apply {
                        put(MusicDbHelper.COL_PLAYLIST_NAME, name)
                        put(MusicDbHelper.COL_PLAYLIST_IS_SYSTEM, 0)
                        put(MusicDbHelper.COL_PLAYLIST_CREATED_AT, plObj.optLong("createdAt", System.currentTimeMillis()))
                    }
                    db.insert(MusicDbHelper.TABLE_PLAYLISTS, null, plValues).also { inserted ->
                        if (inserted > 0L) existingPlaylistsByName[name.lowercase()] = inserted
                    }
                }
                if (targetPlId <= 0L) continue
                restoredPlaylistsCount++
                val songsArr = plObj.optJSONArray("songs") ?: continue
                for (j in 0 until songsArr.length()) {
                    val sObj = songsArr.optJSONObject(j) ?: continue
                    val resolvedId = resolveSongId(sObj) ?: continue
                    db.insertWithOnConflict(MusicDbHelper.TABLE_PLAYLIST_SONGS, null, playlistSongValues(targetPlId, resolvedId, sObj.optLong("addedAt", System.currentTimeMillis())), SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
        }

        val historyArray = data.optJSONArray("history")
        if ((historyArray != null) && (historyArray.length() > 0)) {
            val existingHistoryKeys = HashSet<Pair<Long, Long>>()
            runCatching {
                db.rawQuery("SELECT ${MusicDbHelper.COL_HISTORY_SONG_ID}, ${MusicDbHelper.COL_HISTORY_PLAYED_AT} FROM ${MusicDbHelper.TABLE_PLAYBACK_HISTORY}", null).use { c ->
                    while (c.moveToNext()) existingHistoryKeys.add(c.getLong(0) to c.getLong(1))
                }
            }
            for (i in 0 until historyArray.length()) {
                val hObj = historyArray.optJSONObject(i) ?: continue
                val resolvedId = resolveSongId(hObj) ?: continue
                val playedAt = hObj.optLong("playedAt", System.currentTimeMillis())
                if (!existingHistoryKeys.add(resolvedId to playedAt)) continue
                val hValues = ContentValues().apply {
                    put(MusicDbHelper.COL_HISTORY_SONG_ID, resolvedId)
                    put(MusicDbHelper.COL_HISTORY_PLAYED_AT, playedAt)
                }
                if (db.insert(MusicDbHelper.TABLE_PLAYBACK_HISTORY, null, hValues) >= 0L) restoredHistoryCount++
            }
        }
    }
    return BackupLibraryImportResult(restoredPlaylistsCount, restoredFavoritesCount, restoredHistoryCount, seededWebDavTracksCount)
}

private fun playlistSongValues(playlistId: Long, songId: Long, addedAt: Long): ContentValues = ContentValues(3).apply {
    put(MusicDbHelper.COL_PS_PLAYLIST_ID, playlistId)
    put(MusicDbHelper.COL_PS_SONG_ID, songId)
    put(MusicDbHelper.COL_PS_ADDED_AT, addedAt)
}
