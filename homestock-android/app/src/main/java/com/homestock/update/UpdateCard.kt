package com.homestock.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * « Mise à jour disponible » card for Paramètres: walks through
 * download → install with the existing [UpdateManager] checks. Renders
 * nothing when there is no newer version to offer.
 */
@Composable
fun UpdateCard(viewModel: UpdateViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val s = state
    if (s is UpdateState.Idle) return
    val isError = s is UpdateState.Error
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.primaryContainer,
            contentColor = if (isError) MaterialTheme.colorScheme.onErrorContainer
            else MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(
            Modifier
                .padding(16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (isError) Icons.Filled.ErrorOutline else Icons.Filled.SystemUpdate,
                    contentDescription = null,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when (s) {
                        is UpdateState.Error -> "Mise à jour impossible"
                        is UpdateState.Downloading -> "Téléchargement de la mise à jour…"
                        is UpdateState.ReadyToInstall -> "Mise à jour prête"
                        else -> "Mise à jour disponible"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
            }
            when (s) {
                UpdateState.Idle -> Unit

                is UpdateState.Available -> {
                    Text(
                        "oùT ${s.info.versionName} (build ${s.info.versionCode}) est publiée sur " +
                            "le NAS. Vous avez la ${viewModel.currentVersionName} " +
                            "(build ${viewModel.currentVersionCode}).",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    s.info.sizeBytes?.let {
                        Text("Taille : ${humanSize(it)}", style = MaterialTheme.typography.bodySmall)
                    }
                    s.info.notes?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        onClick = { viewModel.downloadAndInstall(s.info) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Installer la mise à jour (version ${s.info.versionName})") }
                }

                is UpdateState.Downloading -> {
                    Text(
                        "oùT ${s.info.versionName} : téléchargement et vérification…",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                is UpdateState.ReadyToInstall -> {
                    val canInstall = viewModel.canInstallPackages()
                    Text(
                        if (canInstall) {
                            "oùT ${s.info.versionName} est téléchargée et vérifiée. " +
                                "Confirmez l'installation dans la fenêtre d'Android."
                        } else {
                            "Pour installer la mise à jour, autorisez oùT à installer des " +
                                "applications dans les paramètres Android, puis revenez ici."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(
                        onClick = {
                            // Re-checked at tap time: the user may just have
                            // come back from the system settings.
                            if (viewModel.canInstallPackages()) {
                                viewModel.install(s.file)
                            } else {
                                viewModel.openInstallSettings()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (canInstall) "Installer la version ${s.info.versionName}"
                            else "Autoriser l'installation",
                        )
                    }
                    if (!canInstall) {
                        TextButton(onClick = { viewModel.install(s.file) }) {
                            Text("J'ai autorisé : installer")
                        }
                    }
                }

                is UpdateState.Error -> {
                    Text(s.message, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val retryInfo = s.info
                        Button(
                            onClick = {
                                if (retryInfo != null) {
                                    viewModel.downloadAndInstall(retryInfo)
                                } else {
                                    viewModel.checkNow()
                                }
                            },
                        ) { Text("Réessayer") }
                        TextButton(onClick = viewModel::dismissError) { Text("Fermer") }
                    }
                }
            }
        }
    }
}

/**
 * « Version » block of Paramètres: installed version, what the NAS
 * publishes, and the manual « Rechercher une mise à jour » button.
 */
@Composable
fun VersionSection(viewModel: UpdateViewModel, modifier: Modifier = Modifier) {
    val server by viewModel.serverVersion.collectAsStateWithLifecycle()
    val checking by viewModel.checking.collectAsStateWithLifecycle()
    val checked by viewModel.checked.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Application : ${viewModel.currentVersionName} (build ${viewModel.currentVersionCode})",
            style = MaterialTheme.typography.bodyMedium,
        )
        val s = server
        val (line, isPositive) = when {
            checking -> "Recherche d'une mise à jour…" to false
            !checked -> "" to false
            s == null -> "NAS injoignable ou aucune version publiée." to false
            s.versionCode > viewModel.currentVersionCode ->
                "Version ${s.versionName} disponible (voir ci-dessus)." to false
            s.versionCode < viewModel.currentVersionCode ->
                "Votre app est plus récente que celle publiée sur le NAS (${s.versionName})." to false
            else -> "Vous avez la dernière version." to true
        }
        if (line.isNotEmpty()) {
            Text(
                line,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isPositive) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        OutlinedButton(
            onClick = viewModel::checkNow,
            enabled = !checking && state !is UpdateState.Downloading,
        ) {
            if (checking) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text("Rechercher une mise à jour")
        }
    }
}

private fun humanSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1) "%.1f Mo".format(mb) else "%.0f Ko".format(bytes / 1024.0)
}
