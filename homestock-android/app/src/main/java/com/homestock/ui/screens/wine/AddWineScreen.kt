package com.homestock.ui.screens.wine

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
import com.homestock.ui.components.GalleryPickerButton
import com.homestock.ui.components.LocalSyncStatus
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.PhotoThumbnail
import com.homestock.ui.components.ZoneSiteDropdown
import com.homestock.ui.components.showWithSettingsAction
import kotlinx.coroutines.launch

/**
 * Dedicated single-page form for adding a bottle to the cellar.
 *
 * The generic 4-step objet wizard was overkill for wine: most of its
 * fields (sous-catégorie, état, date d'expiration) never apply, and
 * the wine-specific ones were buried at the bottom of step 3. This
 * screen exposes only what makes sense for a bottle: name/appellation,
 * domaine, millésime, type, count, location, photo.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class,
    ExperimentalPermissionsApi::class)
@Composable
fun AddWineScreen(
    onDone: () -> Unit,
    viewModel: AddWineViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val zones by viewModel.zones.collectAsStateWithLifecycle()
    val knownSites by viewModel.knownSites.collectAsStateWithLifecycle()
    val emplacements by viewModel.emplacements.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var capturingPhoto by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var showCreateZone by remember { mutableStateOf(false) }
    val cameraPermission = rememberPermissionState(android.Manifest.permission.CAMERA) { granted ->
        if (!granted) {
            // Reset so the "Caméra" button works again on the next tap.
            capturingPhoto = false
            scope.launch {
                snackbarHostState.showWithSettingsAction(
                    context,
                    "Autorisez la caméra pour photographier la bouteille.",
                )
            }
        }
    }

    // Back: close the camera first, then ask before dropping typed input.
    fun requestBack() {
        when {
            capturingPhoto -> capturingPhoto = false
            viewModel.hasUnsavedChanges() -> showDiscardConfirm = true
            else -> onDone()
        }
    }

    BackHandler { requestBack() }

    LaunchedEffect(capturingPhoto) {
        if (capturingPhoto && !cameraPermission.status.isGranted) {
            cameraPermission.launchPermissionRequest()
        }
    }
    if (capturingPhoto && cameraPermission.status.isGranted) {
        CameraCapture(
            onCaptured = { bytes ->
                viewModel.uploadPhoto(bytes)
                capturingPhoto = false
            },
            onClose = { capturingPhoto = false },
        )
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Ajouter une bouteille", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
            )
        },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = { viewModel.save(onDone) },
                    enabled = !state.saving && !state.uploading,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        when {
                            state.saving -> "Enregistrement…"
                            state.uploading -> "Envoi de la photo…"
                            else -> "Enregistrer la bouteille"
                        },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
            }

            OutlinedTextField(
                value = state.appellation,
                onValueChange = { v -> viewModel.update { it.copy(appellation = v) } },
                label = { Text("Appellation (ex. Saint-Émilion)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.domaine,
                onValueChange = { v -> viewModel.update { it.copy(domaine = v) } },
                label = { Text("Domaine / château") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.millesime,
                    onValueChange = { v ->
                        viewModel.update { it.copy(millesime = v.filter(Char::isDigit).take(4)) }
                    },
                    label = { Text("Millésime") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = state.nombreBouteilles,
                    onValueChange = { v ->
                        viewModel.update { it.copy(nombreBouteilles = v.filter(Char::isDigit).take(3)) }
                    },
                    label = { Text("Bouteilles") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }

            Text("Type", fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                WineTypes.ALL.forEach { type ->
                    FilterChip(
                        selected = state.type == type,
                        onClick = { viewModel.update { it.copy(type = type) } },
                        label = { Text(type) },
                    )
                }
            }

            OutlinedTextField(
                value = state.nom,
                onValueChange = { v -> viewModel.update { it.copy(nom = v) } },
                label = { Text("Nom (optionnel — sinon généré depuis l'appellation)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Text("Emplacement", fontWeight = FontWeight.SemiBold)
            // Grouped by site: "Chez nous" first, then e.g. "Chez mes parents".
            ZoneSiteDropdown(
                zones = zones,
                selectedId = state.zoneId,
                onSelect = viewModel::selectZone,
                onCreateZone = { showCreateZone = true },
            )
            TextButton(onClick = { showCreateZone = true }) {
                Text("+ Nouvelle zone (ex. cave des parents)")
            }
            if (state.zoneId != null && emplacements.isNotEmpty()) {
                EmplacementDropdown(
                    items = emplacements.map { it.id to it.nomEmplacement },
                    selectedId = state.emplacementId,
                    onSelect = viewModel::selectEmplacement,
                )
            }
            if (state.zoneId != null) {
                // Created on the NAS: unavailable offline (a typed name is kept).
                val connected = LocalSyncStatus.current.connected
                OutlinedTextField(
                    value = state.newEmplacementNom,
                    onValueChange = { v ->
                        viewModel.update { it.copy(newEmplacementNom = v) }
                    },
                    label = { Text("…ou créer un nouvel emplacement") },
                    singleLine = true,
                    enabled = connected,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!connected) {
                    NasRequiredHint("Hors ligne : créer un emplacement a besoin du NAS.")
                }
            }

            OutlinedTextField(
                value = state.notes,
                onValueChange = { v -> viewModel.update { it.copy(notes = v) } },
                label = { Text("Notes") },
                modifier = Modifier.fillMaxWidth(),
            )

            Text("Photo", fontWeight = FontWeight.SemiBold)
            // Photos are stored on the NAS: greyed out offline.
            val photoOnline = LocalSyncStatus.current.connected
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.uploading) {
                    Text("Envoi…", modifier = Modifier.padding(end = 8.dp))
                } else {
                    PhotoThumbnail(viewModel.photoUrl(state.photoUrl), size = 64)
                }
                Spacer(Modifier.width(12.dp))
                TextButton(
                    onClick = { capturingPhoto = true },
                    enabled = photoOnline && !state.uploading,
                ) { Text("Caméra") }
                Spacer(Modifier.width(4.dp))
                GalleryPickerButton(
                    onBytes = viewModel::uploadPhoto,
                    enabled = photoOnline && !state.uploading,
                )
                if (!state.photoUrl.isNullOrBlank()) {
                    Spacer(Modifier.width(4.dp))
                    TextButton(
                        onClick = { viewModel.clearPhoto() },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) { Text("Retirer") }
                }
            }
            if (!photoOnline) {
                NasRequiredHint("Hors ligne : les photos sont envoyées au NAS.")
            }

            Spacer(Modifier.padding(8.dp))
        }
    }

    if (showCreateZone) {
        // From the wine form, a new zone is most often the parents' cellar:
        // pre-filled, one tap on "Créer" (everything stays editable).
        CreateZoneDialog(
            knownSites = knownSites,
            initialName = if (knownSites.isEmpty()) "Cave des parents" else "",
            initialSite = knownSites.firstOrNull() ?: Sites.PARENTS_SUGGESTION,
            busy = state.creatingZone,
            onConfirm = { nom, site ->
                viewModel.createZone(nom, site) { showCreateZone = false }
            },
            onDismiss = { showCreateZone = false },
        )
    }

    if (showDiscardConfirm) {
        ConfirmDialog(
            title = "Abandonner la saisie ?",
            message = "Les informations de cette bouteille seront perdues.",
            confirmLabel = "Abandonner",
            dismissLabel = "Continuer",
            destructive = true,
            onConfirm = {
                showDiscardConfirm = false
                onDone()
            },
            onDismiss = { showDiscardConfirm = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EmplacementDropdown(
    items: List<Pair<Long, String>>,
    selectedId: Long?,
    onSelect: (Long?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val current = items.firstOrNull { it.first == selectedId }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
    ) {
        OutlinedTextField(
            value = current?.second ?: "Choisir un emplacement existant",
            onValueChange = {},
            readOnly = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth(),
            label = { Text("Emplacement existant") },
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            items.forEach { (id, name) ->
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = { onSelect(id); expanded = false },
                )
            }
        }
    }
}
