package com.homestock.ui.components

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.ZoneEntity
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.repository.HomeStockRepository
import com.homestock.data.repository.SettingsRepository
import com.homestock.util.normalizeForSearch
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Everything the « Où ? » picker lists, read from the local cache (works offline). */
data class PickerData(
    /** Active zones, in the user's order. */
    val zones: List<ZoneEntity>,
    /** Emplacements of those zones, by zone id, sorted by name. */
    val emplacementsByZone: Map<Long, List<EmplacementEntity>>,
    /** Recently used emplacements that still exist, most recent first. */
    val recent: List<PlaceSummary>,
)

/**
 * Data + « Nouvel emplacement » for [EmplacementPickerSheet]. Obtained with
 * hiltViewModel() by the sheet itself, so a screen only has to show the
 * sheet: it is scoped to the screen's navigation entry.
 */
@HiltViewModel
class EmplacementPickerViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    settingsRepository: SettingsRepository,
) : ViewModel() {

    /** Null until Room has answered (the sheet shows a progress bar meanwhile). */
    val data: StateFlow<PickerData?> = combine(
        repository.observeZones(),
        repository.observeAllEmplacements(),
        settingsRepository.recentEmplacements,
    ) { zones, emplacements, recentIds ->
        val active = zones.filter(ZoneEntity::actif)
        val zonesById = active.associateBy { it.id }
        val byZone = emplacements
            .filter { it.zoneId in zonesById }
            .groupBy { it.zoneId }
        val empsById = emplacements.associateBy { it.id }
        val recent = recentIds.mapNotNull { id ->
            val emp = empsById[id] ?: return@mapNotNull null
            val zone = zonesById[emp.zoneId] ?: return@mapNotNull null
            placeSummaryOf(zone, emp)
        }
        PickerData(active, byZone, recent)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _creating = MutableStateFlow(false)
    val creating: StateFlow<Boolean> = _creating.asStateFlow()

    private val _createError = MutableStateFlow<String?>(null)
    val createError: StateFlow<String?> = _createError.asStateFlow()

    fun clearCreateError() {
        _createError.value = null
    }

    /**
     * Creates emplacement [nom] in [zoneId] on the NAS (an existing one with
     * the same name in that zone is reused instead of making a duplicate),
     * then hands it to [onCreated]. Failures go to [createError].
     */
    fun create(zoneId: Long, nom: String, onCreated: (PlaceSummary) -> Unit) {
        val clean = nom.trim()
        if (clean.isEmpty() || _creating.value) return
        _creating.value = true
        _createError.value = null
        viewModelScope.launch {
            try {
                val current = data.value
                val zone = current?.zones?.firstOrNull { it.id == zoneId } ?: repository.getZone(zoneId)
                val key = normalizeForSearch(clean)
                val existing = current?.emplacementsByZone?.get(zoneId)
                    ?.firstOrNull { normalizeForSearch(it.nomEmplacement.trim()) == key }
                val emp = existing ?: repository.createEmplacement(
                    zoneId = zoneId,
                    nom = clean,
                    description = null,
                    photoUrl = null,
                )
                if (zone == null) {
                    _createError.value = "Zone introuvable."
                } else {
                    onCreated(placeSummaryOf(zone, emp))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _createError.value = "Création impossible : " +
                    (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue")
            } finally {
                _creating.value = false
            }
        }
    }

    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)
}
