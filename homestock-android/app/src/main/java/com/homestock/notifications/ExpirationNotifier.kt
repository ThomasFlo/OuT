package com.homestock.notifications

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.homestock.HomeStockApp
import com.homestock.MainActivity
import com.homestock.data.local.ObjetEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ExpirationNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun notify(expiring: List<ObjetEntity>) {
        if (expiring.isEmpty()) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        // The daily worker and the app start both call this: notify at most
        // once per calendar day so opening the app doesn't re-ping.
        val today = java.time.LocalDate.now().toString()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_LAST_DAY, null) == today) return

        val names = expiring.take(5).joinToString(", ") { it.nom }
        val notification = NotificationCompat.Builder(context, HomeStockApp.EXPIRATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("${expiring.size} produit(s) bientôt périmé(s)")
            .setContentText(names)
            .setStyle(NotificationCompat.BigTextStyle().bigText(names))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(EXPIRATION_NOTIF_ID, notification)
        }.onSuccess { prefs.edit().putString(KEY_LAST_DAY, today).apply() }
    }

    /**
     * Same intent as the launcher icon: brings the existing task to the
     * front (or starts the app) instead of stacking a second MainActivity.
     */
    private fun openAppIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        return PendingIntent.getActivity(
            context,
            OPEN_APP_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private companion object {
        const val EXPIRATION_NOTIF_ID = 1001
        const val OPEN_APP_REQUEST_CODE = 1001
        const val PREFS = "expiration_notifier"
        const val KEY_LAST_DAY = "last_notified_day"
    }
}
