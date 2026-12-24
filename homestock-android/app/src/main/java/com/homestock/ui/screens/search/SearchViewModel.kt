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
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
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

@OptIn(ExperimentalCoroutinesApi::class)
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

    /** The last search, minus objets deleted since (« Annuler » brings them back). */
    val results: StateFlow<List<SearchResult>> =
        combine(_results, repository.hiddenObjetIds) { results, hidden ->
            if (hidden.isEmpty()) results else results.filterNot { it.objet.localId in hidden }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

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

    /** "Consultés récemment" (fiches opened lately, most recent first), located. */
    val recentlyViewed: StateFlow<List<SearchResult>> =
        combine(
            settingsRepository.recentlyViewed.flatMapLatest { ids ->
                if (ids.isEmpty()) flowOf(emptyList()) else repository.observeObjetsByLocalIds(ids)
            },
            places,
        ) { objets, p -> objets.map(p::locate) }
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

    /**
     * Mic of the search field: a "où est X" / "je cherche X" / "tu as vu X"
     * question (spoken answer + fiche), an "add" command, or a plain search.
     */
    fun classifyVoice(text: String): VoiceIntent {
        if (isAddCommand(text)) return VoiceIntent.Add(parser.parseAddCommand(text, zones.value))
        val subject = whereSubject(text)
        return if (subject != null) VoiceIntent.WhereIs(subject) else VoiceIntent.Search(text)
    }

    /**
     * « Où est… ? » panel: everything is a "where" question — "où est…",
     * "où sont…", "je cherche…", "tu as vu…" or just an object's name — and
     * gets a spoken answer, except an explicit "range X dans Y".
     */
    fun classifyWhereVoice(text: String): VoiceIntent {
        if (isAddCommand(text)) return VoiceIntent.Add(parser.parseAddCommand(text, zones.value))
        return VoiceIntent.WhereIs(whereSubject(text) ?: cleanSubject(text))
    }

    private fun isAddCommand(text: String): Boolean {
        val lower = text.trim().lowercase()
        return listOf("range ", "ranger ", "mets ", "ajoute ", "place ").any { lower.startsWith(it) }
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
                    "Je n'ai pas trouvé exactement « $spokenQuery », " +
                        "mais voici des objets similaires.",
                    voiceLanguage.value,
                )
            } else {
                tts.speak(
                    "Je n'ai trouvé aucun objet correspondant à « $spokenQuery ».",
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
 * Leading question forms of a "where is it" phrase (lowercase, ’ → '). Each
 * must be followed by a space or the end: "cherche-pôle" is a tool, not a
 * question. Longer forms come first ("sont rangés" before "sont").
 */
private val WHERE_PREFIX = Regex(
    "^(?:(?:dis[- ]moi|dites[- ]moi|sais[- ]tu|tu sais|est[- ]ce que tu sais)\\s+)?" +
        "(?:o[uù](?:\\s+est[- ]ce\\s+qu(?:e|'))?" +
        "(?:\\s*(?:est rangée?s?|sont rangée?s|se trouve(?:nt)?|j'ai (?:mis|rangée?s?)|" +
        "ai[- ]je (?:mis|rangée?s?)|on a (?:mis|rangée?s?)|tu as (?:mis|rangée?s?)|" +
        "as[- ]tu (?:mis|rangée?s?)|(?:il|elle) (?:y a|est)|(?:ils|elles) sont|y a[- ]t[- ]il|" +
        "(?:je|on) (?:peux |peut )?trouve(?:r)?|puis[- ]je trouver|trouver|est|sont))?" +
        "|je (?:re)?cherche|on cherche|je ne (?:trouve|retrouve) (?:plus|pas)" +
        "|je (?:trouve|retrouve) (?:plus|pas)|j'arrive pas à trouver|je n'arrive pas à trouver" +
        "|(?:est[- ]ce que )?(?:tu as|t'as|vous avez) vu|as[- ]tu vu|avez[- ]vous vu" +
        "|cherche|trouve[- ]moi|montre[- ]moi)(?=\\s|$)\\s*",
)

/** Trailing "… il est où ?" / "… c'est où ?". */
private val WHERE_SUFFIX = Regex(
    "\\s*(?:,\\s*)?(?:(?:il|elle|ils|elles)\\s+(?:est|sont)|c'est|est|sont)\\s+o[uù]$",
)

private val POLITE_SUFFIX = Regex("\\s*(?:,\\s*)?(?:s'il (?:te|vous) pla[iî]t|stp|svp)$")

/** "le marteau" → "marteau", "l'escabeau" → "escabeau", but "lessive" stays. */
private val LEADING_DETERMINER = Regex(
    "^(?:(?:le|la|les|un|une|des|du|de la|mon|ma|mes|ton|ta|tes|notre|nos|votre|vos)\\s+" +
        "|l'|de l')",
)

/**
 * The object of a "where" question — "Où est le tournevis ?" →
 * "tournevis", "je cherche mes clés" → "clés", "le passeport, il est où ?"
 * → "passeport" — or null when [text] is not phrased as one.
 */
internal fun whereSubject(text: String): String? {
    val normalized = normalizePhrase(text)
    val prefix = WHERE_PREFIX.find(normalized)?.takeIf { it.value.isNotBlank() }
    val withoutPrefix = if (prefix != null) normalized.substring(prefix.range.last + 1) else normalized
    val suffix = WHERE_SUFFIX.find(withoutPrefix)
    if (prefix == null && suffix == null) return null
    val core = if (suffix != null) withoutPrefix.substring(0, suffix.range.first) else withoutPrefix
    return cleanSubject(core).ifBlank { null }
}

/** "Le passeport ?" → "passeport": punctuation, politeness and articles removed. */
internal fun cleanSubject(text: String): String =
    normalizePhrase(text)
        .replace(POLITE_SUFFIX, "")
        .replace(LEADING_DETERMINER, "")
        .trim(' ', ',', '?', '!', '.')
        .ifBlank { text.trim() }

private fun normalizePhrase(text: String): String =
    text.trim()
        .lowercase(Locale.FRANCE)
        .replace('’', '\'')
        .trimEnd('?', '!', '.', ' ')
        .replace(Regex("\\s+"), " ")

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
