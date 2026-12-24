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
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@HiltViewModel
class SetupViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    /** Result of the last NAS test; null = not tested (or address edited since). */
    private val _testResult = MutableStateFlow<Boolean?>(null)
    val testResult: StateFlow<Boolean?> = _testResult.asStateFlow()

    /** A NAS test is running (button / "Terminer" show progress). */
    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing.asStateFlow()

    /** "192.168.1.3:8080": the address the last test really used, for the message. */
    private val _testedAddress = MutableStateFlow<String?>(null)
    val testedAddress: StateFlow<String?> = _testedAddress.asStateFlow()

    /** Setup is being saved (first sync included): "Terminer" shows progress. */
    private val _finishing = MutableStateFlow(false)
    val finishing: StateFlow<Boolean> = _finishing.asStateFlow()

    /** User-facing error (invalid NAS address…), null when everything is fine. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** The address was edited: the previous test result no longer applies. */
    fun onAddressEdited() {
        _error.value = null
        _testResult.value = null
    }

    fun testConnection(host: String, port: Int) {
        viewModelScope.launch { checkNas(host, port) }
    }

    /**
     * Validates the address, then asks the NAS (bounded to a few seconds).
     * True when it answered; the outcome also lands in [testResult] /
     * [testedAddress] for the on-screen message. Used by « Tester » and
     * automatically by « Terminer ».
     */
    suspend fun checkNas(host: String, port: Int): Boolean {
        val address = validate(host, port) ?: return false
        if (_testing.value) return false
        _testing.value = true
        _testResult.value = null
        _testedAddress.value = address.toString()
        return try {
            repository.updateNas(address.host, address.port)
            val ok = withTimeoutOrNull(NAS_TEST_TIMEOUT_MS) { repository.testConnection() } ?: false
            _testResult.value = ok
            ok
        } finally {
            _testing.value = false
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
        if (_finishing.value) return
        _finishing.value = true
        viewModelScope.launch {
            try {
                settingsRepository.setNas(address.host, address.port)
                settingsRepository.setUsers(user1, user2)
                settingsRepository.setCurrentUser(currentUser)
                repository.updateNas(address.host, address.port)
                runCatching { repository.refreshAll() }
                settingsRepository.setSetupCompleted(true)
            } finally {
                _finishing.value = false
            }
        }
    }

    private fun validate(host: String, port: Int): NasAddress? {
        val address = NasAddress.parse(host, port)
        if (address == null) {
            _error.value = NasAddress.INVALID_MESSAGE
            _testResult.value = null
        } else {
            _error.value = null
        }
        return address
    }

    private companion object {
        /** The HTTP client's own timeouts are long; a first-run test must not hang. */
        const val NAS_TEST_TIMEOUT_MS = 10_000L
    }
}
