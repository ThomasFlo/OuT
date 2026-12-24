package com.homestock.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.repository.AppSettings
import com.homestock.data.repository.HomeStockRepository
import com.homestock.data.repository.SettingsRepository
import com.homestock.notifications.ExpirationNotifier
import com.homestock.ui.feedback.UiMessages
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
    private val expirationNotifier: ExpirationNotifier,
    /** The app-wide snackbar bus, provided to the UI by HomeStockRoot. */
    val uiMessages: UiMessages,
) : ViewModel() {

    val connected: StateFlow<Boolean> = repository.connected

    /** Local changes (made offline) still waiting to be pushed to the NAS. */
    val pendingSyncCount: StateFlow<Int> = repository.pendingSyncCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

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

    /** Manual sync from the « Réessayer » of the banner: pushes pending changes then pulls. */
    fun retrySync() {
        if (_syncing.value) return
        _syncing.value = true
        viewModelScope.launch {
            try {
                runCatching { repository.refreshAll() }
                    .onSuccess { uiMessages.show("Synchronisation terminée") }
                    .onFailure { e ->
                        uiMessages.show(
                            apiErrorMessage(e, repository.nasAddress())
                                ?: "Échec de la synchronisation",
                            long = true,
                        )
                    }
            } finally {
                _syncing.value = false
            }
        }
    }

    /**
     * Pull-to-refresh of a list: the same push-then-pull as « Réessayer »,
     * quiet on success (the spinner said it). Suspends until the sync is
     * over; it runs in the ViewModel scope, so leaving the screen never cuts
     * a sync in half. A sync already running is simply awaited.
     */
    suspend fun refresh() {
        if (_syncing.value) {
            _syncing.first { !it }
            return
        }
        _syncing.value = true
        viewModelScope.launch {
            try {
                runCatching { repository.refreshAll() }
                    .onFailure { e ->
                        uiMessages.show(
                            apiErrorMessage(e, repository.nasAddress())
                                ?: "Échec de la synchronisation",
                            long = true,
                        )
                    }
            } finally {
                _syncing.value = false
            }
        }.join()
    }

    /** An objet's fiche was opened: it goes on top of « Consultés récemment ». */
    fun recordViewed(localId: Long) {
        if (localId <= 0L) return
        viewModelScope.launch { runCatching { settingsRepository.addRecentlyViewed(localId) } }
    }

    /** The intro screens were seen or skipped: never shown again by themselves. */
    fun setOnboardingDone() {
        viewModelScope.launch { settingsRepository.setOnboardingDone(true) }
    }
}
