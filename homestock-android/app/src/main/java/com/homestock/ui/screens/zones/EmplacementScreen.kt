package com.homestock.ui.screens.zones

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.ZoneEntity
import com.homestock.ui.components.AppTopBar
import com.homestock.ui.components.EmptyState
import com.homestock.ui.components.FullScreenImageDialog
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.ObjetResultCard
import com.homestock.ui.components.OverflowMenu
import com.homestock.ui.components.PhotoCamera
import com.homestock.ui.components.PhotoPickerState
import com.homestock.ui.components.PhotoSourceButtons
import com.homestock.ui.components.RefreshableBox
import com.homestock.ui.components.SiteBadge
import com.homestock.ui.components.ZoneDot
import com.homestock.ui.components.placeSummaryOf
import com.homestock.ui.components.rememberPhotoPicker

/**
 * One emplacement: its photo (large, tap to enlarge; camera / gallery when
 * it has none), name, description, « Zone › Emplacement » and the site,
 * then the objets stored there. « Ajouter ici » prefills zone AND
 * emplacement, so several objets can be added in a row. ⋮: Modifier,
 * Supprimer (objets moved to another emplacement first, never lost).
 */
@Composable
fun EmplacementScreen(
    onBack: () -> Unit,
    onObjet: (Long) -> Unit,
    onAddHere: (zoneId: Long, emplacementId: Long) -> Unit,
    connected: Boolean = true,
    viewModel: EmplacementViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val draft by viewModel.editor.draft.collectAsStateWithLifecycle()
    val photoUploading by viewModel.editor.photoUploading.collectAsStateWithLifecycle()
    val closed by viewModel.closed.collectAsStateWithLifecycle()
    val currentOnBack by rememberUpdatedState(onBack)

    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    // Two photos can be added here: the emplacement's own (no photo yet),
    // and the one of the « Modifier » dialog.
    val screenPhoto = rememberPhotoPicker(
        onPhoto = { bytes -> viewModel.setPhoto(bytes) },
        cameraDeniedMessage = "Autorisez la caméra pour photographier l'emplacement.",
    )
    val draftPhoto = rememberPhotoPicker(
        onPhoto = { bytes -> viewModel.editor.uploadDraftPhoto(bytes) },
        cameraDeniedMessage = "Autorisez la caméra pour photographier l'emplacement.",
    )

    // Deleted here (or on the other phone): nothing left to show.
    val gone = closed || (state.loaded && state.emplacement == null)
    LaunchedEffect(gone) {
        if (gone) currentOnBack()
    }

    // Full-screen camera (back to the screen / the dialog once taken).
    val cameraPicker = when {
        screenPhoto.cameraVisible -> screenPhoto
        draftPhoto.cameraVisible -> draftPhoto
        else -> null
    }
    if (cameraPicker != null) {
        PhotoCamera(cameraPicker)
        return
    }

    val emp = state.emplacement
    val zone = state.zone
    val objets = state.objets

    Scaffold(
        topBar = {
            AppTopBar(
                title = emp?.nomEmplacement.orEmpty(),
                onBack = onBack,
                actions = {
                    if (emp != null) {
                        OverflowMenu(contentDescription = "Options de l'emplacement") { dismiss ->
                            DropdownMenuItem(
                                text = { Text("Modifier") },
                                leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                onClick = {
                                    dismiss()
                                    viewModel.editor.startEdit(emp)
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
                                    dismiss()
                                    confirmDelete = true
                                },
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            // Empty: the « Ajouter ici » of the empty state is the one button.
            if (emp != null && objets.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { onAddHere(emp.zoneId, emp.id) },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Ajouter ici") },
                )
            }
        },
    ) { padding ->
        // Null: Room has not answered yet (or the screen is closing).
        if (emp != null) RefreshableBox(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 96.dp),
            ) {
                item(key = "photo") {
                    EmplacementPhoto(
                        nom = emp.nomEmplacement,
                        photoUrl = viewModel.photoUrl(emp.photoUrl),
                        uploading = photoUploading,
                        connected = connected,
                        picker = screenPhoto,
                    )
                }
                item(key = "info") { EmplacementInfo(emp, zone) }
                item(key = "objets-title") {
                    Text(
                        if (objets.isEmpty()) "Contenu" else objetsLabel(objets.size),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
                            .semantics { heading() },
                    )
                }
                if (objets.isEmpty()) {
                    item(key = "empty") {
                        EmptyEmplacement(onAddHere = { onAddHere(emp.zoneId, emp.id) })
                    }
                }
                items(objets, key = { it.localId }) { o ->
                    ObjetResultCard(
                        nom = o.nom, categorie = o.categorie,
                        zoneNom = zone?.nom, emplacementNom = emp.nomEmplacement,
                        photoUrl = viewModel.photoUrl(o.photoUrl),
                        quantite = o.quantite, unite = o.unite, etat = o.etat,
                        dateExpiration = o.dateExpiration,
                        // We are in the emplacement: no « Zone › Emplacement »
                        // on every card, the objet's own photo.
                        showLocation = false,
                        onClick = { onObjet(o.localId) },
                    )
                }
            }
        }
    }

    draft?.let { d ->
        EmplacementDraftDialog(
            draft = d,
            photoUrl = viewModel.photoUrl(d.photoUrl),
            onNameChange = { name -> viewModel.editor.update { it.copy(nom = name) } },
            onDescriptionChange = { desc -> viewModel.editor.update { it.copy(description = desc) } },
            photoPicker = draftPhoto,
            onRemovePhoto = { viewModel.editor.removeDraftPhoto() },
            onSave = { viewModel.editor.save() },
            connected = connected,
            onDismiss = { viewModel.editor.cancel() },
        )
    }

    if (confirmDelete && emp != null) {
        DeleteEmplacementDialog(
            emp = emp,
            otherEmps = state.siblings,
            loadObjetsCount = { viewModel.editor.objetsCount(emp.id) },
            connected = connected,
            onDeleteEmpty = {
                viewModel.delete(emp)
                confirmDelete = false
            },
            onMigrateAndDelete = { targetId ->
                viewModel.migrateAndDelete(emp, targetId)
                confirmDelete = false
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/**
 * The photo, large: a tap opens it full screen (pinch to zoom). Without
 * one, a tile offering the camera and the gallery (the upload needs the NAS).
 */
@Composable
private fun EmplacementPhoto(
    nom: String,
    photoUrl: String?,
    uploading: Boolean,
    connected: Boolean,
    picker: PhotoPickerState,
) {
    val shape = RoundedCornerShape(16.dp)
    val modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 8.dp)
    if (!photoUrl.isNullOrBlank()) {
        var fullScreen by remember(photoUrl) { mutableStateOf(false) }
        Box(modifier) {
            AsyncImage(
                model = photoUrl,
                contentDescription = "Photo de $nom",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .clip(shape)
                    .clickable(onClickLabel = "Agrandir la photo") { fullScreen = true },
            )
            if (uploading) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
        if (fullScreen) {
            FullScreenImageDialog(
                url = photoUrl,
                contentDescription = "Photo de $nom",
                onDismiss = { fullScreen = false },
            )
        }
        return
    }
    Surface(
        modifier = modifier,
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (uploading) {
                CircularProgressIndicator()
                Text("Envoi de la photo…", style = MaterialTheme.typography.bodyMedium)
            } else {
                Icon(Icons.Filled.AddAPhoto, contentDescription = null, modifier = Modifier.size(40.dp))
                Text(
                    "Pas encore de photo : elle aide à reconnaître l'endroit d'un coup d'œil.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                PhotoSourceButtons(picker, enabled = connected)
                if (!connected) {
                    NasRequiredHint("Hors ligne : ajouter une photo a besoin du NAS.")
                }
            }
        }
    }
}

/**
 * « Zone › Emplacement » with the zone's dot, the site, and the description
 * (the name itself is the top bar's title).
 */
@Composable
private fun EmplacementInfo(emp: EmplacementEntity, zone: ZoneEntity?) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (zone != null) {
            val place = placeSummaryOf(zone, emp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = "Rangé dans " + place.spokenLabel
                },
            ) {
                ZoneDot(zone.couleur, zone.icone, size = 28.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    place.label,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            SiteBadge(zone.site)
        }
        emp.description?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Nothing stored here yet: « Rien ici pour l'instant » + « Ajouter ici ». */
@Composable
private fun EmptyEmplacement(onAddHere: () -> Unit) {
    EmptyState(
        icon = Icons.Filled.Inventory2,
        title = "Rien ici pour l'instant",
        message = "Ajoutez ce qui est rangé ici : vous le retrouverez ensuite d'un mot.",
    ) {
        Button(onClick = onAddHere) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Ajouter ici")
        }
    }
}
