/** MusicDbHelper — SQLite persistence for cached library metadata, playback history, queues, and lyrics cache. */
package com.quandot.musicplayer.core.database

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
import android.net.Uri
import androidx.core.database.sqlite.transaction
import androidx.core.net.toUri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.database.lyrics.IndexedLyricsRecord
import com.quandot.musicplayer.core.database.scanner.SongFingerprint
import com.quandot.musicplayer.core.database.scanner.SongUpsertEntry
import com.quandot.musicplayer.core.database.scanner.normalizePathKey
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.NATURAL_TEXT_COMPARATOR
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song

// ═══ Contracts ═══
data class BackupLibraryImportResult(
    val playlistsCount: Int,
    val favoritesCount: Int,
    val historyCount: Int,
    val seededWebDavTracksCount: Int = 0,
)

data class CachedLyricEnhancementRow(
    val lyricSha256: String,
    val targetLang: String,
    val linesJson: String,
    val sourceType: String,
    val updatedAt: Long,
)

private const val SQL_IN_CHUNK_SIZE = 500

internal fun escapeSqlLikePrefix(prefix: String): String =
    prefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

// ═══ SQLite Open Helper ═══
class MusicDbHelper private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {
    private val historyInsertCounter = AtomicInteger(0)

    // ═══ Schema & Constants ═══
    companion object {
        @Volatile
        private var instance: MusicDbHelper? = null

        /** Returns the process-wide singleton [MusicDbHelper]; callers must never close it. */
        fun getInstance(context: Context): MusicDbHelper =
            instance ?: synchronized(this) {
                instance ?: MusicDbHelper(context.applicationContext).also { instance = it }
            }

        const val DATABASE_NAME = "soopidoo_music.db"
        const val DATABASE_VERSION = 14
        internal const val PLAYBACK_HISTORY_MAX_ROWS = 5_000
        internal const val PLAYBACK_HISTORY_PRUNE_INTERVAL = 50
        const val DB_BATCH_SIZE = 150

        const val TABLE_SONGS = "songs"
        const val COL_ID = "id"
        const val COL_TITLE = "title"
        const val COL_ARTIST = "artist"
        const val COL_ALBUM = "album"
        const val COL_DURATION = "duration"
        const val COL_CONTENT_URI = "content_uri"
        const val COL_ALBUM_ART_URI = "album_art_uri"
        const val COL_GRAD_START = "grad_start"
        const val COL_GRAD_END = "grad_end"
        const val COL_PATH = "path"
        const val COL_DATE_ADDED = "date_added"
        const val COL_ALBUM_ID = "album_id"
        const val COL_TRACK_NUMBER = "track_number"
        const val COL_SONG_YEAR = "year"
        const val COL_GENRE = "genre"
        const val COL_SONG_ALBUM_ARTIST = "album_artist"
        const val COL_FILE_SIZE = "file_size"
        const val COL_DATE_MODIFIED = "date_modified"
        const val COL_GENERATION_MODIFIED = "generation_modified"
        const val COL_DISC_NUMBER = "disc_number"
        const val COL_SAMPLE_RATE = "sample_rate"
        const val COL_BIT_DEPTH = "bit_depth"
        const val COL_BITRATE = "bitrate"
        const val COL_CODEC = "codec"

        const val TABLE_ALBUMS = "albums"
        const val COL_ALBUM_TITLE = "album_title"
        const val COL_ALBUM_ARTIST = "album_artist"
        const val COL_SONG_COUNT = "song_count"
        const val COL_COLOR_START = "color_start"
        const val COL_COLOR_END = "color_end"
        const val COL_ALBUM_YEAR = "year"

        const val TABLE_PLAYBACK_HISTORY = "playback_history"
        const val COL_HISTORY_ID = "id"
        const val COL_HISTORY_SONG_ID = "song_id"
        const val COL_HISTORY_PLAYED_AT = "played_at"

        const val TABLE_PLAYLISTS = "playlists"
        const val COL_PLAYLIST_ID = "id"
        const val COL_PLAYLIST_NAME = "name"
        const val COL_PLAYLIST_IS_SYSTEM = "is_system"
        const val COL_PLAYLIST_CREATED_AT = "created_at"
        const val COL_PLAYLIST_SOURCE_TYPE = "source_type"
        const val COL_PLAYLIST_SOURCE_KEY = "source_key"
        const val COL_PLAYLIST_SOURCE_MODIFIED_SEC = "source_modified_sec"
        const val COL_PLAYLIST_SOURCE_SIZE = "source_size"
        const val COL_PLAYLIST_SOURCE_HASH = "source_hash"
        const val COL_PLAYLIST_USER_MODIFIED = "user_modified"
        const val COL_PLAYLIST_USER_DELETED = "user_deleted"

        const val PLAYLIST_SOURCE_SYSTEM = "system"
        const val PLAYLIST_SOURCE_CUSTOM = "custom"
        const val PLAYLIST_SOURCE_M3U = "m3u"

        const val TABLE_PLAYLIST_SONGS = "playlist_songs"
        const val COL_PS_PLAYLIST_ID = "playlist_id"
        const val COL_PS_SONG_ID = "song_id"
        const val COL_PS_ADDED_AT = "added_at"
        const val COL_PS_POSITION = "position"

        const val FAVORITES_PLAYLIST_ID = 1L
        const val FAVORITES_PLAYLIST_NAME = "Bài hát yêu thích"
        const val HISTORY_PLAYLIST_ID = -1L
        const val HISTORY_PLAYLIST_NAME = "Lịch sử nghe"

        const val TABLE_PLAYBACK_QUEUE = "playback_queue"
        const val COL_PQ_TYPE = "queue_type"
        const val COL_PQ_POS = "position"
        const val COL_PQ_SONG_ID = "song_id"
        const val QUEUE_TYPE_CURRENT = 0
        const val QUEUE_TYPE_ORIGINAL = 1
        internal const val TABLE_PLAYBACK_QUEUE_BLOB = "playback_queue_blob"
        internal const val COL_PQ_BLOB = "ids_blob"

        const val TABLE_LYRIC_ENHANCEMENTS = "lyric_enhancements"
        const val COL_LE_SHA256 = "lyric_sha256"
        const val COL_LE_TARGET_LANG = "target_lang"
        const val COL_LE_LINES_JSON = "lines_json"
        const val COL_LE_SOURCE_TYPE = "source_type"
        const val COL_LE_UPDATED_AT = "updated_at"

        const val TABLE_LOCAL_LYRICS = "local_lyrics_files"
        const val COL_LYR_LOOKUP_KEY = "lookup_key"
        const val COL_LYR_PARENT_DIR_KEY = "parent_dir_key"
        const val COL_LYR_TREE_ROOT_KEY = "tree_root_key"
        const val COL_LYR_PATH = "path"
        const val COL_LYR_CONTENT_URI = "content_uri"
        const val COL_LYR_DISPLAY_NAME = "display_name"
        const val COL_LYR_STEM_LOWER = "stem_lower"
        const val COL_LYR_EXT_LOWER = "ext_lower"
        const val COL_LYR_IN_LYRICS_FOLDER = "in_lyrics_folder"
        const val COL_LYR_FILE_SIZE = "file_size"
        const val COL_LYR_DATE_MODIFIED_SEC = "date_modified_sec"
        const val COL_LYR_PARSED_TITLE_NORM = "parsed_title_norm"
        const val COL_LYR_PARSED_ARTIST_NORM = "parsed_artist_norm"
        const val COL_LYR_SOURCE_TIER = "source_tier"

        private val CREATE_HISTORY_SQL = """
            CREATE TABLE IF NOT EXISTS $TABLE_PLAYBACK_HISTORY (
                $COL_HISTORY_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_HISTORY_SONG_ID INTEGER NOT NULL,
                $COL_HISTORY_PLAYED_AT INTEGER NOT NULL
            )
        """.trimIndent()

        private val CREATE_PLAYLISTS_SQL = """
            CREATE TABLE IF NOT EXISTS $TABLE_PLAYLISTS (
                $COL_PLAYLIST_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_PLAYLIST_NAME TEXT NOT NULL,
                $COL_PLAYLIST_IS_SYSTEM INTEGER NOT NULL DEFAULT 0,
                $COL_PLAYLIST_CREATED_AT INTEGER NOT NULL,
                $COL_PLAYLIST_SOURCE_TYPE TEXT NOT NULL DEFAULT '$PLAYLIST_SOURCE_CUSTOM',
                $COL_PLAYLIST_SOURCE_KEY TEXT NOT NULL DEFAULT '',
                $COL_PLAYLIST_SOURCE_MODIFIED_SEC INTEGER NOT NULL DEFAULT 0,
                $COL_PLAYLIST_SOURCE_SIZE INTEGER NOT NULL DEFAULT 0,
                $COL_PLAYLIST_SOURCE_HASH TEXT NOT NULL DEFAULT '',
                $COL_PLAYLIST_USER_MODIFIED INTEGER NOT NULL DEFAULT 0,
                $COL_PLAYLIST_USER_DELETED INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent()

        private val CREATE_PLAYLIST_SONGS_SQL = """
            CREATE TABLE IF NOT EXISTS $TABLE_PLAYLIST_SONGS (
                $COL_PS_PLAYLIST_ID INTEGER NOT NULL,
                $COL_PS_SONG_ID INTEGER NOT NULL,
                $COL_PS_ADDED_AT INTEGER NOT NULL,
                $COL_PS_POSITION INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY ($COL_PS_PLAYLIST_ID, $COL_PS_SONG_ID)
            )
        """.trimIndent()

        private val CREATE_QUEUE_SQL = """
            CREATE TABLE IF NOT EXISTS $TABLE_PLAYBACK_QUEUE (
                $COL_PQ_TYPE INTEGER NOT NULL,
                $COL_PQ_POS INTEGER NOT NULL,
                $COL_PQ_SONG_ID INTEGER NOT NULL,
                PRIMARY KEY ($COL_PQ_TYPE, $COL_PQ_POS)
            )
        """.trimIndent()
    }

    // ═══ SQLiteOpenHelper Lifecycle ═══
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        listOf("synchronous = NORMAL", "temp_store = MEMORY", "cache_size = -4000", "busy_timeout = 5000").forEach { pragma ->
            runCatching { db.rawQuery("PRAGMA $pragma", null).use { it.moveToFirst() } }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SONGS (
                $COL_ID INTEGER PRIMARY KEY, $COL_TITLE TEXT NOT NULL, $COL_ARTIST TEXT NOT NULL,
                $COL_ALBUM TEXT NOT NULL, $COL_DURATION INTEGER NOT NULL, $COL_CONTENT_URI TEXT NOT NULL,
                $COL_ALBUM_ART_URI TEXT, $COL_GRAD_START INTEGER NOT NULL, $COL_GRAD_END INTEGER NOT NULL,
                $COL_PATH TEXT NOT NULL, $COL_DATE_ADDED INTEGER NOT NULL, $COL_ALBUM_ID INTEGER NOT NULL,
                $COL_TRACK_NUMBER INTEGER NOT NULL DEFAULT 0, $COL_SONG_YEAR INTEGER NOT NULL DEFAULT 0,
                $COL_GENRE TEXT NOT NULL DEFAULT '', $COL_SONG_ALBUM_ARTIST TEXT NOT NULL DEFAULT '',
                $COL_FILE_SIZE INTEGER NOT NULL DEFAULT 0, $COL_DATE_MODIFIED INTEGER NOT NULL DEFAULT 0,
                $COL_GENERATION_MODIFIED INTEGER NOT NULL DEFAULT 0, $COL_DISC_NUMBER INTEGER NOT NULL DEFAULT 0,
                $COL_SAMPLE_RATE INTEGER NOT NULL DEFAULT 0, $COL_BIT_DEPTH INTEGER NOT NULL DEFAULT 0,
                $COL_BITRATE INTEGER NOT NULL DEFAULT 0, $COL_CODEC TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        listOf(
            "CREATE INDEX IF NOT EXISTS idx_songs_title ON $TABLE_SONGS ($COL_TITLE)",
            "CREATE INDEX IF NOT EXISTS idx_songs_artist ON $TABLE_SONGS ($COL_ARTIST)",
            "CREATE INDEX IF NOT EXISTS idx_songs_album_id ON $TABLE_SONGS ($COL_ALBUM_ID)",
            "CREATE INDEX IF NOT EXISTS idx_songs_date_added ON $TABLE_SONGS ($COL_DATE_ADDED DESC)",
            "CREATE INDEX IF NOT EXISTS idx_songs_path ON $TABLE_SONGS ($COL_PATH)",
        ).forEach(db::execSQL)

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_ALBUMS (
                $COL_ID INTEGER PRIMARY KEY, $COL_ALBUM_TITLE TEXT NOT NULL, $COL_ALBUM_ARTIST TEXT NOT NULL,
                $COL_SONG_COUNT INTEGER NOT NULL, $COL_ALBUM_ART_URI TEXT, $COL_COLOR_START INTEGER NOT NULL,
                $COL_COLOR_END INTEGER NOT NULL, $COL_ALBUM_YEAR INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_albums_title ON $TABLE_ALBUMS ($COL_ALBUM_TITLE)")
        db.execSQL(CREATE_HISTORY_SQL)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_sid_time ON $TABLE_PLAYBACK_HISTORY ($COL_HISTORY_SONG_ID, $COL_HISTORY_PLAYED_AT DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_played_at ON $TABLE_PLAYBACK_HISTORY ($COL_HISTORY_PLAYED_AT DESC)")
        createPlaylistTables(db)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ps_pid_added ON $TABLE_PLAYLIST_SONGS ($COL_PS_PLAYLIST_ID, $COL_PS_ADDED_AT DESC, $COL_PS_SONG_ID)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ps_pid_pos_added ON $TABLE_PLAYLIST_SONGS ($COL_PS_PLAYLIST_ID, $COL_PS_POSITION ASC, $COL_PS_ADDED_AT DESC, $COL_PS_SONG_ID)")
        db.execSQL(CREATE_QUEUE_SQL)
        createPlaybackQueueBlobTable(db)
        createLyricEnhancementsTable(db)
        createLocalLyricsTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 6) {
            safeAddColumn(db, COL_GENRE, "$COL_GENRE TEXT NOT NULL DEFAULT ''")
            createPlaylistTables(db)
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_ps_pid ON $TABLE_PLAYLIST_SONGS ($COL_PS_PLAYLIST_ID)")
        }
        if (oldVersion < 7) safeAddColumn(db, COL_SONG_ALBUM_ARTIST, "$COL_SONG_ALBUM_ARTIST TEXT NOT NULL DEFAULT ''")
        if (oldVersion < 9) ensureV8Columns(db)
        if (oldVersion == 8) Unit
        if (oldVersion < 9) {
            runCatching { db.execSQL("DROP INDEX IF EXISTS idx_ps_pid") }
            runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS idx_ps_pid_added ON $TABLE_PLAYLIST_SONGS ($COL_PS_PLAYLIST_ID, $COL_PS_ADDED_AT DESC, $COL_PS_SONG_ID)") }
            runCatching { db.execSQL("DROP INDEX IF EXISTS idx_history_song_id") }
            runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_sid_time ON $TABLE_PLAYBACK_HISTORY ($COL_HISTORY_SONG_ID, $COL_HISTORY_PLAYED_AT DESC)") }
        }
        if (oldVersion < 10) db.execSQL(CREATE_QUEUE_SQL)
        if (oldVersion < 11) createLyricEnhancementsTable(db)
        if (oldVersion < 12) createPlaybackQueueBlobTable(db)
        if (oldVersion < 13) upgradePlaylistsToV13(db)
        if (oldVersion < 14) createLocalLyricsTable(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        PDLog.w(PDLog.SCANNER, "DB_DOWNGRADE", "oldVersion=$oldVersion newVersion=$newVersion preserving_tables=true")
    }

    private fun createPlaylistTables(db: SQLiteDatabase) {
        db.execSQL(CREATE_PLAYLISTS_SQL)
        db.execSQL(CREATE_PLAYLIST_SONGS_SQL)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ps_sid ON $TABLE_PLAYLIST_SONGS ($COL_PS_SONG_ID)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_playlists_source_key ON $TABLE_PLAYLISTS ($COL_PLAYLIST_SOURCE_KEY)")
        db.execSQL(
            """
            INSERT OR IGNORE INTO $TABLE_PLAYLISTS ($COL_PLAYLIST_ID, $COL_PLAYLIST_NAME, $COL_PLAYLIST_IS_SYSTEM, $COL_PLAYLIST_CREATED_AT, $COL_PLAYLIST_SOURCE_TYPE)
            VALUES ($FAVORITES_PLAYLIST_ID, '$FAVORITES_PLAYLIST_NAME', 1, ${System.currentTimeMillis()}, '$PLAYLIST_SOURCE_SYSTEM')
            """.trimIndent(),
        )
    }

    private fun upgradePlaylistsToV13(db: SQLiteDatabase) {
        val playlistCols = queryTableColumns(db, TABLE_PLAYLISTS)
        if (playlistCols.isNotEmpty()) {
            listOf(
                COL_PLAYLIST_SOURCE_TYPE to "$COL_PLAYLIST_SOURCE_TYPE TEXT NOT NULL DEFAULT '$PLAYLIST_SOURCE_CUSTOM'",
                COL_PLAYLIST_SOURCE_KEY to "$COL_PLAYLIST_SOURCE_KEY TEXT NOT NULL DEFAULT ''",
                COL_PLAYLIST_SOURCE_MODIFIED_SEC to "$COL_PLAYLIST_SOURCE_MODIFIED_SEC INTEGER NOT NULL DEFAULT 0",
                COL_PLAYLIST_SOURCE_SIZE to "$COL_PLAYLIST_SOURCE_SIZE INTEGER NOT NULL DEFAULT 0",
                COL_PLAYLIST_SOURCE_HASH to "$COL_PLAYLIST_SOURCE_HASH TEXT NOT NULL DEFAULT ''",
                COL_PLAYLIST_USER_MODIFIED to "$COL_PLAYLIST_USER_MODIFIED INTEGER NOT NULL DEFAULT 0",
                COL_PLAYLIST_USER_DELETED to "$COL_PLAYLIST_USER_DELETED INTEGER NOT NULL DEFAULT 0",
            ).forEach { (colName, colDef) ->
                if (colName !in playlistCols) runCatching { db.execSQL("ALTER TABLE $TABLE_PLAYLISTS ADD COLUMN $colDef") }
            }
            runCatching {
                db.execSQL("UPDATE $TABLE_PLAYLISTS SET $COL_PLAYLIST_SOURCE_TYPE = '$PLAYLIST_SOURCE_SYSTEM' WHERE $COL_PLAYLIST_IS_SYSTEM = 1")
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_playlists_source_key ON $TABLE_PLAYLISTS ($COL_PLAYLIST_SOURCE_KEY)")
            }
        }
        val psCols = queryTableColumns(db, TABLE_PLAYLIST_SONGS)
        if (psCols.isNotEmpty() && (COL_PS_POSITION !in psCols)) {
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_PLAYLIST_SONGS ADD COLUMN $COL_PS_POSITION INTEGER NOT NULL DEFAULT 0")
                val orderedRows = ArrayList<Triple<Long, Long, Int>>()
                db.rawQuery(
                    "SELECT $COL_PS_PLAYLIST_ID, $COL_PS_SONG_ID FROM $TABLE_PLAYLIST_SONGS ORDER BY $COL_PS_PLAYLIST_ID ASC, $COL_PS_ADDED_AT DESC",
                    null,
                ).use { c ->
                    var currentPlId = Long.MIN_VALUE
                    var nextPos = 0
                    while (c.moveToNext()) {
                        val plId = c.getLong(0)
                        val songId = c.getLong(1)
                        if (plId != currentPlId) {
                            currentPlId = plId
                            nextPos = 0
                        }
                        orderedRows.add(Triple(plId, songId, nextPos++))
                    }
                }
                if (orderedRows.isNotEmpty()) {
                    db.transaction(exclusive = false) {
                        db.compileStatement(
                            "UPDATE $TABLE_PLAYLIST_SONGS SET $COL_PS_POSITION = ? WHERE $COL_PS_PLAYLIST_ID = ? AND $COL_PS_SONG_ID = ?",
                        ).use { stmt ->
                            for ((plId, songId, pos) in orderedRows) {
                                stmt.clearBindings()
                                stmt.bindLong(1, pos.toLong())
                                stmt.bindLong(2, plId)
                                stmt.bindLong(3, songId)
                                stmt.executeUpdateDelete()
                            }
                        }
                    }
                }
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_ps_pid_pos_added ON $TABLE_PLAYLIST_SONGS ($COL_PS_PLAYLIST_ID, $COL_PS_POSITION ASC, $COL_PS_ADDED_AT DESC, $COL_PS_SONG_ID)")
            }
        }
    }

    private fun createPlaybackQueueBlobTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE_PLAYBACK_QUEUE_BLOB ($COL_PQ_TYPE INTEGER PRIMARY KEY, $COL_PQ_BLOB BLOB NOT NULL)")
    }

    private fun createLyricEnhancementsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LYRIC_ENHANCEMENTS (
                $COL_LE_SHA256 TEXT NOT NULL, $COL_LE_TARGET_LANG TEXT NOT NULL, $COL_LE_LINES_JSON TEXT NOT NULL,
                $COL_LE_SOURCE_TYPE TEXT NOT NULL, $COL_LE_UPDATED_AT INTEGER NOT NULL,
                PRIMARY KEY ($COL_LE_SHA256, $COL_LE_TARGET_LANG)
            )
            """.trimIndent(),
        )
    }

    private fun createLocalLyricsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LOCAL_LYRICS (
                $COL_LYR_LOOKUP_KEY TEXT PRIMARY KEY,
                $COL_LYR_PARENT_DIR_KEY TEXT NOT NULL,
                $COL_LYR_TREE_ROOT_KEY TEXT NOT NULL,
                $COL_LYR_PATH TEXT NOT NULL,
                $COL_LYR_CONTENT_URI TEXT NOT NULL,
                $COL_LYR_DISPLAY_NAME TEXT NOT NULL,
                $COL_LYR_STEM_LOWER TEXT NOT NULL,
                $COL_LYR_EXT_LOWER TEXT NOT NULL,
                $COL_LYR_IN_LYRICS_FOLDER INTEGER NOT NULL DEFAULT 0,
                $COL_LYR_FILE_SIZE INTEGER NOT NULL DEFAULT 0,
                $COL_LYR_DATE_MODIFIED_SEC INTEGER NOT NULL DEFAULT 0,
                $COL_LYR_PARSED_TITLE_NORM TEXT NOT NULL DEFAULT '',
                $COL_LYR_PARSED_ARTIST_NORM TEXT NOT NULL DEFAULT '',
                $COL_LYR_SOURCE_TIER TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_lyrics_parent ON $TABLE_LOCAL_LYRICS ($COL_LYR_PARENT_DIR_KEY)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_lyrics_stem ON $TABLE_LOCAL_LYRICS ($COL_LYR_STEM_LOWER)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_lyrics_folder_title ON $TABLE_LOCAL_LYRICS ($COL_LYR_IN_LYRICS_FOLDER, $COL_LYR_PARSED_TITLE_NORM)")
    }

    private fun safeAddColumn(db: SQLiteDatabase, colName: String, definition: String) {
        try {
            db.execSQL("ALTER TABLE $TABLE_SONGS ADD COLUMN $definition")
        } catch (e: android.database.sqlite.SQLiteException) {
            if (e.message?.contains("duplicate column", ignoreCase = true) != true) {
                PDLog.w(PDLog.SCANNER, "DB_UPGRADE_ALTER_ERR", "col=$colName err=${e.message}")
            }
        }
    }

    private fun ensureV8Columns(db: SQLiteDatabase) {
        val songCols = queryTableColumns(db, TABLE_SONGS)
        if (songCols.isNotEmpty()) {
            listOf(
                COL_TRACK_NUMBER to "$COL_TRACK_NUMBER INTEGER NOT NULL DEFAULT 0",
                COL_SONG_YEAR to "$COL_SONG_YEAR INTEGER NOT NULL DEFAULT 0",
                COL_GENRE to "$COL_GENRE TEXT NOT NULL DEFAULT ''",
                COL_SONG_ALBUM_ARTIST to "$COL_SONG_ALBUM_ARTIST TEXT NOT NULL DEFAULT ''",
                COL_FILE_SIZE to "$COL_FILE_SIZE INTEGER NOT NULL DEFAULT 0",
                COL_DATE_MODIFIED to "$COL_DATE_MODIFIED INTEGER NOT NULL DEFAULT 0",
                COL_GENERATION_MODIFIED to "$COL_GENERATION_MODIFIED INTEGER NOT NULL DEFAULT 0",
                COL_DISC_NUMBER to "$COL_DISC_NUMBER INTEGER NOT NULL DEFAULT 0",
                COL_SAMPLE_RATE to "$COL_SAMPLE_RATE INTEGER NOT NULL DEFAULT 0",
                COL_BIT_DEPTH to "$COL_BIT_DEPTH INTEGER NOT NULL DEFAULT 0",
                COL_BITRATE to "$COL_BITRATE INTEGER NOT NULL DEFAULT 0",
                COL_CODEC to "$COL_CODEC TEXT NOT NULL DEFAULT ''",
            ).forEach { (colName, colDef) ->
                if (colName !in songCols) runCatching { db.execSQL("ALTER TABLE $TABLE_SONGS ADD COLUMN $colDef") }
            }
            runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS idx_songs_path ON $TABLE_SONGS ($COL_PATH)") }
        }
        val albumCols = queryTableColumns(db, TABLE_ALBUMS)
        if (albumCols.isNotEmpty() && (COL_ALBUM_YEAR !in albumCols)) {
            runCatching { db.execSQL("ALTER TABLE $TABLE_ALBUMS ADD COLUMN $COL_ALBUM_YEAR INTEGER NOT NULL DEFAULT 0") }
        }
        runCatching {
            db.execSQL(CREATE_HISTORY_SQL)
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_song_id ON $TABLE_PLAYBACK_HISTORY ($COL_HISTORY_SONG_ID)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_played_at ON $TABLE_PLAYBACK_HISTORY ($COL_HISTORY_PLAYED_AT DESC)")
        }
    }

    private fun queryTableColumns(db: SQLiteDatabase, table: String): Set<String> = buildSet {
        runCatching {
            db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                val nameCol = c.getColumnIndex("name")
                while (c.moveToNext()) if (nameCol >= 0) add(c.getString(nameCol))
            }
        }
    }

    // ═══ Songs & Albums CRUD ═══
    fun getAllSongs(): List<Song> = PerfTrace.section("PD:DB:GetAllSongs") {
        querySongs("SELECT * FROM $TABLE_SONGS", null, "getAllSongs")
            .apply { sortWith(compareBy(NATURAL_TEXT_COMPARATOR) { it.title }) }
    }

    fun getSongById(songId: Long): Song? =
        querySongs("SELECT * FROM $TABLE_SONGS WHERE $COL_ID = ? LIMIT 1", arrayOf(songId.toString()), "getSongById").firstOrNull()

    fun getFirstSong(): Song? =
        querySongs("SELECT * FROM $TABLE_SONGS ORDER BY $COL_TITLE ASC LIMIT 1", null, "getFirstSong").firstOrNull()

    fun getSongsByIds(songIds: Collection<Long>): Map<Long, Song> {
        if (songIds.isEmpty()) return emptyMap()
        val uniqueIds = LinkedHashSet<Long>(songIds.size).apply { addAll(songIds) }
        val results = HashMap<Long, Song>(uniqueIds.size)
        for (chunk in uniqueIds.chunked(SQL_IN_CHUNK_SIZE)) {
            val placeholders = chunk.joinToString(",") { "?" }
            val args = Array(chunk.size) { chunk[it].toString() }
            querySongs("SELECT * FROM $TABLE_SONGS WHERE $COL_ID IN ($placeholders)", args, "getSongsByIds")
                .forEach { results[it.id] = it }
        }
        return results
    }

    fun getAlbumTrackLocations(albumId: Long, limit: Int): List<Pair<String, String>> {
        if (limit <= 0) return emptyList()
        val results = ArrayList<Pair<String, String>>(limit)
        try {
            readableDatabase.rawQuery(
                "SELECT $COL_PATH, $COL_CONTENT_URI FROM $TABLE_SONGS WHERE $COL_ALBUM_ID = ? LIMIT ?",
                arrayOf(albumId.toString(), limit.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(0).orEmpty()
                    val uriStr = c.getString(1).orEmpty()
                    if (path.isNotBlank() || uriStr.isNotBlank()) results.add(path to uriStr)
                }
            }
        } catch (e: Exception) {
            PDLog.e(PDLog.SCANNER, "DB_ERR", "op=getAlbumTrackLocations err=${e.message}", e)
        }
        return results
    }

    fun getAllAlbums(): List<Album> = PerfTrace.section("PD:DB:GetAllAlbums") {
        try {
            readableDatabase.rawQuery("SELECT * FROM $TABLE_ALBUMS", null).use { c ->
                val result = ArrayList<Album>(c.count.coerceAtLeast(0))
                val idCol = c.getColumnIndexOrThrow(COL_ID)
                val titleCol = c.getColumnIndexOrThrow(COL_ALBUM_TITLE)
                val artistCol = c.getColumnIndexOrThrow(COL_ALBUM_ARTIST)
                val songCountCol = c.getColumnIndexOrThrow(COL_SONG_COUNT)
                val albumArtUriCol = c.getColumnIndexOrThrow(COL_ALBUM_ART_URI)
                val colorStartCol = c.getColumnIndexOrThrow(COL_COLOR_START)
                val colorEndCol = c.getColumnIndexOrThrow(COL_COLOR_END)
                val yearCol = c.getColumnIndex(COL_ALBUM_YEAR)
                while (c.moveToNext()) {
                    result.add(
                        Album(
                            id = c.getLong(idCol), title = c.getString(titleCol), artist = c.getString(artistCol),
                            songCount = c.getInt(songCountCol), albumArtUri = c.getString(albumArtUriCol)?.toUri(),
                            colorStart = c.getLong(colorStartCol), colorEnd = c.getLong(colorEndCol),
                            year = if (yearCol >= 0) c.getInt(yearCol) else 0,
                        ),
                    )
                }
                result.apply { sortWith(compareBy(NATURAL_TEXT_COMPARATOR) { it.title }) }
            }
        } catch (e: Exception) {
            PDLog.e(PDLog.SCANNER, "DB_ERR", "op=getAllAlbums err=${e.message}", e)
            emptyList()
        }
    }

    fun hasCachedAlbums(): Boolean = try {
        readableDatabase.rawQuery("SELECT 1 FROM $TABLE_ALBUMS LIMIT 1", null).use { it.moveToFirst() }
    } catch (e: Exception) {
        PDLog.w(PDLog.SCANNER, "DB_ERR", "op=hasCachedAlbums err=${e.message}")
        false
    }

    fun getSongFingerprints(): HashMap<String, SongFingerprint> {
        val map = HashMap<String, SongFingerprint>()
        val query = """
            SELECT $COL_ID, $COL_PATH, $COL_FILE_SIZE, $COL_DATE_MODIFIED, $COL_GENERATION_MODIFIED,
                   $COL_DURATION, $COL_ALBUM_ID, $COL_ALBUM, $COL_ARTIST, $COL_SONG_ALBUM_ARTIST,
                   $COL_CONTENT_URI, $COL_SAMPLE_RATE, $COL_BIT_DEPTH, $COL_BITRATE, $COL_CODEC
            FROM $TABLE_SONGS
        """.trimIndent()
        readableDatabase.rawQuery(query, null).use { c ->
            while (c.moveToNext()) {
                val rawPath = c.getString(1).orEmpty()
                val contentUriStr = c.getString(10).orEmpty()
                val lookupKey = when {
                    rawPath.isNotBlank() -> normalizePathKey(rawPath)
                    contentUriStr.isNotBlank() -> "saf://$contentUriStr"
                    else -> continue
                }
                map[lookupKey] = SongFingerprint(
                    id = c.getLong(0), path = rawPath, fileSize = c.getLong(2), dateModifiedSec = c.getLong(3),
                    generationModified = c.getLong(4), durationMs = c.getLong(5), albumId = c.getLong(6),
                    album = c.getString(7).orEmpty(), artist = c.getString(8).orEmpty(), albumArtist = c.getString(9).orEmpty(),
                    contentUriStr = contentUriStr, sampleRate = c.getInt(11), bitDepth = c.getInt(12),
                    bitrate = c.getInt(13), codec = c.getString(14).orEmpty(),
                )
            }
        }
        return map
    }

    fun upsertSongsBatch(entries: List<SongUpsertEntry>) {
        if (entries.isEmpty()) return
        val db = writableDatabase
        val insertSql = """
            INSERT OR IGNORE INTO $TABLE_SONGS (
                $COL_ID, $COL_TITLE, $COL_ARTIST, $COL_ALBUM, $COL_DURATION, $COL_CONTENT_URI, $COL_ALBUM_ART_URI,
                $COL_GRAD_START, $COL_GRAD_END, $COL_PATH, $COL_DATE_ADDED, $COL_ALBUM_ID, $COL_TRACK_NUMBER,
                $COL_SONG_YEAR, $COL_GENRE, $COL_SONG_ALBUM_ARTIST, $COL_FILE_SIZE, $COL_DATE_MODIFIED,
                $COL_GENERATION_MODIFIED, $COL_DISC_NUMBER, $COL_SAMPLE_RATE, $COL_BIT_DEPTH, $COL_BITRATE, $COL_CODEC
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """.trimIndent()
        val updateSql = """
            UPDATE $TABLE_SONGS SET
                $COL_TITLE = ?, $COL_ARTIST = ?, $COL_ALBUM = ?, $COL_DURATION = ?, $COL_CONTENT_URI = ?,
                $COL_ALBUM_ART_URI = ?, $COL_GRAD_START = ?, $COL_GRAD_END = ?, $COL_PATH = ?, $COL_DATE_ADDED = ?,
                $COL_ALBUM_ID = ?, $COL_TRACK_NUMBER = ?, $COL_SONG_YEAR = ?, $COL_GENRE = ?, $COL_SONG_ALBUM_ARTIST = ?,
                $COL_FILE_SIZE = ?, $COL_DATE_MODIFIED = ?, $COL_GENERATION_MODIFIED = ?, $COL_DISC_NUMBER = ?,
                $COL_SAMPLE_RATE = ?, $COL_BIT_DEPTH = ?, $COL_BITRATE = ?, $COL_CODEC = ?
            WHERE $COL_ID = ?
        """.trimIndent()
        db.transaction(exclusive = false) {
            db.compileStatement(insertSql).use { insertStmt ->
                db.compileStatement(updateSql).use { updateStmt ->
                    for (entry in entries) {
                        val s = entry.song
                        val oldId = entry.remapFromSongId
                        if ((oldId != null) && (oldId != s.id)) {
                            remapSongReferencesLocked(db, oldId, s.id)
                            db.delete(TABLE_SONGS, "$COL_ID = ?", arrayOf(oldId.toString()))
                        }
                        if (entry.isUpdate && ((oldId == null) || (oldId == s.id))) {
                            bindSongStatement(updateStmt, s, idAtEnd = true)
                            if (updateStmt.executeUpdateDelete() == 0) {
                                bindSongStatement(insertStmt, s, idAtEnd = false)
                                insertStmt.executeInsert()
                            }
                        } else {
                            bindSongStatement(insertStmt, s, idAtEnd = false)
                            if (insertStmt.executeInsert() == -1L) {
                                bindSongStatement(updateStmt, s, idAtEnd = true)
                                updateStmt.executeUpdateDelete()
                            }
                        }
                    }
                }
            }
        }
    }

    fun deleteSongsByUriPrefix(uriPrefix: String): Int {
        if (uriPrefix.isBlank()) return 0
        val likeArg = "${escapeSqlLikePrefix(uriPrefix)}%"
        return writableDatabase.delete(
            TABLE_SONGS,
            "$COL_CONTENT_URI LIKE ? ESCAPE '\\' OR $COL_PATH LIKE ? ESCAPE '\\'",
            arrayOf(likeArg, likeArg),
        )
    }

    fun deleteSongsBatch(songIds: List<Long>) {
        if (songIds.isEmpty()) return
        val db = writableDatabase
        db.transaction(exclusive = false) {
            for (chunk in songIds.chunked(DB_BATCH_SIZE)) {
                val placeholders = chunk.joinToString(",") { "?" }
                val args = chunk.map { it.toString() }.toTypedArray()
                db.delete(TABLE_SONGS, "$COL_ID IN ($placeholders)", args)
                db.delete(TABLE_PLAYLIST_SONGS, "$COL_PS_SONG_ID IN ($placeholders)", args)
                db.delete(TABLE_PLAYBACK_HISTORY, "$COL_HISTORY_SONG_ID IN ($placeholders)", args)
            }
        }
    }

    fun syncAlbumsFromSongs(albums: List<Album>) {
        val db = writableDatabase
        val updateSql = """
            UPDATE $TABLE_ALBUMS SET $COL_ALBUM_TITLE = ?, $COL_ALBUM_ARTIST = ?, $COL_SONG_COUNT = ?,
            $COL_ALBUM_ART_URI = ?, $COL_COLOR_START = ?, $COL_COLOR_END = ?, $COL_ALBUM_YEAR = ? WHERE $COL_ID = ?
        """.trimIndent()
        val insertSql = """
            INSERT OR IGNORE INTO $TABLE_ALBUMS (
                $COL_ID, $COL_ALBUM_TITLE, $COL_ALBUM_ARTIST, $COL_SONG_COUNT,
                $COL_ALBUM_ART_URI, $COL_COLOR_START, $COL_COLOR_END, $COL_ALBUM_YEAR
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        """.trimIndent()
        db.transaction(exclusive = false) {
            val activeIds = HashSet<Long>(albums.size.coerceAtLeast(16))
            db.compileStatement(updateSql).use { updateStmt ->
                db.compileStatement(insertSql).use { insertStmt ->
                    for (a in albums) {
                        activeIds.add(a.id)
                        bindAlbumStatement(updateStmt, a, idAtEnd = true)
                        if (updateStmt.executeUpdateDelete() == 0) {
                            bindAlbumStatement(insertStmt, a, idAtEnd = false)
                            insertStmt.executeInsert()
                        }
                    }
                }
            }
            val staleIds = ArrayList<Long>()
            db.rawQuery("SELECT $COL_ID FROM $TABLE_ALBUMS", null).use { c ->
                while (c.moveToNext()) c.getLong(0).let { id -> if (!activeIds.contains(id)) staleIds.add(id) }
            }
            for (chunk in staleIds.chunked(DB_BATCH_SIZE)) {
                val placeholders = chunk.joinToString(",") { "?" }
                db.delete(TABLE_ALBUMS, "$COL_ID IN ($placeholders)", chunk.map { it.toString() }.toTypedArray())
            }
        }
    }

    private fun remapSongReferencesLocked(db: SQLiteDatabase, oldId: Long, newId: Long) {
        db.execSQL(
            "INSERT OR IGNORE INTO $TABLE_PLAYLIST_SONGS ($COL_PS_PLAYLIST_ID, $COL_PS_SONG_ID, $COL_PS_ADDED_AT) SELECT $COL_PS_PLAYLIST_ID, ?, $COL_PS_ADDED_AT FROM $TABLE_PLAYLIST_SONGS WHERE $COL_PS_SONG_ID = ?",
            arrayOf<Any>(newId, oldId),
        )
        db.delete(TABLE_PLAYLIST_SONGS, "$COL_PS_SONG_ID = ?", arrayOf(oldId.toString()))
        db.execSQL("UPDATE $TABLE_PLAYBACK_HISTORY SET $COL_HISTORY_SONG_ID = ? WHERE $COL_HISTORY_SONG_ID = ?", arrayOf<Any>(newId, oldId))
        db.execSQL("UPDATE $TABLE_PLAYBACK_QUEUE SET $COL_PQ_SONG_ID = ? WHERE $COL_PQ_SONG_ID = ?", arrayOf<Any>(newId, oldId))

        val blobUpdates = ArrayList<Pair<Int, ByteArray>>()
        db.rawQuery("SELECT $COL_PQ_TYPE, $COL_PQ_BLOB FROM $TABLE_PLAYBACK_QUEUE_BLOB", null).use { c ->
            while (c.moveToNext()) {
                val queueType = c.getInt(0)
                val rawBlob = c.getBlob(1) ?: continue
                val ids = decodeLongArrayBlob(rawBlob)
                var changed = false
                val remapped = LongArray(ids.size) { i -> if (ids[i] == oldId) { changed = true; newId } else ids[i] }
                if (changed) blobUpdates.add(queueType to encodeLongArrayBlob(remapped))
            }
        }
        if (blobUpdates.isNotEmpty()) {
            db.compileStatement("UPDATE $TABLE_PLAYBACK_QUEUE_BLOB SET $COL_PQ_BLOB = ? WHERE $COL_PQ_TYPE = ?").use { stmt ->
                for ((queueType, updatedBlob) in blobUpdates) {
                    stmt.clearBindings()
                    stmt.bindBlob(1, updatedBlob)
                    stmt.bindLong(2, queueType.toLong())
                    stmt.executeUpdateDelete()
                }
            }
        }
    }

    private fun bindSongStatement(stmt: SQLiteStatement, s: Song, idAtEnd: Boolean) {
        stmt.clearBindings()
        var idx = 1
        if (!idAtEnd) stmt.bindLong(idx++, s.id)
        stmt.bindString(idx++, s.title)
        stmt.bindString(idx++, s.artist)
        stmt.bindString(idx++, s.album)
        stmt.bindLong(idx++, s.duration)
        stmt.bindString(idx++, s.contentUri.toString())
        if (s.albumArtUri != null) stmt.bindString(idx++, s.albumArtUri.toString()) else stmt.bindNull(idx++)
        stmt.bindLong(idx++, s.albumGradientColorStart)
        stmt.bindLong(idx++, s.albumGradientColorEnd)
        stmt.bindString(idx++, s.path)
        stmt.bindLong(idx++, s.dateAdded)
        stmt.bindLong(idx++, s.albumId)
        stmt.bindLong(idx++, s.trackNumber.toLong())
        stmt.bindLong(idx++, s.year.toLong())
        stmt.bindString(idx++, s.genre)
        stmt.bindString(idx++, s.albumArtist)
        stmt.bindLong(idx++, s.fileSize)
        stmt.bindLong(idx++, s.dateModified)
        stmt.bindLong(idx++, s.generationModified)
        stmt.bindLong(idx++, s.discNumber.toLong())
        stmt.bindLong(idx++, s.sampleRate.toLong())
        stmt.bindLong(idx++, s.bitDepth.toLong())
        stmt.bindLong(idx++, s.bitrate.toLong())
        stmt.bindString(idx++, s.codec)
        if (idAtEnd) stmt.bindLong(idx, s.id)
    }

    private fun bindAlbumStatement(stmt: SQLiteStatement, a: Album, idAtEnd: Boolean) {
        stmt.clearBindings()
        var idx = 1
        if (!idAtEnd) stmt.bindLong(idx++, a.id)
        stmt.bindString(idx++, a.title)
        stmt.bindString(idx++, a.artist)
        stmt.bindLong(idx++, a.songCount.toLong())
        if (a.albumArtUri != null) stmt.bindString(idx++, a.albumArtUri.toString()) else stmt.bindNull(idx++)
        stmt.bindLong(idx++, a.colorStart)
        stmt.bindLong(idx++, a.colorEnd)
        stmt.bindLong(idx++, a.year.toLong())
        if (idAtEnd) stmt.bindLong(idx, a.id)
    }

    private fun querySongs(sql: String, args: Array<String>?, opName: String): ArrayList<Song> = try {
        readableDatabase.rawQuery(sql, args).use(::readSongsFromCursor)
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=$opName err=${e.message}", e)
        ArrayList()
    }

    private fun readSongsFromCursor(c: Cursor): ArrayList<Song> {
        val result = ArrayList<Song>(c.count.coerceAtLeast(0))
        val idCol = c.getColumnIndexOrThrow(COL_ID)
        val titleCol = c.getColumnIndexOrThrow(COL_TITLE)
        val artistCol = c.getColumnIndexOrThrow(COL_ARTIST)
        val albumCol = c.getColumnIndexOrThrow(COL_ALBUM)
        val durationCol = c.getColumnIndexOrThrow(COL_DURATION)
        val contentUriCol = c.getColumnIndexOrThrow(COL_CONTENT_URI)
        val albumArtUriCol = c.getColumnIndexOrThrow(COL_ALBUM_ART_URI)
        val gradStartCol = c.getColumnIndexOrThrow(COL_GRAD_START)
        val gradEndCol = c.getColumnIndexOrThrow(COL_GRAD_END)
        val pathCol = c.getColumnIndexOrThrow(COL_PATH)
        val dateAddedCol = c.getColumnIndexOrThrow(COL_DATE_ADDED)
        val albumIdCol = c.getColumnIndexOrThrow(COL_ALBUM_ID)
        val trackNumberCol = c.getColumnIndex(COL_TRACK_NUMBER)
        val yearCol = c.getColumnIndex(COL_SONG_YEAR)
        val genreCol = c.getColumnIndex(COL_GENRE)
        val albumArtistCol = c.getColumnIndex(COL_SONG_ALBUM_ARTIST)
        val fileSizeCol = c.getColumnIndex(COL_FILE_SIZE)
        val dateModifiedCol = c.getColumnIndex(COL_DATE_MODIFIED)
        val genModifiedCol = c.getColumnIndex(COL_GENERATION_MODIFIED)
        val discNumberCol = c.getColumnIndex(COL_DISC_NUMBER)
        val sampleRateCol = c.getColumnIndex(COL_SAMPLE_RATE)
        val bitDepthCol = c.getColumnIndex(COL_BIT_DEPTH)
        val bitrateCol = c.getColumnIndex(COL_BITRATE)
        val codecCol = c.getColumnIndex(COL_CODEC)

        while (c.moveToNext()) {
            val contentUriStr = c.getString(contentUriCol)
            val contentUri = if (contentUriStr.isNullOrEmpty()) Uri.EMPTY else contentUriStr.toUri()
            val storedArtStr = c.getString(albumArtUriCol)
            val resolvedArtUri = when {
                (contentUri != Uri.EMPTY) && (storedArtStr.isNullOrEmpty() || storedArtStr.contains("/audio/albumart")) -> contentUri
                storedArtStr == contentUriStr -> contentUri
                !storedArtStr.isNullOrEmpty() -> storedArtStr.toUri()
                else -> null
            }
            result.add(
                Song(
                    id = c.getLong(idCol), title = c.getString(titleCol), artist = c.getString(artistCol),
                    album = c.getString(albumCol), duration = c.getLong(durationCol), contentUri = contentUri,
                    albumArtUri = resolvedArtUri, albumGradientColorStart = c.getLong(gradStartCol),
                    albumGradientColorEnd = c.getLong(gradEndCol), path = c.getString(pathCol),
                    dateAdded = c.getLong(dateAddedCol), albumId = c.getLong(albumIdCol),
                    trackNumber = if (trackNumberCol >= 0) c.getInt(trackNumberCol) else 0,
                    year = if (yearCol >= 0) c.getInt(yearCol) else 0,
                    genre = if (genreCol >= 0) c.getString(genreCol).orEmpty() else "",
                    albumArtist = if (albumArtistCol >= 0) c.getString(albumArtistCol).orEmpty() else "",
                    discNumber = if (discNumberCol >= 0) c.getInt(discNumberCol) else 0,
                    fileSize = if (fileSizeCol >= 0) c.getLong(fileSizeCol) else 0L,
                    dateModified = if (dateModifiedCol >= 0) c.getLong(dateModifiedCol) else 0L,
                    generationModified = if (genModifiedCol >= 0) c.getLong(genModifiedCol) else 0L,
                    sampleRate = if (sampleRateCol >= 0) c.getInt(sampleRateCol) else 0,
                    bitDepth = if (bitDepthCol >= 0) c.getInt(bitDepthCol) else 0,
                    bitrate = if (bitrateCol >= 0) c.getInt(bitrateCol) else 0,
                    codec = if (codecCol >= 0) c.getString(codecCol).orEmpty() else "",
                ),
            )
        }
        return result
    }

    // ═══ Playback History ═══
    fun recordSongPlay(songId: Long) {
        try {
            val db = writableDatabase
            db.compileStatement("INSERT INTO $TABLE_PLAYBACK_HISTORY ($COL_HISTORY_SONG_ID, $COL_HISTORY_PLAYED_AT) VALUES (?, ?)").use {
                it.bindLong(1, songId)
                it.bindLong(2, System.currentTimeMillis())
                it.executeInsert()
            }
            if ((historyInsertCounter.incrementAndGet() % PLAYBACK_HISTORY_PRUNE_INTERVAL) == 0) prunePlaybackHistoryIfNeeded(db)
        } catch (e: Exception) {
            PDLog.e(PDLog.SCANNER, "DB_ERR", "op=recordSongPlay songId=$songId", e)
        }
    }

    private fun prunePlaybackHistoryIfNeeded(db: SQLiteDatabase) {
        runCatching {
            val cutoffMs = db.rawQuery(
                "SELECT $COL_HISTORY_PLAYED_AT FROM $TABLE_PLAYBACK_HISTORY ORDER BY $COL_HISTORY_PLAYED_AT DESC LIMIT 1 OFFSET $PLAYBACK_HISTORY_MAX_ROWS",
                null,
            ).use { c -> if (c.moveToFirst()) c.getLong(0) else null } ?: return
            db.delete(TABLE_PLAYBACK_HISTORY, "$COL_HISTORY_PLAYED_AT < ?", arrayOf(cutoffMs.toString()))
        }
    }

    fun getHistorySongCount(): Int = getHistorySongCount(readableDatabase)

    internal fun getHistorySongCount(db: SQLiteDatabase): Int = try {
        db.rawQuery(
            "SELECT COUNT(DISTINCT h.$COL_HISTORY_SONG_ID) FROM $TABLE_PLAYBACK_HISTORY h INNER JOIN $TABLE_SONGS s ON h.$COL_HISTORY_SONG_ID = s.$COL_ID",
            null,
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=getHistorySongCount", e)
        0
    }

    fun getHistoryPlayCounts(): Map<Long, Int> = buildMap {
        try {
            readableDatabase.rawQuery(
                "SELECT h.$COL_HISTORY_SONG_ID, COUNT(*) FROM $TABLE_PLAYBACK_HISTORY h INNER JOIN $TABLE_SONGS s ON h.$COL_HISTORY_SONG_ID = s.$COL_ID GROUP BY h.$COL_HISTORY_SONG_ID",
                null,
            ).use { c -> while (c.moveToNext()) put(c.getLong(0), c.getInt(1)) }
        } catch (e: Exception) {
            PDLog.e(PDLog.SCANNER, "DB_ERR", "op=getHistoryPlayCounts", e)
        }
    }

    fun clearPlaybackHistory(): Boolean = try {
        writableDatabase.delete(TABLE_PLAYBACK_HISTORY, null, null) >= 0
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=clearPlaybackHistory", e)
        false
    }

    fun removeSongFromPlaybackHistory(songId: Long): Boolean = try {
        writableDatabase.delete(TABLE_PLAYBACK_HISTORY, "$COL_HISTORY_SONG_ID = ?", arrayOf(songId.toString())) > 0
    } catch (e: Exception) {
        PDLog.e(PDLog.SCANNER, "DB_ERR", "op=removeSongFromPlaybackHistory sid=$songId", e)
        false
    }

    // ═══ Queue Blobs & Lyric Enhancements ═══
    fun savePlaybackQueues(currentSongIds: LongArray, originalSongIds: LongArray) {
        val db = writableDatabase
        db.transaction(exclusive = false) {
            db.delete(TABLE_PLAYBACK_QUEUE, null, null)
            val isUnshuffled = currentSongIds.contentEquals(originalSongIds)
            db.compileStatement("INSERT OR REPLACE INTO $TABLE_PLAYBACK_QUEUE_BLOB ($COL_PQ_TYPE, $COL_PQ_BLOB) VALUES (?, ?)").use { stmt ->
                stmt.bindLong(1, QUEUE_TYPE_CURRENT.toLong())
                stmt.bindBlob(2, encodeLongArrayBlob(currentSongIds))
                stmt.executeInsert()
                if (isUnshuffled) {
                    db.delete(TABLE_PLAYBACK_QUEUE_BLOB, "$COL_PQ_TYPE = ?", arrayOf(QUEUE_TYPE_ORIGINAL.toString()))
                } else {
                    stmt.clearBindings()
                    stmt.bindLong(1, QUEUE_TYPE_ORIGINAL.toLong())
                    stmt.bindBlob(2, encodeLongArrayBlob(originalSongIds))
                    stmt.executeInsert()
                }
            }
        }
    }

    fun loadPlaybackQueues(): Pair<List<Long>, List<Long>> {
        val db = readableDatabase
        var currentBlob: ByteArray? = null
        var originalBlob: ByteArray? = null
        db.rawQuery("SELECT $COL_PQ_TYPE, $COL_PQ_BLOB FROM $TABLE_PLAYBACK_QUEUE_BLOB", null).use { c ->
            while (c.moveToNext()) {
                when (c.getInt(0)) {
                    QUEUE_TYPE_CURRENT -> currentBlob = c.getBlob(1)
                    QUEUE_TYPE_ORIGINAL -> originalBlob = c.getBlob(1)
                }
            }
        }
        if (currentBlob != null) {
            val current = decodeLongArrayBlob(currentBlob)
            return current to (originalBlob?.let(::decodeLongArrayBlob) ?: current)
        }
        val current = ArrayList<Long>()
        val original = ArrayList<Long>()
        db.rawQuery("SELECT $COL_PQ_TYPE, $COL_PQ_SONG_ID FROM $TABLE_PLAYBACK_QUEUE ORDER BY $COL_PQ_TYPE ASC, $COL_PQ_POS ASC", null).use { c ->
            while (c.moveToNext()) {
                when (c.getInt(0)) {
                    QUEUE_TYPE_CURRENT -> current.add(c.getLong(1))
                    QUEUE_TYPE_ORIGINAL -> original.add(c.getLong(1))
                }
            }
        }
        return current to original
    }

    private fun encodeLongArrayBlob(ids: LongArray): ByteArray {
        if (ids.isEmpty()) return ByteArray(0)
        val buf = ByteBuffer.allocate(ids.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (id in ids) buf.putLong(id)
        return buf.array()
    }

    private fun decodeLongArrayBlob(blob: ByteArray): List<Long> {
        if (blob.size < 8) return emptyList()
        val count = blob.size / 8
        val buf = ByteBuffer.wrap(blob, 0, count * 8).order(ByteOrder.LITTLE_ENDIAN)
        return List(count) { buf.getLong() }
    }

    fun getLyricEnhancement(lyricSha256: String, targetLang: String): CachedLyricEnhancementRow? = runCatching {
        readableDatabase.query(
            TABLE_LYRIC_ENHANCEMENTS,
            arrayOf(COL_LE_LINES_JSON, COL_LE_SOURCE_TYPE, COL_LE_UPDATED_AT),
            "$COL_LE_SHA256 = ? AND $COL_LE_TARGET_LANG = ?",
            arrayOf(lyricSha256, targetLang),
            null, null, null, "1",
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            CachedLyricEnhancementRow(lyricSha256, targetLang, c.getString(0), c.getString(1), c.getLong(2))
        }
    }.onFailure { PDLog.w(PDLog.UI, "LYRIC_ENHANCE_DB_READ_ERR", "err=${it.message}") }.getOrNull()

    fun upsertLyricEnhancement(
        lyricSha256: String,
        targetLang: String,
        linesJson: String,
        sourceType: String,
        updatedAt: Long = System.currentTimeMillis(),
    ) {
        runCatching {
            val values = ContentValues(5).apply {
                put(COL_LE_SHA256, lyricSha256)
                put(COL_LE_TARGET_LANG, targetLang)
                put(COL_LE_LINES_JSON, linesJson)
                put(COL_LE_SOURCE_TYPE, sourceType)
                put(COL_LE_UPDATED_AT, updatedAt)
            }
            writableDatabase.insertWithOnConflict(TABLE_LYRIC_ENHANCEMENTS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }.onFailure { PDLog.w(PDLog.UI, "LYRIC_ENHANCE_DB_WRITE_ERR", "err=${it.message}") }
    }

    fun clearLyricEnhancements() {
        runCatching { writableDatabase.delete(TABLE_LYRIC_ENHANCEMENTS, null, null) }
            .onFailure { PDLog.w(PDLog.UI, "LYRIC_ENHANCE_DB_CLEAR_ERR", "err=${it.message}") }
    }

    // ═══ Playlists, Favorites & User Data Delegations ═══
    fun getAllPlaylists(): List<Playlist> = dbGetAllPlaylists()
    fun createPlaylist(name: String): Long = dbCreatePlaylist(name)
    fun deletePlaylist(playlistId: Long): Boolean = dbDeletePlaylist(playlistId)
    fun renamePlaylist(playlistId: Long, newName: String): Boolean = dbRenamePlaylist(playlistId, newName)
    fun getPlaylistSongIds(playlistId: Long): List<Long> = dbGetPlaylistSongIds(playlistId)
    fun addSongToPlaylist(playlistId: Long, songId: Long): Boolean = dbAddSongToPlaylist(playlistId, songId)
    fun addSongsToPlaylist(playlistId: Long, songIds: List<Long>): Boolean = dbAddSongsToPlaylist(playlistId, songIds)
    fun removeSongFromPlaylist(playlistId: Long, songId: Long): Boolean = dbRemoveSongFromPlaylist(playlistId, songId)
    fun replacePlaylistSongs(playlistId: Long, songIds: List<Long>): Boolean = dbReplacePlaylistSongs(playlistId, songIds)
    internal fun getM3uPlaylistSyncRecords(): List<M3uPlaylistSyncRecord> = dbGetM3uPlaylistSyncRecords()
    internal fun applyM3uPlaylistSync(
        operations: List<M3uSyncDbOp>,
        missingRecords: List<M3uPlaylistSyncRecord>,
        canPruneMissing: Boolean,
    ): Boolean = dbApplyM3uPlaylistSync(operations, missingRecords, canPruneMissing)
    internal fun getLocalLyricsRecords(
        uriPrefixFilter: String? = null,
        excludeWebDav: Boolean = false,
    ): Map<String, IndexedLyricsRecord> = dbGetLocalLyricsRecords(uriPrefixFilter, excludeWebDav)
    internal fun applyLocalLyricsSync(
        upserts: List<IndexedLyricsRecord>,
        deleteLookupKeys: List<String>,
    ): Boolean = dbApplyLocalLyricsSync(upserts, deleteLookupKeys)
    internal fun queryCandidateLyricsForTrack(
        parentDirKeys: List<String>,
        stemLower: String,
        normTrackTitle: String,
        webDavTreeRootKey: String? = null,
    ): List<IndexedLyricsRecord> = dbQueryCandidateLyricsForTrack(parentDirKeys, stemLower, normTrackTitle, webDavTreeRootKey)
    fun getAllFavoriteSongIds(): Set<Long> = dbGetAllFavoriteSongIds()
    fun isSongFavorite(songId: Long): Boolean = dbIsSongFavorite(songId)
    fun toggleFavorite(songId: Long): Boolean = dbToggleFavorite(songId)
    fun deleteSongById(songId: Long) = dbDeleteSongById(songId)
    fun exportUserDataJson(extraReferencedSongs: List<Song> = emptyList()): JSONObject =
        dbExportUserDataJson(extraReferencedSongs)
    fun importUserDataJson(data: JSONObject): Pair<Int, Int> = dbImportUserDataJsonWithStats(data, emptyMap(), emptySet()).let { it.playlistsCount to it.favoritesCount }
    fun importUserDataJsonWithStats(
        data: JSONObject,
        webDavAccountIdRemap: Map<String, String> = emptyMap(),
        validRestoredWebDavAccountIds: Set<String> = emptySet(),
    ): BackupLibraryImportResult = dbImportUserDataJsonWithStats(data, webDavAccountIdRemap, validRestoredWebDavAccountIds)
    internal fun resolveBackupPlaybackQueue(
        queueObj: JSONObject,
        webDavAccountIdRemap: Map<String, String> = emptyMap(),
    ): BackupResolvedPlaybackQueue = dbResolveBackupPlaybackQueue(queueObj, webDavAccountIdRemap)
}
