package com.homestock.ui.screens.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.data.local.ZoneEntity
import com.homestock.domain.model.SearchResult
import com.homestock.ui.components.AppTopBar
import com.homestock.ui.components.EmptyState
import com.homestock.ui.components.LocalSyncStatus
import com.homestock.ui.components.MicButton
import com.homestock.ui.components.ObjetResultCard
import com.homestock.ui.components.RefreshableBox
import com.homestock.ui.components.SectionHeader
import com.homestock.ui.components.SyncBanner
import com.homestock.ui.components.ZoneIcons
import com.homestock.ui.components.parseColor
import com.homestock.ui.components.rememberConfirmHaptic
import com.homestock.ui.feedback.LocalUiMessages
import com.homestock.ui.theme.extendedColors

/** Bottom space so the « Où est… ? » FAB never hides the last card. */
private val FabClearance = PaddingValues(bottom = 104.dp)

/** Zones shown as chips on Accueil (the most used); the rest is one tap away in Maison. */
private const val MAX_ZONE_CHIPS = 6

/**
 * Accueil: search field, « Où est… ? » voice panel, recently opened /
 * added objets, expiring products and the most used zones.
 *
 * @param onAddNamed opens the add flow with the name pre-filled (offered
 *   when a search finds nothing: « Ajouter « perceuse » »).
 * @param onAllZones the « +N » zone chip: the Maison tab.
 * @param startVoice set when launched from the « Où est… ? » launcher
 *   shortcut: the voice panel opens, already listening;
 *   [onVoiceStartConsumed] clears the request.
 */
@Composable
fun SearchScreen(
    onObjet: (Long) -> Unit,
    onZone: (Long) -> Unit,
    onAdd: () -> Unit,
    onAddNamed: (String) -> Unit,
    onAddVoice: (String?, Long?, String?, Int?) -> Unit,
    onAllZones: () -> Unit = {},
    startVoice: Boolean = false,
    onVoiceStartConsumed: () -> Unit = {},
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()
    val searching by viewModel.searching.collectAsStateWithLifecycle()
    val zones by viewModel.zones.collectAsStateWithLifecycle()
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    val recentlyViewed by viewModel.recentlyViewed.collectAsStateWithLifecycle()
    val expiring by viewModel.expiringSoon.collectAsStateWithLifecycle()
    val voiceLang by viewModel.voiceLanguage.collectAsStateWithLifecycle()
    val debugMode by viewModel.debugMode.collectAsStateWithLifecycle()
    val confirmHaptic = rememberConfirmHaptic()
    val uiMessages = LocalUiMessages.current
    val syncRefresh = LocalSyncStatus.current.refresh
    // Not saveable: after a rotation the panel is simply closed.
    var voicePanelOpen by remember { mutableStateOf(false) }

    // Voice "où est X" emits a one-shot localId to navigate into the fiche
    // after speaking the location aloud.
    LaunchedEffect(Unit) {
        viewModel.navigateToObjet.collect { localId -> onObjet(localId) }
    }

    // Launcher shortcut « Où est… ? »: the same panel, already listening.
    LaunchedEffect(startVoice) {
        if (startVoice) {
            voicePanelOpen = true
            onVoiceStartConsumed()
        }
    }

    fun runVoiceIntent(intent: VoiceIntent) {
        when (intent) {
            is VoiceIntent.Search -> viewModel.search(intent.query)
            is VoiceIntent.WhereIs -> viewModel.whereIs(intent.query)
            is VoiceIntent.Add -> onAddVoice(
                intent.command.nom,
                intent.command.zoneId,
                intent.command.emplacement,
                intent.command.quantite,
            )
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            AppTopBar(
                title = stringResource(com.homestock.R.string.app_name),
                actions = {
                    FilledTonalButton(onClick = onAdd, modifier = Modifier.padding(end = 8.dp)) {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text("Ajouter")
                    }
                },
            )
            SyncBanner(LocalSyncStatus.current)

            // Search field with clear + mic (the mic here keeps the
            // "search / où est / range X dans Y" behaviour).
            OutlinedTextField(
                value = query,
                onValueChange = viewModel::onQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                placeholder = { Text("Rechercher un objet…") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { viewModel.onQueryChange("") }) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "Effacer la recherche",
                                )
                            }
                        }
                        MicButton(
                            language = voiceLang,
                            onResult = { text ->
                                confirmHaptic()
                                runVoiceIntent(viewModel.classifyVoice(text))
                            },
                            onError = { message -> uiMessages.show(message) },
                            onPermissionDenied = {
                                uiMessages.showWithSettingsAction(
                                    "Autorisez le micro pour la recherche vocale.",
                                )
                            },
                        )
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { viewModel.search() }),
            )

            Spacer(Modifier.height(8.dp))

            // Pull down: sync with the NAS, then search again (fresh results).
            RefreshableBox(
                Modifier.fillMaxSize(),
                onRefresh = {
                    syncRefresh()
                    if (viewModel.query.value.isNotBlank()) viewModel.search()
                },
            ) {
                if (query.isNotBlank()) {
                    SearchResults(
                        query = query,
                        searching = searching,
                        results = results,
                        viewModel = viewModel,
                        onObjet = onObjet,
                        onAddNamed = onAddNamed,
                        debugMode = debugMode,
                    )
                } else {
                    Dashboard(
                        zones = zones,
                        recentlyViewed = recentlyViewed,
                        recent = recent,
                        expiring = expiring,
                        viewModel = viewModel,
                        onObjet = onObjet,
                        onZone = onZone,
                        onAllZones = onAllZones,
                        onAdd = onAdd,
                    )
                }
            }
        }

        // The app's main question, in the thumb zone.
        ExtendedFloatingActionButton(
            onClick = { voicePanelOpen = true },
            icon = {
                Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(28.dp))
            },
            text = { Text("Où est… ?", style = MaterialTheme.typography.titleLarge) },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp)
                .heightIn(min = 64.dp),
        )
    }

    if (voicePanelOpen) {
        VoiceSearchSheet(
            language = voiceLang,
            onResult = { text ->
                confirmHaptic()
                runVoiceIntent(viewModel.classifyWhereVoice(text))
            },
            onDismiss = { voicePanelOpen = false },
            onPermissionDenied = {
                uiMessages.showWithSettingsAction("Autorisez le micro pour demander « Où est… ? ».")
            },
        )
    }
}

@Composable
private fun SearchResults(
    query: String,
    searching: Boolean,
    results: List<SearchResult>,
    viewModel: SearchViewModel,
    onObjet: (Long) -> Unit,
    onAddNamed: (String) -> Unit,
    debugMode: Boolean,
) {
    if (searching) {
        Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    if (results.isEmpty()) {
        // Nothing here yet: one tap to add it, name already typed. In a
        // scrollable column, so the pull-to-refresh works here too.
        val name = viewModel.nameForAdd(query)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            EmptyState(
                icon = Icons.Filled.SearchOff,
                title = "Aucun objet trouvé",
                message = "Rien ne correspond à « ${query.trim()} ».",
            ) {
                if (name.isNotBlank()) {
                    Button(onClick = { onAddNamed(name) }) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Ajouter « $name »",
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = FabClearance) {
        items(results) { r ->
            ObjetResultCard(
                nom = r.objet.nom,
                categorie = r.objet.categorie,
                zoneNom = r.zoneNom,
                emplacementNom = r.emplacementNom,
                photoUrl = viewModel.photoUrl(r.objet.photoUrl),
                quantite = r.objet.quantite,
                unite = r.objet.unite,
                etat = r.objet.etat,
                dateExpiration = r.objet.dateExpiration,
                emplacementPhotoUrl = viewModel.photoUrl(r.emplacementPhotoUrl),
                score = r.score,
                showScore = debugMode,
                zoneSite = r.zoneSite,
                onClick = {
                    val id = r.objet.localId.takeIf { it != 0L }
                    if (id != null) onObjet(id)
                },
            )
        }
    }
}

@Composable
private fun Dashboard(
    zones: List<ZoneEntity>,
    recentlyViewed: List<SearchResult>,
    recent: List<SearchResult>,
    expiring: List<SearchResult>,
    viewModel: SearchViewModel,
    onObjet: (Long) -> Unit,
    onZone: (Long) -> Unit,
    onAllZones: () -> Unit,
    onAdd: () -> Unit,
) {
    var expiringOpen by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = FabClearance) {
        if (zones.isNotEmpty()) {
            item { SectionHeader("Zones") }
            item { ZoneChipsRow(zones, onZone, onAllZones) }
        }
        if (expiring.isNotEmpty()) {
            item {
                ExpiringEntry(
                    count = expiring.size,
                    expanded = expiringOpen,
                    onToggle = { expiringOpen = !expiringOpen },
                )
            }
            if (expiringOpen) {
                items(expiring) { r -> DashboardCard(r, viewModel, onObjet) }
            }
        }
        if (recentlyViewed.isNotEmpty()) {
            item { SectionHeader("Consultés récemment") }
            items(recentlyViewed) { r -> DashboardCard(r, viewModel, onObjet) }
        }
        if (recent.isNotEmpty()) {
            item { SectionHeader("Récemment ajoutés") }
            items(recent) { r -> DashboardCard(r, viewModel, onObjet) }
        }
        if (recentlyViewed.isEmpty() && recent.isEmpty()) {
            item { EmptyHomeHint(onAdd = onAdd) }
        }
    }
}

/** The most used zones (by number of objets) as chips, then « +N » → Maison. */
@Composable
private fun ZoneChipsRow(
    zones: List<ZoneEntity>,
    onZone: (Long) -> Unit,
    onAllZones: () -> Unit,
) {
    val top = remember(zones) { zones.sortedByDescending { it.nbObjets }.take(MAX_ZONE_CHIPS) }
    val more = zones.size - top.size
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        top.forEach { zone ->
            AssistChip(
                onClick = { onZone(zone.id) },
                label = { Text(zone.nom, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = {
                    Box(
                        Modifier
                            .size(20.dp)
                            .background(parseColor(zone.couleur), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            ZoneIcons.vectorFor(zone.icone),
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                },
            )
        }
        if (more > 0) {
            AssistChip(
                onClick = onAllZones,
                label = { Text("+$more") },
                modifier = Modifier.semantics {
                    contentDescription = if (more == 1) "1 autre zone" else "$more autres zones"
                },
            )
        }
    }
}

/** Compact « ⚠ 2 produits bientôt périmés › »; a tap shows / hides them. */
@Composable
private fun ExpiringEntry(count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val label = if (count == 1) "1 produit bientôt périmé" else "$count produits bientôt périmés"
    Surface(
        color = MaterialTheme.extendedColors.warningContainer,
        contentColor = MaterialTheme.extendedColors.onWarningContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier
                .clickable(
                    onClickLabel = if (expanded) "Masquer" else "Afficher",
                    onClick = onToggle,
                )
                .semantics(mergeDescendants = true) {
                    stateDescription = if (expanded) "Liste affichée" else "Liste masquée"
                }
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(
                label,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowDown
                else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
            )
        }
    }
}

/** First steps, while there is nothing recent to show. */
@Composable
private fun EmptyHomeHint(onAdd: () -> Unit) {
    EmptyState(
        icon = Icons.Filled.Search,
        title = "Rien de récent pour l'instant",
        message = "Ajoutez vos objets, puis retrouvez-les en touchant « Où est… ? » " +
            "et en disant simplement leur nom.",
    ) {
        Button(onClick = onAdd) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Ajouter un objet")
        }
    }
}

/** A located objet of the home screen: name, then "Zone › Emplacement" (+ site). */
@Composable
private fun DashboardCard(r: SearchResult, viewModel: SearchViewModel, onObjet: (Long) -> Unit) {
    val o = r.objet
    ObjetResultCard(
        nom = o.nom,
        categorie = o.categorie,
        zoneNom = r.zoneNom,
        emplacementNom = r.emplacementNom,
        photoUrl = viewModel.photoUrl(o.photoUrl),
        quantite = o.quantite,
        unite = o.unite,
        etat = o.etat,
        dateExpiration = o.dateExpiration,
        emplacementPhotoUrl = viewModel.photoUrl(r.emplacementPhotoUrl),
        zoneSite = r.zoneSite,
        onClick = { onObjet(o.localId) },
    )
}
