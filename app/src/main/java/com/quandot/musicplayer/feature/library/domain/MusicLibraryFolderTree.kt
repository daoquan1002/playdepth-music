/**
 * MusicLibraryFolderTree — Storage volume discovery, SD card/USB OTG path resolution, directory tree sorting, and breadcrumbs.
 *
 * @remarks
 * Discovers mounted internal, SD card, and USB OTG drives ([buildStorageVolumes]) via StorageManager and file path probing.
 * Indexes nested folder trees ([buildDirectoryLevel]) and parses breadcrumb trail segments ([buildBreadcrumbs])
 * for local file system navigation.
 *
 * @see MusicLibraryFoldersTab
 * @see FolderListComponents
 */
package com.quandot.musicplayer.feature.library.domain

// External SDK / Jetpack / third-party libraries
import android.content.Context
import android.os.Build
import android.os.storage.StorageManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.io.File

// Internal modules
import com.quandot.musicplayer.R

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.NATURAL_TEXT_COMPARATOR
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.extractSongFileName
import com.quandot.musicplayer.core.model.isWebDav
import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.feature.library.ui.localizedLabel

// ═══ Sort Modes & Volume Models ═══

internal enum class FileBrowserSortMode {
    DEFAULT,
    NAME_AZ,
    NAME_ZA,
    FILE_NAME_AZ,
    DATE_ADDED,
    DURATION,
    FILE_SIZE,
}

@Composable
internal fun FileBrowserSortMode.localizedLabel(): String = when (this) {
    FileBrowserSortMode.DEFAULT -> stringResource(R.string.common_sort_default)
    FileBrowserSortMode.NAME_AZ -> stringResource(R.string.common_sort_name_az)
    FileBrowserSortMode.NAME_ZA -> stringResource(R.string.common_sort_name_za)
    FileBrowserSortMode.FILE_NAME_AZ -> stringResource(R.string.sort_option_file_name_az)
    FileBrowserSortMode.DATE_ADDED -> stringResource(R.string.sort_option_date_added)
    FileBrowserSortMode.DURATION -> stringResource(R.string.sort_option_duration)
    FileBrowserSortMode.FILE_SIZE -> stringResource(R.string.sort_option_file_size)
}

internal enum class StorageVolumeType {
    INTERNAL,
    SD_CARD,
    EXTERNAL_USB,
}

internal data class StorageVolumeNode(
    val rootPath: String,
    val displayName: String,
    val type: StorageVolumeType,
    val folderCount: Int,
    val songCount: Int,
)

internal data class DirectoryTreeNode(
    val name: String,
    val path: String,
    val subFolderCount: Int,
    val directSongCount: Int,
    val totalSongCount: Int,
    val latestDateAdded: Long = 0L,
    val totalDurationMs: Long = 0L,
    val totalSizeBytes: Long = 0L,
)

internal data class DirectoryLevelContent(
    val subDirectories: List<DirectoryTreeNode>,
    val directSongs: List<Song>,
)

internal data class BreadcrumbSegment(
    val label: String,
    val path: String,
)

// ═══ Storage Root Resolution ═══

private fun normalizeDirectoryPath(rawPath: String): String =
    rawPath.replace('\\', '/').trimEnd('/').ifBlank { "/" }

private fun resolveStorageRoot(dirPath: String): Triple<String, String, StorageVolumeType> {
    val norm = normalizeDirectoryPath(dirPath)
    return when {
        norm.startsWith("/storage/emulated/") -> {
            val userSeg = norm.removePrefix("/storage/emulated/").substringBefore('/').ifBlank { "0" }
            Triple("/storage/emulated/$userSeg", "", StorageVolumeType.INTERNAL)
        }
        norm == "/sdcard" || norm.startsWith("/sdcard/") -> {
            Triple("/sdcard", "", StorageVolumeType.INTERNAL)
        }
        norm.startsWith("/storage/") -> {
            val volId = norm.removePrefix("/storage/").substringBefore('/')
            if (volId.equals("self", ignoreCase = true) || volId.isBlank()) {
                Triple("/storage/self", "self", StorageVolumeType.INTERNAL)
            } else {
                val isUsb = volId.contains("usb", ignoreCase = true) ||
                    volId.contains("otg", ignoreCase = true) ||
                    norm.startsWith("/mnt/media_rw/")
                Triple(
                    "/storage/$volId",
                    volId,
                    if (isUsb) StorageVolumeType.EXTERNAL_USB else StorageVolumeType.SD_CARD,
                )
            }
        }
        norm.startsWith("/mnt/media_rw/") -> {
            val volId = norm.removePrefix("/mnt/media_rw/").substringBefore('/')
            Triple("/mnt/media_rw/$volId", volId, StorageVolumeType.EXTERNAL_USB)
        }
        norm.startsWith("/mnt/") -> {
            val volId = norm.removePrefix("/mnt/").substringBefore('/')
            Triple("/mnt/$volId", volId, StorageVolumeType.EXTERNAL_USB)
        }
        else -> {
            val firstSeg = norm.removePrefix("/").substringBefore('/').ifBlank { "storage" }
            Triple("/$firstSeg", firstSeg, StorageVolumeType.EXTERNAL_USB)
        }
    }
}

private fun isUsbVolumeDescription(desc: String, rawPath: String): Boolean {
    if (rawPath.startsWith("/mnt/media_rw/") ||
        rawPath.contains("usb", ignoreCase = true) ||
        rawPath.contains("otg", ignoreCase = true)
    ) {
        return true
    }
    return desc.contains("usb", ignoreCase = true) ||
        desc.contains("otg", ignoreCase = true) ||
        desc.contains("drive", ignoreCase = true) ||
        desc.contains("flash", ignoreCase = true) ||
        desc.contains("external", ignoreCase = true) ||
        desc.contains("ngoài", ignoreCase = true)
}

// ═══ Storage Volume Scanner ═══

internal fun buildStorageVolumes(
    context: Context,
    songs: List<Song>,
    folders: List<Folder>,
    internalLabel: String,
    externalLabel: String,
    sdCardLabel: String,
): List<StorageVolumeNode> {
    data class Acc(
        val rootPath: String,
        val rawId: String,
        var type: StorageVolumeType,
        var customDescription: String? = null,
        val folderPaths: HashSet<String> = HashSet(),
        var songCount: Int = 0,
    )

    val map = LinkedHashMap<String, Acc>()
    val aliasToCanonicalRoot = HashMap<String, String>()

    // 1. Discover all mounted storage volumes (Internal, SD Card, USB OTG drives) via StorageManager
    runCatching {
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        if (sm != null) {
            for (vol in sm.storageVolumes) {
                val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    vol.directory
                } else {
                    runCatching {
                        val getPath = vol.javaClass.getMethod("getPath")
                        (getPath.invoke(vol) as? String)?.let { File(it) }
                    }.getOrNull()
                }
                val rawPathStr = dir?.absolutePath?.takeIf { it.isNotBlank() } ?: continue
                val normRaw = normalizeDirectoryPath(rawPathStr)
                val uuid = vol.uuid?.trim().orEmpty()
                val desc = runCatching { vol.getDescription(context) }.getOrNull().orEmpty()
                val isUsb = !vol.isPrimary && vol.isRemovable && isUsbVolumeDescription(desc, normRaw)
                val type = when {
                    vol.isPrimary || !vol.isRemovable -> StorageVolumeType.INTERNAL
                    isUsb -> StorageVolumeType.EXTERNAL_USB
                    else -> StorageVolumeType.SD_CARD
                }

                val canonicalRoot = if (normRaw.startsWith("/mnt/media_rw/") && uuid.isNotBlank()) {
                    val publicDir = File("/storage/$uuid")
                    if (publicDir.exists()) "/storage/$uuid" else normRaw
                } else {
                    normRaw
                }

                val rawId = uuid.ifBlank { canonicalRoot.substringAfterLast('/') }
                aliasToCanonicalRoot[normRaw] = canonicalRoot
                aliasToCanonicalRoot[canonicalRoot] = canonicalRoot
                if (uuid.isNotBlank()) {
                    aliasToCanonicalRoot["/storage/$uuid"] = canonicalRoot
                    aliasToCanonicalRoot["/mnt/media_rw/$uuid"] = canonicalRoot
                }

                map.getOrPut(canonicalRoot) {
                    Acc(
                        rootPath = canonicalRoot,
                        rawId = rawId,
                        type = type,
                        customDescription = desc.takeIf { it.isNotBlank() },
                    )
                }
            }
        }
    }

    // 2. Probe context.getExternalFilesDirs(null) to catch secondary SD / OTG mount points
    runCatching {
        for (extDir in context.getExternalFilesDirs(null)) {
            val abs = extDir?.absolutePath ?: continue
            val rootPath = normalizeDirectoryPath(abs.substringBefore("/Android/"))
            val canonical = aliasToCanonicalRoot[rootPath] ?: rootPath
            if (canonical.isNotBlank() && !map.containsKey(canonical)) {
                val (resolvedRoot, rawId, type) = resolveStorageRoot(canonical)
                aliasToCanonicalRoot[rootPath] = resolvedRoot
                map.getOrPut(resolvedRoot) { Acc(resolvedRoot, rawId, type) }
            }
        }
    }

    fun resolveBucketForDirectory(normDir: String): Acc {
        for ((aliasRoot, canonicalRoot) in aliasToCanonicalRoot) {
            if (normDir == aliasRoot || normDir.startsWith("$aliasRoot/")) {
                map[canonicalRoot]?.let { return it }
            }
        }
        val matchedKey = map.keys.firstOrNull { root ->
            normDir == root || normDir.startsWith("$root/")
        }
        if (matchedKey != null) {
            return map[matchedKey]!!
        }
        val (rootPath, rawId, type) = resolveStorageRoot(normDir)
        val canonical = aliasToCanonicalRoot[rootPath] ?: rootPath
        return map.getOrPut(canonical) { Acc(canonical, rawId, type) }
    }

    // 3. Aggregate library tracks & folders into their respective storage volume roots
    if (songs.isNotEmpty()) {
        for (song in songs) {
            if (song.isWebDav()) continue
            val slashIdx = song.path.lastIndexOf('/')
            val parent = if (slashIdx > 0) song.path.substring(0, slashIdx) else "/storage/emulated/0"
            val normParent = normalizeDirectoryPath(parent)
            val acc = resolveBucketForDirectory(normParent)
            acc.folderPaths.add(normParent)
            acc.songCount++
        }
    } else {
        for (folder in folders) {
            if (isWebDavPath(folder.path)) continue
            val normFolder = normalizeDirectoryPath(folder.path)
            val acc = resolveBucketForDirectory(normFolder)
            acc.folderPaths.add(normFolder)
            acc.songCount += folder.songCount
        }
    }

    return map.values.map { acc ->
        val displayName = when (acc.type) {
            StorageVolumeType.INTERNAL -> internalLabel
            StorageVolumeType.SD_CARD -> sdCardLabel
            StorageVolumeType.EXTERNAL_USB -> {
                val custom = acc.customDescription
                if (!custom.isNullOrBlank() && !custom.equals(sdCardLabel, ignoreCase = true)) {
                    custom
                } else {
                    externalLabel
                }
            }
        }
        StorageVolumeNode(
            rootPath = acc.rootPath,
            displayName = displayName,
            type = acc.type,
            folderCount = acc.folderPaths.size,
            songCount = acc.songCount,
        )
    }.sortedWith(
        compareBy<StorageVolumeNode> {
            when (it.type) {
                StorageVolumeType.INTERNAL -> 0
                StorageVolumeType.SD_CARD -> 1
                StorageVolumeType.EXTERNAL_USB -> 2
            }
        }.thenBy(NATURAL_TEXT_COMPARATOR) { it.displayName },
    )
}

// ═══ Directory Tree Builder & Search ═══

private data class DirectoryAcc(
    val name: String,
    val path: String,
    val immediateSubDirs: HashSet<String> = HashSet(),
    var directSongCount: Int = 0,
    var totalSongCount: Int = 0,
    var latestDateAdded: Long = 0L,
    var totalDurationMs: Long = 0L,
    var totalSizeBytes: Long = 0L,
)

internal fun buildDirectoryLevel(
    currentPath: String,
    songs: List<Song>,
    folders: List<Folder>,
    sortMode: FileBrowserSortMode = FileBrowserSortMode.DEFAULT,
): DirectoryLevelContent {
    val normCurrent = normalizeDirectoryPath(currentPath)
    val prefix = if (normCurrent == "/") "/" else "$normCurrent/"

    val childMap = HashMap<String, DirectoryAcc>()
    val directSongs = mutableListOf<Song>()

    if (songs.isNotEmpty()) {
        for (song in songs) {
            if (song.isWebDav()) continue
            val slashIdx = song.path.lastIndexOf('/')
            val parent = normalizeDirectoryPath(if (slashIdx > 0) song.path.substring(0, slashIdx) else "")
            if (parent == normCurrent) {
                directSongs.add(song)
            } else if (parent.startsWith(prefix)) {
                val remainder = parent.removePrefix(prefix)
                val childName = remainder.substringBefore('/')
                if (childName.isBlank()) continue
                val childPath = "$prefix$childName"
                val acc = childMap.getOrPut(childPath) { DirectoryAcc(childName, childPath) }
                acc.totalSongCount++
                acc.totalDurationMs += song.duration
                acc.totalSizeBytes += song.fileSize
                if (song.dateAdded > acc.latestDateAdded) {
                    acc.latestDateAdded = song.dateAdded
                }
                val afterChild = remainder.substringAfter('/', "")
                if (afterChild.isEmpty()) {
                    acc.directSongCount++
                } else {
                    acc.immediateSubDirs.add(afterChild.substringBefore('/'))
                }
            }
        }
    } else {
        for (folder in folders) {
            if (isWebDavPath(folder.path)) continue
            val normFolder = normalizeDirectoryPath(folder.path)
            if (!normFolder.startsWith(prefix)) continue
            val remainder = normFolder.removePrefix(prefix)
            val childName = remainder.substringBefore('/')
            if (childName.isBlank()) continue
            val childPath = "$prefix$childName"
            val acc = childMap.getOrPut(childPath) { DirectoryAcc(childName, childPath) }
            acc.totalSongCount += folder.songCount
            val afterChild = remainder.substringAfter('/', "")
            if (afterChild.isEmpty()) {
                acc.directSongCount += folder.songCount
            } else {
                acc.immediateSubDirs.add(afterChild.substringBefore('/'))
            }
        }
    }

    return DirectoryLevelContent(
        subDirectories = sortDirectoryNodes(childMap.values.map(::toTreeNode), sortMode),
        directSongs = sortDirectorySongs(directSongs, sortMode),
    )
}

/**
 * Searches descendant local directories and songs scoped under [currentPath].
 *
 * @remarks
 * Searches filenames alongside metadata so users browsing raw folder trees can locate
 * tracks even when embedded tags differ from file names, and surfaces nested folders
 * directly under the active volume or directory without mutating browse path state.
 */
internal fun searchDirectoryLevel(
    currentPath: String,
    songs: List<Song>,
    folders: List<Folder>,
    query: String,
    sortMode: FileBrowserSortMode = FileBrowserSortMode.DEFAULT,
): DirectoryLevelContent {
    val trimmedQuery = query.trim()
    if (trimmedQuery.isEmpty()) {
        return buildDirectoryLevel(currentPath, songs, folders, sortMode)
    }

    val normCurrent = normalizeDirectoryPath(currentPath)
    val prefix = if (normCurrent == "/") "/" else "$normCurrent/"
    val matchRelativePath = trimmedQuery.contains('/')

    val dirMap = HashMap<String, DirectoryAcc>()
    val matchedSongs = mutableListOf<Song>()

    if (songs.isNotEmpty()) {
        for (song in songs) {
            if (song.isWebDav()) continue
            val slashIdx = song.path.lastIndexOf('/')
            val parent = normalizeDirectoryPath(if (slashIdx > 0) song.path.substring(0, slashIdx) else "")
            if (parent != normCurrent && !parent.startsWith(prefix)) continue

            if (matchesFileBrowserSong(song, trimmedQuery)) {
                matchedSongs.add(song)
            }
            if (!parent.startsWith(prefix)) continue

            val parts = parent.removePrefix(prefix).split('/').filter(String::isNotBlank)
            var runningPath = normCurrent
            for (i in parts.indices) {
                val segment = parts[i]
                runningPath = if (runningPath == "/") "/$segment" else "$runningPath/$segment"
                val acc = dirMap.getOrPut(runningPath) { DirectoryAcc(segment, runningPath) }
                acc.totalSongCount++
                acc.totalDurationMs += song.duration
                acc.totalSizeBytes += song.fileSize
                if (song.dateAdded > acc.latestDateAdded) {
                    acc.latestDateAdded = song.dateAdded
                }
                if (i == parts.lastIndex) {
                    acc.directSongCount++
                } else {
                    acc.immediateSubDirs.add(parts[i + 1])
                }
            }
        }
    } else {
        for (folder in folders) {
            if (isWebDavPath(folder.path)) continue
            val normFolder = normalizeDirectoryPath(folder.path)
            if (!normFolder.startsWith(prefix)) continue

            val parts = normFolder.removePrefix(prefix).split('/').filter(String::isNotBlank)
            var runningPath = normCurrent
            for (i in parts.indices) {
                val segment = parts[i]
                runningPath = if (runningPath == "/") "/$segment" else "$runningPath/$segment"
                val acc = dirMap.getOrPut(runningPath) { DirectoryAcc(segment, runningPath) }
                acc.totalSongCount += folder.songCount
                if (i == parts.lastIndex) {
                    acc.directSongCount += folder.songCount
                } else {
                    acc.immediateSubDirs.add(parts[i + 1])
                }
            }
        }
    }

    val matchedDirs = dirMap.values
        .filter { acc ->
            acc.name.contains(trimmedQuery, ignoreCase = true) ||
                (matchRelativePath && acc.path.removePrefix(prefix).contains(trimmedQuery, ignoreCase = true))
        }
        .map(::toTreeNode)

    return DirectoryLevelContent(
        subDirectories = sortDirectoryNodes(matchedDirs, sortMode),
        directSongs = sortDirectorySongs(matchedSongs, sortMode),
    )
}

private fun matchesFileBrowserSong(song: Song, query: String): Boolean =
    matchesFileBrowserTrackFields(
        title = song.title,
        artist = song.artist,
        album = song.album,
        fileName = extractSongFileName(song),
        query = query,
    )

internal fun matchesFileBrowserTrackFields(
    title: String,
    artist: String,
    album: String,
    fileName: String,
    query: String,
): Boolean = title.contains(query, ignoreCase = true) ||
    artist.contains(query, ignoreCase = true) ||
    album.contains(query, ignoreCase = true) ||
    fileName.contains(query, ignoreCase = true)

private fun toTreeNode(acc: DirectoryAcc) = DirectoryTreeNode(
    name = acc.name,
    path = acc.path,
    subFolderCount = acc.immediateSubDirs.size,
    directSongCount = acc.directSongCount,
    totalSongCount = acc.totalSongCount,
    latestDateAdded = acc.latestDateAdded,
    totalDurationMs = acc.totalDurationMs,
    totalSizeBytes = acc.totalSizeBytes,
)

private fun sortDirectoryNodes(
    nodes: List<DirectoryTreeNode>,
    sortMode: FileBrowserSortMode,
): List<DirectoryTreeNode> = when (sortMode) {
    FileBrowserSortMode.DEFAULT,
    FileBrowserSortMode.NAME_AZ,
    FileBrowserSortMode.FILE_NAME_AZ -> nodes.sortedWith(
        compareBy(NATURAL_TEXT_COMPARATOR) { it.name },
    )
    FileBrowserSortMode.NAME_ZA -> nodes.sortedWith(
        compareByDescending<DirectoryTreeNode, String>(NATURAL_TEXT_COMPARATOR) { it.name },
    )
    FileBrowserSortMode.DATE_ADDED -> nodes.sortedWith(
        compareByDescending<DirectoryTreeNode> { it.latestDateAdded }
            .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
    )
    FileBrowserSortMode.DURATION -> nodes.sortedWith(
        compareByDescending<DirectoryTreeNode> { it.totalDurationMs }
            .thenByDescending { it.totalSongCount }
            .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
    )
    FileBrowserSortMode.FILE_SIZE -> nodes.sortedWith(
        compareByDescending<DirectoryTreeNode> { it.totalSizeBytes }
            .thenByDescending { it.totalSongCount }
            .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
    )
}

private fun sortDirectorySongs(
    songs: MutableList<Song>,
    sortMode: FileBrowserSortMode,
): List<Song> {
    when (sortMode) {
        FileBrowserSortMode.DEFAULT -> songs.sortWith(
            compareBy<Song> { if (it.trackNumber > 0) 0 else 1 }
                .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        FileBrowserSortMode.NAME_AZ -> songs.sortWith(
            compareBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        FileBrowserSortMode.NAME_ZA -> songs.sortWith(
            compareByDescending<Song, String>(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        FileBrowserSortMode.FILE_NAME_AZ -> songs.sortWith(
            compareBy(NATURAL_TEXT_COMPARATOR, ::extractSongFileName),
        )
        FileBrowserSortMode.DATE_ADDED -> songs.sortWith(
            compareByDescending<Song> { it.dateAdded }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        FileBrowserSortMode.DURATION -> songs.sortWith(
            compareByDescending<Song> { it.duration }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        FileBrowserSortMode.FILE_SIZE -> songs.sortWith(
            compareByDescending<Song> { it.fileSize }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
    }
    return songs
}

internal fun buildBreadcrumbs(
    currentPath: String,
    volume: StorageVolumeNode,
): List<BreadcrumbSegment> {
    val normCurrent = normalizeDirectoryPath(currentPath)
    val normRoot = normalizeDirectoryPath(volume.rootPath)
    val segments = mutableListOf(BreadcrumbSegment(label = volume.displayName, path = normRoot))
    if (normCurrent.length > normRoot.length && normCurrent.startsWith("$normRoot/")) {
        val relative = normCurrent.removePrefix("$normRoot/")
        var runningPath = normRoot
        for (part in relative.split('/')) {
            if (part.isNotBlank()) {
                runningPath = "$runningPath/$part"
                segments.add(BreadcrumbSegment(label = part, path = runningPath))
            }
        }
    }
    return segments
}
