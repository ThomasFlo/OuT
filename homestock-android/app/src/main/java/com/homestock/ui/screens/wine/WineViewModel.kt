package com.homestock.ui.screens.wine

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.local.ObjetEntity
import com.homestock.data.remote.dto.WinePriorityDto
import com.homestock.data.repository.HomeStockRepository
import com.homestock.domain.model.Sites
import com.homestock.ui.feedback.UiMessages
import com.homestock.ui.feedback.UndoableActions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Which house's bottles the list shows ("Toutes · Chez nous · <site>"). */
sealed interface SiteFilter {
    object All : SiteFilter
    object Home : SiteFilter
    data class At(val site: String) : SiteFilter
}

/** The two views of the « Vins » tab. */
enum class WineView(val label: String) {
    /** The NAS's « à boire en priorité » list. */
    TO_DRINK("À boire"),
    ALL("Toute la cave"),
}

@HiltViewModel
class WineViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val uiMessages: UiMessages,
    private val undoableActions: UndoableActions,
) : ViewModel() {

    /** Every wine fiche (local cache, works offline); null until Room has answered. */
    val wines: StateFlow<List<ObjetEntity>?> = repository.observeWines()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _view = MutableStateFlow(WineView.TO_DRINK)
    val view: StateFlow<WineView> = _view.asStateFlow()

    private val _colorFilter = MutableStateFlow<WineColor?>(null)
    val colorFilter: StateFlow<WineColor?> = _colorFilter.asStateFlow()

    private val _siteFilter = MutableStateFlow<SiteFilter>(SiteFilter.All)
    val siteFilter: StateFlow<SiteFilter> = _siteFilter.asStateFlow()

    /**
     * Site of every emplacement (emplacementId → site, null = home), from the
     * local cache, so the badges and the site filter work offline too.
     */
    val siteByEmplacement: StateFlow<Map<Long, String?>> = combine(
        repository.observeAllEmplacements(),
        repository.observeZones(),
    ) { emplacements, zones ->
        val siteByZone = zones.associate { it.id to Sites.normalize(it.site) }
        emplacements.associate { it.id to siteByZone[it.zoneId] }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** Last « à boire en priorité » list the NAS gave (null: never got one). */
    private val _priority = MutableStateFlow<List<WinePriorityDto>?>(null)
    val priority: StateFlow<List<WinePriorityDto>?> = _priority.asStateFlow()

    private val _priorityLoading = MutableStateFlow(false)
    val priorityLoading: StateFlow<Boolean> = _priorityLoading.asStateFlow()

    /** The last refresh could not reach the NAS (the list may be stale or missing). */
    private val _priorityFailed = MutableStateFlow(false)
    val priorityFailed: StateFlow<Boolean> = _priorityFailed.asStateFlow()

    /** Server ids of bottles currently being opened (button disabled, no double tap). */
    private val _opening = MutableStateFlow<Set<Long>>(emptySet())
    val opening: StateFlow<Set<Long>> = _opening.asStateFlow()

    private var priorityJob: Job? = null

    init {
        refreshPriority()
    }

    /** Reloads the « À boire » list from the NAS (the newest request wins). */
    fun refreshPriority() {
        priorityJob?.cancel()
        priorityJob = viewModelScope.launch {
            _priorityLoading.value = true
            val list = repository.winesPriorityOrNull()
            ensureActive() // superseded by a newer refresh: let it report
            if (list != null) _priority.value = list
            _priorityFailed.value = list == null
            _priorityLoading.value = false
        }
    }

    fun setView(view: WineView) {
        _view.value = view
    }

    fun setColorFilter(color: WineColor?) {
        _colorFilter.value = color
    }

    fun setSiteFilter(filter: SiteFilter) {
        _siteFilter.value = filter
    }

    fun clearFilters() {
        _colorFilter.value = null
        _siteFilter.value = SiteFilter.All
    }

    /** Shows [message] in the app's snackbar (e.g. "4 bouteilles ajoutées"). */
    fun postMessage(message: String) {
        uiMessages.show(message)
    }

    /**
     * « Déboucher », then « Bouteille débouchée · Annuler » (see
     * [UndoableActions.openBottle]); an undo refreshes the « À boire » list
     * again. Called from the main thread only (UI clicks), so the set check
     * is race-free.
     */
    fun openBottle(objet: ObjetEntity) {
        if ((objet.vinNombreBouteilles ?: 0) <= 0) return
        val serverId = objet.serverId
        if (serverId == null) {
            uiMessages.show("Bouteille pas encore synchronisée avec le NAS, réessayez plus tard.")
            return
        }
        if (serverId in _opening.value) return
        _opening.value = _opening.value + serverId
        viewModelScope.launch {
            try {
                undoableActions.openBottle(serverId) { refreshPriority() }
            } finally {
                _opening.value = _opening.value - serverId
                // « À boire » depends on the stock (the counts come from Room).
                refreshPriority()
            }
        }
    }
}
