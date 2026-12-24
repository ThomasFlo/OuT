package com.homestock.ui.screens.categories

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.local.ObjetEntity
import com.homestock.data.repository.HomeStockRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class CategoryObjet(
    val objet: ObjetEntity,
    val zoneNom: String?,
    val emplacementNom: String?,
    val emplacementPhotoUrl: String? = null,
    /** Site of the zone (null = home), shown as a badge on the card. */
    val zoneSite: String? = null,
)

@HiltViewModel
class CategoriesViewModel @Inject constructor(
    repository: HomeStockRepository,
) : ViewModel() {
    val categories: StateFlow<List<String>> = repository.categories
}

@HiltViewModel
class CategoryDetailViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // Navigation already decoded the argument once (Routes.categoryDetail
    // encodes it once). A second URLDecoder pass would turn "+" into a space.
    val categorie: String = savedStateHandle.get<String>("categorie") ?: "Autre"

    /** null until Room has answered, so the empty state doesn't flash on open. */
    val objets: StateFlow<List<CategoryObjet>?> = combine(
        repository.observeObjetsByCategorie(categorie),
        repository.observeAllEmplacements(),
        repository.observeZones(),
    ) { objets, emplacements, zones ->
        val empById = emplacements.associateBy { it.id }
        val zoneById = zones.associateBy { it.id }
        objets.map { o ->
            val emp = empById[o.emplacementId]
            val zone = emp?.let { zoneById[it.zoneId] }
            CategoryObjet(
                o,
                zone?.nom,
                emp?.nomEmplacement,
                emp?.photoUrl,
                zone?.site,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)
}
