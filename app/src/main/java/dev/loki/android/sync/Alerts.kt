package dev.loki.android.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.loki.android.R
import dev.loki.android.ui.MainActivity

/** Notifications about syncs that need the person, such as files gone missing. */
object Alerts {
    private const val CHANNEL = "attention"
    private const val MISSING = 2

    /** Says that a background sync held back deleting [count] files missing on this device. */
    fun missingFiles(context: Context, count: Int) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Needs your decision", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When a sync finds many files missing and waits before deleting them."
            },
        )
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val text = "$count synced files are missing on this device. LOKI kept them on the server; open LOKI to bring them back or delete them everywhere."
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Files missing from a synced folder")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(MISSING, notification)
        } catch (_: SecurityException) {
            // Notification permission was withdrawn; the folder card still shows it.
        }
    }
}
