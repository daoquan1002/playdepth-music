/** WebDavAccountRepository — Persisted WebDAV server profiles and scan-folder selections. */
package com.quandot.musicplayer.core.network.webdav

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

import com.quandot.musicplayer.core.common.PDLog

import com.quandot.musicplayer.core.model.WebDavAccount

// ═══ Constants ═══
private const val PREFS_NAME = "playdepth_webdav_accounts"
private const val KEY_ACCOUNTS_JSON = "accounts_json"

// ═══ Account Repository ═══
class WebDavAccountRepository private constructor(
    private val prefs: SharedPreferences,
    private val vault: WebDavCredentialVault
) {
    companion object {
        @Volatile
        private var instance: WebDavAccountRepository? = null

        fun getInstance(context: Context): WebDavAccountRepository {
            return instance ?: synchronized(this) {
                instance ?: WebDavAccountRepository(
                    prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                    vault = WebDavCredentialVault(context.applicationContext)
                ).also { instance = it }
            }
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val writeLock = Any()

    private val _accounts = MutableStateFlow(loadPersistedAccounts())
    val accounts: StateFlow<List<WebDavAccount>> = _accounts.asStateFlow()

    fun getAccount(accountId: String): WebDavAccount? =
        _accounts.value.firstOrNull { it.id == accountId }

    fun getCredentials(accountId: String): Pair<WebDavAccount, String>? {
        val account = getAccount(accountId) ?: return null
        val password = vault.getPassword(accountId).orEmpty()
        return account to password
    }

    /**
     * Exports all persisted [WebDavAccount] profiles paired with their decrypted passwords
     * (preserving `null` when unavailable) for inclusion in an encrypted backup payload.
     */
    fun exportAccountsWithPasswords(): List<Pair<WebDavAccount, String?>> =
        _accounts.value.map { account -> account to vault.getPassword(account.id) }

    /**
     * Restores WebDAV accounts and passwords from a backup, matching existing entries by ID or
     * canonical `(serverUrl, basePath, username)` identity. Returns a map of `oldAccountId ->
     * resolvedAccountId` so restored playlists and history can re-link `webdav://` track URIs.
     */
    fun restoreAccountsFromBackup(
        entries: List<Pair<WebDavAccount, String?>>
    ): Map<String, String> {
        if (entries.isEmpty()) return emptyMap()
        val idRemap = LinkedHashMap<String, String>(entries.size)
        synchronized(writeLock) {
            val current = _accounts.value.toMutableList()
            for ((rawAccount, password) in entries) {
                val tentativeId = rawAccount.id.ifBlank { UUID.randomUUID().toString() }
                val normalized = normalizeAccount(rawAccount, tentativeId)
                val matchIdx = current.indexOfFirst { existing ->
                    existing.id == normalized.id || (
                        existing.serverUrl.equals(normalized.serverUrl, ignoreCase = true) &&
                            existing.basePath == normalized.basePath &&
                            existing.username == normalized.username
                        )
                }
                val resolvedId = if (matchIdx >= 0) current[matchIdx].id else normalized.id
                if (rawAccount.id.isNotBlank()) {
                    idRemap[rawAccount.id] = resolvedId
                }
                val mergedAccount = if (matchIdx >= 0) {
                    val existing = current[matchIdx]
                    normalized.copy(
                        id = resolvedId,
                        scanFolders = (existing.scanFolders + normalized.scanFolders).distinct(),
                        createdAt = minOf(
                            existing.createdAt.takeIf { it > 0L } ?: normalized.createdAt,
                            normalized.createdAt.takeIf { it > 0L } ?: existing.createdAt
                        ),
                        lastSyncedAt = maxOf(existing.lastSyncedAt, normalized.lastSyncedAt)
                    )
                } else {
                    normalized
                }

                if (password != null) {
                    runCatching { vault.savePassword(resolvedId, password) }
                        .onFailure { err ->
                            PDLog.e(PDLog.SCANNER, "WEBDAV_RESTORE_PWD_ERR", "id=$resolvedId err=${err.message}")
                        }
                }
                if (matchIdx >= 0) {
                    current[matchIdx] = mergedAccount
                } else {
                    current.add(mergedAccount)
                }
            }
            persistAccountsLocked(current)
        }
        return idRemap
    }

    /**
     * Creates or updates a [WebDavAccount]. When [password] is `null` during an edit, the
     * existing encrypted password in [WebDavCredentialVault] is preserved untouched.
     */
    fun upsertAccount(account: WebDavAccount, password: String?): WebDavAccount {
        val resolvedId = account.id.ifBlank { UUID.randomUUID().toString() }
        val normalized = normalizeAccount(account, resolvedId)

        if (password != null) {
            vault.savePassword(resolvedId, password)
        }

        synchronized(writeLock) {
            val current = _accounts.value.toMutableList()
            val idx = current.indexOfFirst { it.id == resolvedId }
            if (idx >= 0) {
                current[idx] = normalized
            } else {
                current.add(normalized)
            }
            persistAccountsLocked(current)
        }
        return normalized
    }

    private fun normalizeAccount(account: WebDavAccount, resolvedId: String): WebDavAccount {
        val normalizedUrl = WebDavUrlUtils.normalizeServerUrl(account.serverUrl)
        val originHost = WebDavUrlUtils.extractOriginHost(normalizedUrl)
        val keepPin = account.hasValidSslPinForHost(originHost)
        return account.copy(
            id = resolvedId,
            alias = account.alias.trim().ifBlank { originHost ?: "Cloud" },
            serverUrl = normalizedUrl,
            basePath = WebDavUrlUtils.normalizeRemotePath(account.basePath),
            username = account.username.trim(),
            timeoutSeconds = account.timeoutSeconds.coerceIn(5, 120),
            scanFolders = account.scanFolders.map { WebDavUrlUtils.normalizeRemotePath(it) }.distinct(),
            createdAt = if (account.createdAt > 0L) account.createdAt else System.currentTimeMillis(),
            pinnedCertSha256 = if (keepPin) account.pinnedCertSha256 else null,
            pinnedCertHost = if (keepPin) account.pinnedCertHost else null,
            pinnedCertSubject = if (keepPin) account.pinnedCertSubject else null,
            pinnedCertDerBase64 = if (keepPin) account.pinnedCertDerBase64 else null,
        )
    }

    fun deleteAccount(accountId: String) {
        vault.deletePassword(accountId)
        synchronized(writeLock) {
            val updated = _accounts.value.filterNot { it.id == accountId }
            persistAccountsLocked(updated)
        }
    }

    fun toggleScanFolder(accountId: String, remotePath: String): Boolean {
        val normPath = WebDavUrlUtils.normalizeRemotePath(remotePath)
        var added = false
        synchronized(writeLock) {
            val updated = _accounts.value.map { acc ->
                if (acc.id != accountId) {
                    acc
                } else {
                    val exists = acc.scanFolders.any { it == normPath }
                    val nextFolders = if (exists) {
                        added = false
                        acc.scanFolders.filterNot { it == normPath }
                    } else {
                        added = true
                        acc.scanFolders + normPath
                    }
                    acc.copy(scanFolders = nextFolders)
                }
            }
            persistAccountsLocked(updated)
        }
        return added
    }

    fun updateLastSyncedAt(accountId: String, epochMs: Long) {
        synchronized(writeLock) {
            val updated = _accounts.value.map { acc ->
                if (acc.id == accountId) acc.copy(lastSyncedAt = epochMs) else acc
            }
            persistAccountsLocked(updated)
        }
    }

    private fun loadPersistedAccounts(): List<WebDavAccount> {
        val raw = prefs.getString(KEY_ACCOUNTS_JSON, null)?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<WebDavAccount>>(raw)
        }.onFailure { err ->
            PDLog.e(PDLog.SCANNER, "WEBDAV_ACCOUNTS_LOAD_ERR", "err=${err.message}")
        }.getOrDefault(emptyList())
    }

    @SuppressLint("ApplySharedPref")
    private fun persistAccountsLocked(list: List<WebDavAccount>) {
        val encoded = json.encodeToString(list)
        prefs.edit(commit = true) { putString(KEY_ACCOUNTS_JSON, encoded) }
        _accounts.value = list
    }
}
