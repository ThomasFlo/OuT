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
import com.homestock.ui.components.relativePhotoPath
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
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
    val zoneId: Long? = null,
    val emplacementId: Long? = null,
    val newEmplacementNom: String = "",
    val notes: String = "",
    val saving: Boolean = false,
    val uploading: Boolean = false,
    /** A zone is being created from the "Nouvelle zone…" dialog. */
    val creatingZone: Boolean = false,
    val error: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AddWineViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(AddWineState())
    val state: StateFlow<AddWineState> = _state.asStateFlow()

    // Only show active zones — deactivated zones in Settings shouldn't
    // surface in the picker for new content.
    val zones: StateFlow<List<ZoneEntity>> = repository.observeZones()
        .map { it.filter(ZoneEntity::actif) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Sites other than home already used by a zone (for the "Lieu" chips). */
    val knownSites: StateFlow<List<String>> = repository.observeZones()
        .map { zones -> Sites.others(zones.map { it.site }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val selectedZone = MutableStateFlow<Long?>(null)
    val emplacements: StateFlow<List<EmplacementEntity>> = selectedZone
        .flatMapLatest { zoneId ->
            if (zoneId == null) flowOf(emptyList()) else repository.observeEmplacements(zoneId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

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
            selectedZone.value = preset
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

    fun selectZone(zoneId: Long) {
        selectedZone.value = zoneId
        _state.update { it.copy(zoneId = zoneId, emplacementId = null) }
    }

    fun selectEmplacement(empId: Long?) {
        _state.update { it.copy(emplacementId = empId) }
    }

    /**
     * Creates a zone (e.g. "Cave des parents" at "Chez mes parents") and
     * selects it; needs the NAS. [onCreated] closes the dialog.
     */
    fun createZone(nom: String, site: String?, onCreated: () -> Unit) {
        if (nom.isBlank() || _state.value.creatingZone) return
        _state.update { it.copy(creatingZone = true, error = null) }
        viewModelScope.launch {
            runCatching {
                repository.createZone(nom.trim(), "cellar", "#8E24AA", Sites.normalize(site))
            }.onSuccess { id ->
                _state.update { it.copy(creatingZone = false) }
                selectZone(id)
                onCreated()
            }.onFailure { e ->
                _state.update {
                    it.copy(
                        creatingZone = false,
                        error = "Création de la zone impossible : " +
                            (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                    )
                }
                onCreated()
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
        if (s.zoneId == null || (s.emplacementId == null && s.newEmplacementNom.isBlank())) {
            _state.update { it.copy(error = "Zone et emplacement sont requis") }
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
                    val empId = s.emplacementId ?: repository.createEmplacement(
                        zoneId = s.zoneId,
                        nom = s.newEmplacementNom.trim(),
                        description = null,
                        photoUrl = null,
                    ).id
                    // Pre-fills the next photo import with the same place.
                    runCatching { settingsRepository.setLastWineEmplacement(empId) }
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
