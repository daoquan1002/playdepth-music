/** MediaStoreAudioDataSource — Tier 1 multi-volume MediaStore discovery without `IS_MUSIC` filtering. */
package com.quandot.musicplayer.core.database.scanner

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.database.lyrics.LyricsSidecarMatcher

// ═══ Constants & Result Contract ═══
private const val TRACK_DISC_MODULO = 1000

/**
 * Wraps discovered Tier 1 candidates alongside [querySucceeded] so callers never mistake a failed
 * MediaStore query (security error, dead provider, or OEM schema rejection) for an empty device.
 */
data class MediaStoreQueryResult(
    val candidates: List<ScannedFileCandidate>,
    val querySucceeded: Boolean,
    val allVolumesSucceeded: Boolean = querySucceeded,
    val failedVolumeRoots: Set<String> = emptySet(),
    val playlistCandidates: List<ScannedPlaylistCandidate> = emptyList(),
    val playlistQuerySucceeded: Boolean = querySucceeded,
    val lyricsCandidates: List<ScannedLyricsCandidate> = emptyList(),
    val lyricsQuerySucceeded: Boolean = querySucceeded,
)

// ═══ Tier 1 Data Source ═══
class MediaStoreAudioDataSource(private val context: Context) {

    fun hasAudioReadPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun queryAllVolumes(
        minDurationMs: Long,
        normalizedCustomScanFolders: List<String> = emptyList(),
    ): MediaStoreQueryResult {
        if (!hasAudioReadPermission()) {
            PDLog.w(PDLog.SCANNER, "MEDIASTORE_NO_AUDIO_PERM", "action=skip_query_preserve_db")
            return MediaStoreQueryResult(candidates = emptyList(), querySucceeded = false, allVolumesSucceeded = false)
        }

        val candidates = ArrayList<ScannedFileCandidate>(512)
        val seenIds = HashSet<Long>()
        val nomediaCache = HashMap<String, Boolean>(256)
        val volumePathMap = resolvePublicVolumePathMap()

        val coreProjection = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.YEAR, MediaStore.Audio.Media.MIME_TYPE,
        )
        val extendedProjection = buildList {
            addAll(coreProjection)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
                add(MediaStore.Audio.Media.VOLUME_NAME)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.Audio.Media.GENRE)
                add(MediaStore.Audio.Media.ALBUM_ARTIST)
                add(MediaStore.Audio.Media.GENERATION_MODIFIED)
            }
        }.toTypedArray()

        var anyQuerySucceeded = false
        var allVolumesSucceeded = true
        val failedVolumeRoots = HashSet<String>()
        var rawRowCount = 0

        val volumeUris = resolveAudioVolumeUris()
        for (volumeUri in volumeUris) {
            currentCoroutineContext().ensureActive()
            val cursor = queryWithFallback(volumeUri, extendedProjection, coreProjection)
            if (cursor != null) {
                anyQuerySucceeded = true
                cursor.use { c ->
                    rawRowCount += drainCursor(c, volumeUri, minDurationMs, normalizedCustomScanFolders, nomediaCache, volumePathMap, seenIds, candidates)
                }
            } else {
                allVolumesSucceeded = false
                val failedRoot = volumeUri.pathSegments.firstOrNull()?.lowercase(Locale.ROOT)?.let { volumePathMap[it] }
                if (!failedRoot.isNullOrBlank()) failedVolumeRoots.add(failedRoot)
                PDLog.w(PDLog.SCANNER, "MEDIASTORE_VOL_FAIL", "uri=$volumeUri root=${failedRoot ?: "unknown"}")
            }
        }

        val externalUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        if ((!anyQuerySucceeded || candidates.isEmpty()) && volumeUris.none { it == externalUri }) {
            currentCoroutineContext().ensureActive()
            queryWithFallback(externalUri, extendedProjection, coreProjection)?.use { c ->
                anyQuerySucceeded = true
                rawRowCount += drainCursor(c, externalUri, minDurationMs, normalizedCustomScanFolders, nomediaCache, volumePathMap, seenIds, candidates)
            }
        }

        PDLog.i(
            PDLog.SCANNER,
            "MEDIASTORE_QUERY_DONE",
            "volumes=${volumeUris.size} ok=$anyQuerySucceeded allOk=$allVolumesSucceeded failedRoots=${failedVolumeRoots.size} rawRows=$rawRowCount candidates=${candidates.size}",
        )
        val (playlistCandidates, lyricsCandidates, companionQueryOk) = queryCompanionFiles(
            normalizedCustomScanFolders = normalizedCustomScanFolders,
            nomediaCache = nomediaCache,
            volumePathMap = volumePathMap,
        )
        return MediaStoreQueryResult(
            candidates = candidates,
            querySucceeded = anyQuerySucceeded,
            allVolumesSucceeded = anyQuerySucceeded && allVolumesSucceeded,
            failedVolumeRoots = failedVolumeRoots,
            playlistCandidates = playlistCandidates,
            playlistQuerySucceeded = companionQueryOk && allVolumesSucceeded,
            lyricsCandidates = lyricsCandidates,
            lyricsQuerySucceeded = companionQueryOk && allVolumesSucceeded,
        )
    }

    fun loadLegacyGenreMap(): Map<Long, String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return emptyMap()
        val map = HashMap<Long, String>()
        try {
            val uri = MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI
            val proj = arrayOf(MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME)
            context.contentResolver.query(uri, proj, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Genres._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Genres.NAME)
                while (cursor.moveToNext()) {
                    val genreId = cursor.getLong(idCol)
                    val genreName = cursor.getString(nameCol)?.trim().orEmpty()
                    if (genreName.isBlank() || (genreId == 0L)) continue
                    try {
                        val membersUri = MediaStore.Audio.Genres.Members.getContentUri("external", genreId)
                        context.contentResolver.query(membersUri, arrayOf(MediaStore.Audio.Genres.Members._ID), null, null, null)?.use { mCursor ->
                            val mIdCol = mCursor.getColumnIndex(MediaStore.Audio.Genres.Members._ID)
                            if (mIdCol >= 0) while (mCursor.moveToNext()) map[mCursor.getLong(mIdCol)] = genreName
                        }
                    } catch (e: Exception) {
                        PDLog.d(PDLog.SCANNER, "MEDIASTORE_GENRE_MEMBERS_ERR") { "err=${e.message}" }
                    }
                }
            }
        } catch (t: Throwable) {
            PDLog.w(PDLog.SCANNER, "MEDIASTORE_GENRE_ERR", "err=${t.message}")
        }
        return map
    }

    private suspend fun queryCompanionFiles(
        normalizedCustomScanFolders: List<String>,
        nomediaCache: MutableMap<String, Boolean>,
        volumePathMap: Map<String, String>,
    ): Triple<List<ScannedPlaylistCandidate>, List<ScannedLyricsCandidate>, Boolean> {
        val outPlaylists = ArrayList<ScannedPlaylistCandidate>(16)
        val outLyrics = ArrayList<ScannedLyricsCandidate>(32)
        val seenIds = HashSet<Long>()
        val seenKeys = HashSet<String>()
        val coreProjection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.MIME_TYPE,
        )
        val extendedProjection = buildList {
            addAll(coreProjection)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Files.FileColumns.RELATIVE_PATH)
                add(MediaStore.Files.FileColumns.VOLUME_NAME)
            }
        }.toTypedArray()

        @Suppress("DEPRECATION")
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ? OR " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
        @Suppress("DEPRECATION")
        val selectionArgs = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_PLAYLIST.toString(),
            "%.m3u",
            "%.m3u8",
            "%.ttml",
            "%.yaml",
            "%.yml",
            "%.lrc",
        )

        var anyQueryOk = false
        var allVolOk = true
        val volumeUris = resolveFilesVolumeUris()
        for (filesUri in volumeUris) {
            currentCoroutineContext().ensureActive()
            val cursor = queryFilteredWithFallback(filesUri, extendedProjection, coreProjection, selection, selectionArgs)
            if (cursor != null) {
                anyQueryOk = true
                cursor.use { c ->
                    drainCompanionCursor(
                        cursor = c,
                        volumeUri = filesUri,
                        normalizedCustomScanFolders = normalizedCustomScanFolders,
                        nomediaCache = nomediaCache,
                        volumePathMap = volumePathMap,
                        seenIds = seenIds,
                        seenKeys = seenKeys,
                        outPlaylists = outPlaylists,
                        outLyrics = outLyrics,
                    )
                }
            } else {
                allVolOk = false
            }
        }
        val externalFilesUri = MediaStore.Files.getContentUri("external")
        if (!anyQueryOk && volumeUris.none { it == externalFilesUri }) {
            currentCoroutineContext().ensureActive()
            queryFilteredWithFallback(externalFilesUri, extendedProjection, coreProjection, selection, selectionArgs)?.use { c ->
                anyQueryOk = true
                drainCompanionCursor(
                    cursor = c,
                    volumeUri = externalFilesUri,
                    normalizedCustomScanFolders = normalizedCustomScanFolders,
                    nomediaCache = nomediaCache,
                    volumePathMap = volumePathMap,
                    seenIds = seenIds,
                    seenKeys = seenKeys,
                    outPlaylists = outPlaylists,
                    outLyrics = outLyrics,
                )
            }
        }
        return Triple(outPlaylists, outLyrics, anyQueryOk && allVolOk)
    }

    private fun queryFilteredWithFallback(
        uri: Uri,
        extendedProjection: Array<String>,
        coreProjection: Array<String>,
        selection: String,
        selectionArgs: Array<String>,
    ): Cursor? {
        try {
            return context.contentResolver.query(uri, extendedProjection, selection, selectionArgs, null)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PDLog.w(PDLog.SCANNER, "MEDIASTORE_PLAYLIST_PROJ_FALLBACK", "uri=$uri err=${t.javaClass.simpleName}:${t.message}")
        }
        return try {
            context.contentResolver.query(uri, coreProjection, selection, selectionArgs, null)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PDLog.w(PDLog.SCANNER, "MEDIASTORE_PLAYLIST_QUERY_ERR", "uri=$uri err=${t.message}")
            null
        }
    }

    private suspend fun drainCompanionCursor(
        cursor: Cursor,
        volumeUri: Uri,
        normalizedCustomScanFolders: List<String>,
        nomediaCache: MutableMap<String, Boolean>,
        volumePathMap: Map<String, String>,
        seenIds: HashSet<Long>,
        seenKeys: HashSet<String>,
        outPlaylists: MutableList<ScannedPlaylistCandidate>,
        outLyrics: MutableList<ScannedLyricsCandidate>,
    ) {
        val idCol = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
        if (idCol < 0) return

        val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
        val displayNameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
        val sizeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
        val dateModCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
        val dateAddedCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_ADDED)
        val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cursor.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH) else -1
        val volNameCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cursor.getColumnIndex(MediaStore.Files.FileColumns.VOLUME_NAME) else -1
        val maxCompanionBytes = maxOf(MAX_M3U_FILE_BYTES.toLong(), MAX_LYRICS_SCAN_FILE_BYTES)

        var rows = 0
        while (cursor.moveToNext()) {
            rows++
            if ((rows and 0x7F) == 0) currentCoroutineContext().ensureActive()
            val id = cursor.getLong(idCol)
            if (!seenIds.add(id)) continue

            val hasSize = (sizeCol >= 0) && !cursor.isNull(sizeCol)
            val fileSize = if (hasSize) cursor.getLong(sizeCol) else 0L
            if ((hasSize && (fileSize <= 0L)) || (fileSize > maxCompanionBytes)) continue

            val displayName = if (displayNameCol >= 0) cursor.getString(displayNameCol).orEmpty() else ""
            val resolvedPath = resolveNormalizedPath(
                rawDataPath = if (dataCol >= 0) cursor.getString(dataCol).orEmpty() else "",
                relativePath = if (relPathCol >= 0) cursor.getString(relPathCol).orEmpty() else "",
                displayName = displayName,
                volumeName = if (volNameCol >= 0) cursor.getString(volNameCol).orEmpty() else "",
                volumePathMap = volumePathMap,
            )

            val nameForExt = resolvedPath.ifBlank { displayName }
            val isM3u = isSupportedM3uName(nameForExt)
            val lyricsSplit = if (!isM3u) LyricsSidecarMatcher.stripLyricsExtension(nameForExt) else null
            val isLyrics = (lyricsSplit != null) && (lyricsSplit.second != "txt")
            if (!isM3u && !isLyrics) continue
            if (resolvedPath.isNotBlank() && !isPathWithinFolders(resolvedPath, normalizedCustomScanFolders) && isPathInNomediaDirectory(resolvedPath, nomediaCache)) {
                continue
            }

            val contentUri = ContentUris.withAppendedId(volumeUri, id)
            val lookupKey = resolvedPath.ifBlank { "saf://$contentUri" }
            if (!seenKeys.add(lookupKey.lowercase(Locale.ROOT))) continue

            val modSec = if ((dateModCol >= 0) && !cursor.isNull(dateModCol)) cursor.getLong(dateModCol) else 0L
            if (isM3u) {
                if (fileSize > MAX_M3U_FILE_BYTES) continue
                outPlaylists.add(
                    ScannedPlaylistCandidate(
                        lookupKey = lookupKey,
                        path = resolvedPath,
                        contentUri = contentUri,
                        displayName = displayName.ifBlank { File(resolvedPath).name },
                        fileSize = fileSize,
                        dateModifiedSec = modSec,
                        dateAddedSec = if ((dateAddedCol >= 0) && !cursor.isNull(dateAddedCol)) cursor.getLong(dateAddedCol) else 0L,
                        sourceTier = ScanSourceTier.MEDIA_STORE,
                    ),
                )
            } else if (lyricsSplit != null) {
                if (fileSize > MAX_LYRICS_SCAN_FILE_BYTES) continue
                val resolvedParent = resolvedPath.takeIf { it.isNotBlank() }?.let { File(it).parent?.let(::normalizePathKey) }.orEmpty()
                val inLyricsFolder = resolvedParent.split('/').any { it.equals("lyrics", ignoreCase = true) }
                outLyrics.add(
                    ScannedLyricsCandidate(
                        lookupKey = lookupKey.lowercase(Locale.ROOT),
                        parentDirKey = resolvedParent.ifBlank { "mediastore:$volumeUri" }.lowercase(Locale.ROOT),
                        treeRootKey = "mediastore",
                        path = resolvedPath,
                        contentUri = contentUri,
                        displayName = displayName.ifBlank { File(resolvedPath).name },
                        stemLower = lyricsSplit.first.lowercase(Locale.ROOT),
                        extensionLower = lyricsSplit.second,
                        inLyricsFolder = inLyricsFolder,
                        fileSize = fileSize,
                        dateModifiedSec = modSec,
                        sourceTier = ScanSourceTier.MEDIA_STORE,
                    ),
                )
            }
        }
    }

    private fun resolveFilesVolumeUris(): List<Uri> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val volumeNames = runCatching { MediaStore.getExternalVolumeNames(context) }.getOrNull()
            if (!volumeNames.isNullOrEmpty()) {
                return volumeNames.mapNotNull { runCatching { MediaStore.Files.getContentUri(it) }.getOrNull() }
                    .ifEmpty { listOf(MediaStore.Files.getContentUri("external")) }
            }
        }
        return listOf(MediaStore.Files.getContentUri("external"))
    }

    // ═══ Cursor & Volume Helpers ═══
    private fun queryWithFallback(uri: Uri, extendedProjection: Array<String>, coreProjection: Array<String>): Cursor? {
        try {
            return context.contentResolver.query(uri, extendedProjection, null, null, null)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PDLog.w(PDLog.SCANNER, "MEDIASTORE_PROJ_FALLBACK", "uri=$uri err=${t.javaClass.simpleName}:${t.message}")
        }
        return try {
            context.contentResolver.query(uri, coreProjection, null, null, null)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PDLog.e(PDLog.SCANNER, "MEDIASTORE_QUERY_ERR", "uri=$uri", t)
            null
        }
    }

    private suspend fun drainCursor(
        cursor: Cursor,
        volumeUri: Uri,
        minDurationMs: Long,
        normalizedCustomScanFolders: List<String>,
        nomediaCache: MutableMap<String, Boolean>,
        volumePathMap: Map<String, String>,
        seenIds: HashSet<Long>,
        out: MutableList<ScannedFileCandidate>,
    ): Int {
        val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
        if (idCol < 0) return 0

        val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
        val displayNameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
        val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
        val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
        val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
        val albumIdCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
        val durationCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
        val sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
        val dateModCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
        val dateAddedCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
        val trackCol = cursor.getColumnIndex(MediaStore.Audio.Media.TRACK)
        val yearCol = cursor.getColumnIndex(MediaStore.Audio.Media.YEAR)
        val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
        val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH) else -1
        val volNameCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cursor.getColumnIndex(MediaStore.Audio.Media.VOLUME_NAME) else -1
        val genModCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) cursor.getColumnIndex(MediaStore.Audio.Media.GENERATION_MODIFIED) else -1
        val genreCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) cursor.getColumnIndex(MediaStore.Audio.Media.GENRE) else -1
        val albumArtistCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST) else -1

        var rows = 0
        while (cursor.moveToNext()) {
            rows++
            if ((rows and 0x7F) == 0) currentCoroutineContext().ensureActive()
            val id = cursor.getLong(idCol)
            if (!seenIds.add(id)) continue

            val hasSize = (sizeCol >= 0) && !cursor.isNull(sizeCol)
            val fileSize = if (hasSize) cursor.getLong(sizeCol) else 0L
            if (hasSize && (fileSize <= 0L)) continue

            val displayName = if (displayNameCol >= 0) cursor.getString(displayNameCol).orEmpty() else ""
            val mimeType = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""
            val resolvedPath = resolveNormalizedPath(
                rawDataPath = if (dataCol >= 0) cursor.getString(dataCol).orEmpty() else "",
                relativePath = if (relPathCol >= 0) cursor.getString(relPathCol).orEmpty() else "",
                displayName = displayName,
                volumeName = if (volNameCol >= 0) cursor.getString(volNameCol).orEmpty() else "",
                volumePathMap = volumePathMap,
            )

            val nameForExt = resolvedPath.ifBlank { displayName }
            val extMatches = isSupportedAudioName(nameForExt)
            val mimeFallback = !extMatches && extractExtensionLower(nameForExt).isBlank() &&
                mimeType.startsWith("audio/", ignoreCase = true) && !mimeType.contains("midi", ignoreCase = true)
            if (!extMatches && !mimeFallback) continue

            if (resolvedPath.isNotBlank() && !isPathWithinFolders(resolvedPath, normalizedCustomScanFolders) && isPathInNomediaDirectory(resolvedPath, nomediaCache)) {
                continue
            }
            val durationMs = if ((durationCol >= 0) && !cursor.isNull(durationCol)) cursor.getLong(durationCol) else 0L
            if ((minDurationMs > 0L) && (durationMs > 0L) && (durationMs < minDurationMs)) continue

            val contentUri = ContentUris.withAppendedId(volumeUri, id)
            val rawTrack = if ((trackCol >= 0) && !cursor.isNull(trackCol)) cursor.getInt(trackCol) else 0
            out.add(
                ScannedFileCandidate(
                    lookupKey = resolvedPath.ifBlank { "saf://$contentUri" },
                    path = resolvedPath,
                    contentUri = contentUri,
                    mediaStoreId = id,
                    displayName = displayName.ifBlank { File(resolvedPath).name },
                    fileSize = fileSize,
                    dateModifiedSec = if ((dateModCol >= 0) && !cursor.isNull(dateModCol)) cursor.getLong(dateModCol) else 0L,
                    dateAddedSec = if ((dateAddedCol >= 0) && !cursor.isNull(dateAddedCol)) cursor.getLong(dateAddedCol) else 0L,
                    generationModified = if ((genModCol >= 0) && !cursor.isNull(genModCol)) cursor.getLong(genModCol) else 0L,
                    durationMs = durationMs,
                    title = if (titleCol >= 0) cursor.getString(titleCol)?.trim() else null,
                    artist = if (artistCol >= 0) cursor.getString(artistCol)?.trim() else null,
                    album = if (albumCol >= 0) cursor.getString(albumCol)?.trim() else null,
                    albumArtist = if (albumArtistCol >= 0) cursor.getString(albumArtistCol)?.trim() else null,
                    albumId = if ((albumIdCol >= 0) && !cursor.isNull(albumIdCol)) cursor.getLong(albumIdCol) else null,
                    trackNumber = if (rawTrack >= TRACK_DISC_MODULO) rawTrack % TRACK_DISC_MODULO else rawTrack,
                    discNumber = if (rawTrack >= TRACK_DISC_MODULO) rawTrack / TRACK_DISC_MODULO else 0,
                    year = if ((yearCol >= 0) && !cursor.isNull(yearCol)) cursor.getInt(yearCol) else 0,
                    genre = if (genreCol >= 0) cursor.getString(genreCol)?.trim() else null,
                    sourceTier = ScanSourceTier.MEDIA_STORE,
                ),
            )
        }
        return rows
    }

    private fun resolveAudioVolumeUris(): List<Uri> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val volumeNames = runCatching { MediaStore.getExternalVolumeNames(context) }.getOrNull()
            if (!volumeNames.isNullOrEmpty()) {
                return volumeNames.mapNotNull { runCatching { MediaStore.Audio.Media.getContentUri(it) }.getOrNull() }
                    .ifEmpty { listOf(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI) }
            }
        }
        return listOf(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
    }

    private fun resolvePublicVolumePathMap(): Map<String, String> = buildMap {
        val primaryRoot = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrDefault("/storage/emulated/0")
        val primaryVolume = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.VOLUME_EXTERNAL_PRIMARY else "external_primary"
        put(primaryVolume.lowercase(Locale.ROOT), normalizePathKey(primaryRoot))

        runCatching {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager ?: return@runCatching
            for (vol in sm.storageVolumes) {
                val uuid = vol.uuid?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    vol.directory
                } else {
                    runCatching { (vol.javaClass.getMethod("getPath").invoke(vol) as? String)?.let { File(it) } }.getOrNull()
                }
                val pathStr = dir?.absolutePath?.let(::normalizePathKey) ?: continue
                put(
                    uuid.lowercase(Locale.ROOT),
                    if (pathStr.startsWith("/mnt/media_rw/")) "/storage/$uuid".takeIf { File(it).exists() } ?: pathStr else pathStr,
                )
            }
        }
    }

    private fun resolveNormalizedPath(
        rawDataPath: String,
        relativePath: String,
        displayName: String,
        volumeName: String,
        volumePathMap: Map<String, String>,
    ): String {
        if (rawDataPath.isNotBlank()) {
            val norm = normalizePathKey(rawDataPath)
            if (norm.startsWith("/mnt/media_rw/")) {
                val after = norm.removePrefix("/mnt/media_rw/")
                val uuid = after.substringBefore('/')
                val rel = after.substringAfter('/', "")
                val publicRoot = volumePathMap[uuid.lowercase(Locale.ROOT)] ?: "/storage/$uuid"
                return if (rel.isEmpty()) publicRoot else "$publicRoot/$rel"
            }
            return norm
        }
        if (displayName.isNotBlank()) {
            val primaryVolume = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.VOLUME_EXTERNAL_PRIMARY else "external_primary"
            val root = volumePathMap[volumeName.lowercase(Locale.ROOT)] ?: volumePathMap[primaryVolume] ?: "/storage/emulated/0"
            val rel = normalizePathKey(relativePath).trimStart('/')
            return if (rel.isEmpty()) "$root/$displayName" else "$root/$rel/$displayName"
        }
        return ""
    }
}
