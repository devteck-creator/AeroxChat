package de.devteck.aeroxchat.tor

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import org.torproject.jni.TorService
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Meldet, wann bestehende Verbindungen wertlos sind: Netz war weg, gesperrt oder ist ein anderes. Per Unit-Test geprüft. */
internal class NetworkState(online: Boolean) {
    private var fresh = online // Die erste Meldung nach dem Anmelden nennt nur das Netz, das schon da war.
    private var current: Any? = null
    private var wasBlocked = false

    @Synchronized
    fun available(network: Any): Boolean {
        val changed = !fresh && network != current
        fresh = false
        current = network
        return changed
    }

    @Synchronized
    fun lost() {
        fresh = false
        current = null
    }

    @Synchronized
    fun blocked(now: Boolean): Boolean = (wasBlocked && !now).also { wasBlocked = now }
}

/**
 * Tor in einem eigenen Prozess (siehe Manifest): Ein Fehler darin beendet nicht die App und kommt nicht an Schlüssel, die
 * gerade offen im Speicher der App liegen.
 *
 * Tor nimmt Verbindungen nur über eine Datei im privaten Ordner der App an. Der übliche Anschluss auf 127.0.0.1 wäre für
 * jede andere App auf dem Handy benutzbar.
 */
class TorNode : TorService() {

    override fun onCreate() {
        val torrc = getTorrc(this).apply { parentFile?.mkdirs() }
        torrc.writeText(CONFIG)
        mode().forEach { (key, value) -> torrc.appendText("$key $value\n") }
        writePercent(0)
        super.onCreate()
        thread(name = "tor-socket") { openSocket() }
    }

    /**
     * Beim Empfangen über Tor steht dauernd eine Verbindung. Sie soll ihren Weg behalten, und weniger Füllverkehr soll das Handy
     * wecken. Sonst gelten die üblichen Werte von Tor.
     */
    private fun mode(): Map<String, String> {
        val receiving = receivingFile(this).exists()
        return mapOf("ReducedConnectionPadding" to if (receiving) "1" else "0", "MaxCircuitDirtiness" to if (receiving) "1800" else "600")
    }

    /** Erst nach dem Start: Mit einem solchen Eintrag in der Startdatei kommt die Bibliothek nicht zurecht. */
    private fun openSocket() {
        val end = SystemClock.elapsedRealtime() + START_MS
        while (SystemClock.elapsedRealtime() < end) {
            val control = torControlConnection
            if (control != null && getSocksPort() == 0 && getHttpTunnelPort() == 0) {
                try {
                    control.setConf("SOCKSPort", "unix:" + socketFile(this).absolutePath + " KeepAliveIsolateSOCKSAuth")
                    watchNetwork()
                    watchStart()
                    return
                } catch (_: Exception) {
                    break
                }
            }
            Thread.sleep(50)
        }
        Process.killProcess(Process.myPid()) // Android startet den Dienst neu, solange die App ihn braucht.
    }

    /** Schreibt für die Anzeige der App auf, wie weit Tor beim Starten ist. Danach gibt es nichts mehr zu tun. */
    private fun watchStart() {
        val begin = SystemClock.elapsedRealtime()
        var last = 0
        while (last < 100) {
            val now = try {
                Regex("PROGRESS=(\\d+)").find(torControlConnection?.getInfo("status/bootstrap-phase").orEmpty())?.groupValues?.get(1)?.toInt()
            } catch (_: Exception) {
                return
            }
            if (now != null && now != last) {
                last = now
                writePercent(now)
            }
            Thread.sleep(if (SystemClock.elapsedRealtime() - begin < 120_000L) 400 else 10_000)
        }
    }

    private fun writePercent(value: Int) {
        try { percentFile(this).writeText(value.toString()) } catch (_: java.io.IOException) {}
    }

    private val controlThread = Executors.newSingleThreadExecutor()
    private var network: ConnectivityManager.NetworkCallback? = null

    /**
     * Tor merkt selbst nicht, dass das Netz weg ist. Es versucht zweimal je Sekunde weiter, sich zu verbinden, und hält jeden
     * Einstiegsknoten, der dabei nicht antwortet, für defekt, auch seine festen. Danach muss es erst fremde durchprobieren.
     * Ohne Netz bleibt es deshalb ausgeschaltet. Das Ausschalten verwirft auch tote Verbindungen.
     */
    private fun watchNetwork() {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val online = cm.activeNetwork != null
        val callback = object : ConnectivityManager.NetworkCallback() {
            private val state = NetworkState(online)
            override fun onAvailable(network: Network) { if (state.available(network)) restartNetwork() }
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (state.blocked(blocked)) restartNetwork() else if (blocked) stopNetwork()
            }
            override fun onLost(network: Network) {
                state.lost()
                stopNetwork()
            }
        }
        try {
            if (!online) stopNetwork()
            cm.registerDefaultNetworkCallback(callback)
            network = callback
        } catch (_: Exception) {}
    }

    private fun stopNetwork() = control { it.setConf("DisableNetwork", "1") }

    private fun restartNetwork(forget: Boolean = false) = control {
        it.setConf("DisableNetwork", "1")
        if (forget) it.signal("NEWNYM")
        it.setConf("DisableNetwork", "0")
    }

    private fun control(block: (net.freehaven.tor.control.TorControlConnection) -> Unit) = try {
        controlThread.execute {
            try {
                torControlConnection?.let(block)
            } catch (_: Exception) {
                Process.killProcess(Process.myPid()) // Bliebe Tor ausgeschaltet, ginge nichts mehr hinaus.
            }
        }
    } catch (_: java.util.concurrent.RejectedExecutionException) {}

    /**
     * [ACTION_REFRESH]: Trotz Netz ging nichts hinaus. [ACTION_FORGET]: Ein Weg zum Server entsteht nicht. NEWNYM vergisst, über
     * welche Zugänge er zu erreichen ist, und bricht auch ein hängendes Laden dieser Liste ab. Ohne Anlass bleibt sie erhalten,
     * das Laden dauert sonst nach jedem Netzwechsel.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_REFRESH) restartNetwork(forget = true)
        if (intent?.action == ACTION_MODE) {
            control { mode().forEach { (key, value) -> it.setConf(key, value) } }
            restartNetwork()
        }
        if (intent?.action == ACTION_FORGET) control { it.signal("NEWNYM") }
        stopSelf(startId) // Am Leben hält den Dienst nur die Bindung aus [Tor].
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        network?.let { try { (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it) } catch (_: Exception) {} }
        controlThread.shutdown()
        super.onDestroy()
        // Die Bibliothek merkt sich Zustände im Prozess: jedes Mal frisch beginnen.
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 1_000)
    }

    companion object {
        const val ACTION_REFRESH = "refresh"
        const val ACTION_FORGET = "forget"
        const val ACTION_MODE = "mode"
        private const val START_MS = 30_000L
        private const val DIR = "TorService" // von der Bibliothek vorgegeben

        private const val CONFIG = "ClientOnly 1\nSOCKSPort 0\nHTTPTunnelPort 0\nAvoidDiskWrites 1\nSafeLogging 1\n" +
            "ClientUseIPv6 1\nDormantCanceledByStartup 1\n"

        fun dir(context: Context): File = context.getDir(DIR, Context.MODE_PRIVATE)

        private fun percentFile(context: Context) = File(dir(context), "stand")

        /** Fortschritt beim Starten in Prozent. */
        fun percent(context: Context): Int = try { percentFile(context).readText().toInt() } catch (_: Exception) { 0 }

        private fun receivingFile(context: Context) = File(dir(context), "empfang")

        /** Sagt dem Tor-Prozess, ob über ihn auch empfangen wird. Die Einstellungen der App kann und soll er nicht lesen. */
        fun setReceiving(context: Context, on: Boolean) {
            try { if (on) receivingFile(context).apply { parentFile?.mkdirs() }.createNewFile() else receivingFile(context).delete() } catch (_: java.io.IOException) {}
        }

        fun socketFile(context: Context): File = File(dir(context), "data/socks")
    }
}
