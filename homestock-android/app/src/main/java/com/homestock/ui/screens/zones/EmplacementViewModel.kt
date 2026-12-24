package com.homestock.ui.screens.zones

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.ObjetEntity
import com.homestock.data.local.ZoneEntity
import com.homestock.data.repository.HomeStockRepository
import com.homestock.ui.feedback.UiMessages
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class EmplacementUiState(
    /** False until Room has answered once. */
    val loaded: Boolean = false,
    /** Null once loaded = it does not exist (any more). */
    val emplacement: EmplacementEntity? = null,
    val zone: ZoneEntity? = null,
    /** The zone's other emplacements: where the objets can go when deleting this one. */
    val siblings: List<EmplacementEntity> = emptyList(),
    val objets: List<ObjetEntity> = emptyList(),
)

/** One emplacement: its photo, where it is, and what it holds (local cache, works offline). */
@HiltViewModel
class EmplacementViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    messages: UiMessages,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val emplacementId: Long = savedStateHandle.get<String>("emplacementId")?.toLongOrNull() ?: -1L

    val state: StateFlow<EmplacementUiState> = combine(
        repository.observeAllEmplacements(),
        repository.observeZones(),
        repository.observeObjetsByEmplacement(emplacementId),
    ) { emplacements, zones, objets ->
        val emp = emplacements.firstOrNull { it.id == emplacementId }
        EmplacementUiState(
            loaded = true,
            emplacement = emp,
            zone = emp?.let { e -> zones.firstOrNull { it.id == e.zoneId } },
            siblings = emp?.let { e -> emplacements.filter { it.zoneId == e.zoneId && it.id != e.id } }
                .orEmpty(),
            objets = objets,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), EmplacementUiState())

    /** Edit / photo / delete, same logic as on the zone screen. */
    val editor = EmplacementEditor(repository, messages, viewModelScope)

    /** Deleted from this screen: time to go back. */
    private val _closed = MutableStateFlow(false)
    val closed: StateFlow<Boolean> = _closed.asStateFlow()

    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)

    /** Camera / gallery straight on the screen, when the emplacement has no photo yet. */
    fun setPhoto(bytes: ByteArray) {
        val emp = state.value.emplacement ?: return
        editor.replacePhoto(emp, bytes)
    }

    fun delete(emp: EmplacementEntity) {
        editor.delete(emp) { _closed.value = true }
    }

    fun migrateAndDelete(emp: EmplacementEntity, targetId: Long) {
        editor.migrateAndDelete(emp, targetId) { _closed.value = true }
    }
}
