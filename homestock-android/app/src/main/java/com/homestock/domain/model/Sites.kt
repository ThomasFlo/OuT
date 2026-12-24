package com.homestock.domain.model

/**
 * Zone sites: the place / house a zone is in. `null` (or blank) = home,
 * shown as "Chez nous"; any other value is a free label such as
 * "Chez mes parents" (bottles kept in another cellar).
 */
object Sites {
    const val HOME_LABEL = "Chez nous"

    /** Offered as a one-tap choice while no other site exists yet. */
    const val PARENTS_SUGGESTION = "Chez mes parents"

    /** Same rules as the server (schemas.normalize_site): trimmed, collapsed, ≤ 80 chars. */
    fun normalize(site: String?): String? =
        site?.trim()?.split(WHITESPACE)?.joinToString(" ")?.take(MAX_LEN)?.trim()
            ?.takeIf { it.isNotEmpty() }

    fun isHome(site: String?): Boolean = normalize(site) == null

    fun label(site: String?): String = normalize(site) ?: HOME_LABEL

    /** Same site, ignoring case and spacing (null / blank = home). */
    fun same(a: String?, b: String?): Boolean =
        normalize(a)?.lowercase() == normalize(b)?.lowercase()

    /** The distinct non-home sites, sorted alphabetically (case-insensitive). */
    fun others(sites: Iterable<String?>): List<String> =
        sites.mapNotNull(::normalize)
            .distinctBy { it.lowercase() }
            .sortedBy { it.lowercase() }

    /**
     * Groups [items] by site: home first, then the other sites alphabetically.
     * Each key is the site (null = home); the items keep their order.
     */
    fun <T> group(items: List<T>, siteOf: (T) -> String?): List<Pair<String?, List<T>>> {
        val home = items.filter { isHome(siteOf(it)) }
        val others = others(items.map(siteOf)).map { site ->
            site to items.filter { same(siteOf(it), site) }
        }
        return (if (home.isEmpty()) emptyList() else listOf(null to home)) + others
    }

    /**
     * The site as said by the voice answer, addressing the user:
     * "Chez mes parents" → "chez tes parents", "Le chalet" → "au chalet",
     * "La maison de Marc" → "à la maison de Marc", "Lyon" → "à Lyon".
     */
    fun spoken(site: String): String {
        val clean = normalize(site) ?: return ""
        val words = clean.split(" ")
        val first = words.first()
        val rest = words.drop(1).joinToString(" ")
        val lowerFirst = first.lowercase()
        val phrase = when {
            lowerFirst in PREPOSITIONS -> (listOf(lowerFirst) + words.drop(1)).joinToString(" ")
            lowerFirst == "le" && rest.isNotEmpty() -> "au $rest"
            lowerFirst == "les" && rest.isNotEmpty() -> "aux $rest"
            lowerFirst == "la" && rest.isNotEmpty() -> "à la $rest"
            lowerFirst.startsWith("l'") || lowerFirst.startsWith("l’") ->
                "à l'" + clean.substring(2)
            else -> "à $clean"
        }
        return phrase.split(" ").joinToString(" ") { word ->
            SECOND_PERSON[word.lowercase()] ?: word
        }
    }

    /**
     * Sentence read out by "où est …", e.g. "Le Margaux est rangé chez tes
     * parents, dans Cave, dans Étagère 2." (site omitted when at home).
     */
    fun locationSentence(nom: String, zoneNom: String?, emplacementNom: String?, site: String?): String {
        val zone = zoneNom?.takeIf { it.isNotBlank() }
        val emp = emplacementNom?.takeIf { it.isNotBlank() }
        val where = normalize(site)?.let(::spoken)
        if (where == null) {
            return when {
                zone != null && emp != null -> "$nom est rangé dans $zone, dans $emp."
                zone != null -> "$nom est rangé dans $zone."
                emp != null -> "$nom est rangé dans $emp."
                else -> "J'ai trouvé $nom, mais son emplacement n'est pas renseigné."
            }
        }
        val parts = listOfNotNull(where, zone?.let { "dans $it" }, emp?.let { "dans $it" })
        return "$nom est rangé ${parts.joinToString(", ")}."
    }

    private const val MAX_LEN = 80
    private val WHITESPACE = Regex("\\s+")
    private val PREPOSITIONS = setOf(
        "chez", "à", "a", "au", "aux", "en", "dans", "sur", "sous", "près", "vers", "côté",
    )

    /** First person → second person ("mes parents" → "tes parents"). */
    private val SECOND_PERSON = mapOf(
        "mes" to "tes", "ma" to "ta", "mon" to "ton", "moi" to "toi",
        "nos" to "vos", "notre" to "votre", "nous" to "vous",
    )
}
