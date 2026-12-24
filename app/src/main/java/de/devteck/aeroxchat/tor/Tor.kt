package de.devteck.aeroxchat.tor

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import de.devteck.aeroxchat.util.AppSettings
import java.io.IOException

/** Tor hat keine Verbindung zum Server zustande gebracht. Es wurde nichts gesendet. */
class TorUnavailableException(message: String, /** Ein zweiter Weg klappt vielleicht sofort. */ val retry: Boolean = false) : IOException(message)

/** Startet und beendet den Tor-Prozess und öffnet Verbindungen zu ihm. */
object Tor {
    /** So lange darf nach der Rückfrage direkt gesendet werden. */
    const val DIRECT_MS = 10L * 60 * 1000
    private const val WAIT_MS = 15_000L
    private const val RESTART_GAP_MS = 60_000L
    private const val PAUSE_MS = 5_000L

    private var app: Context? = null
    private var connection: ServiceConnection? = null
    private var startedAt = 0L

    @Volatile
    private var directUntil = 0L

    @Synchronized
    fun start(context: Context) {
        val c = context.applicationContext
        app = c
        if (connection != null || !AppSettings.values.sendViaTor) return
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}
            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        startedAt = SystemClock.elapsedRealtime()
        connection = conn
        try {
            if (!c.bindService(Intent(c, TorNode::class.java), conn, Context.BIND_AUTO_CREATE)) stop()
        } catch (_: Exception) {
            stop()
        }
    }

    @Synchronized
    fun stop() {
        connection?.let { try { app?.unbindService(it) } catch (_: Exception) {} }
        connection = null
    }

    /** Beendet Tor sofort, damit es nach dem Notfall-Löschen nichts mehr schreibt. */
    fun kill(context: Context) {
        stop()
        try {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).runningAppProcesses
                ?.filter { it.uid == Process.myUid() && it.processName == context.packageName + ":tor" }
                ?.forEach { Process.killProcess(it.pid) }
        } catch (_: Exception) {}
    }

    /** Nach ausdrücklicher Zustimmung: Verborgene Nachrichten dürfen eine Weile ohne Tor hinaus. */
    fun allowDirect() {
        directUntil = SystemClock.elapsedRealtime() + DIRECT_MS
    }

    fun directAllowed(): Boolean = SystemClock.elapsedRealtime() < directUntil

    @Volatile
    private var failedAt = -PAUSE_MS

    /** Eben erst gescheitert: Weitere Nachrichten warten nicht jede für sich noch einmal so lange. */
    internal fun justFailed(): Boolean = SystemClock.elapsedRealtime() - failedAt < PAUSE_MS

    internal fun failed() {
        failedAt = SystemClock.elapsedRealtime()
    }

    /** Geht die nächste verborgene Nachricht über Tor? */
    fun inUse(): Boolean = AppSettings.values.sendViaTor && !directAllowed()

    fun hasNetwork(): Boolean = try {
        val cm = app?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        cm == null || cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (_: Exception) {
        true
    }

    /** Verbindung zum Tor-Prozess. Wartet kurz, falls er gerade erst startet. */
    internal fun open(): LocalSocket {
        val c = app ?: throw TorUnavailableException("nicht gestartet")
        start(c)
        val address = LocalSocketAddress(TorNode.socketFile(c).absolutePath, LocalSocketAddress.Namespace.FILESYSTEM)
        val end = SystemClock.elapsedRealtime() + WAIT_MS
        while (true) {
            val socket = LocalSocket()
            try {
                socket.connect(address)
                return socket
            } catch (_: IOException) {
                try { socket.close() } catch (_: IOException) {}
            }
            if (SystemClock.elapsedRealtime() >= end || !hasNetwork()) break
            Thread.sleep(100)
        }
        restartIfStuck(c)
        throw TorUnavailableException("Tor läuft nicht")
    }

    @Synchronized
    private fun restartIfStuck(c: Context) {
        if (connection == null || SystemClock.elapsedRealtime() - startedAt < RESTART_GAP_MS) return
        stop()
        start(c)
    }
}
