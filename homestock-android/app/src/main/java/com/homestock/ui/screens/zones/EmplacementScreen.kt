package com.homestock.ui.screens.zones

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.ZoneEntity
import com.homestock.ui.components.CameraCapture
import com.homestock.ui.components.FullScreenImageDialog
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.ObjetResultCard
import com.homestock.ui.components.SiteBadge
import com.homestock.ui.components.ZoneDot
import com.homestock.ui.components.placeSummaryOf
import com.homestock.ui.components.rememberGalleryPicker
import com.homestock.ui.feedback.LocalUiMessages

/** What the full-screen camera is taking a photo for. */
private enum class PhotoTarget { NONE, SCREEN, DIALOG }

/**
 * One emplacement: its photo (large, tap to enlarge; camera / gallery when
 * it has none), name, description, « Zone › Emplacement » and the site,
 * then the objets stored there. « Ajouter ici » prefills zone AND
 * emplacement, so several objets can be added in a row. ⋮: Modifier,
 * Supprimer (objets moved to another emplacement first, never lost).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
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
    val uiMessages = LocalUiMessages.current
    val currentOnBack by rememberUpdatedState(onBack)

    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var photoTarget by remember { mutableStateOf(PhotoTarget.NONE) }
    val capturing = photoTarget != PhotoTarget.NONE
    val cameraPermission = rememberPermissionState(android.Manifest.permission.CAMERA) { granted ->
        if (!granted) {
            photoTarget = PhotoTarget.NONE
            uiMessages.showWithSettingsAction("Autorisez la caméra pour photographier l'emplacement.")
        }
    }
    val pickFromGallery = rememberGalleryPicker(onBytes = { bytes -> viewModel.setPhoto(bytes) })

    // Deleted here (or on the other phone): nothing left to show.
    val gone = closed || (state.loaded && state.emplacement == null)
    LaunchedEffect(gone) {
        if (gone) currentOnBack()
    }

    BackHandler(enabled = capturing) { photoTarget = PhotoTarget.NONE }
    LaunchedEffect(capturing) {
        if (capturing && !cameraPermission.status.isGranted) {
            cameraPermission.launchPermissionRequest()
        }
    }
    if (capturing && cameraPermission.status.isGranted) {
        CameraCapture(
            onCaptured = { bytes ->
                when (photoTarget) {
                    PhotoTarget.DIALOG -> viewModel.editor.uploadDraftPhoto(bytes)
                    PhotoTarget.SCREEN -> viewModel.setPhoto(bytes)
                    PhotoTarget.NONE -> Unit
                }
                photoTarget = PhotoTarget.NONE
            },
            onClose = { photoTarget = PhotoTarget.NONE },
        )
        return
    }

    val emp = state.emplacement
    val zone = state.zone
    val objets = state.objets

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        emp?.nomEmplacement.orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
                actions = {
                    if (emp != null) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Options de l'emplacement")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Modifier") },
                                    leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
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
                                        menuOpen = false
                                        confirmDelete = true
                                    },
                                )
                            }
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
        if (emp != null) LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            item(key = "photo") {
                EmplacementPhoto(
                    nom = emp.nomEmplacement,
                    photoUrl = viewModel.photoUrl(emp.photoUrl),
                    uploading = photoUploading,
                    connected = connected,
                    onCamera = { photoTarget = PhotoTarget.SCREEN },
                    onGallery = pickFromGallery,
                )
            }
            item(key = "info") { EmplacementInfo(emp, zone) }
            item(key = "objets-title") {
                Text(
                    if (objets.isEmpty()) "Contenu" else objetsLabel(objets.size),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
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

    draft?.let { d ->
        EmplacementDraftDialog(
            draft = d,
            photoUrl = viewModel.photoUrl(d.photoUrl),
            onNameChange = { name -> viewModel.editor.update { it.copy(nom = name) } },
            onDescriptionChange = { desc -> viewModel.editor.update { it.copy(description = desc) } },
            onTakePhoto = { photoTarget = PhotoTarget.DIALOG },
            onGalleryBytes = { bytes -> viewModel.editor.uploadDraftPhoto(bytes) },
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
    onCamera: () -> Unit,
    onGallery: () -> Unit,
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
                    "Pas encore de photo : elle aide à reconnaître l'endroit d'un coup d'œil.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onCamera, enabled = connected) {
                        Icon(Icons.Filled.PhotoCamera, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Caméra")
                    }
                    Button(onClick = onGallery, enabled = connected) {
                        Text("Galerie")
                    }
                }
                if (!connected) {
                    NasRequiredHint("Hors ligne : ajouter une photo a besoin du NAS.")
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
                    fontWeight = FontWeight.SemiBold,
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
    Column(
        Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Filled.Inventory2,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(40.dp),
        )
        Text(
            "Rien ici pour l'instant",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onAddHere) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Ajouter ici")
        }
    }
}
