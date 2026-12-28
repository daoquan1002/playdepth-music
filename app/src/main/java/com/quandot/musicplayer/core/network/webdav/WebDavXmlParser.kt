/** WebDavXmlParser — Namespace-agnostic WebDAV PROPFIND XML multistatus parser. */
package com.quandot.musicplayer.core.network.webdav

import java.io.StringReader
import java.net.URI
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

import com.quandot.musicplayer.core.database.scanner.isSupportedAudioName

import com.quandot.musicplayer.core.model.NATURAL_TEXT_COMPARATOR
import com.quandot.musicplayer.core.model.WebDavEntry

// ═══ Constants ═══
private val WEBDAV_DATE_FORMATS = arrayOf(
    "EEE, dd MMM yyyy HH:mm:ss zzz",
    "EEE, dd-MMM-yyyy HH:mm:ss zzz",
    "EEEE, dd-MMM-yy HH:mm:ss zzz",
    "yyyy-MM-dd'T'HH:mm:ss'Z'",
    "yyyy-MM-dd'T'HH:mm:ssXXX"
)

// ═══ XML Parser ═══
object WebDavXmlParser {

    /**
     * Parses a WebDAV `207 Multi-Status` XML payload for [requestedRemotePath] under
     * [serverBaseUrlPath] (the decoded path prefix of `account.serverUrl`, or `""`).
     */
    fun parseMultiStatus(
        xml: String,
        serverBaseUrlPath: String,
        requestedRemotePath: String
    ): List<WebDavEntry> {
        if (xml.isBlank()) return emptyList()
        val factory = XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val parser = factory.newPullParser().apply {
            setInput(StringReader(xml))
        }

        val normServerPrefix = if (serverBaseUrlPath.isBlank() || serverBaseUrlPath == "/") {
            ""
        } else {
            WebDavUrlUtils.normalizeRemotePath(serverBaseUrlPath)
        }
        val normRequested = WebDavUrlUtils.normalizeRemotePath(requestedRemotePath)

        val entries = ArrayList<WebDavEntry>()
        val seenPaths = HashSet<String>()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name.equals("response", ignoreCase = true)) {
                val parsed = parseResponseElement(parser, normServerPrefix)
                if (parsed != null &&
                    parsed.remotePath != normRequested &&
                    seenPaths.add(parsed.remotePath)
                ) {
                    entries.add(parsed)
                }
            }
            event = parser.next()
        }

        return entries.sortedWith(
            compareByDescending<WebDavEntry> { it.isDirectory }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
    }

    private fun parseResponseElement(
        parser: XmlPullParser,
        serverPrefix: String
    ): WebDavEntry? {
        var href: String? = null
        var activeProp: MutablePropBag? = null
        var fallbackProp: MutablePropBag? = null

        var currentPropBag: MutablePropBag? = null
        var currentPropStatusOk = true
        var inPropstat = false
        var inProp = false
        var inResourceType = false

        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    depth++
                    val localName = parser.name.lowercase(Locale.ROOT)
                    when {
                        localName == "href" && !inPropstat -> {
                            href = parser.nextText().trim()
                            depth--
                        }
                        localName == "propstat" -> {
                            inPropstat = true
                            currentPropBag = MutablePropBag()
                            currentPropStatusOk = true
                        }
                        inPropstat && localName == "status" && !inProp -> {
                            val statusLine = parser.nextText().trim()
                            depth--
                            currentPropStatusOk = statusLine.contains(" 200 ") ||
                                statusLine.endsWith(" 200")
                        }
                        inPropstat && localName == "prop" -> {
                            inProp = true
                        }
                        inProp && localName == "resourcetype" -> {
                            inResourceType = true
                        }
                        inResourceType && localName == "collection" -> {
                            currentPropBag?.isDirectory = true
                        }
                        inProp && localName == "getcontentlength" -> {
                            val rawLen = parser.nextText().trim()
                            depth--
                            currentPropBag?.sizeBytes = rawLen.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                        }
                        inProp && localName == "getlastmodified" -> {
                            val rawDate = parser.nextText().trim()
                            depth--
                            currentPropBag?.lastModifiedSec = parseHttpDateToEpochSec(rawDate)
                        }
                        inProp && localName == "getcontenttype" -> {
                            val ct = parser.nextText().trim()
                            depth--
                            currentPropBag?.contentType = ct
                        }
                        inProp && localName == "getetag" -> {
                            val etag = parser.nextText().trim().trim('"')
                            depth--
                            currentPropBag?.etag = etag
                        }
                        inProp && localName == "displayname" -> {
                            val dn = parser.nextText().trim()
                            depth--
                            currentPropBag?.displayName = dn
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val localName = parser.name.lowercase(Locale.ROOT)
                    when {
                        localName == "resourcetype" -> inResourceType = false
                        localName == "prop" -> inProp = false
                        localName == "propstat" -> {
                            val bag = currentPropBag
                            if (bag != null) {
                                if (currentPropStatusOk) {
                                    val existing = activeProp
                                    if (existing == null) {
                                        activeProp = bag
                                    } else {
                                        existing.mergeFrom(bag)
                                    }
                                } else {
                                    val existingFallback = fallbackProp
                                    if (existingFallback == null) {
                                        fallbackProp = bag
                                    } else {
                                        existingFallback.mergeFrom(bag)
                                    }
                                }
                            }
                            currentPropBag = null
                            inPropstat = false
                        }
                    }
                    depth--
                }
                XmlPullParser.END_DOCUMENT -> break
            }
        }

        val rawHref = href?.takeIf { it.isNotBlank() } ?: return null
        val remotePath = resolveHrefToRemotePath(rawHref, serverPrefix) ?: return null
        val bag = activeProp ?: fallbackProp ?: MutablePropBag()

        val isDir = bag.isDirectory ||
            rawHref.endsWith("/") ||
            bag.contentType.equals("httpd/unix-directory", ignoreCase = true)

        val fallbackName = if (remotePath == "/") {
            "/"
        } else {
            remotePath.substringAfterLast('/')
        }
        val entryName = bag.displayName
            .takeIf { it.isNotBlank() && !it.contains('/') }
            ?: fallbackName

        val isAudio = !isDir && isSupportedAudioName(entryName)
        val isCover = !isDir && WebDavUrlUtils.isStandardCoverImageName(entryName)

        return WebDavEntry(
            name = entryName,
            remotePath = remotePath,
            isDirectory = isDir,
            sizeBytes = if (isDir) 0L else bag.sizeBytes,
            lastModifiedSec = bag.lastModifiedSec,
            contentType = bag.contentType,
            etag = bag.etag,
            isAudio = isAudio,
            isCoverImage = isCover
        )
    }

    internal fun resolveHrefToRemotePath(rawHref: String, serverPrefix: String): String? {
        val rawPath = if (rawHref.startsWith("http://", ignoreCase = true) ||
            rawHref.startsWith("https://", ignoreCase = true)
        ) {
            runCatching { URI(rawHref).rawPath }.getOrNull() ?: return null
        } else {
            rawHref.substringBefore('?').substringBefore('#')
        }

        val decoded = WebDavUrlUtils.decodePathSegments(rawPath)
        val hasPrefixBoundary = serverPrefix.isNotEmpty() &&
            decoded.startsWith(serverPrefix, ignoreCase = true) &&
            (decoded.length == serverPrefix.length || decoded[serverPrefix.length] == '/')
        val stripped = if (hasPrefixBoundary) {
            val rest = decoded.substring(serverPrefix.length)
            if (rest.isEmpty()) "/" else WebDavUrlUtils.normalizeRemotePath(rest)
        } else {
            decoded
        }
        return WebDavUrlUtils.normalizeRemotePath(stripped)
    }

    internal fun parseHttpDateToEpochSec(raw: String): Long {
        if (raw.isBlank()) return 0L
        val trimmed = raw.trim()
        runCatching {
            return ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
        }
        runCatching {
            return Instant.parse(trimmed).epochSecond
        }
        for (pattern in WEBDAV_DATE_FORMATS) {
            runCatching {
                val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val date = fmt.parse(trimmed)
                if (date != null) return (date.time / 1000L).coerceAtLeast(0L)
            }
        }
        return 0L
    }

    private class MutablePropBag(
        var isDirectory: Boolean = false,
        var sizeBytes: Long = 0L,
        var lastModifiedSec: Long = 0L,
        var contentType: String = "",
        var etag: String = "",
        var displayName: String = ""
    ) {
        fun mergeFrom(other: MutablePropBag) {
            if (other.isDirectory) isDirectory = true
            if (sizeBytes <= 0L && other.sizeBytes > 0L) sizeBytes = other.sizeBytes
            if (lastModifiedSec <= 0L && other.lastModifiedSec > 0L) lastModifiedSec = other.lastModifiedSec
            if (contentType.isBlank() && other.contentType.isNotBlank()) contentType = other.contentType
            if (etag.isBlank() && other.etag.isNotBlank()) etag = other.etag
            if (displayName.isBlank() && other.displayName.isNotBlank()) displayName = other.displayName
        }
    }
}
