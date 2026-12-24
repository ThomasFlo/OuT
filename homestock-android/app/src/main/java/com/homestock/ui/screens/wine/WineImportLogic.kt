package com.homestock.ui.screens.wine

import java.util.Locale

/**
 * Pure helpers of the photo import (no Android dependency), kept apart so
 * they stay trivially testable.
 */
object WineImportLogic {
    /** Max bottles of one card (stepper bound). */
    const val MAX_QUANTITY = 99

    /**
     * Credits of one standard analysis when GET /vins/enrich/info is not
     * available (Perplexity Sonar benchmark, ~1 750 rounded).
     */
    const val DEFAULT_ENRICH_CREDITS = 1800

    private val PRICE = Regex("""(\d{1,5})(?:\s*[.,€]\s*(\d{1,2}))?""")
    private val THOUSANDS = Regex("""(?<=\d)[ \u202F\u00A0](?=\d{3}\b)""")

    /** 21.9 from "21,90 €", "21.9€", "21€90", "€ 21" (null when no number). */
    fun parsePrice(text: String?): Double? {
        if (text.isNullOrBlank()) return null
        val m = PRICE.find(text.replace(THOUSANDS, "")) ?: return null
        val euros = m.groupValues[1].toIntOrNull() ?: return null
        val centsText = m.groupValues[2].let { if (it.length == 1) it + "0" else it }
        val cents = centsText.toIntOrNull() ?: 0
        val value = euros + cents / 100.0
        return value.takeIf { it > 0.0 && it < 100_000.0 }
    }

    /** 21.9 → "21,90 €". */
    fun formatPrice(value: Double): String = String.format(Locale.FRANCE, "%.2f €", value)

    /**
     * The fiche's description for a scanned bottle: "Prix d'achat : 21,90 €"
     * when a price was read (or typed), else null. Handwritten notes are
     * deliberately never imported.
     */
    fun priceNote(priceText: String?): String? {
        val value = parsePrice(priceText)
        val shown = when {
            value != null -> formatPrice(value)
            !priceText.isNullOrBlank() -> priceText.trim()
            else -> return null
        }
        return "Prix d'achat : $shown"
    }

    /**
     * Appellation saved on the fiche: the classification is appended unless
     * already there ("Margaux" + "Grand Cru Classé" → "Margaux Grand Cru
     * Classé"; "Saint-Émilion Grand Cru" + "Grand Cru" stays as is).
     */
    fun appellationWithClassement(appellation: String, classement: String): String {
        val app = appellation.trim()
        val cls = classement.trim()
        if (cls.isEmpty() || app.isEmpty()) return app
        return if (fold(app).contains(fold(cls))) app else "$app $cls"
    }

    /** Name of a new fiche: the read name, else "<appellation> <millésime>". */
    fun ficheName(nom: String, appellation: String, millesime: Int?): String =
        nom.trim().ifBlank {
            buildString {
                append(appellation.trim().ifBlank { "Bouteille" })
                millesime?.let { append(" $it") }
            }
        }

    /** "1 bouteille", "4 bouteilles". */
    fun bottles(n: Int): String = "$n bouteille" + if (n > 1) "s" else ""

    /** Message shown back in the wine list after an import. */
    fun resultMessage(added: Int, enrichLaunched: Boolean, pending: Int, failed: Int): String =
        buildString {
            append(bottles(added))
            append(if (added > 1) " ajoutées" else " ajoutée")
            if (enrichLaunched) append(" · analyse en cours")
            if (pending > 0) append(" · $pending en attente d'envoi au NAS")
            if (failed > 0) append(" · $failed échec" + if (failed > 1) "s" else "")
        }

    private fun fold(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
}
