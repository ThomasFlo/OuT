package com.homestock.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.repository.AppSettings
import com.homestock.data.repository.HomeStockRepository
import com.homestock.data.repository.SettingsRepository
import com.homestock.notifications.ExpirationNotifier
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
    private val expirationNotifier: ExpirationNotifier,
) : ViewModel() {

    val connected: StateFlow<Boolean> = repository.connected

    /** Local changes (made offline) still waiting to be pushed to the NAS. */
    val pendingSyncCount: StateFlow<Int> = repository.pendingSyncCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    /** One-shot feedback for a manual "Réessayer" (shown as a Toast by the root). */
    private val _syncMessages = Channel<String>(Channel.BUFFERED)
    val syncMessages: Flow<String> = _syncMessages.receiveAsFlow()

    val settings: StateFlow<AppSettings?> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            // Only react when fields that actually matter for sync/notif change,
            // otherwise unrelated edits (renaming a user, switching profile…)
            // would re-trigger a full refresh and a duplicate notification.
            settingsRepository.settings
                .distinctUntilChangedBy {
                    listOf(it.nasHost, it.nasPort, it.notificationsEnabled, it.setupCompleted)
                }
                .collect { s ->
                    repository.updateNas(s.nasHost, s.nasPort)
                    if (s.setupCompleted) {
                        runCatching { repository.refreshAll() }
                        if (s.notificationsEnabled) {
                            runCatching {
                                expirationNotifier.notify(repository.expiringWithin(3))
                            }
                        }
                    }
                }
        }
    }

    /** Manual sync from the status chip: pushes pending changes then pulls. */
    fun retrySync() {
        if (_syncing.value) return
        _syncing.value = true
        viewModelScope.launch {
            try {
                runCatching { repository.refreshAll() }
                    .onSuccess { _syncMessages.trySend("Synchronisation terminée") }
                    .onFailure { e ->
                        _syncMessages.trySend(
                            apiErrorMessage(e, repository.nasAddress())
                                ?: "Échec de la synchronisation",
                        )
                    }
            } finally {
                _syncing.value = false
            }
        }
    }
}
