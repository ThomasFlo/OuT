package com.homestock.ui.screens.zones

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.data.local.ZoneEntity
import com.homestock.domain.model.Sites
import com.homestock.ui.components.AppTopBar
import com.homestock.ui.components.EmptyState
import com.homestock.ui.components.ExpandableSectionHeader
import com.homestock.ui.components.LocalSyncStatus
import com.homestock.ui.components.OverflowMenu
import com.homestock.ui.components.RefreshableBox
import com.homestock.ui.components.ReorderableColumn
import com.homestock.ui.components.SyncBanner
import com.homestock.ui.components.ZoneDot
import com.homestock.ui.components.distinctZoneColors
import com.homestock.ui.components.zoneColorLabel

/**
 * « Maison » tab: the zones grouped by house (« Chez nous » first, then
 * every other site), each with its emplacement and objet counts, and their
 * management (moved here from Réglages): « Nouvelle zone », a ⋮ menu per
 * zone (Modifier · Masquer · Supprimer with migration) and a « Réorganiser »
 * mode. The way into the category view stays at the top.
 */
@Composable
fun ZonesScreen(
    onZone: (Long) -> Unit,
    onCategories: () -> Unit = {},
    viewModel: ZonesViewModel = hiltViewModel(),
) {
    val zones by viewModel.zones.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val connected = LocalSyncStatus.current.connected

    var reordering by rememberSaveable { mutableStateOf(false) }
    // Order shown while reordering: every drag (in any site's group) updates
    // it and sends the full order, so a slow NAS answer never undoes a move.
    var reorderIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var hiddenOpen by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = reordering) { reordering = false }

    val all = zones.orEmpty()
    val active = all.filter { it.zone.actif }
    val hidden = all.filterNot { it.zone.actif }
    val knownSites = Sites.others(all.map { it.zone.site })
    val loadedEmpty = zones != null && all.isEmpty()

    val colorPlan = remember(all) { distinctZoneColors(all.map { it.zone }) }
    var confirmColors by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            MaisonTopBar(
                reordering = reordering,
                canReorder = all.size > 1,
                onReorder = {
                    if (connected) {
                        reorderIds = all.map { it.zone.id }
                        reordering = true
                    } else {
                        viewModel.notify("Hors ligne : réorganiser les zones a besoin du NAS.")
                    }
                },
                onDone = { reordering = false },
                canColor = colorPlan.isNotEmpty(),
                onDistinctColors = {
                    if (connected) {
                        confirmColors = true
                    } else {
                        viewModel.notify("Hors ligne : changer les couleurs a besoin du NAS.")
                    }
                },
            )
        },
        floatingActionButton = {
            if (!reordering && !loadedEmpty) {
                ExtendedFloatingActionButton(
                    onClick = { creating = true },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Nouvelle zone") },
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

            if (reordering) {
                val byId = all.associateBy { it.zone.id }
                val ordered = reorderIds.mapNotNull { byId[it] } +
                    all.filter { it.zone.id !in reorderIds }
                ReorderZonesList(
                    ordered = ordered,
                    onReorder = { ids ->
                        if (ids != ordered.map { it.zone.id }) {
                            reorderIds = ids
                            viewModel.reorderZones(ids)
                        }
                    },
                )
            } else RefreshableBox(Modifier.fillMaxSize()) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    // Room for the FAB under the last zone.
                    contentPadding = PaddingValues(bottom = 96.dp),
                ) {
                    item(key = "categories") {
                        OutlinedButton(
                            onClick = onCategories,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Filled.Category, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Parcourir par catégorie")
                        }
                    }
                    if (loadedEmpty) {
                        item(key = "empty") { EmptyZones(onCreate = { creating = true }) }
                    } else if (zones != null && active.isEmpty()) {
                        item(key = "all-hidden") {
                            Text(
                                "Toutes les zones sont masquées. Réaffichez-en une ci-dessous.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                            )
                        }
                    }

                    // « Chez nous » first, then each other house; no header while
                    // every zone is at home.
                    val groups = Sites.group(active) { it.zone.site }
                    val showHeaders = groups.any { it.first != null }
                    groups.forEach { (site, siteZones) ->
                        if (showHeaders) {
                            item(key = "site-${site.orEmpty()}") { SiteHeader(site) }
                        }
                        items(siteZones, key = { it.zone.id }) { summary ->
                            ZoneRow(
                                summary = summary,
                                onClick = { onZone(summary.zone.id) },
                                onEdit = { editingId = summary.zone.id },
                                onToggleActive = {
                                    if (connected) {
                                        viewModel.setActive(summary.zone, actif = false)
                                    } else {
                                        viewModel.notify("Hors ligne : masquer une zone a besoin du NAS.")
                                    }
                                },
                                onDelete = { deletingId = summary.zone.id },
                            )
                        }
                    }

                    // Hidden zones (« actif » off): out of the lists and pickers,
                    // still here so they can be shown again or deleted.
                    if (hidden.isNotEmpty()) {
                        item(key = "hidden-header") {
                            ExpandableSectionHeader(
                                title = "Zones masquées (${hidden.size})",
                                expanded = hiddenOpen,
                                onToggle = { hiddenOpen = !hiddenOpen },
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        if (hiddenOpen) {
                            item(key = "hidden-help") {
                                Text(
                                    "Une zone masquée n'apparaît plus dans les listes ni dans « Où ? ». " +
                                        "Son contenu est conservé.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                )
                            }
                            items(hidden, key = { it.zone.id }) { summary ->
                                ZoneRow(
                                    summary = summary,
                                    onClick = { onZone(summary.zone.id) },
                                    onEdit = { editingId = summary.zone.id },
                                    onToggleActive = {
                                        if (connected) {
                                            viewModel.setActive(summary.zone, actif = true)
                                        } else {
                                            viewModel.notify("Hors ligne : réafficher une zone a besoin du NAS.")
                                        }
                                    },
                                    onDelete = { deletingId = summary.zone.id },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmColors && colorPlan.isNotEmpty()) {
        DistinctColorsDialog(
            plan = colorPlan,
            busy = saving,
            onConfirm = {
                viewModel.applyDistinctColors(colorPlan)
                confirmColors = false
            },
            onDismiss = { confirmColors = false },
        )
    }

    if (creating) {
        ZoneEditorDialog(
            zone = null,
            knownSites = knownSites,
            busy = saving,
            connected = connected,
            onSave = { nom, icone, couleur, site ->
                viewModel.createZone(nom, icone, couleur, site) { creating = false }
            },
            onDismiss = { creating = false },
        )
    }

    editingId?.let { id ->
        all.firstOrNull { it.zone.id == id }?.let { summary ->
            ZoneEditorDialog(
                zone = summary.zone,
                knownSites = knownSites,
                busy = saving,
                connected = connected,
                contentSummary = zoneCounts(summary),
                onSave = { nom, icone, couleur, site ->
                    viewModel.updateZone(summary.zone, nom, icone, couleur, site) { editingId = null }
                },
                onDismiss = { editingId = null },
            )
        }
    }

    deletingId?.let { id ->
        all.firstOrNull { it.zone.id == id }?.let { summary ->
            DeleteZoneDialog(
                zone = summary.zone,
                otherZones = all.map { it.zone }.filter { it.id != id },
                objetsCount = summary.objetCount,
                loadEmpCount = { viewModel.emplacementsCount(id) },
                connected = connected,
                onDeleteEmpty = {
                    viewModel.deleteZone(summary.zone)
                    deletingId = null
                },
                onMigrateAndDelete = { targetId ->
                    viewModel.migrateAndDeleteZone(summary.zone, targetId)
                    deletingId = null
                },
                onDismiss = { deletingId = null },
            )
        }
    }
}

/**
 * « Maison » (or « Réorganiser ») with the mode's action on the right:
 * « Réorganiser » + ⋮ (« Couleurs distinctes automatiques »), or « Terminé ».
 */
@Composable
private fun MaisonTopBar(
    reordering: Boolean,
    canReorder: Boolean,
    onReorder: () -> Unit,
    onDone: () -> Unit,
    canColor: Boolean,
    onDistinctColors: () -> Unit,
) {
    AppTopBar(
        title = if (reordering) "Réorganiser" else "Maison",
        actions = {
            if (reordering) {
                Button(onClick = onDone, modifier = Modifier.padding(end = 8.dp)) {
                    Icon(Icons.Filled.Done, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Terminé")
                }
            } else {
                if (canReorder) {
                    TextButton(onClick = onReorder) {
                        Icon(Icons.Filled.SwapVert, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Réorganiser")
                    }
                }
                OverflowMenu { dismiss ->
                    DropdownMenuItem(
                        text = {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                Text("Couleurs distinctes automatiques")
                                Text(
                                    if (canColor) "Pour les zones encore en bleu par défaut"
                                    else "Chaque zone a déjà sa couleur",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        },
                        leadingIcon = { Icon(Icons.Filled.Palette, contentDescription = null) },
                        enabled = canColor,
                        onClick = {
                            dismiss()
                            onDistinctColors()
                        },
                    )
                }
            }
        },
    )
}

/**
 * Confirms « Couleurs distinctes automatiques »: which zones change and
 * their new colour. Only zones still on the default blue are listed; the
 * colours the user chose never change.
 */
@Composable
private fun DistinctColorsDialog(
    plan: List<Pair<ZoneEntity, String>>,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Palette, contentDescription = null) },
        title = { Text("Couleurs distinctes automatiques ?") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (plan.size == 1) {
                        "1 zone encore en bleu par défaut va recevoir sa propre couleur. " +
                            "Les couleurs que vous avez choisies ne changent pas."
                    } else {
                        "${plan.size} zones encore en bleu par défaut vont recevoir chacune " +
                            "leur couleur. Les couleurs que vous avez choisies ne changent pas."
                    },
                )
                plan.forEach { (zone, couleur) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.semantics(mergeDescendants = true) {},
                    ) {
                        ZoneDot(couleur, zone.icone, size = 28.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            zone.nom,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            zoneColorLabel(couleur),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy) { Text("Appliquer") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Annuler") }
        },
    )
}

/** "Chez nous" / "Chez mes parents" section title, announced as a heading. */
@Composable
private fun SiteHeader(site: String?) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (site == null) Icons.Filled.Home else Icons.Filled.Place,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            Sites.label(site),
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

/** "3 emplacements · 12 objets", or "Vide". */
internal fun zoneCounts(summary: ZoneSummary): String = when {
    summary.emplacementCount == 0 && summary.objetCount == 0 -> "Vide"
    else -> "${emplacementsLabel(summary.emplacementCount)} · ${objetsLabel(summary.objetCount)}"
}

/** One zone: its colour dot, name and counts; ⋮ for Modifier / Masquer / Supprimer. */
@Composable
private fun ZoneRow(
    summary: ZoneSummary,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onToggleActive: () -> Unit,
    onDelete: () -> Unit,
) {
    val zone = summary.zone
    var menuOpen by remember { mutableStateOf(false) }
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ZoneDot(zone.couleur, zone.icone, size = 40.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    zone.nom,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (zone.actif) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    zoneCounts(summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!zone.actif) {
                    Text(
                        "Masquée",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Options de la zone ${zone.nom}")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Modifier") },
                        leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onEdit()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(if (zone.actif) "Masquer" else "Réafficher") },
                        leadingIcon = {
                            Icon(
                                if (zone.actif) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onToggleActive()
                        },
                    )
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
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

/**
 * « Réorganiser »: each site's zones in their own draggable group (so the
 * list keeps its « Chez nous » / other houses shape). [onReorder] gets the
 * full new order: home zones, then each other site, then the hidden ones.
 */
@Composable
private fun ReorderZonesList(
    ordered: List<ZoneSummary>,
    onReorder: (List<Long>) -> Unit,
) {
    val activeOrdered = ordered.filter { it.zone.actif }
    val hiddenOrdered = ordered.filterNot { it.zone.actif }
    val groups = Sites.group(activeOrdered) { it.zone.site }
    val showHeaders = groups.any { it.first != null }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        Text(
            "Maintenez l'icône ⋮⋮ puis faites glisser la zone à sa place " +
                "(avec TalkBack : actions « Monter » / « Descendre »).",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        groups.forEach { (site, siteZones) ->
            key(site.orEmpty()) {
                if (showHeaders) SiteHeader(site)
                ReorderableColumn(
                    items = siteZones,
                    key = { it.zone.id },
                    onReorder = { reordered ->
                        val newActive = groups.flatMap { (s, items) ->
                            if (Sites.same(s, site)) reordered else items
                        }
                        onReorder((newActive + hiddenOrdered).map { it.zone.id })
                    },
                ) { summary, dragHandle ->
                    ReorderRow(summary, dragHandle)
                }
            }
        }
        if (hiddenOrdered.isNotEmpty()) {
            Text(
                "Les zones masquées restent à la fin.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun ReorderRow(summary: ZoneSummary, dragHandle: Modifier) {
    val zone = summary.zone
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            // One TalkBack node: the name with « Monter » / « Descendre ».
            .semantics(mergeDescendants = true) {}
            .padding(end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Decorative for TalkBack: the row offers the custom actions instead.
        Icon(
            Icons.Filled.DragHandle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = dragHandle
                .size(56.dp)
                .padding(16.dp),
        )
        ZoneDot(zone.couleur, zone.icone, size = 32.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            zone.nom,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** No zone yet: what a zone is, and the one button to create the first. */
@Composable
private fun EmptyZones(onCreate: () -> Unit) {
    EmptyState(
        icon = Icons.Filled.Inventory2,
        title = "Aucune zone pour l'instant",
        message = "Une zone, c'est une pièce ou un coin de la maison : Garage, Cuisine, Cave…",
    ) {
        Button(onClick = onCreate) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Nouvelle zone")
        }
    }
}
