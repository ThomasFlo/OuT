package com.homestock.ui.screens.setup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.data.remote.NasAddress
import com.homestock.ui.components.ExpandableSectionHeader
import com.homestock.ui.components.needsNotificationPermission
import kotlinx.coroutines.launch

/**
 * First launch: the NAS address and the couple's first names. « Terminer »
 * tests the NAS by itself (with progress); when it does not answer, a clear
 * message gives the address tried and what to check, with « Réessayer » or
 * « Continuer quand même » (the app works offline and syncs later).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(viewModel: SetupViewModel = hiltViewModel()) {
    var host by rememberSaveable { mutableStateOf(NasAddress.DEFAULT_HOST) }
    var port by rememberSaveable { mutableStateOf(NasAddress.DEFAULT_PORT.toString()) }
    var user1 by rememberSaveable { mutableStateOf("") }
    var user2 by rememberSaveable { mutableStateOf("") }
    var currentUser by rememberSaveable { mutableStateOf("") }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }
    val testResult by viewModel.testResult.collectAsStateWithLifecycle()
    val testing by viewModel.testing.collectAsStateWithLifecycle()
    val testedAddress by viewModel.testedAddress.collectAsStateWithLifecycle()
    val finishing by viewModel.finishing.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Ask for the notification permission (Android 13+) only once per visit:
    // whatever the answer, setup completes — notifications are optional.
    var notifAsked by remember { mutableStateOf(false) }
    val portValue = port.toIntOrNull() ?: NasAddress.DEFAULT_PORT

    fun finishSetup() {
        viewModel.completeSetup(
            host = host,
            port = portValue,
            user1 = user1.ifBlank { "Utilisateur 1" },
            user2 = user2.ifBlank { "Utilisateur 2" },
            currentUser = currentUser.ifBlank { user1.ifBlank { "Utilisateur 1" } },
        )
    }
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ -> finishSetup() }

    /** After the NAS check (or "Continuer quand même"): permission, then save. */
    fun proceed() {
        if (!notifAsked && needsNotificationPermission(context)) {
            notifAsked = true
            notifPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            finishSetup()
        }
    }

    fun checkThenFinish() {
        scope.launch {
            if (viewModel.checkNas(host, portValue)) proceed()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Text(
            "Bienvenue dans oùT",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            "Indiquez où se trouve votre NAS à la maison, puis vos deux prénoms.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))

        Text(
            "Serveur NAS",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        OutlinedTextField(
            value = host,
            onValueChange = { host = it; viewModel.onAddressEdited() },
            label = { Text("Adresse du NAS (ex. 192.168.1.3)") },
            singleLine = true,
            isError = error != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        error?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        ExpandableSectionHeader(
            title = "Avancé",
            expanded = advancedOpen,
            onToggle = { advancedOpen = !advancedOpen },
        )
        if (advancedOpen) {
            OutlinedTextField(
                value = port,
                onValueChange = { port = it.filter(Char::isDigit); viewModel.onAddressEdited() },
                label = { Text("Port (8080 par défaut)") },
                singleLine = true,
                isError = error != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedButton(
            onClick = { viewModel.testConnection(host, portValue) },
            enabled = !testing && !finishing,
        ) {
            if (testing) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(if (testing) "Recherche du NAS…" else "Tester la connexion")
        }
        if (!testing) {
            when (testResult) {
                true -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
                ) {
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("NAS trouvé à l'adresse ${testedAddress.orEmpty()}.")
                }
                false -> UnreachableCard(
                    address = testedAddress.orEmpty(),
                    // With the names filled in, a successful retry finishes setup.
                    onRetry = {
                        if (user1.isNotBlank()) checkThenFinish() else viewModel.testConnection(host, portValue)
                    },
                    onContinueAnyway = { proceed() },
                    canContinue = user1.isNotBlank() && !finishing,
                )
                null -> Unit
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "Profils du couple",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        OutlinedTextField(
            value = user1, onValueChange = { user1 = it; if (currentUser.isBlank()) currentUser = it },
            label = { Text("Prénom 1") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = user2, onValueChange = { user2 = it },
            label = { Text("Prénom 2") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )

        if (user1.isNotBlank() || user2.isNotBlank()) {
            Text(
                "Qui utilise ce téléphone ?",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(user1, user2).filter { it.isNotBlank() }.forEach { name ->
                    val selected = currentUser == name
                    if (selected) {
                        Button(onClick = { currentUser = name }) { Text(name) }
                    } else {
                        OutlinedButton(onClick = { currentUser = name }) { Text(name) }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        val busy = testing || finishing
        Button(
            // Tests the NAS first; reachable → straight on.
            onClick = { checkThenFinish() },
            enabled = host.isNotBlank() && user1.isNotBlank() && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = LocalContentColor.current,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                when {
                    finishing -> "Première synchronisation…"
                    testing -> "Recherche du NAS…"
                    else -> "Terminer la configuration"
                },
            )
        }
        if (user1.isBlank()) {
            Text(
                "Indiquez au moins un prénom pour terminer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** The NAS did not answer: where we looked, what to check, and the two ways on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnreachableCard(
    address: String,
    onRetry: () -> Unit,
    onContinueAnyway: () -> Unit,
    canContinue: Boolean,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier
                .padding(16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.WifiOff, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Impossible de joindre le NAS",
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            Text("Adresse essayée : $address", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Vérifiez que le téléphone est connecté au Wi-Fi de la maison, que le NAS " +
                    "est allumé, et que l'adresse est la bonne (elle s'affiche dans " +
                    "l'interface de votre box ou du NAS).",
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRetry) { Text("Réessayer") }
                TextButton(onClick = onContinueAnyway, enabled = canContinue) {
                    Text("Continuer quand même")
                }
            }
        }
    }
}
