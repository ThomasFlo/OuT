package com.homestock.ui.screens.wine

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.homestock.domain.model.Sites
import com.homestock.domain.model.WineTypes
import com.homestock.ui.components.CameraCapture
import com.homestock.ui.components.ConfirmDialog
import com.homestock.ui.components.CreateZoneDialog
import com.homestock.ui.components.LocalSyncStatus
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.PhotoThumbnail
import com.homestock.ui.components.SiteBadge
import com.homestock.ui.components.ZoneSiteDropdown
import com.homestock.ui.components.rememberGalleryPicker
import com.homestock.ui.components.showWithSettingsAction
import com.homestock.util.formatThousands
import kotlinx.coroutines.launch

/** Longest side of the photo sent to the NAS: labels stay readable. */
private const val SCAN_MAX_DIM = 2048

/**
 * Photo import: one picture of a shelf → the bottles read by the NAS
 * (1min.ai vision) → review → all added in one tap.
 *
 * @param onDone back to the list with the message to show ("4 bouteilles ajoutées").
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun WineImportScreen(
    onBack: () -> Unit,
    onDone: (String) -> Unit,
    viewModel: WineImportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val zones by viewModel.zones.collectAsStateWithLifecycle()
    val knownSites by viewModel.knownSites.collectAsStateWithLifecycle()
    val emplacements by viewModel.emplacements.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var capturing by rememberSaveable { mutableStateOf(false) }
    var editingKey by remember { mutableStateOf<Int?>(null) }
    var showCreateZone by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    // The labels are read on the NAS: no scan while it is unreachable.
    val connected = LocalSyncStatus.current.connected

    val cameraPermission = rememberPermissionState(android.Manifest.permission.CAMERA) { granted ->
        if (!granted) {
            capturing = false
            scope.launch {
                snackbarHostState.showWithSettingsAction(
                    context,
                    "Autorisez la caméra pour photographier les bouteilles.",
                )
            }
        }
    }
    // Registered before the auto-start effect below launches it.
    val pickFromGallery = rememberGalleryPicker(
        onBytes = { bytes -> viewModel.scan(bytes) },
        maxDim = SCAN_MAX_DIM,
    )

    // Opened from the list's "Caméra" / "Galerie" choice: go straight there
    // (not offline: the photo could not be read; the pick step says why).
    LaunchedEffect(Unit) {
        val source = viewModel.consumeAutoSource()
        if (!connected) return@LaunchedEffect
        when (source) {
            WineImportSource.CAMERA.arg -> capturing = true
            WineImportSource.GALLERY.arg -> pickFromGallery()
            else -> Unit
        }
    }

    fun requestBack() {
        when {
            capturing -> capturing = false
            state.step == ImportStep.SAVING -> Unit // let the save finish
            state.step == ImportStep.REVIEW && state.bottles.isNotEmpty() -> showDiscardConfirm = true
            else -> onBack()
        }
    }
    BackHandler { requestBack() }

    LaunchedEffect(capturing) {
        if (capturing && !cameraPermission.status.isGranted) {
            cameraPermission.launchPermissionRequest()
        }
    }
    if (capturing && cameraPermission.status.isGranted) {
        CameraCapture(
            onCaptured = { bytes ->
                capturing = false
                viewModel.scan(bytes)
            },
            onClose = { capturing = false },
            maxDim = SCAN_MAX_DIM,
        )
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Importer depuis une photo", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }, enabled = state.step != ImportStep.SAVING) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
            )
        },
        bottomBar = {
            if (state.step == ImportStep.REVIEW || state.step == ImportStep.SAVING) {
                val n = state.bottleCount
                Button(
                    onClick = { viewModel.save(onDone) },
                    enabled = state.step == ImportStep.REVIEW && n > 0,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    Text(
                        when {
                            state.step == ImportStep.SAVING -> "Ajout en cours…"
                            n == 0 -> "Aucune bouteille sélectionnée"
                            else -> "Ajouter ${WineImportLogic.bottles(n)}"
                        },
                    )
                }
            }
        },
    ) { padding ->
        when (state.step) {
            ImportStep.PICK -> PickStep(
                error = state.error,
                connected = connected,
                onCamera = { viewModel.clearError(); capturing = true },
                onGallery = { viewModel.clearError(); pickFromGallery() },
                modifier = Modifier.padding(padding),
            )
            ImportStep.SCANNING -> ScanningStep(Modifier.padding(padding))
            ImportStep.REVIEW, ImportStep.SAVING -> ReviewStep(
                state = state,
                zonesContent = {
                    DestinationSection(
                        state = state,
                        zones = zones,
                        emplacements = emplacements.map { it.id to it.nomEmplacement },
                        siteOfZone = { id -> zones.firstOrNull { it.id == id }?.site },
                        onSelectZone = viewModel::selectZone,
                        onSelectEmplacement = viewModel::selectEmplacement,
                        onNewEmplacement = viewModel::setNewEmplacementNom,
                        onCreateZone = { showCreateZone = true },
                    )
                },
                photoUrl = viewModel.photoUrl(state.photoUrl),
                onToggle = viewModel::toggleSelected,
                onEdit = { editingKey = it },
                onQuantity = viewModel::changeQuantity,
                onCreateNew = viewModel::setCreateNew,
                onAutoEnrich = viewModel::setAutoEnrich,
                onRestart = viewModel::restart,
                modifier = Modifier.padding(padding),
            )
        }
    }

    val editing = editingKey?.let { key -> state.bottles.firstOrNull { it.key == key } }
    if (editing != null) {
        EditBottleDialog(
            bottle = editing,
            onSave = { edited ->
                viewModel.updateBottle(editing.key) { edited }
                editingKey = null
            },
            onDismiss = { editingKey = null },
        )
    }

    if (showCreateZone) {
        CreateZoneDialog(
            knownSites = knownSites,
            initialName = if (knownSites.isEmpty()) "Cave des parents" else "",
            initialSite = knownSites.firstOrNull() ?: Sites.PARENTS_SUGGESTION,
            busy = state.creatingZone,
            onConfirm = { nom, site -> viewModel.createZone(nom, site) { showCreateZone = false } },
            onDismiss = { showCreateZone = false },
        )
    }

    if (showDiscardConfirm) {
        ConfirmDialog(
            title = "Abandonner l'import ?",
            message = "Les bouteilles reconnues ne seront pas ajoutées.",
            confirmLabel = "Abandonner",
            dismissLabel = "Continuer",
            destructive = true,
            onConfirm = {
                showDiscardConfirm = false
                onBack()
            },
            onDismiss = { showDiscardConfirm = false },
        )
    }
}

@Composable
private fun PickStep(
    error: String?,
    connected: Boolean,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Icon(
            Icons.Filled.AddAPhoto,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            "Photographiez une étagère, étiquettes face à vous et bien éclairées. " +
                "Les bouteilles sont reconnues en quelques secondes ; " +
                "vous vérifiez avant de les ajouter.",
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
        )
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
        if (!connected) {
            NasRequiredHint(
                "Hors ligne : la lecture des étiquettes se fait sur le NAS. " +
                    "Réessayez une fois connecté.",
            )
        }
        Button(onClick = onCamera, enabled = connected, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.PhotoCamera, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Prendre une photo")
        }
        OutlinedButton(onClick = onGallery, enabled = connected, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Image, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Choisir dans la galerie")
        }
    }
}

@Composable
private fun ScanningStep(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CircularProgressIndicator()
            Text("Lecture des étiquettes…", style = MaterialTheme.typography.titleMedium)
            Text(
                "Quelques secondes",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ReviewStep(
    state: WineImportState,
    zonesContent: @Composable () -> Unit,
    photoUrl: String?,
    onToggle: (Int) -> Unit,
    onEdit: (Int) -> Unit,
    onQuantity: (Int, Int) -> Unit,
    onCreateNew: (Int, Boolean) -> Unit,
    onAutoEnrich: (Boolean) -> Unit,
    onRestart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled = state.step == ImportStep.REVIEW
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (photoUrl != null) {
                    PhotoThumbnail(photoUrl, size = 56, contentDescription = "Photo analysée")
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    val n = state.bottles.size
                    Text(
                        "$n bouteille${if (n > 1) "s" else ""} reconnue${if (n > 1) "s" else ""}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "Vérifiez et corrigez si besoin, puis ajoutez.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Cost of the reading, discreetly.
                    state.scanCredits?.let { credits ->
                        Text(
                            buildString {
                                append("Lecture : ${formatThousands(credits)} crédits")
                                state.modelLabel?.let { append(" · $it") }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        state.error?.let { message ->
            item { Text(message, color = MaterialTheme.colorScheme.error) }
        }
        items(state.bottles, key = { it.key }) { bottle ->
            ImportBottleCard(
                bottle = bottle,
                enabled = enabled,
                onToggle = { onToggle(bottle.key) },
                onEdit = { onEdit(bottle.key) },
                onQuantity = { delta -> onQuantity(bottle.key, delta) },
                onCreateNew = { on -> onCreateNew(bottle.key, on) },
            )
        }
        item {
            TextButton(onClick = onRestart, enabled = enabled) {
                Icon(Icons.Filled.AddAPhoto, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Reprendre la photo")
            }
        }
        item { zonesContent() }
        if (state.newFicheCount > 0) {
            item {
                AutoEnrichRow(state = state, enabled = enabled, onAutoEnrich = onAutoEnrich)
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun ImportBottleCard(
    bottle: ImportBottle,
    enabled: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onQuantity: (Int) -> Unit,
    onCreateNew: (Boolean) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (bottle.selected) MaterialTheme.colorScheme.surfaceVariant
            else MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(Modifier.padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = bottle.selected,
                    onCheckedChange = { onToggle() },
                    enabled = enabled,
                )
                Column(
                    Modifier
                        .weight(1f)
                        .clickable(enabled = enabled, onClick = onEdit),
                ) {
                    Text(
                        bottle.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (bottle.selected) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val subtitle = listOf(
                        WineImportLogic.appellationWithClassement(bottle.appellation, bottle.classement),
                        bottle.millesime,
                        bottle.type,
                    ).filter { it.isNotBlank() }.joinToString(" · ")
                    if (subtitle.isNotEmpty()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (bottle.domaine.isNotBlank() && !bottle.domaine.equals(bottle.nom, ignoreCase = true)) {
                        Text(
                            bottle.domaine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onEdit, enabled = enabled) {
                    Icon(Icons.Filled.Edit, contentDescription = "Modifier ${bottle.title}")
                }
            }
            Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // Price sticker only (the owner's handwritten notes are ignored).
                WineImportLogic.priceNote(bottle.prix)?.let { note ->
                    Text(note, style = MaterialTheme.typography.bodySmall)
                }
                if (bottle.confiance == "faible") {
                    Text(
                        "Lecture incertaine : vérifiez cette bouteille.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                bottle.existing?.let { existing ->
                    ExistingWineRow(
                        bottle = bottle,
                        currentCount = existing.vinNombreBouteilles ?: existing.quantite ?: 0,
                        enabled = enabled && bottle.selected,
                        onCreateNew = onCreateNew,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Quantité", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.weight(1f))
                    IconButton(
                        onClick = { onQuantity(-1) },
                        enabled = enabled && bottle.quantite > 1,
                    ) { Icon(Icons.Filled.Remove, contentDescription = "Une bouteille de moins") }
                    Text(
                        "${bottle.quantite}",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.width(32.dp),
                        textAlign = TextAlign.Center,
                    )
                    IconButton(
                        onClick = { onQuantity(1) },
                        enabled = enabled && bottle.quantite < WineImportLogic.MAX_QUANTITY,
                    ) { Icon(Icons.Filled.Add, contentDescription = "Une bouteille de plus") }
                }
            }
        }
    }
}

@Composable
private fun ExistingWineRow(
    bottle: ImportBottle,
    currentCount: Int,
    enabled: Boolean,
    onCreateNew: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                if (bottle.createNew) "Déjà en cave · nouvelle fiche séparée"
                else "Déjà en cave · +${WineImportLogic.bottles(bottle.quantite)}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                if (bottle.createNew) "La fiche existante (${WineImportLogic.bottles(currentCount)}) reste inchangée."
                else "Ajoutée${if (bottle.quantite > 1) "s" else ""} à la fiche existante " +
                    "(${WineImportLogic.bottles(currentCount)} → ${currentCount + bottle.quantite}).",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Créer une nouvelle fiche",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = bottle.createNew, onCheckedChange = onCreateNew, enabled = enabled)
            }
        }
    }
}

@Composable
private fun DestinationSection(
    state: WineImportState,
    zones: List<com.homestock.data.local.ZoneEntity>,
    emplacements: List<Pair<Long, String>>,
    siteOfZone: (Long) -> String?,
    onSelectZone: (Long) -> Unit,
    onSelectEmplacement: (Long?) -> Unit,
    onNewEmplacement: (String) -> Unit,
    onCreateZone: () -> Unit,
) {
    val enabled = state.step == ImportStep.REVIEW
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "Où les ranger ?",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        if (state.newFicheCount == 0) {
            Text(
                "Les bouteilles déjà en cave restent à leur emplacement actuel.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            DestinationPickers(
                state = state,
                enabled = enabled,
                zones = zones,
                emplacements = emplacements,
                siteOfZone = siteOfZone,
                onSelectZone = onSelectZone,
                onSelectEmplacement = onSelectEmplacement,
                onNewEmplacement = onNewEmplacement,
                onCreateZone = onCreateZone,
            )
        }
    }
}

@Composable
private fun DestinationPickers(
    state: WineImportState,
    enabled: Boolean,
    zones: List<com.homestock.data.local.ZoneEntity>,
    emplacements: List<Pair<Long, String>>,
    siteOfZone: (Long) -> String?,
    onSelectZone: (Long) -> Unit,
    onSelectEmplacement: (Long?) -> Unit,
    onNewEmplacement: (String) -> Unit,
    onCreateZone: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Même emplacement pour toutes les nouvelles bouteilles.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Grouped by site: "Chez nous", then e.g. "Chez mes parents".
        ZoneSiteDropdown(
            zones = zones,
            selectedId = state.zoneId,
            onSelect = { if (enabled) onSelectZone(it) },
            onCreateZone = if (enabled) onCreateZone else null,
        )
        state.zoneId?.let { zoneId ->
            SiteBadge(siteOfZone(zoneId))
        }
        TextButton(onClick = onCreateZone, enabled = enabled) {
            Text("+ Nouvelle zone (ex. cave des parents)")
        }
        if (state.zoneId != null && emplacements.isNotEmpty()) {
            EmplacementDropdown(
                items = emplacements,
                selectedId = state.emplacementId,
                onSelect = { if (enabled) onSelectEmplacement(it) },
            )
        }
        if (state.zoneId != null) {
            val connected = LocalSyncStatus.current.connected
            OutlinedTextField(
                value = state.newEmplacementNom,
                onValueChange = { v ->
                    onNewEmplacement(v)
                    // Typing a new name replaces the picked one.
                    if (v.isNotBlank() && state.emplacementId != null) onSelectEmplacement(null)
                },
                label = { Text("…ou créer un nouvel emplacement") },
                singleLine = true,
                enabled = enabled && connected,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!connected) {
                NasRequiredHint("Hors ligne : créer un emplacement a besoin du NAS.")
            }
        }
    }
}

@Composable
private fun AutoEnrichRow(
    state: WineImportState,
    enabled: Boolean,
    onAutoEnrich: (Boolean) -> Unit,
) {
    val available = state.enrichUnavailable == null
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = state.autoEnrich && available,
            onCheckedChange = onAutoEnrich,
            enabled = enabled && available,
        )
        Column(Modifier.weight(1f)) {
            Text(
                "Analyser automatiquement (≈ ${state.newFicheCount} × " +
                    "${formatThousands(state.enrichCreditsPerWine)} crédits)",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                state.enrichUnavailable
                    ?: "Apogée, garde, accords… pour chaque nouvelle fiche, en arrière-plan.",
                style = MaterialTheme.typography.bodySmall,
                color = if (available) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Edits what was read on one bottle (handwritten notes are never shown). */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun EditBottleDialog(
    bottle: ImportBottle,
    onSave: (ImportBottle) -> Unit,
    onDismiss: () -> Unit,
) {
    var nom by remember(bottle.key) { mutableStateOf(bottle.nom) }
    var domaine by remember(bottle.key) { mutableStateOf(bottle.domaine) }
    var appellation by remember(bottle.key) { mutableStateOf(bottle.appellation) }
    var classement by remember(bottle.key) { mutableStateOf(bottle.classement) }
    var millesime by remember(bottle.key) { mutableStateOf(bottle.millesime) }
    var type by remember(bottle.key) { mutableStateOf(bottle.type) }
    var prix by remember(bottle.key) { mutableStateOf(bottle.prix) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Modifier la bouteille") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = nom,
                    onValueChange = { nom = it },
                    label = { Text("Nom (château, cuvée)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = domaine,
                    onValueChange = { domaine = it },
                    label = { Text("Domaine / propriétaire") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = appellation,
                    onValueChange = { appellation = it },
                    label = { Text("Appellation") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = classement,
                    onValueChange = { classement = it },
                    label = { Text("Classement (ex. Grand Cru Classé)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = millesime,
                    onValueChange = { v -> millesime = v.filter(Char::isDigit).take(4) },
                    label = { Text("Millésime") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Couleur", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    WineTypes.ALL.forEach { t ->
                        FilterChip(
                            selected = type == t,
                            onClick = { type = if (type == t) "" else t },
                            label = { Text(t) },
                        )
                    }
                }
                OutlinedTextField(
                    value = prix,
                    onValueChange = { prix = it.take(20) },
                    label = { Text("Prix d'achat (ex. 21,90 €)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        bottle.copy(
                            nom = nom.trim(),
                            domaine = domaine.trim(),
                            appellation = appellation.trim(),
                            classement = classement.trim(),
                            millesime = millesime,
                            type = type,
                            prix = prix.trim(),
                        ),
                    )
                },
            ) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}
