package com.homestock.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage

/**
 * Full-screen image viewer with pinch-to-zoom.
 *
 * Gestures:
 *  - pinch  → zoom between 1× and 6×
 *  - drag   → pan, clamped so the image can't be flung off-screen
 *  - double-tap → toggle between fit (1×) and 2.5×
 *  - single tap (or back / outside) → close
 *
 * Rendered in a [Dialog] with `usePlatformDefaultWidth = false` so it really
 * covers the whole screen rather than being inset like a regular dialog.
 */
@Composable
fun FullScreenImageDialog(
    url: String,
    onDismiss: () -> Unit,
    contentDescription: String? = null,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        var scale by remember { mutableStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }

        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.96f)),
        ) {
            AsyncImage(
                model = url,
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    // Zoom + pan. The clamp is computed from `size` (the
                    // PointerInputScope's own measured size) rather than from a
                    // captured composition value, so it stays correct as the
                    // user zooms without restarting the gesture detector.
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (scale * zoom).coerceIn(1f, 6f)
                            val maxX = size.width * (newScale - 1f) / 2f
                            val maxY = size.height * (newScale - 1f) / 2f
                            scale = newScale
                            offset = Offset(
                                x = (offset.x + pan.x).coerceIn(-maxX, maxX),
                                y = (offset.y + pan.y).coerceIn(-maxY, maxY),
                            )
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { onDismiss() },
                            onDoubleTap = {
                                if (scale > 1f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            },
                        )
                    },
            )

            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Fermer", tint = Color.White)
            }

            // Only worth hinting while the image is untouched; once the user
            // has zoomed they've obviously found the gesture.
            if (scale == 1f) {
                Text(
                    "Pincez pour zoomer · touchez pour fermer",
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp),
                )
            }
        }
    }
}

/**
 * An [AsyncImage] that opens [FullScreenImageDialog] when tapped.
 *
 * Use for the large in-page images (object photo, emplacement hero). For small
 * thumbnails inside an already-clickable row, prefer [PhotoThumbnail] with
 * `enlargeable = false` so the row's own click keeps priority.
 */
@Composable
fun EnlargeableImage(
    url: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    contentDescription: String? = null,
) {
    var showFullScreen by remember(url) { mutableStateOf(false) }

    AsyncImage(
        model = url,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier.pointerInput(url) {
            detectTapGestures(onTap = { showFullScreen = true })
        },
    )

    if (showFullScreen) {
        FullScreenImageDialog(
            url = url,
            contentDescription = contentDescription,
            onDismiss = { showFullScreen = false },
        )
    }
}
