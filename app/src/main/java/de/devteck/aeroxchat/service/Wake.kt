package de.devteck.aeroxchat.service

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import de.devteck.aeroxchat.crypto.CryptoManager

/**
 * Hält den Empfang ohne Push-Dienst am Leben. Schläft das Handy, stehen alle Zeitgeber der App, auch die Lebenszeichen der
 * Verbindung. Reißt sie dann ab, merkt das niemand, und Nachrichten kommen erst beim nächsten Aufwachen an.
 * Deshalb weckt ein Alarm die App regelmäßig für einige Sekunden.
 */
object Wake {
    /** Im Tiefschlaf lässt Android solche Alarme nur etwa alle neun Minuten zu. */
    const val EVERY_MS = 10 * 60_000L

    /** Länger wartet eine Prüfung nicht auf das Netz. */
    const val CHECK_MS = 20_000L

    /** Hat das Handy seit dem Verbinden so lange geschlafen, gilt die Verbindung als unsicher. */
    const val STALE_MS = 2 * 60_000L

    private fun intent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(context, 0, Intent(context, WakeReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Stellt den nächsten Alarm. Ein schon gestellter wird ersetzt. */
    fun schedule(context: Context) {
        try {
            context.getSystemService(AlarmManager::class.java)
                .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + EVERY_MS, intent(context))
        } catch (_: Exception) {}
    }

    fun cancel(context: Context) {
        try { context.getSystemService(AlarmManager::class.java).cancel(intent(context)) } catch (_: Exception) {}
    }

    /** So lange hat das Handy seit dem Einschalten geschlafen. */
    fun asleepMs(): Long = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()

    fun isStale(asleepNow: Long, asleepWhenConnected: Long): Boolean = asleepNow - asleepWhenConnected >= STALE_MS

    /** true: Android spart bei dieser App keinen Akku, sie darf auch im Hintergrund neu starten. */
    fun isExempt(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    /** Fragt über den Dialog von Android nach der Ausnahme. Ist sie erteilt, öffnet sich die Liste, um sie zurückzunehmen. */
    @SuppressLint("BatteryLife") // Die App hat keinen Push-Dienst, sie muss die Verbindung selbst halten.
    fun exemptionIntent(context: Context): Intent =
        if (isExempt(context)) Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:${context.packageName}"))
}

/** Nach dem Einschalten des Handys, nach einem Update der App und beim Alarm aus [Wake]. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        // Kein Profil auf diesem Handy (oder gerade gelöscht): nichts zu empfangen.
        if (CryptoManager.getKeyPair() == null) return Wake.cancel(app)
        Wake.schedule(app)
        if (TrivorBackgroundService.check()) return
        try {
            app.startForegroundService(Intent(app, TrivorBackgroundService::class.java))
        } catch (e: IllegalStateException) {
            // Ohne die Ausnahme vom Akku-Sparen erlaubt Android den Start aus dem Hintergrund oft nicht.
            Log.w("Wake", "Dienst nicht gestartet: ${e.javaClass.simpleName}")
            de.devteck.aeroxchat.util.NotificationHelper.showPaused(app)
        }
    }
}
