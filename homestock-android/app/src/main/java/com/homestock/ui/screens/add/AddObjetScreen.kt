package com.homestock.ui.screens.add

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.homestock.domain.model.Categories
import com.homestock.ui.components.CameraCapture
import com.homestock.ui.components.ConfirmDialog
import com.homestock.ui.components.EmplacementField
import com.homestock.ui.components.EmplacementPickerSheet
import com.homestock.ui.components.ExpandableSectionHeader
import com.homestock.ui.components.rememberConfirmHaptic
import com.homestock.ui.feedback.LocalUiMessages

/**
 * Add / edit an objet on ONE scrollable page (B3):
 *  - photo, name (with similar objets, non-blocking), quantity;
 *  - « Où ? »: emplacement picker sheet (recent first, zones, search,
 *    « + Nouvel emplacement »);
 *  - « Plus de détails » (collapsed): catégorie, description, péremption,
 *    sous-catégorie / état / unité, photo of the emplacement.
 * Save is enabled once name + place are set (the missing part is said under
 * the buttons). In add mode « Enregistrer et ajouter un autre » keeps the
 * place and the category for the next one.
 *
 * @param onDone close the screen (back, after a save).
 * @param onDeleted called after the edited object was deleted; defaults to
 *   [onDone] but the nav graph pops the (now stale) fiche underneath too.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun AddObjetScreen(
    onDone: () -> Unit,
    onDeleted: () -> Unit = onDone,
    viewModel: AddObjetViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val place by viewModel.place.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val categoriesList by viewModel.categories.collectAsStateWithLifecycle()
    val categories = categoriesList.ifEmpty { Categories.ALL }
    val uiMessages = LocalUiMessages.current
    var cameraTarget by remember { mutableStateOf<PhotoTarget?>(null) }
    val cameraPermission = rememberPermissionState(android.Manifest.permission.CAMERA) { granted ->
        if (!granted) {
            // Reset, otherwise cameraTarget stays set and the next tap on
            // "Caméra" no longer triggers anything.
            cameraTarget = null
            uiMessages.showWithSettingsAction("Autorisez la caméra pour prendre une photo.")
        }
    }
    val confirmHaptic = rememberConfirmHaptic()
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    // « Plus de détails »: open by default when editing an objet that has some.
    var detailsOpen by rememberSaveable { mutableStateOf(false) }
    var detailsInitialized by rememberSaveable { mutableStateOf(false) }
    // Inline validation: the name turns red once the user has left it empty
    // (typed then erased, or left the field) — not on a fresh form.
    var nomTouched by rememberSaveable(state.resetCount) { mutableStateOf(false) }
    var nomHadFocus by remember(state.resetCount) { mutableStateOf(false) }
    var placeTouched by rememberSaveable(state.resetCount) { mutableStateOf(false) }
    val nomFocus = remember { FocusRequester() }

    LaunchedEffect(state.loading, state.isEditing) {
        if (!detailsInitialized && !state.loading) {
            detailsInitialized = true
            detailsOpen = state.isEditing && (
                state.notes.isNotBlank() || state.dateExpiration != null ||
                    state.sousCategorie.isNotBlank() || state.etat != null || state.unite.isNotBlank()
                )
        }
    }

    // « Enregistrer et ajouter un autre »: straight back to the name.
    LaunchedEffect(state.resetCount) {
        if (state.resetCount > 0) runCatching { nomFocus.requestFocus() }
    }

    // Same logic for the system back gesture and the top-bar arrow:
    // camera → close it; something typed → ask before dropping it.
    fun requestBack() {
        when {
            cameraTarget != null -> cameraTarget = null
            viewModel.hasUnsavedChanges() -> showDiscardConfirm = true
            else -> onDone()
        }
    }

    BackHandler { requestBack() }

    LaunchedEffect(cameraTarget) {
        if (cameraTarget != null && !cameraPermission.status.isGranted) {
            cameraPermission.launchPermissionRequest()
        }
    }

    val target = cameraTarget
    if (target != null && cameraPermission.status.isGranted) {
        CameraCapture(
            onCaptured = { bytes ->
                when (target) {
                    PhotoTarget.OBJET -> viewModel.uploadObjetPhoto(bytes)
                    PhotoTarget.EMPLACEMENT -> viewModel.uploadEmplacementPhoto(bytes)
                }
                cameraTarget = null
            },
            onClose = { cameraTarget = null },
        )
        return
    }

    fun save(addAnother: Boolean) {
        viewModel.save(addAnother) {
            confirmHaptic()
            onDone()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (state.isEditing) "Modifier l'objet" else "Ajouter un objet",
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
                actions = {
                    if (state.isEditing && !state.loading) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Plus d'options")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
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
                                        confirmHaptic()
                                        // « Annuler » in the snackbar brings it back.
                                        viewModel.delete(onDeleted)
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            SaveBar(
                state = state,
                onSave = { save(addAnother = false) },
                onSaveAndAddAnother = { save(addAnother = true) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            if (state.loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                state.error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                // ----- Top: photo, name, quantity -----
                ObjetPhotoSection(
                    url = viewModel.photoUrl(state.photoObjetUrl),
                    uploading = state.uploading == PhotoTarget.OBJET,
                    busy = state.isUploading,
                    onCamera = { cameraTarget = PhotoTarget.OBJET },
                    onGalleryBytes = viewModel::uploadObjetPhoto,
                    onRemove = viewModel::clearObjetPhoto,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val nomError = nomTouched && state.nom.isBlank()
                    OutlinedTextField(
                        value = state.nom,
                        onValueChange = { v ->
                            if (v.isBlank() && state.nom.isNotBlank()) nomTouched = true
                            viewModel.update { it.copy(nom = v) }
                        },
                        label = { Text("Nom de l'objet *") },
                        placeholder = { Text("ex. Tournevis cruciforme") },
                        singleLine = true,
                        isError = nomError,
                        supportingText = if (nomError) {
                            { Text("Le nom est requis.") }
                        } else {
                            null
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(nomFocus)
                            .onFocusChanged { f ->
                                if (f.isFocused) {
                                    nomHadFocus = true
                                } else if (nomHadFocus) {
                                    nomTouched = true
                                }
                            },
                    )
                    if (!state.isEditing) {
                        SimilarObjetsRow(suggestions = suggestions, onPick = viewModel::applySuggestion)
                    }
                }
                // Wines count bottles (« Cave à vins » below), not a quantity.
                val isWine = state.categorie == Categories.WINE
                if (!isWine) {
                    QuantityStepper(
                        value = state.quantite,
                        onStep = viewModel::stepQuantity,
                        onValueChange = { v -> viewModel.update { it.copy(quantite = v) } },
                    )
                }

                // ----- « Où ? » -----
                val placeError = placeTouched && !state.hasPlace
                EmplacementField(
                    place = place,
                    onClick = {
                        placeTouched = true
                        showPicker = true
                    },
                    isError = placeError,
                    supportingText = if (placeError) "Choisissez où le ranger." else null,
                    enabled = !state.loading,
                )

                if (isWine) {
                    WineFields(state = state, onUpdate = viewModel::update)
                }

                // ----- « Plus de détails » -----
                Column {
                    HorizontalDivider()
                    ExpandableSectionHeader(
                        title = "Plus de détails",
                        expanded = detailsOpen,
                        onToggle = { detailsOpen = !detailsOpen },
                    )
                    if (detailsOpen) {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            DetailsFields(
                                state = state,
                                categories = categories,
                                onUpdate = viewModel::update,
                            )
                            val placeNow = place
                            EmplacementPhotoSection(
                                emplacementNom = placeNow?.takeIf { it.isComplete }?.emplacementNom,
                                emplacementHasPhoto = !placeNow?.emplacementPhotoUrl.isNullOrBlank(),
                                photoUrl = viewModel.photoUrl(state.photoEmplacementUrl),
                                uploading = state.uploading == PhotoTarget.EMPLACEMENT,
                                busy = state.isUploading,
                                onCamera = { cameraTarget = PhotoTarget.EMPLACEMENT },
                                onGalleryBytes = viewModel::uploadEmplacementPhoto,
                                onRemove = viewModel::clearEmplacementPhoto,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    if (showPicker) {
        EmplacementPickerSheet(
            onDismiss = { showPicker = false },
            onPick = viewModel::selectPlace,
            selectedEmplacementId = state.emplacementId,
            initialZoneId = state.zoneId,
        )
    }

    if (showDiscardConfirm) {
        ConfirmDialog(
            title = if (state.isEditing) "Abandonner les modifications ?" else "Abandonner la saisie ?",
            message = "Ce que vous avez saisi sera perdu.",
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

/**
 * « Enregistrer » (+ « Enregistrer et ajouter un autre » when adding), with
 * what is still missing said right above. Rides above the keyboard.
 */
@Composable
private fun SaveBar(
    state: AddFormState,
    onSave: () -> Unit,
    onSaveAndAddAnother: () -> Unit,
) {
    Surface(tonalElevation = 3.dp) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val hint = when {
                state.loading -> null
                state.isUploading -> "Patientez : la photo est en cours d'envoi."
                else -> state.missingHint
            }
            if (hint != null) {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Button(
                onClick = onSave,
                // No save while a photo is still uploading: its URL would not
                // be part of the saved object.
                enabled = state.canSave,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    when {
                        state.saving -> "Enregistrement…"
                        state.isUploading -> "Envoi de la photo…"
                        else -> "Enregistrer"
                    },
                )
            }
            if (!state.isEditing) {
                OutlinedButton(
                    onClick = onSaveAndAddAnother,
                    enabled = state.canSave,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Enregistrer et ajouter un autre") }
            }
        }
    }
}
