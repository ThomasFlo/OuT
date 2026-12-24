package com.homestock.ui.feedback

import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.repository.HomeStockRepository
import com.homestock.data.repository.ObjetNotSyncedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Destructive actions with an « Annuler » snackbar, shared by every screen
 * (list, fiche, editor…). Runs in the application scope, so leaving the
 * screen does not cancel a pending delete or an undo.
 */
@Singleton
class UndoableActions @Inject constructor(
    private val repository: HomeStockRepository,
    private val messages: UiMessages,
    private val scope: CoroutineScope,
) {
    /** Objets whose deletion is waiting for the end of their undo window. */
    private val pendingDeletes: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /**
     * Deletes an objet the Gmail way: it disappears at once from every list,
     * search and fiche, « « [nom] » supprimé · Annuler » shows for ~5 s, and
     * only then is the real (offline-first) delete run. « Annuler » brings it
     * back untouched. Nothing is written before the window ends, so if the
     * app dies meanwhile the objet is simply still there.
     *
     * Safe to call twice for the same objet (the second call is ignored).
     * Call from the main thread (UI events).
     */
    fun deleteObjet(localId: Long, nom: String) {
        if (!pendingDeletes.add(localId)) return
        repository.hideObjet(localId)
        // true = undone. Completed by the snackbar's outcome.
        val decision = CompletableDeferred<Boolean>()
        messages.show(
            UiMessage(
                text = "« $nom » supprimé",
                actionLabel = "Annuler",
                durationMillis = UNDO_WINDOW_MS,
                onAction = { decision.complete(true) },
                onDismiss = { decision.complete(false) },
                isActive = { decision.isActive },
            ),
        )
        scope.launch {
            // The host normally answers after ~5 s (longer with TalkBack).
            // Without a host (activity gone) the delete still happens.
            val undone = withTimeoutOrNull(UNDO_SAFETY_TIMEOUT_MS) { decision.await() } ?: false
            // A message never shown yet must not offer « Annuler » any more.
            decision.complete(false)
            try {
                if (undone) {
                    repository.unhideObjet(localId)
                } else {
                    commitDelete(localId, nom)
                }
            } finally {
                pendingDeletes.remove(localId)
            }
        }
    }

    /** The real delete, once the undo window is over. */
    private suspend fun commitDelete(localId: Long, nom: String) {
        try {
            // Re-read: the row may have changed (sync) or vanished (deleted
            // on the other phone) during the window.
            val row = repository.getObjet(localId)
            if (row != null && !row.pendingDelete) repository.deleteObjet(row)
            // Stays hidden: the row is gone (or queued for deletion, which
            // every query already filters). Local ids are never reused.
        } catch (e: CancellationException) {
            repository.unhideObjet(localId)
            throw e
        } catch (e: Exception) {
            repository.unhideObjet(localId)
            messages.show(
                "Suppression de « $nom » impossible : " +
                    (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                long = true,
            )
        }
    }

    /**
     * « Déboucher »: the NAS removes one bottle, then « Bouteille débouchée ·
     * Annuler » is offered. « Annuler » puts the bottle back through the
     * normal save path (count + 1, offline-first) and then calls [onUndone]
     * on the main thread (e.g. refresh the « à boire en priorité » list).
     *
     * @return true when the bottle was opened; failures are already reported
     *   to the user (snackbar).
     */
    suspend fun openBottle(serverId: Long, onUndone: () -> Unit = {}): Boolean {
        val remaining = try {
            repository.openBottle(serverId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            messages.show(
                "Impossible de déboucher : " +
                    (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                long = true,
            )
            return false
        }
        val shownAt = System.currentTimeMillis()
        messages.show(
            UiMessage(
                text = "Bouteille débouchée — santé !",
                actionLabel = "Annuler",
                durationMillis = UNDO_WINDOW_MS,
                onAction = { scope.launch { restoreBottle(serverId, remaining, onUndone) } },
                // Not offered any more if the message could only be shown late.
                isActive = { System.currentTimeMillis() - shownAt < UNDO_SAFETY_TIMEOUT_MS },
            ),
        )
        return true
    }

    private suspend fun restoreBottle(serverId: Long, remaining: Int?, onUndone: () -> Unit) {
        try {
            val row = repository.getObjetByServerId(serverId)
            if (row == null) {
                messages.show("Annulation impossible : bouteille introuvable.")
                return
            }
            // The NAS's answer is the truth; the local row may not have been
            // refreshed yet after the opening.
            val restored = (remaining ?: row.vinNombreBouteilles ?: 0) + 1
            try {
                repository.saveObjet(row.copy(vinNombreBouteilles = restored))
                messages.show("Bouteille remise en cave")
            } catch (e: ObjetNotSyncedException) {
                // Saved on this phone, pushed to the NAS on the next sync.
                messages.show(e.message ?: "Enregistré sur ce téléphone seulement.", long = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            messages.show(
                "Annulation impossible : " +
                    (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                long = true,
            )
        }
        withContext(Dispatchers.Main) { onUndone() }
    }

    /**
     * « Déplacer »: puts objet [localId] in emplacement [toEmplacementId]
     * (offline-first save), then offers « Déplacé vers [destinationLabel] ·
     * Annuler ». « Annuler » puts it back where it was, unless it has been
     * moved again meanwhile. Runs in the application scope, so leaving the
     * fiche right away neither cancels the move nor the undo.
     *
     * [destinationLabel] is what the user picked, e.g. "Garage › Établi".
     * Call from the main thread (UI events).
     */
    fun moveObjet(localId: Long, toEmplacementId: Long, destinationLabel: String) {
        scope.launch {
            val row = try {
                repository.getObjet(localId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (row == null || row.pendingDelete) {
                messages.show("Déplacement impossible : objet introuvable.")
                return@launch
            }
            val from = row.emplacementId
            if (from == toEmplacementId) return@launch
            val onNas = try {
                repository.saveObjet(row.copy(emplacementId = toEmplacementId))
                true
            } catch (e: ObjetNotSyncedException) {
                // Moved on this phone; pushed to the NAS on the next sync.
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.show(
                    "Déplacement impossible : " +
                        (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                    long = true,
                )
                return@launch
            }
            val shownAt = System.currentTimeMillis()
            messages.show(
                UiMessage(
                    text = "Déplacé vers $destinationLabel" +
                        if (onNas) "" else " (sur ce téléphone, envoi au NAS en attente)",
                    actionLabel = "Annuler",
                    durationMillis = UNDO_WINDOW_MS,
                    onAction = { scope.launch { restoreEmplacement(localId, from, toEmplacementId) } },
                    isActive = { System.currentTimeMillis() - shownAt < UNDO_SAFETY_TIMEOUT_MS },
                ),
            )
        }
    }

    private suspend fun restoreEmplacement(localId: Long, from: Long, movedTo: Long) {
        try {
            val row = repository.getObjet(localId)
            if (row == null || row.pendingDelete) {
                messages.show("Annulation impossible : objet introuvable.")
                return
            }
            // Moved again since (other phone, second move): leave it there.
            if (row.emplacementId != movedTo) return
            try {
                repository.saveObjet(row.copy(emplacementId = from))
                messages.show("Déplacement annulé")
            } catch (e: ObjetNotSyncedException) {
                messages.show(e.message ?: "Enregistré sur ce téléphone seulement.", long = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            messages.show(
                "Annulation impossible : " +
                    (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                long = true,
            )
        }
    }

    companion object {
        /** How long « Annuler » is offered (Android may lengthen it for TalkBack). */
        const val UNDO_WINDOW_MS = 5_000L

        /** Longer than any accessibility-extended snackbar (Android's max is 2 min). */
        private const val UNDO_SAFETY_TIMEOUT_MS = 3 * 60_000L
    }
}
