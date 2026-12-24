package com.homestock.ui.screens.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.local.ObjetEntity
import com.homestock.data.remote.WINE_TIER_STANDARD
import com.homestock.data.remote.WineEnrichEvent
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.remote.dto.VinDto
import com.homestock.data.remote.dto.WineEnrichTierDto
import com.homestock.data.repository.HomeStockRepository
import com.homestock.domain.model.Categories
import com.homestock.util.formatThousands
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/** Drinking window streamed ahead of the sommelier text (WineEnrichEvent.Window). */
data class StreamedWindow(
    val apogeeMin: Int?,
    val apogeeMax: Int?,
    val keepMax: Int?,
)

data class ObjetDetailState(
    val objet: ObjetEntity? = null,
    val zoneId: Long? = null,
    val zoneNom: String? = null,
    val zoneIcone: String? = null,
    val zoneCouleur: String? = null,
    /** Site of the zone when not home ("Chez mes parents"), null at home. */
    val zoneSite: String? = null,
    val emplacementNom: String? = null,
    val emplacementPhotoUrl: String? = null,
    val emplacementDescription: String? = null,
    // Wine enrichment is fetched from the server on demand (not cached locally
    // in Room) so the rest of the app stays unaware of it.
    val vinEnrichment: VinDto? = null,
    val enriching: Boolean = false,
    /** Sommelier text received during the analysis — null while idle. */
    val streamingSummary: String? = null,
    /** Years received before the text is finished, shown right away. */
    val streamingWindow: StreamedWindow? = null,
    /** Short progress line while analysing ("En attente…", "Recherche d'informations…"). */
    val enrichStatus: String? = null,
    val enrichmentError: String? = null,
    /**
     * Analysis tiers offered by the NAS (standard, pro, extra, local) with
     * their estimated credits; empty until loaded or with an older NAS.
     */
    val enrichTiers: List<WineEnrichTierDto> = emptyList(),
    /** "Analyse terminée · Perplexity Sonar · 1 728 crédits" after a run. */
    val enrichResult: String? = null,
    /** True while a "Déboucher" request is in flight (button disabled). */
    val openingBottle: Boolean = false,
    /** The object no longer exists locally (deleted here, in the editor or on another phone). */
    val deleted: Boolean = false,
)

@HiltViewModel
class ObjetDetailViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val localId: Long = savedStateHandle.get<String>("localId")?.toLongOrNull() ?: -1L

    private val _state = MutableStateFlow(ObjetDetailState())
    val state: StateFlow<ObjetDetailState> = _state.asStateFlow()

    /** One-shot user feedback (snackbar). */
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    // Atomic re-entry guards: the delete/openBottle buttons can be tapped twice
    // before the UI has a chance to disable them.
    private val deleteInFlight = AtomicBoolean(false)
    private val openBottleInFlight = AtomicBoolean(false)

    private var enrichmentFetched = false

    init {
        observe()
    }

    /**
     * Follows the Room row, so the fiche refreshes by itself after an edit,
     * a "Déboucher" or a realtime sync — and notices when it disappears.
     */
    private fun observe() {
        viewModelScope.launch {
            repository.observeObjet(localId).collect { objet ->
                if (objet == null || objet.pendingDelete) {
                    _state.update { it.copy(deleted = true) }
                    return@collect
                }
                val emp = repository.getEmplacement(objet.emplacementId)
                val zone = emp?.let { repository.getZone(it.zoneId) }
                _state.update {
                    it.copy(
                        objet = objet,
                        zoneId = zone?.id,
                        zoneNom = zone?.nom,
                        zoneIcone = zone?.icone,
                        zoneCouleur = zone?.couleur,
                        zoneSite = zone?.site?.takeIf { it.isNotBlank() },
                        emplacementNom = emp?.nomEmplacement,
                        emplacementPhotoUrl = emp?.photoUrl,
                        emplacementDescription = emp?.description,
                        deleted = false,
                    )
                }
                // For wines, pull the enrichment from the server once. The
                // local Room cache doesn't carry these columns so we hit the
                // network; failure is silent (the fiche just doesn't show the
                // extra panel).
                val serverId = objet.serverId
                if (!enrichmentFetched && objet.categorie == Categories.WINE && serverId != null) {
                    enrichmentFetched = true
                    viewModelScope.launch {
                        val vin = repository.fetchVinDto(serverId)
                        if (vin != null) _state.update { it.copy(vinEnrichment = vin) }
                    }
                    loadEnrichTiers()
                }
            }
        }
    }

    /**
     * Loads the analysis tiers and their estimated credits (silent on
     * failure: the fiche then shows the plain "Analyser" button). Called
     * once per fiche and again after each analysis, as the estimates follow
     * the real runs.
     */
    private fun loadEnrichTiers() {
        viewModelScope.launch {
            val info = repository.wineEnrichInfo() ?: return@launch
            val tiers = info.tiers.orEmpty().filterNotNull().filter { !it.tier.isNullOrBlank() }
            _state.update { it.copy(enrichTiers = tiers) }
        }
    }

    /**
     * Streams the analysis of [tier] ("standard", "pro", "extra" or "local")
     * from the server. The drinking window arrives first as its own event
     * and is shown immediately, then [ObjetDetailState.streamingSummary].
     * The terminal Done event swaps to the final
     * [ObjetDetailState.vinEnrichment] and fills
     * [ObjetDetailState.enrichResult]; Failed surfaces the message.
     */
    fun enrichWine(tier: String = WINE_TIER_STANDARD) {
        val obj = _state.value.objet ?: return
        val serverId = obj.serverId ?: return
        if (_state.value.enriching) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    enriching = true,
                    streamingSummary = "",
                    streamingWindow = null,
                    enrichStatus = "Connexion au serveur…",
                    enrichmentError = null,
                    enrichResult = null,
                )
            }
            try {
                repository.enrichWineStream(serverId, tier).collect { event ->
                    when (event) {
                        is WineEnrichEvent.Queued ->
                            // The NAS limits how many analyses run at once.
                            _state.update {
                                it.copy(enrichStatus = "En attente : une autre analyse est en cours…")
                            }
                        WineEnrichEvent.Started ->
                            _state.update {
                                it.copy(
                                    streamingSummary = "",
                                    enrichStatus = "Recherche d'informations sur ce vin…",
                                )
                            }
                        is WineEnrichEvent.Window ->
                            _state.update {
                                it.copy(
                                    streamingWindow = StreamedWindow(
                                        apogeeMin = event.apogeeMin,
                                        apogeeMax = event.apogeeMax,
                                        keepMax = event.keepMax,
                                    ),
                                )
                            }
                        is WineEnrichEvent.SummaryDelta ->
                            _state.update {
                                it.copy(streamingSummary = event.text, enrichStatus = null)
                            }
                        is WineEnrichEvent.Done -> {
                            _state.update {
                                it.copy(
                                    enriching = false,
                                    streamingSummary = null,
                                    streamingWindow = null,
                                    enrichStatus = null,
                                    vinEnrichment = event.objet.vin ?: it.vinEnrichment,
                                    enrichResult = doneLine(event),
                                )
                            }
                            // The estimates follow the real runs: refresh them.
                            loadEnrichTiers()
                        }
                        is WineEnrichEvent.Failed ->
                            _state.update {
                                it.copy(
                                    enriching = false,
                                    streamingSummary = null,
                                    streamingWindow = null,
                                    enrichStatus = null,
                                    enrichmentError = event.message,
                                )
                            }
                    }
                }
                // Stream closed without a terminal event: don't stay "Analyse…" forever.
                _state.update {
                    if (it.enriching) {
                        it.copy(
                            enriching = false,
                            streamingSummary = null,
                            streamingWindow = null,
                            enrichStatus = null,
                            enrichmentError = "La connexion a été interrompue avant la fin de l'analyse.",
                        )
                    } else {
                        it
                    }
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update {
                    it.copy(
                        enriching = false,
                        streamingSummary = null,
                        streamingWindow = null,
                        enrichStatus = null,
                        enrichmentError = apiErrorMessage(e, repository.nasAddress())
                            ?: "Échec de l'enrichissement",
                    )
                }
            }
        }
    }

    /** "Analyse terminée · Perplexity Sonar · 1 728 crédits". */
    private fun doneLine(event: WineEnrichEvent.Done): String = buildString {
        append("Analyse terminée")
        event.modelLabel?.let { append(" · ").append(it) }
        event.credits?.let { append(" · ").append(formatThousands(it)).append(" crédits") }
    }

    fun clearEnrichmentError() {
        _state.update { it.copy(enrichmentError = null) }
    }

    /**
     * Deletes the object. Navigation back happens through [ObjetDetailState.deleted]
     * (the observed row disappears or is flagged pendingDelete when offline),
     * so there is exactly one path back to the list.
     */
    fun delete() {
        val objet = _state.value.objet ?: return
        if (!deleteInFlight.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                runCatching { repository.deleteObjet(objet) }
                    .onFailure { e ->
                        _messages.trySend(
                            "Suppression impossible : " +
                                (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                        )
                    }
            } finally {
                deleteInFlight.set(false)
            }
        }
    }

    fun openBottle() {
        val objet = _state.value.objet ?: return
        if ((objet.vinNombreBouteilles ?: 0) <= 0) return
        val serverId = objet.serverId
        if (serverId == null) {
            _messages.trySend("Bouteille pas encore synchronisée avec le NAS, réessayez plus tard.")
            return
        }
        if (!openBottleInFlight.compareAndSet(false, true)) return
        _state.update { it.copy(openingBottle = true) }
        viewModelScope.launch {
            try {
                // The server decrements the count; refreshAll (inside
                // openBottle) updates Room and the observed row refreshes the UI.
                runCatching { repository.openBottle(serverId) }
                    .onSuccess { _messages.trySend("Bouteille débouchée — santé !") }
                    .onFailure { e ->
                        _messages.trySend(
                            "Impossible de déboucher : " +
                                (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                        )
                    }
            } finally {
                openBottleInFlight.set(false)
                _state.update { it.copy(openingBottle = false) }
            }
        }
    }

    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)
}
