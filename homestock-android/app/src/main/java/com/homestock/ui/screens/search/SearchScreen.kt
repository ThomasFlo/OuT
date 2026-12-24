package com.homestock.ui.screens.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.ui.components.MicButton
import com.homestock.ui.components.ObjetResultCard
import com.homestock.domain.model.SearchResult
import com.homestock.ui.components.SectionHeader
import com.homestock.ui.components.ZoneCard
import com.homestock.ui.components.rememberConfirmHaptic
import com.homestock.ui.components.showWithSettingsAction
import kotlinx.coroutines.launch

/** Bottom space so the "Ajouter" FAB never hides the last card. */
private val FabClearance = PaddingValues(bottom = 88.dp)

/**
 * @param onAddNamed opens the add flow with the name pre-filled (offered
 *   when a search finds nothing: « Ajouter « perceuse » »).
 */
@Composable
fun SearchScreen(
    onObjet: (Long) -> Unit,
    onZone: (Long) -> Unit,
    onAdd: () -> Unit,
    onAddNamed: (String) -> Unit,
    onAddVoice: (String?, Long?, String?, Int?) -> Unit,
    startVoice: Boolean = false,
    onVoiceStartConsumed: () -> Unit = {},
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()
    val searching by viewModel.searching.collectAsStateWithLifecycle()
    val zones by viewModel.zones.collectAsStateWithLifecycle()
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    val expiring by viewModel.expiringSoon.collectAsStateWithLifecycle()
    val voiceLang by viewModel.voiceLanguage.collectAsStateWithLifecycle()
    val debugMode by viewModel.debugMode.collectAsStateWithLifecycle()
    val confirmHaptic = rememberConfirmHaptic()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Launched from the "Où est… ?" shortcut: whatever is said is treated as
    // a "où est X ?" lookup (spoken answer + fiche), even without the
    // "où est" prefix.
    var shortcutWhereIs by remember { mutableStateOf(false) }

    // Voice "où est X" emits a one-shot localId to navigate into the fiche
    // after speaking the location aloud.
    LaunchedEffect(Unit) {
        viewModel.navigateToObjet.collect { localId -> onObjet(localId) }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Header. The offline / sync state is the app-level banner above.
            Text(
                stringResource(com.homestock.R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .semantics { heading() },
            )

            // Prominent search bar with clear + mic.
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
                            autoStart = startVoice,
                            onAutoStartConsumed = {
                                shortcutWhereIs = true
                                onVoiceStartConsumed()
                            },
                            onResult = { text ->
                                confirmHaptic()
                                val intent = viewModel.classifyVoice(text)
                                val fromShortcut = shortcutWhereIs
                                shortcutWhereIs = false
                                when {
                                    fromShortcut && intent is VoiceIntent.Search ->
                                        viewModel.whereIs(text)
                                    intent is VoiceIntent.Search -> viewModel.search(intent.query)
                                    intent is VoiceIntent.WhereIs -> viewModel.whereIs(intent.query)
                                    intent is VoiceIntent.Add -> onAddVoice(
                                        intent.command.nom,
                                        intent.command.zoneId,
                                        intent.command.emplacement,
                                        intent.command.quantite,
                                    )
                                }
                            },
                            onError = { message ->
                                shortcutWhereIs = false
                                scope.launch { snackbarHostState.showSnackbar(message) }
                            },
                            onPermissionDenied = {
                                shortcutWhereIs = false
                                scope.launch {
                                    snackbarHostState.showWithSettingsAction(
                                        context,
                                        "Autorisez le micro pour la recherche vocale.",
                                    )
                                }
                            },
                        )
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { viewModel.search() }),
            )

            Spacer(Modifier.height(8.dp))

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
                Dashboard(zones, recent, expiring, viewModel, onObjet, onZone)
            }
        }

        ExtendedFloatingActionButton(
            onClick = onAdd,
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            text = { Text("Ajouter") },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        )

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 80.dp),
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
        // Nothing here yet: one tap to add it, name already typed.
        val name = viewModel.nameForAdd(query)
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Aucun objet trouvé pour « ${query.trim()} ».",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (name.isNotBlank()) {
                Button(onClick = { onAddNamed(name) }) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Ajouter « $name »",
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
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
    zones: List<com.homestock.data.local.ZoneEntity>,
    recent: List<SearchResult>,
    expiring: List<SearchResult>,
    viewModel: SearchViewModel,
    onObjet: (Long) -> Unit,
    onZone: (Long) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = FabClearance) {
        if (expiring.isNotEmpty()) {
            item { SectionHeader("Bientôt périmés") }
            items(expiring) { r -> DashboardCard(r, viewModel, onObjet) }
        }
        if (recent.isNotEmpty()) {
            item { SectionHeader("Récemment ajoutés") }
            items(recent) { r -> DashboardCard(r, viewModel, onObjet) }
        }
        item { SectionHeader("Zones") }
        items(zones) { z ->
            ZoneCard(z.nom, z.couleur, z.nbObjets, onClick = { onZone(z.id) }, icone = z.icone)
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
