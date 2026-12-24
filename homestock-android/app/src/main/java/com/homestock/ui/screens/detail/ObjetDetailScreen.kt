package com.homestock.ui.screens.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.homestock.ui.components.EnlargeableImage
import com.homestock.data.remote.WINE_TIER_LOCAL
import com.homestock.data.remote.WINE_TIER_STANDARD
import com.homestock.data.remote.dto.WineEnrichTierDto
import com.homestock.domain.model.Categories
import com.homestock.ui.components.ConfirmDialog
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.SiteBadge
import com.homestock.ui.components.StaticChip
import com.homestock.ui.components.ZoneIcons
import com.homestock.ui.components.parseColor
import com.homestock.ui.components.rememberConfirmHaptic
import com.homestock.util.formatThousands

/**
 * Object detail screen, redesigned as a card-based fiche.
 *
 * The hero card prominently shows the location — emplacement photo when
 * available, otherwise a coloured panel using the zone's colour with the
 * zone icon — because "where is it?" is the dominant question.
 * Underneath, an info card lists clickable chips (zone, emplacement,
 * catégorie) that route the user back to the matching listings, plus the
 * secondary attributes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObjetDetailScreen(
    onBack: () -> Unit,
    onEdit: (Long) -> Unit,
    onZone: (Long) -> Unit = {},
    onCategory: (String) -> Unit = {},
    connected: Boolean = true,
    viewModel: ObjetDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val objet = state.objet
    val confirmHaptic = rememberConfirmHaptic()
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showOpenBottleConfirm by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()

    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it) }
    }

    // The object was deleted (here, from the editor, or on the other phone):
    // leave the stale fiche. Waiting for RESUMED makes sure we pop this
    // screen and not whatever is on top of it.
    LaunchedEffect(state.deleted, lifecycleState) {
        if (state.deleted && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) onBack()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            androidx.compose.material3.TopAppBar(
                title = {
                    Text(
                        objet?.nom ?: "Objet",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
                actions = {
                    objet?.let { o ->
                        IconButton(onClick = { onEdit(o.localId) }) {
                            Icon(Icons.Filled.Edit, contentDescription = "Modifier")
                        }
                    }
                    if (objet != null) {
                        IconButton(onClick = { showDeleteConfirm = true }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Supprimer")
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (objet == null) {
            Box(Modifier.fillMaxSize().padding(padding)) {}
            return@Scaffold
        }
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LocationHero(
                zoneNom = state.zoneNom,
                zoneIcone = state.zoneIcone,
                zoneCouleur = state.zoneCouleur,
                zoneSite = state.zoneSite,
                emplacementNom = state.emplacementNom,
                emplacementDescription = state.emplacementDescription,
                emplacementPhotoUrl = viewModel.photoUrl(state.emplacementPhotoUrl),
                onClick = { state.zoneId?.let(onZone) },
            )

            InfoCard(
                nom = objet.nom,
                categorie = objet.categorie,
                sousCategorie = objet.sousCategorie,
                quantite = objet.quantite,
                unite = objet.unite,
                etat = objet.etat,
                notes = objet.notes,
                ajoutePar = objet.ajoutePar,
                zoneNom = state.zoneNom,
                onZoneClick = { state.zoneId?.let(onZone) },
                onCategoryClick = { onCategory(objet.categorie) },
            )

            viewModel.photoUrl(objet.photoUrl)?.let { url ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    EnlargeableImage(
                        url = url,
                        contentDescription = "Photo de l'objet",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(220.dp),
                    )
                }
            }

            if (objet.categorie == Categories.WINE) {
                WineCard(
                    appellation = objet.vinAppellation,
                    domaine = objet.vinDomaine,
                    millesime = objet.vinMillesime,
                    type = objet.vinType,
                    bouteilles = objet.vinNombreBouteilles,
                    enrichment = state.vinEnrichment,
                    enriching = state.enriching,
                    streamingSummary = state.streamingSummary,
                    streamingWindow = state.streamingWindow,
                    enrichStatus = state.enrichStatus,
                    enrichTiers = state.enrichTiers,
                    enrichResult = state.enrichResult,
                    openingBottle = state.openingBottle,
                    onOpenBottle = { showOpenBottleConfirm = true },
                    onEnrich = { tier -> viewModel.enrichWine(tier) },
                    connected = connected,
                )
            }
        }
    }

    state.enrichmentError?.let { msg ->
        ConfirmDialog(
            title = "Enrichissement impossible",
            message = msg,
            confirmLabel = "OK",
            destructive = false,
            onConfirm = { viewModel.clearEnrichmentError() },
            onDismiss = { viewModel.clearEnrichmentError() },
        )
    }

    if (showDeleteConfirm && objet != null) {
        ConfirmDialog(
            title = "Supprimer « ${objet.nom} » ?",
            message = "Cette action est définitive.",
            confirmLabel = "Supprimer",
            destructive = true,
            onConfirm = {
                confirmHaptic()
                showDeleteConfirm = false
                viewModel.delete()
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }

    if (showOpenBottleConfirm && objet != null) {
        val left = (objet.vinNombreBouteilles ?: 0) - 1
        ConfirmDialog(
            title = "Déboucher une bouteille ?",
            message = "« ${objet.vinAppellation ?: objet.nom} » : il en restera " +
                "${left.coerceAtLeast(0)}.",
            confirmLabel = "Déboucher",
            onConfirm = {
                confirmHaptic()
                showOpenBottleConfirm = false
                viewModel.openBottle()
            },
            onDismiss = { showOpenBottleConfirm = false },
        )
    }
}

/**
 * Hero card showcasing where the object lives. Falls back gracefully when
 * pieces of info are missing: emplacement photo → coloured panel with zone
 * icon → plain "Sans emplacement" tile. The location text is always overlaid
 * at the bottom for legibility, with a dark gradient when on top of a photo.
 */
@Composable
private fun LocationHero(
    zoneNom: String?,
    zoneIcone: String?,
    zoneCouleur: String?,
    zoneSite: String?,
    emplacementNom: String?,
    emplacementDescription: String?,
    emplacementPhotoUrl: String?,
    onClick: () -> Unit,
) {
    val zoneColor = zoneCouleur?.let(::parseColor) ?: MaterialTheme.colorScheme.primary
    val hasPhoto = !emplacementPhotoUrl.isNullOrBlank()
    Card(
        // With a photo, a tap opens the full-screen viewer (finding *where* the
        // object is, is the whole point of this card). Zone navigation stays
        // one tap away via the zone chip in the info card just below. Without a
        // photo there's nothing to enlarge, so the card navigates to the zone.
        modifier = Modifier
            .fillMaxWidth()
            .then(if (hasPhoto) Modifier else Modifier.clickable(onClick = onClick)),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        // A minimum, not a fixed height: at 200 % font size the location text
        // grows the card instead of being clipped. The backgrounds follow
        // the card's size (matchParentSize).
        Box(modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp)) {
            if (emplacementPhotoUrl != null && hasPhoto) {
                EnlargeableImage(
                    url = emplacementPhotoUrl,
                    contentDescription = "Photo de l'emplacement",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
                // Dark gradient at the bottom so the location text stays readable
                // regardless of the photo's content.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f)),
                                startY = 200f,
                            ),
                        ),
                )
            } else {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(zoneColor),
                    // Top, not centre: the text below may grow (large fonts).
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Icon(
                        ZoneIcons.vectorFor(zoneIcone),
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier
                            .padding(top = 20.dp)
                            .size(80.dp),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    // Room for the big zone icon above the text.
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 112.dp),
            ) {
                // Stored in another house: say it first ("Chez mes parents").
                if (!zoneSite.isNullOrBlank()) {
                    SiteBadge(zoneSite, Modifier.padding(bottom = 6.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(zoneColor),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            ZoneIcons.vectorFor(zoneIcone),
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.size(8.dp))
                    Text(
                        zoneNom ?: "Sans zone",
                        color = if (emplacementPhotoUrl.isNullOrBlank()) Color.White else Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                    )
                }
                if (!emplacementNom.isNullOrBlank()) {
                    Spacer(Modifier.size(4.dp))
                    Text(
                        emplacementNom,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp,
                    )
                }
                if (!emplacementDescription.isNullOrBlank()) {
                    Text(
                        emplacementDescription,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoCard(
    nom: String,
    categorie: String,
    sousCategorie: String?,
    quantite: Int?,
    unite: String?,
    etat: String?,
    notes: String?,
    ajoutePar: String?,
    zoneNom: String?,
    onZoneClick: () -> Unit,
    onCategoryClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(nom, style = MaterialTheme.typography.headlineSmall)

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!zoneNom.isNullOrBlank()) {
                    AssistChip(
                        onClick = onZoneClick,
                        label = { Text(zoneNom) },
                        leadingIcon = {
                            Icon(Icons.Filled.Place, contentDescription = null,
                                modifier = Modifier.size(AssistChipDefaults.IconSize))
                        },
                    )
                }
                AssistChip(
                    onClick = onCategoryClick,
                    label = { Text(categorie) },
                    leadingIcon = {
                        Icon(Icons.Filled.Category, contentDescription = null,
                            modifier = Modifier.size(AssistChipDefaults.IconSize))
                    },
                )
            }

            sousCategorie?.takeIf { it.isNotBlank() }?.let {
                DetailRow("Sous-catégorie", it)
            }
            quantite?.let {
                DetailRow("Quantité", "$it ${unite.orEmpty()}".trim())
            }
            etat?.takeIf { it.isNotBlank() }?.let { DetailRow("État", it) }
            notes?.takeIf { it.isNotBlank() }?.let { DetailRow("Notes", it) }
            ajoutePar?.takeIf { it.isNotBlank() }?.let { DetailRow("Ajouté par", it) }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun WineCard(
    appellation: String?,
    domaine: String?,
    millesime: Int?,
    type: String?,
    bouteilles: Int?,
    enrichment: com.homestock.data.remote.dto.VinDto?,
    enriching: Boolean,
    streamingSummary: String?,
    streamingWindow: StreamedWindow?,
    enrichStatus: String?,
    enrichTiers: List<WineEnrichTierDto>,
    enrichResult: String?,
    openingBottle: Boolean,
    onOpenBottle: () -> Unit,
    onEnrich: (tier: String) -> Unit,
    /** The analysis runs on the NAS: greyed out (with the reason) while offline. */
    connected: Boolean = true,
) {
    // "Analyser" runs the standard tier; the other tiers (pro, extra, then
    // the discouraged local one) live in the "Plus précis…" menu.
    val standardTier = enrichTiers.firstOrNull { it.tier == WINE_TIER_STANDARD }
    val otherTiers = enrichTiers
        .filter { it.tier != WINE_TIER_STANDARD }
        .sortedBy { if (it.tier == WINE_TIER_LOCAL) 1 else 0 }
    var tierMenuOpen by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "Vin",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            appellation?.takeIf { it.isNotBlank() }?.let { DetailRow("Appellation", it) }
            domaine?.takeIf { it.isNotBlank() }?.let { DetailRow("Domaine", it) }
            millesime?.let { DetailRow("Millésime", it.toString()) }
            type?.takeIf { it.isNotBlank() }?.let { DetailRow("Type", it) }
            bouteilles?.let { DetailRow("Bouteilles restantes", it.toString()) }

            // Progress line (queued / searching) until the text arrives.
            if (enriching && !enrichStatus.isNullOrBlank()) {
                Spacer(Modifier.size(6.dp))
                Text(
                    enrichStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }

            // The drinking window is sent before the text: show it at once.
            if (enriching && streamingWindow != null) {
                DrinkingWindowRows(
                    apogeeMin = streamingWindow.apogeeMin,
                    apogeeMax = streamingWindow.apogeeMax,
                    keepMax = streamingWindow.keepMax,
                )
            }

            // While analysing, show the sommelier text as it arrives.
            // The cursor "▍" gives a visible "still working" cue.
            if (enriching && !streamingSummary.isNullOrBlank()) {
                Spacer(Modifier.size(6.dp))
                Text(
                    "$streamingSummary▍",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }

            enrichment?.let { e ->
                e.enrichmentSummary?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.size(6.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
                // Break the three drinking dates out as separate rows so the
                // user can read each one at a glance. While a new analysis
                // streams, its own window (above) replaces these.
                if (!(enriching && streamingWindow != null)) {
                    DrinkingWindowRows(
                        apogeeMin = e.apogeeYearMin,
                        apogeeMax = e.apogeeYearMax,
                        keepMax = e.keepingYearMax,
                    )
                }

                // Pairings are information, not actions: plain labels (no
                // click target that does nothing).
                e.pairingsIdeal?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.size(4.dp))
                    Text("Accords idéaux", fontWeight = FontWeight.SemiBold)
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        it.split(",").map { p -> p.trim() }.filter { p -> p.isNotEmpty() }
                            .forEach { dish -> StaticChip(dish) }
                    }
                }
                e.pairingsPossible?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.size(2.dp))
                    Text("Aussi possible", fontWeight = FontWeight.SemiBold)
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        it.split(",").map { p -> p.trim() }.filter { p -> p.isNotEmpty() }
                            .forEach { dish -> StaticChip(dish) }
                    }
                }
            }

            Spacer(Modifier.size(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onOpenBottle,
                    modifier = Modifier.weight(1f),
                    enabled = (bouteilles ?: 0) > 0 && !openingBottle,
                ) { Text(if (openingBottle) "Débouchage…" else "Déboucher") }
                androidx.compose.material3.OutlinedButton(
                    onClick = { onEnrich(WINE_TIER_STANDARD) },
                    modifier = Modifier.weight(1f),
                    // An older NAS sends no tiers: keep the button usable.
                    enabled = connected && !enriching && standardTier?.available != false,
                ) {
                    Text(
                        when {
                            enriching -> "Analyse…"
                            enrichment?.enrichmentSummary.isNullOrBlank() -> "Analyser"
                            else -> "Réanalyser"
                        },
                    )
                }
            }

            // Cost of the main button + the menu with the other tiers.
            if (standardTier != null || otherTiers.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        standardTier?.let { tierCaption(it) }.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    if (otherTiers.isNotEmpty()) {
                        Box {
                            TextButton(
                                onClick = { tierMenuOpen = true },
                                enabled = connected && !enriching,
                            ) { Text("Plus précis…") }
                            DropdownMenu(
                                expanded = tierMenuOpen,
                                onDismissRequest = { tierMenuOpen = false },
                            ) {
                                otherTiers.forEach { t ->
                                    val tierId = t.tier.orEmpty()
                                    DropdownMenuItem(
                                        text = { TierMenuText(t) },
                                        onClick = {
                                            tierMenuOpen = false
                                            if (tierId.isNotEmpty()) onEnrich(tierId)
                                        },
                                        enabled = !enriching && t.available != false,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!connected && !enriching) {
                NasRequiredHint("Hors ligne : l'analyse du vin a besoin du NAS.")
            }

            // Outcome of the last analysis: model and credits really spent.
            if (!enriching && !enrichResult.isNullOrBlank()) {
                Text(
                    enrichResult,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
    }
}

/**
 * "Standard · Perplexity Sonar · ≈ 1 800 crédits"; the tier's note instead
 * when it cannot run (e.g. missing 1min.ai key on the NAS).
 */
private fun tierCaption(tier: WineEnrichTierDto): String {
    if (tier.available == false) {
        return tier.note?.takeIf { it.isNotBlank() } ?: "${tier.label ?: "Analyse"} : indisponible"
    }
    val label = tier.label?.takeIf { it.isNotBlank() } ?: tier.tier.orEmpty()
    val credits = tier.estimatedCredits
    return if (credits != null && credits > 0) {
        "$label · ≈ ${formatThousands(credits)} crédits"
    } else {
        label
    }
}

/**
 * One entry of the "Plus précis…" menu: label, then the estimated credits
 * (or the tier's note). The local tier is greyed and flagged "(déconseillé)".
 */
@Composable
private fun TierMenuText(tier: WineEnrichTierDto) {
    val discouraged = tier.tier == WINE_TIER_LOCAL
    val available = tier.available != false
    val baseLabel = tier.label?.takeIf { it.isNotBlank() } ?: tier.tier.orEmpty()
    val label = if (discouraged && !baseLabel.contains("déconseillé")) {
        "$baseLabel (déconseillé)"
    } else {
        baseLabel
    }
    val credits = tier.estimatedCredits
    val subtitle = when {
        !available || discouraged -> tier.note?.takeIf { it.isNotBlank() }
            ?: if (available) null else "Indisponible pour le moment"
        credits != null && credits > 0 -> "≈ ${formatThousands(credits)} crédits"
        else -> null
    }
    // Explicit grey only for the discouraged tier: the other entries keep the
    // menu's own colours (which already dim a disabled entry).
    val grey = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    Column(Modifier.padding(vertical = 4.dp)) {
        if (discouraged) {
            Text(label, color = grey)
        } else {
            Text(label)
        }
        subtitle?.let {
            if (discouraged) {
                Text(it, style = MaterialTheme.typography.bodySmall, color = grey)
            } else {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/**
 * The three drinking dates, labelled in the order the user thinks about
 * them: "à partir de quand", "fenêtre idéale", "ne plus boire après".
 */
@Composable
private fun DrinkingWindowRows(apogeeMin: Int?, apogeeMax: Int?, keepMax: Int?) {
    apogeeMin?.let { DetailRow("À boire à partir de", it.toString()) }
    val apogeeRange = when {
        apogeeMin != null && apogeeMax != null && apogeeMin != apogeeMax ->
            "$apogeeMin – $apogeeMax"
        apogeeMax != null && apogeeMin == null -> "jusqu'à $apogeeMax"
        apogeeMin != null && apogeeMin == apogeeMax -> apogeeMin.toString()
        else -> null
    }
    apogeeRange?.let { DetailRow("Fenêtre d'apogée", it) }
    keepMax?.let { DetailRow("À boire avant", it.toString()) }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row {
        Text("$label : ", fontWeight = FontWeight.SemiBold)
        Text(value)
    }
}
