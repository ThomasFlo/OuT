package com.homestock.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.data.local.ZoneEntity
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.remote.dto.CategoryDto
import com.homestock.domain.model.Sites
import com.homestock.domain.model.ThemeMode
import com.homestock.ui.components.ExpandableSectionHeader
import com.homestock.ui.components.LocalSyncStatus
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.ReorderableColumn
import com.homestock.ui.components.SitePicker
import com.homestock.ui.components.SyncBanner
import com.homestock.ui.components.ZONE_COLORS
import com.homestock.ui.components.ZoneIcons
import com.homestock.ui.components.needsNotificationPermission
import com.homestock.ui.components.parseColor
import com.homestock.ui.components.zoneColorLabel
import com.homestock.ui.feedback.LocalUiMessages
import com.homestock.ui.theme.supportsDynamicColor
import com.homestock.update.UpdateCard
import com.homestock.update.UpdateViewModel
import com.homestock.update.VersionSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Réglages. Everyday items first (mise à jour, profil, apparence,
 * notifications, voix, zones, catégories, aide, version); the technical ones
 * (adresse du NAS, mode debug, export / import) sit in a collapsed
 * « Avancé » section at the bottom.
 *
 * @param updateViewModel the activity-scoped one (see HomeStockRoot), so the
 *   card here and the badge on the tab show the same state.
 * @param onReplayOnboarding « Revoir la présentation »: the 3 intro screens.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    updateViewModel: UpdateViewModel,
    onReplayOnboarding: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val zones by viewModel.zones.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val testResult by viewModel.testResult.collectAsStateWithLifecycle()
    val testing by viewModel.testing.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val connected = LocalSyncStatus.current.connected
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiMessages = LocalUiMessages.current

    // Android 13+: notifications need a runtime permission. Re-checked on
    // every resume so coming back from the system settings updates the hint.
    var notifPermissionMissing by remember { mutableStateOf(needsNotificationPermission(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notifPermissionMissing = needsNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notifPermissionMissing = !granted
        if (granted) {
            viewModel.setNotificationsEnabled(true)
        } else {
            // Without the permission the alerts can't show: keep the switch
            // honest and point to the system settings.
            viewModel.setNotificationsEnabled(false)
            uiMessages.showWithSettingsAction(
                "Notifications refusées : autorisez-les dans les paramètres Android.",
            )
        }
    }
    fun requestNotificationPermission() {
        notifPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    val current = settings ?: return
    var host by remember(current.nasHost) { mutableStateOf(current.nasHost) }
    var port by remember(current.nasPort) { mutableStateOf(current.nasPort.toString()) }
    var newZone by remember { mutableStateOf("") }
    var newZoneSite by remember { mutableStateOf<String?>(null) }
    var editingZone by remember { mutableStateOf<ZoneEntity?>(null) }
    var confirmDeleteZone by remember { mutableStateOf<ZoneEntity?>(null) }
    var newCategory by remember { mutableStateOf("") }
    var editingCategory by remember { mutableStateOf<CategoryDto?>(null) }
    var confirmDeleteCategory by remember { mutableStateOf<CategoryDto?>(null) }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(message) {
        message?.let {
            uiMessages.show(it)
            viewModel.clearMessage()
        }
    }

    // Export: write the JSON dump to a user-chosen file.
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) scope.launch {
            try {
                val json = viewModel.exportJson()
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: throw java.io.IOException("Impossible d'ouvrir le fichier choisi")
                    stream.use { it.write(json.toByteArray()) }
                }
                uiMessages.show("Export terminé")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiMessages.show(
                    "Échec de l'export : ${apiErrorMessage(e) ?: "erreur inconnue"}",
                    long = true,
                )
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.use { it.readText() }
                }
                if (text.isNullOrBlank()) {
                    uiMessages.show("Fichier vide ou illisible")
                } else {
                    viewModel.importJson(text)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiMessages.show(
                    "Lecture du fichier impossible : ${e.message ?: "erreur inconnue"}",
                    long = true,
                )
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
    // Header and offline banner stay put; the settings scroll below them.
    Text(
        "Réglages",
        style = MaterialTheme.typography.headlineMedium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .semantics { heading() },
    )
    SyncBanner(LocalSyncStatus.current)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // « Installer la mise à jour (version X) » when the NAS has one.
        UpdateCard(updateViewModel)

        SettingsSectionTitle("Profil courant")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(current.user1, current.user2).filter { it.isNotBlank() }.forEach { name ->
                if (current.currentUser == name) {
                    Button(onClick = { viewModel.setCurrentUser(name) }) { Text(name) }
                } else {
                    OutlinedButton(onClick = { viewModel.setCurrentUser(name) }) { Text(name) }
                }
            }
        }

        HorizontalDivider()
        SettingsSectionTitle("Apparence")
        ThemeModeSelector(selected = current.themeMode, onSelect = viewModel::setThemeMode)
        SwitchRow(
            title = "Couleurs du téléphone (Material You)",
            subtitle = if (supportsDynamicColor) {
                "Reprend les couleurs de votre fond d'écran."
            } else {
                "Disponible à partir d'Android 12."
            },
            checked = current.dynamicColor && supportsDynamicColor,
            enabled = supportsDynamicColor,
            onCheckedChange = viewModel::setDynamicColor,
        )

        HorizontalDivider()
        SettingsSectionTitle("Notifications")
        SwitchRow(
            title = "Notifications d'expiration",
            subtitle = "Prévient quand un produit arrive à sa date limite.",
            checked = current.notificationsEnabled,
            onCheckedChange = { enabled ->
                if (enabled && needsNotificationPermission(context)) {
                    // Saved as enabled only once Android grants it.
                    requestNotificationPermission()
                } else {
                    viewModel.setNotificationsEnabled(enabled)
                }
            },
        )
        if (current.notificationsEnabled && notifPermissionMissing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Android bloque les notifications de l'app : les alertes ne s'afficheront pas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { requestNotificationPermission() }) { Text("Autoriser") }
            }
        }

        HorizontalDivider()
        SettingsSectionTitle("Reconnaissance vocale")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("fr-FR" to "Français", "en-US" to "English").forEach { (code, label) ->
                if (current.voiceLanguage == code) {
                    Button(onClick = { viewModel.setVoiceLanguage(code) }) { Text(label) }
                } else {
                    OutlinedButton(onClick = { viewModel.setVoiceLanguage(code) }) { Text(label) }
                }
            }
        }

        HorizontalDivider()
        SettingsSectionTitle("Gestion des zones")
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newZone, onValueChange = { newZone = it },
                label = { Text("Nouvelle zone") }, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    if (newZone.isNotBlank()) {
                        viewModel.addZone(newZone, newZoneSite)
                        newZone = ""
                        newZoneSite = null
                    }
                },
            ) { Text("Ajouter") }
        }
        // Where the new zone is (home by default): only once a name is typed,
        // so the common case stays a single field.
        if (newZone.isNotBlank()) {
            SitePicker(
                site = newZoneSite,
                knownSites = Sites.others(zones.map { it.site }),
                onSiteChange = { newZoneSite = it },
            )
        }
        Text(
            "Touchez une zone pour la renommer ou la supprimer. " +
                "Maintenez l'icône ⋮⋮ pour la réordonner " +
                "(avec TalkBack : actions « Monter » / « Descendre »).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ReorderableColumn(
            items = zones,
            key = { it.id },
            onReorder = { viewModel.reorderZones(it.map(ZoneEntity::id)) },
        ) { zone, dragHandle ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { editingZone = zone }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Decorative for TalkBack: the row offers « Monter » /
                // « Descendre » as custom actions instead.
                Icon(
                    Icons.Filled.DragHandle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = dragHandle.padding(end = 8.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        zone.nom,
                        color = if (zone.actif) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Sites.normalize(zone.site)?.let { site ->
                        Text(
                            site,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
                Text("${zone.nbObjets}")
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = { editingZone = zone }) {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = "Modifier ${zone.nom}",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Switch(
                    checked = zone.actif,
                    onCheckedChange = { viewModel.toggleZone(zone) },
                    modifier = Modifier.semantics { contentDescription = "Zone ${zone.nom} active" },
                )
            }
        }

        HorizontalDivider()
        SettingsSectionTitle("Gestion des catégories")
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newCategory, onValueChange = { newCategory = it },
                label = { Text("Nouvelle catégorie") }, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    if (newCategory.isNotBlank()) { viewModel.addCategory(newCategory); newCategory = "" }
                },
            ) { Text("Ajouter") }
        }
        Text(
            "Touchez une catégorie pour la renommer ou la supprimer. " +
                "Maintenez l'icône ⋮⋮ pour la réordonner. " +
                "Les catégories système (🔒) ne sont pas modifiables.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ReorderableColumn(
            items = categories,
            key = { it.id },
            onReorder = { viewModel.reorderCategories(it.map(CategoryDto::id)) },
        ) { category, dragHandle ->
            val editable = !category.protegee
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (editable) Modifier.clickable { editingCategory = category }
                        // One TalkBack node (name + « Monter » / « Descendre »)
                        // even when the row itself is not clickable.
                        else Modifier.semantics(mergeDescendants = true) {},
                    )
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.DragHandle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = dragHandle.padding(end = 8.dp),
                )
                Text(
                    if (category.protegee) "${category.nom}  🔒" else category.nom,
                    Modifier.weight(1f),
                )
                Text("${category.nbObjets}")
                Spacer(Modifier.width(8.dp))
                if (editable) {
                    IconButton(onClick = { editingCategory = category }) {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = "Modifier ${category.nom}",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }

        HorizontalDivider()
        SettingsSectionTitle("Aide")
        OutlinedButton(onClick = onReplayOnboarding) {
            Icon(Icons.Filled.Slideshow, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Revoir la présentation")
        }

        HorizontalDivider()
        SettingsSectionTitle("Version")
        VersionSection(updateViewModel)

        HorizontalDivider()
        ExpandableSectionHeader(
            title = "Avancé",
            expanded = advancedOpen,
            onToggle = { advancedOpen = !advancedOpen },
        )
        if (advancedOpen) {
            Text("Serveur NAS", fontWeight = FontWeight.SemiBold)
            Text(
                "Adresse utilisée : ${viewModel.nasAddress()}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = host, onValueChange = { host = it },
                label = { Text("Adresse du NAS (ex. 192.168.1.3)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = port, onValueChange = { port = it.filter(Char::isDigit) },
                label = { Text("Port") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(onClick = {
                    viewModel.saveNas(host, port.toIntOrNull() ?: 8080)
                }) { Text("Enregistrer") }
                OutlinedButton(onClick = viewModel::testConnection, enabled = !testing) {
                    if (testing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (testing) "Test en cours…" else "Tester la connexion")
                }
            }
            if (!testing) {
                testResult?.let { ok ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                    ) {
                        Icon(
                            if (ok) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (ok) "Connexion au NAS réussie." else "NAS injoignable à cette adresse.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            SwitchRow(
                title = "Mode debug",
                subtitle = "Affiche les scores de recherche.",
                checked = current.debugMode,
                onCheckedChange = viewModel::setDebugMode,
            )

            Text("Sauvegarde", fontWeight = FontWeight.SemiBold)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // Both run on the NAS: greyed out offline, with the reason.
                OutlinedButton(
                    onClick = { exportLauncher.launch("ouT-export.json") },
                    enabled = connected,
                ) { Text("Exporter (JSON)") }
                OutlinedButton(
                    onClick = { importLauncher.launch("application/json") },
                    enabled = connected,
                ) { Text("Importer (JSON)") }
            }
            if (!connected) {
                NasRequiredHint("Hors ligne : l'export et l'import passent par le NAS.")
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    }

    editingZone?.let { zone ->
        var editedName by remember(zone.id) { mutableStateOf(zone.nom) }
        var editedIcon by remember(zone.id) { mutableStateOf(zone.icone) }
        var editedColor by remember(zone.id) { mutableStateOf(zone.couleur) }
        var editedSite by remember(zone.id) { mutableStateOf(zone.site) }
        AlertDialog(
            onDismissRequest = { editingZone = null },
            title = { Text("Zone : ${zone.nom}") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    OutlinedTextField(
                        value = editedName,
                        onValueChange = { editedName = it },
                        label = { Text("Nom de la zone") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SitePicker(
                        site = editedSite,
                        knownSites = Sites.others(zones.map { it.site }),
                        onSiteChange = { editedSite = it },
                    )
                    ZoneAppearancePicker(
                        selectedIcon = editedIcon,
                        selectedColor = editedColor,
                        onIconSelected = { editedIcon = it },
                        onColorSelected = { editedColor = it },
                    )
                    Text(
                        "${zone.nbObjets} objet${if (zone.nbObjets > 1) "s" else ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.updateZoneDetails(
                            zone, editedName, editedIcon, editedColor, editedSite,
                        )
                        editingZone = null
                    },
                ) { Text("Enregistrer") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            confirmDeleteZone = zone
                            editingZone = null
                        },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) { Text("Supprimer") }
                    TextButton(onClick = { editingZone = null }) { Text("Annuler") }
                }
            },
        )
    }

    confirmDeleteZone?.let { zone ->
        DeleteZoneDialog(
            zone = zone,
            otherZones = zones.filter { it.id != zone.id },
            loadEmpCount = { viewModel.emplacementsCount(zone.id) },
            onDeleteEmpty = {
                viewModel.deleteZone(zone)
                confirmDeleteZone = null
            },
            onMigrateAndDelete = { targetId ->
                viewModel.migrateAndDeleteZone(zone, targetId)
                confirmDeleteZone = null
            },
            onDismiss = { confirmDeleteZone = null },
        )
    }

    editingCategory?.let { category ->
        var editedName by remember(category.id) { mutableStateOf(category.nom) }
        AlertDialog(
            onDismissRequest = { editingCategory = null },
            title = { Text(category.nom) },
            text = {
                OutlinedTextField(
                    value = editedName,
                    onValueChange = { editedName = it },
                    label = { Text("Nom de la catégorie") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.renameCategory(category, editedName)
                    editingCategory = null
                }) { Text("Enregistrer") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            confirmDeleteCategory = category
                            editingCategory = null
                        },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) { Text("Supprimer") }
                    TextButton(onClick = { editingCategory = null }) { Text("Annuler") }
                }
            },
        )
    }

    confirmDeleteCategory?.let { category ->
        DeleteCategoryDialog(
            category = category,
            otherCategories = categories.filter { it.id != category.id },
            onDeleteEmpty = {
                viewModel.deleteCategory(category)
                confirmDeleteCategory = null
            },
            onMigrateAndDelete = { targetId ->
                viewModel.migrateAndDeleteCategory(category, targetId)
                confirmDeleteCategory = null
            },
            onDismiss = { confirmDeleteCategory = null },
        )
    }
}

/**
 * Confirmation dialog for deleting a category.
 *
 * Categories carry their object count in the DTO (no extra lookup needed).
 * Empty category → simple destructive confirmation. Non-empty → forces the
 * user to pick a target category onto which the objects are reassigned
 * before the source is removed.
 */
@Composable
private fun DeleteCategoryDialog(
    category: CategoryDto,
    otherCategories: List<CategoryDto>,
    onDeleteEmpty: () -> Unit,
    onMigrateAndDelete: (targetId: Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var targetId by remember(category.id) { mutableStateOf<Long?>(null) }
    val count = category.nbObjets

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Supprimer « ${category.nom} » ?") },
        text = {
            when {
                count == 0 -> Text("Cette catégorie est vide. La suppression est définitive.")
                otherCategories.isEmpty() -> Text(
                    "Cette catégorie contient $count objet${if (count > 1) "s" else ""}, " +
                        "mais aucune autre catégorie n'existe pour les accueillir.",
                    color = MaterialTheme.colorScheme.error,
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Cette catégorie contient $count objet${if (count > 1) "s" else ""}. " +
                            "Choisissez la catégorie qui les accueillera :",
                    )
                    otherCategories.forEach { candidate ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { targetId = candidate.id },
                        ) {
                            RadioButton(
                                selected = targetId == candidate.id,
                                onClick = { targetId = candidate.id },
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(candidate.nom)
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                count == 0 -> TextButton(
                    onClick = onDeleteEmpty,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("Supprimer") }
                else -> TextButton(
                    enabled = targetId != null,
                    onClick = { targetId?.let(onMigrateAndDelete) },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("Réaffecter et supprimer") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Annuler") }
        },
    )
}

/**
 * Confirmation dialog for deleting a zone.
 *
 * When the source zone is empty, it acts as a regular destructive confirmation.
 * When the source zone contains emplacements, the user MUST pick a target zone
 * onto which the emplacements are migrated before the source is deleted —
 * the server refuses a destructive delete on a non-empty zone, so this UI is
 * the only safe path.
 */
@Composable
private fun DeleteZoneDialog(
    zone: ZoneEntity,
    otherZones: List<ZoneEntity>,
    loadEmpCount: suspend () -> Int,
    onDeleteEmpty: () -> Unit,
    onMigrateAndDelete: (targetId: Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var empCount by remember(zone.id) { mutableStateOf<Int?>(null) }
    var targetId by remember(zone.id) { mutableStateOf<Long?>(null) }

    LaunchedEffect(zone.id) {
        empCount = runCatching { loadEmpCount() }.getOrDefault(0)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Supprimer « ${zone.nom} » ?") },
        text = {
            val count = empCount
            when {
                count == null -> Text("Analyse du contenu…")
                count == 0 -> Text("Cette zone est vide. La suppression est définitive.")
                otherZones.isEmpty() -> Text(
                    "Cette zone contient $count emplacement${if (count > 1) "s" else ""}, " +
                        "mais aucune autre zone n'existe pour les accueillir. " +
                        "Créez d'abord une nouvelle zone.",
                    color = MaterialTheme.colorScheme.error,
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Cette zone contient $count emplacement${if (count > 1) "s" else ""} " +
                            "et ${zone.nbObjets} objet${if (zone.nbObjets > 1) "s" else ""}. " +
                            "Choisissez la zone qui les accueillera :",
                    )
                    otherZones.forEach { candidate ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { targetId = candidate.id },
                        ) {
                            RadioButton(
                                selected = targetId == candidate.id,
                                onClick = { targetId = candidate.id },
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(candidate.nom)
                        }
                    }
                }
            }
        },
        confirmButton = {
            val count = empCount
            when {
                count == null -> TextButton(onClick = onDismiss) { Text("Annuler") }
                count == 0 -> TextButton(
                    onClick = onDeleteEmpty,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("Supprimer") }
                else -> TextButton(
                    enabled = targetId != null,
                    onClick = { targetId?.let(onMigrateAndDelete) },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("Déplacer et supprimer") }
            }
        },
        dismissButton = {
            if (empCount != null) TextButton(onClick = onDismiss) { Text("Annuler") }
        },
    )
}

/** Title of a Paramètres section, announced as a heading by TalkBack. */
@Composable
private fun SettingsSectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { heading() },
    )
}

/**
 * A label (and optional explanation) with a switch; the whole row is the
 * touch target and TalkBack reads it as one switch.
 */
@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .padding(vertical = 4.dp),
        ) {
            Text(
                title,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            subtitle?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Système / Clair / Sombre, as radio rows (each one a 48 dp target). */
@Composable
private fun ThemeModeSelector(selected: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    Column(Modifier.selectableGroup()) {
        ThemeMode.entries.forEach { mode ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(
                        selected = mode == selected,
                        role = Role.RadioButton,
                        onClick = { onSelect(mode) },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = mode == selected, onClick = null)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(mode.label)
                    if (mode == ThemeMode.SYSTEM) {
                        Text(
                            "Suit le réglage clair / sombre du téléphone.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Icon + colour picker for a zone, used inside the edit dialog. A live preview
 * (the chosen icon on the chosen colour) sits above two wrapping rows of
 * choices.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZoneAppearancePicker(
    selectedIcon: String,
    selectedColor: String,
    onIconSelected: (String) -> Unit,
    onColorSelected: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(parseColor(selectedColor)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    ZoneIcons.vectorFor(selectedIcon),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Text("Aperçu", style = MaterialTheme.typography.bodyMedium)
        }

        Text("Icône", style = MaterialTheme.typography.labelMedium)
        FlowRow {
            ZoneIcons.CATALOG.forEach { item ->
                val selected = item.key == selectedIcon
                // 48 dp touch target around a 40 dp visual circle.
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable { onIconSelected(item.key) }
                        .semantics {
                            role = Role.RadioButton
                            this.selected = selected
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                if (selected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            item.vector,
                            contentDescription = item.label,
                            tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }

        Text("Couleur", style = MaterialTheme.typography.labelMedium)
        FlowRow {
            ZONE_COLORS.forEach { hex ->
                val selected = hex.equals(selectedColor, ignoreCase = true)
                val label = zoneColorLabel(hex)
                // 48 dp touch target around a 36 dp swatch; the selected one
                // gets a ring AND a check mark (not colour alone).
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClickLabel = "Choisir $label") { onColorSelected(hex) }
                        .semantics {
                            contentDescription = "Couleur $label"
                            role = Role.RadioButton
                            this.selected = selected
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(parseColor(hex))
                            .then(
                                if (selected) Modifier.border(
                                    3.dp,
                                    MaterialTheme.colorScheme.onSurface,
                                    CircleShape,
                                ) else Modifier,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            // Dark tick on light swatches, white on dark ones.
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                tint = if (parseColor(hex).luminance() > 0.5f) Color.Black else Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
