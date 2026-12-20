package com.homestock.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.core.content.ContextCompat

/** Opens this app's page in the system settings (to re-grant a denied permission). */
fun openAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/**
 * Shows [message] with a "Paramètres" action that opens the app settings.
 * Used whenever a runtime permission (camera, micro, notifications) was
 * refused — after a permanent refusal Android no longer shows the dialog, so
 * the settings page is the only way back.
 */
suspend fun SnackbarHostState.showWithSettingsAction(context: Context, message: String) {
    val result = showSnackbar(
        message = message,
        actionLabel = "Paramètres",
        withDismissAction = true,
        duration = SnackbarDuration.Long,
    )
    if (result == SnackbarResult.ActionPerformed) openAppSettings(context)
}

/** True on Android 13+ when POST_NOTIFICATIONS has not been granted yet. */
fun needsNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
