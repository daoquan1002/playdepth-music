/** OpenSourceLicenses — Third-party library credits and verbatim license texts bundled offline. */
package com.quandot.musicplayer.feature.settings.data

import android.content.Context
import androidx.annotation.RawRes
import androidx.compose.runtime.Immutable
import java.util.concurrent.ConcurrentHashMap

import com.quandot.musicplayer.R

// ═══ Constants ═══
private val LICENSE_URL_REGEX: Regex = Regex("https?://[^\\s<>\"]+")

// ═══ Models ═══
/**
 * Precomputed URL link range within a [LicenseParagraph] so regex parsing runs at most once per
 * license document off the Main thread.
 */
@Immutable
data class LicenseLinkRange(
    val start: Int,
    val end: Int,
    val url: String,
)

/**
 * Immutable license body paragraph paired with pre-parsed hyperlink spans.
 */
@Immutable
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
@Immutable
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
    val allUrls: List<String> = buildList {
        if (url.isNotBlank()) add(url)
        addAll(additionalUrls)
    }
}

// ═══ Standard License Texts ═══
private const val PLAYDEPTH_GPL_HEADER = """PlayDepth - A lightweight, modern music player for Android.
Copyright (C) Quan. Works

This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, version 3 of the License.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the verbatim GNU General Public License v3.0 text below for full terms and conditions."""

private const val FFMPEG_NOTICE_HEADER = """FFmpeg — Audio Decoding Libraries
Copyright (c) 2000-2026 the FFmpeg developers

Distributed under the GNU Lesser General Public License (LGPL) version 2.1 or later. See the verbatim LGPL-2.1 text below for full terms and conditions.

FFmpeg legal info: https://ffmpeg.org/legal.html"""

private const val BSD_3_CLAUSE_PROTOBUF_TEXT = """Copyright 2008 Google Inc. All rights reserved.

Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:

* Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.
* Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation and/or other materials provided with the distribution.
* Neither the name of Google Inc. nor the names of its contributors may be used to endorse or promote products derived from this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE."""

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
            artifact = "androidx.media3:media3-{exoplayer,session,common}:1.9.0",
            licenseName = "Apache-2.0",
            url = "https://github.com/androidx/media",
            licenseText = "Copyright (C) The Android Open Source Project",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "androidx_media3_decoder_ffmpeg",
            name = "AndroidX Media3 FFmpeg Decoder",
            author = "The Android Open Source Project",
            artifact = "androidx.media3:media3-decoder-ffmpeg:1.9.0",
            licenseName = "Apache-2.0",
            url = "https://github.com/androidx/media",
            licenseText = "Copyright (C) The Android Open Source Project",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "ffmpeg",
            name = "FFmpeg",
            author = "FFmpeg Developers",
            artifact = "libavcodec / libavutil / libswresample 7.1.4",
            licenseName = "LGPL-2.1+",
            url = "https://ffmpeg.org/",
            licenseText = FFMPEG_NOTICE_HEADER,
            licenseRawRes = R.raw.license_lgpl_v2_1
        ),
        OpenSourceCredit(
            id = "jetpack_compose_m3",
            name = "Jetpack Compose & Material 3",
            author = "The Android Open Source Project",
            artifact = "androidx.compose:compose-bom:2025.11.01",
            licenseName = "Apache-2.0",
            url = "https://developer.android.com/jetpack/compose",
            licenseText = "Copyright (C) The Android Open Source Project",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "androidx_jetpack",
            name = "AndroidX Core, Lifecycle, DataStore, ProfileInstaller & Tracing",
            author = "The Android Open Source Project",
            artifact = "androidx.{core,lifecycle,activity,datastore,exifinterface,graphics,media,profileinstaller,savedstate,startup,tracing}",
            licenseName = "Apache-2.0",
            url = "https://source.android.com/",
            licenseText = "Copyright (C) The Android Open Source Project",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "androidx_datastore_protobuf",
            name = "AndroidX DataStore External Protobuf (Protocol Buffers)",
            author = "The Android Open Source Project & Google Inc.",
            artifact = "androidx.datastore:datastore-preferences-external-protobuf:1.1.7",
            licenseName = "BSD-3-Clause",
            url = "https://developer.android.com/jetpack/androidx/releases/datastore#1.1.7",
            additionalUrls = listOf("https://protobuf.dev/"),
            licenseText = BSD_3_CLAUSE_PROTOBUF_TEXT
        ),
        OpenSourceCredit(
            id = "kotlin",
            name = "Kotlin Standard Library, Coroutines & Serialization",
            author = "JetBrains s.r.o. and Kotlin Contributors",
            artifact = "org.jetbrains.kotlin:2.2.21 / kotlinx-{coroutines:1.8.1,serialization-json:1.9.0,atomicfu:0.23.2}",
            licenseName = "Apache-2.0",
            url = "https://kotlinlang.org/",
            licenseText = "Copyright 2010-2026 JetBrains s.r.o. and Kotlin Programming Language contributors",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "compose_multiplatform",
            name = "Compose Multiplatform (Runtime, UI & Lifecycle)",
            author = "JetBrains s.r.o.",
            artifact = "org.jetbrains.compose.{runtime,foundation,animation,ui}:1.7.0",
            licenseName = "Apache-2.0",
            url = "https://github.com/JetBrains/compose-multiplatform",
            licenseText = "Copyright 2020-2026 JetBrains s.r.o. and respective authors and developers",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "kaml",
            name = "kaml",
            author = "Charles Korn",
            artifact = "com.charleskorn.kaml:kaml:0.104.0",
            licenseName = "Apache-2.0",
            url = "https://github.com/charleskorn/kaml",
            licenseText = "Copyright (C) Charles Korn",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "snakeyaml_engine_kmp",
            name = "SnakeYAML Engine KMP",
            author = "Piotr Krzemiński",
            artifact = "it.krzeminski:snakeyaml-engine-kmp:4.0.1",
            licenseName = "Apache-2.0",
            url = "https://github.com/krzema12/snakeyaml-engine-kmp",
            licenseText = "Copyright (C) Piotr Krzemiński & SnakeYAML contributors",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "urlencoder_lib",
            name = "UrlEncoder",
            author = "Erik C. Thauvin & Geert Bevin",
            artifact = "net.thauvin.erik.urlencoder:urlencoder-lib:1.6.0",
            licenseName = "Apache-2.0",
            url = "https://github.com/ethauvin/urlencoder",
            licenseText = "Copyright (C) Erik C. Thauvin & Geert Bevin",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "okhttp_okio",
            name = "OkHttp & Okio",
            author = "Square, Inc.",
            artifact = "com.squareup.okhttp3:okhttp:4.12.0 / com.squareup.okio:okio:3.16.4",
            licenseName = "Apache-2.0",
            url = "https://square.github.io/okhttp/",
            additionalUrls = listOf("https://square.github.io/okio/"),
            licenseText = "Copyright (C) Square, Inc.",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "guava",
            name = "Guava",
            author = "The Guava Authors (Google LLC)",
            artifact = "com.google.guava:guava:33.3.1-android (via AndroidX Media3)",
            licenseName = "Apache-2.0",
            url = "https://github.com/google/guava",
            licenseText = "Copyright (C) The Guava Authors",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "jspecify",
            name = "JSpecify",
            author = "JSpecify Contributors",
            artifact = "org.jspecify:jspecify:1.0.0",
            licenseName = "Apache-2.0",
            url = "https://jspecify.dev/",
            licenseText = "Copyright 2020-2026 The JSpecify Authors",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "hiddenapibypass",
            name = "AndroidHiddenApiBypass",
            author = "LSPosed",
            artifact = "org.lsposed.hiddenapibypass:hiddenapibypass:6.1",
            licenseName = "Apache-2.0",
            url = "https://github.com/LSPosed/AndroidHiddenApiBypass",
            licenseText = "Copyright (C) LSPosed",
            licenseRawRes = R.raw.license_apache_2_0
        ),
        OpenSourceCredit(
            id = "reorderable",
            name = "Reorderable",
            author = "Calvin Liang (Calvin-LL)",
            artifact = "sh.calvin.reorderable:reorderable:2.5.1",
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
            licenseText = """Copyright (c) tranxuanthang and LRCLIB Contributors (https://lrclib.net)

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT."""
        ),
        OpenSourceCredit(
            id = "lyricsplus",
            name = "LyricsPlus (YouLy+)",
            author = "ibratabian17 & LyricsPlus Contributors",
            artifact = "https://lyricsplus.binimum.org (V2 API)",
            licenseName = "Apache-2.0",
            url = "https://github.com/ibratabian17/LyricsPlus",
            licenseText = "Copyright (C) ibratabian17 & LyricsPlus Contributors",
            licenseRawRes = R.raw.license_apache_2_0
        )
    )

    private val rawTextCache = ConcurrentHashMap<Int, String>()
    private val rawParagraphsCache = ConcurrentHashMap<Int, List<LicenseParagraph>>()
    private val headerParagraphsCache = ConcurrentHashMap<String, List<LicenseParagraph>>()
    private val creditParagraphsCache = ConcurrentHashMap<String, List<LicenseParagraph>>()

    /**
     * Releases all cached raw and parsed license text bodies on memory trim or screen disposal.
     */
    fun clearCaches() {
        rawTextCache.clear()
        rawParagraphsCache.clear()
        headerParagraphsCache.clear()
        creditParagraphsCache.clear()
    }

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
                val para = segment
                    .lineSequence()
                    .joinToString("\n") { it.trim() }
                    .trim()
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
