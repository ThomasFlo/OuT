package com.homestock.ui.screens.zones

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.ZoneEntity
import com.homestock.domain.model.Sites
import com.homestock.ui.components.DEFAULT_ZONE_COLOR
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.PhotoPickerState
import com.homestock.ui.components.PhotoSourceButtons
import com.homestock.ui.components.PhotoThumbnail
import com.homestock.ui.components.SitePicker
import com.homestock.ui.components.ZONE_COLORS
import com.homestock.ui.components.ZoneDot
import com.homestock.ui.components.ZoneIcons
import com.homestock.ui.components.parseColor
import com.homestock.ui.components.zoneColorLabel

private const val DEFAULT_ZONE_ICON = "home"

/** "1 objet", "3 objets" (French plural, 0 and 1 singular). */
internal fun objetsLabel(n: Int): String = "$n objet${if (n > 1) "s" else ""}"

/** "1 emplacement", "3 emplacements". */
internal fun emplacementsLabel(n: Int): String = "$n emplacement${if (n > 1) "s" else ""}"

/**
 * Create ([zone] null) or edit a zone: name, place (« Chez nous » or another
 * house), icon and colour. Stays open while [busy] (saving on the NAS), so a
 * failure never loses what was typed; the caller closes it on success.
 */
@Composable
internal fun ZoneEditorDialog(
    zone: ZoneEntity?,
    knownSites: List<String>,
    busy: Boolean,
    connected: Boolean,
    onSave: (nom: String, icone: String, couleur: String, site: String?) -> Unit,
    onDismiss: () -> Unit,
    /** Shown under the fields when editing, e.g. "3 emplacements · 12 objets". */
    contentSummary: String? = null,
) {
    var nom by remember(zone?.id) { mutableStateOf(zone?.nom.orEmpty()) }
    var icone by remember(zone?.id) { mutableStateOf(zone?.icone ?: DEFAULT_ZONE_ICON) }
    var couleur by remember(zone?.id) { mutableStateOf(zone?.couleur ?: DEFAULT_ZONE_COLOR) }
    var site by remember(zone?.id) { mutableStateOf(zone?.site) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        // A stray tap outside must not throw away a typed name.
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(if (zone == null) "Nouvelle zone" else "Modifier la zone") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = nom,
                    onValueChange = { nom = it },
                    label = { Text("Nom de la zone") },
                    placeholder = { Text("ex. Garage, Cuisine, Cave") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SitePicker(site = site, knownSites = knownSites, onSiteChange = { site = it })
                ZoneAppearancePicker(
                    selectedIcon = icone,
                    selectedColor = couleur,
                    // A colour from an earlier palette stays offered first.
                    colors = listOfNotNull(
                        zone?.couleur?.takeIf { c -> ZONE_COLORS.none { it.equals(c, ignoreCase = true) } },
                    ) + ZONE_COLORS,
                    onIconSelected = { icone = it },
                    onColorSelected = { couleur = it },
                )
                contentSummary?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!connected) {
                    NasRequiredHint("Hors ligne : enregistrer une zone a besoin du NAS.")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(nom.trim(), icone, couleur, Sites.normalize(site)) },
                enabled = connected && nom.isNotBlank() && !busy,
            ) {
                Text(
                    when {
                        busy -> "Enregistrement…"
                        zone == null -> "Créer"
                        else -> "Enregistrer"
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Annuler") }
        },
    )
}

/**
 * Icon + colour picker for a zone: a live preview (the chosen icon on the
 * chosen colour) above two wrapping rows of choices ([colors]: the 12
 * distinct swatches of [ZONE_COLORS]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZoneAppearancePicker(
    selectedIcon: String,
    selectedColor: String,
    colors: List<String>,
    onIconSelected: (String) -> Unit,
    onColorSelected: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ZoneDot(selectedColor, selectedIcon, size = 44.dp)
            Spacer(Modifier.width(12.dp))
            Text("Aperçu", style = MaterialTheme.typography.bodyMedium)
        }

        Text("Icône", style = MaterialTheme.typography.titleSmall)
        FlowRow(Modifier.selectableGroup()) {
            ZoneIcons.CATALOG.forEach { item ->
                val selected = item.key == selectedIcon
                // 48 dp touch target around a 40 dp visual circle.
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = { onIconSelected(item.key) },
                        ),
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

        Text("Couleur", style = MaterialTheme.typography.titleSmall)
        FlowRow(Modifier.selectableGroup()) {
            colors.forEach { hex ->
                val selected = hex.equals(selectedColor, ignoreCase = true)
                // A colour outside the palette (earlier version): « Couleur actuelle ».
                val label = zoneColorLabel(hex).takeIf { it != hex } ?: "actuelle"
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

/**
 * Deleting a zone, never a cascade. Empty → a plain destructive
 * confirmation. Holding emplacements → the user MUST pick the zone that
 * takes them over (the NAS refuses to delete a non-empty zone), then they
 * are moved and the zone deleted in one server transaction.
 */
@Composable
internal fun DeleteZoneDialog(
    zone: ZoneEntity,
    otherZones: List<ZoneEntity>,
    objetsCount: Int,
    loadEmpCount: suspend () -> Int,
    connected: Boolean,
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
        title = { Text("Supprimer « ${zone.nom} » ?") },
        text = {
            val count = empCount
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                when {
                    count == null -> Text("Analyse du contenu…")
                    count == 0 -> Text("Cette zone est vide. La suppression est définitive.")
                    otherZones.isEmpty() -> Text(
                        "Cette zone contient ${emplacementsLabel(count)}, " +
                            "mais aucune autre zone n'existe pour les accueillir. " +
                            "Créez d'abord une nouvelle zone.",
                        color = MaterialTheme.colorScheme.error,
                    )
                    else -> {
                        Text(
                            "Cette zone contient ${emplacementsLabel(count)} " +
                                "et ${objetsLabel(objetsCount)}. Rien n'est perdu : " +
                                "choisissez la zone qui les accueillera.",
                        )
                        Column(Modifier.selectableGroup()) {
                            otherZones.forEach { candidate ->
                                TargetRow(
                                    label = candidate.nom,
                                    selected = targetId == candidate.id,
                                    onSelect = { targetId = candidate.id },
                                )
                            }
                        }
                    }
                }
                if (!connected && count != null) {
                    NasRequiredHint("Hors ligne : supprimer une zone a besoin du NAS.")
                }
            }
        },
        confirmButton = {
            val count = empCount
            when {
                count == null -> TextButton(onClick = onDismiss) { Text("Annuler") }
                count == 0 -> TextButton(
                    onClick = onDeleteEmpty,
                    enabled = connected,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("Supprimer") }
                else -> TextButton(
                    enabled = connected && targetId != null,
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

/**
 * Create / edit dialog for an emplacement: name, description and an
 * optional photo. The camera is full-screen (the host screen swaps to it),
 * so the draft lives in [EmplacementEditor] to survive that round-trip.
 */
@Composable
internal fun EmplacementDraftDialog(
    draft: EmplacementDraft,
    photoUrl: String?,
    onNameChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    /** Camera / gallery of the host screen (the camera replaces the screen meanwhile). */
    photoPicker: PhotoPickerState,
    onRemovePhoto: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    /** Saving goes to the NAS: disabled (with the reason) while offline. */
    connected: Boolean = true,
) {
    val isEditing = draft.id != null
    AlertDialog(
        onDismissRequest = { if (!draft.saving) onDismiss() },
        // A stray tap outside must not throw away a typed name / photo.
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(if (isEditing) "Modifier l'emplacement" else "Nouvel emplacement") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = draft.nom,
                    onValueChange = onNameChange,
                    label = { Text("Nom") },
                    placeholder = { Text("ex. Étagère du haut") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.description,
                    onValueChange = onDescriptionChange,
                    label = { Text("Description (optionnel)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (draft.uploading) {
                        CircularProgressIndicator(Modifier.size(40.dp))
                        Spacer(Modifier.width(12.dp))
                    } else if (!photoUrl.isNullOrBlank()) {
                        PhotoThumbnail(
                            photoUrl,
                            size = 56,
                            contentDescription = "Agrandir la photo de l'emplacement",
                        )
                        Spacer(Modifier.width(12.dp))
                    }
                    Column {
                        PhotoSourceButtons(
                            picker = photoPicker,
                            enabled = connected && !draft.uploading,
                            cameraLabel = if (draft.photoUrl.isNullOrBlank()) "Caméra" else "Reprendre",
                        )
                        if (!draft.photoUrl.isNullOrBlank()) {
                            TextButton(
                                onClick = onRemovePhoto,
                                enabled = !draft.uploading,
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error,
                                ),
                            ) { Text("Retirer la photo") }
                        }
                    }
                }
                if (!connected) {
                    NasRequiredHint("Hors ligne : l'enregistrement a besoin du NAS. Réessayez une fois connecté.")
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = connected && draft.nom.isNotBlank() && !draft.uploading && !draft.saving,
                onClick = onSave,
            ) {
                Text(if (draft.saving) "Enregistrement…" else "Enregistrer")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !draft.saving) { Text("Annuler") }
        },
    )
}

/**
 * Deleting an emplacement, never a cascade. Empty → a plain destructive
 * confirmation. Holding objets → the user MUST pick the emplacement of the
 * same zone that takes them over; the NAS moves them, then deletes the
 * source.
 */
@Composable
internal fun DeleteEmplacementDialog(
    emp: EmplacementEntity,
    otherEmps: List<EmplacementEntity>,
    loadObjetsCount: suspend () -> Int,
    connected: Boolean,
    onDeleteEmpty: () -> Unit,
    onMigrateAndDelete: (targetId: Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var count by remember(emp.id) { mutableStateOf<Int?>(null) }
    var targetId by remember(emp.id) { mutableStateOf<Long?>(null) }

    LaunchedEffect(emp.id) {
        count = runCatching { loadObjetsCount() }.getOrDefault(0)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Supprimer « ${emp.nomEmplacement} » ?") },
        text = {
            val n = count
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                when {
                    n == null -> Text("Analyse du contenu…")
                    n == 0 -> Text("Cet emplacement est vide. La suppression est définitive.")
                    otherEmps.isEmpty() -> Text(
                        "Cet emplacement contient ${objetsLabel(n)}, mais " +
                            "aucun autre emplacement n'existe dans cette zone pour les " +
                            "accueillir. Créez-en un d'abord.",
                        color = MaterialTheme.colorScheme.error,
                    )
                    else -> {
                        Text(
                            "Cet emplacement contient ${objetsLabel(n)}. Rien n'est perdu : " +
                                "choisissez l'emplacement qui les accueillera.",
                        )
                        Column(Modifier.selectableGroup()) {
                            otherEmps.forEach { candidate ->
                                TargetRow(
                                    label = candidate.nomEmplacement,
                                    selected = targetId == candidate.id,
                                    onSelect = { targetId = candidate.id },
                                )
                            }
                        }
                    }
                }
                if (!connected && n != null) {
                    NasRequiredHint("Hors ligne : supprimer un emplacement a besoin du NAS.")
                }
            }
        },
        confirmButton = {
            val n = count
            when {
                n == null -> TextButton(onClick = onDismiss) { Text("Annuler") }
                n == 0 -> TextButton(
                    onClick = onDeleteEmpty,
                    enabled = connected,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("Supprimer") }
                else -> TextButton(
                    enabled = connected && targetId != null,
                    onClick = { targetId?.let(onMigrateAndDelete) },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("Déplacer et supprimer") }
            }
        },
        dismissButton = {
            if (count != null) TextButton(onClick = onDismiss) { Text("Annuler") }
        },
    )
}

/** One radio choice of a migration target (the whole row is the touch target). */
@Composable
private fun TargetRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(label, Modifier.padding(vertical = 12.dp))
    }
}
