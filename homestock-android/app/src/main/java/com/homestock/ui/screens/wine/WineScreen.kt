package com.homestock.ui.screens.wine

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.data.local.ObjetEntity
import com.homestock.domain.model.WineTypes
import com.homestock.ui.components.ConfirmDialog
import com.homestock.ui.components.SyncStatusChip
import com.homestock.ui.components.rememberConfirmHaptic

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WineScreen(
    onBack: () -> Unit,
    onObjet: (Long) -> Unit = {},
    onAddBottle: () -> Unit = {},
    connected: Boolean = true,
    viewModel: WineViewModel = hiltViewModel(),
) {
    val wines by viewModel.wines.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val typeFilter by viewModel.typeFilter.collectAsStateWithLifecycle()
    val priority by viewModel.priority.collectAsStateWithLifecycle()
    val opening by viewModel.opening.collectAsStateWithLifecycle()
    val confirmHaptic = rememberConfirmHaptic()
    val snackbarHostState = remember { SnackbarHostState() }
    var confirmOpen by remember { mutableStateOf<ObjetEntity?>(null) }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it) }
    }

    // Back from a fiche (a bottle may have been opened or edited there):
    // refresh the counters and the "à boire en priorité" list.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var firstResume = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // The ViewModel already loaded both on creation.
                if (firstResume) {
                    firstResume = false
                } else {
                    viewModel.refreshStats()
                    viewModel.refreshPriority()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val filtered = wines.filter { typeFilter == null || it.vinType == typeFilter }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Cave à vins") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
                actions = { SyncStatusChip(Modifier.padding(end = 12.dp), connected = connected) },
            )
        },
        floatingActionButton = {
            androidx.compose.material3.ExtendedFloatingActionButton(
                onClick = onAddBottle,
                icon = {
                    androidx.compose.material3.Icon(
                        Icons.Filled.Add,
                        contentDescription = null,
                    )
                },
                text = { Text("Ajouter une bouteille") },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            // Keep the last bottle clear of the "Ajouter une bouteille" FAB.
            contentPadding = PaddingValues(bottom = 88.dp),
        ) {
            if (priority.isNotEmpty()) {
                item {
                    Text(
                        "Prochaines bouteilles à déboucher",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                items(priority) { p ->
                    PriorityCard(p, onClick = {
                        // The list uses local objet localIds for routing; we
                        // need to find the matching wine in the cached list
                        // (server returns objet_id, ObjetEntity has localId).
                        wines.firstOrNull { it.serverId == p.objetId }?.let { onObjet(it.localId) }
                    })
                }
            }
            item {
                stats?.let { s ->
                    Card(
                        Modifier.fillMaxWidth().padding(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                "${s.totalBouteilles} bouteilles",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            s.parType.forEach { (type, n) ->
                                Text("$type : $n", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp)) {
                    FilterChip(
                        selected = typeFilter == null,
                        onClick = { viewModel.setTypeFilter(null) },
                        label = { Text("Tous") },
                    )
                    Spacer(Modifier.width(8.dp))
                    WineTypes.ALL.forEach { type ->
                        FilterChip(
                            selected = typeFilter == type,
                            onClick = { viewModel.setTypeFilter(type) },
                            label = { Text(type) },
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                }
            }
            items(filtered) { wine ->
                Card(
                    onClick = { onObjet(wine.localId) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            wine.vinAppellation ?: wine.nom,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            buildString {
                                wine.vinDomaine?.let { append("$it ") }
                                wine.vinMillesime?.let { append("• $it ") }
                                wine.vinType?.let { append("• $it") }
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            val count = wine.vinNombreBouteilles ?: 0
                            val isOpening = wine.serverId != null && wine.serverId in opening
                            Text("$count bouteille${if (count > 1) "s" else ""}")
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                onClick = { confirmOpen = wine },
                                enabled = count > 0 && !isOpening,
                            ) {
                                Text(if (isOpening) "Débouchage…" else "Déboucher")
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
        message = "« ${wine.vinAppellation ?: wine.nom} » : il en restera $left.",
        confirmLabel = "Déboucher",
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
private fun PriorityCard(
    p: com.homestock.data.remote.dto.WinePriorityDto,
    onClick: () -> Unit,
) {
    // Colour-coding follows the urgency tiers from /vins/priority:
    //   past_limit  → red (too late)         past_peak → orange (out of window)
    //   near_limit  → tertiary (closing)     at_peak   → green (drink now, perfect)
    val accent = when (p.urgency) {
        "past_limit" -> MaterialTheme.colorScheme.errorContainer
        "past_peak" -> MaterialTheme.colorScheme.tertiaryContainer
        "at_peak" -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val onAccent = when (p.urgency) {
        "past_limit" -> MaterialTheme.colorScheme.onErrorContainer
        "past_peak" -> MaterialTheme.colorScheme.onTertiaryContainer
        "at_peak" -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = accent),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                p.appellation ?: p.nom,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
                color = onAccent,
            )
            val subtitle = buildString {
                p.domaine?.let { append("$it ") }
                p.millesime?.let { append("($it) ") }
                p.type?.let { append("• $it") }
            }.trim()
            if (subtitle.isNotEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = onAccent)
            }
            Text(
                p.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = onAccent,
                modifier = Modifier.padding(top = 4.dp),
            )
            p.nombreBouteilles?.let {
                Text(
                    "$it bouteille${if (it > 1) "s" else ""} restante${if (it > 1) "s" else ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = onAccent,
                )
            }
        }
    }
}
