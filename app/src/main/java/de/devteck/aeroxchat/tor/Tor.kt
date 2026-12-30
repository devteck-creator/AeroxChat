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

/**
 * Abstand zwischen zwei Eingriffen. Er verdoppelt sich, solange nichts klappt: Wer Tor zu oft neu ansetzen lässt, bricht jedes Mal
 * die Suche nach dem Server ab, und sie wird nie fertig. Ohne Android-Klassen, per Unit-Test geprüft.
 */
internal class GrowingGap(private val firstMs: Long, private val maxMs: Long) {
    private var gap = firstMs
    private var last = Long.MIN_VALUE / 2

    @Synchronized
    fun due(now: Long): Boolean {
        if (now - last < gap) return false
        gap = if (last < 0) firstMs else minOf(gap * 2, maxMs)
        last = now
        return true
    }

    /** Ein anderer Eingriff hatte dieselbe Wirkung. */
    @Synchronized
    fun touch(now: Long) { last = now }

    @Synchronized
    fun reset() { gap = firstMs }
}

/** Startet und beendet den Tor-Prozess und öffnet Verbindungen zu ihm. */
object Tor {
    /** So lange darf nach der Rückfrage direkt gesendet werden. */
    const val DIRECT_MS = 10L * 60 * 1000
    private const val WAIT_MS = 15_000L
    private const val RESTART_GAP_MS = 60_000L
    private const val PAUSE_MS = 5_000L
    private const val FORGET_GAP_MS = 12_000L

    private var app: Context? = null
    @Volatile
    private var connection: ServiceConnection? = null
    private var startedAt = 0L

    @Volatile
    private var directUntil = 0L

    @Synchronized
    fun start(context: Context) {
        val c = context.applicationContext
        app = c
        if (connection != null || !(AppSettings.values.sendViaTor || Receive.viaTor || calling)) return
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}
            override fun onServiceDisconnected(name: ComponentName?) { restartWatch() } // Android startet den Prozess neu.
        }
        TorNode.setReceiving(c, Receive.viaTor)
        TorNode.setCalling(c, calling)
        // Ließe sich die Wahl nicht aufschreiben, ginge Tor vielleicht direkt ins Netz, obwohl es das nicht soll.
        if (!TorNode.setBridges(c, AppSettings.values.bridgeMode, AppSettings.values.ownBridges) && AppSettings.values.bridgeMode != BridgeMode.AUTO) return
        startedAt = SystemClock.elapsedRealtime()
        restartWatch()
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
        TorPaths.drop()
    }

    internal fun isStarted(): Boolean = connection != null

    /** Beendet Tor sofort, damit es nach dem Notfall-Löschen nichts mehr schreibt. */
    fun kill(context: Context) {
        stop()
        killProcess(context)
    }

    private fun killProcess(context: Context) {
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
        if (hasNetwork()) refresh()
    }

    private val refreshes = GrowingGap(RESTART_GAP_MS, 5 * RESTART_GAP_MS)
    private val forgets = GrowingGap(FORGET_GAP_MS, 90_000L)

    /** Ein Weg zum Server steht. */
    internal fun worked() {
        refreshes.reset()
        forgets.reset()
        pathWatch.done(SystemClock.elapsedRealtime())
    }

    /** Wie lange der erste Weg zum Server braucht, seit Tor zuletzt neu angesetzt hat. */
    private val pathWatch = Stopwatch()

    private fun restartWatch() {
        val now = SystemClock.elapsedRealtime()
        pathWatch.begin(now)
        if (!Receive.connected) Receive.watch.begin(now)
    }

    /** Für die Anzeige. Liest eine kleine Datei. */
    fun progress(): TorProgress {
        val c = app
        val receiving = Receive.viaTor
        if (c == null || !(AppSettings.values.sendViaTor || receiving)) return TorProgress(TorProgress.Phase.OFF)
        if (!hasNetwork()) return TorProgress(TorProgress.Phase.NO_NETWORK, receiving = receiving)
        val watch = if (receiving) Receive.watch else pathWatch
        val seconds = watch.seconds(SystemClock.elapsedRealtime())
        val (percent, way) = TorNode.stand(c)
        if (watch.isDone()) return TorProgress(TorProgress.Phase.READY, 100, seconds, receiving, way)
        return TorProgress(if (percent < 100) TorProgress.Phase.STARTING else TorProgress.Phase.CONNECTING, percent, seconds, receiving, way)
    }

    // ---- Anrufe ---------------------------------------------------------------------------------------------

    /** Ein Anruf läuft oder klingelt. Er braucht Tor auch dann, wenn es in den Einstellungen aus ist. */
    @Volatile
    private var calling = false

    fun beginCall(context: Context) {
        calling = true
        TorNode.setCalling(context.applicationContext, true)
        start(context)
    }

    @Synchronized
    fun endCall() {
        if (!calling) return
        calling = false
        if (connection != null) command(TorNode.ACTION_CALL_CLOSE)
        app?.let { TorNode.callSocketFile(it).delete(); TorNode.setCalling(it, false) }
        if (!(AppSettings.values.sendViaTor || Receive.viaTor)) stop()
    }

    /** Lässt Tor eine Adresse für den Anruf [id] anlegen. Ergebnis siehe [TorNode.call]. */
    internal fun openCall(id: String) = command(TorNode.ACTION_CALL_OPEN) { putExtra(TorNode.EXTRA_CALL, id) }

    /**
     * Der Aufbau des Anrufs [id] kommt nicht voran. Frische Verbindungen genügen dann nicht, Tor fragt nicht noch einmal nach.
     * Deshalb beginnt es ganz neu. Den beendeten Prozess startet Android selbst wieder, solange die App ihn braucht.
     */
    internal fun retryCall(id: String) {
        val c = app ?: return
        if (connection == null || !hasNetwork()) return
        killProcess(c)
        Thread.sleep(300)
        try { open().close() } catch (_: IOException) { return }
        openCall(id)
    }

    /** Als Anrufer selbst nicht mehr zu finden: Tor meldet die Adresse frisch an. */
    internal fun renewCall() { if (connection != null && hasNetwork()) command(TorNode.ACTION_CALL_RENEW) }

    private val callForgets = GrowingGap(FORGET_GAP_MS, 30_000L)

    /** Der Anrufer ist unter seiner Adresse nicht zu finden: Tor fragt sonst viertelstundenlang nicht noch einmal nach. */
    internal fun callNotFound() {
        if (connection != null && hasNetwork() && callForgets.due(SystemClock.elapsedRealtime())) command(TorNode.ACTION_FORGET)
    }

    private fun command(action: String, extras: Intent.() -> Unit = {}) {
        val c = app ?: return
        try { c.startService(Intent(c, TorNode::class.java).setAction(action).apply(extras)) } catch (_: Exception) {}
    }

    /** Lässt Tor neu ansetzen: Es hält sonst minutenlang an Wegen fest, die nicht mehr gehen. */
    @Synchronized
    private fun refresh() {
        val c = app ?: return
        val now = SystemClock.elapsedRealtime()
        // Ein Neustart risse ein laufendes Gespräch ab.
        if (connection == null || calling || now - startedAt < RESTART_GAP_MS || !refreshes.due(now)) return
        forgets.touch(now)
        pathWatch.begin(now)
        try { c.startService(Intent(c, TorNode::class.java).setAction(TorNode.ACTION_REFRESH)) } catch (_: Exception) {}
        TorPaths.drop()
    }

    /** Der Empfang kommt trotz Netz nicht zustande. */
    internal fun receiveFailed() { if (hasNetwork()) refresh() }

    /** Der Empfang wurde umgestellt: Tor liest seine Einstellung neu und beginnt mit frischen Verbindungen. */
    fun modeChanged() {
        val c = app ?: return
        Receive.reset()
        Receive.connected = false // Die bisherige Verbindung läuft noch auf dem alten Weg und zählt nicht mehr.
        if (connection == null) return
        restartWatch()
        TorNode.setReceiving(c, Receive.viaTor)
        try { c.startService(Intent(c, TorNode::class.java).setAction(TorNode.ACTION_MODE)) } catch (_: Exception) {}
        TorPaths.drop()
    }

    /** Der Umgang mit Sperren wurde umgestellt. */
    fun bridgesChanged() {
        val c = app ?: return
        if (connection == null) return
        restartWatch()
        Receive.reset()
        if (!TorNode.setBridges(c, AppSettings.values.bridgeMode, AppSettings.values.ownBridges)) return stop()
        command(TorNode.ACTION_BRIDGES)
        TorPaths.drop()
    }

    /**
     * Über eine Bridge dauert alles etwa doppelt so lang. Mit der üblichen Geduld verwürfe [slow] einen Weg, der kurz vor dem
     * Ziel ist, und der nächste käme genauso wenig an. Alle Wartezeiten beim Verbinden werden damit malgenommen.
     */
    internal fun patience(): Int = if (app?.let { TorNode.stand(it).second != TorWay.DIRECT } == true) 2 else 1

    /** Ein Weg zum Server braucht zu lange. */
    @Synchronized
    internal fun slow() {
        val c = app ?: return
        val now = SystemClock.elapsedRealtime()
        if (connection == null || !hasNetwork() || !forgets.due(now)) return
        try { c.startService(Intent(c, TorNode::class.java).setAction(TorNode.ACTION_FORGET)) } catch (_: Exception) {}
    }

    /** Das Netz ist wieder da: Der letzte Fehlschlag sagt nichts mehr. Tor setzt dabei selbst neu an und braucht dafür Zeit. */
    @Synchronized
    fun networkBack() {
        failedAt = -PAUSE_MS
        refreshes.reset()
        forgets.reset()
        restartWatch()
        refreshes.touch(SystemClock.elapsedRealtime())
        TorPaths.drop()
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
        if (hasNetwork()) restartIfStuck(c)
        throw TorUnavailableException("Tor läuft nicht")
    }

    @Synchronized
    private fun restartIfStuck(c: Context) {
        if (connection == null || SystemClock.elapsedRealtime() - startedAt < RESTART_GAP_MS) return
        stop()
        start(c)
    }
}
