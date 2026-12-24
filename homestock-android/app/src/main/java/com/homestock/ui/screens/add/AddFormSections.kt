package com.homestock.ui.screens.add

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.homestock.domain.model.EtatOptions
import com.homestock.domain.model.SearchResult
import com.homestock.domain.model.WineTypes
import com.homestock.ui.components.GalleryPickerButton
import com.homestock.ui.components.LocalSyncStatus
import com.homestock.ui.components.NasRequiredHint
import com.homestock.ui.components.PhotoThumbnail
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Read-only dropdown on top of an outlined field (catégorie, état…). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FormDropdown(
    label: String,
    value: String,
    options: List<String>,
    modifier: Modifier = Modifier,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(),
        )
        // ExposedDropdownMenu is an extension on ExposedDropdownMenuBoxScope,
        // so it must be called unqualified from inside the box's content lambda.
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = { onSelect(option); expanded = false },
                )
            }
        }
    }
}

/**
 * The objet's photo at the top of the form: a big preview (or a camera
 * placeholder) with « Caméra » / « Galerie » / « Retirer ». Photos live on
 * the NAS: the buttons are greyed out offline, with the reason.
 */
@Composable
internal fun ObjetPhotoSection(
    url: String?,
    uploading: Boolean,
    busy: Boolean,
    onCamera: () -> Unit,
    onGalleryBytes: (ByteArray) -> Unit,
    onRemove: () -> Unit,
) {
    val connected = LocalSyncStatus.current.connected
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (url.isNullOrBlank()) {
                Icon(
                    Icons.Filled.PhotoCamera,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp),
                )
            } else {
                PhotoThumbnail(url, size = 88, contentDescription = "Photo de l'objet, agrandir")
            }
            if (uploading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(32.dp)
                        .semantics { contentDescription = "Envoi de la photo…" },
                    strokeWidth = 3.dp,
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (uploading) "Envoi de la photo…" else "Photo (facultative)",
                style = MaterialTheme.typography.labelLarge,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onCamera, enabled = connected && !busy) {
                    Icon(Icons.Filled.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Caméra")
                }
                Spacer(Modifier.width(8.dp))
                GalleryPickerButton(onBytes = onGalleryBytes, enabled = connected && !busy)
            }
            if (!url.isNullOrBlank() && !uploading) {
                TextButton(
                    onClick = onRemove,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Retirer la photo") }
            }
        }
    }
    if (!connected) {
        NasRequiredHint("Hors ligne : les photos sont envoyées au NAS.")
    }
}

/**
 * Similar objets already in the house, under the name field: one scrolling
 * row of chips that never pushes the form down nor asks anything. A tap
 * reuses the objet's name and category (and its place if none is chosen).
 */
@Composable
internal fun SimilarObjetsRow(
    suggestions: List<SearchResult>,
    onPick: (SearchResult) -> Unit,
) {
    if (suggestions.isEmpty()) return
    Column {
        Text(
            "Déjà dans la maison :",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(suggestions, key = { "${it.objet.localId}-${it.objet.serverId}" }) { s ->
                val where = listOfNotNull(s.zoneNom, s.emplacementNom).joinToString(" › ")
                SuggestionChip(
                    onClick = { onPick(s) },
                    label = {
                        Text(if (where.isEmpty()) s.objet.nom else "${s.objet.nom} · $where", maxLines = 1)
                    },
                    modifier = Modifier.semantics {
                        contentDescription = "Reprendre ${s.objet.nom}" +
                            if (where.isEmpty()) "" else ", rangé dans " +
                                listOfNotNull(s.zoneNom, s.emplacementNom).joinToString(", ")
                    },
                )
            }
        }
    }
}

/**
 * « Quantité  [−] 3 [+] ». An empty field means "not counted" (shown as
 * the hint 1); the number can also be typed.
 */
@Composable
internal fun QuantityStepper(
    value: String,
    onStep: (Int) -> Unit,
    onValueChange: (String) -> Unit,
) {
    val current = value.toIntOrNull()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Quantité",
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        FilledTonalIconButton(
            onClick = { onStep(-1) },
            enabled = current != null && current > 1,
        ) {
            Icon(Icons.Filled.Remove, contentDescription = "Une de moins")
        }
        OutlinedTextField(
            value = value,
            onValueChange = { v -> onValueChange(v.filter(Char::isDigit).take(4)) },
            placeholder = {
                Text("1", textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            },
            singleLine = true,
            textStyle = LocalTextStyle.current.copy(textAlign = TextAlign.Center),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier
                .width(80.dp)
                .padding(horizontal = 8.dp)
                .semantics {
                    contentDescription = "Quantité"
                    liveRegion = LiveRegionMode.Polite
                },
        )
        FilledTonalIconButton(onClick = { onStep(1) }) {
            Icon(Icons.Filled.Add, contentDescription = "Une de plus")
        }
    }
}

/** « Date de péremption » button + ✕ to clear it, with the date picker. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExpirationDateField(
    dateMillis: Long?,
    onDateChange: (Long?) -> Unit,
) {
    var showPicker by remember { mutableStateOf(false) }
    val dateFmt = remember { SimpleDateFormat("dd/MM/yyyy", Locale.FRANCE) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { showPicker = true }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Filled.Event, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                dateMillis?.let { "Périme le ${dateFmt.format(Date(it))}" }
                    ?: "Date de péremption",
            )
        }
        if (dateMillis != null) {
            IconButton(onClick = { onDateChange(null) }) {
                Icon(Icons.Filled.Clear, contentDescription = "Effacer la date de péremption")
            }
        }
    }
    if (showPicker) {
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = dateMillis)
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    onDateChange(pickerState.selectedDateMillis)
                    showPicker = false
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showPicker = false }) { Text("Annuler") }
            },
        ) { DatePicker(state = pickerState) }
    }
}

/** Label shown for "no état" in the dropdown. */
private const val ETAT_NONE = "Non précisé"

/**
 * « Plus de détails »: catégorie, description, péremption, and the
 * less-used fields (sous-catégorie, état, unité). The location photo has its
 * own block ([EmplacementPhotoSection]).
 */
@Composable
internal fun DetailsFields(
    state: AddFormState,
    categories: List<String>,
    onUpdate: ((AddFormState) -> AddFormState) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FormDropdown("Catégorie", state.categorie, categories) { v ->
            onUpdate { it.copy(categorie = v) }
        }
        OutlinedTextField(
            value = state.notes,
            onValueChange = { v -> onUpdate { it.copy(notes = v) } },
            label = { Text("Description / notes") },
            minLines = 2,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
        )
        ExpirationDateField(
            dateMillis = state.dateExpiration,
            onDateChange = { d -> onUpdate { it.copy(dateExpiration = d) } },
        )
        OutlinedTextField(
            value = state.sousCategorie,
            onValueChange = { v -> onUpdate { it.copy(sousCategorie = v) } },
            label = { Text("Sous-catégorie") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FormDropdown(
                label = "État",
                value = state.etat ?: ETAT_NONE,
                options = listOf(ETAT_NONE) + EtatOptions.ALL,
                onSelect = { v -> onUpdate { it.copy(etat = v.takeUnless { e -> e == ETAT_NONE }) } },
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = state.unite,
                onValueChange = { v -> onUpdate { it.copy(unite = v) } },
                label = { Text("Unité") },
                placeholder = { Text("ex. kg, boîtes") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * Photo of the emplacement (where the objet goes), taken from the form:
 * added to — or replacing — the chosen emplacement's photo on save.
 */
@Composable
internal fun EmplacementPhotoSection(
    emplacementNom: String?,
    emplacementHasPhoto: Boolean,
    photoUrl: String?,
    uploading: Boolean,
    busy: Boolean,
    onCamera: () -> Unit,
    onGalleryBytes: (ByteArray) -> Unit,
    onRemove: () -> Unit,
) {
    val connected = LocalSyncStatus.current.connected
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            if (uploading) "Envoi de la photo de l'emplacement…" else "Photo de l'emplacement",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            when {
                emplacementNom == null -> "Choisissez d'abord où le ranger."
                photoUrl != null && emplacementHasPhoto ->
                    "Cette photo remplacera celle de « $emplacementNom »."
                photoUrl != null -> "Cette photo sera ajoutée à « $emplacementNom »."
                else -> "Aide à retrouver « $emplacementNom » d'un coup d'œil."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (emplacementNom != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onCamera, enabled = connected && !busy) { Text("Caméra") }
                Spacer(Modifier.width(8.dp))
                GalleryPickerButton(onBytes = onGalleryBytes, enabled = connected && !busy)
                Spacer(Modifier.width(12.dp))
                PhotoThumbnail(photoUrl, size = 56)
                if (photoUrl != null && !uploading) {
                    IconButton(onClick = onRemove) {
                        Icon(Icons.Filled.Clear, contentDescription = "Retirer la photo de l'emplacement")
                    }
                }
            }
        }
        if (!connected && emplacementNom != null) {
            NasRequiredHint("Hors ligne : les photos sont envoyées au NAS.")
        }
    }
}

/** Wine fields, shown when the catégorie is the cellar one (wine edit). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WineFields(
    state: AddFormState,
    onUpdate: ((AddFormState) -> AddFormState) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Cave à vins", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = state.vinAppellation,
            onValueChange = { v -> onUpdate { it.copy(vinAppellation = v) } },
            label = { Text("Appellation") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = state.vinDomaine,
            onValueChange = { v -> onUpdate { it.copy(vinDomaine = v) } },
            label = { Text("Domaine / château") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = state.vinMillesime,
                onValueChange = { v -> onUpdate { it.copy(vinMillesime = v.filter(Char::isDigit).take(4)) } },
                label = { Text("Millésime") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = state.vinNombreBouteilles,
                onValueChange = { v ->
                    onUpdate { it.copy(vinNombreBouteilles = v.filter(Char::isDigit).take(3)) }
                },
                label = { Text("Bouteilles") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
        Text("Type", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WineTypes.ALL.forEach { type ->
                FilterChip(
                    selected = state.vinType == type,
                    onClick = { onUpdate { it.copy(vinType = if (it.vinType == type) "" else type) } },
                    label = { Text(type) },
                )
            }
        }
        OutlinedTextField(
            value = state.vinEmplacementRangee,
            onValueChange = { v -> onUpdate { it.copy(vinEmplacementRangee = v) } },
            label = { Text("Rangée") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
