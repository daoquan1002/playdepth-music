/**
 * DirectFileAudioDataSource — Storage Access Framework (`DocumentsContract`) audio discovery.
 *
 * @remarks
 * Traverses user-granted SAF document trees (`ACTION_OPEN_DOCUMENT_TREE`) without requiring
 * `READ_MEDIA_AUDIO`, `READ_EXTERNAL_STORAGE`, or `MANAGE_EXTERNAL_STORAGE`. Captures all
 * audiophile formats ignored by Android's MediaScanner (`.dsf`, `.dff`, `.ape`, `.wv`, `.aiff`)
 * and respects user-selected folders even when they contain `.nomedia`, while isolating per-folder
 * `SecurityException`/`IOException` so ejected SD/USB volumes never abort the remaining trees.
 *
 * @see MediaStoreAudioDataSource
 * @see HybridLibraryScanner
 */
package com.quandot.musicplayer.core.database.scanner

// External SDK / Jetpack / third-party libraries
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// ═══ Constants ═══
private const val MAX_VISITED_DIRS_PER_ROOT = 12_000
private val SYSTEM_SKIP_DIR_NAMES = setOf(
    "android",
    "lost.dir",
    "system volume information",
    ".thumbnails",
    ".trash",
    ".trashed",
    "\$recycle.bin"
)

// ═══ Result Contract ═══
data class SafTraversalResult(
    val candidates: List<ScannedFileCandidate>,
    val anyTreeAccessible: Boolean
)

// ═══ SAF Data Source ═══
class DirectFileAudioDataSource(private val context: Context) {

    /**
     * Traverses persisted Storage Access Framework (SAF) document trees. Tracks whether at least
     * one configured tree root was readable so callers can distinguish an empty folder from a
     * temporarily detached SD card or USB OTG volume.
     */
    suspend fun traverseSafTrees(safTreeUris: Set<String>): SafTraversalResult {
        if (safTreeUris.isEmpty()) {
            return SafTraversalResult(candidates = emptyList(), anyTreeAccessible = true)
        }
        val results = ArrayList<ScannedFileCandidate>(256)
        var anyAccessible = false
        for (rawTreeUri in safTreeUris) {
            currentCoroutineContext().ensureActive()
            val treeUri = runCatching { rawTreeUri.toUri() }.getOrNull() ?: continue
            if (traverseSafTree(treeUri = treeUri, out = results)) {
                anyAccessible = true
            }
        }
        return SafTraversalResult(candidates = results, anyTreeAccessible = anyAccessible)
    }

    // ═══ SAF DocumentsContract Traversal ═══
    private suspend fun traverseSafTree(
        treeUri: Uri,
        out: MutableList<ScannedFileCandidate>
    ): Boolean {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return false
        val stack = ArrayDeque<String>()
        val visitedDocIds = HashSet<String>()
        visitedDocIds.add(rootDocId)
        stack.addLast(rootDocId)

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        var rootReadable = false
        var visitedDirs = 0
        while (stack.isNotEmpty() && visitedDirs < MAX_VISITED_DIRS_PER_ROOT) {
            currentCoroutineContext().ensureActive()
            val currentDocId = stack.removeFirst()
            visitedDirs++

            val childrenUri = runCatching {
                DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, currentDocId)
            }.getOrNull() ?: continue

            try {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    if (currentDocId == rootDocId) rootReadable = true
                    val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                    while (cursor.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val docId = cursor.getString(idCol) ?: continue
                        val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                        val mime = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            val lower = name.lowercase(Locale.ROOT)
                            if (lower !in SYSTEM_SKIP_DIR_NAMES && visitedDocIds.add(docId)) {
                                stack.addLast(docId)
                            }
                            continue
                        }

                        if (!isSupportedAudioName(name)) continue
                        val hasSize = sizeCol >= 0 && !cursor.isNull(sizeCol)
                        val size = if (hasSize) cursor.getLong(sizeCol) else 0L
                        if (hasSize && size <= 0L) continue

                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val resolvedFilePath = resolveDocumentIdToFilePath(docId).orEmpty()
                        val modSec = if (modCol >= 0) cursor.getLong(modCol) / 1_000L else 0L
                        val lookupKey = resolvedFilePath.ifBlank { "saf://$docUri" }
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
                // Skip inaccessible SAF directory without failing the rest of the scan
            }
        }
        return rootReadable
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
