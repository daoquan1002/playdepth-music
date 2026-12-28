package com.quandot.musicplayer.core.network

import com.quandot.musicplayer.BuildConfig
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

import com.quandot.musicplayer.core.network.awaitCancellable
import com.quandot.musicplayer.core.network.isLoopbackHost
import com.quandot.musicplayer.core.network.readUtf8Bounded

data class UpdateInfo(
    val versionName: String,
    val versionCode: Int,
    val downloadUrl: String,
    val changelog: String,
    val forceUpdate: Boolean
)

sealed interface UpdateCheckResult {
    data class Available(val info: UpdateInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

/**
 * Fetches and parses the remote `version.json` manifest to determine if a newer
 * release of PlayDepth is available.
 */
class UpdateRepository(
    private val versionJsonUrl: String = DEFAULT_VERSION_JSON_URL,
    private val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    private val client: OkHttpClient = defaultClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    suspend fun checkForUpdate(): UpdateCheckResult = withContext(ioDispatcher) {
        try {
            val requestUrl = buildCacheBustedUrl(versionJsonUrl, clock())
            val parsedRequestUrl = requestUrl.toHttpUrlOrNull()
                ?: return@withContext UpdateCheckResult.Error("Invalid update URL")
            if (!parsedRequestUrl.isHttps && !isLoopbackHost(parsedRequestUrl.host)) {
                return@withContext UpdateCheckResult.Error("Insecure update URL")
            }
            val request = Request.Builder()
                .url(parsedRequestUrl)
                .get()
                .header("Accept", "application/json")
                .header("Cache-Control", "no-cache")
                .build()

            client.newCall(request).awaitCancellable().use { response ->
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("HTTP ${response.code}")
                }
                val body = response.body?.readUtf8Bounded(MAX_VERSION_PAYLOAD_BYTES).orEmpty()
                if (body.isBlank()) {
                    return@withContext UpdateCheckResult.Error("Empty response body")
                }
                parseVersionPayload(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            UpdateCheckResult.Error(e.message ?: e::class.java.simpleName)
        }
    }

    internal fun parseVersionPayload(payload: String): UpdateCheckResult {
        val root = json.parseToJsonElement(payload).jsonObject
        val remoteVersionName = root["version"]
            ?.takeUnless { it is JsonNull }
            ?.jsonPrimitive
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return UpdateCheckResult.Error("Missing or invalid 'version' field")

        val remoteVersionCode = root["versionCode"]
            ?.takeUnless { it is JsonNull }
            ?.jsonPrimitive
            ?.intOrNull
            ?.takeIf { it > 0 }
            ?: return UpdateCheckResult.Error("Missing or invalid 'versionCode' field")

        val downloadUrl = root["url"]
            ?.takeUnless { it is JsonNull }
            ?.jsonPrimitive
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_RELEASE_URL
        val parsedDownloadUrl = downloadUrl.toHttpUrlOrNull()
        if (parsedDownloadUrl == null || !parsedDownloadUrl.isHttps) {
            return UpdateCheckResult.Error("Insecure download URL")
        }

        val forceUpdate = root["forceUpdate"]
            ?.takeUnless { it is JsonNull }
            ?.jsonPrimitive
            ?.booleanOrNull
            ?: false

        val changelog = root["changelog"]
            ?.takeUnless { it is JsonNull }
            ?.jsonPrimitive
            ?.contentOrNull
            ?.trim()
            ?: ""

        return if (remoteVersionCode > currentVersionCode) {
            UpdateCheckResult.Available(
                UpdateInfo(
                    versionName = remoteVersionName,
                    versionCode = remoteVersionCode,
                    downloadUrl = downloadUrl,
                    changelog = changelog,
                    forceUpdate = forceUpdate
                )
            )
        } else {
            UpdateCheckResult.UpToDate
        }
    }

    private fun buildCacheBustedUrl(baseUrl: String, timestampMs: Long): String {
        val parsed = baseUrl.toHttpUrlOrNull()
        return if (parsed != null) {
            parsed.newBuilder()
                .setQueryParameter("t", timestampMs.toString())
                .build()
                .toString()
        } else {
            val separator = if ('?' in baseUrl) '&' else '?'
            "$baseUrl${separator}t=$timestampMs"
        }
    }

    companion object {
        const val DEFAULT_VERSION_JSON_URL =
            "https://raw.githubusercontent.com/daoquan1002/playdepth-music/refs/heads/main/version.json"
        const val DEFAULT_RELEASE_URL =
            "https://github.com/daoquan1002/playdepth-music/releases/latest"
        private const val TIMEOUT_MS = 5_000L
        private const val CALL_TIMEOUT_MS = 15_000L
        private const val MAX_VERSION_PAYLOAD_BYTES = 256 * 1024

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun defaultClient(): OkHttpClient = NetworkClients.sharedBaseClient.newBuilder()
            .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }
}
