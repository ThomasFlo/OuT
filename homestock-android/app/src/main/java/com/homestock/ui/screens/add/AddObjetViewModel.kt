package com.homestock.ui.screens.add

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
import com.homestock.domain.model.SearchResult
import com.homestock.ui.components.relativePhotoPath
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

data class AddFormState(
    val step: Int = 0,
    val nom: String = "",
    val categorie: String = "Autre",
    val sousCategorie: String = "",
    val photoObjetUrl: String? = null,
    val zoneId: Long? = null,
    val emplacementId: Long? = null,
    val newEmplacementNom: String = "",
    val photoEmplacementUrl: String? = null,
    val quantite: String = "",
    val unite: String = "",
    val etat: String? = null,
    val dateExpiration: Long? = null,
    val notes: String = "",
    // Wine
    val vinAppellation: String = "",
    val vinDomaine: String = "",
    val vinMillesime: String = "",
    val vinType: String = "",
    val vinNombreBouteilles: String = "",
    val vinEmplacementRangee: String = "",
    val vinNotesDegustation: String = "",
    val vinPrixAchat: String = "",
    val vinABoirePartir: String = "",
    val saving: Boolean = false,
    val uploading: Boolean = false,
    val error: String? = null,
    val isEditing: Boolean = false,
    /**
     * Zone AND emplacement were given by the caller ("Ajouter ici", or kept
     * after "Ajouter un autre ici"): the localisation step is skipped.
     */
    val locationPrefilled: Boolean = false,
    /** Non-null right after a successful add: drives the "Ajouter un autre ici ?" prompt. */
    val savedNom: String? = null,
    /** Secondary warning attached to the last save (e.g. emplacement photo not updated). */
    val notice: String? = null,
)

/** Fields that only describe the UI's transient state, ignored by unsaved-changes checks. */
private fun AddFormState.comparable(): AddFormState = copy(
    step = 0,
    saving = false,
    uploading = false,
    error = null,
    locationPrefilled = false,
    savedNom = null,
    notice = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AddObjetViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(AddFormState())
    val state: StateFlow<AddFormState> = _state.asStateFlow()

    val categories: StateFlow<List<String>> = repository.categories

    val zones: StateFlow<List<ZoneEntity>> = repository.observeZones()
        .map { it.filter(ZoneEntity::actif) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val selectedZone = MutableStateFlow<Long?>(null)
    val emplacements: StateFlow<List<EmplacementEntity>> = selectedZone
        .flatMapLatest { zoneId ->
            if (zoneId == null) flowOf(emptyList()) else repository.observeEmplacements(zoneId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Auto-suggest similar existing objects as the name is typed (debounced
    // semantic search). Lets the user reuse an existing category/location.
    private val _suggestions = MutableStateFlow<List<SearchResult>>(emptyList())
    val suggestions: StateFlow<List<SearchResult>> = _suggestions.asStateFlow()

    private var currentUser: String = "Utilisateur 1"
    // Set when editing an existing object: lets us preserve server id,
    // creation date and author across the save instead of creating a new row.
    private var editingEntity: ObjetEntity? = null

    /**
     * Snapshot of the form as it was opened (after prefill / edit load).
     * Anything different from it is "unsaved input" and back asks before
     * dropping it.
     */
    private var baseline: AddFormState? = null

    // Atomic CAS guard against re-entering save() / delete() before the in-flight
    // coroutine has finished. The button's enabled flag already gates the UI, but
    // Compose's recomposition lag opens a ~tens-of-ms window where a fast double-
    // tap can reach the handler twice — and that's exactly what was producing the
    // pairs of consecutive-id rows on the server.
    private val saveInFlight = AtomicBoolean(false)
    private val deleteInFlight = AtomicBoolean(false)

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { currentUser = it.currentUser }
        }
        val editLocalId = savedStateHandle.get<String>("localId")?.toLongOrNull()
        if (editLocalId != null) {
            loadForEdit(editLocalId)
        } else {
            applyNavPrefill(savedStateHandle)
        }
        observeNameSuggestions()
    }

    @OptIn(FlowPreview::class)
    private fun observeNameSuggestions() {
        viewModelScope.launch {
            _state
                .map { it.nom }
                .distinctUntilChanged()
                .debounce(250)
                .collect { nom ->
                    _suggestions.value = if (nom.trim().length >= 2 && !_state.value.isEditing) {
                        runCatching { repository.search(nom).take(5) }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                }
        }
    }

    /**
     * Reuse an existing object's name & category when picking a suggestion.
     * Its location is reused too, unless the caller pinned one ("Ajouter
     * ici"): then the object goes where the user asked.
     */
    fun applySuggestion(result: SearchResult) {
        _suggestions.value = emptyList()
        if (_state.value.locationPrefilled) {
            _state.update {
                it.copy(
                    nom = result.objet.nom,
                    categorie = result.objet.categorie,
                    sousCategorie = result.objet.sousCategorie.orEmpty(),
                )
            }
            return
        }
        viewModelScope.launch {
            val zoneId = repository.getEmplacement(result.objet.emplacementId)?.zoneId
            selectedZone.value = zoneId
            _state.update {
                it.copy(
                    nom = result.objet.nom,
                    categorie = result.objet.categorie,
                    sousCategorie = result.objet.sousCategorie.orEmpty(),
                    zoneId = zoneId,
                    emplacementId = result.objet.emplacementId,
                    newEmplacementNom = "",
                )
            }
        }
    }

    private fun loadForEdit(localId: Long) {
        viewModelScope.launch {
            val obj = repository.getObjet(localId) ?: return@launch
            editingEntity = obj
            selectedZone.value = repository.getEmplacement(obj.emplacementId)?.zoneId
            _state.update {
                it.copy(
                    isEditing = true,
                    nom = obj.nom,
                    categorie = obj.categorie,
                    sousCategorie = obj.sousCategorie.orEmpty(),
                    photoObjetUrl = obj.photoUrl,
                    zoneId = selectedZone.value,
                    emplacementId = obj.emplacementId,
                    quantite = obj.quantite?.toString().orEmpty(),
                    unite = obj.unite.orEmpty(),
                    etat = obj.etat,
                    dateExpiration = obj.dateExpiration,
                    notes = obj.notes.orEmpty(),
                    vinAppellation = obj.vinAppellation.orEmpty(),
                    vinDomaine = obj.vinDomaine.orEmpty(),
                    vinMillesime = obj.vinMillesime?.toString().orEmpty(),
                    vinType = obj.vinType.orEmpty(),
                    vinNombreBouteilles = obj.vinNombreBouteilles?.toString().orEmpty(),
                    vinEmplacementRangee = obj.vinEmplacementRangee.orEmpty(),
                    vinNotesDegustation = obj.vinNotesDegustation.orEmpty(),
                    vinPrixAchat = obj.vinPrixAchat?.toString().orEmpty(),
                    vinABoirePartir = obj.vinABoirePartir?.toString().orEmpty(),
                )
            }
            baseline = _state.value
        }
    }

    /**
     * Prefill from the nav arguments: voice command (nom / emp / qty) or
     * "Ajouter ici" (zoneId + empId).
     *
     * Navigation has ALREADY URL-decoded these values once; decoding them a
     * second time (as this used to do) turned a literal "+" into a space and
     * broke on a lone "%".
     */
    private fun applyNavPrefill(savedStateHandle: SavedStateHandle) {
        val nom = savedStateHandle.get<String>("nom")?.takeIf { it.isNotBlank() }
        val zoneId = savedStateHandle.get<String>("zoneId")?.toLongOrNull()
        val emp = savedStateHandle.get<String>("emp")?.takeIf { it.isNotBlank() }
        val qty = savedStateHandle.get<String>("qty")
            ?.filter(Char::isDigit)
            ?.takeIf { it.isNotEmpty() }
        val empId = savedStateHandle.get<String>("empId")?.toLongOrNull()

        // Only the location counts as "not typed by the user": a voice-dictated
        // name is input worth confirming before it is thrown away.
        baseline = AddFormState(zoneId = zoneId, emplacementId = empId)
        if (nom == null && zoneId == null && emp == null && empId == null && qty == null) return
        _state.update {
            it.copy(
                nom = nom ?: it.nom,
                zoneId = zoneId,
                emplacementId = empId,
                newEmplacementNom = if (empId == null) emp ?: it.newEmplacementNom else "",
                quantite = qty ?: it.quantite,
                locationPrefilled = zoneId != null && empId != null,
            )
        }
        selectedZone.value = zoneId
    }

    fun update(transform: (AddFormState) -> AddFormState) = _state.update(transform)

    fun selectZone(zoneId: Long) {
        selectedZone.value = zoneId
        _state.update { it.copy(zoneId = zoneId, emplacementId = null) }
    }

    /** Step 0 = objet, 1 = localisation, 2 = détails, 3 = récapitulatif. */
    fun nextStep() = _state.update {
        val next = if (it.step == 0 && it.locationPrefilled) 2 else it.step + 1
        it.copy(step = next.coerceAtMost(3))
    }

    fun prevStep() = _state.update {
        val prev = if (it.step == 2 && it.locationPrefilled) 0 else it.step - 1
        it.copy(step = prev.coerceAtLeast(0))
    }

    /** "Changer" on the prefilled location: show the localisation step again. */
    fun changeLocation() = _state.update { it.copy(locationPrefilled = false, step = 1) }

    /** True when leaving now would throw away something the user typed or shot. */
    fun hasUnsavedChanges(): Boolean {
        val base = baseline ?: return false
        return _state.value.comparable() != base.comparable()
    }

    fun uploadObjetPhoto(bytes: ByteArray) = upload(bytes) { url ->
        _state.update { it.copy(photoObjetUrl = url) }
    }

    fun uploadEmplacementPhoto(bytes: ByteArray) = upload(bytes) { url ->
        _state.update { it.copy(photoEmplacementUrl = url) }
    }

    private fun upload(bytes: ByteArray, onUrl: (String) -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(uploading = true, error = null) }
            val url = repository.uploadPhoto(bytes)
            if (url == null) {
                // Keep whatever photo was there before: a failed upload must
                // never silently erase an existing picture.
                _state.update {
                    it.copy(
                        uploading = false,
                        error = "L'envoi de la photo a échoué (NAS injoignable ?). " +
                            "La photo précédente est conservée, réessayez.",
                    )
                }
                return@launch
            }
            onUrl(relativePhotoPath(url))
            _state.update { it.copy(uploading = false) }
        }
    }

    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)

    fun clearError() = _state.update { it.copy(error = null) }

    fun delete(onDeleted: () -> Unit) {
        val target = editingEntity ?: return
        // Hard guard against re-entry: confirm-dialog rapid double tap used to
        // fire two DELETE calls in flight.
        if (!deleteInFlight.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                runCatching { repository.deleteObjet(target) }
                    .onSuccess { onDeleted() }
                    .onFailure { e ->
                        _state.update {
                            it.copy(
                                error = apiErrorMessage(e, repository.nasAddress())
                                    ?: "Suppression impossible",
                            )
                        }
                    }
            } finally {
                deleteInFlight.set(false)
            }
        }
    }

    /**
     * Saves the form. In edit mode [onEdited] is called (with an optional
     * warning to show) so the screen can close; in add mode the state's
     * [AddFormState.savedNom] is set instead and the screen offers
     * "Ajouter un autre ici" / "Terminé".
     */
    fun save(onEdited: (warning: String?) -> Unit) {
        val s = _state.value
        if (s.nom.isBlank() || s.zoneId == null ||
            (s.emplacementId == null && s.newEmplacementNom.isBlank())
        ) {
            _state.update { it.copy(error = "Nom, zone et emplacement sont requis") }
            return
        }
        if (s.uploading) {
            _state.update { it.copy(error = "Patientez : une photo est en cours d'envoi.") }
            return
        }
        // CAS guard — see saveInFlight declaration above. Without this, a fast
        // double-tap on "Enregistrer" raced past the button's enabled flag and
        // produced two POST /objets calls → two rows with consecutive ids.
        if (!saveInFlight.compareAndSet(false, true)) return
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                // Set when the object is safely stored on this phone but the
                // NAS write failed: it stays pending and syncs later, so for
                // the user it is a success with a notice, not an error.
                var offlineNote: String? = null
                val result = runCatching {
                    val emplacementId = s.emplacementId ?: repository.createEmplacement(
                        zoneId = s.zoneId,
                        nom = s.newEmplacementNom.trim(),
                        description = null,
                        photoUrl = s.photoEmplacementUrl,
                    ).id
                    try {
                        repository.saveObjet(buildEntity(s, emplacementId))
                    } catch (e: ObjetNotSyncedException) {
                        offlineNote = e.message
                    }
                    emplacementId
                }
                result
                    .onSuccess { emplacementId ->
                        // A location photo taken for an EXISTING emplacement
                        // used to be dropped; push it to that emplacement now.
                        val warning = offlineNote ?: if (s.emplacementId != null && s.photoEmplacementUrl != null) {
                            updateExistingEmplacementPhoto(s.emplacementId, s.photoEmplacementUrl)
                        } else {
                            null
                        }
                        if (s.isEditing) {
                            _state.update { it.copy(saving = false) }
                            baseline = _state.value
                            onEdited(warning)
                        } else {
                            _state.update {
                                it.copy(
                                    saving = false,
                                    // Keep the (possibly just created) emplacement
                                    // for "Ajouter un autre ici".
                                    emplacementId = emplacementId,
                                    newEmplacementNom = "",
                                    photoEmplacementUrl = null,
                                    savedNom = s.nom.trim(),
                                    notice = warning,
                                )
                            }
                        }
                    }
                    .onFailure { e ->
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

    /**
     * Rafale mode: after a successful add, start a new object at the same
     * place. Only the per-item fields are cleared (name, photo, description,
     * quantity, expiry); zone, emplacement and category are kept and the
     * localisation step is skipped.
     */
    fun addAnotherHere() {
        _suggestions.value = emptyList()
        _state.update {
            it.copy(
                step = 0,
                nom = "",
                photoObjetUrl = null,
                notes = "",
                quantite = "",
                dateExpiration = null,
                error = null,
                savedNom = null,
                notice = null,
                locationPrefilled = it.zoneId != null && it.emplacementId != null,
            )
        }
        baseline = _state.value
    }

    private suspend fun updateExistingEmplacementPhoto(empId: Long, photoUrl: String): String? {
        val emp = repository.getEmplacement(empId)
            ?: return "La photo de l'emplacement n'a pas été enregistrée (emplacement introuvable)."
        if (emp.photoUrl == photoUrl) return null
        return runCatching { repository.updateEmplacement(emp.copy(photoUrl = photoUrl)) }
            .fold(
                onSuccess = { null },
                onFailure = { e ->
                    "Objet enregistré, mais la photo de l'emplacement n'a pas pu être " +
                        "mise à jour : " + (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue")
                },
            )
    }

    private fun buildEntity(s: AddFormState, emplacementId: Long): ObjetEntity {
        val base = editingEntity
        return ObjetEntity(
            // Preserve identity when editing so we update instead of inserting.
            localId = base?.localId ?: 0,
            serverId = base?.serverId,
            dateAjout = base?.dateAjout ?: System.currentTimeMillis(),
            nom = s.nom.trim(),
            emplacementId = emplacementId,
            categorie = s.categorie,
            sousCategorie = s.sousCategorie.ifBlank { null },
            quantite = s.quantite.toIntOrNull(),
            unite = s.unite.ifBlank { null },
            etat = s.etat,
            dateExpiration = s.dateExpiration,
            photoUrl = s.photoObjetUrl,
            notes = s.notes.ifBlank { null },
            // Editing must not steal authorship: keep who originally added it.
            ajoutePar = if (base != null) base.ajoutePar else currentUser,
            vinAppellation = s.vinAppellation.ifBlank { null },
            vinDomaine = s.vinDomaine.ifBlank { null },
            vinMillesime = s.vinMillesime.toIntOrNull(),
            vinType = s.vinType.ifBlank { null },
            vinNombreBouteilles = s.vinNombreBouteilles.toIntOrNull(),
            vinEmplacementRangee = s.vinEmplacementRangee.ifBlank { null },
            vinNotesDegustation = s.vinNotesDegustation.ifBlank { null },
            vinPrixAchat = s.vinPrixAchat.toDoubleOrNull(),
            vinABoirePartir = s.vinABoirePartir.toIntOrNull(),
        )
    }
}
