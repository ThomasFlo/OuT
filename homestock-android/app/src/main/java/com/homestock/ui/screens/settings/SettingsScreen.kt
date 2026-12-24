package com.homestock.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.remote.dto.CategoryDto
import com.homestock.domain.model.ThemeMode
import com.homestock.ui.components.AppTopBar
import com.homestock.ui.components.ExpandableSectionHeader
import com.homestock.ui.components.LocalSyncStatus
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.ReorderableColumn
import com.homestock.ui.components.SyncBanner
import com.homestock.ui.components.needsNotificationPermission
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
 * notifications, voix, lien vers les zones, catégories, aide, version); the
 * technical ones (adresse du NAS, mode debug, export / import) sit in a collapsed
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
    /** « Gérer les zones »: the zones are managed in the « Maison » tab. */
    onManageZones: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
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
                "Notifications refusées : autorisez-les dans les paramètres Android.",
            )
        }
    }
    fun requestNotificationPermission() {
        notifPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    val current = settings ?: return
    var host by remember(current.nasHost) { mutableStateOf(current.nasHost) }
    var port by remember(current.nasPort) { mutableStateOf(current.nasPort.toString()) }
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
                    "Échec de l'export : ${apiErrorMessage(e) ?: "erreur inconnue"}",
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
                    "Lecture du fichier impossible : ${e.message ?: "erreur inconnue"}",
                    long = true,
                )
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
    // Top bar and offline banner stay put; the settings scroll below them.
    AppTopBar(title = "Réglages")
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
        ChoiceRow(
            options = listOf(current.user1, current.user2).filter { it.isNotBlank() }.map { it to it },
            selected = current.currentUser,
            onSelect = viewModel::setCurrentUser,
        )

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
                    "Android bloque les notifications de l'app : les alertes ne s'afficheront pas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { requestNotificationPermission() }) { Text("Autoriser") }
            }
        }

        HorizontalDivider()
        SettingsSectionTitle("Reconnaissance vocale")
        ChoiceRow(
            options = listOf("fr-FR" to "Français", "en-US" to "English"),
            selected = current.voiceLanguage,
            onSelect = viewModel::setVoiceLanguage,
        )

        HorizontalDivider()
        SettingsSectionTitle("Zones")
        // Created, edited, reordered and deleted in the « Maison » tab now.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(onClick = onManageZones)
                .semantics(mergeDescendants = true) { role = Role.Button },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Inventory2,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(12.dp))
            Column(
                Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp),
            ) {
                Text("Gérer les zones")
                Text(
                    "Créer, renommer, réorganiser ou supprimer : dans l'onglet Maison.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
                        if (editable) Modifier.clickable(onClickLabel = "Modifier") { editingCategory = category }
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
            Text(
                "Serveur NAS",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "Adresse utilisée : ${viewModel.nasAddress()}",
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

            Text(
                "Sauvegarde",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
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
                NasRequiredHint("Hors ligne : l'export et l'import passent par le NAS.")
            }
        }
        Spacer(Modifier.height(24.dp))
    }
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
        title = { Text("Supprimer « ${category.nom} » ?") },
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
                            "Choisissez la catégorie qui les accueillera :",
                    )
                    // One radio row per category: 48 dp, read as a radio button.
                    Column(Modifier.selectableGroup()) {
                        otherCategories.forEach { candidate ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .selectable(
                                        selected = targetId == candidate.id,
                                        role = Role.RadioButton,
                                        onClick = { targetId = candidate.id },
                                    ),
                            ) {
                                RadioButton(selected = targetId == candidate.id, onClick = null)
                                Spacer(Modifier.width(12.dp))
                                Text(candidate.nom)
                            }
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

/** Title of a Paramètres section, announced as a heading by TalkBack. */
@Composable
private fun SettingsSectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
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

/** Système / Clair / Sombre, as a segmented button. */
@Composable
private fun ThemeModeSelector(selected: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ChoiceRow(
            options = ThemeMode.entries.map { it to it.label },
            selected = selected,
            onSelect = onSelect,
        )
        if (selected == ThemeMode.SYSTEM) {
            Text(
                "Suit le réglage clair / sombre du téléphone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * A small exclusive choice (profil, thème, langue) as a full-width
 * segmented button: one tap, the selection is always visible.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ChoiceRow(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    if (options.isEmpty()) return
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(label) }
        }
    }
}
