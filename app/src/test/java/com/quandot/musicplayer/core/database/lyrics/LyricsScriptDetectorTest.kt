package com.quandot.musicplayer.core.database.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsScriptDetectorTest {

    @Test
    fun detect_japaneseKanjiWithKana_requiresOnlineTransliteration() {
        val result = LyricsScriptDetector.detectSync(
            texts = listOf("桜舞う春の空", "君の名を呼ぶ"),
            targetLang = "vi",
        )
        assertEquals(DetectedScript.JAPANESE_MIXED, result.primaryScript)
        assertTrue(result.requiresOnlineTransliteration)
        assertFalse(result.supportsOfflineIcu)
        assertFalse(result.skipEnhancement)
        assertNull(result.icuRuleId)
    }

    @Test
    fun detect_koreanHangul_supportsOfflineIcuHangulLatin() {
        val result = LyricsScriptDetector.detectSync(
            texts = listOf("사랑해요 그대여", "밤하늘의 별처럼"),
            targetLang = "vi",
        )
        assertEquals(DetectedScript.HANGUL, result.primaryScript)
        assertTrue(result.supportsOfflineIcu)
        assertFalse(result.requiresOnlineTransliteration)
        assertEquals("Hangul-Latin", result.icuRuleId)
    }

    @Test
    fun detect_pureChineseHan_supportsOfflineIcuWithAndWithoutDiacritics() {
        val withTones = LyricsScriptDetector.detectSync(
            texts = listOf("月亮代表我的心", "你问我爱你有多深"),
            targetLang = "vi",
            keepPinyinDiacritics = true,
        )
        assertEquals(DetectedScript.HAN_ONLY, withTones.primaryScript)
        assertTrue(withTones.supportsOfflineIcu)
        assertEquals("Han-Latin", withTones.icuRuleId)

        val asciiOnly = LyricsScriptDetector.detectSync(
            texts = listOf("月亮代表我的心"),
            targetLang = "vi",
            keepPinyinDiacritics = false,
        )
        assertEquals("Han-Latin; Latin-ASCII", asciiOnly.icuRuleId)
    }

    @Test
    fun detect_russianCyrillic_supportsOfflineIcuCyrillicLatin() {
        val result = LyricsScriptDetector.detectSync(
            texts = listOf("Миллион алых роз", "Из окна видишь ты"),
            targetLang = "en",
        )
        assertEquals(DetectedScript.CYRILLIC, result.primaryScript)
        assertTrue(result.supportsOfflineIcu)
        assertEquals("Cyrillic-Latin", result.icuRuleId)
    }

    @Test
    fun detect_vietnameseLatinTargetingVietnamese_skipsEnhancement() {
        val result = LyricsScriptDetector.detectSync(
            texts = listOf("Đêm nay ánh trăng sáng trên đường về", "Người ơi đừng quên lời hẹn ước"),
            targetLang = "vi",
        )
        assertEquals(DetectedScript.LATIN, result.primaryScript)
        assertFalse(result.supportsOfflineIcu)
        assertFalse(result.requiresOnlineTransliteration)
        assertTrue(result.skipEnhancement)
    }

    @Test
    fun detect_englishLatinTargetingVietnamese_allowsTranslationOnly() {
        val result = LyricsScriptDetector.detectSync(
            texts = listOf("Yesterday all my troubles seemed so far away", "Now it looks as though they're here to stay"),
            targetLang = "vi",
        )
        assertEquals(DetectedScript.LATIN, result.primaryScript)
        assertFalse(result.supportsOfflineIcu)
        assertFalse(result.requiresOnlineTransliteration)
        assertFalse(result.skipEnhancement)
    }

    @Test
    fun detect_lyricsMatchingAppUiLanguage_skipsTranslationButKeepsTransliterationForNonLatin() {
        val jpResult = LyricsScriptDetector.detectSync(
            texts = listOf("桜舞う春の空", "君の名を呼ぶ"),
            targetLang = "en",
            uiLang = "ja",
        )
        assertTrue(jpResult.skipEnhancement)
        assertTrue(jpResult.requiresOnlineTransliteration)

        val koResult = LyricsScriptDetector.detectSync(
            texts = listOf("사랑해요 그대여"),
            targetLang = "en",
            uiLang = "ko",
        )
        assertTrue(koResult.skipEnhancement)
        assertTrue(koResult.supportsOfflineIcu)

        val viResult = LyricsScriptDetector.detectSync(
            texts = listOf("Đêm nay ánh trăng sáng", "Anh nhớ em nhiều lắm"),
            targetLang = "en",
            uiLang = "vi",
        )
        assertTrue(viResult.skipEnhancement)
    }

    @Test
    fun hasNonLatinLetters_andSanitizeTransliteration_filterPureLatinAndEchoedLines() {
        assertFalse(LyricsScriptDetector.hasNonLatinLetters("I love you forever! 2026"))
        assertFalse(LyricsScriptDetector.hasNonLatinLetters("Yeah, oh-oh..."))
        assertTrue(LyricsScriptDetector.hasNonLatinLetters("桜が舞う"))
        assertTrue(LyricsScriptDetector.hasNonLatinLetters("君の I love you"))
        assertTrue(LyricsScriptDetector.hasNonLatinLetters("사랑해요"))

        assertNull(LyricsScriptDetector.sanitizeTransliteration("I love you", "I love you"))
        assertNull(LyricsScriptDetector.sanitizeTransliteration("Yeah, baby", "yeah, baby"))
        assertNull(LyricsScriptDetector.sanitizeTransliteration("桜が舞う", "桜が舞う"))
        assertEquals("Sakura ga mau", LyricsScriptDetector.sanitizeTransliteration("桜が舞う", " Sakura ga mau "))
        assertEquals("Kimi no I love you", LyricsScriptDetector.sanitizeTransliteration("君の I love you", "Kimi no I love you"))
    }
}
