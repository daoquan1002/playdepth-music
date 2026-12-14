/**
 * LyricsEnhancementProvider — Strategy contract for online lyrics transliteration & translation.
 *
 * @remarks
 * Enforces single-request whole-song batching indexed by `0..N-1` (stripped of timestamps and
 * metadata) and cooperative OkHttp cancellation via [awaitCancellable] so rapid track skips
 * immediately abort in-flight HTTP calls.
 *
 * @see FreeTranslateProvider
 * @see ByokAiProvider
 */
package com.quandot.musicplayer.core.network.lyrics

// External SDK / Jetpack / third-party libraries
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// Internal modules
import com.quandot.musicplayer.core.database.lyrics.ScriptAnalysisResult

// Domain models & theme tokens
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

// ═══ Cooperative OkHttp Suspension Helper ═══

/**
 * Awaits an OkHttp [Call] asynchronously and cancels the underlying socket immediately when
 * the calling coroutine is cancelled (e.g. user skips to another track).
 */
internal suspend fun Call.awaitCancellable(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        runCatching { cancel() }
    }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) {
                cont.resumeWithException(e)
            }
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isCancelled) {
                response.close()
                return
            }
            cont.resume(response)
        }
    })
}
