/** AndroidLyricsSidecarIo — Android Storage Access Framework, MediaStore, and direct file sidecar I/O. */
package com.quandot.musicplayer.core.database.lyrics

import android.content.ContentUris
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

import com.quandot.musicplayer.core.audio.resolveDocumentTreeToFilePath
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PermissionHelper
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.database.scanner.isPathWithinFolders
import com.quandot.musicplayer.core.database.scanner.normalizePathKey
import com.quandot.musicplayer.core.network.lyrics.CachedLyricFormat
import com.quandot.musicplayer.core.network.lyrics.LrcLibDataSource
import com.quandot.musicplayer.core.network.lyrics.LyricsTrackQuery
import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository
import com.quandot.musicplayer.core.network.webdav.WebDavClient
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.isWebDavPath

// ═══ Android Repository Wiring & Connectivity ═══
internal fun buildAndroidRepository(appContext: Context): LyricsRepository {
    val sharedClient = LrcLibDataSource.defaultOkHttpClient()
    return LyricsRepository(
        cacheStore = LyricsCacheStore(File(appContext.filesDir, LYRICS_CACHE_DIR_NAME), persistDebounceMs = LYRICS_INDEX_PERSIST_DEBOUNCE_MS),
        lrcLibDataSource = LrcLibDataSource(client = sharedClient),
        sidecarReader = SidecarLyricsReader { query, ext ->
            findLocalSidecarSync(appContext, query, listOf(ext))?.second
        },
        embeddedReader = EmbeddedLyricsReader { query -> extractFromAndroidQuery(appContext, query) },
        sidecarWriter = SidecarLyricsWriter { query, rawContent, format ->
            writeAndroidSidecar(appContext, query.path, query.contentUriString, rawContent, format)
        },
        networkStatusProvider = { evaluateNetworkStatus(appContext) },
        sharedHttpClient = sharedClient,
        batchSidecarReader = { query, exts -> findAndroidExternalSidecarBatch(appContext, query, exts) },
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
internal suspend fun findAndroidExternalSidecarBatch(
    context: Context,
    query: LyricsTrackQuery,
    extensions: List<String>,
): Pair<String, Pair<String, String>>? {
    if (extensions.isEmpty()) return null
    if (isWebDavPath(query.contentUriString) || isWebDavPath(query.path)) {
        return findWebDavSidecarBatch(context, query, extensions)
    }
    return findLocalSidecarSync(context, query, extensions)
}

private fun findLocalSidecarSync(
    context: Context,
    query: LyricsTrackQuery,
    extensions: List<String>,
): Pair<String, Pair<String, String>>? {
    if (extensions.isEmpty()) return null
    val audioPath = query.path
    val contentUriString = query.contentUriString

    findIndexedLocalSidecarBatch(context, query, extensions)?.let { return it }

    if (contentUriString.isNotBlank()) {
        findSafSidecarBatch(context, contentUriString, audioPath, extensions)?.let { return it }
    }
    if (audioPath.isBlank()) return null

    findPersistedSafSidecarByPath(context, audioPath, extensions)?.let { return it }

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
        }
    }
    return querySidecarBatchViaMediaStore(context, audioPath, baseName, extensions)
}

private fun findIndexedLocalSidecarBatch(
    context: Context,
    query: LyricsTrackQuery,
    extensions: List<String>,
): Pair<String, Pair<String, String>>? {
    val audioUri = query.contentUriString.takeIf { it.isNotBlank() }?.let { runCatching { it.toUri() }.getOrNull() }
    val audioBaseOverride = if (query.path.isBlank() && (audioUri != null)) {
        resolveAudioBaseName(context, query.path, audioUri).takeIf { it.isNotBlank() }
    } else {
        null
    }
    val parentDirKeys = LyricsSidecarMatcher.resolveTrackParentDirKeys(query.path, query.contentUriString)
    val stemLower = audioBaseOverride?.lowercase(Locale.ROOT)
        ?: LyricsSidecarMatcher.resolveAudioStemLower(query.path, query.contentUriString)
    val normTitle = LyricsSidecarMatcher.normalizeToken(query.title)
    val candidates = runCatching {
        MusicDbHelper.getInstance(context).queryCandidateLyricsForTrack(
            parentDirKeys = parentDirKeys,
            stemLower = stemLower,
            normTrackTitle = normTitle,
        )
    }.getOrDefault(emptyList())
    if (candidates.isEmpty()) return null

    val ranked = LyricsSidecarMatcher.selectBestIndexedCandidates(
        trackPath = query.path,
        trackContentUriStr = query.contentUriString,
        trackTitle = query.title,
        trackArtist = query.artist,
        records = candidates,
        allowedExtensions = extensions,
        trackAudioBaseOverride = audioBaseOverride,
    )
    for (rec in ranked) {
        val text = rec.contentUriStr.takeIf { it.isNotBlank() }?.let { uriStr ->
            runCatching { readStreamText(context, uriStr.toUri()) }.getOrNull()
        } ?: rec.path.takeIf { it.isNotBlank() }?.let { path ->
            readSmallTextFile(File(path))
        }
        if (!text.isNullOrBlank()) {
            return rec.extLower to (rec.displayName to text)
        }
    }
    return null
}

private suspend fun findWebDavSidecarBatch(
    context: Context,
    query: LyricsTrackQuery,
    extensions: List<String>,
): Pair<String, Pair<String, String>>? {
    if (evaluateNetworkStatus(context) == NetworkStatus.NONE) return null
    val rawUri = query.contentUriString.takeIf(::isWebDavPath) ?: query.path.takeIf(::isWebDavPath) ?: return null
    val (accountId, remotePath) = WebDavUrlUtils.parseWebDavInternalUri(rawUri) ?: return null
    val (account, password) = WebDavAccountRepository.getInstance(context).getCredentials(accountId) ?: return null
    val treeRootKey = "webdav://$accountId"
    val parentDirKeys = LyricsSidecarMatcher.resolveTrackParentDirKeys(query.path, query.contentUriString)
    val stemLower = LyricsSidecarMatcher.resolveAudioStemLower(query.path, query.contentUriString)
    val normTitle = LyricsSidecarMatcher.normalizeToken(query.title)
    val indexed = runCatching {
        MusicDbHelper.getInstance(context).queryCandidateLyricsForTrack(
            parentDirKeys = parentDirKeys,
            stemLower = stemLower,
            normTrackTitle = normTitle,
            webDavTreeRootKey = treeRootKey,
        )
    }.getOrDefault(emptyList())

    return findWebDavSidecar(
        account = account,
        password = password,
        remotePath = remotePath,
        query = query,
        extensions = extensions,
        webDavClient = WebDavClient.shared,
        indexedCandidates = indexed,
    )
}

internal suspend fun findWebDavSidecar(
    account: WebDavAccount,
    password: String,
    remotePath: String,
    query: LyricsTrackQuery,
    extensions: List<String>,
    webDavClient: WebDavClient,
    indexedCandidates: List<IndexedLyricsRecord> = emptyList(),
): Pair<String, Pair<String, String>>? {
    if (indexedCandidates.isNotEmpty()) {
        val ranked = LyricsSidecarMatcher.selectBestIndexedCandidates(
            trackPath = query.path,
            trackContentUriStr = query.contentUriString,
            trackTitle = query.title,
            trackArtist = query.artist,
            records = indexedCandidates,
            allowedExtensions = extensions,
        )
        for (rec in ranked) {
            val targetRemote = WebDavUrlUtils.parseWebDavInternalUri(rec.contentUriStr)?.second
                ?: WebDavUrlUtils.parseWebDavInternalUri(rec.path)?.second
                ?: continue
            val text = fetchWebDavSidecarText(webDavClient, account, password, targetRemote)
            if (!text.isNullOrBlank()) return rec.extLower to (rec.displayName to text)
        }
    }

    val parentDir = WebDavUrlUtils.parentRemotePath(remotePath) ?: "/"
    val baseName = remotePath.substringAfterLast('/').substringBeforeLast('.', "")
    if (baseName.isBlank()) return null

    val targetMap = extensions.associateBy { "$baseName.$it".lowercase(Locale.ROOT) }
    val parentEntries = webDavClient.listDirectory(account, password, parentDir, forceRefresh = false)
        .getOrNull()?.first.orEmpty()
    val directMatches = HashMap<String, Pair<String, String>>()
    var lyricsSubDirRemote: String? = null
    for (entry in parentEntries) {
        if (entry.isDirectory) {
            if (entry.name.equals("lyrics", ignoreCase = true)) lyricsSubDirRemote = entry.remotePath
            continue
        }
        val matchedExt = targetMap[entry.name.lowercase(Locale.ROOT)] ?: continue
        if (!directMatches.containsKey(matchedExt)) directMatches[matchedExt] = entry.remotePath to entry.name
    }

    val subMatches = if ((directMatches.size < extensions.size) && !lyricsSubDirRemote.isNullOrBlank()) {
        val subEntries = webDavClient.listDirectory(account, password, lyricsSubDirRemote, forceRefresh = false)
            .getOrNull()?.first.orEmpty()
        HashMap<String, Pair<String, String>>().apply {
            for (entry in subEntries) {
                if (entry.isDirectory) continue
                val matchedExt = targetMap[entry.name.lowercase(Locale.ROOT)] ?: continue
                if (!containsKey(matchedExt)) put(matchedExt, entry.remotePath to entry.name)
            }
        }
    } else {
        emptyMap()
    }

    for (ext in extensions) {
        val match = directMatches[ext] ?: subMatches[ext] ?: continue
        val text = fetchWebDavSidecarText(webDavClient, account, password, match.first)
        if (!text.isNullOrBlank()) return ext to (match.second to text)
    }
    return null
}

private fun fetchWebDavSidecarText(
    webDavClient: WebDavClient,
    account: WebDavAccount,
    password: String,
    remotePath: String,
): String? {
    val bytes = webDavClient.fetchBytesBlocking(account, password, remotePath, MAX_LYRICS_FILE_BYTES) ?: return null
    if (bytes.isEmpty()) return null
    return EmbeddedLyricsExtractor.decodeTextBytes(bytes)
}

private fun findPersistedSafSidecarByPath(
    context: Context,
    audioPath: String,
    extensions: List<String>,
): Pair<String, Pair<String, String>>? {
    val normAudioPath = normalizePathKey(audioPath)
    if (normAudioPath.isBlank()) return null
    val safTreeUris = PermissionHelper.getPersistedSafTreeUris(context)
    for (treeUriStr in safTreeUris) {
        val treeUri = runCatching { treeUriStr.toUri() }.getOrNull() ?: continue
        val treeRootPath = resolveDocumentTreeToFilePath(treeUri)?.let(::normalizePathKey) ?: continue
        if (!isPathWithinFolders(normAudioPath, listOf(treeRootPath))) continue
        val rel = normAudioPath.substring(treeRootPath.length).trimStart('/')
        if (rel.isBlank()) continue
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: continue
        val audioDocId = if (treeDocId.endsWith(':')) "$treeDocId$rel" else "$treeDocId/$rel"
        val derivedAudioUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, audioDocId)
        findSafSidecarBatch(context, derivedAudioUri.toString(), audioPath, extensions)?.let { return it }
    }
    return null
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
            val baseName = resolveAudioBaseName(context, audioPath, audioUri)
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
    val parentPath = normalizePathKey(File(audioPath).parent.orEmpty())
    if (parentPath.isBlank()) return@runCatching null
    val lyricsSubPath = "$parentPath/lyrics"
    val targetNames = extensions.map { "$baseName.$it" }
    val volumeUris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching { MediaStore.getExternalVolumeNames(context) }.getOrNull()
            ?.mapNotNull { runCatching { MediaStore.Files.getContentUri(it) }.getOrNull() }
            ?.ifEmpty { listOf(MediaStore.Files.getContentUri("external")) }
            ?: listOf(MediaStore.Files.getContentUri("external"))
    } else {
        listOf(MediaStore.Files.getContentUri("external"))
    }
    val coreProjection = arrayOf(
        MediaStore.Files.FileColumns._ID,
        MediaStore.Files.FileColumns.DISPLAY_NAME,
        MediaStore.Files.FileColumns.DATA,
    )
    val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        coreProjection + arrayOf(
            MediaStore.Files.FileColumns.RELATIVE_PATH,
            MediaStore.Files.FileColumns.VOLUME_NAME,
        )
    } else {
        coreProjection
    }
    val selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} IN (${targetNames.joinToString(",") { "?" }}) COLLATE NOCASE"
    val primaryRoot = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrDefault("/storage/emulated/0")
        .let(::normalizePathKey)
    val directMatches = HashMap<String, Pair<Uri, String>>()
    val subMatches = HashMap<String, Pair<Uri, String>>()

    for (filesUri in volumeUris) {
        val cursor = runCatching {
            context.contentResolver.query(filesUri, projection, selection, targetNames.toTypedArray(), null)
        }.getOrNull() ?: runCatching {
            context.contentResolver.query(filesUri, coreProjection, selection, targetNames.toTypedArray(), null)
        }.getOrNull() ?: continue

        cursor.use { c ->
            val idCol = c.getColumnIndex(MediaStore.Files.FileColumns._ID)
            val nameCol = c.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
            val dataCol = c.getColumnIndex(MediaStore.Files.FileColumns.DATA)
            val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH) else -1
            val volCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.getColumnIndex(MediaStore.Files.FileColumns.VOLUME_NAME) else -1
            while (c.moveToNext()) {
                val id = if (idCol >= 0) c.getLong(idCol) else continue
                val name = if (nameCol >= 0) c.getString(nameCol) ?: continue else continue
                val rawData = if (dataCol >= 0) c.getString(dataCol) else null
                val resolvedParent = resolveMediaStoreParentDir(
                    rawDataPath = rawData,
                    relativePath = if (relCol >= 0) c.getString(relCol) else null,
                    volumeName = if (volCol >= 0) c.getString(volCol) else null,
                    primaryRoot = primaryRoot,
                ) ?: continue

                val isDirect = resolvedParent.equals(parentPath, ignoreCase = true)
                val isSub = !isDirect && resolvedParent.equals(lyricsSubPath, ignoreCase = true)
                if (!isDirect && !isSub) continue

                val lowerName = name.lowercase(Locale.ROOT)
                val matchedExt = extensions.firstOrNull { lowerName.endsWith(".${it.lowercase(Locale.ROOT)}") } ?: continue
                val fileUri = ContentUris.withAppendedId(filesUri, id)
                if (isDirect) {
                    if (!directMatches.containsKey(matchedExt)) directMatches[matchedExt] = fileUri to name
                } else {
                    if (!subMatches.containsKey(matchedExt)) subMatches[matchedExt] = fileUri to name
                }
            }
        }
    }
    for (ext in extensions) {
        val found = directMatches[ext] ?: subMatches[ext] ?: continue
        val text = readStreamText(context, found.first)
        if (!text.isNullOrBlank()) return ext to (found.second to text)
    }
    null
}.getOrNull()

private fun resolveMediaStoreParentDir(
    rawDataPath: String?,
    relativePath: String?,
    volumeName: String?,
    primaryRoot: String,
): String? {
    if (!rawDataPath.isNullOrBlank()) {
        val norm = normalizePathKey(rawDataPath)
        val normalized = if (norm.startsWith("/mnt/media_rw/")) {
            val after = norm.removePrefix("/mnt/media_rw/")
            val uuid = after.substringBefore('/')
            val rel = after.substringAfter('/', "")
            val pubRoot = "/storage/$uuid"
            if (rel.isEmpty()) pubRoot else "$pubRoot/$rel"
        } else {
            norm
        }
        return File(normalized).parent?.let(::normalizePathKey)
    }
    val rel = relativePath?.let(::normalizePathKey)?.trim('/') ?: return null
    val root = when {
        volumeName.isNullOrBlank() || volumeName.equals("external_primary", ignoreCase = true) -> primaryRoot
        else -> "/storage/$volumeName"
    }
    return if (rel.isEmpty()) root else "$root/$rel"
}

private fun findSafSidecarBatch(
    context: Context,
    contentUriString: String,
    audioPath: String,
    extensions: List<String>,
): Pair<String, Pair<String, String>>? {
    if (!contentUriString.contains("/tree/")) return null
    val audioUri = runCatching { contentUriString.toUri() }.getOrNull() ?: return null
    val (treeUri, parentDocId) = resolveSafParentTreeAndDocId(audioUri) ?: return null
    val baseName = resolveAudioBaseName(context, audioPath, audioUri)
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

private fun resolveAudioBaseName(context: Context, audioPath: String, audioUri: Uri): String {
    if (audioPath.isNotBlank()) File(audioPath).nameWithoutExtension.takeIf { it.isNotBlank() }?.let { return it }
    val docId = runCatching { DocumentsContract.getDocumentId(audioUri) }.getOrNull().orEmpty()
    val docSegment = docId.substringAfterLast('/').substringAfterLast(':')
    if (docSegment.contains('.')) {
        val stem = docSegment.substringBeforeLast('.')
        if (stem.isNotBlank()) return stem
    }
    val displayName = runCatching {
        context.contentResolver.query(audioUri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim() else null
        }
    }.getOrNull().orEmpty()
    if (displayName.isNotBlank()) {
        return displayName.substringBeforeLast('.', displayName)
    }
    return docSegment.substringBeforeLast('.', docSegment)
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

internal fun readBoundedImportLyricsText(context: Context, uri: Uri): Pair<String?, String?> = runCatching {
    var displayName: String? = null
    var reportedSize = -1L
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val nameCol = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeCol = c.getColumnIndex(OpenableColumns.SIZE)
            if ((nameCol >= 0) && !c.isNull(nameCol)) displayName = c.getString(nameCol)?.trim()
            if ((sizeCol >= 0) && !c.isNull(sizeCol)) reportedSize = c.getLong(sizeCol)
        }
    }
    if (reportedSize > MAX_LYRICS_FILE_BYTES) return@runCatching displayName to null

    val text = context.contentResolver.openInputStream(uri)?.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > MAX_LYRICS_FILE_BYTES) return@use null
            out.write(buf, 0, n)
        }
        EmbeddedLyricsExtractor.decodeTextBytes(out.toByteArray())
    }
    displayName to text
}.getOrDefault(null to null)

private fun extractFromAndroidQuery(context: Context, query: LyricsTrackQuery): LyricDocument? {
    if (isWebDavPath(query.contentUriString) || isWebDavPath(query.path)) return null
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
