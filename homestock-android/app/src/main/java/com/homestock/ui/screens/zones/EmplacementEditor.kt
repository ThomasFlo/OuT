package com.homestock.ui.screens.zones

import com.homestock.data.local.EmplacementEntity
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.repository.HomeStockRepository
import com.homestock.ui.components.relativePhotoPath
import com.homestock.ui.feedback.UiMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** In-progress emplacement being created (id == null) or edited, in zone [zoneId]. */
data class EmplacementDraft(
    val zoneId: Long,
    val id: Long? = null,
    val nom: String = "",
    val description: String = "",
    val photoUrl: String? = null,
    val uploading: Boolean = false,
    val saving: Boolean = false,
)

/**
 * Create / edit / delete of emplacements, shared by the zone screen and the
 * emplacement screen (one instance per ViewModel, running in its scope).
 *
 * The draft of the create / edit dialog lives here, not in the dialog, so
 * the typed name / description / photo survive the full-screen camera
 * round-trip (which removes the dialog from the composition). Every write
 * goes to the NAS; outcomes are reported in the app snackbar ([messages]).
 * Deleting never cascades: a non-empty emplacement is migrated first
 * ([migrateAndDelete]), the NAS refuses to delete it otherwise.
 */
class EmplacementEditor(
    private val repository: HomeStockRepository,
    private val messages: UiMessages,
    private val scope: CoroutineScope,
) {
    private val _draft = MutableStateFlow<EmplacementDraft?>(null)
    val draft: StateFlow<EmplacementDraft?> = _draft.asStateFlow()

    /** A photo set straight on a saved emplacement ([replacePhoto]) is uploading. */
    private val _photoUploading = MutableStateFlow(false)
    val photoUploading: StateFlow<Boolean> = _photoUploading.asStateFlow()

    // ----- Create / edit draft -----

    fun startCreate(zoneId: Long) {
        _draft.value = EmplacementDraft(zoneId = zoneId)
    }

    fun startEdit(emp: EmplacementEntity) {
        _draft.value = EmplacementDraft(
            zoneId = emp.zoneId,
            id = emp.id,
            nom = emp.nomEmplacement,
            description = emp.description.orEmpty(),
            photoUrl = emp.photoUrl,
        )
    }

    fun cancel() {
        if (_draft.value?.saving == true) return // let the save finish
        _draft.value = null
    }

    fun update(transform: (EmplacementDraft) -> EmplacementDraft) {
        _draft.value = _draft.value?.let(transform)
    }

    /** True while [other] is still the draft on screen (not cancelled / replaced). */
    private fun isCurrent(other: EmplacementDraft): Boolean {
        val now = _draft.value ?: return false
        return now.id == other.id && now.zoneId == other.zoneId
    }

    fun uploadDraftPhoto(bytes: ByteArray) {
        val current = _draft.value ?: return
        _draft.value = current.copy(uploading = true)
        scope.launch {
            val url = repository.uploadPhoto(bytes)
            if (!isCurrent(current)) return@launch
            if (url == null) {
                // Keep the previous photo: a failed upload must not erase it.
                update { it.copy(uploading = false) }
                messages.show(
                    "L'envoi de la photo a échoué (NAS injoignable ?). " +
                        "La photo précédente est conservée.",
                    long = true,
                )
                return@launch
            }
            // The relative path is stored (portable across NAS addresses),
            // as for objet photos.
            update { it.copy(photoUrl = relativePhotoPath(url), uploading = false) }
        }
    }

    fun removeDraftPhoto() {
        update { it.copy(photoUrl = null) }
    }

    fun save() {
        val d = _draft.value ?: return
        if (d.saving || d.uploading) return
        val nom = d.nom.trim()
        if (nom.isBlank()) {
            messages.show("Le nom est requis")
            return
        }
        _draft.value = d.copy(saving = true)
        scope.launch {
            try {
                if (d.id == null) {
                    repository.createEmplacement(
                        zoneId = d.zoneId,
                        nom = nom,
                        description = d.description.trim().ifBlank { null },
                        photoUrl = d.photoUrl,
                    )
                    messages.show("Emplacement « $nom » créé")
                } else {
                    repository.updateEmplacement(
                        EmplacementEntity(
                            id = d.id,
                            zoneId = d.zoneId,
                            nomEmplacement = nom,
                            description = d.description.trim().ifBlank { null },
                            photoUrl = d.photoUrl,
                        ),
                    )
                    messages.show("Emplacement mis à jour")
                }
                _draft.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The dialog stays open with what was typed.
                update { it.copy(saving = false) }
                messages.show("Échec : ${errorText(e)}", long = true)
            }
        }
    }

    // ----- Photo straight on a saved emplacement -----

    /** Uploads [bytes] and makes it the photo of [emp] (the previous one is kept on failure). */
    fun replacePhoto(emp: EmplacementEntity, bytes: ByteArray) {
        if (_photoUploading.value) return
        _photoUploading.value = true
        scope.launch {
            try {
                val url = repository.uploadPhoto(bytes)
                if (url == null) {
                    messages.show(
                        "L'envoi de la photo a échoué (NAS injoignable ?).",
                        long = true,
                    )
                    return@launch
                }
                // Re-read: the name / description may have changed meanwhile.
                val fresh = repository.getEmplacement(emp.id) ?: emp
                repository.updateEmplacement(fresh.copy(photoUrl = relativePhotoPath(url)))
                messages.show("Photo de l'emplacement enregistrée")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show("Échec : ${errorText(e)}", long = true)
            } finally {
                _photoUploading.value = false
            }
        }
    }

    // ----- Deletion (never a cascade) -----

    /** Deletes an EMPTY emplacement; [onDeleted] runs once the NAS has accepted. */
    fun delete(emp: EmplacementEntity, onDeleted: () -> Unit = {}) {
        scope.launch {
            try {
                repository.deleteEmplacement(emp.id)
                messages.show("Emplacement « ${emp.nomEmplacement} » supprimé")
                onDeleted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show("Suppression refusée : ${errorText(e)}", long = true)
            }
        }
    }

    /**
     * Moves every objet of [source] into [targetEmpId], then deletes the
     * (now empty) source, in one server-side transaction.
     */
    fun migrateAndDelete(source: EmplacementEntity, targetEmpId: Long, onDeleted: () -> Unit = {}) {
        scope.launch {
            try {
                repository.migrateEmplacement(source.id, targetEmpId, deleteSource = true)
                messages.show("Emplacement supprimé, contenu transféré")
                onDeleted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show("Migration échouée : ${errorText(e)}", long = true)
            }
        }
    }

    /** Local count of objets stored in [empId], for the delete dialog's wording. */
    suspend fun objetsCount(empId: Long): Int = repository.countObjetsForEmplacement(empId)

    private fun errorText(e: Throwable): String =
        apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"
}
