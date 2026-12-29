package de.devteck.aeroxchat.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import de.devteck.aeroxchat.MainActivity
import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.util.AppSettings

internal object CallNotifications {
    const val ONGOING_ID = 1340
    private const val INCOMING_ID = 1341
    private const val MISSED_ID = 1342
    private const val IN = "aerox_call_in"
    private const val ON = "aerox_call_on"
    private const val MISSED = "aerox_call_missed"
    private val icon = android.R.drawable.stat_sys_phone_call

    private fun channels(c: Context) {
        val m = c.getSystemService(NotificationManager::class.java)
        m.createNotificationChannels(listOf(
            NotificationChannel(IN, "Eingehende Anrufe", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Klingelt, wenn dich ein Kontakt anruft"
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 900, 700, 900, 700)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            },
            NotificationChannel(ON, "Laufender Anruf", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(MISSED, "Verpasste Anrufe", NotificationManager.IMPORTANCE_DEFAULT)
        ))
    }

    /** Wie bei Nachrichten: Auf Wunsch steht nirgends ein Name. */
    private fun name(real: String) = if (AppSettings.values.hideNotificationNames) "AeroxChat" else real

    private fun screen(c: Context, callId: String, accept: Boolean): PendingIntent = PendingIntent.getActivity(
        c, if (accept) 1 else 0,
        Intent(c, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            .putExtra(CallReceiver.CALL, callId).putExtra(CallActivity.ACCEPT, accept),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun hangUp(c: Context, callId: String): PendingIntent = PendingIntent.getBroadcast(
        c, 2, Intent(c, CallReceiver::class.java).setAction(CallReceiver.HANG_UP).putExtra(CallReceiver.CALL, callId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun person(ui: Calls.Ui): Person = Person.Builder().setName(name(ui.name)).setImportant(true).apply {
        if (!AppSettings.values.hideNotificationNames) ui.avatarPath?.let { path ->
            try { SecureFileStore.decodeBitmap(path)?.let { setIcon(IconCompat.createWithBitmap(it)) } } catch (_: Exception) {}
        }
    }.build()

    fun showIncoming(c: Context, ui: Calls.Ui) {
        channels(c)
        val open = screen(c, ui.callId, accept = false)
        val public = NotificationCompat.Builder(c, IN).setSmallIcon(icon).setContentTitle("AeroxChat").setContentText("Eingehender Anruf").build()
        val n = NotificationCompat.Builder(c, IN)
            .setSmallIcon(icon)
            .setContentTitle(name(ui.name))
            .setContentText("Eingehender Anruf")
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(person(ui), hangUp(c, ui.callId), screen(c, ui.callId, accept = true)))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setOngoing(true)
            .setContentIntent(open)
            // Gesperrt oder Bildschirm aus: Der Anruf-Bildschirm erscheint sofort.
            .setFullScreenIntent(open, true)
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT // klingelt weiter, bis jemand reagiert
        post(c, INCOMING_ID, n)
        // Ohne Erlaubnis für Benachrichtigungen bleibt nur der Bildschirm selbst. Das erlaubt Android, wenn die App offen ist.
        if (!NotificationManagerCompat.from(c).areNotificationsEnabled()) try { open.send() } catch (_: PendingIntent.CanceledException) {}
    }

    fun hideIncoming(c: Context) = NotificationManagerCompat.from(c).cancel(INCOMING_ID)

    fun ongoing(c: Context, ui: Calls.Ui?): Notification {
        channels(c)
        val b = NotificationCompat.Builder(c, ON).setSmallIcon(icon).setOngoing(true).setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(c, ON).setSmallIcon(icon).setContentTitle("AeroxChat").setContentText("Anruf").build())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (ui == null) return b.setContentTitle("AeroxChat").setContentText("Anruf").build()
        b.setContentTitle(name(ui.name)).setContentText(if (ui.since > 0L) "Laufender Anruf" else "Anruf wird aufgebaut")
            .setContentIntent(screen(c, ui.callId, accept = false))
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(person(ui), hangUp(c, ui.callId)))
        if (ui.since > 0L) b.setUsesChronometer(true).setShowWhen(true).setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - ui.since))
        return b.build()
    }

    fun update(c: Context, ui: Calls.Ui) = post(c, ONGOING_ID, ongoing(c, ui))

    fun showMissed(c: Context, contactName: String) {
        channels(c)
        val hide = AppSettings.values.hideNotificationNames
        val open = PendingIntent.getActivity(
            c, MISSED_ID, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        post(c, MISSED_ID + if (hide) 0 else contactName.hashCode() and 0xffff, NotificationCompat.Builder(c, MISSED)
            .setSmallIcon(android.R.drawable.stat_notify_missed_call)
            .setContentTitle("AeroxChat")
            .setContentText(if (hide) "Verpasster Anruf" else "Verpasster Anruf von $contactName")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(c, MISSED).setSmallIcon(android.R.drawable.stat_notify_missed_call).setContentTitle("AeroxChat").setContentText("Verpasster Anruf").build())
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build())
    }

    private fun post(c: Context, id: Int, n: Notification) {
        try { NotificationManagerCompat.from(c).notify(id, n) } catch (_: SecurityException) {}
    }

    /** Darf der Anruf-Bildschirm bei gesperrtem Handy von selbst erscheinen? Ab Android 14 kann das ausgeschaltet sein. */
    fun fullScreenAllowed(c: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || c.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
}
