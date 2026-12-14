package com.quandot.musicplayer.core.designsystem.components.lyrics

import com.quandot.musicplayer.core.model.LyricsDisplayMode
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LyricsDisplayModeTest {

    @Test
    fun defaultConfig_disablesBothAutoTransliterateAndAutoTranslate() {
        val config = LyricsEnhancementConfig()
        assertFalse(config.autoTransliterate)
        assertFalse(config.autoTranslate)
        assertFalse(config.isAnyEnhancementEnabled)
    }

    @Test
    fun resolveEffectiveDisplayMode_autoTransliterateOnly_fallsBackToOriginalOnLatinLyrics() {
        // Non-Latin lyrics -> transliteration
        assertEquals(
            LyricsDisplayMode.WITH_TRANSLITERATION,
            resolveEffectiveDisplayMode(
                preferred = LyricsDisplayMode.WITH_TRANSLITERATION,
                canTransliterate = true,
                canTranslate = true,
                allowTranslationFallback = false,
            ),
        )
        // Latin lyrics when autoTranslate is OFF -> fall back to ORIGINAL_ONLY (not WITH_TRANSLATION)
        assertEquals(
            LyricsDisplayMode.ORIGINAL_ONLY,
            resolveEffectiveDisplayMode(
                preferred = LyricsDisplayMode.WITH_TRANSLITERATION,
                canTransliterate = false,
                canTranslate = true,
                allowTranslationFallback = false,
            ),
        )
    }

    @Test
    fun resolveEffectiveDisplayMode_autoTranslateAndFullModes_resolveAsExpected() {
        assertEquals(
            LyricsDisplayMode.WITH_TRANSLATION,
            resolveEffectiveDisplayMode(
                preferred = LyricsDisplayMode.WITH_TRANSLATION,
                canTransliterate = false,
                canTranslate = true,
                allowTranslationFallback = true,
            ),
        )
        assertEquals(
            LyricsDisplayMode.FULL,
            resolveEffectiveDisplayMode(
                preferred = LyricsDisplayMode.FULL,
                canTransliterate = true,
                canTranslate = true,
                allowTranslationFallback = true,
            ),
        )
        assertEquals(
            LyricsDisplayMode.WITH_TRANSLATION,
            resolveEffectiveDisplayMode(
                preferred = LyricsDisplayMode.FULL,
                canTransliterate = false,
                canTranslate = true,
                allowTranslationFallback = true,
            ),
        )
    }

    @Test
    fun nextAvailableDisplayMode_cyclesAllFourModesOnNonLatinAndTwoModesOnLatin() {
        // Non-Latin: ORIGINAL -> TRANSLIT -> TRANSLATE -> FULL -> ORIGINAL
        assertEquals(
            LyricsDisplayMode.WITH_TRANSLITERATION,
            nextAvailableDisplayMode(LyricsDisplayMode.ORIGINAL_ONLY, canTransliterate = true, canTranslate = true),
        )
        assertEquals(
            LyricsDisplayMode.WITH_TRANSLATION,
            nextAvailableDisplayMode(LyricsDisplayMode.WITH_TRANSLITERATION, canTransliterate = true, canTranslate = true),
        )
        assertEquals(
            LyricsDisplayMode.FULL,
            nextAvailableDisplayMode(LyricsDisplayMode.WITH_TRANSLATION, canTransliterate = true, canTranslate = true),
        )
        assertEquals(
            LyricsDisplayMode.ORIGINAL_ONLY,
            nextAvailableDisplayMode(LyricsDisplayMode.FULL, canTransliterate = true, canTranslate = true),
        )

        // Latin foreign: ORIGINAL -> TRANSLATE -> ORIGINAL
        assertEquals(
            LyricsDisplayMode.WITH_TRANSLATION,
            nextAvailableDisplayMode(LyricsDisplayMode.ORIGINAL_ONLY, canTransliterate = false, canTranslate = true),
        )
        assertEquals(
            LyricsDisplayMode.ORIGINAL_ONLY,
            nextAvailableDisplayMode(LyricsDisplayMode.WITH_TRANSLATION, canTransliterate = false, canTranslate = true),
        )
    }
}
