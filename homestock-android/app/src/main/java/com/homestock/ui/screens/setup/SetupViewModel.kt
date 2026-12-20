package com.homestock.ui.screens.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.remote.NasAddress
import com.homestock.data.repository.HomeStockRepository
import com.homestock.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SetupViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _testResult = MutableStateFlow<Boolean?>(null)
    val testResult: StateFlow<Boolean?> = _testResult.asStateFlow()

    /** User-facing error (invalid NAS address…), null when everything is fine. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun clearError() {
        _error.value = null
    }

    fun testConnection(host: String, port: Int) {
        val address = validate(host, port) ?: return
        viewModelScope.launch {
            repository.updateNas(address.host, address.port)
            _testResult.value = repository.testConnection()
        }
    }

    fun completeSetup(
        host: String,
        port: Int,
        user1: String,
        user2: String,
        currentUser: String,
    ) {
        // Never persist an address OkHttp can't use: the app would be stuck
        // offline (or crash on the first request) with no obvious reason.
        val address = validate(host, port) ?: return
        viewModelScope.launch {
            settingsRepository.setNas(address.host, address.port)
            settingsRepository.setUsers(user1, user2)
            settingsRepository.setCurrentUser(currentUser)
            repository.updateNas(address.host, address.port)
            runCatching { repository.refreshAll() }
            settingsRepository.setSetupCompleted(true)
        }
    }

    private fun validate(host: String, port: Int): NasAddress? {
        val address = NasAddress.parse(host, port)
        if (address == null) {
            _error.value = NasAddress.INVALID_MESSAGE
            _testResult.value = false
        } else {
            _error.value = null
        }
        return address
    }
}
