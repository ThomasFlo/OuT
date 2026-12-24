package com.homestock.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.homestock.ui.feedback.LocalUiMessages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The one way to add a photo, everywhere (objet, emplacement, bouteille,
 * photo of a shelf for the wine import): « Caméra » (full-screen CameraX,
 * the camera permission asked when needed, a refusal explained with a
 * « Paramètres » action) or « Galerie » (system Photo Picker, no
 * permission). Either way the photo arrives as a JPEG (longest side ≤
 * maxDim, EXIF rotation applied).
 *
 * Usage, in a screen:
 * ```
 * val photo = rememberPhotoPicker(onPhoto = viewModel::uploadPhoto)
 * if (photo.cameraVisible) { PhotoCamera(photo); return } // replaces the screen
 * …
 * PhotoSourceButtons(photo, enabled = connected)           // where it is added
 * ```
 */
@Stable
class PhotoPickerState internal constructor(
    private val requested: MutableState<Boolean>,
    private val cameraAllowed: () -> Boolean,
    private val launchGallery: () -> Unit,
    private val onPhoto: State<(ByteArray) -> Unit>,
    internal val maxDim: Int,
) {
    /** « Caméra » was tapped and the camera is not closed yet (permission maybe pending). */
    val cameraRequested: Boolean get() = requested.value

    /** The full-screen camera must replace the screen ([PhotoCamera]). */
    val cameraVisible: Boolean get() = requested.value && cameraAllowed()

    fun openCamera() {
        requested.value = true
    }

    fun closeCamera() {
        requested.value = false
    }

    fun openGallery() = launchGallery()

    internal fun deliver(bytes: ByteArray) {
        requested.value = false
        onPhoto.value(bytes)
    }
}

/**
 * Remembers a [PhotoPickerState] handing every photo to [onPhoto].
 * [cameraDeniedMessage] is shown when the camera permission is refused.
 */
@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun rememberPhotoPicker(
    onPhoto: (ByteArray) -> Unit,
    cameraDeniedMessage: String = "Autorisez la caméra pour prendre une photo.",
    maxDim: Int = 800,
): PhotoPickerState {
    val uiMessages = LocalUiMessages.current
    val currentOnPhoto = rememberUpdatedState(onPhoto)
    // Saveable: a rotation keeps the camera open.
    val requested = rememberSaveable { mutableStateOf(false) }
    val permission = rememberPermissionState(android.Manifest.permission.CAMERA) { granted ->
        if (!granted) {
            // Reset, or the next tap on « Caméra » would do nothing.
            requested.value = false
            uiMessages.showWithSettingsAction(cameraDeniedMessage)
        }
    }
    val gallery = rememberGalleryPicker(onBytes = { bytes -> currentOnPhoto.value(bytes) }, maxDim = maxDim)

    LaunchedEffect(requested.value) {
        if (requested.value && !permission.status.isGranted) {
            permission.launchPermissionRequest()
        }
    }

    return remember(permission, gallery, maxDim) {
        PhotoPickerState(
            requested = requested,
            cameraAllowed = { permission.status.isGranted },
            launchGallery = gallery,
            onPhoto = currentOnPhoto,
            maxDim = maxDim,
        )
    }
}

/**
 * The full-screen camera of [picker]: show it alone (the screen returns
 * right after) while [PhotoPickerState.cameraVisible]. ✕ and the system
 * back close it.
 */
@Composable
fun PhotoCamera(picker: PhotoPickerState) {
    CameraCapture(
        onCaptured = { bytes -> picker.deliver(bytes) },
        onClose = { picker.closeCamera() },
        maxDim = picker.maxDim,
    )
}

/**
 * « 📷 Caméra » and « 🖼 Galerie », side by side (wrapping at large font
 * sizes). Photos are stored on the NAS: callers pass [enabled] = false
 * offline (with a [NasRequiredHint] saying why).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoSourceButtons(
    picker: PhotoPickerState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cameraLabel: String = "Caméra",
) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OutlinedButton(onClick = { picker.openCamera() }, enabled = enabled) {
            Icon(
                Icons.Filled.PhotoCamera,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(cameraLabel)
        }
        OutlinedButton(onClick = { picker.openGallery() }, enabled = enabled) {
            Icon(
                Icons.Filled.Image,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Galerie")
        }
    }
}

/**
 * Opens the system Photo Picker ([ActivityResultContracts.PickVisualMedia]:
 * no READ_MEDIA_IMAGES permission on Android 13+, backported through Google
 * Play services) when the returned lambda is called, and hands the picked
 * image to [onBytes] as a JPEG (longest side ≤ [maxDim], EXIF rotation
 * applied, decoded on Dispatchers.IO so large photos don't jank the UI).
 * [onCancel] runs when the picker is closed without a choice. Prefer
 * [rememberPhotoPicker], which offers the camera too.
 */
@Composable
fun rememberGalleryPicker(
    onBytes: (ByteArray) -> Unit,
    maxDim: Int = 800,
    onCancel: () -> Unit = {},
): () -> Unit {
    val context = LocalContext.current
    val uiMessages = LocalUiMessages.current
    var pendingUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val currentOnBytes by rememberUpdatedState(onBytes)
    val currentOnCancel by rememberUpdatedState(onCancel)

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri -> if (uri != null) pendingUri = uri else currentOnCancel() }

    LaunchedEffect(pendingUri) {
        val uri = pendingUri ?: return@LaunchedEffect
        val bytes = withContext(Dispatchers.IO) { compressImageUri(context, uri, maxDim) }
        pendingUri = null
        if (bytes != null) {
            currentOnBytes(bytes)
        } else {
            uiMessages.show("Impossible de lire cette image")
        }
    }

    return remember(launcher) {
        {
            launcher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        }
    }
}
