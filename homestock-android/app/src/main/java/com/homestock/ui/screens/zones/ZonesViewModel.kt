package com.homestock.ui.screens.zones

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.ObjetEntity
import com.homestock.data.local.ZoneEntity
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.repository.HomeStockRepository
import com.homestock.domain.model.Sites
import com.homestock.ui.components.DEFAULT_ZONE_COLOR
import com.homestock.ui.feedback.UiMessages
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A zone of the « Maison » list with what it holds (local cache, works offline). */
data class ZoneSummary(
    val zone: ZoneEntity,
    val emplacementCount: Int,
    val objetCount: Int,
)

/**
 * « Maison » tab: the zones and their management (create, edit, hide,
 * reorder, delete with migration), moved here from Réglages.
 */
@HiltViewModel
class ZonesViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val messages: UiMessages,
) : ViewModel() {

    /** Every zone (hidden ones included), in the user's order; null until Room answers. */
    val zones: StateFlow<List<ZoneSummary>?> = combine(
        repository.observeZones(),
        repository.observeAllEmplacements(),
        repository.observeObjetCountsByEmplacement(),
    ) { zones, emplacements, counts ->
        val byZone = emplacements.groupBy { it.zoneId }
        zones.map { zone ->
            val emps = byZone[zone.id].orEmpty()
            ZoneSummary(
                zone = zone,
                emplacementCount = emps.size,
                objetCount = emps.sumOf { counts[it.id] ?: 0 },
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** A zone is being created / saved: the editor dialog stays open meanwhile. */
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    /** Creates a zone ([site] null = « Chez nous »); [onDone] runs on success only. */
    fun createZone(nom: String, icone: String, couleur: String, site: String?, onDone: () -> Unit) {
        val clean = nom.trim()
        if (clean.isEmpty() || _saving.value) return
        _saving.value = true
        viewModelScope.launch {
            try {
                repository.createZone(clean, icone, couleur, Sites.normalize(site))
                messages.show("Zone « $clean » créée")
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show("Échec : ${errorText(e)}", long = true)
            } finally {
                _saving.value = false
            }
        }
    }

    /** Saves name, icon, colour and site in one go; [onDone] runs on success only. */
    fun updateZone(
        zone: ZoneEntity,
        nom: String,
        icone: String,
        couleur: String,
        site: String?,
        onDone: () -> Unit,
    ) {
        if (_saving.value) return
        val trimmed = nom.trim().ifBlank { zone.nom }
        _saving.value = true
        viewModelScope.launch {
            try {
                repository.updateZone(
                    zone.copy(nom = trimmed, icone = icone, couleur = couleur, site = Sites.normalize(site)),
                )
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show("Échec : ${errorText(e)}", long = true)
            } finally {
                _saving.value = false
            }
        }
    }

    /** « Masquer » / « Réafficher »: a hidden zone leaves the lists and pickers, its content stays. */
    fun setActive(zone: ZoneEntity, actif: Boolean) {
        viewModelScope.launch {
            try {
                repository.updateZone(zone.copy(actif = actif))
                messages.show(if (actif) "« ${zone.nom} » réaffichée" else "« ${zone.nom} » masquée")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show("Échec : ${errorText(e)}", long = true)
            }
        }
    }

    /** Deletes an EMPTY zone (the NAS refuses otherwise). */
    fun deleteZone(zone: ZoneEntity) {
        viewModelScope.launch {
            try {
                repository.deleteZone(zone.id)
                messages.show("Zone « ${zone.nom} » supprimée")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show("Suppression refusée : ${errorText(e)}", long = true)
            }
        }
    }

    /**
     * Moves the source zone's emplacements (and so their objets) onto
     * [targetZoneId], then deletes the source, in one server transaction.
     */
    fun migrateAndDeleteZone(source: ZoneEntity, targetZoneId: Long) {
        viewModelScope.launch {
            try {
                repository.migrateZone(source.id, targetZoneId, deleteSource = true)
                messages.show("Zone supprimée, contenu transféré")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show("Migration échouée : ${errorText(e)}", long = true)
            }
        }
    }

    /**
     * « Couleurs distinctes automatiques », once confirmed: [plan] comes
     * from distinctZoneColors (zones still on the default blue only).
     */
    fun applyDistinctColors(plan: List<Pair<ZoneEntity, String>>) {
        if (plan.isEmpty() || _saving.value) return
        _saving.value = true
        viewModelScope.launch {
            try {
                val done = repository.updateZoneColors(
                    plan.associate { (zone, couleur) -> zone.id to couleur },
                    onlyIfColor = DEFAULT_ZONE_COLOR,
                )
                messages.show(
                    when (done) {
                        0 -> "Aucune zone à recolorer"
                        1 -> "1 zone a changé de couleur"
                        else -> "$done zones ont changé de couleur"
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show("Échec : ${errorText(e)}", long = true)
            } finally {
                _saving.value = false
            }
        }
    }

    /** Count of emplacements still attached to [zoneId] in the local cache. */
    suspend fun emplacementsCount(zoneId: Long): Int = repository.countEmplacements(zoneId)

    fun reorderZones(orderedIds: List<Long>) {
        viewModelScope.launch {
            try {
                repository.reorderZones(orderedIds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show("Réorganisation échouée : ${errorText(e)}", long = true)
            }
        }
    }

    /** Shows [text] in the app snackbar (e.g. why an action needs the NAS). */
    fun notify(text: String) {
        messages.show(text)
    }

    private fun errorText(e: Throwable): String =
        apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"
}

/** One zone: its emplacements (each listed once) and the objets they hold. */
@HiltViewModel
class ZoneDetailViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    messages: UiMessages,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val zoneId: Long = savedStateHandle.get<String>("zoneId")?.toLongOrNull() ?: -1L

    /** Live: a rename (here or on the other phone) shows at once. */
    val zone: StateFlow<ZoneEntity?> = repository.observeZones()
        .map { zones -> zones.firstOrNull { it.id == zoneId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val objets: StateFlow<List<ObjetEntity>> = repository.observeObjetsByZone(zoneId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val emplacements: StateFlow<List<EmplacementEntity>> = repository.observeEmplacements(zoneId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Create / edit / delete of this zone's emplacements. */
    val editor = EmplacementEditor(repository, messages, viewModelScope)

    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)
}
