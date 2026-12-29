package de.devteck.aeroxchat.call

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Hält Mikrofon und Gespräch am Leben, wenn der Anruf-Bildschirm nicht zu sehen ist. Der Anruf selbst steckt in [Calls]. */
class CallService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(
                this, CallNotifications.ONGOING_ID, CallNotifications.ongoing(this, Calls.ui.value),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            )
        } catch (e: Exception) {
            // Ohne diesen Dienst nähme Android dem Gespräch im Hintergrund das Mikrofon weg.
            android.util.Log.e("CallService", "Start: $e")
            Calls.hangUp()
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (!Calls.isBusy) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile
        private var running = false

        /** Nur aus einem sichtbaren Bildschirm oder nach einem Tippen auf die Benachrichtigung erlaubt. */
        fun start(context: Context): Boolean {
            if (running) return true
            return try {
                ContextCompat.startForegroundService(context, Intent(context, CallService::class.java))
                true
            } catch (e: Exception) {
                android.util.Log.e("CallService", "Nicht erlaubt: $e")
                false
            }
        }

        /** Benachrichtigung auf den neuen Stand bringen. */
        fun refresh(context: Context) {
            if (running) CallNotifications.update(context, Calls.ui.value ?: return)
        }
    }
}

/** Knöpfe in der Benachrichtigung, die keinen Bildschirm brauchen. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == HANG_UP && intent.getStringExtra(CALL) == Calls.ui.value?.callId) Calls.hangUp()
    }

    companion object {
        const val HANG_UP = "de.devteck.aeroxchat.HANG_UP"
        const val CALL = "call"
    }
}
