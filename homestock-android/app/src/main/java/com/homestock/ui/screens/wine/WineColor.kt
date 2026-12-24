package com.homestock.ui.screens.wine

import com.homestock.data.local.ObjetEntity
import com.homestock.util.normalizeForSearch

/**
 * The cellar's filter / stats families. Display only: the stored type stays
 * one of WineTypes.ALL (Rouge / Blanc / Rosé / Champagne / Autre) and is
 * never rewritten. Sparkling wines are stored as "Champagne"; sweet wines
 * as "Blanc", recognised here from their appellation or name.
 */
enum class WineColor(val label: String, private val plural: String) {
    ROUGE("Rouge", "rouges"),
    BLANC("Blanc", "blancs"),
    ROSE("Rosé", "rosés"),
    EFFERVESCENT("Effervescent", "effervescents"),
    LIQUOREUX("Liquoreux", "liquoreux"),
    ;

    /** "1 rouge", "12 rouges", "3 liquoreux". */
    fun count(n: Int): String = "$n " + if (n > 1) plural else label.lowercase()

    companion object {
        private val SPARKLING = Regex(
            "\\b(champagnes?|effervescents?|cremants?|mousseux|petillants?|prosecco|cava|" +
                "blanquette|clairette de die|sparkling|bulles)\\b",
        )
        private val SWEET = Regex(
            "\\b(liquoreux|moelleux|doux|sauternes|barsac|loupiac|monbazillac|cerons|" +
                "sainte-croix-du-mont|cadillac|coteaux du layon|quarts de chaume|bonnezeaux|" +
                "vendanges tardives|grains nobles|vin de paille|vin doux naturel|tokaj|tokaji|" +
                "rivesaltes|banyuls|maury|beaumes-de-venise|porto|yquem)\\b",
        )

        /**
         * The family of one bottle, from its stored type first, then its
         * appellation / name; null when unknown ("Autre" without a hint).
         */
        fun of(type: String?, appellation: String?, nom: String?): WineColor? {
            val t = normalizeForSearch(type.orEmpty().trim())
            val text = normalizeForSearch(listOfNotNull(appellation, nom).joinToString(" "))
            return when {
                SPARKLING.containsMatchIn(t) -> EFFERVESCENT
                t == "rouge" -> ROUGE
                t == "rose" -> ROSE
                SWEET.containsMatchIn(t) -> LIQUOREUX
                // A white (or untyped) wine named like a sparkling / sweet one.
                SPARKLING.containsMatchIn(text) -> EFFERVESCENT
                SWEET.containsMatchIn(text) -> LIQUOREUX
                t == "blanc" -> BLANC
                else -> null
            }
        }

        fun of(wine: ObjetEntity): WineColor? = of(wine.vinType, wine.vinAppellation, wine.nom)
    }
}
