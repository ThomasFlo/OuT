package com.homestock.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.homestock.data.local.ZoneEntity
import com.homestock.domain.model.Sites

/**
 * Small pill shown on anything stored away from home: place icon + the site
 * ("Chez mes parents"). Renders nothing for home (null / blank site).
 */
@Composable
fun SiteBadge(site: String?, modifier: Modifier = Modifier) {
    val label = Sites.normalize(site) ?: return
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Place, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * "Lieu" chooser for a zone: "Chez nous" (default), every site already used,
 * a one-tap "Chez mes parents" while no other site exists, and "Autre lieu…"
 * for free text. [site] null = home.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SitePicker(
    site: String?,
    knownSites: List<String>,
    onSiteChange: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val choices = remember(knownSites) {
        knownSites.ifEmpty { listOf(Sites.PARENTS_SUGGESTION) }
    }
    val current = Sites.normalize(site)
    val isKnown = current == null || choices.any { Sites.same(it, current) }
    // Free-text mode: opened by "Autre lieu…", or when the value is new.
    var typing by remember { mutableStateOf(!isKnown) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Lieu", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = current == null && !typing,
                onClick = { typing = false; onSiteChange(null) },
                label = { Text(Sites.HOME_LABEL) },
                leadingIcon = {
                    Icon(Icons.Filled.Home, contentDescription = null, modifier = Modifier.size(16.dp))
                },
            )
            choices.forEach { choice ->
                FilterChip(
                    selected = !typing && Sites.same(current, choice),
                    onClick = { typing = false; onSiteChange(choice) },
                    label = { Text(choice) },
                    leadingIcon = {
                        Icon(Icons.Filled.Place, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                )
            }
            FilterChip(
                selected = typing,
                onClick = {
                    typing = true
                    if (isKnown) onSiteChange(null)
                },
                label = { Text("Autre lieu…") },
            )
        }
        if (typing) {
            OutlinedTextField(
                value = site.orEmpty(),
                onValueChange = { v -> onSiteChange(v.take(80)) },
                label = { Text("Nouveau lieu (ex. Chez mes parents)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Zone dropdown grouped by site: "Chez nous" zones first, then one section
 * per other site, so "Cave des parents" is easy to spot. The selected zone
 * shows its site next to its name when it is not home. [onCreateZone], when
 * given, adds a "Nouvelle zone…" entry at the bottom.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZoneSiteDropdown(
    zones: List<ZoneEntity>,
    selectedId: Long?,
    onSelect: (Long) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Zone",
    onCreateZone: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val current = zones.firstOrNull { it.id == selectedId }
    val groups = remember(zones) { Sites.group(zones) { it.site } }
    val showHeaders = groups.any { it.first != null }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = current?.let { zoneWithSite(it) } ?: "Choisir une zone",
            onValueChange = {},
            readOnly = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth(),
            label = { Text(label) },
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            groups.forEachIndexed { index, (site, items) ->
                if (showHeaders) {
                    if (index > 0) HorizontalDivider()
                    DropdownMenuItem(
                        text = {
                            Text(
                                Sites.label(site),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                if (site == null) Icons.Filled.Home else Icons.Filled.Place,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        },
                        onClick = {},
                        enabled = false,
                    )
                }
                items.forEach { zone ->
                    DropdownMenuItem(
                        text = { Text(zone.nom) },
                        onClick = { onSelect(zone.id); expanded = false },
                        modifier = if (showHeaders) Modifier.padding(start = 16.dp) else Modifier,
                    )
                }
            }
            if (onCreateZone != null) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Nouvelle zone…") },
                    leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    onClick = { expanded = false; onCreateZone() },
                )
            }
        }
    }
}

/** "Cave" at home, "Cave · Chez mes parents" elsewhere. */
fun zoneWithSite(zone: ZoneEntity): String =
    Sites.normalize(zone.site)?.let { "${zone.nom} · $it" } ?: zone.nom

/**
 * Dialog creating a zone with its site, e.g. "Cave des parents" at
 * "Chez mes parents". [onConfirm] gets the trimmed name and the site
 * (null = home).
 */
@Composable
fun CreateZoneDialog(
    knownSites: List<String>,
    onConfirm: (nom: String, site: String?) -> Unit,
    onDismiss: () -> Unit,
    initialName: String = "",
    initialSite: String? = null,
    busy: Boolean = false,
) {
    var nom by remember { mutableStateOf(initialName) }
    var site by remember { mutableStateOf(initialSite) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Nouvelle zone") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = nom,
                    onValueChange = { nom = it },
                    label = { Text("Nom de la zone") },
                    placeholder = { Text("ex. Cave des parents") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SitePicker(site = site, knownSites = knownSites, onSiteChange = { site = it })
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(nom.trim(), Sites.normalize(site)) },
                enabled = nom.isNotBlank() && !busy,
            ) { Text(if (busy) "Création…" else "Créer") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Annuler") }
        },
    )
}
