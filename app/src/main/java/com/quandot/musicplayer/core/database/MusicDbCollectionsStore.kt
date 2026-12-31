/** MusicDbCollectionsStore — Playlist, favorite, and user library backup SQLite operations. */
package com.quandot.musicplayer.core.database

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import androidx.core.net.toUri
import java.io.File
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.database.scanner.SongUpsertEntry
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.PlaylistSourceType
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.computeStableWebDavSongId
import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

// ═══ M3U Sync Contracts ═══
internal data class M3uPlaylistSyncRecord(
    val id: Long,
    val name: String,
    val sourceKey: String,
    val sourceModifiedSec: Long,
    val sourceSize: Long,
    val sourceHash: String,
    val userModified: Boolean,
    val userDeleted: Boolean,
    val songCount: Int,
)

internal sealed interface M3uSyncDbOp {
    data class Create(
        val name: String,
        val sourceKey: String,
        val sourceModifiedSec: Long,
        val sourceSize: Long,
        val sourceHash: String,
        val songIds: List<Long>,
    ) : M3uSyncDbOp

    data class Update(
        val playlistId: Long,
        val name: String,
        val sourceModifiedSec: Long,
        val sourceSize: Long,
        val sourceHash: String,
        val songIds: List<Long>,
    ) : M3uSyncDbOp

    data class Delete(val playlistId: Long) : M3uSyncDbOp
}

// ═══ Playlists & Favorites CRUD ═══
internal fun MusicDbHelper.dbGetAllPlaylists(): List<Playlist> {
    val list = mutableListOf<Playlist>()
    val db = readableDatabase
    val query = """
        SELECT p.${MusicDbHelper.COL_PLAYLIST_ID}, p.${MusicDbHelper.COL_PLAYLIST_NAME}, p.${MusicDbHelper.COL_PLAYLIST_IS_SYSTEM}, p.${MusicDbHelper.COL_PLAYLIST_CREATED_AT},
               p.${MusicDbHelper.COL_PLAYLIST_SOURCE_TYPE}, p.${MusicDbHelper.COL_PLAYLIST_SOURCE_KEY},
               COUNT(s.${MusicDbHelper.COL_ID}) AS song_count
        FROM ${MusicDbHelper.TABLE_PLAYLISTS} p
        LEFT JOIN ${MusicDbHelper.TABLE_PLAYLIST_SONGS} ps ON p.${MusicDbHelper.COL_PLAYLIST_ID} = ps.${MusicDbHelper.COL_PS_PLAYLIST_ID}
        LEFT JOIN ${MusicDbHelper.TABLE_SONGS} s ON ps.${MusicDbHelper.COL_PS_SONG_ID} = s.${MusicDbHelper.COL_ID}
        WHERE p.${MusicDbHelper.COL_PLAYLIST_USER_DELETED} = 0
        GROUP BY p.${MusicDbHelper.COL_PLAYLIST_ID}
        ORDER BY p.${MusicDbHelper.COL_PLAYLIST_IS_SYSTEM} DESC, p.${MusicDbHelper.COL_PLAYLIST_CREATED_AT} ASC
    """.trimIndent()
    try {
        db.rawQuery(query, null).use { c ->
            val idCol = c.getColumnIndexOrThrow(MusicDbHelper.COL_PLAYLIST_ID)
            val nameCol = c.getColumnIndexOrThrow(MusicDbHelper.COL_PLAYLIST_NAME)
            val isSysCol = c.getColumnIndexOrThrow(MusicDbHelper.COL_PLAYLIST_IS_SYSTEM)
            val createdCol = c.getColumnIndexOrThrow(MusicDbHelper.COL_PLAYLIST_CREATED_AT)
            val sourceTypeCol = c.getColumnIndex(MusicDbHelper.COL_PLAYLIST_SOURCE_TYPE)
            val sourceKeyCol = c.getColumnIndex(MusicDbHelper.COL_PLAYLIST_SOURCE_KEY)
            val countCol = c.getColumnIndexOrThrow("song_count")
            while (c.moveToNext()) {
                val isSystem = c.getInt(isSysCol) == 1
                val rawSourceType = if (sourceTypeCol >= 0) c.getString(sourceTypeCol) else null
                val sourceKey = if (sourceKeyCol >= 0) c.getString(sourceKeyCol).orEmpty() else ""
                list.add(
                    Playlist(
                        id = c.getLong(idCol),
                        name = c.getString(nameCol),
                        songCount = c.getInt(countCol),
                        isSystem = isSystem,
                        createdAt = c.getLong(createdCol),
                        sourceType = PlaylistSourceType.fromDbValue(rawSourceType, isSystem),
                        sourceKey = sourceKey,
                    ),
                )
            }
        }
        val historyPlaylist = Playlist(
            id = MusicDbHelper.HISTORY_PLAYLIST_ID,
            name = MusicDbHelper.HISTORY_PLAYLIST_NAME,
            songCount = getHistorySongCount(db),
            isSystem = true,
            createdAt = 0L,
            sourceType = PlaylistSourceType.SYSTEM,
        )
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
            put(MusicDbHelper.COL_PLAYLIST_SOURCE_TYPE, MusicDbHelper.PLAYLIST_SOURCE_CUSTOM)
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
            val idStr = playlistId.toString()
            var isM3uWithKey = false
            db.rawQuery(
                "SELECT ${MusicDbHelper.COL_PLAYLIST_SOURCE_TYPE}, ${MusicDbHelper.COL_PLAYLIST_SOURCE_KEY} FROM ${MusicDbHelper.TABLE_PLAYLISTS} WHERE ${MusicDbHelper.COL_PLAYLIST_ID} = ? LIMIT 1",
                arrayOf(idStr),
            ).use { c ->
                if (c.moveToFirst()) {
                    val srcType = c.getString(0).orEmpty()
                    val srcKey = c.getString(1).orEmpty()
                    isM3uWithKey = (srcType == MusicDbHelper.PLAYLIST_SOURCE_M3U) && srcKey.isNotBlank()
                }
            }
            db.delete(MusicDbHelper.TABLE_PLAYLIST_SONGS, "${MusicDbHelper.COL_PS_PLAYLIST_ID} = ?", arrayOf(idStr))
            if (isM3uWithKey) {
                val values = ContentValues(1).apply { put(MusicDbHelper.COL_PLAYLIST_USER_DELETED, 1) }
                db.update(MusicDbHelper.TABLE_PLAYLISTS, values, "${MusicDbHelper.COL_PLAYLIST_ID} = ?", arrayOf(idStr))
            } else {
                db.delete(MusicDbHelper.TABLE_PLAYLISTS, "${MusicDbHelper.COL_PLAYLIST_ID} = ?", arrayOf(idStr))
            }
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
        val values = ContentValues(2).apply {
            put(MusicDbHelper.COL_PLAYLIST_NAME, newName.trim())
            put(MusicDbHelper.COL_PLAYLIST_USER_MODIFIED, 1)
        }
        writableDatabase.update(MusicDbHelper.TABLE_PLAYLISTS, values, "${MusicDbHelper.COL_PLAYLIST_ID} = ?", arrayOf(playlistId.toString())) > 0
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=renamePlaylist id=$playlistId", e)
        false
    }
}

internal fun MusicDbHelper.dbGetPlaylistSongIds(playlistId: Long): List<Long> {
    val list = mutableListOf<Long>()
    val (query, args) = when (playlistId) {
        MusicDbHelper.HISTORY_PLAYLIST_ID -> {
            "SELECT h.${MusicDbHelper.COL_HISTORY_SONG_ID} FROM ${MusicDbHelper.TABLE_PLAYBACK_HISTORY} h INNER JOIN ${MusicDbHelper.TABLE_SONGS} s ON h.${MusicDbHelper.COL_HISTORY_SONG_ID} = s.${MusicDbHelper.COL_ID} GROUP BY h.${MusicDbHelper.COL_HISTORY_SONG_ID} ORDER BY MAX(h.${MusicDbHelper.COL_HISTORY_PLAYED_AT}) DESC" to null
        }
        MusicDbHelper.FAVORITES_PLAYLIST_ID -> {
            "SELECT ${MusicDbHelper.COL_PS_SONG_ID} FROM ${MusicDbHelper.TABLE_PLAYLIST_SONGS} WHERE ${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? ORDER BY ${MusicDbHelper.COL_PS_ADDED_AT} DESC" to arrayOf(playlistId.toString())
        }
        else -> {
            "SELECT ${MusicDbHelper.COL_PS_SONG_ID} FROM ${MusicDbHelper.TABLE_PLAYLIST_SONGS} WHERE ${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? ORDER BY ${MusicDbHelper.COL_PS_POSITION} ASC, ${MusicDbHelper.COL_PS_ADDED_AT} DESC" to arrayOf(playlistId.toString())
        }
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
    val db = writableDatabase
    return try {
        db.transaction(exclusive = false) {
            val nextPos = if (playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) 0 else queryNextPlaylistPosition(db, playlistId)
            val rowId = db.insertWithOnConflict(
                MusicDbHelper.TABLE_PLAYLIST_SONGS,
                null,
                playlistSongValues(playlistId, songId, System.currentTimeMillis(), nextPos),
                SQLiteDatabase.CONFLICT_IGNORE,
            )
            if ((rowId >= 0L) && (playlistId != MusicDbHelper.FAVORITES_PLAYLIST_ID)) {
                markPlaylistUserModified(db, playlistId)
            }
            rowId >= 0L
        }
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
            val startPos = if (playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) 0 else queryNextPlaylistPosition(db, playlistId)
            val total = songIds.size
            var insertedAny = false
            for (i in songIds.indices) {
                val rowId = db.insertWithOnConflict(
                    MusicDbHelper.TABLE_PLAYLIST_SONGS,
                    null,
                    playlistSongValues(playlistId, songIds[i], baseTime + (total - i), startPos + i),
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
                if (rowId >= 0L) insertedAny = true
            }
            if (insertedAny && (playlistId != MusicDbHelper.FAVORITES_PLAYLIST_ID)) {
                markPlaylistUserModified(db, playlistId)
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
    val db = writableDatabase
    return try {
        db.transaction(exclusive = false) {
            val deleted = db.delete(
                MusicDbHelper.TABLE_PLAYLIST_SONGS,
                "${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? AND ${MusicDbHelper.COL_PS_SONG_ID} = ?",
                arrayOf(playlistId.toString(), songId.toString()),
            ) > 0
            if (deleted && (playlistId != MusicDbHelper.FAVORITES_PLAYLIST_ID)) {
                markPlaylistUserModified(db, playlistId)
            }
            deleted
        }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=removeSongFromPlaylist pid=$playlistId sid=$songId", e)
        false
    }
}

internal fun MusicDbHelper.dbReplacePlaylistSongs(playlistId: Long, songIds: List<Long>): Boolean {
    if ((playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) || (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID)) return false
    val db = writableDatabase
    return try {
        db.transaction(exclusive = false) {
            val idStr = playlistId.toString()
            val exists = db.rawQuery(
                "SELECT 1 FROM ${MusicDbHelper.TABLE_PLAYLISTS} WHERE ${MusicDbHelper.COL_PLAYLIST_ID} = ? AND ${MusicDbHelper.COL_PLAYLIST_IS_SYSTEM} = 0 AND ${MusicDbHelper.COL_PLAYLIST_USER_DELETED} = 0 LIMIT 1",
                arrayOf(idStr),
            ).use { it.moveToFirst() }
            if (!exists) return@transaction false

            db.delete(MusicDbHelper.TABLE_PLAYLIST_SONGS, "${MusicDbHelper.COL_PS_PLAYLIST_ID} = ?", arrayOf(idStr))
            val distinctIds = songIds.distinct()
            val baseTime = System.currentTimeMillis()
            val total = distinctIds.size
            for (i in distinctIds.indices) {
                db.insertWithOnConflict(
                    MusicDbHelper.TABLE_PLAYLIST_SONGS,
                    null,
                    playlistSongValues(playlistId, distinctIds[i], baseTime + (total - i), i),
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            markPlaylistUserModified(db, playlistId)
            true
        }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=replacePlaylistSongs pid=$playlistId count=${songIds.size}", e)
        false
    }
}

internal fun MusicDbHelper.dbGetM3uPlaylistSyncRecords(): List<M3uPlaylistSyncRecord> {
    val records = ArrayList<M3uPlaylistSyncRecord>()
    val query = """
        SELECT p.${MusicDbHelper.COL_PLAYLIST_ID}, p.${MusicDbHelper.COL_PLAYLIST_NAME},
               p.${MusicDbHelper.COL_PLAYLIST_SOURCE_KEY}, p.${MusicDbHelper.COL_PLAYLIST_SOURCE_MODIFIED_SEC},
               p.${MusicDbHelper.COL_PLAYLIST_SOURCE_SIZE}, p.${MusicDbHelper.COL_PLAYLIST_SOURCE_HASH},
               p.${MusicDbHelper.COL_PLAYLIST_USER_MODIFIED}, p.${MusicDbHelper.COL_PLAYLIST_USER_DELETED},
               COUNT(ps.${MusicDbHelper.COL_PS_SONG_ID}) AS song_count
        FROM ${MusicDbHelper.TABLE_PLAYLISTS} p
        LEFT JOIN ${MusicDbHelper.TABLE_PLAYLIST_SONGS} ps ON p.${MusicDbHelper.COL_PLAYLIST_ID} = ps.${MusicDbHelper.COL_PS_PLAYLIST_ID}
        WHERE p.${MusicDbHelper.COL_PLAYLIST_SOURCE_TYPE} = '${MusicDbHelper.PLAYLIST_SOURCE_M3U}'
          AND p.${MusicDbHelper.COL_PLAYLIST_SOURCE_KEY} != ''
        GROUP BY p.${MusicDbHelper.COL_PLAYLIST_ID}
    """.trimIndent()
    try {
        readableDatabase.rawQuery(query, null).use { c ->
            while (c.moveToNext()) {
                records.add(
                    M3uPlaylistSyncRecord(
                        id = c.getLong(0),
                        name = c.getString(1).orEmpty(),
                        sourceKey = c.getString(2).orEmpty(),
                        sourceModifiedSec = c.getLong(3),
                        sourceSize = c.getLong(4),
                        sourceHash = c.getString(5).orEmpty(),
                        userModified = c.getInt(6) == 1,
                        userDeleted = c.getInt(7) == 1,
                        songCount = c.getInt(8),
                    ),
                )
            }
        }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=getM3uPlaylistSyncRecords", e)
    }
    return records
}

internal fun MusicDbHelper.dbApplyM3uPlaylistSync(
    operations: List<M3uSyncDbOp>,
    missingRecords: List<M3uPlaylistSyncRecord>,
    canPruneMissing: Boolean,
): Boolean {
    if (operations.isEmpty() && (!canPruneMissing || missingRecords.isEmpty())) return false
    val db = writableDatabase
    var changed = false
    try {
        db.transaction(exclusive = false) {
            for (op in operations) {
                when (op) {
                    is M3uSyncDbOp.Create -> {
                        val distinctIds = op.songIds.distinct()
                        if (distinctIds.isEmpty()) continue
                        val plValues = ContentValues(9).apply {
                            put(MusicDbHelper.COL_PLAYLIST_NAME, op.name.trim())
                            put(MusicDbHelper.COL_PLAYLIST_IS_SYSTEM, 0)
                            put(MusicDbHelper.COL_PLAYLIST_CREATED_AT, System.currentTimeMillis())
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_TYPE, MusicDbHelper.PLAYLIST_SOURCE_M3U)
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_KEY, op.sourceKey)
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_MODIFIED_SEC, op.sourceModifiedSec)
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_SIZE, op.sourceSize)
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_HASH, op.sourceHash)
                            put(MusicDbHelper.COL_PLAYLIST_USER_MODIFIED, 0)
                            put(MusicDbHelper.COL_PLAYLIST_USER_DELETED, 0)
                        }
                        val newId = db.insert(MusicDbHelper.TABLE_PLAYLISTS, null, plValues)
                        if (newId > 0L) {
                            insertPlaylistSongsInOrderLocked(db, newId, distinctIds)
                            changed = true
                        }
                    }
                    is M3uSyncDbOp.Update -> {
                        val distinctIds = op.songIds.distinct()
                        val idStr = op.playlistId.toString()
                        val plValues = ContentValues(6).apply {
                            put(MusicDbHelper.COL_PLAYLIST_NAME, op.name.trim())
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_MODIFIED_SEC, op.sourceModifiedSec)
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_SIZE, op.sourceSize)
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_HASH, op.sourceHash)
                            put(MusicDbHelper.COL_PLAYLIST_USER_MODIFIED, 0)
                            put(MusicDbHelper.COL_PLAYLIST_USER_DELETED, 0)
                        }
                        db.update(MusicDbHelper.TABLE_PLAYLISTS, plValues, "${MusicDbHelper.COL_PLAYLIST_ID} = ?", arrayOf(idStr))
                        db.delete(MusicDbHelper.TABLE_PLAYLIST_SONGS, "${MusicDbHelper.COL_PS_PLAYLIST_ID} = ?", arrayOf(idStr))
                        insertPlaylistSongsInOrderLocked(db, op.playlistId, distinctIds)
                        changed = true
                    }
                    is M3uSyncDbOp.Delete -> {
                        val idStr = op.playlistId.toString()
                        db.delete(MusicDbHelper.TABLE_PLAYLIST_SONGS, "${MusicDbHelper.COL_PS_PLAYLIST_ID} = ?", arrayOf(idStr))
                        if (db.delete(MusicDbHelper.TABLE_PLAYLISTS, "${MusicDbHelper.COL_PLAYLIST_ID} = ?", arrayOf(idStr)) > 0) {
                            changed = true
                        }
                    }
                }
            }
            if (canPruneMissing) {
                for (rec in missingRecords) {
                    val idStr = rec.id.toString()
                    if (rec.userDeleted || !rec.userModified) {
                        db.delete(MusicDbHelper.TABLE_PLAYLIST_SONGS, "${MusicDbHelper.COL_PS_PLAYLIST_ID} = ?", arrayOf(idStr))
                        val deletedRows = db.delete(MusicDbHelper.TABLE_PLAYLISTS, "${MusicDbHelper.COL_PLAYLIST_ID} = ?", arrayOf(idStr))
                        if (deletedRows > 0 && !rec.userDeleted) changed = true
                    } else {
                        val convertValues = ContentValues(5).apply {
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_TYPE, MusicDbHelper.PLAYLIST_SOURCE_CUSTOM)
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_KEY, "")
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_MODIFIED_SEC, 0L)
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_SIZE, 0L)
                            put(MusicDbHelper.COL_PLAYLIST_SOURCE_HASH, "")
                        }
                        db.update(MusicDbHelper.TABLE_PLAYLISTS, convertValues, "${MusicDbHelper.COL_PLAYLIST_ID} = ?", arrayOf(idStr))
                    }
                }
            }
        }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=applyM3uPlaylistSync", e)
        return false
    }
    return changed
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
internal data class BackupResolvedPlaybackQueue(
    val currentQueue: List<Song>,
    val originalQueue: List<Song>,
    val startIndex: Int,
)

internal fun resolveRestoredQueueStartIndex(
    currentQueueIds: List<Long>,
    targetSongId: Long?,
    savedIndex: Int,
): Int {
    if (currentQueueIds.isEmpty()) return 0
    val clampedSaved = savedIndex.coerceIn(0, currentQueueIds.lastIndex)
    if (targetSongId != null) {
        var bestIdx = -1
        var bestDist = Int.MAX_VALUE
        for (i in currentQueueIds.indices) {
            if (currentQueueIds[i] == targetSongId) {
                val dist = abs(i - clampedSaved)
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = i
                }
            }
        }
        if (bestIdx >= 0) return bestIdx
    }
    return clampedSaved
}

private class BackupSongMatcher(
    db: SQLiteDatabase,
    private val webDavAccountIdRemap: Map<String, String>,
) {
    private val idSet = HashSet<Long>()
    private val pathMap = HashMap<String, Long>()
    private val fileNameTitleMap = HashMap<String, Long>()
    private val titleArtistMap = HashMap<String, Long>()

    init {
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
}

internal fun MusicDbHelper.dbExportUserDataJson(extraReferencedSongs: List<Song> = emptyList()): JSONObject {
    val root = JSONObject()
    val db = readableDatabase
    val songLookup = HashMap<Long, Triple<String, String, String>>()
    runCatching {
        db.rawQuery("SELECT ${MusicDbHelper.COL_ID}, ${MusicDbHelper.COL_PATH}, ${MusicDbHelper.COL_TITLE}, ${MusicDbHelper.COL_ARTIST} FROM ${MusicDbHelper.TABLE_SONGS}", null).use { c ->
            while (c.moveToNext()) songLookup[c.getLong(0)] = Triple(c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getString(3).orEmpty())
        }
    }
    val referencedWebDavIds = LinkedHashSet<Long>()
    val extraSongsById = HashMap<Long, Song>()
    for (song in extraReferencedSongs) {
        if (isWebDavPath(song.path) || isWebDavPath(song.contentUri.toString())) {
            referencedWebDavIds.add(song.id)
            extraSongsById.putIfAbsent(song.id, song)
        }
    }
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
        db.rawQuery("SELECT ${MusicDbHelper.COL_PLAYLIST_ID}, ${MusicDbHelper.COL_PLAYLIST_NAME}, ${MusicDbHelper.COL_PLAYLIST_CREATED_AT} FROM ${MusicDbHelper.TABLE_PLAYLISTS} WHERE ${MusicDbHelper.COL_PLAYLIST_IS_SYSTEM} = 0 AND ${MusicDbHelper.COL_PLAYLIST_USER_DELETED} = 0 ORDER BY ${MusicDbHelper.COL_PLAYLIST_CREATED_AT} ASC", null).use { c ->
            while (c.moveToNext()) {
                val plId = c.getLong(0)
                val songsArr = JSONArray()
                db.rawQuery("SELECT ${MusicDbHelper.COL_PS_SONG_ID}, ${MusicDbHelper.COL_PS_ADDED_AT} FROM ${MusicDbHelper.TABLE_PLAYLIST_SONGS} WHERE ${MusicDbHelper.COL_PS_PLAYLIST_ID} = ? ORDER BY ${MusicDbHelper.COL_PS_POSITION} ASC, ${MusicDbHelper.COL_PS_ADDED_AT} DESC", arrayOf(plId.toString())).use { sc ->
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
            val song = songsById[sid] ?: extraSongsById[sid] ?: continue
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
    val matcher = BackupSongMatcher(db, webDavAccountIdRemap)

    var restoredPlaylistsCount = 0
    var restoredFavoritesCount = 0
    var restoredHistoryCount = 0
    db.transaction(exclusive = false) {
        val favArray = data.optJSONArray("favorites")
        if (favArray != null) {
            for (i in 0 until favArray.length()) {
                val item = favArray.optJSONObject(i) ?: continue
                val resolvedId = matcher.resolveSongId(item) ?: continue
                val values = playlistSongValues(MusicDbHelper.FAVORITES_PLAYLIST_ID, resolvedId, item.optLong("addedAt", System.currentTimeMillis()))
                if (db.insertWithOnConflict(MusicDbHelper.TABLE_PLAYLIST_SONGS, null, values, SQLiteDatabase.CONFLICT_IGNORE) >= 0) restoredFavoritesCount++
            }
        }

        val existingPlaylistsByName = HashMap<String, Long>()
        db.rawQuery("SELECT ${MusicDbHelper.COL_PLAYLIST_ID}, ${MusicDbHelper.COL_PLAYLIST_NAME} FROM ${MusicDbHelper.TABLE_PLAYLISTS} WHERE ${MusicDbHelper.COL_PLAYLIST_IS_SYSTEM} = 0 AND ${MusicDbHelper.COL_PLAYLIST_USER_DELETED} = 0", null).use { c ->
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
                        put(MusicDbHelper.COL_PLAYLIST_SOURCE_TYPE, MusicDbHelper.PLAYLIST_SOURCE_CUSTOM)
                    }
                    db.insert(MusicDbHelper.TABLE_PLAYLISTS, null, plValues).also { inserted ->
                        if (inserted > 0L) existingPlaylistsByName[name.lowercase()] = inserted
                    }
                }
                if (targetPlId <= 0L) continue
                restoredPlaylistsCount++
                val songsArr = plObj.optJSONArray("songs") ?: continue
                var nextPos = queryNextPlaylistPosition(db, targetPlId)
                for (j in 0 until songsArr.length()) {
                    val sObj = songsArr.optJSONObject(j) ?: continue
                    val resolvedId = matcher.resolveSongId(sObj) ?: continue
                    val insertedRow = db.insertWithOnConflict(
                        MusicDbHelper.TABLE_PLAYLIST_SONGS,
                        null,
                        playlistSongValues(targetPlId, resolvedId, sObj.optLong("addedAt", System.currentTimeMillis()), nextPos),
                        SQLiteDatabase.CONFLICT_IGNORE,
                    )
                    if (insertedRow >= 0L) nextPos++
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
                val resolvedId = matcher.resolveSongId(hObj) ?: continue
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

internal fun MusicDbHelper.dbResolveBackupPlaybackQueue(
    queueObj: JSONObject,
    webDavAccountIdRemap: Map<String, String>,
): BackupResolvedPlaybackQueue {
    val songsArr = queueObj.optJSONArray("songs") ?: return BackupResolvedPlaybackQueue(emptyList(), emptyList(), 0)
    if (songsArr.length() == 0) return BackupResolvedPlaybackQueue(emptyList(), emptyList(), 0)

    val matcher = BackupSongMatcher(readableDatabase, webDavAccountIdRemap)
    val currentIds = ArrayList<Long>(songsArr.length())
    for (i in 0 until songsArr.length()) {
        val entry = songsArr.optJSONObject(i) ?: continue
        matcher.resolveSongId(entry)?.let(currentIds::add)
    }
    if (currentIds.isEmpty()) return BackupResolvedPlaybackQueue(emptyList(), emptyList(), 0)

    val origArr = queueObj.optJSONArray("originalSongs")
    val originalIds = if ((origArr != null) && (origArr.length() > 0)) {
        buildList(origArr.length()) {
            for (i in 0 until origArr.length()) {
                val entry = origArr.optJSONObject(i) ?: continue
                matcher.resolveSongId(entry)?.let(::add)
            }
        }
    } else {
        currentIds
    }

    val currentSongId = queueObj.optJSONObject("currentSong")?.let(matcher::resolveSongId)
    val savedIndex = queueObj.optInt("currentIndex", 0)
    val songsById = getSongsByIds(currentIds + originalIds)
    val currentQueue = currentIds.mapNotNull(songsById::get)
    if (currentQueue.isEmpty()) return BackupResolvedPlaybackQueue(emptyList(), emptyList(), 0)
    val originalQueue = originalIds.mapNotNull(songsById::get).ifEmpty { currentQueue }
    val resolvedStartIndex = resolveRestoredQueueStartIndex(
        currentQueueIds = currentQueue.map(Song::id),
        targetSongId = currentSongId,
        savedIndex = savedIndex,
    )
    return BackupResolvedPlaybackQueue(
        currentQueue = currentQueue,
        originalQueue = originalQueue,
        startIndex = resolvedStartIndex,
    )
}

private fun queryNextPlaylistPosition(db: SQLiteDatabase, playlistId: Long): Int =
    db.rawQuery(
        "SELECT COALESCE(MAX(${MusicDbHelper.COL_PS_POSITION}), -1) + 1 FROM ${MusicDbHelper.TABLE_PLAYLIST_SONGS} WHERE ${MusicDbHelper.COL_PS_PLAYLIST_ID} = ?",
        arrayOf(playlistId.toString()),
    ).use { c -> if (c.moveToFirst()) c.getInt(0).coerceAtLeast(0) else 0 }

private fun markPlaylistUserModified(db: SQLiteDatabase, playlistId: Long) {
    val values = ContentValues(1).apply { put(MusicDbHelper.COL_PLAYLIST_USER_MODIFIED, 1) }
    db.update(
        MusicDbHelper.TABLE_PLAYLISTS,
        values,
        "${MusicDbHelper.COL_PLAYLIST_ID} = ? AND ${MusicDbHelper.COL_PLAYLIST_IS_SYSTEM} = 0",
        arrayOf(playlistId.toString()),
    )
}

private fun insertPlaylistSongsInOrderLocked(db: SQLiteDatabase, playlistId: Long, distinctSongIds: List<Long>) {
    val baseTime = System.currentTimeMillis()
    val total = distinctSongIds.size
    for (i in distinctSongIds.indices) {
        db.insertWithOnConflict(
            MusicDbHelper.TABLE_PLAYLIST_SONGS,
            null,
            playlistSongValues(playlistId, distinctSongIds[i], baseTime + (total - i), i),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }
}

private fun playlistSongValues(
    playlistId: Long,
    songId: Long,
    addedAt: Long,
    position: Int = 0,
): ContentValues = ContentValues(4).apply {
    put(MusicDbHelper.COL_PS_PLAYLIST_ID, playlistId)
    put(MusicDbHelper.COL_PS_SONG_ID, songId)
    put(MusicDbHelper.COL_PS_ADDED_AT, addedAt)
    put(MusicDbHelper.COL_PS_POSITION, position)
}
