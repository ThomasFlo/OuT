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
import com.homestock.data.repository.ObjetNotSyncedException
import com.homestock.data.repository.SettingsRepository
import com.homestock.domain.model.Categories
import com.homestock.domain.model.Sites
import com.homestock.ui.components.PlaceSummary
import com.homestock.ui.feedback.UiMessages
import com.homestock.ui.feedback.UndoableActions
import com.homestock.util.formatThousands
import com.homestock.voice.TtsManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
    val emplacementId: Long? = null,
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
    /**
     * Quantity shown while « − » / « + » taps are being debounced, before
     * it is saved; null = the saved [ObjetEntity.quantite] applies.
     */
    val pendingQuantite: Int? = null,
) {
    /** Still reading the objet from the local cache (skeleton on screen). */
    val loading: Boolean get() = objet == null && !deleted

    /** Quantity on screen: the one being tapped in, else the saved one (no quantity = 1). */
    val shownQuantite: Int get() = pendingQuantite ?: objet?.quantite ?: 1
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ObjetDetailViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
    private val uiMessages: UiMessages,
    private val undoableActions: UndoableActions,
    private val tts: TtsManager,
    /** Application scope: a quantity change still saves if the fiche is left at once. */
    private val appScope: CoroutineScope,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val localId: Long = savedStateHandle.get<String>("localId")?.toLongOrNull() ?: -1L

    private val _state = MutableStateFlow(ObjetDetailState())
    val state: StateFlow<ObjetDetailState> = _state.asStateFlow()

    // Atomic re-entry guard: the openBottle button can be tapped twice
    // before the UI has a chance to disable it. (A double delete is ignored
    // by UndoableActions.)
    private val openBottleInFlight = AtomicBoolean(false)

    private var enrichmentFetched = false

    private var voiceLanguage: String = "fr-FR"

    /** « Lire » was used here (only then is the speech stopped when leaving). */
    private var spoke = false

    /** Debounced save of the quantity (« − » / « + » taps in a row = one save). */
    private var quantityJob: Job? = null

    /** The other objets of the same emplacement (« Aussi dans cet emplacement »). */
    val siblings: StateFlow<List<ObjetEntity>> = _state
        .map { it.objet?.emplacementId }
        .distinctUntilChanged()
        .flatMapLatest { empId ->
            if (empId == null) flowOf(emptyList()) else repository.observeObjetsByEmplacement(empId)
        }
        .map { list -> list.filter { it.localId != localId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        observe()
        viewModelScope.launch {
            settingsRepository.settings.collect { voiceLanguage = it.voiceLanguage }
        }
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
                        emplacementId = emp?.id ?: objet.emplacementId,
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
                                it.copy(enrichStatus = "En attente : une autre analyse est en cours…")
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

    /** "Analyse terminée · 1 728 crédits · Perplexity Sonar" (cost first, model last). */
    private fun doneLine(event: WineEnrichEvent.Done): String = buildString {
        append("Analyse terminée")
        event.credits?.let { append(" · ").append(formatThousands(it)).append(" crédits") }
        event.modelLabel?.let { append(" · ").append(it) }
    }

    fun clearEnrichmentError() {
        _state.update { it.copy(enrichmentError = null) }
    }

    /**
     * Deletes the object with « Annuler » (see [UndoableActions.deleteObjet]):
     * it is hidden at once, so [ObjetDetailState.deleted] turns true and the
     * screen goes back — exactly one path back to the list.
     */
    fun delete() {
        val objet = _state.value.objet ?: return
        undoableActions.deleteObjet(objet.localId, objet.nom)
    }

    fun openBottle() {
        val objet = _state.value.objet ?: return
        if ((objet.vinNombreBouteilles ?: 0) <= 0) return
        val serverId = objet.serverId
        if (serverId == null) {
            uiMessages.show("Bouteille pas encore synchronisée avec le NAS, réessayez plus tard.")
            return
        }
        if (!openBottleInFlight.compareAndSet(false, true)) return
        _state.update { it.copy(openingBottle = true) }
        viewModelScope.launch {
            try {
                // The server decrements the count; refreshAll (inside
                // openBottle) updates Room and the observed row refreshes the
                // UI. « Annuler » saves count + 1 the same way.
                undoableActions.openBottle(serverId)
            } finally {
                openBottleInFlight.set(false)
                _state.update { it.copy(openingBottle = false) }
            }
        }
    }

    /**
     * « Déplacer »: saves the objet in [place] right away; « Déplacé vers
     * Garage › Établi · Annuler » follows (see [UndoableActions.moveObjet]).
     */
    fun moveTo(place: PlaceSummary) {
        val objet = _state.value.objet ?: return
        val target = place.emplacementId ?: return
        if (target == objet.emplacementId) return
        undoableActions.moveObjet(objet.localId, target, place.label)
        viewModelScope.launch { runCatching { settingsRepository.addRecentEmplacement(target) } }
    }

    /**
     * « Lire »: says where it is, with the same sentence as the voice
     * « Où est… ? » answer (Sites.locationSentence).
     */
    fun speakLocation() {
        val s = _state.value
        val objet = s.objet ?: return
        spoke = true
        tts.speak(
            Sites.locationSentence(
                nom = objet.nom,
                zoneNom = s.zoneNom,
                emplacementNom = s.emplacementNom,
                site = s.zoneSite,
            ),
            voiceLanguage,
        )
    }

    /**
     * Inline quantity « − » / « + »: shown at once, saved
     * [QUANTITY_SAVE_DELAY_MS] after the last tap (offline-safe: without the
     * NAS it is kept on this phone and pushed on the next sync).
     */
    fun changeQuantity(delta: Int) {
        val s = _state.value
        if (s.objet == null) return
        val next = (s.shownQuantite + delta).coerceIn(0, MAX_QUANTITY)
        if (next == s.shownQuantite) return
        _state.update { it.copy(pendingQuantite = next) }
        quantityJob?.cancel()
        quantityJob = appScope.launch {
            delay(QUANTITY_SAVE_DELAY_MS)
            commitQuantity(next)
        }
    }

    private suspend fun commitQuantity(quantite: Int) {
        try {
            // Re-read: the row may have changed (sync, other phone) meanwhile.
            val row = repository.getObjet(localId) ?: return
            if (row.quantite != quantite) {
                try {
                    repository.saveObjet(row.copy(quantite = quantite))
                } catch (e: ObjetNotSyncedException) {
                    // Saved on this phone; the sync strip shows it is pending.
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            uiMessages.show(
                "Quantité non enregistrée : " +
                    (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                long = true,
            )
        } finally {
            // A newer tap keeps its own pending value.
            _state.update { if (it.pendingQuantite == quantite) it.copy(pendingQuantite = null) else it }
        }
    }

    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)

    override fun onCleared() {
        super.onCleared()
        // « Lire » is about this fiche: stop talking once it is left (but
        // never cut the « Où est… ? » answer that opened it).
        if (spoke) tts.stop()
    }

    private companion object {
        const val QUANTITY_SAVE_DELAY_MS = 700L
        const val MAX_QUANTITY = 9_999
    }
}
