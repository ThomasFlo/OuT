package com.homestock.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bathtub
import androidx.compose.material.icons.filled.Bed
import androidx.compose.material.icons.filled.Chair
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Deck
import androidx.compose.material.icons.filled.DoorFront
import androidx.compose.material.icons.filled.Fireplace
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.Handyman
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Kitchen
import androidx.compose.material.icons.filled.LocalLaundryService
import androidx.compose.material.icons.filled.MeetingRoom
import androidx.compose.material.icons.filled.OutdoorGrill
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Pool
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Roofing
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Stairs
import androidx.compose.material.icons.filled.Warehouse
import androidx.compose.material.icons.filled.Weekend
import androidx.compose.material.icons.filled.Wc
import androidx.compose.material.icons.filled.WineBar
import androidx.compose.material.icons.filled.Yard
import androidx.compose.ui.graphics.vector.ImageVector
import com.homestock.data.local.ZoneEntity

/**
 * Curated catalog of zone icons. Each entry has a stable string [key] (stored
 * server-side in zones.icone) and a Compose [vector] for rendering.
 *
 * The keys are chosen to be human-meaningful and stable; backend seed names
 * that differ (e.g. "door-front") are translated by [ALIASES] so pre-seeded
 * zones still show a sensible icon.
 */
data class ZoneIcon(val key: String, val label: String, val vector: ImageVector)

object ZoneIcons {
    val CATALOG: List<ZoneIcon> = listOf(
        ZoneIcon("home", "Maison", Icons.Filled.Home),
        ZoneIcon("door", "Entrée", Icons.Filled.DoorFront),
        ZoneIcon("room", "Pièce", Icons.Filled.MeetingRoom),
        ZoneIcon("weekend", "Salon", Icons.Filled.Weekend),
        ZoneIcon("chair", "Bureau", Icons.Filled.Chair),
        ZoneIcon("dining", "Salle à manger", Icons.Filled.Restaurant),
        ZoneIcon("kitchen", "Cuisine", Icons.Filled.Kitchen),
        ZoneIcon("shelves", "Étagères", Icons.Filled.Storage),
        ZoneIcon("bed", "Chambre", Icons.Filled.Bed),
        ZoneIcon("bathtub", "Salle de bain", Icons.Filled.Bathtub),
        ZoneIcon("wc", "WC", Icons.Filled.Wc),
        ZoneIcon("closet", "Dressing", Icons.Filled.Checkroom),
        ZoneIcon("laundry", "Buanderie", Icons.Filled.LocalLaundryService),
        ZoneIcon("stairs", "Escalier", Icons.Filled.Stairs),
        ZoneIcon("roofing", "Grenier", Icons.Filled.Roofing),
        ZoneIcon("cellar", "Cave", Icons.Filled.WineBar),
        ZoneIcon("garage", "Garage", Icons.Filled.Garage),
        ZoneIcon("workshop", "Atelier", Icons.Filled.Handyman),
        ZoneIcon("warehouse", "Abri / Remise", Icons.Filled.Warehouse),
        ZoneIcon("firewood", "Abri à bois", Icons.Filled.Fireplace),
        ZoneIcon("box", "Stockage", Icons.Filled.Inventory2),
        ZoneIcon("deck", "Terrasse", Icons.Filled.Deck),
        ZoneIcon("grill", "Barbecue", Icons.Filled.OutdoorGrill),
        ZoneIcon("pool", "Cabanon piscine", Icons.Filled.Pool),
        ZoneIcon("yard", "Jardin", Icons.Filled.Yard),
    )

    private val BY_KEY: Map<String, ZoneIcon> = CATALOG.associateBy { it.key }

    /** Backend seed names (and a few synonyms) → catalog keys. */
    private val ALIASES: Map<String, String> = mapOf(
        "door-front" to "door",
        "horizontal-rule" to "room",
        "desk" to "chair",
        "local-laundry-service" to "laundry",
        "outdoor-grill" to "grill",
        "bathroom" to "bathtub",
        "couch" to "weekend",
        "sofa" to "weekend",
    )

    const val DEFAULT_KEY = "home"

    /** Resolves any stored icon string to a renderable vector, with fallback. */
    fun vectorFor(key: String?): ImageVector {
        if (key == null) return Icons.Filled.Place
        BY_KEY[key]?.let { return it.vector }
        ALIASES[key]?.let { alias -> BY_KEY[alias]?.let { return it.vector } }
        return Icons.Filled.Place
    }
}

/** Colour of a zone nobody has chosen a colour for (server and Room default). */
const val DEFAULT_ZONE_COLOR = "#4A90D9"

/**
 * The zone editor's 12 swatches: distinct hues of the same Material
 * 600–800 depth, so they sit well together and the white icon stays
 * readable on each. The first is the default blue; the same palette seeds
 * the NAS's default zones (homestock-backend app/init_data.py).
 */
val ZONE_COLORS: List<String> = listOf(
    DEFAULT_ZONE_COLOR, // bleu
    "#00897B", // bleu-vert
    "#43A047", // vert
    "#9E9D24", // olive
    "#F9A825", // jaune
    "#FB8C00", // orange
    "#E53935", // rouge
    "#D81B60", // rose
    "#8E24AA", // violet
    "#3949AB", // indigo
    "#6D4C41", // marron
    "#546E7A", // gris-bleu
)

/** Spoken name of a zone colour (TalkBack), falling back to the hex code. */
fun zoneColorLabel(hex: String): String = when (hex.uppercase()) {
    "#4A90D9" -> "Bleu"
    "#00897B" -> "Bleu-vert"
    "#43A047" -> "Vert"
    "#9E9D24" -> "Olive"
    "#F9A825" -> "Jaune"
    "#FB8C00" -> "Orange"
    "#E53935" -> "Rouge"
    "#D81B60" -> "Rose"
    "#8E24AA" -> "Violet"
    "#3949AB" -> "Indigo"
    "#6D4C41" -> "Marron"
    "#546E7A" -> "Gris-bleu"
    // Swatches of earlier versions, still on some zones.
    "#FDD835" -> "Jaune vif"
    "#1E88E5" -> "Bleu vif"
    "#000000" -> "Noir"
    else -> hex
}

/**
 * Order in which « Couleurs distinctes automatiques » hands out the
 * palette: each colour far from the previous one, so neighbouring zones
 * never look alike.
 */
private val DISTINCT_ORDER: List<String> = listOf(
    "#FB8C00", "#43A047", "#8E24AA", "#F9A825", "#00897B", "#E53935",
    "#3949AB", "#9E9D24", "#D81B60", "#6D4C41", "#546E7A",
)

/**
 * « Couleurs distinctes automatiques »: the new colour of each zone still
 * on the default blue. Only those zones change, never a colour the user
 * chose. In list order (shown zones first), the first one keeps the blue,
 * the others get the palette colours no other zone uses yet; once all are
 * taken, the palette starts again. Empty when fewer than two zones are on
 * the default blue (nothing to tell apart).
 */
fun distinctZoneColors(zones: List<ZoneEntity>): List<Pair<ZoneEntity, String>> {
    fun isDefault(couleur: String) = couleur.equals(DEFAULT_ZONE_COLOR, ignoreCase = true)
    val onDefault = zones.filter { isDefault(it.couleur) }.sortedBy { !it.actif }
    if (onDefault.size < 2) return emptyList()
    val taken = zones.filterNot { isDefault(it.couleur) }.mapTo(HashSet()) { it.couleur.uppercase() }
    val fresh = DISTINCT_ORDER.filter { it !in taken }
    return onDefault.drop(1).mapIndexed { index, zone ->
        val colour = fresh.getOrNull(index)
            ?: DISTINCT_ORDER[(index - fresh.size) % DISTINCT_ORDER.size]
        zone to colour
    }
}
