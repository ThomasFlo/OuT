package com.homestock.ui.screens.wine

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.local.ObjetEntity
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.remote.dto.WinePriorityDto
import com.homestock.data.remote.dto.WineStats
import com.homestock.data.repository.HomeStockRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class WineViewModel @Inject constructor(
    private val repository: HomeStockRepository,
) : ViewModel() {

    val wines: StateFlow<List<ObjetEntity>> = repository.observeWines()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _stats = MutableStateFlow<WineStats?>(null)
    val stats: StateFlow<WineStats?> = _stats.asStateFlow()

    private val _typeFilter = MutableStateFlow<String?>(null)
    val typeFilter: StateFlow<String?> = _typeFilter.asStateFlow()

    private val _priority = MutableStateFlow<List<WinePriorityDto>>(emptyList())
    val priority: StateFlow<List<WinePriorityDto>> = _priority.asStateFlow()

    /** Server ids of bottles currently being opened (button disabled, no double tap). */
    private val _opening = MutableStateFlow<Set<Long>>(emptySet())
    val opening: StateFlow<Set<Long>> = _opening.asStateFlow()

    /** One-shot feedback shown as a snackbar. */
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    init {
        refreshStats()
        refreshPriority()
    }

    fun refreshStats() {
        viewModelScope.launch { _stats.value = repository.wineStats() }
    }

    fun refreshPriority() {
        viewModelScope.launch { _priority.value = repository.winesPriority() }
    }

    fun setTypeFilter(type: String?) {
        _typeFilter.value = type
    }

    /** Called from the main thread only (UI clicks), so the set check is race-free. */
    fun openBottle(objet: ObjetEntity) {
        if ((objet.vinNombreBouteilles ?: 0) <= 0) return
        val serverId = objet.serverId
        if (serverId == null) {
            _messages.trySend("Bouteille pas encore synchronisée avec le NAS, réessayez plus tard.")
            return
        }
        if (serverId in _opening.value) return
        _opening.value = _opening.value + serverId
        viewModelScope.launch {
            try {
                runCatching { repository.openBottle(serverId) }
                    .onSuccess { _messages.trySend("Bouteille débouchée — santé !") }
                    .onFailure { e ->
                        _messages.trySend(
                            "Impossible de déboucher : " +
                                (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                        )
                    }
            } finally {
                _opening.value = _opening.value - serverId
                // Counts and "next bottles to open" both depend on the stock.
                refreshStats()
                refreshPriority()
            }
        }
    }
}
