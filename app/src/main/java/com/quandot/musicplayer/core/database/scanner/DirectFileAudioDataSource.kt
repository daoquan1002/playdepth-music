/** DirectFileAudioDataSource — Storage Access Framework (`DocumentsContract`) audio discovery. */
package com.quandot.musicplayer.core.database.scanner

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

import com.quandot.musicplayer.core.database.lyrics.LyricsSidecarMatcher

// ═══ Constants ═══
private const val MAX_VISITED_DIRS_PER_ROOT = 12_000
private const val TIMESTAMP_SECONDS_CEILING = 10_000_000_000L
private val SYSTEM_SKIP_DIR_NAMES = setOf(
    "android",
    "lost.dir",
    "system volume information",
    ".thumbnails",
    ".trash",
    ".trashed",
    "\$recycle.bin"
)
private val SUPPORTED_SAF_AUDIO_MIMES = setOf(
    "audio/mpeg", "audio/mp3", "audio/flac", "audio/x-flac",
    "audio/wav", "audio/x-wav", "audio/wave",
    "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/aacp",
    "audio/ogg", "audio/opus", "audio/alac", "audio/x-alac",
    "audio/ape", "audio/x-ape", "audio/x-wavpack", "audio/wavpack",
    "audio/dsf", "audio/x-dsf", "audio/dff", "audio/x-dff",
    "audio/aiff", "audio/x-aiff", "audio/x-ms-wma"
)

// ═══ Result Contract ═══
data class SafTraversalResult(
    val candidates: List<ScannedFileCandidate>,
    val anyTreeAccessible: Boolean,
    val allTreesFullyAccessible: Boolean = anyTreeAccessible,
    val failedRoots: Set<String> = emptySet(),
    val playlistCandidates: List<ScannedPlaylistCandidate> = emptyList(),
    val lyricsCandidates: List<ScannedLyricsCandidate> = emptyList(),
)

// ═══ SAF Data Source ═══
class DirectFileAudioDataSource(private val context: Context) {

    /**
     * Traverses persisted Storage Access Framework (SAF) document trees. Tracks whether at least
     * one configured tree root was readable, plus any inaccessible roots/subdirectories so callers
     * never prune tracks belonging to temporarily detached SD cards or revoked USB OTG folders.
     */
    suspend fun traverseSafTrees(safTreeUris: Set<String>): SafTraversalResult {
        if (safTreeUris.isEmpty()) {
            return SafTraversalResult(
                candidates = emptyList(),
                anyTreeAccessible = true,
                allTreesFullyAccessible = true
            )
        }
        val results = ArrayList<ScannedFileCandidate>(256)
        val playlistResults = ArrayList<ScannedPlaylistCandidate>(16)
        val lyricsResults = ArrayList<ScannedLyricsCandidate>(64)
        val failedRoots = HashSet<String>()
        var anyAccessible = false
        var allFullyAccessible = true
        for (rawTreeUri in safTreeUris) {
            currentCoroutineContext().ensureActive()
            val treeUri = runCatching { rawTreeUri.toUri() }.getOrNull() ?: run {
                allFullyAccessible = false
                continue
            }
            val treeOutcome = traverseSafTree(
                treeUri = treeUri,
                out = results,
                outPlaylists = playlistResults,
                outLyrics = lyricsResults,
                failedRoots = failedRoots,
            )
            if (treeOutcome.rootReadable) anyAccessible = true
            if (!treeOutcome.fullyAccessible) allFullyAccessible = false
        }
        return SafTraversalResult(
            candidates = results,
            anyTreeAccessible = anyAccessible,
            allTreesFullyAccessible = allFullyAccessible,
            failedRoots = failedRoots,
            playlistCandidates = playlistResults,
            lyricsCandidates = lyricsResults,
        )
    }

    private data class TreeOutcome(val rootReadable: Boolean, val fullyAccessible: Boolean)

    // ═══ SAF DocumentsContract Traversal ═══
    private suspend fun traverseSafTree(
        treeUri: Uri,
        out: MutableList<ScannedFileCandidate>,
        outPlaylists: MutableList<ScannedPlaylistCandidate>,
        outLyrics: MutableList<ScannedLyricsCandidate>,
        failedRoots: MutableSet<String>
    ): TreeOutcome {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: run {
                failedRoots.add("saf://$treeUri")
                return TreeOutcome(rootReadable = false, fullyAccessible = false)
            }
        val stack = ArrayDeque<Pair<String, Boolean>>()
        val visitedDocIds = HashSet<String>()
        visitedDocIds.add(rootDocId)
        val rootInLyrics = resolveDocumentIdToFilePath(rootDocId)
            ?.substringAfterLast('/')
            ?.equals("lyrics", ignoreCase = true) == true
        stack.addLast(rootDocId to rootInLyrics)

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        var rootReadable = false
        var fullyAccessible = true
        var visitedDirs = 0
        while (stack.isNotEmpty() && visitedDirs < MAX_VISITED_DIRS_PER_ROOT) {
            currentCoroutineContext().ensureActive()
            val (currentDocId, inLyricsBranch) = stack.removeFirst()
            visitedDirs++

            val childrenUri = runCatching {
                DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, currentDocId)
            }.getOrNull() ?: run {
                fullyAccessible = false
                resolveDocumentIdToFilePath(currentDocId)?.let(failedRoots::add)
                continue
            }

            try {
                val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
                if (cursor == null) {
                    fullyAccessible = false
                    if (currentDocId == rootDocId) {
                        resolveDocumentIdToFilePath(rootDocId)?.let(failedRoots::add)
                        failedRoots.add("saf://$treeUri")
                    } else {
                        resolveDocumentIdToFilePath(currentDocId)?.let(failedRoots::add)
                    }
                    continue
                }
                val currentParentPath = resolveDocumentIdToFilePath(currentDocId).orEmpty()
                val parentDirKey = currentParentPath.ifBlank { "saf://$rootDocId|$currentDocId" }.lowercase(Locale.ROOT)
                val treeRootKey = treeUri.toString()

                cursor.use { c ->
                    if (currentDocId == rootDocId) rootReadable = true
                    val idCol = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val modCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                    while (c.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val docId = c.getString(idCol) ?: continue
                        val name = if (nameCol >= 0 && !c.isNull(nameCol)) c.getString(nameCol).orEmpty() else ""
                        val mime = if (mimeCol >= 0 && !c.isNull(mimeCol)) c.getString(mimeCol).orEmpty() else ""

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            val lower = name.lowercase(Locale.ROOT)
                            if (lower !in SYSTEM_SKIP_DIR_NAMES && visitedDocIds.add(docId)) {
                                stack.addLast(docId to (inLyricsBranch || (lower == "lyrics")))
                            }
                            continue
                        }

                        val mimeLower = mime.lowercase(Locale.ROOT)
                        val isAudio = isSupportedAudioName(name) || mimeLower in SUPPORTED_SAF_AUDIO_MIMES
                        val isM3u = !isAudio && (isSupportedM3uName(name) || mimeLower in SUPPORTED_M3U_MIMES)
                        val lyricsSplit = if (!isAudio && !isM3u) LyricsSidecarMatcher.stripLyricsExtension(name) else null
                        if (!isAudio && !isM3u && (lyricsSplit == null)) continue

                        val hasSize = sizeCol >= 0 && !c.isNull(sizeCol)
                        var size = if (hasSize) c.getLong(sizeCol) else 0L
                        val hasMod = modCol >= 0 && !c.isNull(modCol)
                        var modSec = if (hasMod) normalizeTimestampToSeconds(c.getLong(modCol)) else 0L

                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val resolvedFilePath = resolveDocumentIdToFilePath(docId).orEmpty()
                        if ((size <= 0L || modSec <= 0L) && resolvedFilePath.isNotBlank()) {
                            val localFile = File(resolvedFilePath)
                            runCatching {
                                if (localFile.exists() && localFile.isFile) {
                                    if (size <= 0L) size = localFile.length()
                                    if (modSec <= 0L) modSec = localFile.lastModified() / 1_000L
                                }
                            }
                        }
                        if (hasSize && size <= 0L) continue

                        val lookupKey = resolvedFilePath.ifBlank { "saf://$docUri" }
                        if (isM3u) {
                            if (size > MAX_M3U_FILE_BYTES) continue
                            outPlaylists.add(
                                ScannedPlaylistCandidate(
                                    lookupKey = lookupKey,
                                    path = resolvedFilePath,
                                    contentUri = docUri,
                                    displayName = name,
                                    fileSize = size,
                                    dateModifiedSec = modSec,
                                    dateAddedSec = modSec,
                                    sourceTier = ScanSourceTier.SAF_DOCUMENT,
                                ),
                            )
                            continue
                        }
                        if (lyricsSplit != null) {
                            if (size > MAX_LYRICS_SCAN_FILE_BYTES) continue
                            outLyrics.add(
                                ScannedLyricsCandidate(
                                    lookupKey = lookupKey.lowercase(Locale.ROOT),
                                    parentDirKey = parentDirKey,
                                    treeRootKey = treeRootKey,
                                    path = resolvedFilePath,
                                    contentUri = docUri,
                                    displayName = name,
                                    stemLower = lyricsSplit.first.lowercase(Locale.ROOT),
                                    extensionLower = lyricsSplit.second,
                                    inLyricsFolder = inLyricsBranch,
                                    fileSize = size,
                                    dateModifiedSec = modSec,
                                    sourceTier = ScanSourceTier.SAF_DOCUMENT,
                                ),
                            )
                            continue
                        }
                        out.add(
                            ScannedFileCandidate(
                                lookupKey = lookupKey,
                                path = resolvedFilePath,
                                contentUri = docUri,
                                mediaStoreId = null,
                                displayName = name,
                                fileSize = size,
                                dateModifiedSec = modSec,
                                dateAddedSec = modSec,
                                generationModified = 0L,
                                durationMs = 0L,
                                sourceTier = ScanSourceTier.SAF_DOCUMENT
                            )
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                fullyAccessible = false
                if (currentDocId == rootDocId) {
                    failedRoots.add("saf://$treeUri")
                }
                resolveDocumentIdToFilePath(currentDocId)?.let(failedRoots::add)
            }
        }
        if (stack.isNotEmpty()) {
            fullyAccessible = false
        }
        return TreeOutcome(rootReadable = rootReadable, fullyAccessible = fullyAccessible)
    }

    private fun normalizeTimestampToSeconds(rawTimestamp: Long): Long {
        if (rawTimestamp <= 0L) return 0L
        return if (rawTimestamp < TIMESTAMP_SECONDS_CEILING) rawTimestamp else rawTimestamp / 1_000L
    }

    private fun resolveDocumentIdToFilePath(docId: String): String? {
        val parts = docId.split(':', limit = 2)
        if (parts.size != 2) return null
        val volume = parts[0]
        val relative = parts[1].trim('/')
        val base = when {
            volume.equals("primary", ignoreCase = true) -> "/storage/emulated/0"
            volume.equals("home", ignoreCase = true) -> "/storage/emulated/0/Documents"
            volume.isNotBlank() -> "/storage/$volume"
            else -> return null
        }
        return normalizePathKey(if (relative.isEmpty()) base else "$base/$relative")
    }
}
