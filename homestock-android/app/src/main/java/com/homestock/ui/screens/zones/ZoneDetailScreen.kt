package com.homestock.ui.screens.zones

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.homestock.data.local.EmplacementEntity
import com.homestock.ui.components.CameraCapture
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.ObjetResultCard
import com.homestock.ui.components.PhotoThumbnail
import com.homestock.ui.components.SiteBadge
import com.homestock.ui.feedback.LocalUiMessages
import com.homestock.util.matchesAllTerms

/**
 * One zone: each emplacement listed once (photo, name, objet count, ⋮ for
 * Modifier / Supprimer), its objets right under it (no « Zone ›
 * Emplacement » repeated on every card). A tap on an emplacement opens its
 * own screen. One FAB, « Ajouter ici » (this zone prefilled); « Nouvel
 * emplacement » sits in the top bar (needs the NAS).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun ZoneDetailScreen(
    onBack: () -> Unit,
    onObjet: (Long) -> Unit,
    onEmplacement: (Long) -> Unit = {},
    onAddHere: (zoneId: Long, emplacementId: Long?) -> Unit = { _, _ -> },
    connected: Boolean = true,
    viewModel: ZoneDetailViewModel = hiltViewModel(),
) {
    val zone by viewModel.zone.collectAsStateWithLifecycle()
    val objets by viewModel.objets.collectAsStateWithLifecycle()
    val emplacements by viewModel.emplacements.collectAsStateWithLifecycle()
    val draft by viewModel.editor.draft.collectAsStateWithLifecycle()
    val uiMessages = LocalUiMessages.current

    var categoryFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var deletingEmpId by rememberSaveable { mutableStateOf<Long?>(null) }
    var capturingPhoto by remember { mutableStateOf(false) }
    val cameraPermission = rememberPermissionState(android.Manifest.permission.CAMERA) { granted ->
        if (!granted) {
            // Reset so the "Caméra" button of the dialog works again.
            capturingPhoto = false
            uiMessages.showWithSettingsAction("Autorisez la caméra pour photographier l'emplacement.")
        }
    }

    // Back while the camera overlay is open closes it (back to the dialog).
    BackHandler(enabled = capturingPhoto) { capturingPhoto = false }

    LaunchedEffect(capturingPhoto) {
        if (capturingPhoto && !cameraPermission.status.isGranted) {
            cameraPermission.launchPermissionRequest()
        }
    }

    // Full-screen camera, from "Caméra" inside the emplacement dialog. The
    // bytes go to the draft, then back to the dialog.
    if (capturingPhoto && cameraPermission.status.isGranted) {
        CameraCapture(
            onCaptured = { bytes ->
                viewModel.editor.uploadDraftPhoto(bytes)
                capturingPhoto = false
            },
            onClose = { capturingPhoto = false },
        )
        return
    }

    val categories = remember(objets) { objets.map { it.categorie }.distinct().sorted() }
    val filtering = searchQuery.isNotBlank() || categoryFilter != null
    val filtered = objets.filter { o ->
        (categoryFilter == null || o.categorie == categoryFilter) &&
            (searchQuery.isBlank() || matchesAllTerms(
                listOfNotNull(o.nom, o.sousCategorie, o.notes).joinToString(" "),
                searchQuery,
            ))
    }
    val filteredByEmp = filtered.groupBy { it.emplacementId }
    val countByEmp = objets.groupingBy { it.emplacementId }.eachCount()
    val knownEmpIds = emplacements.map { it.id }.toSet()
    val orphans = filtered.filter { it.emplacementId !in knownEmpIds }
    val zoneNom = zone?.nom ?: "Zone"

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        zoneNom,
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
                    // « + Emplacement »: created on the NAS, so greyed out
                    // offline (the hint under the bar says why). TalkBack
                    // hears the full « Nouvel emplacement ».
                    TextButton(
                        onClick = { viewModel.editor.startCreate(viewModel.zoneId) },
                        enabled = connected,
                        modifier = Modifier.semantics { contentDescription = "Nouvel emplacement" },
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Emplacement", Modifier.clearAndSetSemantics {})
                    }
                },
            )
        },
        floatingActionButton = {
            // The one add button: an objet in this zone (emplacement chosen
            // in the form, where a new one can also be created).
            ExtendedFloatingActionButton(
                onClick = { onAddHere(viewModel.zoneId, null) },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("Ajouter ici") },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(padding),
            // Room for the FAB below the last card.
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            zone?.site?.let { site ->
                item(key = "site") {
                    SiteBadge(site, Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp))
                }
            }
            if (!connected) {
                item(key = "offline") {
                    NasRequiredHint(
                        "Hors ligne : créer ou modifier un emplacement a besoin du NAS.",
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            if (objets.isNotEmpty()) {
                item(key = "search") {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        placeholder = { Text("Rechercher dans cette zone…") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Effacer la recherche")
                                }
                            }
                        },
                        singleLine = true,
                    )
                }
            }
            if (categories.size > 1) {
                item(key = "categories") {
                    Row(
                        Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = categoryFilter == null,
                            onClick = { categoryFilter = null },
                            label = { Text("Tout") },
                        )
                        categories.forEach { cat ->
                            FilterChip(
                                selected = categoryFilter == cat,
                                onClick = { categoryFilter = if (categoryFilter == cat) null else cat },
                                label = { Text(cat) },
                            )
                        }
                    }
                }
            }

            if (emplacements.isEmpty()) {
                item(key = "no-emplacement") {
                    EmptyZoneContent(
                        connected = connected,
                        onCreate = { viewModel.editor.startCreate(viewModel.zoneId) },
                    )
                }
            }

            // Each emplacement once, its objets under it.
            var first = true
            emplacements.forEach { emp ->
                val empObjets = filteredByEmp[emp.id].orEmpty()
                // While searching, only the emplacements with a match.
                if (filtering && empObjets.isEmpty()) return@forEach
                val showDivider = !first
                first = false
                item(key = "emp-${emp.id}") {
                    EmplacementRow(
                        emp = emp,
                        photoUrl = viewModel.photoUrl(emp.photoUrl),
                        count = countByEmp[emp.id] ?: 0,
                        showDivider = showDivider,
                        onClick = { onEmplacement(emp.id) },
                        onEdit = { viewModel.editor.startEdit(emp) },
                        onDelete = { deletingEmpId = emp.id },
                    )
                }
                items(empObjets, key = { "obj-${it.localId}" }) { o ->
                    ObjetResultCard(
                        nom = o.nom, categorie = o.categorie,
                        zoneNom = zoneNom, emplacementNom = emp.nomEmplacement,
                        photoUrl = viewModel.photoUrl(o.photoUrl),
                        quantite = o.quantite, unite = o.unite, etat = o.etat,
                        dateExpiration = o.dateExpiration,
                        // The emplacement is the group's title: no repeat,
                        // and the objet's own photo rather than the shelf.
                        showLocation = false,
                        onClick = { onObjet(o.localId) },
                    )
                }
            }
            // Objets whose emplacement is not synced yet (rare): still shown.
            if (orphans.isNotEmpty()) {
                item(key = "orphans") {
                    Text(
                        "Autres objets",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .semantics { heading() },
                    )
                }
                items(orphans, key = { "orphan-${it.localId}" }) { o ->
                    ObjetResultCard(
                        nom = o.nom, categorie = o.categorie,
                        zoneNom = zoneNom, emplacementNom = null,
                        photoUrl = viewModel.photoUrl(o.photoUrl),
                        quantite = o.quantite, unite = o.unite, etat = o.etat,
                        dateExpiration = o.dateExpiration,
                        showLocation = false,
                        onClick = { onObjet(o.localId) },
                    )
                }
            }
            if (filtering && filtered.isEmpty()) {
                item(key = "no-match") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            "Aucun objet ne correspond dans cette zone.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        TextButton(onClick = {
                            searchQuery = ""
                            categoryFilter = null
                        }) { Text("Tout afficher") }
                    }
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
            onTakePhoto = { capturingPhoto = true },
            onGalleryBytes = { bytes -> viewModel.editor.uploadDraftPhoto(bytes) },
            onRemovePhoto = { viewModel.editor.removeDraftPhoto() },
            onSave = { viewModel.editor.save() },
            connected = connected,
            onDismiss = { viewModel.editor.cancel() },
        )
    }

    deletingEmpId?.let { id ->
        emplacements.firstOrNull { it.id == id }?.let { emp ->
            DeleteEmplacementDialog(
                emp = emp,
                otherEmps = emplacements.filter { it.id != emp.id },
                loadObjetsCount = { viewModel.editor.objetsCount(emp.id) },
                connected = connected,
                onDeleteEmpty = {
                    viewModel.editor.delete(emp)
                    deletingEmpId = null
                },
                onMigrateAndDelete = { targetId ->
                    viewModel.editor.migrateAndDelete(emp, targetId)
                    deletingEmpId = null
                },
                onDismiss = { deletingEmpId = null },
            )
        }
    }
}

/**
 * An emplacement as the title of its group: photo, name, objet count. The
 * row opens the emplacement's screen; ⋮ offers Modifier / Supprimer.
 */
@Composable
private fun EmplacementRow(
    emp: EmplacementEntity,
    photoUrl: String?,
    count: Int,
    showDivider: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        if (showDivider) HorizontalDivider(Modifier.padding(top = 8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .clickable(onClickLabel = "Ouvrir l'emplacement", onClick = onClick)
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EmplacementThumb(photoUrl)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    emp.nomEmplacement,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (count == 0) "Vide" else objetsLabel(count),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "Options de l'emplacement ${emp.nomEmplacement}",
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Modifier") },
                        leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onEdit()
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
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

/** 56 dp photo of the emplacement, or a neutral tile when it has none (names stay aligned). */
@Composable
internal fun EmplacementThumb(photoUrl: String?, size: Int = 56) {
    if (!photoUrl.isNullOrBlank()) {
        // Not enlargeable: the row opens the emplacement, whose screen
        // shows the photo large.
        PhotoThumbnail(photoUrl, size = size, enlargeable = false)
    } else {
        Box(
            Modifier
                .size(size.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Inventory2,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size((size / 2).dp),
            )
        }
    }
}

/** A zone with no emplacement yet: what one is, and how to create it. */
@Composable
private fun EmptyZoneContent(connected: Boolean, onCreate: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Aucun emplacement dans cette zone",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            "Un emplacement, c'est un meuble, une étagère, un carton : " +
                "Établi, Placard du haut, Boîte à outils…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onCreate, enabled = connected) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Nouvel emplacement")
        }
    }
}
