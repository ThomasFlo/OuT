package com.homestock.ui.components

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.concurrent.Executors

/**
 * Full-screen CameraX preview with a capture button and a close (✕) button.
 * On capture the photo is written to the app cache, compressed via
 * [compressImageFile] and handed to [onCaptured] on the main thread.
 *
 * [maxDim] is the longest side of the JPEG handed back (800 px for object
 * photos; the wine-label scan asks for 2048 px so small print stays legible).
 *
 * [onClose] is called by the ✕ button and by the system back gesture. When
 * the composable leaves the composition the camera is unbound and the
 * capture executor shut down, so the camera LED never stays on.
 */
@Composable
fun CameraCapture(
    onCaptured: (ByteArray) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    maxDim: Int = 800,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val imageCapture = remember { ImageCapture.Builder().build() }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val binding = remember { CameraBinding() }
    var capturing by remember { mutableStateOf(false) }
    val currentOnCaptured by rememberUpdatedState(onCaptured)
    val currentOnClose by rememberUpdatedState(onClose)

    BackHandler { currentOnClose() }

    DisposableEffect(Unit) {
        onDispose {
            binding.release()
            executor.shutdown()
        }
    }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val previewView = PreviewView(ctx)
                binding.bind(ctx, lifecycleOwner, previewView, imageCapture)
                previewView
            },
        )
        IconButton(
            onClick = { currentOnClose() },
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(12.dp)
                .background(Color.Black.copy(alpha = 0.45f), CircleShape),
        ) {
            Icon(Icons.Filled.Close, contentDescription = "Fermer la caméra", tint = Color.White)
        }
        FloatingActionButton(
            onClick = {
                if (capturing) return@FloatingActionButton
                val file = runCatching {
                    File.createTempFile("capture", ".jpg", context.cacheDir)
                }.getOrNull()
                if (file == null) {
                    Toast.makeText(context, "Stockage indisponible", Toast.LENGTH_SHORT).show()
                    return@FloatingActionButton
                }
                capturing = true
                val options = ImageCapture.OutputFileOptions.Builder(file).build()
                val started = runCatching {
                    imageCapture.takePicture(
                        options,
                        executor,
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                val bytes = compressImageFile(file, maxDim)
                                file.delete()
                                mainExecutor.execute {
                                    capturing = false
                                    if (binding.released) return@execute
                                    if (bytes != null) {
                                        currentOnCaptured(bytes)
                                    } else {
                                        Toast.makeText(
                                            context,
                                            "Photo illisible, réessayez",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            }

                            override fun onError(exc: ImageCaptureException) {
                                file.delete()
                                mainExecutor.execute {
                                    capturing = false
                                    if (binding.released) return@execute
                                    Toast.makeText(
                                        context,
                                        "Échec de la prise de vue, réessayez",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        },
                    )
                }.isSuccess
                if (!started) {
                    capturing = false
                    file.delete()
                }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(24.dp),
        ) {
            if (capturing) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Filled.Camera, contentDescription = "Prendre une photo")
            }
        }
    }
}

/**
 * Holds the [ProcessCameraProvider] once it is ready so the composable can
 * unbind it on dispose. A bind that completes after [release] is skipped,
 * otherwise a fast open/close would leave the camera bound to the activity.
 */
private class CameraBinding {
    @Volatile
    private var provider: ProcessCameraProvider? = null

    @Volatile
    var released: Boolean = false
        private set

    fun bind(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        imageCapture: ImageCapture,
    ) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (released) return@addListener
            val cameraProvider = runCatching { future.get() }.getOrNull() ?: return@addListener
            provider = cameraProvider
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            runCatching {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                )
            }.onFailure {
                Toast.makeText(context, "Caméra indisponible", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        released = true
        runCatching { provider?.unbindAll() }
        provider = null
    }
}
