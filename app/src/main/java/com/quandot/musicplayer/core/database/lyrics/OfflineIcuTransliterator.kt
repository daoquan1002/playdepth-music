/** OfflineIcuTransliterator — Zero-dependency offline transliteration backed by Android ICU. */
package com.quandot.musicplayer.core.database.lyrics

import android.icu.text.Transliterator
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

import com.quandot.musicplayer.core.common.PDLog

import com.quandot.musicplayer.core.model.EnhancementSource
import com.quandot.musicplayer.core.model.LyricDocument

// ═══ Constants ═══
private val MULTI_SPACE_REGEX = Regex("""[ \t]{2,}""")

// ═══ Offline ICU Engine ═══

object OfflineIcuTransliterator {

    private val transliteratorCache = ConcurrentHashMap<String, Transliterator>()

    /**
     * Returns `true` when Android's built-in ICU Transliterator API is available on this device.
     */
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /**
     * Transliterates all eligible lines of [document] in a single pass on `Dispatchers.Default`.
     * Existing embedded transliterations are preserved untouched.
     */
    suspend fun transliterate(
        document: LyricDocument,
        analysis: ScriptAnalysisResult,
    ): LyricDocument = withContext(Dispatchers.Default) {
        if (!isSupported() || !analysis.supportsOfflineIcu) return@withContext document
        val ruleId = analysis.icuRuleId ?: return@withContext document
        val engine = getOrCreateTransliterator(ruleId) ?: return@withContext document

        var anyUpdated = false
        val updatedLines = document.lines.map { line ->
            coroutineContext.ensureActive()
            if (line.text.isBlank() || !line.romanization.isNullOrBlank()) {
                line
            } else {
                val transliterated = runCatching {
                    engine.transliterate(line.text)
                        .replace(MULTI_SPACE_REGEX, " ")
                        .trim()
                }.getOrNull()

                if (!transliterated.isNullOrBlank() && !transliterated.equals(line.text.trim(), ignoreCase = true)) {
                    anyUpdated = true
                    line.copy(romanization = transliterated)
                } else {
                    line
                }
            }
        }

        if (!anyUpdated) return@withContext document
        val nextSource = if (document.enhancementSource == EnhancementSource.EMBEDDED) {
            EnhancementSource.EMBEDDED
        } else {
            EnhancementSource.ICU_OFFLINE
        }
        document.copy(
            lines = updatedLines,
            enhancementSource = nextSource,
        )
    }

    // ═══ Private Helpers ═══

    private fun getOrCreateTransliterator(ruleId: String): Transliterator? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        transliteratorCache[ruleId]?.let { return it }
        return runCatching {
            Transliterator.getInstance(ruleId).also { transliteratorCache[ruleId] = it }
        }.onFailure { err ->
            PDLog.w(PDLog.UI, "ICU_TRANSLIT_INIT_ERR", "rule=$ruleId err=${err.message}")
        }.getOrNull()
    }
}
