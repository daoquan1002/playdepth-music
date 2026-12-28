/** LyricsEnhancementProvider — Strategy contract for online lyrics transliteration & translation. */
package com.quandot.musicplayer.core.network.lyrics

import kotlinx.serialization.Serializable

import com.quandot.musicplayer.core.database.lyrics.ScriptAnalysisResult
import com.quandot.musicplayer.core.network.awaitCancellable

import com.quandot.musicplayer.core.model.EnhancementSource

// ═══ Contracts & Models ═══

@Serializable
data class LineEnhancement(
    val tr: String? = null,
    val tl: String? = null,
)

data class EnhancementRequest(
    val lines: List<String>,
    val targetLang: String,
    val needTransliteration: Boolean,
    val needTranslation: Boolean,
    val scriptAnalysis: ScriptAnalysisResult,
)

interface LyricsEnhancementProvider {
    val sourceType: EnhancementSource
    suspend fun enhance(request: EnhancementRequest): Result<Map<Int, LineEnhancement>>
    suspend fun testConnection(): Result<String>
}
