/**
 * LyricModels — Unified immutable domain models for multi-format and multi-source lyrics.
 *
 * @remarks
 * Decouples the Compose UI layer from the underlying lyrics format (TTML, Lyricsfile YAML, LRC,
 * Enhanced LRC, embedded tags, plain text) and origin (sidecar file, container metadata, local
 * disk cache, or LRCLIB API). Annotated `@Immutable` so Strong Skipping Mode avoids redundant
 * recompositions across lyric lists.
 *
 * @see com.quandot.musicplayer.core.designsystem.components.lyrics.NowPlayingLyricsPanel
 */
package com.quandot.musicplayer.core.model

// External SDK / Jetpack / third-party libraries
import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

// ═══ Source Classification ═══

enum class LyricSource {
    SIDECAR_TTML,
    SIDECAR_YAML,
    SIDECAR_LRC,
    EMBEDDED,
    LOCAL_CACHE,
    LRCLIB_REMOTE
}

enum class EnhancementSource {
    NONE,
    EMBEDDED,
    ICU_OFFLINE,
    FREE_API,
    BYOK,
}

enum class LyricsDisplayMode {
    ORIGINAL_ONLY,
    WITH_TRANSLITERATION,
    WITH_TRANSLATION,
    FULL,
}

enum class TranslationProviderMode {
    FREE,
    BYOK,
}

@Serializable
enum class ByokProviderType(
    val defaultModel: String,
    val defaultBaseUrl: String,
) {
    GEMINI(
        defaultModel = "gemini-4-hydrogen",
        defaultBaseUrl = "https://generativelanguage.googleapis.com",
    ),
    OPENAI_COMPATIBLE(
        defaultModel = "gpt-4.1-mini",
        defaultBaseUrl = "https://api.openai.com/v1",
    ),
    DEEPL(
        defaultModel = "",
        defaultBaseUrl = "https://api-free.deepl.com",
    ),
    OTHER(
        defaultModel = "",
        defaultBaseUrl = "",
    ),
}

@Serializable
@Immutable
data class TranslationProviderProfile(
    val id: String,
    val alias: String,
    val providerType: ByokProviderType,
    val model: String = providerType.defaultModel,
    val baseUrl: String = providerType.defaultBaseUrl,
)

@Serializable
@Immutable
data class FreeTranslationServerProfile(
    val id: String,
    val alias: String,
    val endpointUrl: String,
) {
    companion object {
        const val GOOGLE_TRANSLATE_ID = "default_google_translate"
    }
}

@Immutable
data class LyricsEnhancementConfig(
    val autoTransliterate: Boolean = false,
    val keepPinyinDiacritics: Boolean = true,
    val autoTranslate: Boolean = false,
    val targetLanguage: String = "", // Blank means follow device locale (fallback "vi")
    val providerMode: TranslationProviderMode = TranslationProviderMode.FREE,
    val freeCustomEndpoint: String = "",
    val activeFreeServerId: String = FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID,
    val byokProvider: ByokProviderType = ByokProviderType.GEMINI,
    val byokModel: String = ByokProviderType.GEMINI.defaultModel,
    val byokBaseUrl: String = ByokProviderType.GEMINI.defaultBaseUrl,
    val activeByokProfileId: String? = null,
    val activeByokProfileName: String? = null,
    val hasByokApiKey: Boolean = false,
) {
    val isAnyEnhancementEnabled: Boolean
        get() = autoTransliterate || autoTranslate
}

// ═══ Unified Lyric Document Models ═══

@Immutable
data class LyricMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val songParts: List<String> = emptyList(),
    val providerName: String? = null,
    val providerUrl: String? = null,
    val submitterName: String? = null,
    val submitterUrl: String? = null,
)

@Immutable
data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

@Immutable
data class LyricLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val agent: String? = null,
    val isBackgroundVocal: Boolean = false,
    val translation: String? = null,
    val romanization: String? = null,
) {
    /** Alias matching the unified transliteration/translation terminology without breaking legacy callers. */
    val transliteration: String?
        get() = romanization
}

@Immutable
data class LyricDocument(
    val lines: List<LyricLine>,
    val source: LyricSource,
    val isWordSynced: Boolean,
    val isInstrumental: Boolean = false,
    val metadata: LyricMetadata? = null,
    val clearHighlightOnGaps: Boolean = false,
    val blankTimestampsMs: List<Long> = emptyList(),
    val enhancementSource: EnhancementSource? = EnhancementSource.NONE,
) {
    val isEmpty: Boolean
        get() = lines.isEmpty() && !isInstrumental

    val hasAnyTransliteration: Boolean
        get() = lines.any { !it.romanization.isNullOrBlank() }

    val hasAnyTranslation: Boolean
        get() = lines.any { !it.translation.isNullOrBlank() }

    val isSynced: Boolean
        get() {
            if (isInstrumental || lines.isEmpty()) return false
            if (lines.size > 1) {
                val firstStart = lines.first().startMs
                val firstEnd = lines.first().endMs
                val allIdenticalTimings = lines.all { (startMs, endMs) -> (startMs == firstStart) && (endMs == firstEnd) }
                if (allIdenticalTimings) return false
                if (!isWordSynced && lines.all { (startMs) -> startMs == firstStart }) return false
            } else if (!isWordSynced && (lines.first().startMs == 0L)) {
                return false
            }
            return lines.any { (startMs, endMs) -> (startMs > 0L) || (endMs > 0L) }
        }

    /**
     * Strips synthetic or uniform timings when [isSynced] is `false` while preserving line text,
     * translations, romanizations, and provider attribution metadata.
     */
    fun normalizedStatic(): LyricDocument {
        if (isInstrumental || isSynced) return this
        val staticLines = lines.map { line ->
            if ((line.startMs == 0L) && (line.endMs == 0L) && line.words.isEmpty()) line
            else line.copy(startMs = 0L, endMs = 0L, words = emptyList())
        }
        return copy(
            lines = staticLines,
            isWordSynced = false,
            clearHighlightOnGaps = false,
            blankTimestampsMs = emptyList(),
        )
    }
}

// ═══ Online Lyrics Providers ═══

@Serializable
enum class LyricsProviderType {
    LRCLIB_API,
    LYRICSPLUS,
    CUSTOM_HTTP
}

@Serializable
@Immutable
data class LyricsProviderConfig(
    val id: String,
    val name: String,
    val type: LyricsProviderType,
    val baseUrl: String,
    val enabled: Boolean = true,
    val isDefault: Boolean = false,
    val authHeader: String? = null,
) {
    companion object {
        const val DEFAULT_LRCLIB_ID = "default_lrclib"
        const val DEFAULT_LRCLIB_NAME = "LRCLIB"
        const val DEFAULT_LRCLIB_URL = "https://lrclib.net"

        const val DEFAULT_LYRICSPLUS_ID = "default_lyricsplus"
        const val DEFAULT_LYRICSPLUS_NAME = "LyricsPlus"
        const val DEFAULT_LYRICSPLUS_URL = "https://lyricsplus.prjktla.workers.dev"

        fun defaultLrcLib(enabled: Boolean = true): LyricsProviderConfig = LyricsProviderConfig(
            id = DEFAULT_LRCLIB_ID,
            name = DEFAULT_LRCLIB_NAME,
            type = LyricsProviderType.LRCLIB_API,
            baseUrl = DEFAULT_LRCLIB_URL,
            enabled = enabled,
            isDefault = true,
        )

        fun defaultLyricsPlus(enabled: Boolean = true): LyricsProviderConfig = LyricsProviderConfig(
            id = DEFAULT_LYRICSPLUS_ID,
            name = DEFAULT_LYRICSPLUS_NAME,
            type = LyricsProviderType.LYRICSPLUS,
            baseUrl = DEFAULT_LYRICSPLUS_URL,
            enabled = enabled,
            isDefault = true,
        )

        fun defaultList(): List<LyricsProviderConfig> = listOf(
            defaultLyricsPlus(enabled = true),
            defaultLrcLib(enabled = true),
        )
    }
}
