package com.homestock.ui.screens.zones

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Category
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.domain.model.Sites
import com.homestock.ui.components.LocalSyncStatus
import com.homestock.ui.components.SectionHeader
import com.homestock.ui.components.SyncBanner
import com.homestock.ui.components.ZoneCard

/**
 * « Maison » tab: the zones (grouped by house when there are several), and
 * the way into the category view (no longer a tab of its own).
 */
@Composable
fun ZonesScreen(
    onZone: (Long) -> Unit,
    onCategories: () -> Unit = {},
    viewModel: ZonesViewModel = hiltViewModel(),
) {
    val zones by viewModel.zones.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        Text(
            "Maison",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .semantics { heading() },
        )
        SyncBanner(LocalSyncStatus.current)
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 8.dp),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item {
                OutlinedButton(
                    onClick = onCategories,
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                ) {
                    Icon(Icons.Filled.Category, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Parcourir par catégorie")
                }
            }
            if (zones.isEmpty()) {
                item {
                    Text(
                        "Aucune zone pour l'instant. Créez-en dans Réglages › Gestion des zones.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                    )
                }
            }
            // Zones of another house ("Chez mes parents") get their own
            // section; with only home zones the list is unchanged.
            val groups = Sites.group(zones) { it.site }
            val showHeaders = groups.any { it.first != null }
            groups.forEach { (site, siteZones) ->
                if (showHeaders) {
                    item(key = "site-header-${site.orEmpty()}") { SectionHeader(Sites.label(site)) }
                }
                items(siteZones, key = { it.id }) { z ->
                    ZoneCard(z.nom, z.couleur, z.nbObjets, onClick = { onZone(z.id) }, icone = z.icone)
                }
            }
        }
    }
}
