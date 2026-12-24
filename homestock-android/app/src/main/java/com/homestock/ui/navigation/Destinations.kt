package com.homestock.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector

object Routes {
    const val SEARCH = "search"
    const val ZONES = "zones"
    const val CATEGORIES = "categories"
    const val SETTINGS = "settings"
    const val SETUP = "setup"
    const val WINE = "wine"
    const val ADD_WINE = "wine/add"

    /** Photo import of several bottles (review screen). */
    const val WINE_IMPORT = "wine/import"

    /** Registered pattern: source = "camera" | "gallery" (optional, opens it directly). */
    const val WINE_IMPORT_PATTERN = "$WINE_IMPORT?source={source}"

    /** Key in the wine list's SavedStateHandle: the import's result message. */
    const val WINE_IMPORT_RESULT = "wine_import_result"
    const val ADD = "add"

    /**
     * Route pattern registered in the NavHost for the add stepper. Every
     * argument is optional, so plain [ADD] ("add") still matches.
     *  - nom / emp / qty: voice prefill ("range le marteau dans l'atelier")
     *  - zoneId / empId: "Ajouter ici" from a zone or an emplacement
     */
    const val ADD_PATTERN = "$ADD?nom={nom}&zoneId={zoneId}&emp={emp}&qty={qty}&empId={empId}"

    const val ZONE_DETAIL = "zone/{zoneId}"
    const val CATEGORY_DETAIL = "category/{categorie}"
    const val OBJET_DETAIL = "objet/{localId}"
    const val OBJET_EDIT = "objet/{localId}/edit"

    /**
     * Encode a free-text argument ONCE for a route. Navigation decodes it
     * once before it reaches the SavedStateHandle, so ViewModels must NOT
     * decode again (a second URLDecoder pass turns a literal "+" into a
     * space). Spaces are emitted as %20 rather than "+" because Navigation's
     * decoder does not treat "+" as a space.
     */
    fun encodeArg(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    fun addPrefill(
        nom: String? = null,
        zoneId: Long? = null,
        emplacement: String? = null,
        quantite: Int? = null,
        emplacementId: Long? = null,
    ): String {
        val params = buildList {
            nom?.takeIf { it.isNotBlank() }?.let { add("nom=${encodeArg(it)}") }
            zoneId?.let { add("zoneId=$it") }
            emplacement?.takeIf { it.isNotBlank() }?.let { add("emp=${encodeArg(it)}") }
            quantite?.let { add("qty=$it") }
            emplacementId?.let { add("empId=$it") }
        }
        return if (params.isEmpty()) ADD else "$ADD?${params.joinToString("&")}"
    }

    fun wineImport(source: String) = "$WINE_IMPORT?source=${encodeArg(source)}"

    fun zoneDetail(zoneId: Long) = "zone/$zoneId"
    fun categoryDetail(cat: String) = "category/${encodeArg(cat)}"
    fun objetDetail(localId: Long) = "objet/$localId"
    fun editObjet(localId: Long) = "objet/$localId/edit"
}

enum class BottomTab(val route: String, val label: String, val icon: ImageVector) {
    SEARCH(Routes.SEARCH, "Rechercher", Icons.Filled.Search),
    ZONES(Routes.ZONES, "Zones", Icons.Filled.Home),
    CATEGORIES(Routes.CATEGORIES, "Catégories", Icons.Filled.Category),
    SETTINGS(Routes.SETTINGS, "Paramètres", Icons.Filled.Settings),
}
