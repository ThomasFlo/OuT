package com.homestock.ui.screens.wine

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.ObjetEntity
import com.homestock.data.local.ZoneEntity
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.repository.HomeStockRepository
import com.homestock.data.repository.ObjetNotSyncedException
import com.homestock.data.repository.SettingsRepository
import com.homestock.domain.model.Categories
import com.homestock.domain.model.Sites
import com.homestock.ui.components.PlaceSummary
import com.homestock.ui.components.relativePhotoPath
import com.homestock.ui.components.resolvePlace
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * Form state for the dedicated "add a bottle" flow.
 *
 * Kept deliberately flat — wine entry through the generic 4-step objet
 * wizard was overkill: 90 % of the fields (sous-catégorie, état, expiry)
 * never apply to wine. This screen drives a single page with just the
 * wine-relevant inputs and skips straight to saveObjet.
 */
data class AddWineState(
    val nom: String = "",
    val appellation: String = "",
    val domaine: String = "",
    val millesime: String = "",
    val type: String = "Rouge",
    val nombreBouteilles: String = "1",
    val photoUrl: String? = null,
    /** Zone chosen (or just created) while no emplacement is picked yet. */
    val zoneId: Long? = null,
    val emplacementId: Long? = null,
    val notes: String = "",
    val saving: Boolean = false,
    val uploading: Boolean = false,
    /** A zone is being created from the "Nouvelle zone…" dialog. */
    val creatingZone: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
class AddWineViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(AddWineState())
    val state: StateFlow<AddWineState> = _state.asStateFlow()

    private val allZones: StateFlow<List<ZoneEntity>> = repository.observeZones()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val allEmplacements: StateFlow<List<EmplacementEntity>> = repository.observeAllEmplacements()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Sites other than home already used by a zone (for the "Lieu" chips). */
    val knownSites: StateFlow<List<String>> = repository.observeZones()
        .map { zones -> Sites.others(zones.map { it.site }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** The « Où ? » row (same picker as the objet form). */
    val place: StateFlow<PlaceSummary?> = combine(
        _state.map { it.zoneId to it.emplacementId }.distinctUntilChanged(),
        allZones,
        allEmplacements,
    ) { (zoneId, empId), zones, emplacements ->
        resolvePlace(zones, emplacements, zoneId, empId)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var currentUser: String = "Utilisateur 1"
    private val saveInFlight = AtomicBoolean(false)

    /** Form as opened: anything different is unsaved input (back asks first). */
    private var baseline: AddWineState = AddWineState()

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { currentUser = it.currentUser }
        }
        // If launched from a specific zone (long-pressed a zone card, future
        // use), preselect it.
        savedStateHandle.get<String>("zoneId")?.toLongOrNull()?.let { preset ->
            _state.update { it.copy(zoneId = preset) }
        }
        baseline = _state.value
    }

    fun hasUnsavedChanges(): Boolean {
        fun AddWineState.comparable() =
            copy(saving = false, uploading = false, creatingZone = false, error = null)
        return _state.value.comparable() != baseline.comparable()
    }

    fun update(transform: (AddWineState) -> AddWineState) = _state.update(transform)

    private fun selectZone(zoneId: Long) {
        _state.update { it.copy(zoneId = zoneId, emplacementId = null) }
    }

    /** The « Où ? » picker's choice. */
    fun selectPlace(place: PlaceSummary) {
        _state.update { it.copy(zoneId = place.zoneId, emplacementId = place.emplacementId) }
    }

    /**
     * Creates a zone (e.g. "Cave des parents" at "Chez mes parents") and
     * selects it; needs the NAS. [onCreated] closes the dialog and gets the
     * new zone's id (null on failure, then [AddWineState.error] says why).
     */
    fun createZone(nom: String, site: String?, onCreated: (Long?) -> Unit) {
        if (nom.isBlank() || _state.value.creatingZone) return
        _state.update { it.copy(creatingZone = true, error = null) }
        viewModelScope.launch {
            runCatching {
                repository.createZone(nom.trim(), "cellar", "#8E24AA", Sites.normalize(site))
            }.onSuccess { id ->
                _state.update { it.copy(creatingZone = false) }
                selectZone(id)
                onCreated(id)
            }.onFailure { e ->
                _state.update {
                    it.copy(
                        creatingZone = false,
                        error = "Création de la zone impossible : " +
                            (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                    )
                }
                onCreated(null)
            }
        }
    }

    fun uploadPhoto(bytes: ByteArray) {
        viewModelScope.launch {
            _state.update { it.copy(uploading = true, error = null) }
            val url = repository.uploadPhoto(bytes)
            if (url == null) {
                // Keep the previous photo: a failed upload must not erase it.
                _state.update {
                    it.copy(
                        uploading = false,
                        error = "L'envoi de la photo a échoué (NAS injoignable ?). " +
                            "La photo précédente est conservée, réessayez.",
                    )
                }
                return@launch
            }
            _state.update { it.copy(photoUrl = relativePhotoPath(url), uploading = false) }
        }
    }

    fun clearPhoto() = _state.update { it.copy(photoUrl = null) }

    /**
     * Resolve a stored relative path ("/photos/abc.jpg") to the absolute NAS
     * URL Coil needs. The draft keeps the relative form for portability, so
     * the preview has to go through this before rendering.
     */
    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)

    /**
     * Persist the bottle. Mirrors AddObjetViewModel.save's guard but with a
     * wine-specific entity builder: categorie is forced to Categories.WINE
     * and the bottle count drives both objet.quantite and vin.nombreBouteilles.
     */
    fun save(onDone: () -> Unit) {
        val s = _state.value
        if (s.appellation.isBlank() && s.nom.isBlank()) {
            _state.update { it.copy(error = "Une appellation ou un nom est requis") }
            return
        }
        val empId = s.emplacementId
        if (empId == null) {
            _state.update { it.copy(error = "Choisissez où ranger la bouteille (« Où ? »).") }
            return
        }
        if (s.uploading) {
            _state.update { it.copy(error = "Patientez : la photo est en cours d'envoi.") }
            return
        }
        if (!saveInFlight.compareAndSet(false, true)) return
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                val result = runCatching {
                    // Pre-fills the next photo import with the same place,
                    // and puts it first in the « Où ? » picker.
                    runCatching { settingsRepository.setLastWineEmplacement(empId) }
                    runCatching { settingsRepository.addRecentEmplacement(empId) }
                    repository.saveObjet(buildEntity(s, empId))
                }
                result
                    .onSuccess { _state.update { it.copy(saving = false) }; onDone() }
                    .onFailure { e ->
                        if (e is ObjetNotSyncedException) {
                            // Stored on this phone, pending: it will reach the
                            // NAS on the next sync (see the sync chip).
                            _state.update { it.copy(saving = false) }
                            onDone()
                            return@onFailure
                        }
                        _state.update {
                            it.copy(
                                saving = false,
                                error = apiErrorMessage(e, repository.nasAddress())
                                    ?: "Erreur lors de l'enregistrement",
                            )
                        }
                    }
            } finally {
                saveInFlight.set(false)
            }
        }
    }

    private fun buildEntity(s: AddWineState, empId: Long): ObjetEntity {
        val bottles = s.nombreBouteilles.toIntOrNull() ?: 1
        // Build a meaningful "nom" if the user only filled in appellation:
        // the listing screens show appellation by preference but the objet
        // row always needs a non-null name.
        val nom = s.nom.ifBlank {
            buildString {
                append(s.appellation.ifBlank { "Bouteille" })
                s.millesime.toIntOrNull()?.let { append(" $it") }
            }
        }
        return ObjetEntity(
            localId = 0,
            serverId = null,
            dateAjout = System.currentTimeMillis(),
            nom = nom,
            emplacementId = empId,
            categorie = Categories.WINE,
            sousCategorie = null,
            quantite = bottles,
            unite = "bouteille",
            etat = null,
            dateExpiration = null,
            photoUrl = s.photoUrl,
            notes = s.notes.ifBlank { null },
            ajoutePar = currentUser,
            vinAppellation = s.appellation.ifBlank { null },
            vinDomaine = s.domaine.ifBlank { null },
            vinMillesime = s.millesime.toIntOrNull(),
            vinType = s.type.ifBlank { null },
            vinNombreBouteilles = bottles,
            vinEmplacementRangee = null,
            vinNotesDegustation = null,
            vinPrixAchat = null,
            vinABoirePartir = null,
        )
    }
}
