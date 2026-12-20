package com.homestock.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.remote.dto.AppVersionDto
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/**
 * State machine driving the update dialog shown at app start.
 *
 * Idle → (server has newer version) → Available
 * Available → Downloading → ReadyToInstall (intent fires installer)
 * Any → Error (user can retry or dismiss)
 * User-dismissed states return to Idle.
 */
sealed interface UpdateState {
    data object Idle : UpdateState
    data class Available(val info: AppVersionDto) : UpdateState
    data class Downloading(val info: AppVersionDto) : UpdateState
    data class ReadyToInstall(val info: AppVersionDto, val file: File) : UpdateState
    data class Error(val message: String) : UpdateState
}

@HiltViewModel
class UpdateViewModel @Inject constructor(
    private val manager: UpdateManager,
) : ViewModel() {

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    val currentVersionName: String get() = manager.currentVersionName
    val currentVersionCode: Int get() = manager.currentVersionCode

    // The check runs once per ViewModel (i.e. once per app launch): a
    // rotation or recomposition must not re-open a dialog the user dismissed.
    private var checkStarted = false
    private var downloadJob: Job? = null
    private var installJob: Job? = null

    init {
        checkOnce()
    }

    /** Runs once per app launch (idempotent). Silent if no update or the server is down. */
    fun checkOnce() {
        if (checkStarted) return
        checkStarted = true
        viewModelScope.launch {
            val info = manager.checkForUpdate() ?: return@launch
            if (_state.value is UpdateState.Idle) _state.value = UpdateState.Available(info)
        }
    }

    fun download(info: AppVersionDto) {
        if (downloadJob?.isActive == true) return
        downloadJob = viewModelScope.launch {
            _state.value = UpdateState.Downloading(info)
            runCatching { manager.downloadAndVerifyApk(info.sha256) }
                .onSuccess { file -> _state.value = UpdateState.ReadyToInstall(info, file) }
                .onFailure { e ->
                    _state.value = UpdateState.Error(
                        e.message ?: "Téléchargement échoué",
                    )
                }
        }
    }

    /**
     * Re-verifies the APK (package, version, signature) then hands it to the
     * OS installer. Caller must have ensured [canInstallPackages] returns
     * true (or routed the user through [openInstallSettings]). Goes back to
     * Idle once the installer is launched, or to Error if the APK is refused.
     */
    fun install(file: File) {
        if (installJob?.isActive == true) return
        installJob = viewModelScope.launch {
            runCatching { manager.installApk(file) }
                .onSuccess { _state.value = UpdateState.Idle }
                .onFailure { e ->
                    _state.value = UpdateState.Error(e.message ?: "Installation refusée")
                }
        }
    }

    fun canInstallPackages(): Boolean = manager.canInstallPackages()
    fun openInstallSettings() = manager.openInstallSettings()

    fun dismiss() { _state.value = UpdateState.Idle }
}
