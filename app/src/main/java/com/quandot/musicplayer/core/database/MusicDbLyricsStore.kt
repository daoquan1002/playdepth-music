/** MusicDbLyricsStore — SQLite incremental index and query helpers for local and WebDAV lyrics sidecars. */
package com.quandot.musicplayer.core.database

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import java.util.Locale

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.database.lyrics.IndexedLyricsRecord

// ═══ SQLite Lyrics Index Operations ═══
internal fun MusicDbHelper.dbGetLocalLyricsRecords(
    uriPrefixFilter: String? = null,
    excludeWebDav: Boolean = false,
): Map<String, IndexedLyricsRecord> {
    val result = HashMap<String, IndexedLyricsRecord>()
    val sql = buildString {
        append(
            "SELECT ${MusicDbHelper.COL_LYR_LOOKUP_KEY}, ${MusicDbHelper.COL_LYR_PARENT_DIR_KEY}, " +
                "${MusicDbHelper.COL_LYR_TREE_ROOT_KEY}, ${MusicDbHelper.COL_LYR_PATH}, ${MusicDbHelper.COL_LYR_CONTENT_URI}, " +
                "${MusicDbHelper.COL_LYR_DISPLAY_NAME}, ${MusicDbHelper.COL_LYR_STEM_LOWER}, ${MusicDbHelper.COL_LYR_EXT_LOWER}, " +
                "${MusicDbHelper.COL_LYR_IN_LYRICS_FOLDER}, ${MusicDbHelper.COL_LYR_FILE_SIZE}, ${MusicDbHelper.COL_LYR_DATE_MODIFIED_SEC}, " +
                "${MusicDbHelper.COL_LYR_PARSED_TITLE_NORM}, ${MusicDbHelper.COL_LYR_PARSED_ARTIST_NORM}, ${MusicDbHelper.COL_LYR_SOURCE_TIER} " +
                "FROM ${MusicDbHelper.TABLE_LOCAL_LYRICS}",
        )
        when {
            !uriPrefixFilter.isNullOrBlank() -> append(" WHERE ${MusicDbHelper.COL_LYR_TREE_ROOT_KEY} = ?")
            excludeWebDav -> append(" WHERE ${MusicDbHelper.COL_LYR_TREE_ROOT_KEY} NOT LIKE 'webdav://%'")
        }
    }
    val args = if (!uriPrefixFilter.isNullOrBlank()) arrayOf(uriPrefixFilter) else null
    runCatching {
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val rec = IndexedLyricsRecord(
                    lookupKey = c.getString(0),
                    parentDirKey = c.getString(1),
                    treeRootKey = c.getString(2),
                    path = c.getString(3),
                    contentUriStr = c.getString(4),
                    displayName = c.getString(5),
                    stemLower = c.getString(6),
                    extLower = c.getString(7),
                    inLyricsFolder = c.getInt(8) == 1,
                    fileSize = c.getLong(9),
                    dateModifiedSec = c.getLong(10),
                    parsedTitleNorm = c.getString(11),
                    parsedArtistNorm = c.getString(12),
                    sourceTier = c.getString(13),
                )
                result[rec.lookupKey] = rec
            }
        }
    }.onFailure { PDLog.w(PDLog.SCANNER, "DB_LYR_READ_ERR", "err=${it.message}") }
    return result
}

internal fun MusicDbHelper.dbApplyLocalLyricsSync(
    upserts: List<IndexedLyricsRecord>,
    deleteLookupKeys: List<String>,
): Boolean {
    if (upserts.isEmpty() && deleteLookupKeys.isEmpty()) return false
    return runCatching {
        writableDatabase.transaction(exclusive = false) {
            for (chunk in deleteLookupKeys.chunked(MusicDbHelper.DB_BATCH_SIZE)) {
                val placeholders = chunk.joinToString(",") { "?" }
                delete(
                    MusicDbHelper.TABLE_LOCAL_LYRICS,
                    "${MusicDbHelper.COL_LYR_LOOKUP_KEY} IN ($placeholders)",
                    chunk.toTypedArray(),
                )
            }
            for (rec in upserts) {
                val values = ContentValues(14).apply {
                    put(MusicDbHelper.COL_LYR_LOOKUP_KEY, rec.lookupKey)
                    put(MusicDbHelper.COL_LYR_PARENT_DIR_KEY, rec.parentDirKey)
                    put(MusicDbHelper.COL_LYR_TREE_ROOT_KEY, rec.treeRootKey)
                    put(MusicDbHelper.COL_LYR_PATH, rec.path)
                    put(MusicDbHelper.COL_LYR_CONTENT_URI, rec.contentUriStr)
                    put(MusicDbHelper.COL_LYR_DISPLAY_NAME, rec.displayName)
                    put(MusicDbHelper.COL_LYR_STEM_LOWER, rec.stemLower)
                    put(MusicDbHelper.COL_LYR_EXT_LOWER, rec.extLower)
                    put(MusicDbHelper.COL_LYR_IN_LYRICS_FOLDER, if (rec.inLyricsFolder) 1 else 0)
                    put(MusicDbHelper.COL_LYR_FILE_SIZE, rec.fileSize)
                    put(MusicDbHelper.COL_LYR_DATE_MODIFIED_SEC, rec.dateModifiedSec)
                    put(MusicDbHelper.COL_LYR_PARSED_TITLE_NORM, rec.parsedTitleNorm)
                    put(MusicDbHelper.COL_LYR_PARSED_ARTIST_NORM, rec.parsedArtistNorm)
                    put(MusicDbHelper.COL_LYR_SOURCE_TIER, rec.sourceTier)
                }
                insertWithOnConflict(MusicDbHelper.TABLE_LOCAL_LYRICS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
        true
    }.onFailure { PDLog.w(PDLog.SCANNER, "DB_LYR_SYNC_ERR", "err=${it.message}") }.getOrDefault(false)
}

internal fun MusicDbHelper.dbQueryCandidateLyricsForTrack(
    parentDirKeys: List<String>,
    stemLower: String,
    normTrackTitle: String,
    webDavTreeRootKey: String? = null,
): List<IndexedLyricsRecord> {
    val result = ArrayList<IndexedLyricsRecord>(8)
    val conditions = ArrayList<String>(4)
    val args = ArrayList<String>(8)

    for (dir in parentDirKeys) {
        val lowerDir = dir.lowercase(Locale.ROOT)
        conditions.add("${MusicDbHelper.COL_LYR_PARENT_DIR_KEY} = ?")
        args.add(lowerDir)
        conditions.add("${MusicDbHelper.COL_LYR_PARENT_DIR_KEY} = ?")
        args.add("$lowerDir/lyrics")
    }
    if (stemLower.isNotBlank()) {
        conditions.add("(${MusicDbHelper.COL_LYR_IN_LYRICS_FOLDER} = 1 AND ${MusicDbHelper.COL_LYR_STEM_LOWER} = ?)")
        args.add(stemLower.lowercase(Locale.ROOT))
    }
    if (normTrackTitle.isNotBlank()) {
        conditions.add("${MusicDbHelper.COL_LYR_PARSED_TITLE_NORM} = ?")
        args.add(normTrackTitle)
    }
    if (!webDavTreeRootKey.isNullOrBlank()) {
        conditions.add("(${MusicDbHelper.COL_LYR_TREE_ROOT_KEY} = ? AND ${MusicDbHelper.COL_LYR_IN_LYRICS_FOLDER} = 1)")
        args.add(webDavTreeRootKey)
    } else {
        conditions.add("${MusicDbHelper.COL_LYR_IN_LYRICS_FOLDER} = 1")
    }

    if (conditions.isEmpty()) return emptyList()

    val scopeGuard = if (!webDavTreeRootKey.isNullOrBlank()) {
        "${MusicDbHelper.COL_LYR_TREE_ROOT_KEY} = ? AND (${conditions.joinToString(" OR ")})"
    } else {
        "${MusicDbHelper.COL_LYR_TREE_ROOT_KEY} NOT LIKE 'webdav://%' AND (${conditions.joinToString(" OR ")})"
    }
    val finalArgs = if (!webDavTreeRootKey.isNullOrBlank()) {
        arrayOf(webDavTreeRootKey) + args.toTypedArray()
    } else {
        args.toTypedArray()
    }

    val sql = "SELECT ${MusicDbHelper.COL_LYR_LOOKUP_KEY}, ${MusicDbHelper.COL_LYR_PARENT_DIR_KEY}, " +
        "${MusicDbHelper.COL_LYR_TREE_ROOT_KEY}, ${MusicDbHelper.COL_LYR_PATH}, ${MusicDbHelper.COL_LYR_CONTENT_URI}, " +
        "${MusicDbHelper.COL_LYR_DISPLAY_NAME}, ${MusicDbHelper.COL_LYR_STEM_LOWER}, ${MusicDbHelper.COL_LYR_EXT_LOWER}, " +
        "${MusicDbHelper.COL_LYR_IN_LYRICS_FOLDER}, ${MusicDbHelper.COL_LYR_FILE_SIZE}, ${MusicDbHelper.COL_LYR_DATE_MODIFIED_SEC}, " +
        "${MusicDbHelper.COL_LYR_PARSED_TITLE_NORM}, ${MusicDbHelper.COL_LYR_PARSED_ARTIST_NORM}, ${MusicDbHelper.COL_LYR_SOURCE_TIER} " +
        "FROM ${MusicDbHelper.TABLE_LOCAL_LYRICS} WHERE $scopeGuard"

    runCatching {
        readableDatabase.rawQuery(sql, finalArgs).use { c ->
            while (c.moveToNext()) {
                result.add(
                    IndexedLyricsRecord(
                        lookupKey = c.getString(0),
                        parentDirKey = c.getString(1),
                        treeRootKey = c.getString(2),
                        path = c.getString(3),
                        contentUriStr = c.getString(4),
                        displayName = c.getString(5),
                        stemLower = c.getString(6),
                        extLower = c.getString(7),
                        inLyricsFolder = c.getInt(8) == 1,
                        fileSize = c.getLong(9),
                        dateModifiedSec = c.getLong(10),
                        parsedTitleNorm = c.getString(11),
                        parsedArtistNorm = c.getString(12),
                        sourceTier = c.getString(13),
                    ),
                )
            }
        }
    }.onFailure { PDLog.w(PDLog.SCANNER, "DB_LYR_QUERY_ERR", "err=${it.message}") }
    return result
}
