package com.homestock.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.ZoneEntity
import com.homestock.domain.model.Sites
import com.homestock.util.matchesAllTerms
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Where an objet is (or will be) stored, ready to display: zone +
 * emplacement, the zone's site / colour / icon, the emplacement's photo.
 */
@Immutable
data class PlaceSummary(
    val zoneId: Long,
    val zoneNom: String,
    /** Null = home ("Chez nous"); otherwise e.g. "Chez mes parents". */
    val zoneSite: String? = null,
    val zoneIcone: String? = null,
    val zoneCouleur: String? = null,
    /** Null when only the zone is known (« Ajouter ici » on a zone). */
    val emplacementId: Long? = null,
    val emplacementNom: String? = null,
    /** Relative path as stored ("/photos/…"); resolve it before display. */
    val emplacementPhotoUrl: String? = null,
    /** Name dictated by voice, not created yet: created when the objet is saved. */
    val isNew: Boolean = false,
) {
    /** True once there is a real (or to-be-created) emplacement, not just a zone. */
    val isComplete: Boolean get() = emplacementId != null || (isNew && !emplacementNom.isNullOrBlank())

    /** "Garage › Établi" ("Garage" when only the zone is known). */
    val label: String
        get() = listOfNotNull(zoneNom, emplacementNom?.takeIf { it.isNotBlank() }).joinToString(" › ")

    /** Same for TalkBack, which reads "›" oddly: "Garage, Établi, chez mes parents". */
    val spokenLabel: String
        get() = (listOfNotNull(zoneNom, emplacementNom?.takeIf { it.isNotBlank() }) +
            listOfNotNull(Sites.normalize(zoneSite))).joinToString(", ")
}

fun placeSummaryOf(zone: ZoneEntity, emplacement: EmplacementEntity?): PlaceSummary = PlaceSummary(
    zoneId = zone.id,
    zoneNom = zone.nom,
    zoneSite = Sites.normalize(zone.site),
    zoneIcone = zone.icone,
    zoneCouleur = zone.couleur,
    emplacementId = emplacement?.id,
    emplacementNom = emplacement?.nomEmplacement,
    emplacementPhotoUrl = emplacement?.photoUrl,
)

/**
 * The [PlaceSummary] of a form's ids (null while no zone is known).
 * [newEmplacementNom] stands for an emplacement still to be created
 * (voice prefill). Pass ALL zones, inactive ones included: an objet may
 * live in a zone hidden from the pickers.
 */
fun resolvePlace(
    zones: List<ZoneEntity>,
    emplacements: List<EmplacementEntity>,
    zoneId: Long?,
    emplacementId: Long?,
    newEmplacementNom: String = "",
): PlaceSummary? {
    val emp = emplacementId?.let { id -> emplacements.firstOrNull { it.id == id } }
    val zone = zones.firstOrNull { it.id == (emp?.zoneId ?: zoneId) } ?: return null
    if (emp != null) return placeSummaryOf(zone, emp)
    val draft = newEmplacementNom.trim()
    val base = placeSummaryOf(zone, null)
    return if (draft.isNotEmpty()) base.copy(emplacementNom = draft, isNew = true) else base
}

/** "Garage › **Établi**": the emplacement, what the user looks for, in bold. */
private fun placeText(place: PlaceSummary, withZone: Boolean = true): AnnotatedString =
    buildAnnotatedString {
        val emp = place.emplacementNom?.takeIf { it.isNotBlank() }
        if (withZone || emp == null) {
            append(place.zoneNom)
            if (emp != null) append(" › ")
        }
        if (emp != null) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(emp) }
    }

/** The zone's colour disc with its icon (Place icon in the theme colour when unknown). */
@Composable
fun ZoneDot(couleur: String?, icone: String?, size: Dp = 32.dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(couleur?.let(::parseColor) ?: MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (couleur == null && icone == null) Icons.Filled.Place else ZoneIcons.vectorFor(icone),
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(size * 0.6f),
        )
    }
}

/**
 * The « Où ? » row of a form: shows the chosen place as « Zone ›
 * **Emplacement** » (+ site badge when not at home) and opens
 * [EmplacementPickerSheet] when tapped ([onClick]).
 *
 * @param isError red outline + label (e.g. Save tried without a place).
 * @param supportingText line under the row (hint or error).
 */
@Composable
fun EmplacementField(
    place: PlaceSummary?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Où ?",
    placeholder: String = "Choisir un emplacement",
    isError: Boolean = false,
    supportingText: String? = null,
    enabled: Boolean = true,
) {
    val errorColor = MaterialTheme.colorScheme.error
    Column(modifier) {
        OutlinedCard(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(
                if (isError) 2.dp else 1.dp,
                if (isError) errorColor else MaterialTheme.colorScheme.outline,
            ),
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZoneDot(place?.zoneCouleur, place?.zoneIcone, size = 36.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isError) errorColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (place == null) {
                        Text(
                            placeholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            placeText(place),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.semantics { contentDescription = place.spokenLabel },
                        )
                        when {
                            place.isNew -> Text(
                                "Nouvel emplacement, créé à l'enregistrement",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            !place.isComplete -> Text(
                                "Choisissez l'emplacement dans cette zone",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isError) errorColor else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!Sites.isHome(place.zoneSite)) {
                            SiteBadge(place.zoneSite, Modifier.padding(top = 4.dp))
                        }
                    }
                }
                Icon(Icons.Filled.ChevronRight, contentDescription = null)
            }
        }
        if (supportingText != null) {
            Text(
                supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) errorColor else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, top = 4.dp),
            )
        }
    }
}

/**
 * « Où ? » bottom sheet, shared by every screen that puts an objet somewhere
 * (add form, wine form, « Déplacer » on the fiche…): a search field, the
 * recently used emplacements first, then every active zone (grouped by
 * site) unfolding to its emplacements, with « + Nouvel emplacement » inline
 * in each zone (needs the NAS).
 *
 * The sheet loads its own data (local cache, works offline) through
 * [EmplacementPickerViewModel]; show it only from a navigation destination.
 * Recently used emplacements are NOT recorded here: callers record the
 * place once the objet is really saved there
 * (SettingsRepository.addRecentEmplacement).
 *
 * @param onPick the chosen (or just created) emplacement; its
 *   [PlaceSummary.emplacementId] is never null. [onDismiss] follows.
 * @param onDismiss the sheet is gone (picked, swiped away, back).
 * @param selectedEmplacementId current choice (check mark, its zone unfolded).
 * @param initialZoneId zone to unfold at opening (e.g. a zone-only prefill);
 *   defaults to the selected emplacement's zone.
 * @param onCreateZone when given, a « + Nouvelle zone… » entry at the bottom
 *   (the sheet closes first).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmplacementPickerSheet(
    onDismiss: () -> Unit,
    onPick: (PlaceSummary) -> Unit,
    selectedEmplacementId: Long? = null,
    initialZoneId: Long? = null,
    title: String = "Où ?",
    onCreateZone: (() -> Unit)? = null,
    viewModel: EmplacementPickerViewModel = hiltViewModel(),
) {
    val data by viewModel.data.collectAsStateWithLifecycle()
    val creating by viewModel.creating.collectAsStateWithLifecycle()
    val createError by viewModel.createError.collectAsStateWithLifecycle()
    val connected = LocalSyncStatus.current.connected
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val currentOnPick by rememberUpdatedState(onPick)
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    var query by remember { mutableStateOf("") }
    // Zones the user folded / unfolded; the others follow the default.
    val expandedByUser = remember { mutableStateMapOf<Long, Boolean>() }
    // Zone whose « Nouvel emplacement » field is open, and its text.
    var newIn by remember { mutableStateOf<Long?>(null) }
    var newName by remember { mutableStateOf("") }
    var closing by remember { mutableStateOf(false) }

    DisposableEffect(Unit) { onDispose { viewModel.clearCreateError() } }

    /** Slides the sheet down, then runs [then] and the caller's onDismiss. */
    fun closeThen(then: () -> Unit) {
        if (closing) return
        closing = true
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            then()
            currentOnDismiss()
        }
    }

    fun pick(place: PlaceSummary) = closeThen { currentOnPick(place) }

    ModalBottomSheet(
        onDismissRequest = { currentOnDismiss() },
        sheetState = sheetState,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .semantics { heading() },
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Rechercher (ex. établi, garage)") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = "Effacer la recherche")
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
            val d = data
            if (d == null) {
                LinearProgressIndicator(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 24.dp),
                )
            } else {
                PickerList(
                    data = d,
                    query = query.trim(),
                    selectedEmplacementId = selectedEmplacementId,
                    initialZoneId = initialZoneId,
                    expandedByUser = expandedByUser,
                    newIn = newIn,
                    newName = newName,
                    creating = creating,
                    createError = createError,
                    connected = connected,
                    photoUrl = viewModel::photoUrl,
                    onPick = ::pick,
                    onOpenNew = { zoneId, suggestion ->
                        viewModel.clearCreateError()
                        newIn = zoneId
                        newName = suggestion
                    },
                    onNewNameChange = { newName = it },
                    onCancelNew = {
                        viewModel.clearCreateError()
                        newIn = null
                    },
                    onCreate = { zoneId -> viewModel.create(zoneId, newName) { place -> pick(place) } },
                    onCreateZone = onCreateZone?.let { create -> { closeThen(create) } },
                )
            }
        }
    }
}

/** One zone as listed by the picker: the emplacements shown (all, or the search hits). */
private class ZoneView(
    val zone: ZoneEntity,
    val emplacements: List<EmplacementEntity>,
    /** All the zone's emplacements, for « 3 emplacements ». */
    val total: Int,
)

@Composable
private fun PickerList(
    data: PickerData,
    query: String,
    selectedEmplacementId: Long?,
    initialZoneId: Long?,
    expandedByUser: MutableMap<Long, Boolean>,
    newIn: Long?,
    newName: String,
    creating: Boolean,
    createError: String?,
    connected: Boolean,
    photoUrl: (String?) -> String?,
    onPick: (PlaceSummary) -> Unit,
    onOpenNew: (zoneId: Long, suggestion: String) -> Unit,
    onNewNameChange: (String) -> Unit,
    onCancelNew: () -> Unit,
    onCreate: (zoneId: Long) -> Unit,
    onCreateZone: (() -> Unit)?,
) {
    val searching = query.isNotEmpty()
    // Zone unfolded by default: the one asked for, else the selection's,
    // else the only one.
    val defaultZoneId = initialZoneId
        ?: selectedEmplacementId?.let { id ->
            data.emplacementsByZone.entries.firstOrNull { (_, list) -> list.any { it.id == id } }?.key
        }
        ?: data.zones.singleOrNull()?.id

    // While searching: zones whose name matches show all their emplacements,
    // the others only the matching ones; zones with nothing are left out.
    val views = data.zones.mapNotNull { zone ->
        val all = data.emplacementsByZone[zone.id].orEmpty()
        if (!searching) return@mapNotNull ZoneView(zone, all, all.size)
        val zoneText = zone.nom + " " + Sites.label(zone.site)
        val shown = if (matchesAllTerms(zoneText, query)) {
            all
        } else {
            all.filter { matchesAllTerms(zoneText + " " + it.nomEmplacement, query) }
        }
        if (shown.isEmpty() && !matchesAllTerms(zoneText, query)) null else ZoneView(zone, shown, all.size)
    }
    // Nothing matches: offer to create it, in any zone (all listed, folded).
    val noMatch = searching && views.isEmpty()
    val listed = if (noMatch) {
        data.zones.map { zone ->
            val all = data.emplacementsByZone[zone.id].orEmpty()
            ZoneView(zone, all, all.size)
        }
    } else {
        views
    }
    val suggestion = if (searching) query.replaceFirstChar { it.titlecase(Locale.FRANCE) } else ""
    val groups = Sites.group(listed) { it.zone.site }
    val showSiteHeaders = groups.any { it.first != null }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        if (!searching && data.recent.isNotEmpty()) {
            item(key = "recent-header") { SheetSectionHeader("Récents", Icons.Filled.History) }
            items(data.recent, key = { "recent-${it.emplacementId}" }) { place ->
                PlaceRow(
                    place = place,
                    withZone = true,
                    isSelected = place.emplacementId == selectedEmplacementId,
                    photoUrl = photoUrl(place.emplacementPhotoUrl),
                    onClick = { onPick(place) },
                )
            }
            item(key = "all-header") { SheetSectionHeader("Toutes les zones") }
        }
        if (data.zones.isEmpty()) {
            item(key = "empty") {
                Text(
                    "Aucune zone pour l'instant : créez-en une dans l'onglet Maison.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                )
            }
        }
        if (noMatch) {
            item(key = "no-match") {
                Text(
                    "Aucun emplacement ne correspond à « $query ». " +
                        "Ouvrez une zone pour le créer.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }
        }
        groups.forEach { (site, zoneViews) ->
            if (showSiteHeaders) {
                item(key = "site-${site ?: ""}") {
                    SheetSectionHeader(
                        Sites.label(site),
                        if (site == null) Icons.Filled.Home else Icons.Filled.Place,
                    )
                }
            }
            zoneViews.forEach { view ->
                val zone = view.zone
                // Search results are always unfolded (and not foldable).
                val collapsible = !searching || noMatch
                val expanded = !collapsible ||
                    (expandedByUser[zone.id] ?: (zone.id == defaultZoneId))
                item(key = "zone-${zone.id}") {
                    ZoneHeaderRow(
                        zone = zone,
                        emplacementCount = view.total,
                        expanded = expanded,
                        collapsible = collapsible,
                        onToggle = { expandedByUser[zone.id] = !expanded },
                    )
                }
                if (expanded) {
                    items(view.emplacements, key = { "emp-${it.id}" }) { emp ->
                        val place = placeSummaryOf(zone, emp)
                        PlaceRow(
                            place = place,
                            withZone = false,
                            isSelected = emp.id == selectedEmplacementId,
                            photoUrl = photoUrl(emp.photoUrl),
                            onClick = { onPick(place) },
                        )
                    }
                    item(key = "new-${zone.id}") {
                        NewEmplacementRow(
                            zoneNom = zone.nom,
                            open = newIn == zone.id,
                            name = newName,
                            creating = creating,
                            error = createError.takeIf { newIn == zone.id },
                            connected = connected,
                            onOpen = { onOpenNew(zone.id, suggestion) },
                            onNameChange = onNewNameChange,
                            onCancel = onCancelNew,
                            onCreate = { onCreate(zone.id) },
                        )
                    }
                }
            }
        }
        if (onCreateZone != null) {
            item(key = "new-zone") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    TextButton(onClick = onCreateZone, enabled = connected) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Nouvelle zone (ex. cave des parents)…")
                    }
                    if (!connected) {
                        NasRequiredHint(
                            "Hors ligne : créer une zone a besoin du NAS.",
                            Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetSectionHeader(text: String, icon: ImageVector? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun ZoneHeaderRow(
    zone: ZoneEntity,
    emplacementCount: Int,
    expanded: Boolean,
    collapsible: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(
                if (collapsible) {
                    Modifier.clickable(
                        onClickLabel = if (expanded) "Replier" else "Déplier",
                        onClick = onToggle,
                    )
                } else {
                    Modifier
                },
            )
            .semantics(mergeDescendants = true) {
                heading()
                if (collapsible) stateDescription = if (expanded) "Déplié" else "Replié"
            }
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZoneDot(zone.couleur, zone.icone, size = 32.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                zone.nom,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                when (emplacementCount) {
                    0 -> "Aucun emplacement"
                    1 -> "1 emplacement"
                    else -> "$emplacementCount emplacements"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (collapsible) {
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
            )
        }
    }
}

@Composable
private fun PlaceRow(
    place: PlaceSummary,
    withZone: Boolean,
    isSelected: Boolean,
    photoUrl: String?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClickLabel = "Choisir", onClick = onClick)
            .semantics(mergeDescendants = true) {
                selected = isSelected
                contentDescription = if (withZone) place.spokenLabel else place.emplacementNom.orEmpty()
            }
            .padding(
                start = if (withZone) 24.dp else 68.dp,
                end = 24.dp,
                top = 6.dp,
                bottom = 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (withZone) {
            ZoneDot(place.zoneCouleur, place.zoneIcone, size = 32.dp)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                placeText(place, withZone),
                style = MaterialTheme.typography.bodyLarge,
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            if (withZone && !Sites.isHome(place.zoneSite)) {
                SiteBadge(place.zoneSite, Modifier.padding(top = 2.dp))
            }
        }
        if (!photoUrl.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            PhotoThumbnail(photoUrl, size = 40, enlargeable = false)
        }
        if (isSelected) {
            Spacer(Modifier.width(8.dp))
            Icon(
                Icons.Filled.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun NewEmplacementRow(
    zoneNom: String,
    open: Boolean,
    name: String,
    creating: Boolean,
    error: String?,
    connected: Boolean,
    onOpen: () -> Unit,
    onNameChange: (String) -> Unit,
    onCancel: () -> Unit,
    onCreate: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 56.dp, end = 24.dp, bottom = 8.dp),
    ) {
        if (!open) {
            TextButton(onClick = onOpen, enabled = connected) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Nouvel emplacement")
            }
        } else {
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
            val canCreate = connected && !creating && name.isNotBlank()
            OutlinedTextField(
                value = name,
                onValueChange = onNameChange,
                label = { Text("Nouvel emplacement dans $zoneNom") },
                placeholder = { Text("ex. Établi, Étagère du haut") },
                singleLine = true,
                enabled = !creating,
                isError = error != null,
                supportingText = if (error != null) {
                    { Text(error) }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (canCreate) onCreate() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onCancel, enabled = !creating) { Text("Annuler") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = onCreate, enabled = canCreate) {
                    Text(if (creating) "Création…" else "Créer")
                }
            }
        }
        if (!connected) {
            NasRequiredHint(
                "Hors ligne : créer un emplacement a besoin du NAS.",
                Modifier.padding(start = 12.dp),
            )
        }
    }
}
