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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.data.local.ObjetEntity
import com.homestock.data.remote.dto.WinePriorityDto
import com.homestock.domain.model.Sites
import com.homestock.domain.model.WineTypes
import com.homestock.ui.components.ConfirmDialog
import com.homestock.ui.components.SectionHeader
import com.homestock.ui.components.SiteBadge
import com.homestock.ui.components.rememberConfirmHaptic
import com.homestock.ui.theme.extendedColors
import kotlinx.coroutines.launch

/** How the photo import starts: camera or gallery (route argument). */
enum class WineImportSource(val arg: String) {
    CAMERA("camera"),
    GALLERY("gallery"),
}

/**
 * @param onImportPhoto opens the photo import (review screen) with the
 *   chosen source.
 * @param importMessage one-shot result of the photo import ("4 bouteilles
 *   ajoutées"), shown as a snackbar; [onImportMessageShown] clears it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WineScreen(
    onBack: () -> Unit,
    onObjet: (Long) -> Unit = {},
    onAddBottle: () -> Unit = {},
    onImportPhoto: (WineImportSource) -> Unit = {},
    importMessage: String? = null,
    onImportMessageShown: () -> Unit = {},
    connected: Boolean = true,
    viewModel: WineViewModel = hiltViewModel(),
) {
    val wines by viewModel.wines.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val typeFilter by viewModel.typeFilter.collectAsStateWithLifecycle()
    val siteFilter by viewModel.siteFilter.collectAsStateWithLifecycle()
    val siteByEmplacement by viewModel.siteByEmplacement.collectAsStateWithLifecycle()
    val priority by viewModel.priority.collectAsStateWithLifecycle()
    val opening by viewModel.opening.collectAsStateWithLifecycle()
    val confirmHaptic = rememberConfirmHaptic()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var confirmOpen by remember { mutableStateOf<ObjetEntity?>(null) }
    var choosingImportSource by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it) }
    }

    // Back from the photo import: say how many bottles were added, and
    // refresh the counters (the new bottles change them).
    LaunchedEffect(importMessage) {
        val message = importMessage ?: return@LaunchedEffect
        viewModel.postMessage(message)
        viewModel.refreshStats()
        viewModel.refreshPriority()
        onImportMessageShown()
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

    val filtered = wines.filter { wine ->
        val typeOk = typeFilter == null || wine.vinType == typeFilter
        val siteOk = when (val f = activeSiteFilter) {
            SiteFilter.All -> true
            SiteFilter.Home -> Sites.isHome(siteOf(wine))
            is SiteFilter.At -> Sites.same(siteOf(wine), f.site)
        }
        typeOk && siteOk
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Cave à vins", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
            )
        },
        floatingActionButton = {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Several bottles at once from one photo of the shelf. The
                // labels are read on the NAS: offline the button looks
                // disabled and a tap says why instead of failing later.
                ExtendedFloatingActionButton(
                    onClick = {
                        if (connected) {
                            choosingImportSource = true
                        } else {
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    "Hors ligne : l'import par photo a besoin du NAS. " +
                                        "Réessayez une fois connecté.",
                                )
                            }
                        }
                    },
                    icon = { Icon(Icons.Filled.AddAPhoto, contentDescription = null) },
                    text = { Text("Importer depuis une photo") },
                    containerColor = if (connected) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = if (connected) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics {
                        if (!connected) stateDescription = "Indisponible hors ligne"
                    },
                )
                ExtendedFloatingActionButton(
                    onClick = onAddBottle,
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Ajouter une bouteille") },
                )
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            // Keep the last bottle clear of the two stacked FABs.
            contentPadding = PaddingValues(bottom = 160.dp),
        ) {
            if (priority.isNotEmpty()) {
                item { SectionHeader("Prochaines bouteilles à déboucher") }
                items(priority) { p ->
                    // The list uses local objet localIds for routing; we
                    // need to find the matching wine in the cached list
                    // (server returns objet_id, ObjetEntity has localId).
                    val local = wines.firstOrNull { it.serverId == p.objetId }
                    PriorityCard(
                        p,
                        site = local?.let { siteOf(it) } ?: Sites.normalize(p.zoneSite),
                        onClick = { local?.let { onObjet(it.localId) } },
                    )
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
                            if (otherSites.isNotEmpty()) {
                                // Where the bottles are (local cache, works offline).
                                Spacer(Modifier.padding(top = 4.dp))
                                Sites.group(wines) { siteOf(it) }.forEach { (site, siteWines) ->
                                    val n = siteWines.sumOf { it.vinNombreBouteilles ?: 0 }
                                    Text(
                                        "${Sites.label(site)} : $n",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.tertiary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (otherSites.isNotEmpty()) {
                item {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                        FilterChip(
                            selected = activeSiteFilter == SiteFilter.All,
                            onClick = { viewModel.setSiteFilter(SiteFilter.All) },
                            label = { Text("Toutes") },
                        )
                        Spacer(Modifier.width(8.dp))
                        FilterChip(
                            selected = activeSiteFilter == SiteFilter.Home,
                            onClick = { viewModel.setSiteFilter(SiteFilter.Home) },
                            label = { Text(Sites.HOME_LABEL) },
                            leadingIcon = {
                                Icon(Icons.Filled.Home, contentDescription = null,
                                    modifier = Modifier.size(16.dp))
                            },
                        )
                        otherSites.forEach { site ->
                            Spacer(Modifier.width(8.dp))
                            val selected = activeSiteFilter.let { it is SiteFilter.At && Sites.same(it.site, site) }
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.setSiteFilter(SiteFilter.At(site)) },
                                label = { Text(site) },
                                leadingIcon = {
                                    Icon(Icons.Filled.Place, contentDescription = null,
                                        modifier = Modifier.size(16.dp))
                                },
                            )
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
                        SiteBadge(siteOf(wine), Modifier.padding(top = 4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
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
        message = "« ${wine.vinAppellation ?: wine.nom} » : il en restera $left.",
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

@Composable
private fun PriorityCard(
    p: WinePriorityDto,
    site: String?,
    onClick: () -> Unit,
) {
    // Urgency tiers from /vins/priority, most urgent first:
    //   past_limit → "Date limite passée"   past_peak → "Après l'apogée"
    //   near_limit → "À boire bientôt"      at_peak   → "À son apogée" (green)
    val style = urgencyStyle(p.urgency)
    val accent = style?.container ?: MaterialTheme.colorScheme.surfaceVariant
    val onAccent = style?.onContainer ?: MaterialTheme.colorScheme.onSurfaceVariant
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = accent, contentColor = onAccent),
    ) {
        Column(Modifier.padding(14.dp)) {
            style?.let {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 4.dp),
                ) {
                    Icon(it.icon, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        it.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Text(
                p.appellation ?: p.nom,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
            )
            val subtitle = buildString {
                p.domaine?.let { append("$it ") }
                p.millesime?.let { append("($it) ") }
                p.type?.let { append("• $it") }
            }.trim()
            if (subtitle.isNotEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            // Bottles kept at another house: not at hand tonight.
            SiteBadge(site, Modifier.padding(top = 4.dp))
            Text(
                p.reason,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
            p.nombreBouteilles?.let {
                Text(
                    "$it bouteille${if (it > 1) "s" else ""} restante${if (it > 1) "s" else ""}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
