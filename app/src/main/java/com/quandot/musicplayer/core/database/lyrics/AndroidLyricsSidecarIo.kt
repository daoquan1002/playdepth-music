/** AndroidLyricsSidecarIo — Android Storage Access Framework, MediaStore, and direct file sidecar I/O. */
package com.quandot.musicplayer.core.database.lyrics

import android.content.ContentUris
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.network.lyrics.CachedLyricFormat
import com.quandot.musicplayer.core.network.lyrics.LrcLibDataSource
import com.quandot.musicplayer.core.network.lyrics.LyricsTrackQuery

// ═══ Android Repository Wiring & Connectivity ═══
internal fun buildAndroidRepository(appContext: Context): LyricsRepository {
    val sharedClient = LrcLibDataSource.defaultOkHttpClient()
    return LyricsRepository(
        cacheStore = LyricsCacheStore(File(appContext.filesDir, LYRICS_CACHE_DIR_NAME), persistDebounceMs = LYRICS_INDEX_PERSIST_DEBOUNCE_MS),
        lrcLibDataSource = LrcLibDataSource(client = sharedClient),
        sidecarReader = SidecarLyricsReader { query, ext ->
            findAndroidExternalSidecarBatch(appContext, query.path, query.contentUriString, listOf(ext))?.second
        },
        embeddedReader = EmbeddedLyricsReader { query -> extractFromAndroidQuery(appContext, query) },
        sidecarWriter = SidecarLyricsWriter { query, rawContent, format ->
            writeAndroidSidecar(appContext, query.path, query.contentUriString, rawContent, format)
        },
        networkStatusProvider = { evaluateNetworkStatus(appContext) },
        sharedHttpClient = sharedClient,
        batchSidecarReader = { query, exts -> findAndroidExternalSidecarBatch(appContext, query.path, query.contentUriString, exts) },
        appContext = appContext,
    )
}

internal fun evaluateNetworkStatus(context: Context): NetworkStatus = runCatching {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return NetworkStatus.NONE
    val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return NetworkStatus.NONE) ?: return NetworkStatus.NONE
    val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    if (!hasInternet) return NetworkStatus.NONE
    val isUnmetered = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    if (isUnmetered) NetworkStatus.WIFI_OR_UNMETERED else NetworkStatus.METERED_OR_CELLULAR
}.getOrDefault(NetworkStatus.NONE)

// ═══ Sidecar & Embedded Query Helpers ═══
internal fun findAndroidExternalSidecarBatch(
    context: Context,
    audioPath: String,
    contentUriString: String,
    extensions: List<String>,
): Pair<String, Pair<String, String>>? {
    if (extensions.isEmpty()) return null
    if (contentUriString.isNotBlank()) findSafSidecarBatch(context, contentUriString, audioPath, extensions)?.let { return it }
    if (audioPath.isBlank()) return null

    val audioFile = File(audioPath)
    val parentDir = audioFile.parentFile
    val baseName = audioFile.nameWithoutExtension
    if (baseName.isBlank()) return null

    if (parentDir != null) {
        val dirEntries = runCatching { parentDir.listFiles() }.getOrNull()
        if (dirEntries != null) {
            val lyricsSubEntries = dirEntries.firstOrNull { it.isDirectory && it.name.equals("lyrics", ignoreCase = true) }
                ?.let { runCatching { it.listFiles() }.getOrNull() }
            for (ext in extensions) {
                val targetName = "$baseName.$ext"
                val match = dirEntries.firstOrNull { it.isFile && it.name.equals(targetName, ignoreCase = true) }
                    ?: lyricsSubEntries?.firstOrNull { it.isFile && it.name.equals(targetName, ignoreCase = true) }
                    ?: continue
                val text = readSmallTextFile(match)
                if (!text.isNullOrBlank()) return ext to (match.name to text)
            }
            return null
        }
    }
    return querySidecarBatchViaMediaStore(context, audioPath, baseName, extensions)
}

internal fun writeAndroidSidecar(
    context: Context?,
    audioPath: String,
    contentUriString: String,
    rawContent: String,
    format: CachedLyricFormat,
    overwrite: Boolean = false,
): Boolean {
    if (rawContent.isBlank()) return false
    val ext = when (format) {
        CachedLyricFormat.TTML -> "ttml"
        CachedLyricFormat.YAML -> "lyricsfile.yaml"
        CachedLyricFormat.LRC -> "lrc"
        CachedLyricFormat.PLAIN -> "txt"
    }

    if ((context != null) && contentUriString.contains("/tree/")) {
        val wroteSaf = runCatching {
            val audioUri = contentUriString.toUri()
            val (treeUri, parentDocId) = resolveSafParentTreeAndDocId(audioUri) ?: return@runCatching false
            val baseName = resolveAudioBaseName(audioPath, audioUri)
            if (baseName.isBlank()) return@runCatching false
            val targetName = "$baseName.$ext"
            if (!overwrite && safSiblingExists(context, treeUri, parentDocId, targetName)) return@runCatching false
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            val createdUri = DocumentsContract.createDocument(context.contentResolver, parentDocUri, "text/plain", targetName)
                ?: return@runCatching false
            context.contentResolver.openOutputStream(createdUri, "wt")?.use { it.write(rawContent.toByteArray(Charsets.UTF_8)) }
                ?: return@runCatching false
            true
        }.getOrDefault(false)
        if (wroteSaf) return true
    }

    if (audioPath.isBlank()) return false
    return runCatching {
        val audioFile = File(audioPath)
        val parentDir = audioFile.parentFile ?: return false
        val baseName = audioFile.nameWithoutExtension
        if (baseName.isBlank() || !parentDir.exists() || !parentDir.canWrite()) return false
        val targetFile = File(parentDir, "$baseName.$ext")
        if (!overwrite && targetFile.exists()) return false
        targetFile.writeText(rawContent, Charsets.UTF_8)
        true
    }.onFailure { PDLog.w(PDLog.UI, "SIDECAR_WRITE_ERR", "path=$audioPath err=${it.message}") }.getOrDefault(false)
}

private fun querySidecarBatchViaMediaStore(
    context: Context,
    audioPath: String,
    baseName: String,
    extensions: List<String>,
): Pair<String, Pair<String, String>>? = runCatching {
    val parentPath = File(audioPath).parent?.trimEnd('/') ?: return null
    val targetNames = extensions.map { "$baseName.$it" }
    val uri = MediaStore.Files.getContentUri("external")
    val projection = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.Files.FileColumns.DATA)
    val selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} IN (${targetNames.joinToString(",") { "?" }}) COLLATE NOCASE"
    val matchesByExt = HashMap<String, Pair<Long, String>>()
    context.contentResolver.query(uri, projection, selection, targetNames.toTypedArray(), null)?.use { cursor ->
        val idCol = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
        val nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
        val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
        while (cursor.moveToNext()) {
            val id = if (idCol >= 0) cursor.getLong(idCol) else continue
            val name = if (nameCol >= 0) cursor.getString(nameCol) ?: continue else continue
            val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
            if ((dataPath != null) && (File(dataPath).parent?.trimEnd('/') == parentPath)) {
                val lowerName = name.lowercase(Locale.ROOT)
                val matchedExt = extensions.firstOrNull { lowerName.endsWith(".${it.lowercase(Locale.ROOT)}") }
                if ((matchedExt != null) && !matchesByExt.containsKey(matchedExt)) matchesByExt[matchedExt] = id to name
            }
        }
    }
    for (ext in extensions) {
        val found = matchesByExt[ext] ?: continue
        val text = readStreamText(context, ContentUris.withAppendedId(uri, found.first))
        if (!text.isNullOrBlank()) return ext to (found.second to text)
    }
    null
}.getOrNull()

private fun findSafSidecarBatch(
    context: Context,
    contentUriString: String,
    audioPath: String,
    extensions: List<String>,
): Pair<String, Pair<String, String>>? {
    if (!contentUriString.contains("/tree/")) return null
    val audioUri = runCatching { contentUriString.toUri() }.getOrNull() ?: return null
    val (treeUri, parentDocId) = resolveSafParentTreeAndDocId(audioUri) ?: return null
    val baseName = resolveAudioBaseName(audioPath, audioUri)
    if (baseName.isBlank()) return null

    val targetMap = extensions.associateBy { "$baseName.$it".lowercase(Locale.ROOT) }
    val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
    )
    fun scanDir(dirDocId: String): Pair<Map<String, Pair<String, String>>, String?> {
        val found = HashMap<String, Pair<String, String>>()
        var lyricsSubDirId: String? = null
        val childrenUri = runCatching { DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId) }.getOrNull()
            ?: return found to null
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                if ((idCol < 0) || (nameCol < 0)) return@use
                while (cursor.moveToNext()) {
                    val id = cursor.getString(idCol) ?: continue
                    val name = cursor.getString(nameCol) ?: continue
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (name.equals("lyrics", ignoreCase = true)) lyricsSubDirId = id
                        continue
                    }
                    val matchedExt = targetMap[name.lowercase(Locale.ROOT)]
                    if ((matchedExt != null) && !found.containsKey(matchedExt)) found[matchedExt] = id to name
                }
            }
        }
        return found to lyricsSubDirId
    }

    val (directMatches, lyricsSubDirId) = scanDir(parentDocId)
    val subMatches = if ((directMatches.size < extensions.size) && !lyricsSubDirId.isNullOrBlank()) scanDir(lyricsSubDirId).first else emptyMap()
    for (ext in extensions) {
        val match = directMatches[ext] ?: subMatches[ext] ?: continue
        val text = readStreamText(context, DocumentsContract.buildDocumentUriUsingTree(treeUri, match.first))
        if (!text.isNullOrBlank()) return ext to (match.second to text)
    }
    return null
}

private fun resolveSafParentTreeAndDocId(audioUri: Uri): Pair<Uri, String>? {
    val authority = audioUri.authority ?: return null
    val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(audioUri) }.getOrNull() ?: return null
    val docId = runCatching { DocumentsContract.getDocumentId(audioUri) }.getOrNull() ?: return null
    val treeUri = DocumentsContract.buildTreeDocumentUri(authority, treeDocId)
    val parentDocId = when {
        docId.contains('/') -> docId.substringBeforeLast('/')
        docId.contains(':') -> docId.substringBefore(':') + ":"
        else -> treeDocId
    }
    return treeUri to parentDocId
}

private fun resolveAudioBaseName(audioPath: String, audioUri: Uri): String {
    if (audioPath.isNotBlank()) File(audioPath).nameWithoutExtension.takeIf { it.isNotBlank() }?.let { return it }
    val docId = runCatching { DocumentsContract.getDocumentId(audioUri) }.getOrNull().orEmpty()
    val fileName = docId.substringAfterLast('/').substringAfterLast(':')
    return fileName.substringBeforeLast('.', fileName)
}

private fun readSmallTextFile(file: File): String? = runCatching {
    if (!file.exists() || !file.isFile || !file.canRead()) return null
    val len = file.length()
    if ((len <= 0L) || (len > MAX_LYRICS_FILE_BYTES)) return null
    EmbeddedLyricsExtractor.decodeTextBytes(file.readBytes())
}.getOrNull()

private fun readStreamText(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < MAX_LYRICS_FILE_BYTES) {
            val n = stream.read(buf, 0, minOf(buf.size, MAX_LYRICS_FILE_BYTES - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        EmbeddedLyricsExtractor.decodeTextBytes(out.toByteArray())
    }
}.getOrNull()

private fun extractFromAndroidQuery(context: Context, query: LyricsTrackQuery): LyricDocument? {
    val trackUri = when {
        query.contentUriString.isNotBlank() -> query.contentUriString.toUri()
        query.songId > 0L -> ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, query.songId)
        else -> Uri.EMPTY
    }
    return EmbeddedLyricsExtractor.extract(
        context,
        Song(id = query.songId, title = query.title, artist = query.artist, album = query.album, duration = query.durationMs, contentUri = trackUri, path = query.path),
    )
}

private fun safSiblingExists(context: Context, treeUri: Uri, parentDocId: String, targetName: String): Boolean {
    val childrenUri = runCatching { DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId) }.getOrNull() ?: return false
    return runCatching {
        context.contentResolver.query(childrenUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            if (nameCol < 0) return@use false
            while (cursor.moveToNext()) if (cursor.getString(nameCol)?.equals(targetName, ignoreCase = true) == true) return@use true
            false
        } ?: false
    }.getOrDefault(false)
}
