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
 * State of the self-update, shown as a card in Paramètres (never as a dialog
 * popping up at launch) and as a badge on the Paramètres tab.
 *
 * Idle → (NAS publishes a newer version) → Available
 * Available → Downloading → ReadyToInstall (system installer opened)
 * Downloading / installing → Error (retry from the card)
 */
sealed interface UpdateState {
    data object Idle : UpdateState
    data class Available(val info: AppVersionDto) : UpdateState
    data class Downloading(val info: AppVersionDto) : UpdateState
    data class ReadyToInstall(val info: AppVersionDto, val file: File) : UpdateState

    /** [info]: the version being installed, to offer a retry (null: nothing to retry). */
    data class Error(val message: String, val info: AppVersionDto? = null) : UpdateState
}

/** The newer version this state is about, or null when there is none to offer. */
val UpdateState.pendingVersion: AppVersionDto?
    get() = when (this) {
        UpdateState.Idle -> null
        is UpdateState.Available -> info
        is UpdateState.Downloading -> info
        is UpdateState.ReadyToInstall -> info
        is UpdateState.Error -> info
    }

/**
 * Activity-scoped (created by HomeStockRoot and handed to the Settings
 * screen) so the badge, the card and a download in progress share one state.
 * Checks the NAS silently once at launch; the user can check again from
 * Paramètres with « Rechercher une mise à jour ».
 */
@HiltViewModel
class UpdateViewModel @Inject constructor(
    private val manager: UpdateManager,
) : ViewModel() {

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    /** True once a check has finished (to tell "not checked yet" from "NAS silent"). */
    private val _checked = MutableStateFlow(false)
    val checked: StateFlow<Boolean> = _checked.asStateFlow()

    /** Version published on the NAS at the last check; null: unreachable or none published. */
    private val _serverVersion = MutableStateFlow<AppVersionDto?>(null)
    val serverVersion: StateFlow<AppVersionDto?> = _serverVersion.asStateFlow()

    val currentVersionName: String get() = manager.currentVersionName
    val currentVersionCode: Int get() = manager.currentVersionCode

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var installJob: Job? = null

    init {
        // Silent launch check: at most a badge, never a dialog (the app is
        // often opened from the "Où est… ?" shortcut, to find something).
        checkNow()
    }

    /** Asks the NAS for its published version (launch and « Rechercher une mise à jour »). */
    fun checkNow() {
        if (checkJob?.isActive == true) return
        checkJob = viewModelScope.launch {
            _checking.value = true
            try {
                val info = manager.fetchServerVersion()
                _serverVersion.value = info
                val newer = info?.takeIf { it.versionCode > currentVersionCode }
                // Never interrupt a download or an install with a check result.
                when (_state.value) {
                    UpdateState.Idle, is UpdateState.Available, is UpdateState.Error -> {
                        _state.value = if (newer != null) UpdateState.Available(newer) else UpdateState.Idle
                    }
                    is UpdateState.Downloading, is UpdateState.ReadyToInstall -> Unit
                }
            } finally {
                _checked.value = true
                _checking.value = false
            }
        }
    }

    /**
     * « Installer la mise à jour » : downloads and verifies the APK, then
     * opens the system installer right away when Android already allows
     * oùT to install apps (otherwise the card explains how to allow it).
     */
    fun downloadAndInstall(info: AppVersionDto) {
        if (downloadJob?.isActive == true) return
        downloadJob = viewModelScope.launch {
            _state.value = UpdateState.Downloading(info)
            runCatching { manager.downloadAndVerifyApk(info.sha256) }
                .onSuccess { file ->
                    _state.value = UpdateState.ReadyToInstall(info, file)
                    if (manager.canInstallPackages()) install(file)
                }
                .onFailure { e ->
                    _state.value = UpdateState.Error(e.message ?: "Téléchargement échoué", info)
                }
        }
    }

    /**
     * Re-verifies the APK (package, version, signature) then hands it to the
     * OS installer. The state stays ReadyToInstall, so the card can open the
     * installer again if the user backed out of it; a refused APK → Error.
     */
    fun install(file: File) {
        if (installJob?.isActive == true) return
        val info = _state.value.pendingVersion
        installJob = viewModelScope.launch {
            runCatching { manager.installApk(file) }
                .onFailure { e ->
                    _state.value = UpdateState.Error(e.message ?: "Installation refusée", info)
                }
        }
    }

    fun canInstallPackages(): Boolean = manager.canInstallPackages()
    fun openInstallSettings() = manager.openInstallSettings()

    /** Closes an error: back to "available" when there still is a version to offer. */
    fun dismissError() {
        val s = _state.value
        if (s is UpdateState.Error) {
            _state.value = s.info?.let { UpdateState.Available(it) } ?: UpdateState.Idle
        }
    }
}
