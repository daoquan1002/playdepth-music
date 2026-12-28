/** LyricsScriptDetector — Lightweight Unicode script classifier for hybrid lyrics routing. */
package com.quandot.musicplayer.core.database.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

import com.quandot.musicplayer.core.model.LyricLine

// ═══ Constants ═══
private const val ICU_RULE_HANGUL = "Hangul-Latin"
private const val ICU_RULE_CYRILLIC = "Cyrillic-Latin"
private const val ICU_RULE_HAN = "Han-Latin"
private const val ICU_RULE_HAN_ASCII = "Han-Latin; Latin-ASCII"
private const val MIN_NON_LATIN_RATIO = 0.08f
private const val MIN_VIETNAMESE_DIACRITIC_RATIO = 0.025f
private const val MIN_VIETNAMESE_SPECIFIC_CHARS = 3
private const val MIN_STOPWORD_RATIO = 0.14f

private val LATIN_STOPWORDS_BY_LANG: Map<String, Set<String>> = mapOf(
    "en" to hashSetOf(
        "the", "and", "you", "that", "was", "for", "are", "with", "his", "they",
        "this", "have", "from", "one", "had", "not", "but", "what", "all", "were",
        "when", "your", "can", "there", "will", "just", "know", "like", "love", "never",
        "don't", "can't", "won't", "i'm", "you're", "we're", "it's",
    ),
    "vi" to hashSetOf(
        "anh", "em", "không", "người", "yêu", "một", "tình", "thương", "nhớ", "lòng",
        "đêm", "mưa", "buồn", "nhau", "mãi", "của", "cho", "với", "như", "khi",
        "nào", "đâu", "vẫn", "còn", "đã", "đang", "sẽ", "chưa", "đừng", "nhưng",
    ),
    "de" to hashSetOf("und", "ich", "nicht", "dich", "mein", "wir", "sind", "dass", "aber", "auch", "noch", "wie", "für", "mit"),
    "es" to hashSetOf("que", "los", "las", "por", "para", "con", "una", "como", "pero", "más", "todo", "cuando", "amor", "eres"),
    "fr" to hashSetOf("les", "des", "que", "pour", "dans", "avec", "plus", "tout", "mais", "comme", "nous", "vous", "suis", "toujours"),
    "it" to hashSetOf("che", "non", "per", "con", "una", "sono", "come", "tutto", "quando", "sempre", "amore", "cuore", "mio", "tuo"),
    "pt" to hashSetOf("que", "não", "com", "para", "uma", "por", "mais", "como", "você", "tudo", "quando", "sempre", "amor", "meu"),
    "id" to hashSetOf("yang", "dan", "aku", "kamu", "kau", "tidak", "tak", "ini", "itu", "untuk", "dengan", "cinta", "hati", "kita"),
    "pl" to hashSetOf("nie", "się", "jest", "jak", "tak", "ale", "tylko", "mnie", "ciebie", "wszystko", "kiedy", "zawsze", "serce"),
    "ro" to hashSetOf("care", "este", "sunt", "pentru", "cum", "dar", "mai", "tot", "când", "mereu", "inima", "iubire", "tine"),
    "tr" to hashSetOf("bir", "ben", "sen", "ama", "gibi", "için", "daha", "çok", "yok", "var", "kalbim", "aşk", "her", "zaman"),
    "nb" to hashSetOf("och", "jeg", "deg", "det", "som", "ikke", "med", "for", "til", "har", "men", "kan", "vil", "altid"),
)

// ═══ Types & Results ═══

enum class DetectedScript {
    LATIN,
    JAPANESE_MIXED,
    HANGUL,
    HAN_ONLY,
    CYRILLIC,
    OTHER,
}

data class ScriptAnalysisResult(
    val primaryScript: DetectedScript,
    val supportsOfflineIcu: Boolean,
    val requiresOnlineTransliteration: Boolean,
    val skipEnhancement: Boolean,
    val icuRuleId: String? = null,
)

// ═══ Detector ═══

object LyricsScriptDetector {

    suspend fun detect(
        lines: List<LyricLine>,
        targetLang: String,
        keepPinyinDiacritics: Boolean = true,
        uiLang: String = targetLang,
    ): ScriptAnalysisResult = withContext(Dispatchers.Default) {
        detectSync(
            texts = lines.map { it.text },
            targetLang = targetLang,
            keepPinyinDiacritics = keepPinyinDiacritics,
            uiLang = uiLang,
        )
    }

    fun detectSync(
        texts: List<String>,
        targetLang: String,
        keepPinyinDiacritics: Boolean = true,
        uiLang: String = targetLang,
    ): ScriptAnalysisResult {
        var totalLetters = 0
        var latinCount = 0
        var kanaCount = 0
        var hanCount = 0
        var hangulCount = 0
        var cyrillicCount = 0
        var arabicCount = 0
        var devanagariCount = 0
        var otherCount = 0

        for (text in texts) {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                i += Character.charCount(cp)
                if (!Character.isLetter(cp)) continue
                totalLetters++
                when (Character.UnicodeScript.of(cp)) {
                    Character.UnicodeScript.LATIN -> latinCount++
                    Character.UnicodeScript.HIRAGANA,
                    Character.UnicodeScript.KATAKANA -> kanaCount++
                    Character.UnicodeScript.HAN -> hanCount++
                    Character.UnicodeScript.HANGUL -> hangulCount++
                    Character.UnicodeScript.CYRILLIC -> cyrillicCount++
                    Character.UnicodeScript.ARABIC -> arabicCount++
                    Character.UnicodeScript.DEVANAGARI -> devanagariCount++
                    else -> otherCount++
                }
            }
        }

        if (totalLetters == 0) {
            return ScriptAnalysisResult(
                primaryScript = DetectedScript.OTHER,
                supportsOfflineIcu = false,
                requiresOnlineTransliteration = false,
                skipEnhancement = true,
            )
        }

        val skipLangs = buildSet {
            normalizeLangCode(targetLang).takeIf { it.isNotEmpty() }?.let(::add)
            normalizeLangCode(uiLang).takeIf { it.isNotEmpty() }?.let(::add)
        }

        if (kanaCount > 0) {
            return ScriptAnalysisResult(
                primaryScript = DetectedScript.JAPANESE_MIXED,
                supportsOfflineIcu = false,
                requiresOnlineTransliteration = true,
                skipEnhancement = "ja" in skipLangs,
            )
        }

        val nonLatinCount = totalLetters - latinCount
        val nonLatinRatio = nonLatinCount.toFloat() / totalLetters.toFloat()
        if (nonLatinRatio >= MIN_NON_LATIN_RATIO) {
            val dominantNonLatin = maxOf(hangulCount, cyrillicCount, hanCount, arabicCount, devanagariCount, otherCount)
            return when (dominantNonLatin) {
                hangulCount -> ScriptAnalysisResult(
                    primaryScript = DetectedScript.HANGUL,
                    supportsOfflineIcu = true,
                    requiresOnlineTransliteration = false,
                    skipEnhancement = "ko" in skipLangs,
                    icuRuleId = ICU_RULE_HANGUL,
                )
                cyrillicCount -> ScriptAnalysisResult(
                    primaryScript = DetectedScript.CYRILLIC,
                    supportsOfflineIcu = true,
                    requiresOnlineTransliteration = false,
                    skipEnhancement = ("ru" in skipLangs) || ("uk" in skipLangs),
                    icuRuleId = ICU_RULE_CYRILLIC,
                )
                hanCount -> ScriptAnalysisResult(
                    primaryScript = DetectedScript.HAN_ONLY,
                    supportsOfflineIcu = true,
                    requiresOnlineTransliteration = false,
                    skipEnhancement = "zh" in skipLangs,
                    icuRuleId = if (keepPinyinDiacritics) ICU_RULE_HAN else ICU_RULE_HAN_ASCII,
                )
                arabicCount -> ScriptAnalysisResult(
                    primaryScript = DetectedScript.OTHER,
                    supportsOfflineIcu = false,
                    requiresOnlineTransliteration = true,
                    skipEnhancement = ("ar" in skipLangs) || ("fa" in skipLangs),
                )
                devanagariCount -> ScriptAnalysisResult(
                    primaryScript = DetectedScript.OTHER,
                    supportsOfflineIcu = false,
                    requiresOnlineTransliteration = true,
                    skipEnhancement = "hi" in skipLangs,
                )
                else -> ScriptAnalysisResult(
                    primaryScript = DetectedScript.OTHER,
                    supportsOfflineIcu = false,
                    requiresOnlineTransliteration = true,
                    skipEnhancement = false,
                )
            }
        }

        val matchesAnySkipLang = skipLangs.any { lang ->
            matchesLatinTargetLanguage(texts, lang, latinCount)
        }
        return ScriptAnalysisResult(
            primaryScript = DetectedScript.LATIN,
            supportsOfflineIcu = false,
            requiresOnlineTransliteration = false,
            skipEnhancement = matchesAnySkipLang,
        )
    }

    /**
     * Returns `true` when [text] contains at least one letter outside Latin/Common/Inherited scripts
     * (e.g. Hiragana, Katakana, Kanji/Han, Hangul, Cyrillic, Arabic, Devanagari).
     */
    fun hasNonLatinLetters(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (!Character.isLetter(cp)) continue
            val script = Character.UnicodeScript.of(cp)
            if (script != Character.UnicodeScript.LATIN &&
                script != Character.UnicodeScript.COMMON &&
                script != Character.UnicodeScript.INHERITED
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Drops transliteration when the source line has no non-Latin characters or when the provider
     * echoes the original line unchanged.
     */
    fun sanitizeTransliteration(sourceText: String, rawTransliteration: String?): String? {
        val cleanedTr = rawTransliteration?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanedSource = sourceText.trim()
        if (!hasNonLatinLetters(cleanedSource)) return null
        if (cleanedTr.equals(cleanedSource, ignoreCase = true)) return null
        return cleanedTr
    }

    // ═══ Private Helpers ═══

    private fun normalizeLangCode(raw: String): String {
        val base = raw.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        return when (base) {
            "in" -> "id"
            "no" -> "nb"
            else -> base
        }
    }

    private fun matchesLatinTargetLanguage(
        texts: List<String>,
        normalizedLang: String,
        latinLetterCount: Int,
    ): Boolean {
        if (latinLetterCount <= 0 || normalizedLang.isBlank()) return false
        return when (normalizedLang) {
            "vi" -> hasVietnameseDiacritics(texts, latinLetterCount) || matchesStopwords(texts, "vi")
            "en" -> !hasVietnameseDiacritics(texts, latinLetterCount) && matchesStopwords(texts, "en", rejectHeavyNonAscii = true)
            else -> matchesStopwords(texts, normalizedLang)
        }
    }

    private fun hasVietnameseDiacritics(texts: List<String>, latinLetterCount: Int): Boolean {
        var vietSpecificCount = 0
        for (text in texts) {
            for (ch in text) {
                if (isVietnameseSpecificChar(ch)) vietSpecificCount++
            }
        }
        return (vietSpecificCount >= MIN_VIETNAMESE_SPECIFIC_CHARS) ||
            ((vietSpecificCount.toFloat() / latinLetterCount.toFloat()) >= MIN_VIETNAMESE_DIACRITIC_RATIO)
    }

    private fun isVietnameseSpecificChar(ch: Char): Boolean = when (ch.code) {
        0x0102, 0x0103,
        0x0110, 0x0111,
        0x01A0, 0x01A1,
        0x01AF, 0x01B0,
        in 0x1EA0..0x1EF9 -> true
        else -> false
    }

    private fun matchesStopwords(
        texts: List<String>,
        lang: String,
        rejectHeavyNonAscii: Boolean = false,
    ): Boolean {
        val stopwords = LATIN_STOPWORDS_BY_LANG[lang] ?: return false
        var totalWords = 0
        var stopwordHits = 0
        var nonAsciiLatin = 0
        for (text in texts) {
            if (rejectHeavyNonAscii) {
                for (ch in text) {
                    if (ch.code > 0x7F && Character.isLetter(ch)) nonAsciiLatin++
                }
            }
            val words = text.lowercase(Locale.ROOT).split(Regex("""[^\p{L}']+"""))
            for (w in words) {
                if (w.length < 2) continue
                totalWords++
                if (w in stopwords) stopwordHits++
            }
        }
        if (totalWords < 4) return false
        if (rejectHeavyNonAscii && nonAsciiLatin > totalWords / 3) return false
        return (stopwordHits.toFloat() / totalWords.toFloat()) >= MIN_STOPWORD_RATIO
    }
}
