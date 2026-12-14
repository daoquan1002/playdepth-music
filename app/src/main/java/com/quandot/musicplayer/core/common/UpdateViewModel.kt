/**
 * UpdateViewModel — Manages GitHub release check queries, skipped version preferences, and manual APK download states.
 *
 * @remarks
 * Encapsulates version comparisons and update notifications, persisting user-skipped version codes
 * in [UpdatePreferencesStore] so release prompts do not re-appear repeatedly across app launches.
 *
 * @see UpdateRepository
 * @see UpdateInfo
 */
package com.quandot.musicplayer.core.common

// External SDK / Jetpack / third-party libraries
import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Internal modules
import com.quandot.musicplayer.core.network.UpdateCheckResult
import com.quandot.musicplayer.core.network.UpdateInfo
import com.quandot.musicplayer.core.network.UpdateRepository

// ═══ Preferences Store & State Models ═══
interface UpdatePreferencesStore {
    fun getSkippedVersionCode(): Int
    fun setSkippedVersionCode(versionCode: Int)
}

class SharedPrefsUpdatePreferencesStore(context: Context) : UpdatePreferencesStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getSkippedVersionCode(): Int = prefs.getInt(KEY_SKIPPED_VERSION_CODE, NO_SKIPPED_VERSION)

    override fun setSkippedVersionCode(versionCode: Int) {
        prefs.edit { putInt(KEY_SKIPPED_VERSION_CODE, versionCode) }
    }

    companion object {
        private const val PREFS_NAME = "playdepth_update_prefs"
        private const val KEY_SKIPPED_VERSION_CODE = "skipped_version_code"
        const val NO_SKIPPED_VERSION = -1
    }
}

sealed interface ManualUpdateStatus {
    data object UpToDate : ManualUpdateStatus
    data object Error : ManualUpdateStatus
    data class Available(val versionName: String) : ManualUpdateStatus
}

data class UpdateUiState(
    val pendingUpdate: UpdateInfo? = null,
    val isCheckingManual: Boolean = false,
    val manualStatus: ManualUpdateStatus? = null,
)

/**
 * Pure-Kotlin state coordinator for startup and manual update checks,
 * separated from [AndroidViewModel] for deterministic unit testing.
 */
class UpdateStateController(
    private val repository: UpdateRepository,
    private val preferencesStore: UpdatePreferencesStore,
    private val scope: CoroutineScope
) {
    private val _uiState = MutableStateFlow(UpdateUiState())
    val uiState: StateFlow<UpdateUiState> = _uiState.asStateFlow()

    private var hasCheckedStartup = false

    fun checkAutomaticallyOnStartup() {
        if (hasCheckedStartup) return
        hasCheckedStartup = true

        scope.launch {
            when (val result = repository.checkForUpdate()) {
                is UpdateCheckResult.Available -> {
                    val skippedVersion = preferencesStore.getSkippedVersionCode()
                    if (result.info.forceUpdate || result.info.versionCode != skippedVersion) {
                        _uiState.update { it.copy(pendingUpdate = result.info) }
                    }
                }
                UpdateCheckResult.UpToDate,
                is UpdateCheckResult.Error -> {
                    // Silent on startup when up-to-date or unreachable.
                }
            }
        }
    }

    fun checkManuallyFromAbout() {
        if (_uiState.value.isCheckingManual) return

        _uiState.update { it.copy(isCheckingManual = true, manualStatus = null) }
        scope.launch {
            when (val result = repository.checkForUpdate()) {
                is UpdateCheckResult.Available -> {
                    _uiState.update {
                        it.copy(
                            isCheckingManual = false,
                            pendingUpdate = result.info,
                            manualStatus = ManualUpdateStatus.Available(result.info.versionName)
                        )
                    }
                }
                UpdateCheckResult.UpToDate -> {
                    _uiState.update {
                        it.copy(
                            isCheckingManual = false,
                            manualStatus = ManualUpdateStatus.UpToDate
                        )
                    }
                }
                is UpdateCheckResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isCheckingManual = false,
                            manualStatus = ManualUpdateStatus.Error
                        )
                    }
                }
            }
        }
    }

    fun dismissUpdateDialog(skipVersion: Boolean) {
        val current = _uiState.value.pendingUpdate ?: return
        if (current.forceUpdate) return

        if (skipVersion) {
            preferencesStore.setSkippedVersionCode(current.versionCode)
        }
        _uiState.update { it.copy(pendingUpdate = null) }
    }
}

class UpdateViewModel(application: Application) : AndroidViewModel(application) {
    private val controller = UpdateStateController(
        repository = UpdateRepository(),
        preferencesStore = SharedPrefsUpdatePreferencesStore(application),
        scope = viewModelScope
    )

    val uiState: StateFlow<UpdateUiState> = controller.uiState

    fun checkAutomaticallyOnStartup() = controller.checkAutomaticallyOnStartup()

    fun checkManuallyFromAbout() = controller.checkManuallyFromAbout()

    fun dismissUpdateDialog(skipVersion: Boolean) = controller.dismissUpdateDialog(skipVersion)
}
