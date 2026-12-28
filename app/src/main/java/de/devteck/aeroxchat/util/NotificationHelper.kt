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

    private const val PAUSED_ID = 1002
    private const val SPACE_ID = 1003
    private const val NO_TOR_ID = 1004

    /** Android hat den Empfang beendet und lässt ihn nicht von selbst weiterlaufen. Ohne Hinweis fiele das niemandem auf. */
    fun showPaused(context: Context) {
        createNotificationChannel(context)
        val open = PendingIntent.getActivity(
            context, PAUSED_ID, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        try {
            NotificationManagerCompat.from(context).notify(
                PAUSED_ID,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle("Empfang angehalten")
                    .setContentText("Tippe hier, um wieder Nachrichten zu empfangen.")
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }

    /** Neues bleibt auf dem Server, bis wieder Platz ist. Der Text nennt weder Namen noch Inhalte. */
    fun showNoSpace(context: Context) {
        createNotificationChannel(context)
        val open = PendingIntent.getActivity(
            context, SPACE_ID, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = "Es warten Nachrichten oder Dateien. Gib auf dem Handy Speicher frei, dann kommen sie von selbst."
        try {
            NotificationManagerCompat.from(context).notify(
                SPACE_ID,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle("Zu wenig Speicherplatz")
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }

    /** Der Empfang über Tor klappt schon länger nicht. Ohne Ton, denn von selbst geht es meist auch wieder. */
    fun showNoTor(context: Context) {
        createNotificationChannel(context)
        val open = PendingIntent.getActivity(
            context, NO_TOR_ID, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = "Gerade kommen keine Nachrichten an, die App versucht es weiter. Sperrt dein Netz Tor, kannst du den Empfang über Tor in den Einstellungen ausschalten."
        try {
            NotificationManagerCompat.from(context).notify(
                NO_TOR_ID,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle("Tor ist nicht erreichbar")
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setSilent(true)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }

    fun hideNoTor(context: Context) = NotificationManagerCompat.from(context).cancel(NO_TOR_ID)

    fun hideNoSpace(context: Context) = NotificationManagerCompat.from(context).cancel(SPACE_ID)

    fun hidePaused(context: Context) = NotificationManagerCompat.from(context).cancel(PAUSED_ID)

    private fun createNotificationChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Kanal für neue Chat-Nachrichten"
        }
        val notificationManager: NotificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)
    }
}
