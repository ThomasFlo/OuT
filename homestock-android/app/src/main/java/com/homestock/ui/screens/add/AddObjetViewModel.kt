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
import com.homestock.ui.components.PlaceSummary
import com.homestock.ui.components.relativePhotoPath
import com.homestock.ui.components.resolvePlace
import com.homestock.ui.feedback.UiMessages
import com.homestock.ui.feedback.UndoableActions
import com.homestock.util.normalizeForSearch
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/** Which photo of the form is being taken / uploaded. */
enum class PhotoTarget { OBJET, EMPLACEMENT }

data class AddFormState(
    val nom: String = "",
    val categorie: String = "Autre",
    val sousCategorie: String = "",
    val photoObjetUrl: String? = null,
    val zoneId: Long? = null,
    val emplacementId: Long? = null,
    /**
     * Emplacement still to be created on save. Only set by a voice prefill
     * ("range le marteau dans l'atelier") whose place matched no existing
     * emplacement; the « Où ? » picker creates new ones immediately.
     */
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
    /** Photo being uploaded (Save is disabled meanwhile), null when idle. */
    val uploading: PhotoTarget? = null,
    val error: String? = null,
    val isEditing: Boolean = false,
    /** Edit mode: the objet is still being read from the local cache. */
    val loading: Boolean = false,
    /**
     * Bumped by « Enregistrer et ajouter un autre »: the screen puts the
     * cursor back in the name field and forgets "touched" errors.
     */
    val resetCount: Int = 0,
) {
    val isUploading: Boolean get() = uploading != null

    /** A place is chosen: an emplacement, or (voice) a new one to create in a zone. */
    val hasPlace: Boolean
        get() = emplacementId != null || (zoneId != null && newEmplacementNom.isNotBlank())

    /** What still prevents saving, as said under the buttons; null when complete. */
    val missingHint: String?
        get() = when {
            nom.isBlank() && !hasPlace -> "Indiquez le nom et l'emplacement pour enregistrer."
            nom.isBlank() -> "Indiquez le nom pour enregistrer."
            !hasPlace && zoneId != null -> "Choisissez l'emplacement dans la zone pour enregistrer."
            !hasPlace -> "Choisissez où le ranger pour enregistrer."
            else -> null
        }

    val canSave: Boolean get() = missingHint == null && !saving && !isUploading && !loading
}

/** Fields that only describe the UI's transient state, ignored by unsaved-changes checks. */
private fun AddFormState.comparable(): AddFormState = copy(
    saving = false,
    uploading = null,
    error = null,
    loading = false,
    resetCount = 0,
)

/**
 * Single-page add / edit form (B3): photo, name, quantity, « Où ? », then
 * « Plus de détails ». Edit mode when the `localId` nav argument is set.
 */
@HiltViewModel
class AddObjetViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
    private val undoableActions: UndoableActions,
    private val uiMessages: UiMessages,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(AddFormState())
    val state: StateFlow<AddFormState> = _state.asStateFlow()

    val categories: StateFlow<List<String>> = repository.categories

    /** Every zone, inactive ones included: an edited objet may live in one. */
    private val allZones: StateFlow<List<ZoneEntity>> = repository.observeZones()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val allEmplacements: StateFlow<List<EmplacementEntity>> = repository.observeAllEmplacements()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The « Où ? » row: « Zone › Emplacement » (+ site), null while nothing is chosen. */
    val place: StateFlow<PlaceSummary?> = combine(
        _state.map { Triple(it.zoneId, it.emplacementId, it.newEmplacementNom) }.distinctUntilChanged(),
        allZones,
        allEmplacements,
    ) { (zoneId, empId, newNom), zones, emplacements ->
        resolvePlace(zones, emplacements, zoneId, empId, newNom)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // Similar existing objects as the name is typed (debounced search): a
    // non-blocking hint that lets the user reuse a category / location.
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
     * Its location is reused too, unless a place is already chosen ("Ajouter
     * ici", picked by hand): then the object goes where the user asked.
     */
    fun applySuggestion(result: SearchResult) {
        _suggestions.value = emptyList()
        val takePlace = !_state.value.hasPlace
        viewModelScope.launch {
            val zoneId = if (takePlace) repository.getEmplacement(result.objet.emplacementId)?.zoneId else null
            _state.update {
                val base = it.copy(
                    nom = result.objet.nom,
                    categorie = result.objet.categorie,
                    sousCategorie = result.objet.sousCategorie.orEmpty(),
                )
                // Re-checked: the user may have picked a place meanwhile.
                if (zoneId != null && !base.hasPlace) {
                    base.copy(
                        zoneId = zoneId,
                        emplacementId = result.objet.emplacementId,
                        newEmplacementNom = "",
                    )
                } else {
                    base
                }
            }
        }
    }

    fun dismissSuggestions() {
        _suggestions.value = emptyList()
    }

    private fun loadForEdit(localId: Long) {
        _state.update { it.copy(isEditing = true, loading = true) }
        viewModelScope.launch {
            val obj = repository.getObjet(localId)
            if (obj == null) {
                _state.update { it.copy(loading = false, error = "Cet objet n'existe plus.") }
                baseline = _state.value
                return@launch
            }
            editingEntity = obj
            val zoneId = repository.getEmplacement(obj.emplacementId)?.zoneId
            _state.update {
                it.copy(
                    isEditing = true,
                    loading = false,
                    nom = obj.nom,
                    categorie = obj.categorie,
                    sousCategorie = obj.sousCategorie.orEmpty(),
                    photoObjetUrl = obj.photoUrl,
                    zoneId = zoneId,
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
     * Prefill from the nav arguments: voice command (nom / emp / qty),
     * « Ajouter ici » (zoneId + empId, or a zone only), or the empty-search
     * CTA (nom).
     *
     * Navigation has ALREADY URL-decoded these values once; decoding them a
     * second time (as this used to do) turned a literal "+" into a space and
     * broke on a lone "%".
     */
    private fun applyNavPrefill(savedStateHandle: SavedStateHandle) {
        val nom = savedStateHandle.get<String>("nom")?.takeIf { it.isNotBlank() }
        val zoneId = savedStateHandle.get<String>("zoneId")?.toLongOrNull()
        val emp = savedStateHandle.get<String>("emp")?.trim()?.takeIf { it.isNotBlank() }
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
                newEmplacementNom = if (empId == null && zoneId != null) emp.orEmpty() else "",
                quantite = qty ?: it.quantite,
            )
        }
        // A dictated place ("dans l'établi") that names an existing
        // emplacement of the zone: select it instead of creating a twin.
        if (empId == null && zoneId != null && emp != null) {
            viewModelScope.launch {
                val key = placeKey(emp)
                val match = runCatching { repository.observeEmplacements(zoneId).first() }
                    .getOrNull()
                    ?.firstOrNull { placeKey(it.nomEmplacement) == key }
                    ?: return@launch
                _state.update {
                    // Untouched since the prefill: take the existing one.
                    if (it.zoneId == zoneId && it.emplacementId == null && it.newEmplacementNom == emp) {
                        it.copy(emplacementId = match.id, newEmplacementNom = "")
                    } else {
                        it
                    }
                }
                baseline = baseline?.copy(emplacementId = match.id)
            }
        }
    }

    /** "L'établi" / "le Établi " → "etabli", to match a dictated place with a name. */
    private fun placeKey(name: String): String {
        var key = normalizeForSearch(name.trim()).replace('’', '\'')
        for (article in listOf("l'", "le ", "la ", "les ")) {
            if (key.startsWith(article)) {
                key = key.removePrefix(article)
                break
            }
        }
        return key.trim()
    }

    fun update(transform: (AddFormState) -> AddFormState) = _state.update(transform)

    /** The « Où ? » picker's choice (always a real emplacement). */
    fun selectPlace(place: PlaceSummary) {
        _state.update {
            it.copy(
                zoneId = place.zoneId,
                emplacementId = place.emplacementId,
                newEmplacementNom = "",
            )
        }
    }

    /**
     * Quantity stepper: an empty field counts as 1 (an object without a
     * quantity is "one of it"); « − » stops at 1, an empty field stays empty
     * until « + » is used.
     */
    fun stepQuantity(delta: Int) = _state.update {
        val current = it.quantite.toIntOrNull() ?: 1
        val next = (current + delta).coerceIn(1, MAX_QUANTITY)
        if (it.quantite.isEmpty() && delta < 0) it else it.copy(quantite = next.toString())
    }

    /** True when leaving now would throw away something the user typed or shot. */
    fun hasUnsavedChanges(): Boolean {
        val base = baseline ?: return false
        return _state.value.comparable() != base.comparable()
    }

    fun uploadObjetPhoto(bytes: ByteArray) = upload(bytes, PhotoTarget.OBJET) { url ->
        _state.update { it.copy(photoObjetUrl = url) }
    }

    fun uploadEmplacementPhoto(bytes: ByteArray) = upload(bytes, PhotoTarget.EMPLACEMENT) { url ->
        _state.update { it.copy(photoEmplacementUrl = url) }
    }

    fun clearObjetPhoto() = _state.update { it.copy(photoObjetUrl = null) }

    fun clearEmplacementPhoto() = _state.update { it.copy(photoEmplacementUrl = null) }

    private fun upload(bytes: ByteArray, target: PhotoTarget, onUrl: (String) -> Unit) {
        if (_state.value.isUploading) return
        _state.update { it.copy(uploading = target, error = null) }
        viewModelScope.launch {
            val url = repository.uploadPhoto(bytes)
            if (url == null) {
                // Keep whatever photo was there before: a failed upload must
                // never silently erase an existing picture.
                _state.update {
                    it.copy(
                        uploading = null,
                        error = "L'envoi de la photo a échoué (NAS injoignable ?). " +
                            "La photo précédente est conservée, réessayez.",
                    )
                }
                return@launch
            }
            onUrl(relativePhotoPath(url))
            _state.update { it.copy(uploading = null) }
        }
    }

    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)

    fun clearError() = _state.update { it.copy(error = null) }

    /**
     * Deletes the edited objet with « Annuler » (see
     * [UndoableActions.deleteObjet]): hidden at once, really deleted ~5 s
     * later. [onDeleted] closes the editor (and the fiche underneath).
     */
    fun delete(onDeleted: () -> Unit) {
        val target = editingEntity ?: return
        // Hard guard against re-entry: a rapid double tap must close the
        // editor only once.
        if (!deleteInFlight.compareAndSet(false, true)) return
        undoableActions.deleteObjet(target.localId, target.nom)
        onDeleted()
    }

    /**
     * Saves the form. Offline-safe: when the NAS write fails the objet is
     * still stored on this phone (pending sync) and that counts as saved,
     * with a notice.
     *
     * @param addAnother « Enregistrer et ajouter un autre » (add mode): the
     *   form stays open, keeps the place and the category, and clears the
     *   per-item fields; « Tournevis ajouté » is shown.
     * @param onClose called on success when the screen should close (a plain
     *   « Enregistrer », or any save in edit mode).
     */
    fun save(addAnother: Boolean = false, onClose: () -> Unit) {
        val s = _state.value
        if (s.loading) return
        s.missingHint?.let { hint ->
            _state.update { it.copy(error = hint) }
            return
        }
        if (s.isUploading) {
            _state.update { it.copy(error = "Patientez : une photo est en cours d'envoi.") }
            return
        }
        val zoneId = s.zoneId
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
                        zoneId = requireNotNull(zoneId),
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
                        runCatching { settingsRepository.addRecentEmplacement(emplacementId) }
                        // A location photo taken for an EXISTING emplacement
                        // is pushed to that emplacement now.
                        val photoWarning = if (s.emplacementId != null && s.photoEmplacementUrl != null) {
                            updateExistingEmplacementPhoto(s.emplacementId, s.photoEmplacementUrl)
                        } else {
                            null
                        }
                        onSaved(s, emplacementId, offlineNote, photoWarning, addAnother, onClose)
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

    private fun onSaved(
        s: AddFormState,
        emplacementId: Long,
        offlineNote: String?,
        photoWarning: String?,
        addAnother: Boolean,
        onClose: () -> Unit,
    ) {
        val nom = s.nom.trim()
        // One message (a new one would replace the previous on screen).
        val notes = listOfNotNull(offlineNote, photoWarning)
        if (s.isEditing) {
            _state.update { it.copy(saving = false) }
            baseline = _state.value
            if (notes.isNotEmpty()) uiMessages.show(notes.joinToString("\n"), long = true)
            onClose()
            return
        }
        val text = if (notes.isEmpty()) "$nom ajouté" else "$nom ajouté. " + notes.joinToString("\n")
        uiMessages.show(text, long = notes.isNotEmpty())
        if (!addAnother) {
            _state.update { it.copy(saving = false) }
            baseline = _state.value
            onClose()
            return
        }
        // Rafale: same place and category; only the per-item fields are
        // cleared (name, photo, quantity, description, expiry). The emplacement
        // photo, already applied, is not offered again.
        _suggestions.value = emptyList()
        _state.update {
            it.copy(
                saving = false,
                emplacementId = emplacementId,
                newEmplacementNom = "",
                photoEmplacementUrl = null,
                nom = "",
                photoObjetUrl = null,
                quantite = "",
                notes = "",
                dateExpiration = null,
                error = null,
                resetCount = it.resetCount + 1,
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
                    "La photo de l'emplacement n'a pas pu être mise à jour : " +
                        (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue")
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

    private companion object {
        const val MAX_QUANTITY = 9_999
    }
}
