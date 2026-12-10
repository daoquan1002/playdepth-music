/**
 * OpenSourceLicenses — Third-party library credits and verbatim license texts bundled offline.
 *
 * @remarks
 * Keeps license disclosures self-contained inside the APK so users can inspect attribution and
 * verbatim license terms in [AboutScreen] without requiring network connectivity. Entries mirror
 * the runtime dependencies declared in `app/build.gradle.kts` (and key transitive libraries).
 * Verbatim GPL-3.0 and Apache-2.0 texts are stored in `res/raw/license_gpl_v3.txt` and
 * `res/raw/license_apache_2_0.txt` to avoid duplicating large license documents inside Kotlin
 * constant pools while remaining compliant with license redistribution terms.
 *
 * @see AboutScreen
 */
package com.quandot.musicplayer.feature.settings.data

// External SDK / Jetpack / third-party libraries
import android.content.Context
import androidx.annotation.RawRes
import java.util.concurrent.ConcurrentHashMap

// Internal modules
import com.quandot.musicplayer.R

// ═══ Constants ═══
private val LICENSE_URL_REGEX: Regex = Regex("https?://[^\\s<>\"]+")

// ═══ Models ═══
/**
 * Precomputed URL link range within a [LicenseParagraph] so regex parsing runs at most once per
 * license document off the Main thread.
 */
data class LicenseLinkRange(
    val start: Int,
    val end: Int,
    val url: String,
)

/**
 * Immutable license body paragraph paired with pre-parsed hyperlink spans.
 */
data class LicenseParagraph(
    val text: String,
    val links: List<LicenseLinkRange> = emptyList(),
)

/**
 * Immutable attribution record for an open-source dependency or PlayDepth's own license.
 *
 * When [licenseRawRes] is non-null, [licenseText] acts as an optional copyright/notice header
 * prepended before the verbatim raw resource text loaded off the Main thread via
 * [OpenSourceLicenses.resolveLicenseParagraphs] or [OpenSourceLicenses.resolveLicenseText].
 */
data class OpenSourceCredit(
    val id: String,
    val name: String,
    val author: String,
    val artifact: String,
    val licenseName: String,
    val url: String,
    val licenseText: String,
    @param:RawRes val licenseRawRes: Int? = null,
    val additionalUrls: List<String> = emptyList()
) {
    val allUrls: List<String>
        get() = buildList {
            if (url.isNotBlank()) add(url)
            addAll(additionalUrls)
        }
}

// ═══ Standard License Texts ═══
private const val PLAYDEPTH_GPL_HEADER = """PlayDepth - A lightweight, modern music player for Android.
Copyright (C) Quan. Works

This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, version 3 of the License.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the verbatim GNU General Public License v3.0 text below for full terms and conditions."""

private const val FFMPEG_NOTICE_HEADER = """FFmpeg — Software Audio Decoding Libraries
Copyright (c) 2000-2025 the FFmpeg developers

PlayDepth uses FFmpeg audio decoders compiled inside Jellyfin Media3 FFmpeg Decoder (`media3-ffmpeg-decoder`) to decode lossless and legacy audio formats (FLAC, ALAC, APE, WMA, etc.).

FFmpeg is licensed under the GNU Lesser General Public License (LGPL) version 2.1 or later, and builds enabling GPL components (such as Jellyfin's `media3-ffmpeg-decoder`) are distributed under the GNU General Public License (GPL) version 3.0.

In accordance with GNU GPL v3.0 / LGPL v2.1+:
- This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
- PlayDepth itself is distributed under the GNU General Public License v3.0 (GPL-3.0).

License references:
- GNU LGPL v2.1: https://www.gnu.org/licenses/old-licenses/lgpl-2.1.txt
- GNU GPL v3.0: https://www.gnu.org/licenses/gpl-3.0.txt
- FFmpeg legal info: https://ffmpeg.org/legal.html"""

// ═══ Registry ═══
object OpenSourceLicenses {

    val playDepthAppLicense = OpenSourceCredit(
        id = "playdepth_gplv3",
        name = "PlayDepth",
        author = "Quan. Works",
        artifact = "com.quandot.playdepth.music",
        licenseName = "GPL-3.0",
        url = "https://www.gnu.org/licenses/gpl-3.0.en.html",
        licenseText = PLAYDEPTH_GPL_HEADER,
        licenseRawRes = R.raw.license_gpl_v3
    )

    val credits: List<OpenSourceCredit> = listOf(
        OpenSourceCredit(
            id = "androidx_media3",
            name = "AndroidX Media3 (ExoPlayer & MediaSession)",
            author = "The Android Open Source Project",
            artifact = "androidx.media3:media3-{exoplayer,session,ui,common}:1.5.0",
            licenseName = "Apache-2.0",
            url = "https://github.com/androidx/media",
            licenseText = "Copyright (C) The Android Open Source Project",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "jellyfin_media3_ffmpeg",
            name = "Jellyfin Media3 FFmpeg Decoder",
            author = "Jellyfin Contributors",
            artifact = "org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1",
            licenseName = "GPL-3.0",
            url = "https://github.com/jellyfin/jellyfin-androidx-media",
            licenseText = "Copyright (C) Jellyfin Contributors",
            licenseRawRes = R.raw.license_gpl_v3
        ),
        OpenSourceCredit(
            id = "ffmpeg",
            name = "FFmpeg",
            author = "FFmpeg Developers",
            artifact = "libavcodec / libavutil (via media3-ffmpeg-decoder)",
            licenseName = "LGPL-2.1+ / GPL-3.0",
            url = "https://ffmpeg.org/",
            licenseText = FFMPEG_NOTICE_HEADER,
            licenseRawRes = R.raw.license_gpl_v3
        ),
        OpenSourceCredit(
            id = "jetpack_compose_m3",
            name = "Jetpack Compose & Material 3",
            author = "The Android Open Source Project",
            artifact = "androidx.compose:compose-bom:2024.10.01",
            licenseName = "Apache-2.0",
            url = "https://developer.android.com/jetpack/compose",
            licenseText = "Copyright (C) The Android Open Source Project",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "androidx_jetpack",
            name = "AndroidX Core, Lifecycle, DataStore & ProfileInstaller",
            author = "The Android Open Source Project",
            artifact = "androidx.{core,lifecycle,activity,datastore,profileinstaller}",
            licenseName = "Apache-2.0",
            url = "https://source.android.com/",
            licenseText = "Copyright (C) The Android Open Source Project",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "kotlin",
            name = "Kotlin Standard Library & Coroutines",
            author = "JetBrains s.r.o. and Kotlin Contributors",
            artifact = "org.jetbrains.kotlin / kotlinx-coroutines",
            licenseName = "Apache-2.0",
            url = "https://kotlinlang.org/",
            licenseText = "Copyright 2010-2025 JetBrains s.r.o. and Kotlin Programming Language contributors",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "coil",
            name = "Coil (Coroutine Image Loader)",
            author = "Coil Contributors",
            artifact = "io.coil-kt:coil-compose:2.7.0",
            licenseName = "Apache-2.0",
            url = "https://github.com/coil-kt/coil",
            licenseText = "Copyright 2024 Coil Contributors",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "okhttp_okio",
            name = "OkHttp & Okio",
            author = "Square, Inc.",
            artifact = "com.squareup.okhttp3:okhttp / com.squareup.okio:okio (via Coil)",
            licenseName = "Apache-2.0",
            url = "https://lysine.dev/okhttp/",
            additionalUrls = listOf("https://lysine.dev/okio"),
            licenseText = "Copyright (C) Square, Inc.",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "guava",
            name = "Guava",
            author = "The Guava Authors (Google LLC)",
            artifact = "com.google.guava:guava (via AndroidX Media3)",
            licenseName = "Apache-2.0",
            url = "https://github.com/google/guava",
            licenseText = "Copyright (C) The Guava Authors",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "reorderable",
            name = "Reorderable",
            author = "Calvin Liang (Calvin-LL)",
            artifact = "sh.calvin.reorderable:reorderable:2.4.3",
            licenseName = "Apache-2.0",
            url = "https://github.com/Calvin-LL/Reorderable",
            licenseText = "Copyright 2024 Calvin Liang",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "lrclib",
            name = "LRCLIB",
            author = "tranxuanthang & LRCLIB Contributors",
            artifact = "https://lrclib.net (Public Lyrics API)",
            licenseName = "MIT",
            url = "https://lrclib.net/",
            licenseText = """LRCLIB — Free, Open-Source Synced Lyrics Database & API
Copyright (c) tranxuanthang and LRCLIB Contributors

PlayDepth queries the public LRCLIB API (https://lrclib.net) to fetch optional synced (.lrc / .lyricsfile.yaml) and plain lyrics.

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT."""
        ),
        OpenSourceCredit(
            id = "lyricsplus",
            name = "LyricsPlus (YouLy+)",
            author = "ibratabian17 & LyricsPlus Contributors",
            artifact = "https://lyricsplus.prjktla.workers.dev (V2 API)",
            licenseName = "GPL-3.0 / Open-Source",
            url = "https://github.com/ibratabian17/LyricsPlus",
            licenseText = """LyricsPlus (YouLy+) — Open-Source Synced Lyrics Aggregator Backend
Copyright (C) ibratabian17 & LyricsPlus Contributors

PlayDepth uses the public LyricsPlus V2 API mirrors (lyricsplus.prjktla.workers.dev, lyricsplus.binimum.org, lyricsplus.atomix.one) to fetch optional word-by-word and line-synced lyrics.

All song lyrics remain the intellectual property of their respective copyright holders, songwriters, and publishers, and are displayed solely for personal, non-commercial listening.

Source repository: https://github.com/ibratabian17/LyricsPlus""",
            licenseRawRes = R.raw.license_gpl_v3
        )
    )

    private val rawTextCache = ConcurrentHashMap<Int, String>()
    private val rawParagraphsCache = ConcurrentHashMap<Int, List<LicenseParagraph>>()
    private val headerParagraphsCache = ConcurrentHashMap<String, List<LicenseParagraph>>()
    private val creditParagraphsCache = ConcurrentHashMap<String, List<LicenseParagraph>>()

    /**
     * Returns cached parsed paragraphs for [credit] without performing APK resource I/O.
     *
     * Hits immediately when [credit] has already been resolved, has no [OpenSourceCredit.licenseRawRes],
     * or shares an already-cached verbatim license file (e.g., GPL-3.0 or Apache-2.0) with a
     * previously opened credit.
     */
    fun getCachedLicenseParagraphs(credit: OpenSourceCredit): List<LicenseParagraph>? {
        creditParagraphsCache[credit.id]?.let { return it }
        val rawRes = credit.licenseRawRes ?: return creditParagraphsCache.getOrPut(credit.id) {
            getHeaderLicenseParagraphs(credit)
        }
        val rawParagraphs = rawParagraphsCache[rawRes] ?: return null
        val headerParagraphs = getHeaderLicenseParagraphs(credit)
        val combined = if (headerParagraphs.isEmpty()) rawParagraphs else headerParagraphs + rawParagraphs
        return creditParagraphsCache.getOrPut(credit.id) { combined }
    }

    /**
     * Returns parsed header/notice paragraphs for [credit] for immediate display before any
     * verbatim raw resource finishes loading off the Main thread.
     */
    fun getHeaderLicenseParagraphs(credit: OpenSourceCredit): List<LicenseParagraph> =
        headerParagraphsCache.getOrPut(credit.id) { parseLicenseParagraphs(credit.licenseText) }

    /**
     * Resolves and caches parsed paragraphs + URL ranges for [credit]. Must be called from a
     * background worker dispatcher when [getCachedLicenseParagraphs] returns null.
     */
    fun resolveLicenseParagraphs(context: Context, credit: OpenSourceCredit): List<LicenseParagraph> {
        getCachedLicenseParagraphs(credit)?.let { return it }
        val rawRes = credit.licenseRawRes ?: return getHeaderLicenseParagraphs(credit)
        val rawParagraphs = rawParagraphsCache.getOrPut(rawRes) {
            parseLicenseParagraphs(resolveRawText(context, rawRes))
        }
        val headerParagraphs = getHeaderLicenseParagraphs(credit)
        val combined = if (headerParagraphs.isEmpty()) rawParagraphs else headerParagraphs + rawParagraphs
        return creditParagraphsCache.getOrPut(credit.id) { combined }
    }

    /**
     * Resolves the full license body for [credit], reading and caching [OpenSourceCredit.licenseRawRes]
     * verbatim when present. Must be called from a background worker dispatcher.
     */
    fun resolveLicenseText(context: Context, credit: OpenSourceCredit): String {
        val rawRes = credit.licenseRawRes ?: return credit.licenseText
        val verbatimText = resolveRawText(context, rawRes)
        return if (credit.licenseText.isBlank()) {
            verbatimText
        } else {
            "${credit.licenseText}\n\n$verbatimText"
        }
    }

    // ═══ Private & Testable Helpers ═══
    private fun resolveRawText(context: Context, @RawRes rawRes: Int): String =
        rawTextCache.getOrPut(rawRes) {
            context.resources.openRawResource(rawRes)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
                .replace("\r\n", "\n")
                .trimEnd()
        }

    internal fun parseLicenseParagraphs(rawText: String): List<LicenseParagraph> {
        val normalized = rawText.replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) return emptyList()
        return normalized
            .split("\n\n")
            .mapNotNull { segment ->
                val para = segment.trimEnd()
                if (para.isBlank()) return@mapNotNull null
                val links = buildList {
                    for (match in LICENSE_URL_REGEX.findAll(para)) {
                        val cleanUrl = match.value.trimEnd('.', ',', ';', ':', ')')
                        if (cleanUrl.isNotEmpty()) {
                            val start = match.range.first
                            add(
                                LicenseLinkRange(
                                    start = start,
                                    end = start + cleanUrl.length,
                                    url = cleanUrl,
                                ),
                            )
                        }
                    }
                }
                LicenseParagraph(text = para, links = links)
            }
    }
}
