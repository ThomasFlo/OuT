package com.homestock.ui.screens.wine

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WineBar
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.data.local.ObjetEntity
import com.homestock.domain.model.Sites
import com.homestock.ui.components.ConfirmDialog
import com.homestock.ui.components.LocalSyncStatus
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.SiteBadge
import com.homestock.ui.components.SyncBanner
import com.homestock.ui.components.rememberConfirmHaptic
import com.homestock.ui.feedback.LocalUiMessages
import com.homestock.ui.theme.extendedColors

/** How the photo import starts: camera or gallery (route argument). */
enum class WineImportSource(val arg: String) {
    CAMERA("camera"),
    GALLERY("gallery"),
}

/**
 * « Vins » tab: the wine cellar.
 *
 *  - « À boire » (the NAS's priority list) / « Toute la cave »;
 *  - filters by colour family and by house (« Toutes · Chez nous · … »);
 *  - « Toute la cave » opens on its numbers (bottles, by colour);
 *  - every card: name, appellation, vintage, bottles, urgency, site, and
 *    « Déboucher » (confirmation, then « Annuler » in the snackbar);
 *  - one « Ajouter » button: « Une bouteille » or « Depuis une photo ».
 *
 * @param onBack shows a back arrow when non-null (null as a tab root).
 * @param onImportPhoto opens the photo import (review screen) with the
 *   chosen source.
 * @param importMessage one-shot result of the photo import ("4 bouteilles
 *   ajoutées"), shown as a snackbar; [onImportMessageShown] clears it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WineScreen(
    onBack: (() -> Unit)? = null,
    onObjet: (Long) -> Unit = {},
    onAddBottle: () -> Unit = {},
    onImportPhoto: (WineImportSource) -> Unit = {},
    importMessage: String? = null,
    onImportMessageShown: () -> Unit = {},
    connected: Boolean = true,
    viewModel: WineViewModel = hiltViewModel(),
) {
    val winesOrNull by viewModel.wines.collectAsStateWithLifecycle()
    val view by viewModel.view.collectAsStateWithLifecycle()
    val colorFilter by viewModel.colorFilter.collectAsStateWithLifecycle()
    val siteFilter by viewModel.siteFilter.collectAsStateWithLifecycle()
    val siteByEmplacement by viewModel.siteByEmplacement.collectAsStateWithLifecycle()
    val priorityOrNull by viewModel.priority.collectAsStateWithLifecycle()
    val priorityFailed by viewModel.priorityFailed.collectAsStateWithLifecycle()
    val opening by viewModel.opening.collectAsStateWithLifecycle()
    val confirmHaptic = rememberConfirmHaptic()
    val uiMessages = LocalUiMessages.current
    var confirmOpen by remember { mutableStateOf<ObjetEntity?>(null) }
    var choosingImportSource by rememberSaveable { mutableStateOf(false) }

    // Back from the photo import: say how many bottles were added, and
    // refresh « À boire » (the new bottles may belong there).
    LaunchedEffect(importMessage) {
        val message = importMessage ?: return@LaunchedEffect
        viewModel.postMessage(message)
        viewModel.refreshPriority()
        onImportMessageShown()
    }

    // Back from a fiche (a bottle may have been opened or edited there):
    // refresh the « À boire » list.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var firstResume = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // The ViewModel already loaded it on creation.
                if (firstResume) firstResume = false else viewModel.refreshPriority()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // The NAS is back: the list « À boire » it computes can be loaded.
    LaunchedEffect(connected) {
        if (connected && viewModel.priorityFailed.value) viewModel.refreshPriority()
    }

    val wines = winesOrNull.orEmpty()
    fun siteOf(wine: ObjetEntity): String? = siteByEmplacement[wine.emplacementId]

    // Houses other than home that hold bottles ("Chez mes parents"…).
    val otherSites = Sites.others(wines.map { siteOf(it) })
    // A filter on a site that no longer holds wine falls back to "Toutes".
    val activeSiteFilter = when (val f = siteFilter) {
        SiteFilter.All -> SiteFilter.All
        SiteFilter.Home -> if (otherSites.isEmpty()) SiteFilter.All else SiteFilter.Home
        is SiteFilter.At ->
            if (otherSites.any { Sites.same(it, f.site) }) f else SiteFilter.All
    }
    fun siteMatches(site: String?): Boolean = when (val f = activeSiteFilter) {
        SiteFilter.All -> true
        SiteFilter.Home -> Sites.isHome(site)
        is SiteFilter.At -> Sites.same(site, f.site)
    }

    // « Toute la cave »: the house filter for the numbers, both for the list.
    val siteWines = wines.filter { siteMatches(siteOf(it)) }
    val shownWines = siteWines.filter { colorFilter == null || WineColor.of(it) == colorFilter }

    // « À boire »: the NAS's order, only bottles this phone knows and still
    // has (a just-opened last bottle leaves at once).
    val byServerId = wines.mapNotNull { w -> w.serverId?.let { it to w } }.toMap()
    val priorityById = priorityOrNull.orEmpty().associateBy { it.objetId }
    val toDrink = priorityOrNull.orEmpty().distinctBy { it.objetId }.mapNotNull { p ->
        byServerId[p.objetId]?.takeIf { (it.vinNombreBouteilles ?: 0) > 0 }?.let { p to it }
    }
    val toDrinkShown = toDrink.filter { (_, wine) ->
        siteMatches(siteOf(wine)) && (colorFilter == null || WineColor.of(wine) == colorFilter)
    }

    val onOpen: (ObjetEntity) -> Unit = { wine ->
        if (connected) {
            confirmOpen = wine
        } else {
            uiMessages.show("Hors ligne : déboucher une bouteille a besoin du NAS.")
        }
    }
    val cellarEmpty = winesOrNull != null && wines.isEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cave à vins", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            // Empty cellar: both choices are on screen already.
            if (!cellarEmpty) {
                AddWineFab(
                    connected = connected,
                    onAddBottle = onAddBottle,
                    onFromPhoto = { choosingImportSource = true },
                )
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            SyncBanner(LocalSyncStatus.current)
            if (cellarEmpty) {
                EmptyCellar(
                    connected = connected,
                    onAddBottle = onAddBottle,
                    onFromPhoto = { choosingImportSource = true },
                )
            } else if (winesOrNull != null) {
                SingleChoiceSegmentedButtonRow(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    WineView.entries.forEachIndexed { index, v ->
                        SegmentedButton(
                            selected = view == v,
                            onClick = { viewModel.setView(v) },
                            shape = SegmentedButtonDefaults.itemShape(index, WineView.entries.size),
                        ) { Text(v.label) }
                    }
                }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    // Keep the last bottle clear of the « Ajouter » button.
                    contentPadding = PaddingValues(bottom = 96.dp),
                ) {
                    if (view == WineView.ALL) {
                        item(key = "stats") {
                            CellarStats(
                                wines = siteWines,
                                site = (activeSiteFilter as? SiteFilter.At)?.site
                                    ?: Sites.HOME_LABEL.takeIf { activeSiteFilter == SiteFilter.Home },
                            )
                        }
                    }
                    item(key = "colors") {
                        ColorChips(selected = colorFilter, onSelect = viewModel::setColorFilter)
                    }
                    if (otherSites.isNotEmpty()) {
                        item(key = "sites") {
                            SiteChips(
                                otherSites = otherSites,
                                selected = activeSiteFilter,
                                onSelect = viewModel::setSiteFilter,
                            )
                        }
                    }

                    when (view) {
                        WineView.TO_DRINK -> {
                            if (priorityFailed && toDrink.isNotEmpty()) {
                                item(key = "stale") {
                                    NasRequiredHint(
                                        "Hors ligne : liste de la dernière connexion au NAS.",
                                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                    )
                                }
                            }
                            when {
                                toDrinkShown.isNotEmpty() -> items(
                                    toDrinkShown,
                                    key = { (p, _) -> "drink-${p.objetId}" },
                                ) { (p, wine) ->
                                    WineCard(
                                        wine = wine,
                                        site = siteOf(wine),
                                        urgency = p.urgency,
                                        reason = p.reason,
                                        opening = wine.serverId in opening,
                                        onClick = { onObjet(wine.localId) },
                                        onOpen = { onOpen(wine) },
                                    )
                                }
                                toDrink.isNotEmpty() -> item(key = "no-match") {
                                    NoMatch(onClear = viewModel::clearFilters)
                                }
                                priorityOrNull == null && priorityFailed -> item(key = "offline") {
                                    ToDrinkOffline(onShowAll = { viewModel.setView(WineView.ALL) })
                                }
                                // First answer of the NAS still on its way.
                                priorityOrNull == null -> item(key = "loading") {
                                    LinearProgressIndicator(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 24.dp),
                                    )
                                }
                                else -> item(key = "nothing-urgent") {
                                    NothingUrgent(onShowAll = { viewModel.setView(WineView.ALL) })
                                }
                            }
                        }
                        WineView.ALL -> {
                            if (shownWines.isEmpty()) {
                                item(key = "no-match") { NoMatch(onClear = viewModel::clearFilters) }
                            }
                            items(shownWines, key = { it.localId }) { wine ->
                                WineCard(
                                    wine = wine,
                                    site = siteOf(wine),
                                    urgency = wine.serverId?.let { priorityById[it]?.urgency },
                                    reason = null,
                                    opening = wine.serverId in opening,
                                    onClick = { onObjet(wine.localId) },
                                    onOpen = { onOpen(wine) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    confirmOpen?.let { wine ->
        OpenBottleDialog(
            wine = wine,
            onConfirm = {
                confirmHaptic()
                confirmOpen = null
                viewModel.openBottle(wine)
            },
            onDismiss = { confirmOpen = null },
        )
    }

    if (choosingImportSource) {
        ImportSourceDialog(
            onSource = { source ->
                choosingImportSource = false
                onImportPhoto(source)
            },
            onDismiss = { choosingImportSource = false },
        )
    }
}

/**
 * The one add button: « Ajouter » opens a small menu, « Une bouteille »
 * (the form) or « Depuis une photo » (several bottles read on a photo of a
 * shelf, on the NAS: greyed out offline, with the reason).
 */
@Composable
private fun AddWineFab(
    connected: Boolean,
    onAddBottle: () -> Unit,
    onFromPhoto: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        ExtendedFloatingActionButton(
            onClick = { open = true },
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            text = { Text("Ajouter") },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Une bouteille") },
                leadingIcon = { Icon(Icons.Filled.WineBar, contentDescription = null) },
                onClick = {
                    open = false
                    onAddBottle()
                },
            )
            DropdownMenuItem(
                text = {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text("Depuis une photo")
                        if (connected) {
                            Text(
                                "Plusieurs bouteilles d'un coup",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        } else {
                            NasRequiredHint("Hors ligne : a besoin du NAS")
                        }
                    }
                },
                leadingIcon = { Icon(Icons.Filled.AddAPhoto, contentDescription = null) },
                enabled = connected,
                onClick = {
                    open = false
                    onFromPhoto()
                },
            )
        }
    }
}

/** "42 bouteilles" and the split by colour, for the house filter in use. */
@Composable
private fun CellarStats(wines: List<ObjetEntity>, site: String?) {
    fun bottles(w: ObjetEntity): Int = (w.vinNombreBouteilles ?: 0).coerceAtLeast(0)
    val total = wines.sumOf(::bottles)
    val byColor = WineColor.entries.mapNotNull { color ->
        val n = wines.filter { WineColor.of(it) == color }.sumOf(::bottles)
        if (n > 0) color.count(n) else null
    }
    val others = wines.filter { WineColor.of(it) == null }.sumOf(::bottles)
    val split = byColor + listOfNotNull(
        if (others > 0) "$others autre${if (others > 1) "s" else ""}" else null,
    )
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                "$total",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                (if (total > 1) "bouteilles" else "bouteille") + (site?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 3.dp),
            )
        }
        if (split.isNotEmpty()) {
            Text(
                split.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** « Tous · Rouge · Blanc · Rosé · Effervescent · Liquoreux » (a second tap clears). */
@Composable
private fun ColorChips(selected: WineColor?, onSelect: (WineColor?) -> Unit) {
    Row(
        Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { onSelect(null) },
            label = { Text("Tous") },
        )
        WineColor.entries.forEach { color ->
            FilterChip(
                selected = selected == color,
                onClick = { onSelect(if (selected == color) null else color) },
                label = { Text(color.label) },
            )
        }
    }
}

/** « Toutes · Chez nous · Chez mes parents… » (only when bottles are kept elsewhere). */
@Composable
private fun SiteChips(
    otherSites: List<String>,
    selected: SiteFilter,
    onSelect: (SiteFilter) -> Unit,
) {
    Row(
        Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = selected == SiteFilter.All,
            onClick = { onSelect(SiteFilter.All) },
            label = { Text("Toutes") },
        )
        FilterChip(
            selected = selected == SiteFilter.Home,
            onClick = { onSelect(SiteFilter.Home) },
            label = { Text(Sites.HOME_LABEL) },
            leadingIcon = {
                Icon(Icons.Filled.Home, contentDescription = null, modifier = Modifier.size(16.dp))
            },
        )
        otherSites.forEach { site ->
            FilterChip(
                selected = selected.let { it is SiteFilter.At && Sites.same(it.site, site) },
                onClick = { onSelect(SiteFilter.At(site)) },
                label = { Text(site) },
                leadingIcon = {
                    Icon(Icons.Filled.Place, contentDescription = null, modifier = Modifier.size(16.dp))
                },
            )
        }
    }
}

/** The card's title: the fiche's name ("Château Margaux", or "Margaux 2015" when built). */
private fun wineTitle(wine: ObjetEntity): String =
    wine.nom.trim().ifBlank { wine.vinAppellation?.trim().orEmpty() }.ifBlank { "Vin" }

/** "Domaine · Appellation · 2015", without repeating what the title already says. */
private fun wineSubtitle(wine: ObjetEntity, title: String): String? {
    val parts = buildList {
        wine.vinDomaine?.trim()?.takeIf { it.isNotEmpty() && !title.contains(it, ignoreCase = true) }
            ?.let(::add)
        wine.vinAppellation?.trim()?.takeIf { it.isNotEmpty() && !title.startsWith(it, ignoreCase = true) }
            ?.let(::add)
        wine.vinMillesime?.toString()?.takeIf { !title.contains(it) }?.let(::add)
    }
    return parts.joinToString(" · ").ifEmpty { null }
}

/**
 * One wine: urgency (label + icon, never colour alone), name, appellation
 * and vintage, the NAS's reason (« À boire »), the site when not at home,
 * the bottles left and « Déboucher ».
 */
@Composable
private fun WineCard(
    wine: ObjetEntity,
    site: String?,
    urgency: String?,
    reason: String?,
    opening: Boolean,
    onClick: () -> Unit,
    onOpen: () -> Unit,
) {
    val count = wine.vinNombreBouteilles ?: 0
    val style = urgency?.let { urgencyStyle(it) }
    val title = wineTitle(wine)
    val color = WineColor.of(wine)
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            style?.let { UrgencyPill(it, Modifier.padding(bottom = 4.dp)) }
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(end = 8.dp),
            )
            wineSubtitle(wine, title)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
            reason?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 2.dp, end = 8.dp),
                )
            }
            // Bottles kept at another house: not at hand tonight.
            SiteBadge(site, Modifier.padding(top = 4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.WineBar,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "$count bouteille${if (count > 1) "s" else ""}" + (color?.let { " · ${it.label}" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onOpen,
                    enabled = count > 0 && !opening,
                ) {
                    Text(if (opening) "Débouchage…" else "Déboucher")
                }
            }
        }
    }
}

@Composable
private fun UrgencyPill(style: UrgencyStyle, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = style.container,
        contentColor = style.onContainer,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(style.icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                style.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Centered message with an optional action, for the list's empty states. */
@Composable
private fun ListMessage(
    text: String,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
    hint: String? = null,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        hint?.let { NasRequiredHint(it) }
        if (actionLabel != null) {
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
private fun NothingUrgent(onShowAll: () -> Unit) {
    ListMessage(
        text = "Rien d'urgent : vos vins se gardent encore 🍷",
        actionLabel = "Voir toute la cave",
        onAction = onShowAll,
    )
}

@Composable
private fun ToDrinkOffline(onShowAll: () -> Unit) {
    ListMessage(
        text = "La liste « À boire » n'est pas disponible",
        hint = "Hors ligne : elle est calculée par le NAS.",
        actionLabel = "Voir toute la cave",
        onAction = onShowAll,
    )
}

@Composable
private fun NoMatch(onClear: () -> Unit) {
    ListMessage(
        text = "Aucun vin ne correspond à ces filtres",
        actionLabel = "Effacer les filtres",
        onAction = onClear,
    )
}

/** « Votre cave est vide » with both ways to add (the photo one needs the NAS). */
@Composable
private fun EmptyCellar(
    connected: Boolean,
    onAddBottle: () -> Unit,
    onFromPhoto: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Filled.WineBar,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp),
        )
        Text(
            "Votre cave est vide",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            "Ajoutez une bouteille, ou photographiez une étagère : " +
                "les étiquettes sont lues automatiquement.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onAddBottle, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Ajouter une bouteille")
        }
        OutlinedButton(
            onClick = onFromPhoto,
            enabled = connected,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.AddAPhoto, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Depuis une photo")
        }
        if (!connected) {
            NasRequiredHint("Hors ligne : l'import par photo a besoin du NAS.")
        }
    }
}

/** Camera or gallery for the photo import. */
@Composable
private fun ImportSourceDialog(
    onSource: (WineImportSource) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.AddAPhoto, contentDescription = null) },
        title = { Text("Importer depuis une photo") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Photographiez une étagère, étiquettes bien visibles : " +
                        "les bouteilles sont reconnues automatiquement, vous vérifiez avant d'ajouter.",
                )
                Button(
                    onClick = { onSource(WineImportSource.CAMERA) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.PhotoCamera, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Prendre une photo")
                }
                OutlinedButton(
                    onClick = { onSource(WineImportSource.GALLERY) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Image, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Choisir dans la galerie")
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

@Composable
private fun OpenBottleDialog(
    wine: ObjetEntity,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val left = ((wine.vinNombreBouteilles ?: 0) - 1).coerceAtLeast(0)
    ConfirmDialog(
        title = "Déboucher une bouteille ?",
        message = "« ${wineTitle(wine)} » : il en restera $left.",
        confirmLabel = "Déboucher",
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/**
 * How a /vins/priority urgency looks: card colours (theme container /
 * on-container pairs) plus an icon and a label, so the meaning never relies
 * on colour alone. At its peak is good news: green.
 */
private data class UrgencyStyle(
    val label: String,
    val icon: ImageVector,
    val container: Color,
    val onContainer: Color,
)

@Composable
private fun urgencyStyle(urgency: String): UrgencyStyle? = when (urgency) {
    "past_limit" -> UrgencyStyle(
        "Date limite passée",
        Icons.Filled.Block,
        MaterialTheme.colorScheme.errorContainer,
        MaterialTheme.colorScheme.onErrorContainer,
    )
    "past_peak" -> UrgencyStyle(
        "Après l'apogée",
        Icons.AutoMirrored.Filled.TrendingDown,
        MaterialTheme.extendedColors.warningContainer,
        MaterialTheme.extendedColors.onWarningContainer,
    )
    "near_limit" -> UrgencyStyle(
        "À boire bientôt",
        Icons.Filled.HourglassBottom,
        MaterialTheme.colorScheme.tertiaryContainer,
        MaterialTheme.colorScheme.onTertiaryContainer,
    )
    "at_peak" -> UrgencyStyle(
        "À son apogée",
        Icons.Filled.Star,
        MaterialTheme.extendedColors.successContainer,
        MaterialTheme.extendedColors.onSuccessContainer,
    )
    else -> null
}
