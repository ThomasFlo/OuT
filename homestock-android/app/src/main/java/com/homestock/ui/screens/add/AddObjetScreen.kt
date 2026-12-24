package com.homestock.ui.screens.add

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.homestock.ui.components.CameraCapture
import com.homestock.ui.components.ConfirmDialog
import com.homestock.ui.components.rememberConfirmHaptic
import com.homestock.ui.components.showWithSettingsAction
import kotlinx.coroutines.launch

private enum class CameraTarget { NONE, OBJET, EMPLACEMENT }

/**
 * 4-step add / edit stepper.
 *
 * @param onDone close the screen (back, "Terminé", or after an edit).
 * @param onDeleted called after the edited object was deleted; defaults to
 *   [onDone] but the nav graph pops the (now stale) fiche underneath too.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun AddObjetScreen(
    onDone: () -> Unit,
    onDeleted: () -> Unit = onDone,
    viewModel: AddObjetViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var cameraTarget by remember { mutableStateOf(CameraTarget.NONE) }
    val cameraPermission = rememberPermissionState(android.Manifest.permission.CAMERA) { granted ->
        if (!granted) {
            // Reset, otherwise cameraTarget stays set and the next tap on
            // "Caméra" no longer triggers anything.
            cameraTarget = CameraTarget.NONE
            scope.launch {
                snackbarHostState.showWithSettingsAction(
                    context,
                    "Autorisez la caméra pour prendre une photo.",
                )
            }
        }
    }
    val confirmHaptic = rememberConfirmHaptic()
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }

    // Same logic for the system back gesture and the top-bar arrow:
    // camera → close it; later step → previous step; first step with
    // something typed → ask before dropping it.
    fun requestBack() {
        when {
            cameraTarget != CameraTarget.NONE -> cameraTarget = CameraTarget.NONE
            state.step > 0 -> viewModel.prevStep()
            viewModel.hasUnsavedChanges() -> showDiscardConfirm = true
            else -> onDone()
        }
    }

    BackHandler { requestBack() }

    // Successful add (rafale prompt about to show): same haptic as an edit.
    LaunchedEffect(state.savedNom) {
        if (state.savedNom != null) confirmHaptic()
    }

    LaunchedEffect(cameraTarget) {
        if (cameraTarget != CameraTarget.NONE && !cameraPermission.status.isGranted) {
            cameraPermission.launchPermissionRequest()
        }
    }

    if (cameraTarget != CameraTarget.NONE && cameraPermission.status.isGranted) {
        CameraCapture(
            onCaptured = { bytes ->
                when (cameraTarget) {
                    CameraTarget.OBJET -> viewModel.uploadObjetPhoto(bytes)
                    CameraTarget.EMPLACEMENT -> viewModel.uploadEmplacementPhoto(bytes)
                    CameraTarget.NONE -> {}
                }
                cameraTarget = CameraTarget.NONE
            },
            onClose = { cameraTarget = CameraTarget.NONE },
        )
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    val verb = if (state.isEditing) "Modifier" else "Ajouter"
                    Text(
                        "$verb un objet — étape ${state.step + 1}/4",
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
                actions = {
                    if (state.isEditing) {
                        IconButton(onClick = { showDeleteConfirm = true }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "Supprimer",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.step > 0) {
                    OutlinedButton(onClick = viewModel::prevStep, modifier = Modifier.weight(1f)) {
                        Text("Précédent")
                    }
                }
                if (state.step < 3) {
                    Button(onClick = viewModel::nextStep, modifier = Modifier.weight(1f)) {
                        Text("Suivant")
                    }
                } else {
                    Button(
                        onClick = {
                            viewModel.save { warning ->
                                confirmHaptic()
                                warning?.let {
                                    Toast.makeText(context, it, Toast.LENGTH_LONG).show()
                                }
                                onDone()
                            }
                        },
                        // No save while a photo is still uploading: its URL
                        // would not be part of the saved object.
                        enabled = !state.saving && !state.uploading,
                        modifier = Modifier.weight(1f),
                    ) {
                        val label = when {
                            state.saving -> "Enregistrement…"
                            state.uploading -> "Envoi de la photo…"
                            state.isEditing -> "Mettre à jour"
                            else -> "Enregistrer"
                        }
                        Text(label)
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
        ) {
            LinearProgressIndicator(
                progress = (state.step + 1) / 4f,
                modifier = Modifier.fillMaxWidth(),
            )
            state.error?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(16.dp),
                )
            }
            when (state.step) {
                0 -> StepObjet(
                    viewModel = viewModel,
                    state = state,
                    onCamera = { cameraTarget = CameraTarget.OBJET },
                    onGalleryBytes = viewModel::uploadObjetPhoto,
                )
                1 -> StepLocalisation(
                    viewModel = viewModel,
                    state = state,
                    onCamera = { cameraTarget = CameraTarget.EMPLACEMENT },
                    onGalleryBytes = viewModel::uploadEmplacementPhoto,
                )
                2 -> StepDetails(viewModel, state)
                else -> StepConfirmation(viewModel, state)
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    // Rafale: after an add, offer to keep going at the same place.
    state.savedNom?.let { nom ->
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
            ),
            title = { Text("« $nom » enregistré") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Ajouter un autre objet au même endroit ?")
                    state.notice?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.addAnotherHere() }) {
                    Text("Ajouter un autre ici")
                }
            },
            dismissButton = {
                TextButton(onClick = onDone) { Text("Terminé") }
            },
        )
    }

    if (showDiscardConfirm) {
        ConfirmDialog(
            title = if (state.isEditing) "Abandonner les modifications ?" else "Abandonner la saisie ?",
            message = "Ce que vous avez saisi sera perdu.",
            confirmLabel = "Abandonner",
            dismissLabel = "Continuer",
            destructive = true,
            onConfirm = {
                showDiscardConfirm = false
                onDone()
            },
            onDismiss = { showDiscardConfirm = false },
        )
    }

    if (showDeleteConfirm) {
        ConfirmDialog(
            title = "Supprimer « ${state.nom.ifBlank { "cet objet" }} » ?",
            message = "Cette action est définitive.",
            confirmLabel = "Supprimer",
            destructive = true,
            onConfirm = {
                confirmHaptic()
                showDeleteConfirm = false
                viewModel.delete(onDeleted)
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }
}
