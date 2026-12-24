package com.homestock.ui.screens.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.ObjetEntity
import com.homestock.data.local.ZoneEntity
import com.homestock.data.repository.HomeStockRepository
import com.homestock.data.repository.SettingsRepository
import com.homestock.domain.model.SearchResult
import com.homestock.domain.model.Sites
import com.homestock.voice.ParsedCommand
import com.homestock.voice.TtsManager
import com.homestock.voice.VoiceParser
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

sealed interface VoiceIntent {
    data class Search(val query: String) : VoiceIntent
    data class Add(val command: ParsedCommand) : VoiceIntent

    /** "Où est mon tournevis ?" — search + speak the location + open the fiche. */
    data class WhereIs(val query: String) : VoiceIntent
}

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    settingsRepository: SettingsRepository,
    private val tts: TtsManager,
) : ViewModel() {

    private val parser = VoiceParser()

    /** One-shot navigation event emitted when a voice "où est X" finds a clear winner. */
    private val _navigateToObjet = Channel<Long>(capacity = Channel.BUFFERED)
    val navigateToObjet: Flow<Long> = _navigateToObjet.receiveAsFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _results = MutableStateFlow<List<SearchResult>>(emptyList())
    val results: StateFlow<List<SearchResult>> = _results.asStateFlow()

    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()

    val voiceLanguage: StateFlow<String> = settingsRepository.settings
        .map { it.voiceLanguage }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "fr-FR")

    val debugMode: StateFlow<Boolean> = settingsRepository.settings
        .map { it.debugMode }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val zones: StateFlow<List<ZoneEntity>> = repository.observeZones()
        .map { it.filter(ZoneEntity::actif) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Zones and emplacements by id, to say where the dashboard's objects are. */
    private val places: Flow<Places> = combine(
        repository.observeZones(),
        repository.observeAllEmplacements(),
    ) { zones, emplacements ->
        Places(zones.associateBy { it.id }, emplacements.associateBy { it.id })
    }

    /** "Récemment ajoutés", each with its zone / emplacement / site (local cache, works offline). */
    val recent: StateFlow<List<SearchResult>> =
        combine(repository.observeRecent(5), places) { objets, p -> objets.map(p::locate) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** "Bientôt périmés", located the same way. */
    val expiringSoon: StateFlow<List<SearchResult>> =
        combine(repository.observeExpiringSoon(7), places) { objets, p -> objets.map(p::locate) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        // Live search-as-you-type, debounced so a keystroke isn't an API call.
        observeLiveSearch()
    }

    @OptIn(FlowPreview::class)
    private fun observeLiveSearch() {
        viewModelScope.launch {
            _query
                .debounce(300)
                .distinctUntilChanged()
                .collect { value ->
                    if (value.isBlank()) {
                        _results.value = emptyList()
                    } else {
                        _searching.value = true
                        _results.value = repository.search(value)
                        _searching.value = false
                    }
                }
        }
    }

    fun onQueryChange(value: String) {
        _query.value = value
        if (value.isBlank()) _results.value = emptyList()
    }

    fun search(value: String = _query.value) {
        _query.value = value
        if (value.isBlank()) {
            _results.value = emptyList()
            return
        }
        viewModelScope.launch {
            _searching.value = true
            _results.value = repository.search(value)
            _searching.value = false
        }
    }

    /** Decide whether a spoken phrase is a "où est X", an "add", or a plain search. */
    fun classifyVoice(text: String): VoiceIntent {
        val lower = text.trim().lowercase()
        val isAdd = listOf("range", "ranger", "mets", "ajoute", "place").any {
            lower.startsWith(it)
        }
        if (isAdd) return VoiceIntent.Add(parser.parseAddCommand(text, zones.value))

        // "Où est X" / "où sont X" / "où se trouve X" — these are lookup
        // questions: we want a spoken answer plus the fiche. stripQuestionWords
        // (in the repository) handles the actual term cleanup before searching.
        val isWhere = lower.startsWith("où ") || lower.startsWith("ou ") ||
            lower.startsWith("où est") || lower.startsWith("ou est")
        return if (isWhere) VoiceIntent.WhereIs(text) else VoiceIntent.Search(text)
    }

    /**
     * Runs a "où est X" lookup: searches, speaks the resulting location aloud
     * and, when there is a confident match, emits a navigation event to open
     * its fiche. When no result is confident enough, speaks a fallback line
     * and leaves the list of similar items in [results].
     */
    fun whereIs(query: String) {
        _query.value = query
        viewModelScope.launch {
            _searching.value = true
            val hits = repository.search(query)
            _results.value = hits
            _searching.value = false

            val spokenQuery = stripQuestionWords(query)
            val top = hits.firstOrNull()
            val confident = top != null && top.score >= CONFIDENT_SCORE
            if (confident && top != null) {
                tts.speak(formatLocationSentence(top, spokenQuery), voiceLanguage.value)
                _navigateToObjet.trySend(top.objet.localId)
            } else if (top != null) {
                tts.speak(
                    "Je n'ai pas trouvé exactement « $spokenQuery », " +
                        "mais voici des objets similaires.",
                    voiceLanguage.value,
                )
            } else {
                tts.speak(
                    "Je n'ai trouvé aucun objet correspondant à « $spokenQuery ».",
                    voiceLanguage.value,
                )
            }
        }
    }

    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)

    /**
     * Name pre-filled by « Ajouter « … » » when a search finds nothing: the
     * query itself, minus the question words of a spoken "où est le
     * marteau ?", with a capital first letter ("Marteau").
     */
    fun nameForAdd(query: String): String {
        val trimmed = query.trim()
        val lower = trimmed.lowercase()
        val isQuestion = lower.startsWith("où ") || lower.startsWith("ou ")
        val base = if (isQuestion) stripQuestionWords(trimmed) else trimmed.trimEnd('?', ' ')
        return base.replaceFirstChar { it.titlecase(Locale.FRANCE) }
    }

    override fun onCleared() {
        super.onCleared()
        tts.stop()
    }

    private companion object {
        // Above this score we trust the top match enough to declare a winner
        // ("X est rangé à Y"). Below, we read the "I didn't find exactly X" line.
        const val CONFIDENT_SCORE = 0.55
    }
}

/** Lookup tables turning a dashboard objet into a located [SearchResult]. */
private class Places(
    val zones: Map<Long, ZoneEntity>,
    val emplacements: Map<Long, EmplacementEntity>,
) {
    fun locate(objet: ObjetEntity): SearchResult {
        val emp = emplacements[objet.emplacementId]
        val zone = emp?.let { zones[it.zoneId] }
        return SearchResult(
            objet = objet,
            zoneNom = zone?.nom,
            emplacementNom = emp?.nomEmplacement,
            score = 0.0,
            emplacementPhotoUrl = emp?.photoUrl,
            zoneSite = zone?.site,
        )
    }
}

/**
 * Builds the sentence read out for a confident match, e.g.
 * "Le tournevis cruciforme est rangé dans Atelier, dans Meuble miroir." or,
 * for another house, "Château Bel-Air est rangé chez tes parents, dans Cave,
 * dans Étagère 2." (see [Sites.locationSentence]).
 */
@Suppress("UNUSED_PARAMETER")
private fun formatLocationSentence(result: SearchResult, query: String): String =
    Sites.locationSentence(
        nom = result.objet.nom,
        zoneNom = result.zoneNom,
        emplacementNom = result.emplacementNom,
        site = result.zoneSite,
    )

/**
 * Strip the same French question/article words the server-side search ranker
 * already removes, so the spoken response uses the user's actual subject —
 * "cruciforme" instead of "où est le tournevis cruciforme".
 */
private fun stripQuestionWords(query: String): String {
    val stop = setOf(
        "où", "ou", "est", "sont", "mes", "mon", "ma", "le", "la", "les",
        "un", "une", "des", "se", "trouve", "trouvent", "?", "quel", "quelle",
    )
    return query.split(" ", "?")
        .map { it.trim().trimEnd('?') }
        .filter { it.isNotBlank() && it.lowercase() !in stop }
        .joinToString(" ")
        .ifBlank { query.trim() }
}
