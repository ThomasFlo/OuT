package com.homestock.ui.screens.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.WineBar
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.homestock.data.local.ObjetEntity
import com.homestock.data.remote.WINE_TIER_LOCAL
import com.homestock.data.remote.WINE_TIER_STANDARD
import com.homestock.data.remote.dto.VinDto
import com.homestock.data.remote.dto.WineEnrichTierDto
import com.homestock.domain.model.Categories
import com.homestock.ui.components.ConfirmDialog
import com.homestock.ui.components.EmplacementPickerSheet
import com.homestock.ui.components.EnlargeableImage
import com.homestock.ui.components.ExpirationBadge
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.SiteBadge
import com.homestock.ui.components.StaticChip
import com.homestock.ui.components.ZoneIcons
import com.homestock.ui.components.expirationStatus
import com.homestock.ui.components.parseColor
import com.homestock.ui.components.rememberConfirmHaptic
import com.homestock.ui.theme.extendedColors
import com.homestock.util.formatThousands
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Object fiche (B4), answering "where is it?" first:
 *  1. the location hero — emplacement photo (enlargeable), « Zone ›
 *     EMPLACEMENT », site badge when not at home;
 *  2. the name, once, with catégorie and « ajouté par … »;
 *  3. [Déplacer] [Modifier] [Lire];
 *  4. objets: quantity [−] N [+] — wines: bottles + « Déboucher », drinking
 *     window / urgency, « Conseils du sommelier »;
 *  5. notes, photo, péremption, « Aussi dans ce rangement (N) ».
 * « Supprimer » is in the ⋮ menu (with « Annuler »).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObjetDetailScreen(
    onBack: () -> Unit,
    onEdit: (Long) -> Unit,
    onZone: (Long) -> Unit = {},
    onCategory: (String) -> Unit = {},
    onObjet: (Long) -> Unit = {},
    connected: Boolean = true,
    viewModel: ObjetDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val siblings by viewModel.siblings.collectAsStateWithLifecycle()
    val objet = state.objet
    val confirmHaptic = rememberConfirmHaptic()
    var menuOpen by remember { mutableStateOf(false) }
    var showOpenBottleConfirm by remember { mutableStateOf(false) }
    var showMovePicker by remember { mutableStateOf(false) }

    // Feedback (« « Tournevis » supprimé · Annuler », « Déplacé vers… ») goes
    // to the app-level snackbar (UiMessages), which outlives this screen.
    Scaffold(
        topBar = {
            TopAppBar(
                // The name is the fiche's title, shown once, under the hero.
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
                actions = {
                    if (objet != null && !state.deleted) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Plus d'options")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Supprimer", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Filled.Delete,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    onClick = {
                                        menuOpen = false
                                        confirmHaptic()
                                        // Hidden at once, « Annuler » in the snackbar.
                                        viewModel.delete()
                                        onBack()
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        when {
            state.deleted -> GoneMessage(onBack = onBack, modifier = Modifier.padding(padding))
            objet == null -> LoadingSkeleton(Modifier.padding(padding))
            else -> DetailContent(
                objet = objet,
                state = state,
                siblings = siblings,
                connected = connected,
                photoUrl = viewModel::photoUrl,
                modifier = Modifier.padding(padding),
                onZone = onZone,
                onCategory = onCategory,
                onObjet = onObjet,
                onMove = { showMovePicker = true },
                onEdit = { onEdit(objet.localId) },
                onSpeak = viewModel::speakLocation,
                onQuantity = viewModel::changeQuantity,
                onOpenBottle = { showOpenBottleConfirm = true },
                onEnrich = { tier -> viewModel.enrichWine(tier) },
            )
        }
    }

    if (showMovePicker && objet != null) {
        EmplacementPickerSheet(
            onDismiss = { showMovePicker = false },
            onPick = viewModel::moveTo,
            selectedEmplacementId = objet.emplacementId,
            title = "Déplacer vers…",
        )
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

@Composable
private fun DetailContent(
    objet: ObjetEntity,
    state: ObjetDetailState,
    siblings: List<ObjetEntity>,
    connected: Boolean,
    photoUrl: (String?) -> String?,
    modifier: Modifier,
    onZone: (Long) -> Unit,
    onCategory: (String) -> Unit,
    onObjet: (Long) -> Unit,
    onMove: () -> Unit,
    onEdit: () -> Unit,
    onSpeak: () -> Unit,
    onQuantity: (Int) -> Unit,
    onOpenBottle: () -> Unit,
    onEnrich: (tier: String) -> Unit,
) {
    val isWine = objet.categorie == Categories.WINE
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LocationHero(
            zoneNom = state.zoneNom,
            zoneIcone = state.zoneIcone,
            zoneCouleur = state.zoneCouleur,
            zoneSite = state.zoneSite,
            emplacementNom = state.emplacementNom,
            emplacementDescription = state.emplacementDescription,
            emplacementPhotoUrl = photoUrl(state.emplacementPhotoUrl),
            onClick = { state.zoneId?.let(onZone) },
        )

        TitleBlock(objet = objet, isWine = isWine, onCategory = { onCategory(objet.categorie) })

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionTile(Icons.Filled.SwapHoriz, "Déplacer", onMove, Modifier.weight(1f))
            ActionTile(Icons.Filled.Edit, "Modifier", onEdit, Modifier.weight(1f))
            ActionTile(Icons.AutoMirrored.Filled.VolumeUp, "Lire", onSpeak, Modifier.weight(1f))
        }

        if (isWine) {
            BottlesCard(
                count = objet.vinNombreBouteilles ?: 0,
                opening = state.openingBottle,
                connected = connected,
                onOpen = onOpenBottle,
            )
            // While a new analysis streams, its window replaces the stored one.
            val streamed = if (state.enriching) state.streamingWindow else null
            val stored = state.vinEnrichment
            DrinkingWindowCard(
                apogeeMin = streamed?.apogeeMin ?: stored?.apogeeYearMin ?: objet.vinABoirePartir,
                apogeeMax = streamed?.apogeeMax ?: stored?.apogeeYearMax,
                keepMax = streamed?.keepMax ?: stored?.keepingYearMax,
            )
            SommelierCard(
                enrichment = stored,
                enriching = state.enriching,
                streamingSummary = state.streamingSummary,
                enrichStatus = state.enrichStatus,
                enrichTiers = state.enrichTiers,
                enrichResult = state.enrichResult,
                onEnrich = onEnrich,
                connected = connected,
            )
            WineFactsCard(objet)
        } else {
            QuantityCard(
                quantite = state.shownQuantite,
                unite = objet.unite,
                onMinus = { onQuantity(-1) },
                onPlus = { onQuantity(1) },
            )
        }

        objet.notes?.takeIf { it.isNotBlank() }?.let { notes ->
            InfoCard(title = "Notes") { Text(notes, style = MaterialTheme.typography.bodyLarge) }
        }

        photoUrl(objet.photoUrl)?.let { url ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                EnlargeableImage(
                    url = url,
                    contentDescription = "Photo de l'objet, toucher pour agrandir",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                )
            }
        }

        objet.dateExpiration?.let { date -> ExpirationRow(date) }

        if (siblings.isNotEmpty()) {
            SameEmplacementSection(
                siblings = siblings,
                photoUrl = photoUrl,
                onSeeAll = state.zoneId?.let { zoneId -> { onZone(zoneId) } },
                onObjet = onObjet,
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** While the objet is read from the local cache: the fiche's shape, greyed. */
@Composable
private fun LoadingSkeleton(modifier: Modifier = Modifier) {
    val block = MaterialTheme.colorScheme.surfaceVariant
    Column(
        modifier
            .fillMaxSize()
            .padding(16.dp)
            .semantics { contentDescription = "Chargement de la fiche…" },
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(
            Modifier
                .fillMaxWidth()
                .height(200.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(block),
        )
        Box(
            Modifier
                .fillMaxWidth(0.6f)
                .height(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(block),
        )
        Box(
            Modifier
                .fillMaxWidth(0.4f)
                .height(18.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(block),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(3) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(64.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(block),
                )
            }
        }
    }
}

/** The objet is gone (deleted here, from the other phone, or never existed). */
@Composable
private fun GoneMessage(onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Filled.Inventory2,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "Cet objet n'existe plus",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Il a été supprimé, peut-être depuis l'autre téléphone.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onBack) { Text("Retour") }
    }
}

/**
 * Hero card showcasing where the object lives. Falls back gracefully when
 * pieces of info are missing: emplacement photo → coloured panel with zone
 * icon. The location text — « Zone › » then the emplacement, big — is
 * overlaid at the bottom, with a dark gradient when on top of a photo.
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
    val emp = emplacementNom?.takeIf { it.isNotBlank() }
    Card(
        // With a photo, a tap opens the full-screen viewer (finding *where* the
        // object is, is the whole point of this card); « Aussi dans ce
        // rangement › » leads to the zone. Without a photo there's nothing to
        // enlarge, so the card navigates to the zone.
        modifier = Modifier
            .fillMaxWidth()
            .then(if (hasPhoto) Modifier else Modifier.clickable(onClickLabel = "Voir la zone", onClick = onClick)),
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
                    contentDescription = "Photo de l'emplacement, toucher pour agrandir",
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
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 112.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Rangé dans " +
                            listOfNotNull(zoneNom, emp).joinToString(", ").ifEmpty { "un emplacement inconnu" }
                    },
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
                        (zoneNom ?: "Sans zone") + if (emp != null) " ›" else "",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                    )
                }
                if (emp != null) {
                    Spacer(Modifier.size(4.dp))
                    Text(
                        emp,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 24.sp,
                        lineHeight = 28.sp,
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

/** The name (once), then catégorie and « Ajouté par … le … ». */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TitleBlock(objet: ObjetEntity, isWine: Boolean, onCategory: () -> Unit) {
    val dateFmt = remember { SimpleDateFormat("d MMMM yyyy", Locale.FRANCE) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            objet.nom,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        if (isWine) {
            val identity = listOfNotNull(
                objet.vinAppellation?.takeIf { it.isNotBlank() && it != objet.nom },
                objet.vinDomaine?.takeIf { it.isNotBlank() },
                objet.vinMillesime?.toString(),
                objet.vinType?.takeIf { it.isNotBlank() },
            )
            if (identity.isNotEmpty()) {
                Text(
                    identity.joinToString(" · "),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AssistChip(
                onClick = onCategory,
                label = {
                    Text(
                        objet.categorie + (objet.sousCategorie?.takeIf { it.isNotBlank() }?.let { " › $it" } ?: ""),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        Icons.Filled.Category,
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize),
                    )
                },
            )
            objet.etat?.takeIf { it.isNotBlank() }?.let { etat -> StaticChip(etat) }
        }
        val author = objet.ajoutePar?.takeIf { it.isNotBlank() }
        Text(
            buildString {
                append(if (author != null) "Ajouté par $author" else "Ajouté")
                append(" le ")
                append(dateFmt.format(Date(objet.dateAjout)))
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One of [Déplacer] [Modifier] [Lire]: icon over label, a large target. */
@Composable
private fun ActionTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 64.dp),
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null)
            Spacer(Modifier.height(4.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** « Quantité  [−] 3 [+] »: shown at once, saved a moment after the last tap. */
@Composable
private fun QuantityCard(
    quantite: Int,
    unite: String?,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    val unit = unite?.takeIf { it.isNotBlank() }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Quantité",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            FilledTonalIconButton(onClick = onMinus, enabled = quantite > 0) {
                Icon(Icons.Filled.Remove, contentDescription = "Une de moins")
            }
            Text(
                if (unit != null) "$quantite $unit" else quantite.toString(),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .widthIn(min = 56.dp)
                    .padding(horizontal = 8.dp)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = "Quantité : $quantite" + (unit?.let { " $it" } ?: "")
                    },
            )
            FilledTonalIconButton(onClick = onPlus) {
                Icon(Icons.Filled.Add, contentDescription = "Une de plus")
            }
        }
    }
}

/** Wine: the bottles left, with « Déboucher » (« Annuler » in the snackbar). */
@Composable
private fun BottlesCard(
    count: Int,
    opening: Boolean,
    connected: Boolean,
    onOpen: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.WineBar, contentDescription = null, modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(12.dp))
                Column(
                    Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) {},
                ) {
                    Text(
                        count.toString(),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (count > 1) "bouteilles en cave" else "bouteille en cave",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Button(
                    onClick = onOpen,
                    enabled = count > 0 && !opening && connected,
                ) { Text(if (opening) "Débouchage…" else "Déboucher") }
            }
            if (!connected) {
                NasRequiredHint("Hors ligne : déboucher une bouteille a besoin du NAS.")
            }
        }
    }
}

/** Urgency of a bottle, same tiers as the NAS's « à boire en priorité » list. */
private enum class DrinkUrgency { PAST_LIMIT, PAST_PEAK, NEAR_LIMIT, AT_PEAK, TOO_EARLY }

private fun drinkUrgency(apogeeMin: Int?, apogeeMax: Int?, keepMax: Int?, year: Int): DrinkUrgency? = when {
    keepMax != null && year > keepMax -> DrinkUrgency.PAST_LIMIT
    apogeeMax != null && year > apogeeMax -> DrinkUrgency.PAST_PEAK
    keepMax != null && keepMax <= year + 2 -> DrinkUrgency.NEAR_LIMIT
    apogeeMin != null && apogeeMin <= year && (apogeeMax == null || year <= apogeeMax) -> DrinkUrgency.AT_PEAK
    apogeeMin != null && year < apogeeMin -> DrinkUrgency.TOO_EARLY
    else -> null
}

/**
 * When to drink it: the urgency (label + icon + colour, never colour alone)
 * and the three dates. Hidden while nothing is known.
 */
@Composable
private fun DrinkingWindowCard(apogeeMin: Int?, apogeeMax: Int?, keepMax: Int?) {
    if (apogeeMin == null && apogeeMax == null && keepMax == null) return
    val year = remember { Calendar.getInstance().get(Calendar.YEAR) }
    val urgency = drinkUrgency(apogeeMin, apogeeMax, keepMax, year)
    val scheme = MaterialTheme.colorScheme
    val extended = MaterialTheme.extendedColors
    val (container, onContainer) = when (urgency) {
        DrinkUrgency.PAST_LIMIT -> scheme.errorContainer to scheme.onErrorContainer
        DrinkUrgency.PAST_PEAK -> extended.warningContainer to extended.onWarningContainer
        DrinkUrgency.NEAR_LIMIT -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        DrinkUrgency.AT_PEAK -> extended.successContainer to extended.onSuccessContainer
        DrinkUrgency.TOO_EARLY, null -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    val icon = when (urgency) {
        DrinkUrgency.PAST_LIMIT -> Icons.Filled.Block
        DrinkUrgency.PAST_PEAK -> Icons.AutoMirrored.Filled.TrendingDown
        DrinkUrgency.NEAR_LIMIT -> Icons.Filled.HourglassBottom
        DrinkUrgency.AT_PEAK -> Icons.Filled.Star
        DrinkUrgency.TOO_EARLY, null -> Icons.Filled.Schedule
    }
    val label = when (urgency) {
        DrinkUrgency.PAST_LIMIT -> "Date limite passée"
        DrinkUrgency.PAST_PEAK -> "Après l'apogée"
        DrinkUrgency.NEAR_LIMIT -> "À boire bientôt"
        DrinkUrgency.AT_PEAK -> "À son apogée"
        DrinkUrgency.TOO_EARLY -> "À garder encore"
        null -> "Quand le boire"
    }
    val reason = when (urgency) {
        DrinkUrgency.PAST_LIMIT -> "À ne plus garder : la date limite ($keepMax) est passée."
        DrinkUrgency.PAST_PEAK ->
            "Hors de sa fenêtre idéale depuis $apogeeMax" + (keepMax?.let { ", à boire avant $it" } ?: "") + "."
        DrinkUrgency.NEAR_LIMIT -> "Sa fenêtre se ferme bientôt (avant $keepMax)."
        DrinkUrgency.AT_PEAK -> "Dans sa fenêtre idéale" + (apogeeMax?.let { " jusqu'en $it" } ?: "") + "."
        DrinkUrgency.TOO_EARLY -> "Trop jeune : à boire à partir de $apogeeMin."
        null -> null
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container, contentColor = onContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) { heading() },
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            reason?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            DrinkingWindowRows(apogeeMin = apogeeMin, apogeeMax = apogeeMax, keepMax = keepMax)
        }
    }
}

/**
 * « Conseils du sommelier »: the analysis (the standard tier on the main
 * button, its cost in plain words under it; « Analyse approfondie… » for
 * the Pro / Extra / Local tiers, model names only in their subtitles), its
 * live status and text, then the summary and the pairings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SommelierCard(
    enrichment: VinDto?,
    enriching: Boolean,
    streamingSummary: String?,
    enrichStatus: String?,
    enrichTiers: List<WineEnrichTierDto>,
    enrichResult: String?,
    onEnrich: (tier: String) -> Unit,
    /** The analysis runs on the NAS: greyed out (with the reason) while offline. */
    connected: Boolean = true,
) {
    // The main button runs the standard tier; the other tiers (pro, extra,
    // then the discouraged local one) live in the « Analyse approfondie… » menu.
    val standardTier = enrichTiers.firstOrNull { it.tier == WINE_TIER_STANDARD }
    val otherTiers = enrichTiers
        .filter { it.tier != WINE_TIER_STANDARD }
        .sortedBy { if (it.tier == WINE_TIER_LOCAL) 1 else 0 }
    var tierMenuOpen by remember { mutableStateOf(false) }
    val summary = enrichment?.enrichmentSummary?.takeIf { it.isNotBlank() }
    val streamingText = streamingSummary?.takeIf { enriching && it.isNotBlank() }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "Conseils du sommelier",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )

            // Progress line (queued / searching) until the text arrives.
            if (enriching && !enrichStatus.isNullOrBlank()) {
                Text(
                    enrichStatus,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            when {
                // While analysing, the sommelier text as it arrives; the
                // cursor "▍" is a visible "still working" cue.
                streamingText != null -> Text(
                    "$streamingText▍",
                    style = MaterialTheme.typography.bodyMedium,
                )
                summary != null -> Text(summary, style = MaterialTheme.typography.bodyMedium)
                !enriching -> Text(
                    "Demandez au sommelier quand le boire et avec quels plats.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Pairings are information, not actions: plain labels (no
            // click target that does nothing).
            enrichment?.pairingsIdeal?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.size(4.dp))
                Text("Accords idéaux", fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    it.split(",").map { p -> p.trim() }.filter { p -> p.isNotEmpty() }
                        .forEach { dish -> StaticChip(dish) }
                }
            }
            enrichment?.pairingsPossible?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.size(2.dp))
                Text("Aussi possible", fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    it.split(",").map { p -> p.trim() }.filter { p -> p.isNotEmpty() }
                        .forEach { dish -> StaticChip(dish) }
                }
            }

            Spacer(Modifier.size(4.dp))
            OutlinedButton(
                onClick = { onEnrich(WINE_TIER_STANDARD) },
                modifier = Modifier.fillMaxWidth(),
                // An older NAS sends no tiers: keep the button usable.
                enabled = connected && !enriching && standardTier?.available != false,
            ) {
                Text(
                    when {
                        enriching -> "Analyse…"
                        summary == null -> "Demander au sommelier"
                        else -> "Nouvel avis du sommelier"
                    },
                )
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (otherTiers.isNotEmpty()) {
                        Box {
                            TextButton(
                                onClick = { tierMenuOpen = true },
                                enabled = connected && !enriching,
                            ) { Text("Analyse approfondie…") }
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
                NasRequiredHint("Hors ligne : les conseils du sommelier ont besoin du NAS.")
            }

            // Outcome of the last analysis: model and credits really spent.
            if (!enriching && !enrichResult.isNullOrBlank()) {
                Text(
                    enrichResult,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/** The bottle's own facts (appellation, domaine, millésime, type, rangée…). */
@Composable
private fun WineFactsCard(objet: ObjetEntity) {
    val rows = listOfNotNull(
        objet.vinAppellation?.takeIf { it.isNotBlank() }?.let { "Appellation" to it },
        objet.vinDomaine?.takeIf { it.isNotBlank() }?.let { "Domaine" to it },
        objet.vinMillesime?.let { "Millésime" to it.toString() },
        objet.vinType?.takeIf { it.isNotBlank() }?.let { "Type" to it },
        objet.vinEmplacementRangee?.takeIf { it.isNotBlank() }?.let { "Rangée" to it },
        objet.vinNotesDegustation?.takeIf { it.isNotBlank() }?.let { "Dégustation" to it },
    )
    if (rows.isEmpty()) return
    InfoCard(title = "Le vin") {
        rows.forEach { (label, value) -> DetailRow(label, value) }
    }
}

@Composable
private fun InfoCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}

/** « Périme le 12/03/2027 » with the « Bientôt périmé » / « Périmé » badge. */
@Composable
private fun ExpirationRow(dateMillis: Long) {
    val dateFmt = remember { SimpleDateFormat("dd/MM/yyyy", Locale.FRANCE) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Icon(
            Icons.Filled.Event,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "Périme le ${dateFmt.format(Date(dateMillis))}",
            style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.width(8.dp))
        ExpirationBadge(expirationStatus(dateMillis))
    }
}

/**
 * « Aussi dans ce rangement (N) › »: the other objets of the emplacement in
 * a horizontal strip (each opens its fiche); the header leads to the zone.
 */
@Composable
private fun SameEmplacementSection(
    siblings: List<ObjetEntity>,
    photoUrl: (String?) -> String?,
    onSeeAll: (() -> Unit)?,
    onObjet: (Long) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(
                    if (onSeeAll != null) {
                        Modifier.clickable(onClickLabel = "Voir la zone", onClick = onSeeAll)
                    } else {
                        Modifier
                    },
                )
                .semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Aussi dans ce rangement (${siblings.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (onSeeAll != null) Icon(Icons.Filled.ChevronRight, contentDescription = null)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(siblings, key = { it.localId }) { other ->
                SiblingCard(
                    objet = other,
                    photoUrl = photoUrl(other.photoUrl),
                    onClick = { onObjet(other.localId) },
                )
            }
        }
    }
}

@Composable
private fun SiblingCard(objet: ObjetEntity, photoUrl: String?, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.width(128.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                if (photoUrl.isNullOrBlank()) {
                    Icon(
                        Icons.Filled.Category,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                } else {
                    // Not enlargeable: the card opens the objet's fiche.
                    AsyncImage(
                        model = photoUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
            Text(
                objet.nom,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

/** Server tier ids of the « Analyse approfondie… » menu (besides local). */
private const val WINE_TIER_PRO = "pro"
private const val WINE_TIER_EXTRA = "extra"

/**
 * Under the main button: what one analysis costs, in plain words
 * (« ≈ 1 800 crédits »), never the model; the tier's note instead when it
 * cannot run (e.g. missing 1min.ai key on the NAS).
 */
private fun tierCaption(tier: WineEnrichTierDto): String {
    if (tier.available == false) {
        return tier.note?.takeIf { it.isNotBlank() } ?: "Indisponible pour le moment"
    }
    val credits = tier.estimatedCredits
    return if (credits != null && credits > 0) "≈ ${formatThousands(credits)} crédits" else ""
}

/** A tier as the user sees it: what it does, not which model runs it. */
private fun tierTitle(tier: WineEnrichTierDto): String = when (tier.tier) {
    WINE_TIER_STANDARD -> "Conseils du sommelier"
    WINE_TIER_PRO -> "Pro : plus précise"
    WINE_TIER_EXTRA -> "Extra : la plus poussée"
    WINE_TIER_LOCAL -> "Locale, sur le NAS (déconseillée)"
    else -> tier.label?.substringBefore(" · ")?.trim()?.takeIf { it.isNotEmpty() }
        ?: tier.tier.orEmpty()
}

/**
 * The model behind a tier, for the curious ("Perplexity Sonar Pro + web"):
 * the part of the NAS's label after "Standard · ", else the model id.
 */
private fun tierModel(tier: WineEnrichTierDto): String? {
    val fromLabel = tier.label?.substringAfter(" · ", missingDelimiterValue = "")?.trim()
    return when {
        // "Local · gratuit (déconseillé)": no model in that label.
        tier.tier == WINE_TIER_LOCAL -> tier.model?.trim()?.takeIf { it.isNotEmpty() }
        !fromLabel.isNullOrEmpty() -> fromLabel
        else -> tier.model?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/**
 * One entry of the « Analyse approfondie… » menu: what it is, then its cost
 * in plain words with the model name (small, for the curious), or why it
 * cannot run. The local tier is greyed and flagged « déconseillée ».
 */
@Composable
private fun TierMenuText(tier: WineEnrichTierDto) {
    val discouraged = tier.tier == WINE_TIER_LOCAL
    val available = tier.available != false
    val credits = tier.estimatedCredits
    val cost = when {
        discouraged -> "Gratuit, mais lent et peu fiable"
        credits != null && credits > 0 -> "≈ ${formatThousands(credits)} crédits"
        else -> null
    }
    val status = when {
        !available && discouraged -> "Indisponible pour le moment"
        !available -> tier.note?.takeIf { it.isNotBlank() } ?: "Indisponible pour le moment"
        else -> cost
    }
    val subtitle = listOfNotNull(status, tierModel(tier)).joinToString(" · ").ifEmpty { null }
    // Explicit grey only for the discouraged tier: the other entries keep the
    // menu's own colours (which already dim a disabled entry).
    val grey = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    Column(Modifier.padding(vertical = 4.dp)) {
        if (discouraged) {
            Text(tierTitle(tier), color = grey)
        } else {
            Text(tierTitle(tier))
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
