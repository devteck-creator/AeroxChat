package de.devteck.aeroxchat.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.devteck.aeroxchat.MainActivity

object NotificationHelper {

    private const val CHANNEL_ID = "trivor_secure_chat_channel"
    private const val CHANNEL_NAME = "Sichere Nachrichten"
    private const val NOTIFICATION_ID = 1001

    /** Statt eines Namens: Meldung über eine Anfrage. */
    const val REQUEST = "Neue Kontaktanfrage"

    fun showSecureNotification(context: Context, senderName: String) {
        val hideName = AppSettings.values.hideNotificationNames
        createNotificationChannel(context)

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("AeroxChat")
            .setContentText(if (hideName) "Neue Nachricht" else if (senderName == REQUEST) REQUEST else "Neue Nachricht von $senderName")
            // Auf dem Sperrbildschirm erscheint nur ein neutraler Text ohne Namen.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle("AeroxChat")
                    .setContentText("Neue Nachricht")
                    .build()
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        try {
            with(NotificationManagerCompat.from(context)) {
                notify(NOTIFICATION_ID + (if (hideName) 0 else senderName.hashCode()), builder.build())
            }
        } catch (_: SecurityException) {
        }
    }

    private fun createNotificationChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Kanal für neue Chat-Nachrichten"
        }
        val notificationManager: NotificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)
    }
}
