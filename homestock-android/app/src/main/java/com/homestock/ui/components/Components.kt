package com.homestock.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.homestock.domain.model.Sites
import com.homestock.ui.theme.extendedColors
import kotlinx.coroutines.delay

/** Returns a callback that fires a confirmation haptic, for important actions. */
@Composable
fun rememberConfirmHaptic(): () -> Unit {
    val haptic = LocalHapticFeedback.current
    return remember(haptic) { { haptic.performHapticFeedback(HapticFeedbackType.LongPress) } }
}

/**
 * App-wide sync state, provided once by the root scaffold (see HomeStockRoot)
 * so any screen can read it (e.g. to disable an action that needs the NAS)
 * without threading extra parameters through the navigation graph.
 */
@Immutable
data class SyncStatus(
    val connected: Boolean = true,
    val pendingCount: Int = 0,
    val syncing: Boolean = false,
    val onRetry: () -> Unit = {},
    /**
     * The problem (offline / pending changes) has lasted long enough to be
     * shown. Computed once at app level ([rememberSyncBannerDue]) so a
     * screen that appears later shows the banner at once, without its own
     * delay.
     */
    val bannerDue: Boolean = false,
    /**
     * Pull-to-refresh ([RefreshableBox]): pushes the pending changes, pulls
     * everything from the NAS, and returns once done (an error is said in
     * the snackbar).
     */
    val refresh: suspend () -> Unit = {},
) {
    val hasProblem: Boolean get() = !connected || pendingCount > 0
}

val LocalSyncStatus = compositionLocalOf { SyncStatus() }

/** How long a problem must last before [SyncBanner] shows it (start-up, quick saves). */
private const val SYNC_BANNER_DELAY_MS = 2_500L

/**
 * True once [problem] has lasted [SYNC_BANNER_DELAY_MS], so the realtime
 * link connecting at start-up or a save being pushed does not flash the
 * banner. Called once, by the root scaffold.
 */
@Composable
fun rememberSyncBannerDue(problem: Boolean): Boolean {
    var due by remember { mutableStateOf(false) }
    LaunchedEffect(problem) {
        if (problem) {
            delay(SYNC_BANNER_DELAY_MS)
            due = true
        } else {
            due = false
        }
    }
    return due && problem
}

/**
 * One discreet strip, right under each top-level screen's header (and at
 * app level above the other screens), only while the NAS is unreachable or
 * local changes are waiting: « Hors ligne · 2 modifications en attente ·
 * Réessayer ». Nothing at all when everything is in sync, or before the
 * problem has lasted a moment ([SyncStatus.bannerDue]).
 */
@Composable
fun SyncBanner(status: SyncStatus, modifier: Modifier = Modifier) {
    val pending = status.pendingCount
    AnimatedVisibility(
        visible = status.bannerDue && status.hasProblem,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
        val pendingText = when (pending) {
            0 -> null
            1 -> "1 modification en attente"
            else -> "$pending modifications en attente"
        }
        val message = when {
            status.syncing -> "Synchronisation…"
            !status.connected && pendingText != null -> "Hors ligne · $pendingText"
            !status.connected -> "Hors ligne"
            else -> pendingText.orEmpty()
        }
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .padding(start = 16.dp, end = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (status.syncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
                } else {
                    Icon(
                        if (status.connected) Icons.Filled.CloudUpload else Icons.Filled.CloudOff,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp),
                )
                TextButton(
                    onClick = status.onRetry,
                    enabled = !status.syncing,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                ) { Text("Réessayer") }
            }
        }
    }
}

/**
 * Why an action is greyed out while the NAS is unreachable, shown right
 * under (or next to) the disabled control, e.g.
 * « Hors ligne : l'analyse a besoin du NAS. ».
 */
@Composable
fun NasRequiredHint(text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Filled.CloudOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Header of a collapsible section (« Avancé ») : the whole row toggles it,
 * a chevron shows the state, TalkBack hears a heading with its state.
 */
@Composable
fun ExpandableSectionHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(
                onClickLabel = if (expanded) "Réduire" else "Développer",
                onClick = onToggle,
            )
            .semantics(mergeDescendants = true) {
                heading()
                stateDescription = if (expanded) "Développé" else "Réduit"
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        Icon(
            if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            contentDescription = null,
        )
    }
}

/**
 * Non-interactive chip-looking label (e.g. food pairings): same visual
 * language as a SuggestionChip but without a click target, so TalkBack does
 * not announce a button that does nothing.
 */
@Composable
fun StaticChip(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/**
 * Small rounded photo preview.
 *
 * Tapping it opens the full-screen zoomable viewer. Pass `enlargeable = false`
 * when the thumbnail sits inside an already-clickable row (a search result, a
 * list item) so the row's own navigation keeps priority over the preview.
 */
@Composable
fun PhotoThumbnail(
    url: String?,
    modifier: Modifier = Modifier,
    size: Int = 56,
    enlargeable: Boolean = true,
    contentDescription: String? = null,
) {
    if (url.isNullOrBlank()) return
    var showFullScreen by remember(url) { mutableStateOf(false) }

    AsyncImage(
        model = url,
        // A tappable thumbnail must be announced; a passive one inside a
        // clickable row stays decorative unless the caller names it.
        contentDescription = if (enlargeable) contentDescription ?: "Agrandir la photo"
        else contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size.dp)
            .clip(RoundedCornerShape(8.dp))
            .then(
                if (enlargeable) Modifier.clickable(onClickLabel = "Agrandir") { showFullScreen = true }
                else Modifier,
            ),
    )

    if (showFullScreen) {
        FullScreenImageDialog(url = url, onDismiss = { showFullScreen = false })
    }
}

/** Classifies how close an object is to its expiration date. */
enum class ExpirationStatus { NONE, SOON, EXPIRED }

fun expirationStatus(dateExpiration: Long?, withinDays: Int = 7): ExpirationStatus {
    if (dateExpiration == null) return ExpirationStatus.NONE
    val now = System.currentTimeMillis()
    return when {
        dateExpiration < now -> ExpirationStatus.EXPIRED
        dateExpiration - now <= withinDays * 86_400_000L -> ExpirationStatus.SOON
        else -> ExpirationStatus.NONE
    }
}

/**
 * "Périmé" / "Bientôt périmé" pill. Theme container/on-container pairs
 * (≥ 7:1) instead of white on orange, and the label carries the meaning.
 */
@Composable
fun ExpirationBadge(status: ExpirationStatus) {
    val (label, container, content) = when (status) {
        ExpirationStatus.EXPIRED -> Triple(
            "Périmé",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        ExpirationStatus.SOON -> Triple(
            "Bientôt périmé",
            MaterialTheme.extendedColors.warningContainer,
            MaterialTheme.extendedColors.onWarningContainer,
        )
        ExpirationStatus.NONE -> return
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = container,
        contentColor = content,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/**
 * Search result / object list row: the object's name as the title, then
 * WHERE it is on a clear line of its own ("Garage › Étagère 2", with the
 * site badge when it is not at home), then category / quantity. The
 * thumbnail prefers the emplacement photo (where the object lives) over the
 * object's own photo.
 */
@Composable
fun ObjetResultCard(
    nom: String,
    categorie: String,
    zoneNom: String?,
    emplacementNom: String?,
    photoUrl: String?,
    quantite: Int?,
    unite: String?,
    etat: String?,
    dateExpiration: Long? = null,
    emplacementPhotoUrl: String? = null,
    score: Double? = null,
    showScore: Boolean = false,
    /** Site of the zone when it isn't home ("Chez mes parents"); shown as a badge. */
    zoneSite: String? = null,
    /**
     * False inside a zone / emplacement screen: the place is already the
     * screen's (or the group's) title, so the « Zone › Emplacement » line
     * and the site badge are not repeated on every card.
     */
    showLocation: Boolean = true,
    onClick: () -> Unit,
) {
    val thumbnail = emplacementPhotoUrl?.takeIf { it.isNotBlank() } ?: photoUrl
    val expStatus = expirationStatus(dateExpiration)
    val zone = zoneNom?.takeIf { it.isNotBlank() }
    val emp = emplacementNom?.takeIf { it.isNotBlank() }
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Not enlargeable: this row navigates to the object, and a tap on
            // the thumbnail should follow that rather than open the viewer.
            PhotoThumbnail(thumbnail, size = 64, enlargeable = false)
            if (!thumbnail.isNullOrBlank()) Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = nom,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (expStatus != ExpirationStatus.NONE) {
                        Spacer(Modifier.width(8.dp))
                        ExpirationBadge(expStatus)
                    }
                }
                // Where it is: the answer to "où est… ?".
                if (showLocation) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Place,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    val location = listOfNotNull(zone, emp)
                    Text(
                        text = if (location.isEmpty()) "Emplacement inconnu" else location.joinToString(" › "),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (location.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics {
                            // "›" is read out oddly by TalkBack.
                            contentDescription = if (location.isEmpty()) {
                                "Emplacement inconnu"
                            } else {
                                "Rangé dans " + location.joinToString(", ")
                            }
                        },
                    )
                }
                // Another house: "Chez mes parents".
                if (showLocation && !Sites.isHome(zoneSite)) {
                    SiteBadge(zoneSite, Modifier.padding(top = 2.dp))
                }
                Text(
                    text = buildString {
                        append(categorie)
                        if (quantite != null) append(" • $quantite${unite?.let { " $it" } ?: ""}")
                        if (!etat.isNullOrBlank()) append(" • $etat")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (showScore && score != null) {
                    Text(
                        text = "score ${"%.2f".format(score)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { heading() },
    )
}

fun parseColor(hex: String): Color = runCatching {
    Color(android.graphics.Color.parseColor(hex))
}.getOrDefault(Color(0xFF4A90D9))

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String = "Confirmer",
    dismissLabel: String = "Annuler",
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val confirmColor = if (destructive) MaterialTheme.colorScheme.error
    else MaterialTheme.colorScheme.primary
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = confirmColor),
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissLabel) }
        },
    )
}

@Composable
fun ZoneCard(
    nom: String,
    couleur: String,
    nbObjets: Int,
    onClick: () -> Unit,
    icone: String? = null,
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(6.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(parseColor(couleur)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    ZoneIcons.vectorFor(icone),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(nom, style = MaterialTheme.typography.titleMedium)
                Text(
                    "$nbObjets objet${if (nbObjets > 1) "s" else ""}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
